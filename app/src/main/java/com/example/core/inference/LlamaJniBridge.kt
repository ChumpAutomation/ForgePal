package com.example.core.inference

import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import org.nehuatl.llamacpp.LlamaContext
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

interface LlamaStreamCallback {
    fun onToken(token: String)
    fun onMetrics(promptTokens: Int, generatedTokens: Int, elapsedMs: Long)
    fun onError(message: String)
}

interface LlamaNativeBridge {
    val isNativeAvailable: Boolean
    val unavailableReason: String?

    fun loadModel(path: String, nCtx: Int, nGpuLayers: Int): Boolean
    fun unloadModel()
    fun generateStream(
        prompt: String,
        systemPrompt: String,
        grammarGbnf: String?,
        callback: LlamaStreamCallback,
    ): Int
    fun generateStream(
        prompt: String,
        systemPrompt: String,
        grammarGbnf: String?,
        temperature: Float,
        maxTokens: Int,
        callback: LlamaStreamCallback,
    ): Int = generateStream(prompt, systemPrompt, grammarGbnf, callback)
    fun generateStream(
        prompt: String,
        systemPrompt: String,
        history: List<ChatTurn>,
        grammarGbnf: String?,
        temperature: Float,
        maxTokens: Int,
        callback: LlamaStreamCallback,
    ): Int = generateStream(prompt, systemPrompt, grammarGbnf, temperature, maxTokens, callback)
    fun abortGeneration()
}

/**
 * Pure-Kotlin bridge backed by the prebuilt llama.cpp AAR
 * (`io.github.ljcamargo:llamacpp-kotlin:0.5.3` -> `org.nehuatl.llamacpp.LlamaContext`),
 * which bundles librnllama native libraries for arm64-v8a, armeabi-v7a, x86, and x86_64.
 */
object LlamaJniBridge : LlamaNativeBridge {
    private const val TAG = "ForgePalLlama"
    private val SUPPORTED_ABIS = setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
    private val contextIdSeq = AtomicInteger(1)
    private val lock = ReentrantLock()
    private val completionDone = lock.newCondition()
    private val completionLock = Any()
    private val aborted = AtomicBoolean(false)
    private val inTokenCallback = ThreadLocal.withInitial { false }

    @Volatile
    private var activeContext: LlamaContext? = null

    @Volatile
    private var activeModelPath: String? = null

    @Volatile
    private var activeArchitecture: String? = null

    @Volatile
    private var activeContextSize: Int = LocalLlamaEngine.DEFAULT_CONTEXT_SIZE

    private var inFlightCompletions: Int = 0

    @Volatile
    private var lastLoadError: String? = null

    const val DEFAULT_UNAVAILABLE_MESSAGE =
        "On-device llama.cpp engine requires an arm64-v8a, armeabi-v7a, x86, or x86_64 Android device."

    private val supportsNativeAbi: Boolean
        get() = runCatching {
            Build.SUPPORTED_ABIS?.any { it in SUPPORTED_ABIS } == true
        }.getOrDefault(false)

    override val isNativeAvailable: Boolean
        get() = supportsNativeAbi

    override val unavailableReason: String?
        get() = lastLoadError ?: if (supportsNativeAbi) null else DEFAULT_UNAVAILABLE_MESSAGE

