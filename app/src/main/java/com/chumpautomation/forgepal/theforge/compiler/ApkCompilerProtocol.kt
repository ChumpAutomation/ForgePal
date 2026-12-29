package com.chumpautomation.forgepal.theforge.compiler

import android.os.Bundle
import com.chumpautomation.forgepal.theforge.CompilerDiagnostic
import com.chumpautomation.forgepal.theforge.orchestrator.SigningMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
data class CompilerBuildRequest(
    val buildId: String,
    val workspaceDir: String,
    val outputApkPath: String,
    val applicationId: String,
    val minSdk: Int = 26,
    val targetSdk: Int = 36,
    val composeEnabled: Boolean = true,
    val signingMode: SigningMode = SigningMode.DEBUG_AUTO,
)

@Serializable
data class CompilerBuildResult(
    val buildId: String,
    val success: Boolean,
    val exitCode: Int,
    val apkPath: String? = null,
    val errorSummary: String? = null,
    val rawLog: String = "",
    val diagnostics: List<CompilerDiagnostic> = emptyList(),
    val durationMs: Long = 0L,
)

object ApkCompilerProtocol {
    const val MSG_START_BUILD = 1001
    const val MSG_CANCEL_BUILD = 1002
    const val MSG_CLEANUP = 1003
    const val MSG_BOOTSTRAP_DEX = 1004

    const val MSG_STAGE_PROGRESS = 2001
    const val MSG_LOG_LINE = 2002
    const val MSG_BUILD_RESULT = 2003

    const val DEX_BOOTSTRAP_BUILD_ID = "dex_bootstrap"

    private const val KEY_REQUEST_JSON = "request_json"
    private const val KEY_RESULT_JSON = "result_json"
    private const val KEY_BUILD_ID = "build_id"
    private const val KEY_STAGE_INDEX = "stage_index"
    private const val KEY_TOTAL_STAGES = "total_stages"
    private const val KEY_STAGE_NAME = "stage_name"
    private const val KEY_MESSAGE = "message"
    private const val KEY_LOG_LINE = "log_line"
    private const val KEY_IS_ERROR = "is_error"

    private val json = Json { ignoreUnknownKeys = true }

    fun encodeStartBuild(request: CompilerBuildRequest): Bundle = Bundle().apply {
        putString(KEY_BUILD_ID, request.buildId)
        putString(KEY_REQUEST_JSON, json.encodeToString(CompilerBuildRequest.serializer(), request))
    }

    fun decodeStartBuild(data: Bundle?): CompilerBuildRequest? {
        val raw = data?.getString(KEY_REQUEST_JSON) ?: return null
        return runCatching { json.decodeFromString(CompilerBuildRequest.serializer(), raw) }.getOrNull()
    }

    fun encodeCancelBuild(buildId: String): Bundle = Bundle().apply {
        putString(KEY_BUILD_ID, buildId)
    }

    fun decodeBuildId(data: Bundle?): String? = data?.getString(KEY_BUILD_ID)

    fun encodeStageProgress(
        buildId: String,
        stageIndex: Int,
        totalStages: Int,
        stageName: String,
        message: String,
    ): Bundle = Bundle().apply {
        putString(KEY_BUILD_ID, buildId)
        putInt(KEY_STAGE_INDEX, stageIndex)
        putInt(KEY_TOTAL_STAGES, totalStages)
        putString(KEY_STAGE_NAME, stageName)
        putString(KEY_MESSAGE, message)
    }

    fun decodeStageProgress(data: Bundle?): StageProgressPayload? {
        data ?: return null
        return StageProgressPayload(
            buildId = data.getString(KEY_BUILD_ID).orEmpty(),
            stageIndex = data.getInt(KEY_STAGE_INDEX, 0),
            totalStages = data.getInt(KEY_TOTAL_STAGES, 5),
            stageName = data.getString(KEY_STAGE_NAME).orEmpty(),
            message = data.getString(KEY_MESSAGE).orEmpty(),
        )
    }

    fun encodeLogLine(buildId: String, line: String, isError: Boolean): Bundle = Bundle().apply {
        putString(KEY_BUILD_ID, buildId)
        putString(KEY_LOG_LINE, line)
        putBoolean(KEY_IS_ERROR, isError)
    }

    fun decodeLogLine(data: Bundle?): LogLinePayload? {
        data ?: return null
        return LogLinePayload(
            buildId = data.getString(KEY_BUILD_ID).orEmpty(),
            line = data.getString(KEY_LOG_LINE).orEmpty(),
            isError = data.getBoolean(KEY_IS_ERROR, false),
        )
    }

    fun encodeBuildResult(result: CompilerBuildResult): Bundle = Bundle().apply {
        putString(KEY_BUILD_ID, result.buildId)
        putString(KEY_RESULT_JSON, json.encodeToString(CompilerBuildResult.serializer(), result))
    }

    fun decodeBuildResult(data: Bundle?): CompilerBuildResult? {
        val raw = data?.getString(KEY_RESULT_JSON) ?: return null
        return runCatching { json.decodeFromString(CompilerBuildResult.serializer(), raw) }.getOrNull()
    }

    fun encodeDiagnostics(diagnostics: List<CompilerDiagnostic>): String =
        json.encodeToString(ListSerializer(CompilerDiagnostic.serializer()), diagnostics)

    data class StageProgressPayload(
        val buildId: String,
        val stageIndex: Int,
        val totalStages: Int,
        val stageName: String,
        val message: String,
    )

    data class LogLinePayload(
        val buildId: String,
        val line: String,
        val isError: Boolean,
    )
}
