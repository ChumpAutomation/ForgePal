package com.example.core.server

import android.content.Context
import com.example.core.governance.ForgeGateInterceptor
import com.example.core.governance.InterceptionOutcome
import com.example.core.governance.ToolExecutionResult
import com.example.core.governance.ToolRegistry
import com.example.core.inference.AgentEvent
import com.example.core.inference.ChatTurn
import com.example.core.inference.InferenceRequest
import com.example.core.inference.ModelProviderRouter
import com.example.core.security.AndroidKeystoreCipher
import com.example.core.security.SecretCipher
import com.example.data.local.entity.GovernanceMode
import com.example.data.local.entity.InferenceProvider
import com.example.data.local.entity.ModelEntity
import com.example.data.local.entity.ModelStatus
import com.example.data.local.entity.PersonaEntity
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.header
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

data class LocalServerConfig(
    val bindLan: Boolean = false,
    val port: Int = DEFAULT_PORT,
    val authEnabled: Boolean = true,
    val bearerToken: String = "",
    val routeToolsThroughForgeGate: Boolean = true,
) {
    val bindHost: String
        get() = if (bindLan) "0.0.0.0" else "127.0.0.1"

    val maskedToken: String
        get() {
            val trimmed = bearerToken.trim()
            if (trimmed.isEmpty()) return "Not generated"
            if (trimmed.length <= 10) return "••••" + trimmed.takeLast(3)
            return "${trimmed.take(6)}••••${trimmed.takeLast(4)}"
        }

    companion object {
        const val DEFAULT_PORT = 8080
        const val MIN_PORT = 1024
        const val MAX_PORT = 65535
    }
}

data class LocalServerState(
    val isRunning: Boolean = false,
    val boundUrl: String = "http://127.0.0.1:${LocalServerConfig.DEFAULT_PORT}",
    val lanIp: String? = null,
    val port: Int = LocalServerConfig.DEFAULT_PORT,
    val bindLan: Boolean = false,
    val requestCount: Int = 0,
    val lastRequestSummary: String = "Server stopped",
    val errorMessage: String? = null,
)

