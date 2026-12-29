package com.example.core.inference

import com.example.data.local.entity.InferenceProvider
import kotlinx.coroutines.flow.Flow

enum class GuardKind {
    AIR_GAPPED,
    SPEND_CAP,
    MISSING_CREDENTIAL,
}

sealed interface AgentEvent {
    data class TokenChunk(val text: String) : AgentEvent

    data class ToolCallProposal(
        val toolName: String,
        val argumentsJson: String,
        val rawJson: String,
    ) : AgentEvent

    data class UsageMetrics(
        val promptTokens: Int,
        val generatedTokens: Int,
        val elapsedMs: Long,
        val estimatedCostUsd: Double = 0.0,
    ) : AgentEvent {
        val tokensPerSecond: Float
            get() = if (elapsedMs > 0L) (generatedTokens * 1000f) / elapsedMs.toFloat() else 0f
    }

    data class GuardPaused(
        val reason: String,
        val kind: GuardKind,
    ) : AgentEvent

    data class Completed(
        val fullText: String,
        val aborted: Boolean = false,
        val errorMessage: String? = null,
    ) : AgentEvent
}

data class LoadModelResult(
    val success: Boolean,
    val message: String,
    val loadedPath: String? = null,
)

data class ChatTurn(
    val role: String,
    val content: String,
)

data class InferenceRequest(
    val prompt: String,
    val systemPrompt: String = "",
    val history: List<ChatTurn> = emptyList(),
    val modelIdOverride: String? = null,
    val temperature: Float = 0.6f,
    val temperatureOverride: Float? = null,
    val grammarGbnf: String? = null,
    val toolsJsonSchema: String? = null,
    val maxTokens: Int = 1024,
)

interface ModelProvider {
    val providerType: InferenceProvider
    fun generate(request: InferenceRequest): Flow<AgentEvent>
    fun abortGeneration()
}
