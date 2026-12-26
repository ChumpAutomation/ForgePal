package com.chumpautomation.forgepal.forge.router

import com.chumpautomation.forgepal.forge.model.ForgeGateState
import kotlinx.coroutines.CancellationException

interface ForgeInferenceClient {
    suspend fun generate(systemPrompt: String, userPrompt: String, maxTokens: Int): Result<String>
}

class HybridForgeRouter(
    private val localClient: ForgeInferenceClient,
    private val cloudClients: List<ForgeInferenceClient>,
    private val stateProvider: () -> ForgeGateState
) {
    suspend fun routeTask(
        useCloud: Boolean,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int
    ): Result<String> {
        if (!useCloud || !stateProvider().isEnabled) {
            return safeGenerate(localClient, systemPrompt, userPrompt, maxTokens)
        }

        for (client in cloudClients) {
            val result = safeGenerate(client, systemPrompt, userPrompt, maxTokens)
            if (result.isSuccess) {
                return result
            }
        }

        return safeGenerate(localClient, systemPrompt, userPrompt, maxTokens)
    }

    private suspend fun safeGenerate(
        client: ForgeInferenceClient,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int
    ): Result<String> = try {
        client.generate(systemPrompt, userPrompt, maxTokens)
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }
}
