package com.example.data.repository

import com.example.data.local.dao.ModelDao
import com.example.data.local.entity.ModelEntity
import com.example.data.local.entity.ModelStatus
import kotlinx.coroutines.flow.Flow
import java.net.URI
import java.util.UUID

sealed interface AddCustomModelResult {
    data class Success(val model: ModelEntity) : AddCustomModelResult
    data class ValidationError(val message: String) : AddCustomModelResult
    data class Failure(val message: String) : AddCustomModelResult
}

data class CustomGgufRequest(
    val rawUrl: String,
    val displayName: String = "",
    val quant: String = "Q4_K_M",
    val estimatedSizeGb: Float = 2.0f,
    val bestUseTag: String = "Custom GGUF",
    val description: String = "",
    val sha256: String = "",
)

class ModelCatalogRepository(
    private val modelDao: ModelDao,
) {
    val models: Flow<List<ModelEntity>> = modelDao.observeAllModels()

    suspend fun ensureDefaultCatalogSeeded() {
        modelDao.insertAllIgnore(DEFAULT_CATALOG_MODELS)
        DEFAULT_CATALOG_MODELS.forEach { model ->
            val legacyUrls = LEGACY_BROKEN_URL_LISTS[model.id] ?: return@forEach
            modelDao.repairStaleCatalogUrl(
                id = model.id,
                legacyRepoUrls = legacyUrls,
                newName = model.name,
                newRepoUrl = model.repoUrl,
                newFileName = model.fileName,
                newFileSizeGb = model.fileSizeGb,
                newRamTier = model.ramTier,
                newDescription = model.description,
            )
        }
    }

    suspend fun getModelById(id: String): ModelEntity? = modelDao.getModelById(id)

    suspend fun updateModelState(
        id: String,
        status: ModelStatus,
        progress: Float,
        localPath: String?,
    ) {
        modelDao.updateModelState(
            id = id,
            status = status,
            progress = progress.coerceIn(0f, 1f),
            localPath = localPath,
        )
    }

    suspend fun updateDownloadProgress(id: String, status: ModelStatus, progress: Float) {
        modelDao.updateDownloadProgress(
            id = id,
            status = status,
            progress = progress.coerceIn(0f, 1f),
        )
    }

    suspend fun removeCustomModel(id: String): Boolean = modelDao.deleteCustomModel(id) > 0

    suspend fun updateModelSource(
        id: String,
        source: com.example.data.remote.ResolvedModelSource,
        fallbackSizeGb: Float,
    ): Boolean = runCatching {
        val effectiveSizeGb = if (source.fileSizeGb > 0f) source.fileSizeGb else fallbackSizeGb
        modelDao.updateModelSource(
            id = id,
            repoUrl = source.repoUrl,
            fileName = source.fileName,
            fileSizeGb = effectiveSizeGb,
            quant = source.quant,
            sha256 = source.sha256,
            ramTier = inferRamTier(effectiveSizeGb),
        )
        true
    }.getOrDefault(false)

    suspend fun getModelsWithLocalFiles(): List<ModelEntity> = modelDao.getModelsWithLocalPath()

    suspend fun insertCustomModel(request: CustomGgufRequest): AddCustomModelResult {
        val validation = validateAndNormalizeCustomUrl(request.rawUrl)
            ?: return AddCustomModelResult.ValidationError(
                "Provide a valid HTTPS Hugging Face URL ending in .gguf.",
            )

        if (!request.estimatedSizeGb.isFinite() || request.estimatedSizeGb <= 0f || request.estimatedSizeGb > 128f) {
            return AddCustomModelResult.ValidationError(
                "Estimated size must be between 0.01 GB and 128 GB.",
            )
        }

        val normalizedSha = request.sha256.trim().lowercase()
        if (normalizedSha.isNotEmpty() && !SHA256_REGEX.matches(normalizedSha)) {
            return AddCustomModelResult.ValidationError(
                "SHA-256 must be exactly 64 hexadecimal characters or blank.",
            )
        }

        val inferredName = request.displayName.trim().ifEmpty {
            validation.fileName.removeSuffix(".gguf")
                .removeSuffix(".GGUF")
                .replace(Regex("[-_]+"), " ")
                .trim()
                .ifEmpty { "Custom Model" }
        }
        val normalizedQuant = request.quant.trim().ifEmpty {
            inferQuantFromFileName(validation.fileName)
        }
        val normalizedTag = request.bestUseTag.trim().ifEmpty { "Custom GGUF" }
        val normalizedDescription = request.description.trim().ifEmpty {
            "User-added GGUF weights from ${validation.host} (${validation.fileName})."
        }

        val entity = ModelEntity(
            id = "custom-${UUID.randomUUID().toString().take(8)}",
            name = inferredName,
            repoUrl = validation.normalizedUrl,
            fileName = validation.fileName,
            fileSizeGb = request.estimatedSizeGb,
            quant = normalizedQuant,
            bestUseTag = normalizedTag,
            description = normalizedDescription,
            sha256 = normalizedSha,
            localPath = null,
            status = ModelStatus.NOT_DOWNLOADED,
            progress = 0f,
            ramTier = inferRamTier(request.estimatedSizeGb),
            isCustom = true,
        )

        return try {
            modelDao.upsertModel(entity)
            AddCustomModelResult.Success(entity)
        } catch (t: Throwable) {
            AddCustomModelResult.Failure(t.message ?: "Unable to insert custom model.")
        }
    }

    data class NormalizedHfUrl(
        val normalizedUrl: String,
        val host: String,
        val fileName: String,
    )

    companion object {
        private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")
        private val QUANT_REGEX = Regex("(IQ[1-4]_[A-Z0-9_]+|Q[2-8]_[A-Z0-9_]+|F16|BF16)", RegexOption.IGNORE_CASE)

        internal fun validateAndNormalizeCustomUrl(rawUrl: String): NormalizedHfUrl? {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) return null
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            if (!"https".equals(uri.scheme, ignoreCase = true)) return null
            val host = uri.host?.lowercase() ?: return null
            val isHuggingFaceHost = host == "huggingface.co" || host.endsWith(".huggingface.co")
            if (!isHuggingFaceHost) return null

            val rawPath = uri.rawPath ?: return null
            if (!rawPath.lowercase().endsWith(".gguf")) return null

            val normalizedPath = rawPath.replace("/blob/", "/resolve/")
            val fileName = normalizedPath.substringAfterLast('/').trim()
            if (fileName.isEmpty() || fileName.contains("..") || fileName.length > 200) return null

            val rebuilt = URI(
                "https",
                uri.userInfo,
                host,
                uri.port,
                normalizedPath,
                uri.rawQuery,
                null,
            ).toString()

            return NormalizedHfUrl(
                normalizedUrl = rebuilt,
                host = host,
                fileName = fileName,
            )
        }

        private fun inferQuantFromFileName(fileName: String): String =
            QUANT_REGEX.find(fileName)?.value?.uppercase() ?: "GGUF"

        private fun inferRamTier(fileSizeGb: Float): String {
            val required = 1.35f * fileSizeGb + 2.5f
            return when {
                required <= 4.2f -> "4GB+"
                required <= 6.2f -> "6GB+"
                required <= 8.5f -> "8GB+"
                required <= 12.2f -> "12GB+"
                else -> "16GB+"
            }
        }

        internal val LEGACY_BROKEN_URLS: Map<String, String> = mapOf(
            "qwen35-0.8b-q4km" to "https://huggingface.co/Qwen/Qwen3.5-0.8B-GGUF/resolve/main/qwen3.5-0.8b-q4_k_m.gguf",
            "lfm3-1.7b-q4km" to "https://huggingface.co/LiquidAI/LFM3-1.7B-GGUF/resolve/main/lfm3-1.7b-q4_k_m.gguf",
            "smollm3-3b-q4km" to "https://huggingface.co/HuggingFaceTB/SmolLM3-3B-GGUF/resolve/main/smollm3-3b-q4_k_m.gguf",
            "phi4-mini-3.8b-q4km" to "https://huggingface.co/microsoft/Phi-4-mini-instruct-gguf/resolve/main/phi-4-mini-instruct-q4_k_m.gguf",
            "qwen35-4b-q4km" to "https://huggingface.co/Qwen/Qwen3.5-4B-GGUF/resolve/main/qwen3.5-4b-q4_k_m.gguf",
            "gemma4-e4b-q4km" to "https://huggingface.co/google/gemma-4-E4B-it-GGUF/resolve/main/gemma-4-e4b-it-q4_k_m.gguf",
            "qwen35-9b-q4km" to "https://huggingface.co/Qwen/Qwen3.5-9B-GGUF/resolve/main/qwen3.5-9b-q4_k_m.gguf",
        )

        // Includes prior URLs broken by missing filenames, unsupported lfm3 arch, or MTP Qwen3.5 (requires llama.cpp b9180+).
        internal val LEGACY_BROKEN_URL_LISTS: Map<String, List<String>> = mapOf(
            "qwen35-0.8b-q4km" to listOf(
                LEGACY_BROKEN_URLS.getValue("qwen35-0.8b-q4km"),
                "https://huggingface.co/bartowski/Qwen_Qwen3.5-0.8B-GGUF/resolve/main/Qwen3.5-0.8B-Q4_K_M.gguf",
                "https://huggingface.co/bartowski/Qwen_Qwen3.5-0.8B-GGUF/resolve/main/Qwen_Qwen3.5-0.8B-Q4_K_M.gguf",
            ),
            "lfm3-1.7b-q4km" to listOf(
                LEGACY_BROKEN_URLS.getValue("lfm3-1.7b-q4km"),
                "https://huggingface.co/LiquidAI/LFM3-1.7B-GGUF/resolve/main/LFM3-1.7B-Q4_K_M.gguf",
            ),
            "smollm3-3b-q4km" to listOf(
                LEGACY_BROKEN_URLS.getValue("smollm3-3b-q4km"),
                "https://huggingface.co/bartowski/HuggingFaceTB_SmolLM3-3B-GGUF/resolve/main/SmolLM3-3B-Q4_K_M.gguf",
            ),
            "phi4-mini-3.8b-q4km" to listOf(
                LEGACY_BROKEN_URLS.getValue("phi4-mini-3.8b-q4km"),
            ),
            "qwen35-4b-q4km" to listOf(
                LEGACY_BROKEN_URLS.getValue("qwen35-4b-q4km"),
                "https://huggingface.co/bartowski/Qwen_Qwen3.5-4B-GGUF/resolve/main/Qwen3.5-4B-Q4_K_M.gguf",
                "https://huggingface.co/bartowski/Qwen_Qwen3.5-4B-GGUF/resolve/main/Qwen_Qwen3.5-4B-Q4_K_M.gguf",
            ),
            "gemma4-e4b-q4km" to listOf(
                LEGACY_BROKEN_URLS.getValue("gemma4-e4b-q4km"),
            ),
            "qwen35-9b-q4km" to listOf(
                LEGACY_BROKEN_URLS.getValue("qwen35-9b-q4km"),
                "https://huggingface.co/lmstudio-community/Qwen3.5-9B-GGUF/resolve/main/Qwen3.5-9B-Q4_K_M.gguf",
            ),
        )

        val DEFAULT_CATALOG_MODELS: List<ModelEntity> = listOf(
            ModelEntity(
                id = "qwen35-0.8b-q4km",
                name = "Qwen3-0.6B",
                repoUrl = "https://huggingface.co/unsloth/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q4_K_M.gguf",
                fileName = "Qwen3-0.6B-Q4_K_M.gguf",
                fileSizeGb = 0.40f,
                quant = "Q4_K_M",
                bestUseTag = "Ultra-Fast Utility",
                description = "Sub-gigabyte dense Qwen3 model tuned for instant classification, JSON extraction, and low-heat responses on entry devices.",
                sha256 = "",
                ramTier = "4GB+",
            ),
            ModelEntity(
                id = "lfm3-1.7b-q4km",
                name = "LFM2.5-1.2B-Instruct",
                repoUrl = "https://huggingface.co/LiquidAI/LFM2.5-1.2B-Instruct-GGUF/resolve/main/LFM2.5-1.2B-Instruct-Q4_K_M.gguf",
                fileName = "LFM2.5-1.2B-Instruct-Q4_K_M.gguf",
                fileSizeGb = 0.73f,
                quant = "Q4_K_M",
                bestUseTag = "Efficient Edge Chat",
                description = "Compact LFM2.5 hybrid architecture natively supported on-device for minimal KV-cache growth and battery-friendly chat.",
                sha256 = "",
                ramTier = "4GB+",
            ),
            ModelEntity(
                id = "smollm3-3b-q4km",
                name = "SmolLM3-3B",
                repoUrl = "https://huggingface.co/bartowski/HuggingFaceTB_SmolLM3-3B-GGUF/resolve/main/HuggingFaceTB_SmolLM3-3B-Q4_K_M.gguf",
                fileName = "HuggingFaceTB_SmolLM3-3B-Q4_K_M.gguf",
                fileSizeGb = 1.92f,
                quant = "Q4_K_M",
                bestUseTag = "Balanced Daily Driver",
                description = "Strong instruction following and multilingual summarization at a modest memory footprint ideal for 6GB–8GB handsets.",
                sha256 = "",
                ramTier = "6GB+",
            ),
            ModelEntity(
                id = "phi4-mini-3.8b-q4km",
                name = "Phi-4-mini-3.8B",
                repoUrl = "https://huggingface.co/bartowski/microsoft_Phi-4-mini-instruct-GGUF/resolve/main/microsoft_Phi-4-mini-instruct-Q4_K_M.gguf",
                fileName = "microsoft_Phi-4-mini-instruct-Q4_K_M.gguf",
                fileSizeGb = 2.49f,
                quant = "Q4_K_M",
                bestUseTag = "Structured Tool Calling",
                description = "High logic density for step-by-step math, code snippets, and strict schema-constrained tool invocations under governance.",
                sha256 = "",
                ramTier = "6GB+",
            ),
            ModelEntity(
                id = "qwen35-4b-q4km",
                name = "Qwen3-4B",
                repoUrl = "https://huggingface.co/unsloth/Qwen3-4B-GGUF/resolve/main/Qwen3-4B-Q4_K_M.gguf",
                fileName = "Qwen3-4B-Q4_K_M.gguf",
                fileSizeGb = 2.50f,
                quant = "Q4_K_M",
                bestUseTag = "Reasoning & Coding",
                description = "Sweet-spot 8GB dense Qwen3 model combining strong reasoning and technical drafting with full llama.cpp compatibility.",
                sha256 = "",
                ramTier = "6GB+",
            ),
            ModelEntity(
                id = "gemma4-e4b-q4km",
                name = "Gemma 4 E4B",
                repoUrl = "https://huggingface.co/unsloth/gemma-4-E4B-it-GGUF/resolve/main/gemma-4-E4B-it-Q4_K_M.gguf",
                fileName = "gemma-4-E4B-it-Q4_K_M.gguf",
                fileSizeGb = 5.03f,
                quant = "Q4_K_M",
                bestUseTag = "Long Context & Synthesis",
                description = "Effective 4B parameter mobile-first checkpoint optimized for long-document synthesis, clean prose, and reliable grounding.",
                sha256 = "",
                ramTier = "8GB+",
            ),
            ModelEntity(
                id = "qwen35-9b-q4km",
                name = "Qwen3-8B",
                repoUrl = "https://huggingface.co/unsloth/Qwen3-8B-GGUF/resolve/main/Qwen3-8B-Q4_K_M.gguf",
                fileName = "Qwen3-8B-Q4_K_M.gguf",
                fileSizeGb = 5.03f,
                quant = "Q4_K_M",
                bestUseTag = "Workstation-Class Local",
                description = "High-capacity dense Qwen3 model for 12GB–16GB+ devices delivering nuanced analysis, complex refactoring, and deep multi-step tool chains.",
                sha256 = "",
                ramTier = "12GB+",
            ),
        )
    }
}
