package com.chumpautomation.forgepal.theforge.compiler

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Dedicated `:compiler` process Service isolating heavy compilation memory spikes
 * from the main ForgePal UI process.
 */
class ApkCompilerService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val isBuilding = AtomicBoolean(false)
    private val activeBuildId = AtomicReference<String?>(null)
    private val activeJob = AtomicReference<Job?>(null)
    private val isBound = AtomicBoolean(false)

    private val idleStopRunnable = Runnable {
        if (!isBound.get() && !isBuilding.get()) {
            stopSelf()
        }
    }

    private val incomingHandler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            val replyTo = msg.replyTo
            when (msg.what) {
                ApkCompilerProtocol.MSG_START_BUILD -> {
                    val request = ApkCompilerProtocol.decodeStartBuild(msg.data)
                    if (request == null) {
                        sendResult(
                            replyTo,
                            CompilerBuildResult(
                                buildId = "unknown",
                                success = false,
                                exitCode = -1,
                                errorSummary = "Invalid compiler build request payload.",
                            ),
                        )
                        return
                    }
                    startBuild(request, replyTo)
                }
                ApkCompilerProtocol.MSG_CANCEL_BUILD -> {
                    val buildId = ApkCompilerProtocol.decodeBuildId(msg.data)
                    if (buildId == null || buildId == activeBuildId.get()) {
                        activeJob.getAndSet(null)?.cancel()
                    }
                }
                ApkCompilerProtocol.MSG_CLEANUP -> {
                    performCleanup()
                }
                ApkCompilerProtocol.MSG_BOOTSTRAP_DEX -> {
                    startBootstrapDex(replyTo)
                }
                else -> super.handleMessage(msg)
            }
        }
    }

    private val messenger = Messenger(incomingHandler)

    override fun onBind(intent: Intent?): IBinder {
        isBound.set(true)
        mainHandler.removeCallbacks(idleStopRunnable)
        return messenger.binder
    }

    override fun onUnbind(intent: Intent?): Boolean {
        isBound.set(false)
        scheduleIdleStop()
        return false
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(idleStopRunnable)
        activeJob.getAndSet(null)?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startBuild(request: CompilerBuildRequest, replyTo: Messenger?) {
        if (!isBuilding.compareAndSet(false, true)) {
            sendResult(
                replyTo,
                CompilerBuildResult(
                    buildId = request.buildId,
                    success = false,
                    exitCode = -2,
                    errorSummary = "Compiler service is busy running build '${activeBuildId.get().orEmpty()}'.",
                ),
            )
            return
        }
        activeBuildId.set(request.buildId)
        mainHandler.removeCallbacks(idleStopRunnable)

        val job = serviceScope.launch {
            try {
                val executor = buildExecutorProvider?.invoke(this@ApkCompilerService)
                    ?: defaultPipelineExecutor()
                val result = executor(
                    request,
                    { stageIdx, totalStages, stageName, message ->
                        sendMessageSafe(
                            replyTo,
                            Message.obtain(null, ApkCompilerProtocol.MSG_STAGE_PROGRESS).apply {
                                data = ApkCompilerProtocol.encodeStageProgress(
                                    request.buildId,
                                    stageIdx,
                                    totalStages,
                                    stageName,
                                    message,
                                )
                            },
                        )
                    },
                    { line, isErr ->
                        sendMessageSafe(
                            replyTo,
                            Message.obtain(null, ApkCompilerProtocol.MSG_LOG_LINE).apply {
                                data = ApkCompilerProtocol.encodeLogLine(request.buildId, line, isErr)
                            },
                        )
                    },
                )
                sendResult(replyTo, result)
            } catch (t: Throwable) {
                sendResult(
                    replyTo,
                    CompilerBuildResult(
                        buildId = request.buildId,
                        success = false,
                        exitCode = -1,
                        errorSummary = t.message ?: t.javaClass.simpleName,
                        rawLog = t.stackTraceToString().take(4000),
                    ),
                )
            } finally {
                activeBuildId.set(null)
                activeJob.set(null)
                isBuilding.set(false)
                performCleanup()
                if (!isBound.get()) scheduleIdleStop()
            }
        }
        activeJob.set(job)
    }

    private fun startBootstrapDex(replyTo: Messenger?) {
        val buildId = ApkCompilerProtocol.DEX_BOOTSTRAP_BUILD_ID
        if (!isBuilding.compareAndSet(false, true)) {
            sendResult(
                replyTo,
                CompilerBuildResult(
                    buildId = buildId,
                    success = false,
                    exitCode = -2,
                    errorSummary = "Compiler service is busy running build '${activeBuildId.get().orEmpty()}'.",
                ),
            )
            return
        }
        activeBuildId.set(buildId)
        mainHandler.removeCallbacks(idleStopRunnable)

        val job = serviceScope.launch {
            val startedAt = System.currentTimeMillis()
            val logBuf = StringBuilder()
            fun emitLog(line: String, isErr: Boolean = false) {
                logBuf.appendLine(line)
                sendMessageSafe(
                    replyTo,
                    Message.obtain(null, ApkCompilerProtocol.MSG_LOG_LINE).apply {
                        data = ApkCompilerProtocol.encodeLogLine(buildId, line, isErr)
                    },
                )
            }
            fun emitProgress(stageIdx: Int, total: Int, stageName: String, message: String) {
                sendMessageSafe(
                    replyTo,
                    Message.obtain(null, ApkCompilerProtocol.MSG_STAGE_PROGRESS).apply {
                        data = ApkCompilerProtocol.encodeStageProgress(buildId, stageIdx, total, stageName, message)
                    },
                )
            }

            try {
                val override = dexBootstrapExecutorProvider
                if (override != null) {
                    val result = override(this@ApkCompilerService, ::emitProgress, ::emitLog)
                    sendResult(replyTo, result)
                    return@launch
                }

                val mgr = CompilerToolchainManager(this@ApkCompilerService)
                val pending = mgr.pendingDexArtifacts()
                if (pending.isEmpty()) {
                    emitLog("All downloaded compiler JARs are already DEX-optimized.")
                    sendResult(
                        replyTo,
                        CompilerBuildResult(
                            buildId = buildId,
                            success = true,
                            exitCode = 0,
                            rawLog = logBuf.toString(),
                            durationMs = System.currentTimeMillis() - startedAt,
                        ),
                    )
                    return@launch
                }

                val root = mgr.toolchainRootDir()
                val totalArtifacts = pending.size
                pending.forEachIndexed { idx, (spec, jarFile) ->
                    val dexOut = CompilerToolchainManager.dexFileFor(root, spec.relativePath)
                    emitProgress(idx + 1, totalArtifacts, "dex_bootstrap", "Optimizing ${spec.id} (${idx + 1}/$totalArtifacts)...")
                    emitLog("Sharded DEX bootstrap: ${jarFile.name} -> ${dexOut.name}")
                    val res = mgr.bootstrapDexArtifact(
                        inputJar = jarFile,
                        outputDexJar = dexOut,
                        isCancelled = { activeJob.get()?.isCancelled == true },
                        onShardProgress = { done, total ->
                            emitProgress(idx + 1, totalArtifacts, "dex_bootstrap", "Optimizing ${spec.id}: shard $done/$total")
                        },
                    )
                    if (res.isFailure) {
                        val err = res.exceptionOrNull()
                        val msg = err?.message ?: "DEX bootstrap failed for ${spec.id}"
                        emitLog(msg, true)
                        sendResult(
                            replyTo,
                            CompilerBuildResult(
                                buildId = buildId,
                                success = false,
                                exitCode = -1,
                                errorSummary = msg,
                                rawLog = logBuf.toString(),
                                durationMs = System.currentTimeMillis() - startedAt,
                            ),
                        )
                        return@launch
                    }
                    emitLog("Optimized ${dexOut.name} (${dexOut.length()} bytes)")
                }

                sendResult(
                    replyTo,
                    CompilerBuildResult(
                        buildId = buildId,
                        success = true,
                        exitCode = 0,
                        rawLog = logBuf.toString(),
                        durationMs = System.currentTimeMillis() - startedAt,
                    ),
                )
            } catch (t: Throwable) {
                emitLog(t.message ?: t.javaClass.simpleName, true)
                sendResult(
                    replyTo,
                    CompilerBuildResult(
                        buildId = buildId,
                        success = false,
                        exitCode = -1,
                        errorSummary = t.message ?: t.javaClass.simpleName,
                        rawLog = logBuf.toString(),
                        durationMs = System.currentTimeMillis() - startedAt,
                    ),
                )
            } finally {
                activeBuildId.set(null)
                activeJob.set(null)
                isBuilding.set(false)
                performCleanup()
                if (!isBound.get()) scheduleIdleStop()
            }
        }
        activeJob.set(job)
    }

    private fun performCleanup() {
        runCatching {
            val tmpDir = File(cacheDir, COMPILER_TMP_DIR)
            if (tmpDir.exists()) tmpDir.deleteRecursively()
        }
        System.gc()
    }

    private fun scheduleIdleStop() {
        mainHandler.removeCallbacks(idleStopRunnable)
        mainHandler.postDelayed(idleStopRunnable, IDLE_SELF_STOP_MS)
    }

    private fun sendResult(replyTo: Messenger?, result: CompilerBuildResult) {
        sendMessageSafe(
            replyTo,
            Message.obtain(null, ApkCompilerProtocol.MSG_BUILD_RESULT).apply {
                data = ApkCompilerProtocol.encodeBuildResult(result)
            },
        )
    }

    private fun sendMessageSafe(target: Messenger?, message: Message) {
        if (target == null) return
        runCatching { target.send(message) }
    }

    private fun defaultPipelineExecutor(): CompilerBuildExecutor {
        val toolchainManager = CompilerToolchainManager(this)
        val releaseKeystoreStore = ReleaseKeystoreStore(this)
        val keysDir = File(filesDir, "compiler_keys")
        val tmpParent = File(cacheDir, COMPILER_TMP_DIR)
        val pipeline = OnDeviceApkPipeline(
            toolchainManager = toolchainManager,
            releaseKeystoreStore = releaseKeystoreStore,
            keysDir = keysDir,
            tmpParentDir = tmpParent,
        )
        val nativeLibDir = File(applicationInfo.nativeLibraryDir.orEmpty())
        return { request, onProgress, onLogLine ->
            pipeline.execute(
                request = request,
                nativeLibDir = nativeLibDir,
                onProgress = onProgress,
                onLogLine = onLogLine,
            )
        }
    }

    companion object {
        const val COMPILER_TMP_DIR = "compiler_tmp"
        const val IDLE_SELF_STOP_MS = 30_000L

        @Volatile
        var buildExecutorProvider: ((Service) -> CompilerBuildExecutor)? = null

        @Volatile
        var dexBootstrapExecutorProvider: (
            suspend (
                service: Service,
                onProgress: (Int, Int, String, String) -> Unit,
                onLogLine: (String, Boolean) -> Unit,
            ) -> CompilerBuildResult
        )? = null
    }
}

typealias CompilerBuildExecutor = suspend (
    request: CompilerBuildRequest,
    onProgress: (stageIndex: Int, totalStages: Int, stageName: String, message: String) -> Unit,
    onLogLine: (line: String, isError: Boolean) -> Unit,
) -> CompilerBuildResult
