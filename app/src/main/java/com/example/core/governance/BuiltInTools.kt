package com.example.core.governance

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.example.core.security.ApiCredentialStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.math.pow

class CalculatorTool : ToolDefinition {
    override val name: String = "calculator"
    override val description: String = "Evaluates safe arithmetic expressions (+, -, *, /, %, ^, parentheses)."
    override val parametersSchemaJson: String =
        """{"type":"object","properties":{"expression":{"type":"string"}},"required":["expression"]}"""
    override val isSideEffecting: Boolean = false

    override suspend fun execute(argumentsJson: String): ToolExecutionResult {
        val expr = runCatching { JSONObject(argumentsJson).optString("expression") }.getOrDefault("").trim()
        if (expr.isEmpty() || expr.length > 256) {
            return ToolExecutionResult.Error("Provide a valid expression (1–256 chars).")
        }
        return runCatching {
            val result = SafeArithmeticParser(expr).parse()
            if (!result.isFinite()) {
                ToolExecutionResult.Error("Expression evaluated to a non-finite value.")
            } else {
                val formatted = if (result % 1.0 == 0.0 && kotlin.math.abs(result) < 1e15) {
                    result.toLong().toString()
                } else {
                    result.toString()
                }
                ToolExecutionResult.Success(formatted)
            }
        }.getOrElse { err ->
            ToolExecutionResult.Error("Invalid expression: ${err.message ?: "parse error"}")
        }
    }

    private class SafeArithmeticParser(private val input: String) {
        private var pos = 0

        fun parse(): Double {
            val value = parseExpression()
            skipSpaces()
            if (pos < input.length) {
                throw IllegalArgumentException("Unexpected character '${input[pos]}' at index $pos")
            }
            return value
        }

        private fun parseExpression(): Double {
            var left = parseTerm()
            while (true) {
                skipSpaces()
                left = when {
                    match('+') -> left + parseTerm()
                    match('-') -> left - parseTerm()
                    else -> return left
                }
            }
        }

        private fun parseTerm(): Double {
            var left = parsePower()
            while (true) {
                skipSpaces()
                left = when {
                    match('*') -> left * parsePower()
                    match('/') -> {
                        val right = parsePower()
                        if (right == 0.0) throw ArithmeticException("Division by zero")
                        left / right
                    }
                    match('%') -> left % parsePower()
                    else -> return left
                }
            }
        }

        private fun parsePower(): Double {
            val base = parseFactor()
            skipSpaces()
            return if (match('^')) base.pow(parsePower()) else base
        }

        private fun parseFactor(): Double {
            skipSpaces()
            if (match('+')) return parseFactor()
            if (match('-')) return -parseFactor()
            if (match('(')) {
                val value = parseExpression()
                skipSpaces()
                if (!match(')')) throw IllegalArgumentException("Missing closing parenthesis")
                return value
            }
            val start = pos
            while (pos < input.length && (input[pos].isDigit() || input[pos] == '.')) pos++
            if (pos == start) throw IllegalArgumentException("Expected number at index $pos")
            return input.substring(start, pos).toDouble()
        }

        private fun skipSpaces() {
            while (pos < input.length && input[pos].isWhitespace()) pos++
        }

        private fun match(ch: Char): Boolean {
            if (pos < input.length && input[pos] == ch) {
                pos++
                return true
            }
            return false
        }
    }
}