    override fun loadModel(path: String, nCtx: Int, nGpuLayers: Int): Boolean {
        val modelFile = File(path)
        com.example.core.diagnostics.CrashReporter.breadcrumb(
            "llama.load.start file=${modelFile.name} bytes=${modelFile.length()} reqCtx=$nCtx",
            syncToDisk = true,
        )
        val inspection = GgufInspector.inspect(modelFile)
        if (inspection is GgufInspectionResult.Invalid) {
            lastLoadError = inspection.reason
            com.example.core.diagnostics.CrashReporter.recordNonFatal("llama.gguf_invalid", inspection.reason)
            Log.e(TAG, lastLoadError.orEmpty())
            return false
        }
        val valid = inspection as GgufInspectionResult.Valid
        val archHint = valid.architecture
        val clampedCtx = nCtx.coerceIn(LocalLlamaEngine.MIN_CONTEXT_SIZE, MAX_CONTEXT_SIZE)
        com.example.core.diagnostics.CrashReporter.breadcrumb(
            "llama.gguf.ok file=${modelFile.name} v=${valid.version} tensors=${valid.tensorCount} arch=${archHint ?: "unknown"} layers=${valid.blockCount ?: -1} nextn=${valid.nextnPredictLayers ?: 0} ctx=$clampedCtx",
            syncToDisk = true,
        )

        lock.withLock {
            if (activeModelPath == modelFile.absolutePath &&
                activeContext != null &&
                activeContextSize == clampedCtx
            ) {
                return true
            }
            releaseLocked()
            aborted.set(false)
            lastLoadError = null

            // Prefer use_mmap=true on Android so weights live in reclaimable page cache instead of
            // anonymous heap RAM (preventing lmkd OOM kills on 2–5+ GB models). Only fall back to
            // use_mmap=false for small models <= 1.5 GiB. Each attempt opens and detaches a fresh fd
            // because initContextWithFd owns and closes model_fd natively.
            val attempts = if (modelFile.length() <= MAX_NON_MMAP_FALLBACK_BYTES) {
                listOf(true, false)
            } else {
                listOf(true)
            }
            val effectiveBatchSize = if (modelFile.length() >= LARGE_MODEL_BYTES) {
                LARGE_MODEL_BATCH_SIZE
            } else {
                DEFAULT_BATCH_SIZE
            }
            var lastError: Throwable? = null
            var cachedNativeLogs: String? = null
            var cachedNativeCause: String? = null
            for ((attemptIndex, useMmap) in attempts.withIndex()) {
                val pfd = try {
                    ParcelFileDescriptor.open(modelFile, ParcelFileDescriptor.MODE_READ_ONLY)
                } catch (t: Throwable) {
                    lastLoadError = "Cannot open ${modelFile.name}: ${t.message}"
                    com.example.core.diagnostics.CrashReporter.recordNonFatal("llama.fd_open", lastLoadError.orEmpty(), t)
                    Log.e(TAG, lastLoadError.orEmpty(), t)
                    return false
                }
                val rawFd = try {
                    pfd.detachFd()
                } catch (t: Throwable) {
                    runCatching { pfd.close() }
                    lastLoadError = "Cannot detach fd for ${modelFile.name}: ${t.message}"
                    com.example.core.diagnostics.CrashReporter.recordNonFatal("llama.fd_detach", lastLoadError.orEmpty(), t)
                    Log.e(TAG, lastLoadError.orEmpty(), t)
                    return false
                }
                val params = buildInitParams(
                    modelPath = modelFile.absolutePath,
                    modelFd = rawFd,
                    nCtx = clampedCtx,
                    nBatch = effectiveBatchSize,
                    nThreads = computeThreadCount(),
                    useMmap = useMmap,
                )
                val variant = com.example.core.diagnostics.CrashReporter.predictLlamaLibraryVariant()
                val marker = "LlamaContext.init file=${modelFile.name} bytes=${modelFile.length()} arch=${archHint ?: "unknown"} ctx=$clampedCtx batch=$effectiveBatchSize mmap=$useMmap fd=$rawFd so=$variant"
                com.example.core.diagnostics.CrashReporter.markNativeStart(marker)
                val attemptStartMs = System.currentTimeMillis()
                try {
                    val ctx = LlamaContext(contextIdSeq.getAndIncrement(), params)
                    val elapsedMs = System.currentTimeMillis() - attemptStartMs
                    com.example.core.diagnostics.CrashReporter.markNativeEnd("LlamaContext.init.ok mmap=$useMmap ms=$elapsedMs")
                    activeContext = ctx
                    activeModelPath = modelFile.absolutePath
                    activeArchitecture = archHint
                    activeContextSize = clampedCtx
                    return true
                } catch (t: UnsatisfiedLinkError) {
                    com.example.core.diagnostics.CrashReporter.markNativeEnd("LlamaContext.init.link_error")
                    lastLoadError = "llama.cpp native runtime could not load on this ABI (${t.message})."
                    com.example.core.diagnostics.CrashReporter.recordNonFatal(
                        "llama.link_error",
                        lastLoadError.orEmpty(),
                        t,
                        saveAsReport = true,
                        nativeLogs = com.example.core.diagnostics.CrashReporter.captureOwnProcessNativeLogs(maxLines = 80),
                    )
                    Log.e(TAG, lastLoadError.orEmpty(), t)
                    return false
                } catch (t: NoClassDefFoundError) {
                    com.example.core.diagnostics.CrashReporter.markNativeEnd("LlamaContext.init.noclassdef")
                    lastLoadError = "llama.cpp native library failed to initialize (${t.message})."
                    com.example.core.diagnostics.CrashReporter.recordNonFatal(
                        "llama.noclassdef",
                        lastLoadError.orEmpty(),
                        t,
                        saveAsReport = true,
                        nativeLogs = com.example.core.diagnostics.CrashReporter.captureOwnProcessNativeLogs(maxLines = 80),
                    )
                    Log.e(TAG, lastLoadError.orEmpty(), t)
                    return false
                } catch (t: Throwable) {
                    val elapsedMs = System.currentTimeMillis() - attemptStartMs
                    com.example.core.diagnostics.CrashReporter.markNativeEnd("LlamaContext.init.fail mmap=$useMmap ms=$elapsedMs")
                    lastError = t
                    com.example.core.diagnostics.CrashReporter.recordNonFatal(
                        "llama.init_fail",
                        "file=${modelFile.name} mmap=$useMmap ctx=$clampedCtx ms=$elapsedMs msg=${t.message}",
                        t,
                    )
                    Log.w(TAG, "Init attempt (use_mmap=$useMmap, n_ctx=$clampedCtx, ms=$elapsedMs) failed for ${modelFile.name}: ${t.message}")
                    if (attemptIndex == 0) {
                        val logs = com.example.core.diagnostics.CrashReporter.captureOwnProcessNativeLogs(maxLines = 80)
                        val cause = com.example.core.diagnostics.CrashReporter.extractTopNativeError(logs)
                        if (isDeterministicLoadFailure(cause)) {
                            cachedNativeLogs = logs
                            cachedNativeCause = cause
                            break
                        }
                    }
                }
            }

            val nativeLogs = cachedNativeLogs ?: com.example.core.diagnostics.CrashReporter.captureOwnProcessNativeLogs(maxLines = 80)
            val nativeCause = cachedNativeCause ?: com.example.core.diagnostics.CrashReporter.extractTopNativeError(nativeLogs)
            lastLoadError = if (nativeCause != null) {
                "Failed to load ${modelFile.name}: $nativeCause"
            } else {
                lastError?.message ?: "Failed to initialize ${modelFile.name}."
            }
            com.example.core.diagnostics.CrashReporter.recordNonFatal(
                "llama.load_failed",
                lastLoadError.orEmpty(),
                lastError,
                saveAsReport = true,
                nativeLogs = nativeLogs,
            )
            Log.e(TAG, lastLoadError.orEmpty(), lastError)
            return false
        }
    }

