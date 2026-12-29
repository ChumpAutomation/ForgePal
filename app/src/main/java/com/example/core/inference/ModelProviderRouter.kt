package com.example.core.inference

import com.example.core.security.ApiCredentialStore
import com.example.data.local.entity.InferenceProvider
import com.example.data.local.entity.PersonaEntity
import com.example.data.local.entity.PolicyDecision
import com.example.data.repository.AuditLogRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.Locale

sealed interface RouteDecision {
    data object Local : RouteDecision
    data class Cloud(val profileId: String, val providerName: String) : RouteDecision
    data class BlockedAirGapped(val reason: String) : RouteDecision
    data class PausedSpendCap(
        val sessionSpendUsd: Double,
        val capUsd: Double,
        val reason: String,
    ) : RouteDecision
    data class MissingCredential(val reason: String) : RouteDecision
}

class ModelProviderRouter(
    private val localEngine: LocalLlamaEngine,
    private val cloudEngine: OpenRouterCloudEngine,
    private val credentialStore: ApiCredentialStore,
    private val auditLogRepository: AuditLogRepository? = null,
    private val localModelResolver: (suspend (PersonaEntity) -> File?)? = null,
) {
    private val _sessionSpendUsd = MutableStateFlow<Map<String, Double>>(emptyMap())
    val sessionSpendUsd: StateFlow<Map<String, Double>> = _sessionSpendUsd.asStateFlow()

    val totalTrackedSpendUsd: Double
        get() = _sessionSpendUsd.value.values.sum()

    fun getSessionSpend(sessionId: String): Double =
        _sessionSpendUsd.value[sessionId] ?: 0.0

    fun resetSessionSpend(sessionId: String? = null) {
        if (sessionId == null) {
            _sessionSpendUsd.value = emptyMap()
        } else {
            _sessionSpendUsd.update { it - sessionId }
        }
    }

    fun resolveRoute(
        persona: PersonaEntity,
        cloudEscalate: Boolean,
        sessionId: String,
    ): RouteDecision {
        val desired = if (cloudEscalate) InferenceProvider.CLOUD else persona.preferredProvider
        if (desired == InferenceProvider.LOCAL) {
            return RouteDecision.Local
        }

        if (persona.isAirGapped) {
            return RouteDecision.BlockedAirGapped(
                reason = "Cloud Egress Guard blocked transit: persona \"${persona.name}\" is Local-Only / Air-Gapped.",
            )
        }

        val currentSpend = getSessionSpend(sessionId)
        val capUsd = credentialStore.spendCapUsd.value
        if (currentSpend >= capUsd) {
            return RouteDecision.PausedSpendCap(
                sessionSpendUsd = currentSpend,
                capUsd = capUsd,
                reason = "Spend Guard paused execution: session spend ($${formatUsd(currentSpend)}) reached cap ($${formatUsd(capUsd)}).",
            )
        }

        val activeProfile = credentialStore.getActiveProfile()
        if (activeProfile == null || activeProfile.apiKey.isBlank()) {
            return RouteDecision.MissingCredential(
                reason = "No active cloud API key configured. Add a BYOK profile in Settings & Providers.",
            )
        }

        return RouteDecision.Cloud(
            profileId = activeProfile.id,
            providerName = activeProfile.providerName,
        )
    }

    fun routeGenerate(
        sessionId: String,
        persona: PersonaEntity,
        request: InferenceRequest,
        cloudEscalate: Boolean = false,
    ): Flow<AgentEvent> {
        val decision = resolveRoute(persona = persona, cloudEscalate = cloudEscalate, sessionId = sessionId)
        return when (decision) {
            is RouteDecision.BlockedAirGapped -> flow {
                auditLogRepository?.appendEntry(
                    sessionId = sessionId,
                    toolName = "router.egress_guard.block",
                    argumentsJson = """{"personaId":"${persona.id}","airGapped":true}""",
                    policyDecision = PolicyDecision.BLOCK,
                    userApproved = false,
                )
                emit(AgentEvent.GuardPaused(reason = decision.reason, kind = GuardKind.AIR_GAPPED))
                emit(AgentEvent.Completed(fullText = "", errorMessage = decision.reason))
            }

            is RouteDecision.PausedSpendCap -> flow {
                auditLogRepository?.appendEntry(
                    sessionId = sessionId,
                    toolName = "router.spend_guard.pause",
                    argumentsJson = """{"sessionSpendUsd":${formatUsd(decision.sessionSpendUsd)},"capUsd":${formatUsd(decision.capUsd)}}""",
                    policyDecision = PolicyDecision.REQUIRE_APPROVAL,
                    userApproved = false,
                )
                emit(AgentEvent.GuardPaused(reason = decision.reason, kind = GuardKind.SPEND_CAP))
                emit(AgentEvent.Completed(fullText = "", errorMessage = decision.reason))
            }

            is RouteDecision.MissingCredential -> flow {
                emit(AgentEvent.GuardPaused(reason = decision.reason, kind = GuardKind.MISSING_CREDENTIAL))
                emit(AgentEvent.Completed(fullText = "", errorMessage = decision.reason))
            }

            RouteDecision.Local -> flow {
                val resolver = localModelResolver
                if (resolver != null) {
                    val targetFile = resolver(persona)
                    if (targetFile == null || !targetFile.exists()) {
                        emit(
                            AgentEvent.Completed(
                                fullText = "",
                                errorMessage = "No local model is downloaded yet. Open Models tab to download a GGUF file.",
                            ),
                        )
                        return@flow
                    }
                    if (localEngine.loadedModelPath.value != targetFile.absolutePath) {
                        val loadResult = localEngine.loadModel(
                            modelFile = targetFile,
                            nCtx = persona.contextLength.coerceAtLeast(LocalLlamaEngine.MIN_CONTEXT_SIZE),
                        )
                        if (!loadResult.success) {
                            emit(AgentEvent.Completed(fullText = "", errorMessage = loadResult.message))
                            return@flow
                        }
                    }
                }
                emitAll(
                    localEngine.generate(
                        prompt = request.prompt,
                        systemPrompt = request.systemPrompt.ifBlank { persona.systemPrompt },
                        history = request.history,
                        grammarGbnf = request.grammarGbnf,
                        detectToolCalls = request.grammarGbnf != null || !request.toolsJsonSchema.isNullOrBlank(),
                        temperature = request.temperatureOverride ?: PersonaToneTuning.effectiveTemperature(persona),
                        maxTokens = request.maxTokens,
                    ),
                )
            }

            is RouteDecision.Cloud -> cloudEngine.generate(
                request = request.copy(
                    systemPrompt = request.systemPrompt.ifBlank { persona.systemPrompt },
                    temperature = request.temperatureOverride ?: PersonaToneTuning.effectiveTemperature(persona),
                ),
            ).onEach { event ->
                if (event is AgentEvent.UsageMetrics && event.estimatedCostUsd > 0.0) {
                    _sessionSpendUsd.update { current ->
                        current + (sessionId to ((current[sessionId] ?: 0.0) + event.estimatedCostUsd))
                    }
                }
            }
        }
    }

    suspend fun unloadLocalModel() {
        localEngine.unloadModel()
    }

    fun abortAll() {
        localEngine.abortGeneration()
        cloudEngine.abortGeneration()
    }

    companion object {
        fun formatUsd(amount: Double): String = String.format(Locale.US, "%.4f", amount.coerceAtLeast(0.0))
    }
}
