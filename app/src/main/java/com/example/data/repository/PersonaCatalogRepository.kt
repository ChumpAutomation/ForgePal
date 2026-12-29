package com.example.data.repository

import android.content.Context
import com.example.core.portability.PersonaImportResult
import com.example.core.portability.PersonaPortability
import com.example.data.local.dao.PersonaDao
import com.example.data.local.entity.GovernanceMode
import com.example.data.local.entity.InferenceProvider
import com.example.data.local.entity.OutsideFetchMode
import com.example.data.local.entity.PersonaEntity
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Manages the seeded 13-persona catalog (`assets/personas_catalog.json`),
 * one-tap cloning, tone slider customization, Play-compliant safety guardrails,
 * and portable `.json` persona card export/import.
 */
class PersonaCatalogRepository(
    private val context: Context,
    private val personaDao: PersonaDao,
) {
    fun loadCatalogFromAssets(): List<PersonaEntity> {
        val raw = runCatching {
            context.assets.open(CATALOG_ASSET_PATH).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull() ?: return emptyList()
        return parseCatalogJson(raw)
    }

    suspend fun ensureCatalogSeeded() {
        val presets = loadCatalogFromAssets()
        if (presets.isNotEmpty()) {
            personaDao.insertAllIgnore(presets)
        }
    }

    suspend fun clonePersona(source: PersonaEntity, newName: String = "${source.name} (Copy)"): PersonaEntity {
        val cloned = source.copy(
            id = "custom-${UUID.randomUUID().toString().take(8)}",
            name = newName.trim().ifEmpty { "${source.name} (Copy)" },
        )
        personaDao.upsertPersona(cloned)
        return cloned
    }

    suspend fun updateToneSliders(
        personaId: String,
        sarcasm: Float,
        verbosity: Float,
        chaos: Float,
    ): PersonaEntity? {
        val current = personaDao.getPersonaById(personaId) ?: return null
        val updated = current.copy(
            toneSarcasm = sarcasm.coerceIn(0f, 1f),
            toneVerbosity = verbosity.coerceIn(0f, 1f),
            toneChaos = chaos.coerceIn(0f, 1f),
        )
        personaDao.upsertPersona(updated)
        return updated
    }

    suspend fun updateOutsideFetchConfig(
        personaId: String,
        allowOutsideFetch: Boolean,
        outsideFetchMode: String,
    ): PersonaEntity? {
        val current = personaDao.getPersonaById(personaId) ?: return null
        val validMode = outsideFetchMode.uppercase()
            .takeIf {
                it == OutsideFetchMode.OFF ||
                    it == OutsideFetchMode.FALLBACK_WHEN_NOT_IN_PDF ||
                    it == OutsideFetchMode.ALWAYS_ALLOWED
            } ?: OutsideFetchMode.OFF
        val updated = current.copy(
            allowOutsideFetch = !current.isAirGapped && allowOutsideFetch,
            outsideFetchMode = if (current.isAirGapped || !allowOutsideFetch) OutsideFetchMode.OFF else validMode,
        )
        personaDao.upsertPersona(updated)
        return updated
    }

    suspend fun updateBoundTools(personaId: String, toolIds: List<String>): PersonaEntity? {
        val current = personaDao.getPersonaById(personaId) ?: return null
        val arr = JSONArray()
        toolIds.distinct().forEach { arr.put(it) }
        val updated = current.copy(boundToolsJson = arr.toString())
        personaDao.upsertPersona(updated)
        return updated
    }

    fun exportPersonaCardJson(persona: PersonaEntity): String =
        PersonaPortability.exportToJson(listOf(persona), emptyList())

    suspend fun importPersonaCardJson(rawJson: String): Result<PersonaEntity> {
        return when (val res = PersonaPortability.importFromJson(rawJson)) {
            is PersonaImportResult.Error -> Result.failure(IllegalArgumentException(res.message))
            is PersonaImportResult.Success -> {
                val imported = res.bundle.personas.first()
                val safe = imported.copy(
                    id = if (imported.id.startsWith("catalog-")) {
                        "custom-${UUID.randomUUID().toString().take(8)}"
                    } else {
                        imported.id
                    },
                    systemPrompt = enforcePlaySafetyGuardrails(imported.systemPrompt),
                )
                personaDao.upsertPersona(safe)
                Result.success(safe)
            }
        }
    }

    companion object {
        const val CATALOG_ASSET_PATH = "personas_catalog.json"

        const val PLAY_SAFETY_FOOTER =
            "Safety boundaries: Never provide instructions for self-harm, illegal acts, hate speech/slurs, or explicit sexual content."

        fun enforcePlaySafetyGuardrails(systemPrompt: String): String {
            val trimmed = systemPrompt.trim()
            if (trimmed.contains("self-harm", ignoreCase = true) &&
                trimmed.contains("illegal", ignoreCase = true) &&
                trimmed.contains("hate speech", ignoreCase = true)
            ) {
                return trimmed
            }
            return if (trimmed.isEmpty()) PLAY_SAFETY_FOOTER else "$trimmed\n\n$PLAY_SAFETY_FOOTER"
        }

        fun parseBoundToolIds(boundToolsJson: String): Set<String> {
            return runCatching {
                val arr = JSONArray(boundToolsJson)
                buildSet {
                    for (i in 0 until arr.length()) {
                        val v = arr.optString(i).trim()
                        if (v.isNotEmpty()) add(v)
                    }
                }
            }.getOrDefault(emptySet())
        }

        fun parseCatalogJson(rawJson: String): List<PersonaEntity> {
            val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()
            val arr = root.optJSONArray("personas") ?: return emptyList()
            val list = mutableListOf<PersonaEntity>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                val name = obj.optString("name").trim()
                if (id.isEmpty() || name.isEmpty()) continue
                val isAirGapped = obj.optBoolean("isAirGapped", false)
                val provider = if (isAirGapped) {
                    InferenceProvider.LOCAL
                } else {
                    runCatching {
                        InferenceProvider.valueOf(obj.optString("preferredProvider", "LOCAL").uppercase())
                    }.getOrDefault(InferenceProvider.LOCAL)
                }
                val governance = runCatching {
                    GovernanceMode.valueOf(obj.optString("governanceMode", "OFF").uppercase())
                }.getOrDefault(GovernanceMode.OFF)
                val boundTools = obj.optJSONArray("boundTools")?.toString() ?: "[]"
                val mode = obj.optString("outsideFetchMode", OutsideFetchMode.OFF).uppercase()
                    .takeIf {
                        it == OutsideFetchMode.OFF ||
                            it == OutsideFetchMode.FALLBACK_WHEN_NOT_IN_PDF ||
                            it == OutsideFetchMode.ALWAYS_ALLOWED
                    } ?: OutsideFetchMode.OFF
                list += PersonaEntity(
                    id = id,
                    name = name,
                    systemPrompt = enforcePlaySafetyGuardrails(obj.optString("systemPrompt")),
                    preferredProvider = provider,
                    modelId = obj.optString("modelId").trim().ifEmpty { null },
                    temperature = obj.optDouble("temperature", 0.6).toFloat().coerceIn(0f, 1.5f),
                    contextLength = obj.optInt("contextLength", 4096).coerceIn(512, 32768),
                    governanceMode = governance,
                    isAirGapped = isAirGapped,
                    category = obj.optString("category", "Everyday Helpers").trim().ifEmpty { "Everyday Helpers" },
                    isSpicy18Plus = obj.optBoolean("isSpicy18Plus", false),
                    allowOutsideFetch = !isAirGapped && obj.optBoolean("allowOutsideFetch", false),
                    outsideFetchMode = if (isAirGapped) OutsideFetchMode.OFF else mode,
                    boundToolsJson = boundTools,
                    toneSarcasm = obj.optDouble("toneSarcasm", 0.0).toFloat().coerceIn(0f, 1f),
                    toneVerbosity = obj.optDouble("toneVerbosity", 0.5).toFloat().coerceIn(0f, 1f),
                    toneChaos = obj.optDouble("toneChaos", 0.0).toFloat().coerceIn(0f, 1f),
                )
            }
            return list
        }
    }
}