    override fun unloadModel() {
        lock.withLock {
            aborted.set(true)
            releaseLocked()
        }
    }

    override fun generateStream(
        prompt: String,
        systemPrompt: String,
        grammarGbnf: String?,
        callback: LlamaStreamCallback,
    ): Int = generateStream(
        prompt = prompt,
        systemPrompt = systemPrompt,
        grammarGbnf = grammarGbnf,
        temperature = 0.7f,
        maxTokens = DEFAULT_MAX_TOKENS,
        callback = callback,
    )

    override fun generateStream(
        prompt: String,
        systemPrompt: String,
        grammarGbnf: String?,
        temperature: Float,
        maxTokens: Int,
        callback: LlamaStreamCallback,
    ): Int = generateStream(
        prompt = prompt,
        systemPrompt = systemPrompt,
        history = emptyList(),
        grammarGbnf = grammarGbnf,
        temperature = temperature,
        maxTokens = maxTokens,
        callback = callback,
    )

    override fun generateStream(
        prompt: String,
        systemPrompt: String,
        history: List<ChatTurn>,
        grammarGbnf: String?,
        temperature: Float,
        maxTokens: Int,
        callback: LlamaStreamCallback,
    ): Int {
        // Serialize native completion calls because LlamaContext is not re-entrant or thread-safe.
        synchronized(completionLock) {
            val ctx: LlamaContext
            val modelPath: String
            val arch: String?
            val ctxSize: Int
            lock.withLock {
                val active = activeContext ?: run {
                    callback.onError(lastLoadError ?: "No local model is currently loaded.")
                    return ERR_NOT_LOADED
                }
                ctx = active
                modelPath = activeModelPath.orEmpty()
                arch = activeArchitecture
                ctxSize = activeContextSize
                inFlightCompletions++
            }

            aborted.set(false)
            val generatedCount = AtomicInteger(0)
            val startMs = AtomicLong(System.currentTimeMillis())

            val formattedPrompt = formatPromptForModel(
                modelHint = listOfNotNull(arch, modelPath).joinToString(" "),
                systemPrompt = systemPrompt,
                history = history,
                userPrompt = prompt,
            )
            val maxSafePredict = (ctxSize - 64).coerceAtLeast(64)
            val effectivePredict = maxTokens.coerceIn(16, maxSafePredict)
            val params = buildMap<String, Any> {
                put("prompt", formattedPrompt)
                put("temperature", temperature.coerceIn(0f, 2f).toDouble())
                put("n_predict", effectivePredict)
                put("n_threads", computeThreadCount())
                put("top_k", 40)
                put("top_p", 0.95)
                put("min_p", 0.05)
                put("penalty_repeat", 1.1)
                put("emit_partial_completion", true)
                put("stop", DEFAULT_STOP_TOKENS)
                if (!grammarGbnf.isNullOrBlank()) {
                    put("grammar", grammarGbnf)
                }
            }

            return try {
                ctx.setTokenCallback { token ->
                    if (!aborted.get() && token.isNotEmpty()) {
                        inTokenCallback.set(true)
                        try {
                            generatedCount.incrementAndGet()
                            callback.onToken(token)
                        } finally {
                            inTokenCallback.set(false)
                        }
                    }
                }

                val fileName = File(modelPath).name
                val marker = "LlamaContext.completion file=$fileName arch=${arch ?: "unknown"} promptChars=${formattedPrompt.length} nPredict=$effectivePredict temp=${"%.2f".format(temperature)} grammar=${!grammarGbnf.isNullOrBlank()} ctx=$ctxSize"
                com.example.core.diagnostics.CrashReporter.markNativeStart(marker)
                val result = try {
                    ctx.completion(params)
                } finally {
                    com.example.core.diagnostics.CrashReporter.markNativeEnd("LlamaContext.completion.done tokens=${generatedCount.get()}")
                }
                val elapsedMs = (System.currentTimeMillis() - startMs.get()).coerceAtLeast(1L)
                val promptTokens = (result["tokens_evaluated"] as? Number)?.toInt()
                    ?: (formattedPrompt.length / 4).coerceAtLeast(1)
                val predictedTokens = (result["tokens_predicted"] as? Number)?.toInt()
                    ?: generatedCount.get()

                callback.onMetrics(
                    promptTokens = promptTokens,
                    generatedTokens = predictedTokens,
                    elapsedMs = elapsedMs,
                )

                val errorText = result["error"] as? String
                when {
                    aborted.get() -> ERR_ABORTED
                    !errorText.isNullOrBlank() -> {
                        com.example.core.diagnostics.CrashReporter.recordNonFatal("llama.completion_error", errorText)
                        callback.onError(errorText)
                        ERR_DECODE
                    }
                    else -> STATUS_OK
                }
            } catch (t: Throwable) {
                if (aborted.get()) {
                    ERR_ABORTED
                } else {
                    val msg = t.message ?: "Local inference failed (${t.javaClass.simpleName})."
                    val nativeLogs = com.example.core.diagnostics.CrashReporter.captureOwnProcessNativeLogs(maxLines = 80)
                    com.example.core.diagnostics.CrashReporter.recordNonFatal(
                        "llama.completion_exception",
                        msg,
                        t,
                        saveAsReport = true,
                        nativeLogs = nativeLogs,
                    )
                    Log.e(TAG, msg, t)
                    callback.onError(msg)
                    ERR_DECODE
                }
            } finally {
                runCatching { ctx.setTokenCallback {} }
                lock.withLock {
                    inFlightCompletions = (inFlightCompletions - 1).coerceAtLeast(0)
                    completionDone.signalAll()
                }
            }
        }
    }