class LocalFileReadWriteTool(
    context: Context,
) : ToolDefinition {
    override val name: String = "local_file_rw"
    override val description: String = "Reads, writes, or lists files confined to app-private forgepal_workspace."
    override val parametersSchemaJson: String =
        """{"type":"object","properties":{"action":{"type":"string","enum":["read","write","list"]},"path":{"type":"string"},"content":{"type":"string"}},"required":["action"]}"""
    override val isSideEffecting: Boolean = true

    private val workspaceRoot: File = File(context.applicationContext.filesDir, "forgepal_workspace").apply {
        if (!exists()) mkdirs()
    }

    override suspend fun execute(argumentsJson: String): ToolExecutionResult = withContext(Dispatchers.IO) {
        val obj = runCatching { JSONObject(argumentsJson) }.getOrNull()
            ?: return@withContext ToolExecutionResult.Error("Malformed JSON arguments.")
        val action = obj.optString("action").lowercase().trim()
        val relPath = obj.optString("path").trim()

        when (action) {
            "list" -> {
                val names = workspaceRoot.walkTopDown()
                    .filter { it.isFile }
                    .map { it.relativeTo(workspaceRoot).path }
                    .toList()
                ToolExecutionResult.Success(if (names.isEmpty()) "(workspace empty)" else names.joinToString("\n"))
            }

            "read" -> {
                val target = resolveConfinedFile(relPath)
                    ?: return@withContext ToolExecutionResult.Error(
                        "Use a relative path inside forgepal_workspace (e.g. 'notes.txt'), or action='list' to browse.",
                    )
                if (!target.exists() || !target.isFile) {
                    return@withContext ToolExecutionResult.Error("File not found: $relPath")
                }
                ToolExecutionResult.Success(target.readText(Charsets.UTF_8))
            }

            "write" -> {
                val target = resolveConfinedFile(relPath)
                    ?: return@withContext ToolExecutionResult.Error(
                        "Use a relative path inside forgepal_workspace (e.g. 'notes.txt').",
                    )
                val content = obj.optString("content", "")
                if (content.length > MAX_WRITE_BYTES) {
                    return@withContext ToolExecutionResult.Error("Write payload exceeds 512 KB limit.")
                }
                target.parentFile?.mkdirs()
                target.writeText(content, Charsets.UTF_8)
                ToolExecutionResult.Success("Wrote ${content.length} chars to $relPath.")
            }

            else -> ToolExecutionResult.Error("Unsupported action '$action'. Use read, write, or list.")
        }
    }

    private fun resolveConfinedFile(relativePath: String): File? {
        if (relativePath.isBlank() || relativePath.contains('\u0000')) {
            return null
        }
        val normalized = relativePath
            .replace('\\', '/')
            .removePrefix("./")
            .removePrefix("/forgepal_workspace/")
            .removePrefix("forgepal_workspace/")
            .removePrefix("./")
        if (normalized.isBlank() || normalized.startsWith("/")) {
            return null
        }
        val candidate = File(workspaceRoot, normalized)
        val rootCanonical = workspaceRoot.canonicalPath
        val targetCanonical = candidate.canonicalPath
        return if (targetCanonical.startsWith(rootCanonical + File.separator)) candidate else null
    }

    companion object {
        private const val MAX_WRITE_BYTES = 512 * 1024
    }
}

class WebSearchTool(
    private val httpClient: OkHttpClient = defaultToolHttpClient(),
) : ToolDefinition {
    override val name: String = "web_search"
    override val description: String = "Performs a safe HTTPS instant-answer lookup for a concise query."
    override val parametersSchemaJson: String =
        """{"type":"object","properties":{"query":{"type":"string"},"url":{"type":"string"}},"required":["query"]}"""
    override val isSideEffecting: Boolean = false

    override suspend fun execute(argumentsJson: String): ToolExecutionResult = withContext(Dispatchers.IO) {
        val obj = runCatching { JSONObject(argumentsJson) }.getOrNull()
            ?: return@withContext ToolExecutionResult.Error("Malformed JSON arguments.")
        val query = obj.optString("query").trim()
        if (query.isEmpty() || query.length > 200) {
            return@withContext ToolExecutionResult.Error("Query must be 1–200 characters.")
        }
        val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
        val targetUrl = obj.optString("url").trim()
            .ifEmpty { "https://api.duckduckgo.com/?q=$encoded&format=json&no_html=1&skip_disambig=1" }

        val validated = ApiCredentialStore.validateAndNormalizeBaseUrl(targetUrl)
            ?: return@withContext ToolExecutionResult.Error("Blocked non-HTTPS or private search URL.")

        runCatching {
            val req = Request.Builder()
                .url(validated)
                .header("Accept", "application/json")
                .header("User-Agent", "ForgePal-Android/1.0")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    ToolExecutionResult.Error("Search endpoint returned HTTP ${resp.code}.")
                } else {
                    val body = resp.body?.string().orEmpty().take(MAX_RESPONSE_CHARS)
                    ToolExecutionResult.Success(body.ifBlank { "No instant answer returned." })
                }
            }
        }.getOrElse { err ->
            ToolExecutionResult.Error("Web search failed (${err.javaClass.simpleName}).")
        }
    }

    companion object {
        private const val MAX_RESPONSE_CHARS = 4096
    }
}

