package com.chumpautomation.forgepal.theforge.network

import com.chumpautomation.forgepal.theforge.ForgeModelDefaults
import com.chumpautomation.forgepal.theforge.data.ForgeIsolatedStore
import com.chumpautomation.forgepal.theforge.data.ForgeProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

enum class ForgeTier {
    ARCHITECT,
    BULK_FREE,
    AUDITOR,
}

data class ForgeCloudResult(
    val text: String,
    val providerUsed: ForgeProvider,
    val modelUsed: String,
)

class AirGapBoundaryInterceptor(
    private val store: ForgeIsolatedStore,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val gate = store.gateState.value
        if (!gate.isEnabled ||
            gate.disclaimerAcceptedVersion < 1 ||
            gate.activeProvider == ForgeProvider.LOCAL_ONLY
        ) {
            throw IOException(AIR_GAP_BLOCKED_MESSAGE)
        }
        return chain.proceed(chain.request())
    }

    companion object {
        const val AIR_GAP_BLOCKED_MESSAGE = "AIR_GAP_BLOCKED"
    }
}

class ForgeCloudClient(
    private val store: ForgeIsolatedStore,
) {
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val clientLock = Any()

    @Volatile
    private var okHttpClient: OkHttpClient? = null

    fun getOrCreateClient(): OkHttpClient {
        val existing = okHttpClient
        if (existing != null) return existing
        return synchronized(clientLock) {
            okHttpClient ?: OkHttpClient.Builder()
                .addInterceptor(AirGapBoundaryInterceptor(store))
                .connectTimeout(30L, TimeUnit.SECONDS)
                .readTimeout(120L, TimeUnit.SECONDS)
                .writeTimeout(30L, TimeUnit.SECONDS)
                .build()
                .also { okHttpClient = it }
        }
    }

    fun teardown() {
        synchronized(clientLock) {
            val existing = okHttpClient ?: return
            existing.dispatcher.cancelAll()
            existing.connectionPool.evictAll()
            okHttpClient = null
        }
    }

    suspend fun generate(
        tier: ForgeTier,
        systemPrompt: String,
        userPrompt: String,
        maxOutputTokens: Int = 4096,
        forceJsonOutput: Boolean = false,
    ): Result<ForgeCloudResult> = withContext(Dispatchers.IO) {
        val initialGate = store.gateState.value
        if (!initialGate.isEnabled ||
            initialGate.disclaimerAcceptedVersion < 1 ||
            initialGate.activeProvider == ForgeProvider.LOCAL_ONLY
        ) {
            return@withContext Result.failure(IOException(AirGapBoundaryInterceptor.AIR_GAP_BLOCKED_MESSAGE))
        }

        val candidates = routesForTier(tier)
        val failures = mutableListOf<String>()
        val client = getOrCreateClient()

        for (candidate in candidates) {
            val currentGate = store.gateState.value
            if (!currentGate.isEnabled ||
                currentGate.disclaimerAcceptedVersion < 1 ||
                currentGate.activeProvider == ForgeProvider.LOCAL_ONLY
            ) {
                return@withContext Result.failure(IOException(AirGapBoundaryInterceptor.AIR_GAP_BLOCKED_MESSAGE))
            }

            val apiKey = store.getApiKey(candidate.provider)
            if (apiKey.isNullOrBlank()) {
                failures += "${candidate.provider.name}/${candidate.modelId}: missing API key"
                continue
            }

            val request = buildHttpRequest(
                provider = candidate.provider,
                modelId = candidate.modelId,
                apiKey = apiKey,
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                maxOutputTokens = maxOutputTokens.coerceAtLeast(1),
                forceJsonOutput = forceJsonOutput,
            )

            val outcome = try {
                executeCall(
                    client = client,
                    request = request,
                    provider = candidate.provider,
                    modelId = candidate.modelId,
                    apiKey = apiKey,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (ioe: IOException) {
                if (ioe.message == AirGapBoundaryInterceptor.AIR_GAP_BLOCKED_MESSAGE) {
                    return@withContext Result.failure(ioe)
                }
                AttemptOutcome.FailOver("${candidate.provider.name}/${candidate.modelId}: ${ioe.javaClass.simpleName}")
            }

            when (outcome) {
                is AttemptOutcome.Success -> return@withContext Result.success(outcome.result)
                is AttemptOutcome.FailOver -> failures += outcome.reason
                is AttemptOutcome.TerminalError -> return@withContext Result.failure(IllegalStateException(outcome.reason))
            }
        }

        val summary = if (failures.isEmpty()) {
            "No cloud routes available for tier $tier."
        } else {
            "All routes failed for tier $tier: ${failures.joinToString("; ")}"
        }
        Result.failure(IllegalStateException(summary))
    }

    private fun executeCall(
        client: OkHttpClient,
        request: Request,
        provider: ForgeProvider,
        modelId: String,
        apiKey: String,
    ): AttemptOutcome {
        client.newCall(request).execute().use { response ->
            val rawBody = response.body?.string().orEmpty()
            if (response.isSuccessful) {
                val text = extractResponseText(provider, rawBody)
                if (text.isNullOrBlank()) {
                    return AttemptOutcome.FailOver("$provider/$modelId: empty completion payload")
                }
                return AttemptOutcome.Success(
                    ForgeCloudResult(
                        text = text,
                        providerUsed = provider,
                        modelUsed = modelId,
                    ),
                )
            }

            val code = response.code
            val sanitizedDetail = scrubError(rawBody, apiKey)
            val reason = "$provider/$modelId HTTP $code${if (sanitizedDetail.isNotBlank()) ": $sanitizedDetail" else ""}"
            return if (code == 429 || code in 500..599) {
                AttemptOutcome.FailOver(reason)
            } else {
                AttemptOutcome.TerminalError(reason)
            }
        }
    }

    private fun buildHttpRequest(
        provider: ForgeProvider,
        modelId: String,
        apiKey: String,
        systemPrompt: String,
        userPrompt: String,
        maxOutputTokens: Int,
        forceJsonOutput: Boolean,
    ): Request {
        return when (provider) {
            ForgeProvider.AI_STUDIO -> {
                val encodedModel = URLEncoder.encode(modelId, Charsets.UTF_8.name())
                val url = "$AI_STUDIO_BASE_URL/models/$encodedModel:generateContent"
                val payload = buildJsonObject {
                    if (systemPrompt.isNotBlank()) {
                        putJsonObject("systemInstruction") {
                            putJsonArray("parts") {
                                addJsonObject { put("text", systemPrompt) }
                            }
                        }
                    }
                    putJsonArray("contents") {
                        addJsonObject {
                            put("role", "user")
                            putJsonArray("parts") {
                                addJsonObject { put("text", userPrompt) }
                            }
                        }
                    }
                    putJsonObject("generationConfig") {
                        put("maxOutputTokens", maxOutputTokens)
                        if (forceJsonOutput) {
                            put("responseMimeType", "application/json")
                        }
                    }
                }.toString()

                Request.Builder()
                    .url(url)
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .header("x-goog-api-key", apiKey)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .build()
            }

            ForgeProvider.OPENROUTER -> {
                val payload = buildJsonObject {
                    put("model", modelId)
                    putJsonArray("messages") {
                        if (systemPrompt.isNotBlank()) {
                            addJsonObject {
                                put("role", "system")
                                put("content", systemPrompt)
                            }
                        }
                        addJsonObject {
                            put("role", "user")
                            put("content", userPrompt)
                        }
                    }
                    put("max_tokens", maxOutputTokens)
                    if (forceJsonOutput) {
                        putJsonObject("response_format") {
                            put("type", "json_object")
                        }
                    }
                }.toString()

                Request.Builder()
                    .url(OPENROUTER_CHAT_URL)
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Authorization", "Bearer $apiKey")
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .header("X-Title", "ForgePal The Forge")
                    .build()
            }

            ForgeProvider.LOCAL_ONLY -> {
                throw IOException(AirGapBoundaryInterceptor.AIR_GAP_BLOCKED_MESSAGE)
            }
        }
    }

    private fun extractResponseText(provider: ForgeProvider, rawBody: String): String? {
        if (rawBody.isBlank()) return null
        return when (provider) {
            ForgeProvider.AI_STUDIO -> runCatching {
                val parsed = json.decodeFromString<GeminiGenerateContentResponse>(rawBody)
                parsed.candidates
                    .firstOrNull()
                    ?.content
                    ?.parts
                    ?.mapNotNull { it.text }
                    ?.joinToString(separator = "")
                    ?.takeIf { it.isNotBlank() }
            }.getOrNull()

            ForgeProvider.OPENROUTER -> runCatching {
                val parsed = json.decodeFromString<OpenRouterChatResponse>(rawBody)
                parsed.choices
                    .firstOrNull()
                    ?.message
                    ?.content
                    ?.takeIf { it.isNotBlank() }
            }.getOrNull()

            ForgeProvider.LOCAL_ONLY -> null
        }
    }

    private fun routesForTier(tier: ForgeTier): List<CloudRouteCandidate> = when (tier) {
        ForgeTier.ARCHITECT -> listOf(
            CloudRouteCandidate(ForgeProvider.AI_STUDIO, ForgeModelDefaults.ARCHITECT_PRIMARY),
            CloudRouteCandidate(ForgeProvider.AI_STUDIO, ForgeModelDefaults.ARCHITECT_FALLBACK),
        )

        ForgeTier.BULK_FREE -> listOf(
            CloudRouteCandidate(ForgeProvider.AI_STUDIO, ForgeModelDefaults.BULK_AI_STUDIO_PRIMARY),
            CloudRouteCandidate(ForgeProvider.OPENROUTER, ForgeModelDefaults.BULK_OPENROUTER_GLM_FREE),
            CloudRouteCandidate(ForgeProvider.OPENROUTER, ForgeModelDefaults.BULK_OPENROUTER_FLINT_FREE),
            CloudRouteCandidate(ForgeProvider.OPENROUTER, ForgeModelDefaults.BULK_OPENROUTER_AUTO_FREE),
        )

        ForgeTier.AUDITOR -> listOf(
            CloudRouteCandidate(ForgeProvider.AI_STUDIO, ForgeModelDefaults.AUDITOR_PRIMARY),
            CloudRouteCandidate(ForgeProvider.AI_STUDIO, ForgeModelDefaults.AUDITOR_ESCALATION),
        )
    }

    private fun scrubError(rawBody: String, secretKey: String): String {
        if (rawBody.isBlank()) return ""
        val scrubbed = if (secretKey.isNotBlank()) rawBody.replace(secretKey, "***") else rawBody
        return scrubbed.replace(Regex("\\s+"), " ").trim().take(200)
    }

    private data class CloudRouteCandidate(
        val provider: ForgeProvider,
        val modelId: String,
    )

    private sealed interface AttemptOutcome {
        data class Success(val result: ForgeCloudResult) : AttemptOutcome
        data class FailOver(val reason: String) : AttemptOutcome
        data class TerminalError(val reason: String) : AttemptOutcome
    }

    @Serializable
    private data class GeminiGenerateContentResponse(
        val candidates: List<GeminiCandidate> = emptyList(),
    )

    @Serializable
    private data class GeminiCandidate(
        val content: GeminiContent? = null,
    )

    @Serializable
    private data class GeminiContent(
        val parts: List<GeminiPart> = emptyList(),
    )

    @Serializable
    private data class GeminiPart(
        val text: String? = null,
    )

    @Serializable
    private data class OpenRouterChatResponse(
        val choices: List<OpenRouterChoice> = emptyList(),
    )

    @Serializable
    private data class OpenRouterChoice(
        val message: OpenRouterMessage? = null,
    )

    @Serializable
    private data class OpenRouterMessage(
        val content: String? = null,
    )

    companion object {
        private const val AI_STUDIO_BASE_URL = "https://generativelanguage.googleapis.com/v1beta"
        private const val OPENROUTER_CHAT_URL = "https://openrouter.ai/api/v1/chat/completions"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