    override fun abortGeneration() {
        aborted.set(true)
        val ctx = lock.withLock { activeContext }
        if (ctx != null) {
            runCatching { ctx.stopCompletion() }
        }
    }

    /**
     * Pure-Kotlin deterministic prompt formatting per model family.
     * Avoids calling native getFormattedChat(), whose embedded Jinja parser can SIGABRT
     * on incompatible model templates or unsupported system roles without throwing to Kotlin.
     */
    internal fun formatPromptForModel(
        modelHint: String,
        systemPrompt: String,
        history: List<ChatTurn>,
        userPrompt: String,
    ): String {
        val hint = modelHint.lowercase()
        val messages = buildPromptMessages(systemPrompt, history, userPrompt)
        return when {
            hint.contains("gemma") -> formatGemmaPrompt(messages)
            hint.contains("phi") -> formatPhiPrompt(messages)
            hint.contains("llama-3") || hint.contains("llama3") -> formatLlama3Prompt(messages)
            else -> formatChatMlFallback(messages)
        }
    }

    internal fun buildPromptMessages(
        systemPrompt: String,
        history: List<ChatTurn>,
        userPrompt: String,
    ): List<Map<String, Any>> = buildList {
        if (systemPrompt.isNotBlank()) {
            add(mapOf("role" to "system", "content" to systemPrompt.trim()))
        }
        history.forEach { turn ->
            val role = when (turn.role.lowercase()) {
                "assistant", "model" -> "assistant"
                "system" -> "system"
                else -> "user"
            }
            if (turn.content.isNotBlank()) {
                add(mapOf("role" to role, "content" to turn.content.trim()))
            }
        }
        if (userPrompt.isNotBlank()) {
            add(mapOf("role" to "user", "content" to userPrompt.trim()))
        }
    }

