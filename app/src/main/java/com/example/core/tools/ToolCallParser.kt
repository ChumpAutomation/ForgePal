package com.example.core.tools

import org.json.JSONObject

data class ParsedToolCall(
    val toolId: String,
    val arguments: Map<String, String>,
    val rawPayload: String,
)

/**
 * Resilient parser for tool call proposals emitted by small (1B-4B) local models.
 * - First strips all `<retrieved_context>...</retrieved_context>` blocks so passive PDF/web
 *   text can never inject or trigger tool calls.
 * - Accepts `<tool_call>...</tool_call>`, markdown-fenced ```json blocks, and raw JSON objects.
 * - Never throws on malformed/truncated output.
 */
object ToolCallParser {
    private val RETRIEVED_CONTEXT_REGEX = Regex(
        """<retrieved_context\b[^>]*>.*?</retrieved_context>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val TOOL_CALL_TAG_REGEX = Regex(
        """<tool_call\b[^>]*>(.*?)</tool_call>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val FENCED_JSON_REGEX = Regex(
        """```(?:json)?\s*(\{.*?\})\s*```""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val TRAILING_COMMA_REGEX = Regex(""",\s*([}\]])""")

    fun stripRetrievedContext(text: String): String =
        text.replace(RETRIEVED_CONTEXT_REGEX, " ")

    fun parse(rawModelOutput: String): List<ParsedToolCall> {
        if (rawModelOutput.isBlank()) return emptyList()
        val isolated = stripRetrievedContext(rawModelOutput)
        val found = mutableListOf<ParsedToolCall>()
        val seen = mutableSetOf<String>()

        fun tryAdd(candidateJson: String) {
            val parsed = parseSingleObject(candidateJson) ?: return
            val sig = "${parsed.toolId}:${parsed.arguments.entries.sortedBy { it.key }.joinToString("|") { "${it.key}=${it.value}" }}"
            if (seen.add(sig)) {
                found += parsed
            }
        }

        // 1. Explicit <tool_call>...</tool_call> tags
        TOOL_CALL_TAG_REGEX.findAll(isolated).forEach { m ->
            extractJsonObjects(m.groupValues[1]).forEach(::tryAdd)
        }

        // 2. Markdown-fenced ```json { ... } ``` blocks
        if (found.isEmpty()) {
            FENCED_JSON_REGEX.findAll(isolated).forEach { m ->
                tryAdd(m.groupValues[1])
            }
        }

        // 3. Raw balanced JSON objects embedded in prose
        if (found.isEmpty()) {
            extractJsonObjects(isolated).forEach(::tryAdd)
        }

        return found
    }

    private fun parseSingleObject(raw: String): ParsedToolCall? {
        val cleaned = raw.trim().replace(TRAILING_COMMA_REGEX, "$1")
        if (!cleaned.startsWith("{") || !cleaned.endsWith("}")) return null
        val obj = runCatching { JSONObject(cleaned) }.getOrNull() ?: return null

        val toolName = listOf("tool", "tool_name", "name", "action")
            .firstNotNullOfOrNull { key ->
                obj.optString(key).trim().takeIf { it.isNotEmpty() }
            } ?: return null

        val argsMap = linkedMapOf<String, String>()
        val argsObj = obj.optJSONObject("args")
            ?: obj.optJSONObject("arguments")
            ?: obj.optJSONObject("params")
        if (argsObj != null) {
            val keys = argsObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = argsObj.opt(k)
                if (v != null && v != JSONObject.NULL) {
                    argsMap[k] = v.toString()
                }
            }
        } else {
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k in setOf("tool", "tool_name", "name", "action", "type")) continue
                val v = obj.opt(k)
                if (v != null && v != JSONObject.NULL) {
                    argsMap[k] = v.toString()
                }
            }
        }

        return ParsedToolCall(
            toolId = normalizeToolId(toolName),
            arguments = argsMap,
            rawPayload = cleaned,
        )
    }

    private fun normalizeToolId(raw: String): String =
        raw.trim().lowercase().replace('-', '_').replace(' ', '_')

    private fun extractJsonObjects(text: String): List<String> {
        val results = mutableListOf<String>()
        var depth = 0
        var start = -1
        var inString = false
        var escape = false
        for (i in text.indices) {
            val ch = text[i]
            if (escape) {
                escape = false
                continue
            }
            if (ch == '\\' && inString) {
                escape = true
                continue
            }
            if (ch == '"') {
                inString = !inString
                continue
            }
            if (inString) continue
            if (ch == '{') {
                if (depth == 0) start = i
                depth += 1
            } else if (ch == '}') {
                if (depth > 0) {
                    depth -= 1
                    if (depth == 0 && start >= 0) {
                        results += text.substring(start, i + 1)
                        start = -1
                    }
                }
            }
        }
        return results
    }
}
