package com.example.core.governance

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

sealed interface ToolExecutionResult {
    data class Success(val output: String) : ToolExecutionResult
    data class Error(val message: String) : ToolExecutionResult
}

interface ToolDefinition {
    val name: String
    val description: String
    val parametersSchemaJson: String
    val isSideEffecting: Boolean
    suspend fun execute(argumentsJson: String): ToolExecutionResult
}

class ToolRegistry(
    initialTools: List<ToolDefinition> = emptyList(),
) {
    private val tools = ConcurrentHashMap<String, ToolDefinition>()

    init {
        initialTools.forEach { register(it) }
    }

    fun register(tool: ToolDefinition) {
        tools[tool.name] = tool
    }

    fun get(name: String): ToolDefinition? = tools[name]

    fun listAll(): List<ToolDefinition> = tools.values.sortedBy { it.name }

    fun exportOpenAiToolsSchema(): String {
        val arr = JSONArray()
        for (tool in listAll()) {
            val schema = runCatching { JSONObject(tool.parametersSchemaJson) }.getOrDefault(JSONObject())
            arr.put(
                JSONObject()
                    .put("type", "function")
                    .put(
                        "function",
                        JSONObject()
                            .put("name", tool.name)
                            .put("description", tool.description)
                            .put("parameters", schema),
                    ),
            )
        }
        return arr.toString()
    }

    fun buildLocalToolSystemPrompt(excludeTools: Set<String> = emptySet()): String {
        val items = listAll().filterNot { it.name in excludeTools }
        if (items.isEmpty()) return ""
        return buildString {
            append("Optional tools are available only when the user explicitly asks you to perform that action. ")
            append("For normal conversation, greetings, questions, or explanations, reply directly in plain text or markdown and do NOT call any tool or mention tool JSON schemas. ")
            append("When calling a tool, respond ONLY with a single JSON object: {\"tool\":\"<name>\",\"arguments\":{...}}.\n")
            append("Available tools:\n")
            items.forEach { tool ->
                append("- ").append(tool.name).append(": ").append(tool.description)
                    .append(" Schema: ").append(tool.parametersSchemaJson).append("\n")
            }
        }.trim()
    }
}
