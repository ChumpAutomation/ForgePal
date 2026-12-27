package com.chumpautomation.forgepal.theforge.orchestrator

import com.chumpautomation.forgepal.theforge.CompilerDiagnostic
import com.chumpautomation.forgepal.theforge.verify.VerifyTransport
import com.example.data.local.entity.ForgeCheckpointEntity
import com.example.data.local.entity.ForgePatchEntity
import kotlinx.serialization.Serializable

@Serializable
enum class OrchestratorStage {
    ARCHITECT,
    BUILDER,
    AUDITOR,
    COMPILE,
    FIX,
    COMPLETED,
    FAILED,
    PAUSED,
    CANCELLED,
}

@Serializable
enum class SigningMode {
    DEBUG_AUTO,
    RELEASE_USER_KEYSTORE,
}

data class ForgeRunConfig(
    val workspaceId: String,
    val projectName: String,
    val userPrompt: String,
    val roleBackends: Map<AgentRole, RoleBackendConfig>,
    val verifyTransport: VerifyTransport,
    val signingMode: SigningMode = SigningMode.DEBUG_AUTO,
    val enableAutoFixLoop: Boolean = true,
    val maxAutoFixRetries: Int = 3,
)

data class OrchestratorCompileRequest(
    val runId: String,
    val workspaceId: String,
    val attemptNumber: Int,
    val transport: VerifyTransport,
    val signingMode: SigningMode,
)

data class OrchestratorCompileResult(
    val success: Boolean,
    val exitCode: Int,
    val rawLog: String,
    val outputApkPath: String? = null,
    val diagnostics: List<CompilerDiagnostic> = emptyList(),
)

fun interface CompileTransportDispatcher {
    suspend fun compile(
        request: OrchestratorCompileRequest,
        onProgress: (percent: Int, message: String) -> Unit,
        onLogLine: (line: String, isError: Boolean) -> Unit,
    ): OrchestratorCompileResult
}

data class AgentLogEntry(
    val timestampEpochMs: Long,
    val stage: OrchestratorStage,
    val message: String,
    val isError: Boolean = false,
)

data class ForgeExecutionUiState(
    val runId: String? = null,
    val workspaceId: String = "",
    val projectName: String = "",
    val currentStage: OrchestratorStage = OrchestratorStage.ARCHITECT,
    val status: String = "IDLE",
    val isRunning: Boolean = false,
    val enableAutoFixLoop: Boolean = true,
    val maxAutoFixRetries: Int = 3,
    val retryCount: Int = 0,
    val compileProgressPercent: Int = 0,
    val compileProgressMessage: String = "",
    val elapsedMs: Long = 0L,
    val totalPromptTokens: Long = 0L,
    val totalCompletionTokens: Long = 0L,
    val estimatedCostUsd: Double = 0.0,
    val roleBackends: Map<AgentRole, RoleBackendConfig> = defaultRoleBackends(),
    val verifyTransport: VerifyTransport = VerifyTransport.ON_DEVICE_COMPILER,
    val signingMode: SigningMode = SigningMode.DEBUG_AUTO,
    val checkpoints: List<ForgeCheckpointEntity> = emptyList(),
    val diagnostics: List<CompilerDiagnostic> = emptyList(),
    val patches: List<ForgePatchEntity> = emptyList(),
    val logs: List<AgentLogEntry> = emptyList(),
    val outputApkPath: String? = null,
    val lastErrorSummary: String? = null,
    val requiresFullGradleEscalation: Boolean = false,
    val escalationReasons: List<String> = emptyList(),
)

fun defaultRoleBackends(): Map<AgentRole, RoleBackendConfig> = mapOf(
    AgentRole.ARCHITECT to RoleBackendConfig.LocalGguf(),
    AgentRole.BUILDER to RoleBackendConfig.LocalGguf(),
    AgentRole.AUDITOR to RoleBackendConfig.LocalGguf(),
    AgentRole.PATCHER to RoleBackendConfig.LocalGguf(),
)
