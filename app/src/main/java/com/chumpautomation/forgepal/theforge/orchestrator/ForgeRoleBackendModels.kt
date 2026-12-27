package com.chumpautomation.forgepal.theforge.orchestrator

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class AgentRole {
    ARCHITECT,
    BUILDER,
    AUDITOR,
    PATCHER,
}

@Serializable
enum class CloudSource {
    FORGE_AI_STUDIO,
    FORGE_OPENROUTER,
    API_PROFILE,
}

@Serializable
sealed interface RoleBackendConfig {
    @Serializable
    @SerialName("local_gguf")
    data class LocalGguf(
        val modelId: String? = null,
        val maxTokens: Int = 4096,
        val temperature: Float = 0.25f,
    ) : RoleBackendConfig

    @Serializable
    @SerialName("lan_openai")
    data class LanOpenAi(
        val baseUrl: String,
        val modelId: String,
        val apiKeyAlias: String? = null,
        val maxTokens: Int = 4096,
        val temperature: Float = 0.2f,
    ) : RoleBackendConfig

    @Serializable
    @SerialName("byok_cloud")
    data class ByokCloud(
        val source: CloudSource,
        val profileId: String? = null,
        val modelIdOverride: String? = null,
        val maxTokens: Int = 4096,
        val maxCostUsdPerRun: Double? = null,
    ) : RoleBackendConfig
}

data class RoleCompletionResult(
    val text: String,
    val promptTokens: Long,
    val completionTokens: Long,
    val estimatedCostUsd: Double,
    val backendLabel: String,
)

class SpendCapExceededException(
    val currentUsd: Double,
    val capUsd: Double,
) : IllegalStateException(
    "Run spend cap reached ($${"%.4f".format(currentUsd)} >= $${"%.4f".format(capUsd)}). Paused for review.",
)
