package com.chumpautomation.forgepal.theforge.compiler

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicReference

/**
 * Main-process client that binds to [ApkCompilerService] inside `:compiler` over Messenger IPC.
 * Immediately fails any active build if `:compiler` crashes or is OOM-killed so callers never hang.
 */
class ApkCompilerClient(
    context: Context,
    private val bindOverride: ((Intent, ServiceConnection, Int) -> Boolean)? = null,
    private val unbindOverride: ((ServiceConnection) -> Unit)? = null,
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mutex = Mutex()

    @Volatile
    private var serviceMessenger: Messenger? = null

    @Volatile
    private var isBound: Boolean = false

    private val activeBuildId = AtomicReference<String?>(null)
    private val activeDeferred = AtomicReference<CompletableDeferred<CompilerBuildResult>?>(null)
    private val activeProgressCb = AtomicReference<((Int, Int, String, String) -> Unit)?>(null)
    private val activeLogCb = AtomicReference<((String, Boolean) -> Unit)?>(null)

    private var pendingBindDeferred: CompletableDeferred<Messenger>? = null

    private val idleUnbindRunnable = Runnable {
        if (activeDeferred.get() == null) {
            unbindNow()
        }
    }

    private val replyHandler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                ApkCompilerProtocol.MSG_STAGE_PROGRESS -> {
                    val payload = ApkCompilerProtocol.decodeStageProgress(msg.data) ?: return
                    if (payload.buildId == activeBuildId.get()) {
                        activeProgressCb.get()?.invoke(
                            payload.stageIndex,
                            payload.totalStages,
                            payload.stageName,
                            payload.message,
                        )
                    }
                }
                ApkCompilerProtocol.MSG_LOG_LINE -> {
                    val payload = ApkCompilerProtocol.decodeLogLine(msg.data) ?: return
                    if (payload.buildId == activeBuildId.get()) {
                        activeLogCb.get()?.invoke(payload.line, payload.isError)
                    }
                }
                ApkCompilerProtocol.MSG_BUILD_RESULT -> {
                    val result = ApkCompilerProtocol.decodeBuildResult(msg.data) ?: return
                    if (result.buildId == activeBuildId.get()) {
                        activeDeferred.getAndSet(null)?.complete(result)
                    }
                }
                else -> super.handleMessage(msg)
            }
        }
    }

    private val replyMessenger = Messenger(replyHandler)

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val remote = service?.let { Messenger(it) }
            serviceMessenger = remote
            isBound = remote != null
            if (remote != null) {
                pendingBindDeferred?.complete(remote)
            } else {
                pendingBindDeferred?.completeExceptionally(IllegalStateException("Null binder from :compiler service"))
            }
            pendingBindDeferred = null
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            serviceMessenger = null
            isBound = false
            pendingBindDeferred?.completeExceptionally(
                IllegalStateException("Compiler service disconnected before finishing bind."),
            )
            pendingBindDeferred = null

            val buildId = activeBuildId.getAndSet(null)
            val deferred = activeDeferred.getAndSet(null)
            if (deferred != null && !deferred.isCompleted) {
                deferred.complete(
                    CompilerBuildResult(
                        buildId = buildId.orEmpty(),
                        success = false,
                        exitCode = -1,
                        errorSummary = OOM_DISCONNECT_MESSAGE,
                        rawLog = OOM_DISCONNECT_MESSAGE,
                    ),
                )
            }
        }
    }

    suspend fun compile(
        request: CompilerBuildRequest,
        onProgress: (stageIndex: Int, totalStages: Int, stageName: String, message: String) -> Unit,
        onLogLine: (line: String, isError: Boolean) -> Unit,
    ): CompilerBuildResult = mutex.withLock {
        mainHandler.removeCallbacks(idleUnbindRunnable)
        val resultDeferred = CompletableDeferred<CompilerBuildResult>()
        activeBuildId.set(request.buildId)
        activeDeferred.set(resultDeferred)
        activeProgressCb.set(onProgress)
        activeLogCb.set(onLogLine)

        try {
            val remote = ensureBound()
            val msg = Message.obtain(null, ApkCompilerProtocol.MSG_START_BUILD).apply {
                replyTo = replyMessenger
                data = ApkCompilerProtocol.encodeStartBuild(request)
            }
            remote.send(msg)
            resultDeferred.await()
        } catch (t: Throwable) {
            if (!resultDeferred.isCompleted) {
                CompilerBuildResult(
                    buildId = request.buildId,
                    success = false,
                    exitCode = -1,
                    errorSummary = t.message ?: OOM_DISCONNECT_MESSAGE,
                    rawLog = t.message ?: OOM_DISCONNECT_MESSAGE,
                )
            } else {
                resultDeferred.await()
            }
        } finally {
            activeBuildId.set(null)
            activeDeferred.set(null)
            activeProgressCb.set(null)
            activeLogCb.set(null)
            scheduleIdleUnbind()
        }
    }

    suspend fun bootstrapToolchainDex(
        onProgress: (stageIndex: Int, totalStages: Int, stageName: String, message: String) -> Unit = { _, _, _, _ -> },
        onLogLine: (line: String, isError: Boolean) -> Unit = { _, _ -> },
    ): CompilerBuildResult = mutex.withLock {
        val buildId = ApkCompilerProtocol.DEX_BOOTSTRAP_BUILD_ID
        mainHandler.removeCallbacks(idleUnbindRunnable)
        val resultDeferred = CompletableDeferred<CompilerBuildResult>()
        activeBuildId.set(buildId)
        activeDeferred.set(resultDeferred)
        activeProgressCb.set(onProgress)
        activeLogCb.set(onLogLine)

        try {
            val remote = ensureBound()
            val msg = Message.obtain(null, ApkCompilerProtocol.MSG_BOOTSTRAP_DEX).apply {
                replyTo = replyMessenger
                data = ApkCompilerProtocol.encodeCancelBuild(buildId)
            }
            remote.send(msg)
            resultDeferred.await()
        } catch (t: Throwable) {
            if (!resultDeferred.isCompleted) {
                CompilerBuildResult(
                    buildId = buildId,
                    success = false,
                    exitCode = -1,
                    errorSummary = t.message ?: OOM_DISCONNECT_MESSAGE,
                    rawLog = t.message ?: OOM_DISCONNECT_MESSAGE,
                )
            } else {
                resultDeferred.await()
            }
        } finally {
            activeBuildId.set(null)
            activeDeferred.set(null)
            activeProgressCb.set(null)
            activeLogCb.set(null)
            scheduleIdleUnbind()
        }
    }

    fun cancelBuild(buildId: String) {
        val remote = serviceMessenger ?: return
        runCatching {
            remote.send(
                Message.obtain(null, ApkCompilerProtocol.MSG_CANCEL_BUILD).apply {
                    data = ApkCompilerProtocol.encodeCancelBuild(buildId)
                },
            )
        }
    }

    fun requestCleanup() {
        val remote = serviceMessenger ?: return
        runCatching {
            remote.send(Message.obtain(null, ApkCompilerProtocol.MSG_CLEANUP))
        }
    }

    fun scheduleIdleUnbind(delayMs: Long = DEFAULT_IDLE_UNBIND_MS) {
        mainHandler.removeCallbacks(idleUnbindRunnable)
        mainHandler.postDelayed(idleUnbindRunnable, delayMs)
    }

    fun unbindNow() {
        mainHandler.removeCallbacks(idleUnbindRunnable)
        if (isBound) {
            isBound = false
            serviceMessenger = null
            runCatching {
                if (unbindOverride != null) {
                    unbindOverride.invoke(serviceConnection)
                } else {
                    appContext.unbindService(serviceConnection)
                }
            }
        }
    }

    internal fun simulateServiceDisconnectForTests() {
        serviceConnection.onServiceDisconnected(ComponentName(appContext.packageName, "ApkCompilerService"))
    }

    private suspend fun ensureBound(): Messenger {
        serviceMessenger?.let { return it }
        val deferred = CompletableDeferred<Messenger>()
        pendingBindDeferred = deferred
        val intent = Intent(appContext, ApkCompilerService::class.java)
        val ok = if (bindOverride != null) {
            bindOverride.invoke(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        } else {
            appContext.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        }
        if (!ok) {
            pendingBindDeferred = null
            throw IllegalStateException("Failed to bind to isolated :compiler service.")
        }
        return deferred.await()
    }

    companion object {
        const val DEFAULT_IDLE_UNBIND_MS = 30_000L
        const val OOM_DISCONNECT_MESSAGE =
            "The isolated :compiler process disconnected mid-build (likely out of memory / OOM kill). " +
                "Close background apps, run memory cleanup, or escalate this build to your BYO Remote Cloud Sandbox."
    }
}
