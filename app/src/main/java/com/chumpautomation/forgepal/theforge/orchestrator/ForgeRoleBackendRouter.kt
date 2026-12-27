package com.chumpautomation.forgepal.theforge.orchestrator

import com.chumpautomation.forgepal.theforge.data.ForgeIsolatedStore
import com.chumpautomation.forgepal.theforge.data.ForgeProvider
import com.chumpautomation.forgepal.theforge.network.AirGapBoundaryInterceptor
import com.chumpautomation.forgepal.theforge.network.ForgeCloudClient
import com.chumpautomation.forgepal.theforge.network.ForgeTier
import com.example.core.security.ApiCredentialStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.math.ceil

class ForgeRoleBackendRouter(
    private val store: ForgeIsolatedStore,
    private val cloudClient: ForgeCloudClient,
    private val apiCredentialStore: ApiCredentialStore? = null,
    private val dnsResolver: (String) -> List<InetAddress> = { host -> InetAddress.getAllByName(host).toList() },
    private val localGgufGenerate: suspend (
        role: AgentRole,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int,
    ) -> Result<String>,
) {
    private val localMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val lanHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .dns(
                object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        val addresses = dnsResolver(hostname)
                        if (addresses.isEmpty() || !addresses.all(LanHostValidator::isAllowedLanAddress)) {
                            throw UnknownHostException("LAN_HOST_BLOCKED: '$hostname' resolved outside loopback/RFC1918.")
                        }
                        return addresses
                    }
                },
            )
            .connectTimeout(15L, TimeUnit.SECONDS)
            .readTimeout(120L, TimeUnit.SECONDS)
            .writeTimeout(30L, TimeUnit.SECONDS)
            .build()
    }

    private val cloudProfileHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .addInterceptor(AirGapBoundaryInterceptor(store))
            .followRedirects(false)
            .connectTimeout(20L, TimeUnit.SECONDS)
            .readTimeout(120L, TimeUnit.SECONDS)
            .writeTimeout(30L, TimeUnit.SECONDS)
            .build()
    }

    suspend fun complete(
        role: AgentRole,
        config: RoleBackendConfig,
        systemPrompt: String,
        userPrompt: String,
        forceJsonOutput: Boolean = false,
        currentRunCostUsd: Double = 0.0,
    ): Result<RoleCompletionResult> = when (config) {
        is RoleBackendConfig.LocalGguf -> completeLocal(role, config, systemPrompt, userPrompt)
        is RoleBackendConfig.LanOpenAi -> completeLan(config, systemPrompt, userPrompt, forceJsonOutput)
        is RoleBackendConfig.ByokCloud -> completeCloud(role, config, systemPrompt, userPrompt, forceJsonOutput, currentRunCostUsd)
    }

    private suspend fun completeLocal(
        role: AgentRole,
        config: RoleBackendConfig.LocalGguf,
        systemPrompt: String,
        userPrompt: String,
    ): Result<RoleCompletionResult> = localMutex.withLock {
        val result = try {
            localGgufGenerate(role, systemPrompt, userPrompt, config.maxTokens)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
        result.map { text ->
            RoleCompletionResult(
                text = text,
                promptTokens = estimateTokens(systemPrompt + userPrompt),
                completionTokens = estimateTokens(text),
                estimatedCostUsd = 0.0,
                backendLabel = "Local GGUF · ${config.modelId ?: "active"}",
            )
        }
    }

    private suspend fun completeLan(
        config: RoleBackendConfig.LanOpenAi,
        systemPrompt: String,
        userPrompt: String,
        forceJsonOutput: Boolean,
    ): Result<RoleCompletionResult> = withContext(Dispatchers.IO) {
        val validatedBase = LanHostValidator.validateLanBaseUrl(config.baseUrl, dnsResolver)
            ?: return@withContext Result.failure(
                SecurityException("LAN_HOST_BLOCKED: '${config.baseUrl}' is not an allowed loopback/RFC1918/.local endpoint."),
            )

        val endpoint = "$validatedBase/chat/completions"
        val bodyJson = buildOpenAiChatPayload(
            modelId = config.modelId,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            maxTokens = config.maxTokens,
            temperature = config.temperature,
            forceJsonOutput = forceJsonOutput,
        )
        val optionalKey = config.apiKeyAlias?.let { alias ->
            apiCredentialStore?.profiles?.value?.firstOrNull { it.id == alias }?.apiKey
        }
        val req = Request.Builder()
            .url(endpoint)
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .apply {
                if (!optionalKey.isNullOrBlank()) {
                    header("Authorization", "Bearer $optionalKey")
                }
            }
            .build()

        runCatching {
            lanHttpClient.newCall(req).execute().use { response ->
                if (response.code in 300..399) {
                    throw IOException("LAN_REDIRECT_BLOCKED: refused HTTP ${response.code} redirect.")
                }
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IOException("LAN node HTTP ${response.code}: ${raw.take(240)}")
                }
                parseOpenAiCompletion(
                    raw = raw,
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                    backendLabel = "LAN · ${validatedBase.removePrefix("http://").removePrefix("https://").substringBefore('/')}",
                    inputPricePer1M = 0.0,
                    outputPricePer1M = 0.0,
                )
            }
        }
    }

    private suspend fun completeCloud(
        role: AgentRole,
        config: RoleBackendConfig.ByokCloud,
        systemPrompt: String,
        userPrompt: String,
        forceJsonOutput: Boolean,
        currentRunCostUsd: Double,
    ): Result<RoleCompletionResult> = withContext(Dispatchers.IO) {
        val gate = store.gateState.value
        if (!gate.isHybridActive || gate.activeProvider == ForgeProvider.LOCAL_ONLY) {
            return@withContext Result.failure(IOException(AirGapBoundaryInterceptor.AIR_GAP_BLOCKED_MESSAGE))
        }
        val cap = config.maxCostUsdPerRun
        if (cap != null && currentRunCostUsd >= cap) {
            return@withContext Result.failure(SpendCapExceededException(currentRunCostUsd, cap))
        }

        when (config.source) {
            CloudSource.FORGE_AI_STUDIO, CloudSource.FORGE_OPENROUTER -> {
                val tier = when (role) {
                    AgentRole.ARCHITECT -> ForgeTier.ARCHITECT
                    AgentRole.BUILDER -> ForgeTier.BULK_FREE
                    AgentRole.AUDITOR, AgentRole.PATCHER -> ForgeTier.AUDITOR
                }
                cloudClient.generate(
                    tier = tier,
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                    maxOutputTokens = config.maxTokens,
                    forceJsonOutput = forceJsonOutput,
                ).map { res ->
                    RoleCompletionResult(
                        text = res.text,
                        promptTokens = estimateTokens(systemPrompt + userPrompt),
                        completionTokens = estimateTokens(res.text),
                        estimatedCostUsd = 0.0,
                        backendLabel = "Cloud · ${res.providerUsed.name}/${res.modelUsed}",
                    )
                }
            }

            CloudSource.API_PROFILE -> {
                val profile = apiCredentialStore?.profiles?.value?.firstOrNull { it.id == config.profileId }
                    ?: apiCredentialStore?.getActiveProfile()
                    ?: return@withContext Result.failure(
                        IllegalStateException("No matching BYOK API profile found in ApiCredentialStore."),
                    )
                val base = profile.baseUrl.trimEnd('/')
                if (!base.startsWith("https://", ignoreCase = true) && !ApiCredentialStore.isLocalOrLanUrl(base)) {
                    return@withContext Result.failure(
                        SecurityException("Public non-HTTPS BYOK endpoint blocked: $base"),
                    )
                }
                val modelId = config.modelIdOverride?.takeIf { it.isNotBlank() } ?: profile.defaultModelId
                val payload = buildOpenAiChatPayload(
                    modelId = modelId,
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                    maxTokens = config.maxTokens,
                    temperature = 0.2f,
                    forceJsonOutput = forceJsonOutput,
                )
                val req = Request.Builder()
                    .url("$base/chat/completions")
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Authorization", "Bearer ${profile.apiKey}")
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .build()

                runCatching {
                    cloudProfileHttpClient.newCall(req).execute().use { response ->
                        val raw = response.body?.string().orEmpty()
                        if (!response.isSuccessful) {
                            val safe = raw.replace(profile.apiKey, "[REDACTED]").take(240)
                            throw IOException("BYOK ${profile.providerName} HTTP ${response.code}: $safe")
                        }
                        parseOpenAiCompletion(
                            raw = raw,
                            systemPrompt = systemPrompt,
                            userPrompt = userPrompt,
                            backendLabel = "Cloud · ${profile.providerName}/$modelId",
                            inputPricePer1M = profile.inputPricePer1MUsd,
                            outputPricePer1M = profile.outputPricePer1MUsd,
                        )
                    }
                }
            }
        }
    }

    private fun buildOpenAiChatPayload(
        modelId: String,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int,
        temperature: Float,
        forceJsonOutput: Boolean,
    ): String = buildJsonObject {
        put("model", modelId)
        put("temperature", temperature)
        put("max_tokens", maxTokens.coerceIn(64, 8192))
        if (forceJsonOutput) {
            put("response_format", buildJsonObject { put("type", "json_object") })
        }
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
    }.toString()

    private fun parseOpenAiCompletion(
        raw: String,
        systemPrompt: String,
        userPrompt: String,
        backendLabel: String,
        inputPricePer1M: Double,
        outputPricePer1M: Double,
    ): RoleCompletionResult {
        val obj = json.parseToJsonElement(raw).jsonObject
        val text = obj["choices"]?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("message")?.jsonObject
            ?.get("content")?.jsonPrimitive?.content.orEmpty()
        if (text.isBlank()) {
            throw IOException("Empty completion content returned from $backendLabel")
        }
        val usage = obj["usage"]?.jsonObject
        val promptTok = usage?.get("prompt_tokens")?.jsonPrimitive?.intOrNull?.toLong()
            ?: estimateTokens(systemPrompt + userPrompt)
        val completionTok = usage?.get("completion_tokens")?.jsonPrimitive?.intOrNull?.toLong()
            ?: estimateTokens(text)
        val cost = (promptTok / 1_000_000.0) * inputPricePer1M + (completionTok / 1_000_000.0) * outputPricePer1M
        return RoleCompletionResult(
            text = text,
            promptTokens = promptTok,
            completionTokens = completionTok,
            estimatedCostUsd = cost,
            backendLabel = backendLabel,
        )
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun estimateTokens(text: String): Long =
            if (text.isEmpty()) 0L else ceil(text.length / 4.0).toLong().coerceAtLeast(1L)
    }
}
