package com.example.core.inference

import com.example.core.hardware.DeviceHardwareProfile
import com.example.core.hardware.DeviceHardwareProfiler
import com.example.core.hardware.ModelCompatibility
import com.example.data.local.entity.InferenceProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File

class LocalLlamaEngine(
    private val hardwareProfiler: () -> DeviceHardwareProfile,
    private val bridge: LlamaNativeBridge = LlamaJniBridge,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ModelProvider {
    override val providerType: InferenceProvider = InferenceProvider.LOCAL

    private val _loadedModelPath = MutableStateFlow<String?>(null)
    val loadedModelPath: StateFlow<String?> = _loadedModelPath.asStateFlow()

    val isNativeAvailable: Boolean
        get() = bridge.isNativeAvailable

    suspend fun loadModel(
        modelPath: String,
        nCtx: Int = DEFAULT_CONTEXT_SIZE,
        nGpuLayers: Int = DEFAULT_GPU_LAYERS,
    ): LoadModelResult = loadModel(
        modelFile = File(modelPath),
        nCtx = nCtx,
        nGpuLayers = nGpuLayers,
    )

    suspend fun loadModel(
        modelFile: File,
        nCtx: Int = DEFAULT_CONTEXT_SIZE,
        nGpuLayers: Int = DEFAULT_GPU_LAYERS,
    ): LoadModelResult = withContext(dispatcher) {
        if (!bridge.isNativeAvailable) {
            return@withContext LoadModelResult(
                success = false,
                message = bridge.unavailableReason ?: "Local llama.cpp runtime is unavailable on this ABI.",
            )
        }
        if (!modelFile.exists() || !modelFile.isFile || modelFile.length() <= 0L) {
            return@withContext LoadModelResult(
                success = false,
                message = "GGUF model file is missing or empty: ${modelFile.name}",
            )
        }

        val profile = hardwareProfiler()
        val fileSizeGb = modelFile.length().toFloat() / DeviceHardwareProfile.BYTES_PER_GIB
        val compat = profile.evaluateModelCompatibility(fileSizeGb)
        if (profile.isLowMemory || compat == ModelCompatibility.INCOMPATIBLE) {
            val estRam = DeviceHardwareProfiler.estimateRequiredRamGb(fileSizeGb)
            val msg = "Memory pressure guard blocked loading ${modelFile.name} " +
                "(needs ≈${"%.2f".format(estRam)} GB total RAM; device total ${"%.2f".format(profile.totalMemGb)} GB, " +
                "lowMemory=${profile.isLowMemory})."
            com.example.core.diagnostics.CrashReporter.breadcrumb("local.ram_guard $msg", syncToDisk = true)
            return@withContext LoadModelResult(
                success = false,
                message = msg,
            )
        }

        val effectiveGpuLayers = if (profile.vulkan.supported) nGpuLayers else 0
        val effectiveNCtx = clampContextSizeForDevice(
            requestedCtx = nCtx,
            totalMemGb = profile.totalMemGb,
            availMemGb = profile.availMemGb,
            modelSizeGb = fileSizeGb,
        )
        val loaded = bridge.loadModel(
            path = modelFile.absolutePath,
            nCtx = effectiveNCtx,
            nGpuLayers = effectiveGpuLayers,
        )

        if (loaded) {
            _loadedModelPath.value = modelFile.absolutePath
            LoadModelResult(
                success = true,
                message = "Loaded ${modelFile.name} (nCtx=$effectiveNCtx, gpuLayers=$effectiveGpuLayers).",
                loadedPath = modelFile.absolutePath,
            )
        } else {
            _loadedModelPath.value = null
            LoadModelResult(
                success = false,
                message = bridge.unavailableReason ?: "llama.cpp failed to load ${modelFile.name}.",
            )
        }
    }

    suspend fun unloadModel() = withContext(dispatcher) {
        bridge.abortGeneration()
        bridge.unloadModel()
        _loadedModelPath.value = null
    }

    override fun abortGeneration() {
        bridge.abortGeneration()
    }

    override fun generate(request: InferenceRequest): Flow<AgentEvent> = generateStream(
        prompt = request.prompt,
        systemPrompt = request.systemPrompt,
        history = request.history,
        grammarGbnf = request.grammarGbnf,
        detectToolCalls = request.grammarGbnf != null || request.toolsJsonSchema != null,
        temperature = request.temperature,
        maxTokens = request.maxTokens,
    )

    fun generate(
        prompt: String,
        systemPrompt: String = "",
        history: List<ChatTurn> = emptyList(),
        grammarGbnf: String? = null,
        detectToolCalls: Boolean = grammarGbnf != null,
        temperature: Float = 0.7f,
        maxTokens: Int = 1024,
    ): Flow<AgentEvent> = generateStream(
        prompt = prompt,
        systemPrompt = systemPrompt,
        history = history,
        grammarGbnf = grammarGbnf,
        detectToolCalls = detectToolCalls,
        temperature = temperature,
        maxTokens = maxTokens,
    )

    /**
     * Streams generation tokens, parsed JSON tool-call proposals (when GBNF tool mode or tool schema is enabled),
     * usage metrics, and terminal completion events.
     */
    fun generateStream(
        prompt: String,
        systemPrompt: String = "",
        history: List<ChatTurn> = emptyList(),
        grammarGbnf: String? = null,
        detectToolCalls: Boolean = grammarGbnf != null,
        temperature: Float = 0.7f,
        maxTokens: Int = 1024,
    ): Flow<AgentEvent> = callbackFlow {
        val builder = StringBuffer()
        var lastError: String? = null

        val callback = object : LlamaStreamCallback {
            override fun onToken(token: String) {
                builder.append(token)
                trySend(AgentEvent.TokenChunk(token))
            }

            override fun onMetrics(promptTokens: Int, generatedTokens: Int, elapsedMs: Long) {
                trySend(
                    AgentEvent.UsageMetrics(
                        promptTokens = promptTokens,
                        generatedTokens = generatedTokens,
                        elapsedMs = elapsedMs,
                    ),
                )
            }

            override fun onError(message: String) {
                lastError = message
            }
        }

        val code = try {
            withContext(dispatcher) {
                bridge.generateStream(
                    prompt = prompt,
                    systemPrompt = systemPrompt,
                    history = history,
                    grammarGbnf = grammarGbnf,
                    temperature = temperature,
                    maxTokens = maxTokens,
                    callback = callback,
                )
            }
        } catch (_: CancellationException) {
            bridge.abortGeneration()
            trySend(AgentEvent.Completed(fullText = builder.toString(), aborted = true))
            close()
            return@callbackFlow
        }

        val fullText = builder.toString()
        if (detectToolCalls && code == LlamaJniBridge.STATUS_OK) {
            val visibleOnly = com.example.ui.chat.ThinkStreamReducer.parseComplete(fullText).visibleAnswer
            ToolCallGrammar.parseToolCallProposal(visibleOnly)?.let { proposal ->
                trySend(proposal)
            }
        }

        trySend(
            AgentEvent.Completed(
                fullText = fullText,
                aborted = code == LlamaJniBridge.ERR_ABORTED,
                errorMessage = when {
                    code == LlamaJniBridge.STATUS_OK -> null
                    code == LlamaJniBridge.ERR_ABORTED -> null
                    lastError != null -> lastError
                    code == LlamaJniBridge.ERR_NOT_LOADED -> "No local model is currently loaded."
                    code == LlamaJniBridge.ERR_GRAMMAR -> "Invalid GBNF grammar."
                    else -> "Native generation exited with code $code."
                },
            ),
        )
        close()

        awaitClose {
            bridge.abortGeneration()
        }
    }.flowOn(dispatcher)

    companion object {
        const val DEFAULT_CONTEXT_SIZE = 4096
        const val MIN_CONTEXT_SIZE = 512
        const val DEFAULT_GPU_LAYERS = 16

        fun clampContextSizeForDevice(
            requestedCtx: Int,
            totalMemGb: Float,
            availMemGb: Float = Float.POSITIVE_INFINITY,
            modelSizeGb: Float = 0f,
        ): Int {
            val baseMax = when {
                totalMemGb <= 0f -> 4096
                totalMemGb <= 5.5f -> 2048
                totalMemGb <= 8.5f -> 4096
                else -> 8192
            }
            val modelMax = when {
                modelSizeGb >= 4.0f -> 2048
                modelSizeGb >= 2.0f -> 4096
                else -> baseMax
            }
            val availMax = when {
                availMemGb < 3.0f -> 2048
                availMemGb < 5.0f -> 4096
                else -> baseMax
            }
            val maxSafeCtx = minOf(baseMax, modelMax, availMax)
            return requestedCtx.coerceIn(MIN_CONTEXT_SIZE, maxSafeCtx)
        }
    }
}