class HttpWebhookTool(
    private val httpClient: OkHttpClient = defaultToolHttpClient(),
) : ToolDefinition {
    override val name: String = "http_webhook"
    override val description: String = "Dispatches an outbound JSON payload to an allowlisted public HTTPS webhook."
    override val parametersSchemaJson: String =
        """{"type":"object","properties":{"url":{"type":"string"},"method":{"type":"string","enum":["POST","GET"]},"payload":{"type":"object"}},"required":["url"]}"""
    override val isSideEffecting: Boolean = true

    override suspend fun execute(argumentsJson: String): ToolExecutionResult = withContext(Dispatchers.IO) {
        val obj = runCatching { JSONObject(argumentsJson) }.getOrNull()
            ?: return@withContext ToolExecutionResult.Error("Malformed JSON arguments.")
        val rawUrl = obj.optString("url").trim()
        val validatedUrl = ApiCredentialStore.validateAndNormalizeBaseUrl(rawUrl)
            ?: return@withContext ToolExecutionResult.Error("Webhook blocked: public HTTPS URL required.")
        val method = obj.optString("method", "POST").uppercase().trim()
        val payload = obj.optJSONObject("payload")?.toString() ?: "{}"

        runCatching {
            val builder = Request.Builder()
                .url(validatedUrl)
                .header("User-Agent", "ForgePal-Android/1.0")
            when (method) {
                "GET" -> builder.get()
                "POST" -> builder.post(payload.toRequestBody(JSON_MEDIA_TYPE))
                else -> return@withContext ToolExecutionResult.Error("Unsupported HTTP method '$method'.")
            }
            httpClient.newCall(builder.build()).execute().use { resp ->
                if (resp.isSuccessful) {
                    ToolExecutionResult.Success("Webhook HTTP ${resp.code}: ${resp.body?.string().orEmpty().take(512)}")
                } else {
                    ToolExecutionResult.Error("Webhook failed with HTTP ${resp.code}.")
                }
            }
        }.getOrElse { err ->
            ToolExecutionResult.Error("Webhook error (${err.javaClass.simpleName}).")
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

class DeviceClipboardTool(
    context: Context,
) : ToolDefinition {
    override val name: String = "device_clipboard"
    override val description: String = "Reads or writes plain text on the Android system clipboard."
    override val parametersSchemaJson: String =
        """{"type":"object","properties":{"action":{"type":"string","enum":["read","write"]},"text":{"type":"string"}},"required":["action"]}"""
    override val isSideEffecting: Boolean = true

    private val appContext = context.applicationContext

    override suspend fun execute(argumentsJson: String): ToolExecutionResult = withContext(Dispatchers.Main) {
        val obj = runCatching { JSONObject(argumentsJson) }.getOrNull()
            ?: return@withContext ToolExecutionResult.Error("Malformed JSON arguments.")
        val manager = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return@withContext ToolExecutionResult.Error("ClipboardManager unavailable.")

        when (obj.optString("action").lowercase().trim()) {
            "read" -> {
                val clip = manager.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
                val text = clip?.coerceToText(appContext)?.toString().orEmpty()
                ToolExecutionResult.Success(text.ifEmpty { "(clipboard empty)" })
            }

            "write" -> {
                val text = obj.optString("text", "")
                if (text.length > MAX_CLIP_CHARS) {
                    return@withContext ToolExecutionResult.Error("Clipboard text exceeds 16 KB limit.")
                }
                manager.setPrimaryClip(ClipData.newPlainText("ForgePal", text))
                ToolExecutionResult.Success("Copied ${text.length} chars to clipboard.")
            }

            else -> ToolExecutionResult.Error("Unsupported action. Use read or write.")
        }
    }

    companion object {
        private const val MAX_CLIP_CHARS = 16 * 1024
    }
}

private fun defaultToolHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(20, TimeUnit.SECONDS)
    .followRedirects(false)
    .build()
