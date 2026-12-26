package com.example.core.inference

import com.example.core.security.ApiProfile
import com.example.data.local.entity.InferenceProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ceil

data class ConnectivityTestResult(
    val success: Boolean,
    val httpCode: Int?,
    val latencyMs: Long,
    val message: String,
)

sealed interface SseDeltaEvent {
    data class Content(val text: String) : SseDeltaEvent
    data class ToolCallFragment(
        val index: Int,
        val nameFragment: String?,
        val argumentsFragment: String?,
    ) : SseDeltaEvent
    data class Usage(val promptTokens: Int, val completionTokens: Int) : SseDeltaEvent
    data object Done : SseDeltaEvent
    data object Ignored : SseDeltaEvent
}

class OpenRouterCloudEngine(
    private val profileProvider: () -> ApiProfile?,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ModelProvider {

    override val providerType: InferenceProvider = InferenceProvider.CLOUD

    private val activeCall = AtomicReference<Call?>(null)

    override fun abortGeneration() {
        activeCall.getAndSet(null)?.cancel()
    }

    override fun generate(request: InferenceRequest): Flow<AgentEvent> = callbackFlow {
        val profile = profileProvider()
        if (profile == null || profile.apiKey.isBlank()) {
            trySend(
                AgentEvent.GuardPaused(
                    reason = "No active API profile or key configured. Add one in Settings & Providers.",
                    kind = GuardKind.MISSING_CREDENTIAL,
                ),
            )
            trySend(AgentEvent.Completed(fullText = "", errorMessage = "Missing cloud API profile."))
            close()
            return@callbackFlow
        }

        val startMs = System.currentTimeMillis()
        val contentBuilder = StringBuilder()
        val toolAccumulators = linkedMapOf<Int, ToolCallAccumulator>()
        var reportedPromptTokens: Int? = null
        var reportedCompletionTokens: Int? = null

        val endpoint = "${profile.baseUrl.trimEnd('/')}/chat/completions"
        val modelId = request.modelIdOverride?.takeIf { it.isNotBlank() } ?: profile.defaultModelId

        fun buildHttpRequest(includeStreamOptions: Boolean): Request {
            val payloadJson = buildRequestBodyJson(
                modelId = modelId,
                request = request,
                includeStreamOptions = includeStreamOptions,
            )
            val builder = Request.Builder()
                .url(endpoint)
                .post(payloadJson.toRequestBody(JSON_MEDIA_TYPE))
                .header("Accept", "text/event-stream")
                .header("Content-Type", "application/json")
                .header("X-Title", "ForgePal Android")
            if (profile.apiKey.isNotBlank()) {
                builder.header("Authorization", "Bearer ${profile.apiKey}")
            }
            return builder.build()
        }

        val call = httpClient.newCall(buildHttpRequest(includeStreamOptions = true))
        activeCall.set(call)

        var aborted = false
        var errorMessage: String? = null

        try {
            withContext(dispatcher) {
                var retryWithoutStreamOptions = false
                call.execute().use { response ->
                    if (!response.isSuccessful && (response.code == 400 || response.code == 422)) {
                        val rawErr = response.body?.string().orEmpty()
                        if (rawErr.contains("stream_options", ignoreCase = true) ||
                            rawErr.contains("include_usage", ignoreCase = true) ||
                            rawErr.contains("unknown", ignoreCase = true)
                        ) {
                            retryWithoutStreamOptions = true
                            return@use
                        }
                        val detail = extractErrorDetail(rawErr, profile.apiKey)
                        errorMessage = if (detail.isNotBlank()) {
                            "Cloud endpoint HTTP ${response.code}: $detail"
                        } else {
                            "Cloud endpoint returned HTTP ${response.code}."
                        }
                        return@use
                    }
                    if (!response.isSuccessful) {
                        val detail = extractErrorDetail(response.body?.string().orEmpty(), profile.apiKey)
                        errorMessage = if (detail.isNotBlank()) {
                            "Cloud endpoint HTTP ${response.code}: $detail"
                        } else {
                            "Cloud endpoint returned HTTP ${response.code}."
                        }
                        return@use
                    }
                    val body = response.body
                    if (body == null) {
                        errorMessage = "Empty streaming response from cloud endpoint."
                        return@use
                    }
                    val source = body.source()
                    while (!source.exhausted()) {
                        val line = source.readUtf8Line() ?: break
                        val parsedEvents = parseSseLine(line)
                        var hitDone = false
                        for (ev in parsedEvents) {
                            when (ev) {
                                is SseDeltaEvent.Content -> {
                                    contentBuilder.append(ev.text)
                                    trySend(AgentEvent.TokenChunk(ev.text))
                                }

                                is SseDeltaEvent.ToolCallFragment -> {
                                    val acc = toolAccumulators.getOrPut(ev.index) { ToolCallAccumulator() }
                                    ev.nameFragment?.let { acc.name.append(it) }
                                    ev.argumentsFragment?.let { acc.arguments.append(it) }
                                }

                                is SseDeltaEvent.Usage -> {
                                    reportedPromptTokens = ev.promptTokens
                                    reportedCompletionTokens = ev.completionTokens
                                }

                                SseDeltaEvent.Done -> hitDone = true
                                SseDeltaEvent.Ignored -> Unit
                            }
                        }
                        if (hitDone) break
                    }
                }
                if (retryWithoutStreamOptions) {
                    val retryCall = httpClient.newCall(buildHttpRequest(includeStreamOptions = false))
                    activeCall.set(retryCall)
                    retryCall.execute().use { retryResponse ->
                        if (!retryResponse.isSuccessful) {
                            val detail = extractErrorDetail(retryResponse.body?.string().orEmpty(), profile.apiKey)
                            errorMessage = if (detail.isNotBlank()) {
                                "Cloud endpoint HTTP ${retryResponse.code}: $detail"
                            } else {
                                "Cloud endpoint returned HTTP ${retryResponse.code}."
                            }
                            return@use
                        }
                        val body = retryResponse.body ?: run {
                            errorMessage = "Empty streaming response from cloud endpoint."
                            return@use
                        }
                        val source = body.source()
                        while (!source.exhausted()) {
                            val line = source.readUtf8Line() ?: break
                            var hitDone = false
                            for (ev in parseSseLine(line)) {
                                when (ev) {
                                    is SseDeltaEvent.Content -> {
                                        contentBuilder.append(ev.text)
                                        trySend(AgentEvent.TokenChunk(ev.text))
                                    }
                                    is SseDeltaEvent.ToolCallFragment -> {
                                        val acc = toolAccumulators.getOrPut(ev.index) { ToolCallAccumulator() }
                                        ev.nameFragment?.let { acc.name.append(it) }
                                        ev.argumentsFragment?.let { acc.arguments.append(it) }
                                    }
                                    is SseDeltaEvent.Usage -> {
                                        reportedPromptTokens = ev.promptTokens
                                        reportedCompletionTokens = ev.completionTokens
                                    }
                                    SseDeltaEvent.Done -> hitDone = true
                                    SseDeltaEvent.Ignored -> Unit
                                }
                            }
                            if (hitDone) break
                        }
                    }
                }
            }
        } catch (_: CancellationException) {
            aborted = true
        } catch (t: Throwable) {
            if (call.isCanceled()) {
                aborted = true
            } else {
                // Avoid echoing raw headers or credentials in error strings.
                errorMessage = "Cloud stream failed: ${t.javaClass.simpleName}."
            }
        } finally {
            activeCall.compareAndSet(call, null)
        }

        val fullText = contentBuilder.toString()
        if (!aborted && errorMessage == null) {
            for (acc in toolAccumulators.values) {
                val toolName = acc.name.toString().trim()
                if (toolName.isNotEmpty()) {
                    val args = acc.arguments.toString().trim().ifEmpty { "{}" }
                    val raw = JSONObject()
                        .put("tool", toolName)
                        .put("arguments", runCatching { JSONObject(args) }.getOrDefault(JSONObject()))
                        .toString()
                    trySend(AgentEvent.ToolCallProposal(toolName = toolName, argumentsJson = args, rawJson = raw))
                }
            }
        }

        val promptTokens = reportedPromptTokens ?: estimateTokens(request.systemPrompt + request.prompt)
        val completionTokens = reportedCompletionTokens ?: estimateTokens(fullText)
        val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
        val costUsd = estimateCostUsd(
            promptTokens = promptTokens,
            completionTokens = completionTokens,
            inputPricePer1M = profile.inputPricePer1MUsd,
            outputPricePer1M = profile.outputPricePer1MUsd,
        )

        trySend(
            AgentEvent.UsageMetrics(
                promptTokens = promptTokens,
                generatedTokens = completionTokens,
                elapsedMs = elapsedMs,
                estimatedCostUsd = costUsd,
            ),
        )
        trySend(
            AgentEvent.Completed(
                fullText = fullText,
                aborted = aborted,
                errorMessage = errorMessage,
            ),
        )
        close()

        awaitClose {
            activeCall.getAndSet(null)?.cancel()
            call.cancel()
        }
    }.flowOn(dispatcher)

    suspend fun testConnectivity(profile: ApiProfile): ConnectivityTestResult = withContext(dispatcher) {
        val started = System.currentTimeMillis()
        val endpoint = "${profile.baseUrl.trimEnd('/')}/models"
        val req = Request.Builder()
            .url(endpoint)
            .get()
            .header("Authorization", "Bearer ${profile.apiKey}")
            .header("Accept", "application/json")
            .build()

        runCatching {
            httpClient.newCall(req).execute().use { resp ->
                val latency = (System.currentTimeMillis() - started).coerceAtLeast(1L)
                if (resp.isSuccessful) {
                    ConnectivityTestResult(
                        success = true,
                        httpCode = resp.code,
                        latencyMs = latency,
                        message = "Connected (HTTP ${resp.code}, ${latency} ms).",
                    )
                } else {
                    ConnectivityTestResult(
                        success = false,
                        httpCode = resp.code,
                        latencyMs = latency,
                        message = "Endpoint rejected request (HTTP ${resp.code}). Check key or base URL.",
                    )
                }
            }
        }.getOrElse { err ->
            val latency = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            ConnectivityTestResult(
                success = false,
                httpCode = null,
                latencyMs = latency,
                message = "Connection failed (${err.javaClass.simpleName}).",
            )
        }
    }

    private class ToolCallAccumulator {
        val name = StringBuilder()
        val arguments = StringBuilder()
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun estimateTokens(text: String): Int {
            if (text.isBlank()) return 0
            return ceil(text.length / 4.0).toInt().coerceAtLeast(1)
        }

        fun estimateCostUsd(
            promptTokens: Int,
            completionTokens: Int,
            inputPricePer1M: Double,
            outputPricePer1M: Double,
        ): Double {
            val inputCost = (promptTokens.coerceAtLeast(0) / 1_000_000.0) * inputPricePer1M.coerceAtLeast(0.0)
            val outputCost = (completionTokens.coerceAtLeast(0) / 1_000_000.0) * outputPricePer1M.coerceAtLeast(0.0)
            return inputCost + outputCost
        }

        internal fun extractErrorDetail(rawBody: String, secretKey: String): String {
            if (rawBody.isBlank()) return ""
            val parsed = runCatching {
                val obj = JSONObject(rawBody)
                val err = obj.optJSONObject("error")
                err?.optString("message")?.takeIf { it.isNotBlank() }
                    ?: obj.optString("message").takeIf { it.isNotBlank() }
                    ?: rawBody
            }.getOrDefault(rawBody)
            val scrubbed = if (secretKey.isNotBlank()) parsed.replace(secretKey, "***") else parsed
            return scrubbed.replace(Regex("\\s+"), " ").trim().take(180)
        }

        internal fun buildRequestBodyJson(
            modelId: String,
            request: InferenceRequest,
            includeStreamOptions: Boolean = true,
        ): String {
            val messages = JSONArray()
            if (request.systemPrompt.isNotBlank()) {
                messages.put(JSONObject().put("role", "system").put("content", request.systemPrompt))
            }
            request.history.forEach { turn ->
                if (turn.content.isNotBlank()) {
                    val role = when (turn.role.lowercase()) {
                        "assistant", "model" -> "assistant"
                        "system" -> "system"
                        else -> "user"
                    }
                    messages.put(JSONObject().put("role", role).put("content", turn.content))
                }
            }
            if (request.prompt.isNotBlank()) {
                messages.put(JSONObject().put("role", "user").put("content", request.prompt))
            }

            val root = JSONObject()
                .put("model", modelId)
                .put("messages", messages)
                .put("stream", true)
                .put("temperature", request.temperature.toDouble())
                .put("max_tokens", request.maxTokens)

            if (includeStreamOptions) {
                root.put("stream_options", JSONObject().put("include_usage", true))
            }

            if (!request.toolsJsonSchema.isNullOrBlank()) {
                runCatching { JSONArray(request.toolsJsonSchema) }.getOrNull()?.let { tools ->
                    if (tools.length() > 0) root.put("tools", tools)
                }
            }
            return root.toString()
        }

        internal fun parseSseLine(rawLine: String): List<SseDeltaEvent> {
            val line = rawLine.trim()
            if (!line.startsWith("data:")) return listOf(SseDeltaEvent.Ignored)
            val payload = line.removePrefix("data:").trim()
            if (payload.isEmpty()) return listOf(SseDeltaEvent.Ignored)
            if (payload == "[DONE]") return listOf(SseDeltaEvent.Done)

            val json = runCatching { JSONObject(payload) }.getOrNull()
                ?: return listOf(SseDeltaEvent.Ignored)

            val events = mutableListOf<SseDeltaEvent>()

            json.optJSONObject("usage")?.let { usage ->
                val prompt = usage.optInt("prompt_tokens", -1)
                val completion = usage.optInt("completion_tokens", -1)
                if (prompt >= 0 || completion >= 0) {
                    events += SseDeltaEvent.Usage(
                        promptTokens = prompt.coerceAtLeast(0),
                        completionTokens = completion.coerceAtLeast(0),
                    )
                }
            }

            val choices = json.optJSONArray("choices")
            if (choices != null && choices.length() > 0) {
                val delta = choices.optJSONObject(0)?.optJSONObject("delta")
                if (delta != null) {
                    val content = delta.opt("content")
                    if (content is String && content.isNotEmpty()) {
                        events += SseDeltaEvent.Content(content)
                    }
                    val toolCalls = delta.optJSONArray("tool_calls")
                    if (toolCalls != null) {
                        for (i in 0 until toolCalls.length()) {
                            val tc = toolCalls.optJSONObject(i) ?: continue
                            val index = tc.optInt("index", i)
                            val fn = tc.optJSONObject("function")
                            val fnName = fn?.opt("name") as? String
                            val fnArgs = fn?.opt("arguments") as? String
                            if (!fnName.isNullOrEmpty() || !fnArgs.isNullOrEmpty()) {
                                events += SseDeltaEvent.ToolCallFragment(
                                    index = index,
                                    nameFragment = fnName,
                                    argumentsFragment = fnArgs,
                                )
                            }
                        }
                    }
                }
            }

            return if (events.isEmpty()) listOf(SseDeltaEvent.Ignored) else events
        }

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()
    }
}
