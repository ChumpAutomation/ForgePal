package com.chumpautomation.forgepal.theforge.verify

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.chumpautomation.forgepal.theforge.ForgeContract
import com.chumpautomation.forgepal.theforge.ForgeWorkspacePaths
import com.chumpautomation.forgepal.theforge.data.ForgeIsolatedStore
import com.chumpautomation.forgepal.theforge.data.ForgeWorkspaceStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

enum class VerifyTransport {
    ON_DEVICE_COMPILER,
    BYO_REMOTE_SANDBOX,
    TERMUX_LOCAL,
    GITHUB_ACTIONS,
    PASTED_LOG,
}

data class VerifyOutcome(
    val success: Boolean,
    val exitCode: Int,
    val rawLog: String,
    val transportUsed: VerifyTransport,
)

class ForgeVerifyRunner(
    private val context: Context,
    private val storage: ForgeWorkspaceStorage,
    private val store: ForgeIsolatedStore,
    private val onGitHubPushAndDispatch: (suspend (workspaceTree: File, buildCommand: String) -> Result<String>)? = null,
    private val onOnDeviceCompile: (suspend (workspaceId: String, contract: ForgeContract) -> VerifyOutcome)? = null,
    private val onByoSandboxCompile: (suspend (workspaceId: String, contract: ForgeContract) -> VerifyOutcome)? = null,
) {
    private val appContext = context.applicationContext

    suspend fun verifyWorkspace(
        workspaceId: String,
        contract: ForgeContract,
        transport: VerifyTransport,
        pastedLog: String? = null,
    ): VerifyOutcome = withContext(Dispatchers.IO) {
        when (transport) {
            VerifyTransport.ON_DEVICE_COMPILER -> onOnDeviceCompile?.invoke(workspaceId, contract)
                ?: VerifyOutcome(false, -1, "On-device compiler hook not configured.", transport)
            VerifyTransport.BYO_REMOTE_SANDBOX -> onByoSandboxCompile?.invoke(workspaceId, contract)
                ?: VerifyOutcome(false, -1, "BYO Remote Cloud Sandbox is not configured.", transport)
            VerifyTransport.PASTED_LOG -> verifyPastedLog(workspaceId, pastedLog)
            VerifyTransport.TERMUX_LOCAL -> verifyTermuxLocal(workspaceId, contract)
            VerifyTransport.GITHUB_ACTIONS -> verifyGitHubActions(workspaceId, contract)
        }
    }

    private fun verifyPastedLog(
        workspaceId: String,
        pastedLog: String?,
    ): VerifyOutcome {
        val effectiveLog = (pastedLog ?: storage.loadBuildErrors(workspaceId)).orEmpty()
        val success = effectiveLog.isBlank()
        storage.saveBuildErrors(workspaceId, effectiveLog)
        return VerifyOutcome(
            success = success,
            exitCode = if (success) 0 else 1,
            rawLog = effectiveLog,
            transportUsed = VerifyTransport.PASTED_LOG,
        )
    }

    private suspend fun verifyTermuxLocal(
        workspaceId: String,
        contract: ForgeContract,
    ): VerifyOutcome {
        if (!isTermuxInstalled()) {
            val msg = "Termux ($TERMUX_PACKAGE) is not installed on this device."
            storage.saveBuildErrors(workspaceId, msg)
            return VerifyOutcome(
                success = false,
                exitCode = -1,
                rawLog = msg,
                transportUsed = VerifyTransport.TERMUX_LOCAL,
            )
        }

        if (contract.buildCommand.isBlank()) {
            val msg = "Contract buildCommand is blank; cannot execute local Termux build."
            storage.saveBuildErrors(workspaceId, msg)
            return VerifyOutcome(
                success = false,
                exitCode = -1,
                rawLog = msg,
                transportUsed = VerifyTransport.TERMUX_LOCAL,
            )
        }

        val safeWorkspaceId = ForgeWorkspacePaths.sanitizeWorkspaceId(workspaceId)
        val stageDir = appContext.getExternalFilesDir("forge_stage/$safeWorkspaceId")
        if (stageDir == null) {
            val msg = "External staging directory is unavailable on this device."
            storage.saveBuildErrors(workspaceId, msg)
            return VerifyOutcome(
                success = false,
                exitCode = -1,
                rawLog = msg,
                transportUsed = VerifyTransport.TERMUX_LOCAL,
            )
        }

        val treeDir = storage.getTreeDirectory(safeWorkspaceId)
        stageTreeDirectory(sourceTree = treeDir, stageDir = stageDir)

        val exitCodeFile = File(stageDir, EXIT_CODE_FILE_NAME)
        val resultLogFile = File(stageDir, RESULT_LOG_FILE_NAME)
        val stagePathEscaped = escapeDoubleQuotedBash(stageDir.absolutePath)
        val shellCommand =
            "cd \"$stagePathEscaped\" && ${contract.buildCommand} > $RESULT_LOG_FILE_NAME 2>&1; echo \$? > $EXIT_CODE_FILE_NAME"

        val intent = Intent(ACTION_TERMUX_RUN_COMMAND).apply {
            component = ComponentName(TERMUX_PACKAGE, TERMUX_RUN_COMMAND_SERVICE)
            putExtra(EXTRA_COMMAND_PATH, TERMUX_BASH_PATH)
            putExtra(EXTRA_ARGUMENTS, arrayOf("-c", shellCommand))
            putExtra(EXTRA_WORKDIR, stageDir.absolutePath)
            putExtra(EXTRA_BACKGROUND, true)
        }

        val launchError = runCatching {
            appContext.startForegroundService(intent)
        }.exceptionOrNull()

        if (launchError != null) {
            val msg = when (launchError) {
                is SecurityException ->
                    "Termux RUN_COMMAND permission denied. Grant com.termux.permission.RUN_COMMAND and set allow-external-apps=true in ~/.termux/termux.properties."
                else ->
                    "Failed to launch Termux RunCommandService (${launchError.javaClass.simpleName}): ${launchError.message.orEmpty()}"
            }
            storage.saveBuildErrors(safeWorkspaceId, msg)
            return VerifyOutcome(
                success = false,
                exitCode = -1,
                rawLog = msg,
                transportUsed = VerifyTransport.TERMUX_LOCAL,
            )
        }

        val deadlineMs = System.currentTimeMillis() + TERMUX_TIMEOUT_MS
        while (System.currentTimeMillis() < deadlineMs) {
            coroutineContext.ensureActive()
            if (exitCodeFile.exists() && exitCodeFile.isFile) {
                val parsedExit = runCatching {
                    exitCodeFile.readText(Charsets.UTF_8).trim().toIntOrNull()
                }.getOrNull()
                if (parsedExit != null) {
                    val rawLog = readLogSafe(resultLogFile)
                    storage.saveBuildErrors(safeWorkspaceId, rawLog)
                    return VerifyOutcome(
                        success = parsedExit == 0,
                        exitCode = parsedExit,
                        rawLog = rawLog,
                        transportUsed = VerifyTransport.TERMUX_LOCAL,
                    )
                }
            }
            delay(POLL_INTERVAL_MS)
        }

        val partialLog = readLogSafe(resultLogFile)
        val timeoutMessage = buildString {
            append("Termux verification timed out after ${TERMUX_TIMEOUT_MS / 1000L}s. ")
            append("Ensure allow-external-apps=true is enabled in ~/.termux/termux.properties and Termux background execution is allowed.")
            if (partialLog.isNotBlank()) {
                append("\n\nPartial build output:\n")
                append(partialLog)
            }
        }
        storage.saveBuildErrors(safeWorkspaceId, timeoutMessage)
        return VerifyOutcome(
            success = false,
            exitCode = -1,
            rawLog = timeoutMessage,
            transportUsed = VerifyTransport.TERMUX_LOCAL,
        )
    }

    private suspend fun verifyGitHubActions(
        workspaceId: String,
        contract: ForgeContract,
    ): VerifyOutcome {
        val gate = store.gateState.value
        if (!gate.isEnabled ||
            gate.disclaimerAcceptedVersion < 1 ||
            gate.activeProvider == com.chumpautomation.forgepal.theforge.data.ForgeProvider.LOCAL_ONLY
        ) {
            val msg = "AIR_GAP_BLOCKED: Enable Hybrid Mode with a cloud provider before dispatching GitHub Actions."
            storage.saveBuildErrors(workspaceId, msg)
            return VerifyOutcome(
                success = false,
                exitCode = -1,
                rawLog = msg,
                transportUsed = VerifyTransport.GITHUB_ACTIONS,
            )
        }

        val hook = onGitHubPushAndDispatch
        if (hook == null) {
            val msg = "GitHub Actions verification hook is not configured."
            storage.saveBuildErrors(workspaceId, msg)
            return VerifyOutcome(
                success = false,
                exitCode = -1,
                rawLog = msg,
                transportUsed = VerifyTransport.GITHUB_ACTIONS,
            )
        }

        val treeDir = storage.getTreeDirectory(workspaceId)
        val result = try {
            hook(treeDir, contract.buildCommand)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }

        return result.fold(
            onSuccess = { log ->
                storage.saveBuildErrors(workspaceId, log)
                VerifyOutcome(
                    success = true,
                    exitCode = 0,
                    rawLog = log,
                    transportUsed = VerifyTransport.GITHUB_ACTIONS,
                )
            },
            onFailure = { err ->
                val errorLog = err.message?.takeIf { it.isNotBlank() }
                    ?: "GitHub Actions verification failed (${err.javaClass.simpleName})."
                storage.saveBuildErrors(workspaceId, errorLog)
                VerifyOutcome(
                    success = false,
                    exitCode = 1,
                    rawLog = errorLog,
                    transportUsed = VerifyTransport.GITHUB_ACTIONS,
                )
            },
        )
    }

    private fun isTermuxInstalled(): Boolean {
        val pm = appContext.packageManager
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(TERMUX_PACKAGE, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(TERMUX_PACKAGE, 0)
            }
            true
        }.getOrDefault(false)
    }

    private fun stageTreeDirectory(sourceTree: File, stageDir: File) {
        if (stageDir.exists()) {
            stageDir.deleteRecursively()
        }
        stageDir.mkdirs()
        if (sourceTree.exists() && sourceTree.isDirectory) {
            sourceTree.copyRecursively(target = stageDir, overwrite = true)
        }
        File(stageDir, EXIT_CODE_FILE_NAME).delete()
        File(stageDir, RESULT_LOG_FILE_NAME).delete()
    }

    private fun readLogSafe(logFile: File): String {
        if (!logFile.exists() || !logFile.isFile) return ""
        return runCatching { logFile.readText(Charsets.UTF_8) }.getOrDefault("")
    }

    private fun escapeDoubleQuotedBash(value: String): String {
        return value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("$", "\\$")
            .replace("`", "\\`")
    }

    companion object {
        private const val TERMUX_PACKAGE = "com.termux"
        private const val TERMUX_RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
        private const val ACTION_TERMUX_RUN_COMMAND = "com.termux.RUN_COMMAND"
        private const val TERMUX_BASH_PATH = "/data/data/com.termux/files/usr/bin/bash"

        private const val EXTRA_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
        private const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
        private const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
        private const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"

        private const val RESULT_LOG_FILE_NAME = "build_result.log"
        private const val EXIT_CODE_FILE_NAME = "build_exit.code"

        private const val TERMUX_TIMEOUT_MS = 180_000L
        private const val POLL_INTERVAL_MS = 500L
    }
}
