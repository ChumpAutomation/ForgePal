package com.example.core.inference

import org.json.JSONObject

/**
 * Provides GBNF grammar specifications so llama.cpp grammar-constrained sampling
 * emits deterministic, syntactically valid JSON tool calls.
 */
object ToolCallGrammar {
    val JSON_TOOL_CALL_GBNF: String = """
        root   ::= object
        value  ::= object | array | string | number | ("true" | "false" | "null") ws
        object ::=
          "{" ws (
                    string ":" ws value
            ("," ws string ":" ws value)*
          )? "}" ws
        array  ::=
          "[" ws (
                    value
            ("," ws value)*
          )? "]" ws
        string ::=
          "\"" (
            [^"\\\x7F\x00-\x1F] |
            "\\" (["\\bfnrt] | "u" [0-9a-fA-F]{4})
          )* "\"" ws
        number ::= ("-"? ([0-9] | [1-9] [0-9]{0,15})) ("." [0-9]+)? ([eE] [-+]? [0-9]+)? ws
        ws ::= | " " | "\n" [ \t]{0,20}
    """.trimIndent()

    /**
     * Strict envelope requiring { "tool": "...", "arguments": { ... } }
     * for single-tool governance execution.
     */
    val STRICT_TOOL_ENVELOPE_GBNF: String = """
        root ::= "{" ws "\"tool\"" ws ":" ws string "," ws "\"arguments\"" ws ":" ws object "}" ws
        value  ::= object | array | string | number | ("true" | "false" | "null") ws
        object ::=
          "{" ws (
                    string ":" ws value
            ("," ws string ":" ws value)*
          )? "}" ws
        array  ::=
          "[" ws (
                    value
            ("," ws value)*
          )? "]" ws
        string ::=
          "\"" (
            [^"\\\x7F\x00-\x1F] |
            "\\" (["\\bfnrt] | "u" [0-9a-fA-F]{4})
          )* "\"" ws
        number ::= ("-"? ([0-9] | [1-9] [0-9]{0,15})) ("." [0-9]+)? ([eE] [-+]? [0-9]+)? ws
        ws ::= | " " | "\n" [ \t]{0,20}
    """.trimIndent()

    /**
     * Extracts a tool call proposal from either a pure JSON envelope or fenced JSON output.
     */
    fun parseToolCallProposal(rawOutput: String): AgentEvent.ToolCallProposal? {
        val candidate = extractJsonObject(rawOutput) ?: return null
        return runCatching {
            val obj = JSONObject(candidate)
            val toolName = obj.optString("tool").takeIf { it.isNotBlank() }
                ?: obj.optString("name").takeIf { it.isNotBlank() && obj.has("arguments") }
                ?: return null
            val argsObj = obj.optJSONObject("arguments") ?: JSONObject()
            AgentEvent.ToolCallProposal(
                toolName = toolName,
                argumentsJson = argsObj.toString(),
                rawJson = obj.toString(),
            )
        }.getOrNull()
    }

    internal fun extractJsonObject(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val unfenced = stripSingleCodeFence(trimmed)
        return if (unfenced.startsWith('{') && unfenced.endsWith('}')) unfenced else null
    }

    private fun stripSingleCodeFence(text: String): String {
        if (!text.startsWith("```") || !text.endsWith("```")) return text
        val firstNewline = text.indexOf('\n')
        if (firstNewline < 0) return text
        val body = text.substring(firstNewline + 1, text.length - 3).trim()
        return body
    }
}
