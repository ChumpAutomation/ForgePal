package com.example.core.portability

import com.example.data.local.entity.GovernanceMode
import com.example.data.local.entity.InferenceProvider
import com.example.data.local.entity.PersonaEntity
import com.example.data.local.entity.PolicyActionMode
import com.example.data.local.entity.PolicyRuleEntity
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class PersonaBundle(
    val personas: List<PersonaEntity>,
    val toolRules: List<PolicyRuleEntity>,
)

sealed interface PersonaImportResult {
    data class Success(val bundle: PersonaBundle) : PersonaImportResult
    data class Error(val message: String) : PersonaImportResult
}

/**
 * Portable, cloud-free JSON export/import format for Personas and Tool Policy Rules.
 * Intentionally excludes API keys, credentials, bearer tokens, and chat histories.
 */
object PersonaPortability {
    const val SCHEMA_VERSION = "forgepal-personas-v1"
    const val MAX_IMPORT_BYTES = 512_000

    fun exportToJson(
        personas: List<PersonaEntity>,
        toolRules: List<PolicyRuleEntity>,
    ): String {
        val root = JSONObject()
        root.put("schema", SCHEMA_VERSION)
        root.put("exportedAtMillis", System.currentTimeMillis())

        val personaArray = JSONArray()
        for (p in personas) {
            personaArray.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    put("systemPrompt", p.systemPrompt)
                    put("preferredProvider", p.preferredProvider.name)
                    put("modelId", p.modelId ?: JSONObject.NULL)
                    put("temperature", p.temperature.toDouble())
                    put("contextLength", p.contextLength)
                    put("governanceMode", p.governanceMode.name)
                    put("isAirGapped", p.isAirGapped)
                    put("category", p.category)
                    put("isSpicy18Plus", p.isSpicy18Plus)
                    put("allowOutsideFetch", p.allowOutsideFetch)
                    put("outsideFetchMode", p.outsideFetchMode)
                    put("boundToolsJson", p.boundToolsJson)
                    put("toneSarcasm", p.toneSarcasm.toDouble())
                    put("toneVerbosity", p.toneVerbosity.toDouble())
                    put("toneChaos", p.toneChaos.toDouble())
                },
            )
        }
        root.put("personas", personaArray)

        val ruleArray = JSONArray()
        for (r in toolRules) {
            ruleArray.put(
                JSONObject().apply {
                    put("toolName", r.toolName)
                    put("displayName", r.displayName)
                    put("description", r.description)
                    put("actionMode", r.actionMode.name)
                    put("allowedPatterns", runCatching { JSONArray(r.allowedPatternsJson) }.getOrDefault(JSONArray()))
                    put("maxCallsPerTurn", r.maxCallsPerTurn)
                    put("requireSemanticJudge", r.requireSemanticJudge)
                },
            )
        }
        root.put("toolRules", ruleArray)

        return root.toString(2)
    }

    fun importFromJson(rawJson: String): PersonaImportResult {
        if (rawJson.isBlank()) {
            return PersonaImportResult.Error("JSON input is empty.")
        }
        if (rawJson.toByteArray(Charsets.UTF_8).size > MAX_IMPORT_BYTES) {
            return PersonaImportResult.Error("JSON file exceeds 512 KB limit.")
        }

        val root = runCatching { JSONObject(rawJson) }.getOrNull()
            ?: return PersonaImportResult.Error("Invalid JSON syntax.")

        val personaArray = root.optJSONArray("personas")
            ?: return PersonaImportResult.Error("Missing 'personas' array in JSON.")

        val personas = mutableListOf<PersonaEntity>()
        for (i in 0 until personaArray.length()) {
            val obj = personaArray.optJSONObject(i)
                ?: return PersonaImportResult.Error("Persona entry #$i is not a JSON object.")
            val name = obj.optString("name").trim()
            if (name.isEmpty()) {
                return PersonaImportResult.Error("Persona entry #$i is missing a name.")
            }
            val rawId = obj.optString("id").trim().ifEmpty { "persona-${UUID.randomUUID().toString().take(8)}" }
            val isAirGapped = obj.optBoolean("isAirGapped", false)
            val parsedProvider = runCatching {
                InferenceProvider.valueOf(obj.optString("preferredProvider", "LOCAL").uppercase())
            }.getOrDefault(InferenceProvider.LOCAL)
            val provider = if (isAirGapped) InferenceProvider.LOCAL else parsedProvider
            val governance = runCatching {
                GovernanceMode.valueOf(obj.optString("governanceMode", "STRICT").uppercase())
            }.getOrDefault(GovernanceMode.STRICT)
            val modelId = if (obj.isNull("modelId")) null else obj.optString("modelId").trim().ifEmpty { null }
            val temperature = obj.optDouble("temperature", 0.6).toFloat().coerceIn(0f, 1.5f)
            val contextLength = obj.optInt("contextLength", 4096).coerceIn(512, 32768)
            val systemPrompt = obj.optString("systemPrompt").trim()
                .ifEmpty { "You are a concise, privacy-first local AI assistant." }
            val category = obj.optString("category", "Everyday Helpers").trim().ifEmpty { "Everyday Helpers" }
            val isSpicy = obj.optBoolean("isSpicy18Plus", false)
            val allowOutside = !isAirGapped && obj.optBoolean("allowOutsideFetch", false)
            val fetchMode = obj.optString("outsideFetchMode", "OFF").uppercase()
                .takeIf { it in setOf("OFF", "FALLBACK_WHEN_NOT_IN_PDF", "ALWAYS_ALLOWED") } ?: "OFF"
            val boundToolsJson = obj.optJSONArray("boundTools")?.toString()
                ?: obj.optString("boundToolsJson", "[]").ifBlank { "[]" }
            val toneSarcasm = obj.optDouble("toneSarcasm", 0.0).toFloat().coerceIn(0f, 1f)
            val toneVerbosity = obj.optDouble("toneVerbosity", 0.5).toFloat().coerceIn(0f, 1f)
            val toneChaos = obj.optDouble("toneChaos", 0.0).toFloat().coerceIn(0f, 1f)

            personas += PersonaEntity(
                id = rawId,
                name = name,
                systemPrompt = systemPrompt,
                preferredProvider = provider,
                modelId = modelId,
                temperature = temperature,
                contextLength = contextLength,
                governanceMode = governance,
                isAirGapped = isAirGapped,
                category = category,
                isSpicy18Plus = isSpicy,
                allowOutsideFetch = allowOutside,
                outsideFetchMode = fetchMode,
                boundToolsJson = boundToolsJson,
                toneSarcasm = toneSarcasm,
                toneVerbosity = toneVerbosity,
                toneChaos = toneChaos,
            )
        }

        val rules = mutableListOf<PolicyRuleEntity>()
        val ruleArray = root.optJSONArray("toolRules")
        if (ruleArray != null) {
            for (i in 0 until ruleArray.length()) {
                val obj = ruleArray.optJSONObject(i) ?: continue
                val toolName = obj.optString("toolName").trim()
                if (toolName.isEmpty()) continue
                val actionMode = runCatching {
                    PolicyActionMode.valueOf(obj.optString("actionMode", "ASK_HUMAN").uppercase())
                }.getOrDefault(PolicyActionMode.ASK_HUMAN)
                val patternsJson = obj.optJSONArray("allowedPatterns")?.toString()
                    ?: obj.optString("allowedPatternsJson", "[]")
                rules += PolicyRuleEntity(
                    toolName = toolName,
                    displayName = obj.optString("displayName", toolName),
                    description = obj.optString("description", ""),
                    actionMode = actionMode,
                    allowedPatternsJson = patternsJson,
                    maxCallsPerTurn = obj.optInt("maxCallsPerTurn", 3).coerceIn(1, 20),
                    requireSemanticJudge = obj.optBoolean("requireSemanticJudge", false),
                )
            }
        }

        if (personas.isEmpty()) {
            return PersonaImportResult.Error("No valid personas found in JSON.")
        }

        return PersonaImportResult.Success(PersonaBundle(personas = personas, toolRules = rules))
    }
}