    internal fun formatChatMlFallback(messages: List<Map<String, Any>>): String = buildString {
        messages.forEach { msg ->
            val role = msg["role"] as? String ?: "user"
            val content = msg["content"] as? String ?: ""
            append("<|im_start|>").append(role).append("\n")
                .append(content).append("<|im_end|>\n")
        }
        append("<|im_start|>assistant\n")
    }

    internal fun formatGemmaPrompt(messages: List<Map<String, Any>>): String = buildString {
        val systemText = messages
            .filter { (it["role"] as? String) == "system" }
            .mapNotNull { (it["content"] as? String)?.trim()?.takeIf(String::isNotEmpty) }
            .joinToString("\n\n")
        var pendingSystem = systemText
        messages.forEach { msg ->
            val role = msg["role"] as? String ?: "user"
            if (role == "system") return@forEach
            val content = msg["content"] as? String ?: ""
            if (role == "assistant") {
                append("<start_of_turn>model\n").append(content).append("<end_of_turn>\n")
            } else {
                append("<start_of_turn>user\n")
                if (pendingSystem.isNotEmpty()) {
                    append(pendingSystem).append("\n\n")
                    pendingSystem = ""
                }
                append(content).append("<end_of_turn>\n")
            }
        }
        if (pendingSystem.isNotEmpty()) {
            append("<start_of_turn>user\n").append(pendingSystem).append("<end_of_turn>\n")
        }
        append("<start_of_turn>model\n")
    }