class LocalApiServer(
    context: Context,
    private val modelsProvider: suspend () -> List<ModelEntity>,
    private val activePersonaProvider: suspend () -> PersonaEntity?,
    private val providerRouter: ModelProviderRouter,
    private val forgeGateInterceptor: ForgeGateInterceptor,
    private val toolRegistry: ToolRegistry? = null,
    private val cipher: SecretCipher = AndroidKeystoreCipher(keyAlias = SERVER_KEY_ALIAS),
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val engineLock = Any()
    private var engine: CIOApplicationEngine? = null

    private val _config = MutableStateFlow(loadConfig())
    val config: StateFlow<LocalServerConfig> = _config.asStateFlow()

    private val _state = MutableStateFlow(
        LocalServerState(
            boundUrl = buildDisplayUrl(_config.value),
            lanIp = detectLocalLanIpv4(),
            port = _config.value.port,
            bindLan = _config.value.bindLan,
        ),
    )
    val state: StateFlow<LocalServerState> = _state.asStateFlow()

    fun updateConfig(transform: (LocalServerConfig) -> LocalServerConfig) {
        val next = transform(_config.value).let { raw ->
            raw.copy(
                port = raw.port.coerceIn(LocalServerConfig.MIN_PORT, LocalServerConfig.MAX_PORT),
                bearerToken = raw.bearerToken.ifBlank { generateSecureToken() },
            )
        }
        persistConfig(next)
        _config.value = next
        _state.update {
            if (it.isRunning) {
                it
            } else {
                it.copy(
                    boundUrl = buildDisplayUrl(next),
                    lanIp = detectLocalLanIpv4(),
                    port = next.port,
                    bindLan = next.bindLan,
                    errorMessage = null,
                )
            }
        }
    }

    fun regenerateToken(): String {
        val token = generateSecureToken()
        updateConfig { it.copy(bearerToken = token) }
        return token
    }

    fun start(): Result<String> {
        synchronized(engineLock) {
            if (engine != null) {
                return Result.success(_state.value.boundUrl)
            }
            val cfg = _config.value.let {
                if (it.bearerToken.isBlank()) {
                    val fresh = it.copy(bearerToken = generateSecureToken())
                    persistConfig(fresh)
                    _config.value = fresh
                    fresh
                } else {
                    it
                }
            }
            val host = cfg.bindHost
            val port = cfg.port
            return runCatching {
                val created = embeddedServer(CIO, port = port, host = host) {
                    routing {
                        get("/health") {
                            call.respondText(
                                text = """{"status":"ok","service":"forgepal-local-api"}""",
                                contentType = ContentType.Application.Json,
                                status = HttpStatusCode.OK,
                            )
                        }

                        get("/v1/models") {
                            val activeCfg = _config.value
                            if (!authorize(call, activeCfg)) return@get
                            recordRequest("GET /v1/models")
                            val models = modelsProvider()
                            val json = formatOpenAiModelsJson(models)
                            call.respondText(
                                text = json,
                                contentType = ContentType.Application.Json,
                                status = HttpStatusCode.OK,
                            )
                        }

                        post("/v1/chat/completions") {
                            val activeCfg = _config.value
                            if (!authorize(call, activeCfg)) return@post

                            val contentLength = call.request.header(HttpHeaders.ContentLength)?.toLongOrNull()
                            if (contentLength != null && contentLength > MAX_REQUEST_BYTES) {
                                call.respondText(
                                    text = formatOpenAiError("Payload exceeds 256 KB limit.", "invalid_request_error"),
                                    contentType = ContentType.Application.Json,
                                    status = HttpStatusCode.PayloadTooLarge,
                                )
                                return@post
                            }

                            val rawBody = runCatching { call.receiveText() }.getOrElse {
                                call.respondText(
                                    text = formatOpenAiError("Unable to read request body.", "invalid_request_error"),
                                    contentType = ContentType.Application.Json,
                                    status = HttpStatusCode.BadRequest,
                                )
                                return@post
                            }

                            if (rawBody.toByteArray(Charsets.UTF_8).size > MAX_REQUEST_BYTES) {
                                call.respondText(
                                    text = formatOpenAiError("Payload exceeds 256 KB limit.", "invalid_request_error"),
                                    contentType = ContentType.Application.Json,
                                    status = HttpStatusCode.PayloadTooLarge,
                                )
                                return@post
                            }

                            val parsed = parseChatCompletionRequest(rawBody)
                            if (parsed == null) {
                                call.respondText(
                                    text = formatOpenAiError("Invalid OpenAI chat completions JSON.", "invalid_request_error"),
                                    contentType = ContentType.Application.Json,
                                    status = HttpStatusCode.BadRequest,
                                )
                                return@post
                            }

                            recordRequest("POST /v1/chat/completions (${if (parsed.stream) "SSE" else "JSON"})")
                            handleChatCompletion(call, parsed, activeCfg)
                        }
                    }
                }
                created.start(wait = false)
                engine = created
                val displayUrl = buildDisplayUrl(cfg)
                _state.value = LocalServerState(
                    isRunning = true,
                    boundUrl = displayUrl,
                    lanIp = detectLocalLanIpv4(),
                    port = port,
                    bindLan = cfg.bindLan,
                    requestCount = _state.value.requestCount,
                    lastRequestSummary = "Listening on $displayUrl",
                    errorMessage = null,
                )
                displayUrl
            }.onFailure { err ->
                engine = null
                _state.update {
                    it.copy(
                        isRunning = false,
                        errorMessage = err.message ?: "Failed to start local HTTP server.",
                        lastRequestSummary = "Start failed",
                    )
                }
            }
        }
    }

    fun stop() {
        synchronized(engineLock) {
            val running = engine
            engine = null
            if (running != null) {
                runCatching { running.stop(gracePeriodMillis = 250, timeoutMillis = 1_000) }
            }
            _state.update {
                it.copy(
                    isRunning = false,
                    boundUrl = buildDisplayUrl(_config.value),
                    lanIp = detectLocalLanIpv4(),
                    port = _config.value.port,
                    bindLan = _config.value.bindLan,
                    lastRequestSummary = "Server stopped",
                )
            }
        }
    }

    private suspend fun authorize(call: ApplicationCall, cfg: LocalServerConfig): Boolean {
        if (!cfg.authEnabled) return true
        val authHeader = call.request.header(HttpHeaders.Authorization)
        if (!verifyBearerToken(authHeader, cfg.bearerToken, authEnabled = true)) {
            call.respondText(
                text = formatOpenAiError("Invalid or missing bearer token.", "authentication_error"),
                contentType = ContentType.Application.Json,
                status = HttpStatusCode.Unauthorized,
            )
            return false
        }
        return true
    }

    private suspend fun handleChatCompletion(
        call: ApplicationCall,
        request: ParsedChatRequest,
        cfg: LocalServerConfig,
    ) {
        val persona = activePersonaProvider() ?: PersonaEntity(
            id = "api-default-local",
            name = "Local API",
            systemPrompt = request.systemPrompt.ifBlank { "You are a concise, privacy-first local AI assistant." },
            preferredProvider = InferenceProvider.LOCAL,
            modelId = null,
            temperature = request.temperature ?: 0.7f,
            governanceMode = if (cfg.routeToolsThroughForgeGate) GovernanceMode.STRICT else GovernanceMode.OFF,
            isAirGapped = true,
        )
        val effectivePersona = if (cfg.routeToolsThroughForgeGate) {
            persona
        } else {
            persona.copy(governanceMode = GovernanceMode.OFF)
        }

        val completionId = "chatcmpl-${UUID.randomUUID().toString().take(12)}"
        val createdSec = System.currentTimeMillis() / 1000L
        val modelLabel = request.model.ifBlank { persona.modelId ?: "forgepal-local" }
        val turnId = "api-${System.currentTimeMillis()}"

        val baseSystemPrompt = request.systemPrompt.ifBlank { effectivePersona.systemPrompt }
        val localToolPrompt = if (cfg.routeToolsThroughForgeGate) {
            toolRegistry?.buildLocalToolSystemPrompt().orEmpty()
        } else {
            ""
        }
        val effectiveSystemPrompt = if (
            effectivePersona.preferredProvider == InferenceProvider.LOCAL && localToolPrompt.isNotBlank()
        ) {
            listOf(baseSystemPrompt.trim(), localToolPrompt).filter { it.isNotEmpty() }.joinToString("\n\n")
        } else {
            baseSystemPrompt
        }
        val toolsSchema = if (cfg.routeToolsThroughForgeGate) {
            toolRegistry?.exportOpenAiToolsSchema()?.takeIf { it.isNotBlank() && it != "[]" }
        } else {
            null
        }

        val inferenceRequest = InferenceRequest(
            prompt = request.userPrompt,
            systemPrompt = effectiveSystemPrompt,
            history = request.history,
            toolsJsonSchema = toolsSchema,
            temperature = request.temperature ?: effectivePersona.temperature,
            temperatureOverride = request.temperature,
            modelIdOverride = request.model.takeIf { it.isNotBlank() },
            maxTokens = request.maxTokens ?: 512,
        )

        if (request.stream) {
            call.respondTextWriter(
                contentType = ContentType.Text.EventStream,
                status = HttpStatusCode.OK,
            ) {
                var emittedAny = false
                providerRouter.routeGenerate(
                    sessionId = API_SESSION_ID,
                    persona = effectivePersona,
                    request = inferenceRequest,
                    cloudEscalate = false,
                ).collect { event ->
                    when (event) {
                        is AgentEvent.TokenChunk -> {
                            emittedAny = true
                            write(formatOpenAiSseChunk(completionId, createdSec, modelLabel, event.text))
                            flush()
                        }

                        is AgentEvent.ToolCallProposal -> {
                            if (cfg.routeToolsThroughForgeGate) {
                                val outcome = forgeGateInterceptor.interceptAndExecute(
                                    sessionId = API_SESSION_ID,
                                    turnId = turnId,
                                    persona = effectivePersona,
                                    proposal = event,
                                )
                                val note = summarizeToolOutcome(event.toolName, outcome)
                                emittedAny = true
                                write(formatOpenAiSseChunk(completionId, createdSec, modelLabel, note))
                                flush()
                            }
                        }

                        is AgentEvent.GuardPaused -> {
                            emittedAny = true
                            write(formatOpenAiSseChunk(completionId, createdSec, modelLabel, event.reason))
                            flush()
                        }

                        is AgentEvent.Completed -> {
                            if (!emittedAny && !event.errorMessage.isNullOrBlank()) {
                                write(formatOpenAiSseChunk(completionId, createdSec, modelLabel, event.errorMessage))
                                flush()
                            }
                            write(formatOpenAiSseFinishChunk(completionId, createdSec, modelLabel))
                            write("data: [DONE]\n\n")
                            flush()
                        }

                        is AgentEvent.UsageMetrics -> Unit
                    }
                }
            }
        } else {
            val content = StringBuilder()
            var promptTokens = 0
            var completionTokens = 0
            var errorText: String? = null

            providerRouter.routeGenerate(
                sessionId = API_SESSION_ID,
                persona = effectivePersona,
                request = inferenceRequest,
                cloudEscalate = false,
            ).collect { event ->
                when (event) {
                    is AgentEvent.TokenChunk -> content.append(event.text)
                    is AgentEvent.ToolCallProposal -> {
                        if (cfg.routeToolsThroughForgeGate) {
                            val outcome = forgeGateInterceptor.interceptAndExecute(
                                sessionId = API_SESSION_ID,
                                turnId = turnId,
                                persona = effectivePersona,
                                proposal = event,
                            )
                            content.append(summarizeToolOutcome(event.toolName, outcome))
                        }
                    }

                    is AgentEvent.GuardPaused -> {
                        if (content.isEmpty()) content.append(event.reason)
                    }

                    is AgentEvent.UsageMetrics -> {
                        promptTokens = event.promptTokens
                        completionTokens = event.generatedTokens
                    }

                    is AgentEvent.Completed -> {
                        if (content.isEmpty() && !event.errorMessage.isNullOrBlank()) {
                            errorText = event.errorMessage
                        }
                    }
                }
            }

            if (content.isEmpty() && !errorText.isNullOrBlank()) {
                call.respondText(
                    text = formatOpenAiError(errorText.orEmpty(), "server_error"),
                    contentType = ContentType.Application.Json,
                    status = HttpStatusCode.ServiceUnavailable,
                )
            } else {
                call.respondText(
                    text = formatOpenAiCompletionJson(
                        id = completionId,
                        createdSec = createdSec,
                        model = modelLabel,
                        content = content.toString(),
                        promptTokens = promptTokens,
                        completionTokens = completionTokens,
                    ),
                    contentType = ContentType.Application.Json,
                    status = HttpStatusCode.OK,
                )
            }
        }
    }

    private fun summarizeToolOutcome(toolName: String, outcome: InterceptionOutcome): String {
        return when (outcome) {
            is InterceptionOutcome.Allowed -> {
                val detail = when (val exec = outcome.executionResult) {
                    is ToolExecutionResult.Success -> exec.output
                    is ToolExecutionResult.Error -> "ERROR: ${exec.message}"
                }
                "\n[ForgeGate ALLOWED $toolName] $detail\n"
            }
            is InterceptionOutcome.Blocked -> "\n[ForgeGate BLOCKED $toolName] ${outcome.reason}\n"
            is InterceptionOutcome.Denied -> "\n[ForgeGate DENIED $toolName] ${outcome.reason}\n"
        }
    }

    private fun recordRequest(summary: String) {
        _state.update {
            it.copy(
                requestCount = it.requestCount + 1,
                lastRequestSummary = summary,
            )
        }
    }

    private fun loadConfig(): LocalServerConfig {
        val bindLan = prefs.getBoolean(KEY_BIND_LAN, false)
        val port = prefs.getInt(KEY_PORT, LocalServerConfig.DEFAULT_PORT)
            .coerceIn(LocalServerConfig.MIN_PORT, LocalServerConfig.MAX_PORT)
        val authEnabled = prefs.getBoolean(KEY_AUTH_ENABLED, true)
        val routeTools = prefs.getBoolean(KEY_ROUTE_TOOLS_FORGEGATE, true)
        val encryptedToken = prefs.getString(KEY_ENCRYPTED_TOKEN, null)
        val decryptedToken = encryptedToken?.let { cipher.decrypt(it) }.orEmpty()
        val token = decryptedToken.ifBlank {
            val fresh = generateSecureToken()
            runCatching {
                prefs.edit().putString(KEY_ENCRYPTED_TOKEN, cipher.encrypt(fresh)).apply()
            }
            fresh
        }
        return LocalServerConfig(
            bindLan = bindLan,
            port = port,
            authEnabled = authEnabled,
            bearerToken = token,
            routeToolsThroughForgeGate = routeTools,
        )
    }

    private fun persistConfig(cfg: LocalServerConfig) {
        val editor = prefs.edit()
            .putBoolean(KEY_BIND_LAN, cfg.bindLan)
            .putInt(KEY_PORT, cfg.port)
            .putBoolean(KEY_AUTH_ENABLED, cfg.authEnabled)
            .putBoolean(KEY_ROUTE_TOOLS_FORGEGATE, cfg.routeToolsThroughForgeGate)
        if (cfg.bearerToken.isNotBlank()) {
            runCatching {
                editor.putString(KEY_ENCRYPTED_TOKEN, cipher.encrypt(cfg.bearerToken))
            }
        }
        editor.apply()
    }

    private fun buildDisplayUrl(cfg: LocalServerConfig): String {
        val host = if (cfg.bindLan) detectLocalLanIpv4() ?: "0.0.0.0" else "127.0.0.1"
        return "http://$host:${cfg.port}"
    }

    internal data class ParsedChatRequest(
        val model: String,
        val systemPrompt: String,
        val userPrompt: String,
        val history: List<ChatTurn> = emptyList(),
        val stream: Boolean,
        val temperature: Float?,
        val maxTokens: Int?,
    )

    companion object {
        const val API_SESSION_ID = "local-openai-api"
        const val MAX_REQUEST_BYTES = 262_144
        private const val PREFS_NAME = "forgepal_local_api_prefs"
        private const val SERVER_KEY_ALIAS = "forgepal_local_api_token_aes256_gcm"
        private const val KEY_BIND_LAN = "bind_lan"
        private const val KEY_PORT = "port"
        private const val KEY_AUTH_ENABLED = "auth_enabled"
        private const val KEY_ENCRYPTED_TOKEN = "bearer_token_aes_gcm"
        private const val KEY_ROUTE_TOOLS_FORGEGATE = "route_tools_forgegate"

        fun generateSecureToken(): String {
            val bytes = ByteArray(16)
            SecureRandom().nextBytes(bytes)
            val hex = bytes.joinToString("") { "%02x".format(it) }
            return "fp-$hex"
        }

        fun verifyBearerToken(
            authorizationHeader: String?,
            expectedToken: String,
            authEnabled: Boolean = true,
        ): Boolean {
            if (!authEnabled) return true
            if (expectedToken.isBlank()) return false
            val header = authorizationHeader?.trim() ?: return false
            if (!header.startsWith("Bearer ", ignoreCase = true)) return false
            val provided = header.substring(7).trim()
            if (provided.isEmpty()) return false
            return MessageDigest.isEqual(
                provided.toByteArray(Charsets.UTF_8),
                expectedToken.toByteArray(Charsets.UTF_8),
            )
        }

        internal fun parseChatCompletionRequest(rawJson: String): ParsedChatRequest? {
            return runCatching {
                val obj = JSONObject(rawJson)
                val messages = obj.optJSONArray("messages") ?: return null
                var systemPrompt = ""
                val turns = mutableListOf<ChatTurn>()
                for (i in 0 until messages.length()) {
                    val m = messages.optJSONObject(i) ?: continue
                    val role = m.optString("role").lowercase()
                    val content = m.optString("content")
                    when (role) {
                        "system" -> systemPrompt = if (systemPrompt.isEmpty()) content else "$systemPrompt\n$content"
                        "user", "assistant", "tool" -> if (content.isNotBlank()) {
                            turns += ChatTurn(role = if (role == "tool") "user" else role, content = content)
                        }
                    }
                }
                val lastUserIdx = turns.indexOfLast { it.role == "user" }
                if (lastUserIdx < 0) return null
                val lastUserPrompt = turns[lastUserIdx].content
                val history = turns.take(lastUserIdx)
                val temp = if (obj.has("temperature") && !obj.isNull("temperature")) {
                    obj.optDouble("temperature", 0.7).toFloat().coerceIn(0f, 2f)
                } else {
                    null
                }
                val maxTokens = if (obj.has("max_tokens") && !obj.isNull("max_tokens")) {
                    obj.optInt("max_tokens", 512).coerceIn(1, 4096)
                } else {
                    null
                }
                ParsedChatRequest(
                    model = obj.optString("model", ""),
                    systemPrompt = systemPrompt,
                    userPrompt = lastUserPrompt,
                    history = history,
                    stream = obj.optBoolean("stream", false),
                    temperature = temp,
                    maxTokens = maxTokens,
                )
            }.getOrNull()
        }

        fun formatOpenAiModelsJson(models: List<ModelEntity>): String {
            val ordered = models.sortedByDescending { it.status == ModelStatus.READY }
            val data = JSONArray()
            val createdSec = System.currentTimeMillis() / 1000L
            for (model in ordered) {
                data.put(
                    JSONObject().apply {
                        put("id", model.id)
                        put("object", "model")
                        put("created", createdSec)
                        put("owned_by", "forgepal-local")
                        put("status", model.status.name)
                    },
                )
            }
            return JSONObject().apply {
                put("object", "list")
                put("data", data)
            }.toString()
        }

        fun formatOpenAiCompletionJson(
            id: String,
            createdSec: Long,
            model: String,
            content: String,
            promptTokens: Int = 0,
            completionTokens: Int = 0,
        ): String {
            val message = JSONObject().apply {
                put("role", "assistant")
                put("content", content)
            }
            val choice = JSONObject().apply {
                put("index", 0)
                put("message", message)
                put("finish_reason", "stop")
            }
            val usage = JSONObject().apply {
                put("prompt_tokens", promptTokens)
                put("completion_tokens", completionTokens)
                put("total_tokens", promptTokens + completionTokens)
            }
            return JSONObject().apply {
                put("id", id)
                put("object", "chat.completion")
                put("created", createdSec)
                put("model", model)
                put("choices", JSONArray().put(choice))
                put("usage", usage)
            }.toString()
        }

        fun formatOpenAiSseChunk(
            id: String,
            createdSec: Long,
            model: String,
            deltaContent: String,
        ): String {
            val delta = JSONObject().apply { put("content", deltaContent) }
            val choice = JSONObject().apply {
                put("index", 0)
                put("delta", delta)
                put("finish_reason", JSONObject.NULL)
            }
            val payload = JSONObject().apply {
                put("id", id)
                put("object", "chat.completion.chunk")
                put("created", createdSec)
                put("model", model)
                put("choices", JSONArray().put(choice))
            }
            return "data: $payload\n\n"
        }

        fun formatOpenAiSseFinishChunk(
            id: String,
            createdSec: Long,
            model: String,
        ): String {
            val choice = JSONObject().apply {
                put("index", 0)
                put("delta", JSONObject())
                put("finish_reason", "stop")
            }
            val payload = JSONObject().apply {
                put("id", id)
                put("object", "chat.completion.chunk")
                put("created", createdSec)
                put("model", model)
                put("choices", JSONArray().put(choice))
            }
            return "data: $payload\n\n"
        }

        fun formatOpenAiError(message: String, type: String): String {
            return JSONObject().apply {
                put(
                    "error",
                    JSONObject().apply {
                        put("message", message)
                        put("type", type)
                    },
                )
            }.toString()
        }

        fun detectLocalLanIpv4(): String? {
            return runCatching {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
                for (iface in interfaces) {
                    if (!iface.isUp || iface.isLoopback) continue
                    val addresses = iface.inetAddresses
                    for (addr in addresses) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                            return addr.hostAddress
                        }
                    }
                }
                null
            }.getOrNull()
        }
    }
}