    internal fun formatPhiPrompt(messages: List<Map<String, Any>>): String = buildString {
        messages.forEach { msg ->
            val role = msg["role"] as? String ?: "user"
            val content = msg["content"] as? String ?: ""
            append("<|").append(role).append("|>\n").append(content).append("<|end|>\n")
        }
        append("<|assistant|>\n")
    }

    internal fun formatLlama3Prompt(messages: List<Map<String, Any>>): String = buildString {
        append("<|begin_of_text|>")
        messages.forEach { msg ->
            val role = msg["role"] as? String ?: "user"
            val content = msg["content"] as? String ?: ""
            append("<|start_header_id|>").append(role).append("<|end_header_id|>\n\n")
                .append(content).append("<|eot_id|>")
        }
        append("<|start_header_id|>assistant<|end_header_id|>\n\n")
    }

    private fun buildInitParams(
        modelPath: String,
        modelFd: Int,
        nCtx: Int,
        nBatch: Int,
        nThreads: Int,
        useMmap: Boolean,
    ): Map<String, Any> = mapOf(
        "model" to modelPath,
        "model_fd" to modelFd,
        "n_ctx" to nCtx,
        "n_batch" to nBatch,
        "n_threads" to nThreads,
        // Prebuilt librnllama*.so runs optimized CPU NEON/dotprod/i8mm/x86_64 kernels.
        "n_gpu_layers" to 0,
        "use_mmap" to useMmap,
        "use_mlock" to false,
        "embedding" to false,
        "vocab_only" to false,
    )

    private fun computeThreadCount(): Int {
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        return (cores - 2).coerceIn(1, 6)
    }

    /**
     * Must be called while holding [lock]. Drains any active native completion before
     * calling freeContext/release (the detached model fd is owned and closed by native code).
     */
    private fun releaseLocked() {
        val ctx = activeContext
        if (ctx != null) {
            aborted.set(true)
            runCatching { ctx.stopCompletion() }
            if (inTokenCallback.get() != true) {
                val deadlineMs = System.currentTimeMillis() + RELEASE_DRAIN_TIMEOUT_MS
                while (inFlightCompletions > 0) {
                    val remaining = deadlineMs - System.currentTimeMillis()
                    if (remaining <= 0L) break
                    runCatching { completionDone.await(remaining, TimeUnit.MILLISECONDS) }
                }
            }
            if (inFlightCompletions == 0) {
                runCatching { ctx.release() }
            } else {
                Log.w(TAG, "Skipped native release while completion still draining to avoid use-after-free.")
            }
        }
        activeContext = null
        activeModelPath = null
        activeArchitecture = null
    }

    internal fun isDeterministicLoadFailure(nativeCause: String?): Boolean {
        if (nativeCause.isNullOrBlank()) return false
        val lower = nativeCause.lowercase()
        return lower.contains("missing tensor") ||
            lower.contains("unknown model") ||
            lower.contains("unsupported") ||
            lower.contains("invalid gguf") ||
            lower.contains("wrong number of tensors")
    }

    private const val DEFAULT_BATCH_SIZE = 256
    private const val LARGE_MODEL_BATCH_SIZE = 128
    private const val MAX_NON_MMAP_FALLBACK_BYTES = 1_610_612_736L // 1.5 GiB
    private const val LARGE_MODEL_BYTES = 3_221_225_472L // 3.0 GiB
    private const val DEFAULT_MAX_TOKENS = 1024
    private const val MAX_CONTEXT_SIZE = 8192
    private const val RELEASE_DRAIN_TIMEOUT_MS = 5_000L
    private val DEFAULT_STOP_TOKENS = listOf(
        "<|im_end|>",
        "<|eot_id|>",
        "</s>",
        "<|end|>",
        "<end_of_turn>",
    )

    const val STATUS_OK = 0
    const val ERR_NOT_LOADED = -1
    const val ERR_TOKENIZE = -2
    const val ERR_DECODE = -3
    const val ERR_ABORTED = -4
    const val ERR_GRAMMAR = -5
    const val ERR_NATIVE_UNAVAILABLE = -100
}
