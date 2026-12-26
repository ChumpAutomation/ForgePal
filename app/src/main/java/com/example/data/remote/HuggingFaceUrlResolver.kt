package com.example.data.remote

import com.example.data.local.entity.ModelEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

data class ResolvedModelSource(
    val repoId: String,
    val repoUrl: String,
    val fileName: String,
    val fileSizeGb: Float,
    val quant: String,
    val sha256: String,
) {
    val uniqueKey: String get() = "$repoUrl|$fileName"
}

sealed interface UrlRefreshResult {
    data class Updated(val source: ResolvedModelSource) : UrlRefreshResult
    data class AlreadyValid(val source: ResolvedModelSource) : UrlRefreshResult
    data class Failed(val reason: String) : UrlRefreshResult
}

/**
 * Queries the public Hugging Face Hub REST API to verify or discover the newest
 * direct non-gated .gguf download URL, byte size, and LFS SHA-256 checksum.
 */
class HuggingFaceUrlResolver(
    private val httpClient: OkHttpClient = defaultClient,
) {

    suspend fun resolveLatestSource(
        model: ModelEntity,
        excludeKeys: Set<String> = emptySet(),
    ): UrlRefreshResult = withContext(Dispatchers.IO) {
        val checkedRepos = HashSet<String>()

        // 1) Check the model's current Hugging Face repo first.
        val currentRepoId = extractRepoId(model.repoUrl)
        if (currentRepoId != null) {
            checkedRepos.add(currentRepoId.lowercase(Locale.US))
            val currentResult = fetchRepoJson(currentRepoId)
            if (currentResult.isSuccess) {
                val parsed = parseRepoDetails(
                    repoId = currentRepoId,
                    json = currentResult.getOrThrow(),
                    preferredFileName = model.fileName,
                    preferredQuant = model.quant,
                    excludeKeys = excludeKeys,
                )
                if (parsed != null) {
                    val unchanged = parsed.repoUrl.equals(model.repoUrl, ignoreCase = false) &&
                        parsed.fileName == model.fileName &&
                        (parsed.sha256.isBlank() || parsed.sha256.equals(model.sha256, ignoreCase = true))
                    return@withContext if (unchanged) {
                        UrlRefreshResult.AlreadyValid(parsed)
                    } else {
                        UrlRefreshResult.Updated(parsed)
                    }
                }
            }
        }

        // 2) Online search fallback on Hugging Face Hub for newest public GGUF repo.
        var lastNetworkError: String? = null
        val queries = buildSearchQueries(model.name, model.fileName)
        for (query in queries) {
            val searchResult = fetchSearchJson(query)
            if (searchResult.isFailure) {
                lastNetworkError = searchResult.exceptionOrNull()?.message
                continue
            }
            val candidateRepos = parseSearchRepoIds(searchResult.getOrThrow())
            for (repoId in candidateRepos) {
                if (!checkedRepos.add(repoId.lowercase(Locale.US))) continue
                val repoResult = fetchRepoJson(repoId)
                if (repoResult.isFailure) {
                    lastNetworkError = repoResult.exceptionOrNull()?.message
                    continue
                }
                val parsed = parseRepoDetails(
                    repoId = repoId,
                    json = repoResult.getOrThrow(),
                    preferredFileName = model.fileName,
                    preferredQuant = model.quant,
                    excludeKeys = excludeKeys,
                )
                if (parsed != null) {
                    return@withContext UrlRefreshResult.Updated(parsed)
                }
            }
        }

        val detail = lastNetworkError?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        UrlRefreshResult.Failed(
            "No public GGUF download found on Hugging Face for ${model.name}$detail.",
        )
    }

    suspend fun resolveVoicePackSource(
        repoUrl: String,
        fileName: String,
        displayName: String,
        currentSha256: String,
    ): UrlRefreshResult = withContext(Dispatchers.IO) {
        val repoId = extractRepoId(repoUrl)
            ?: return@withContext UrlRefreshResult.Failed("Invalid Hugging Face repository URL for $displayName.")
        val repoResult = fetchRepoJson(repoId)
        if (repoResult.isFailure) {
            val detail = repoResult.exceptionOrNull()?.message?.let { " ($it)" }.orEmpty()
            return@withContext UrlRefreshResult.Failed("Could not reach Hugging Face for $displayName$detail.")
        }
        val parsed = parseVoicePackDetails(
            repoId = repoId,
            json = repoResult.getOrThrow(),
            targetFileName = fileName,
        ) ?: return@withContext UrlRefreshResult.Failed("File $fileName not found in $repoId on Hugging Face.")

        val unchanged = parsed.repoUrl == repoUrl &&
            parsed.fileName == fileName &&
            (parsed.sha256.isBlank() || parsed.sha256.equals(currentSha256, ignoreCase = true))
        if (unchanged) {
            UrlRefreshResult.AlreadyValid(parsed)
        } else {
            UrlRefreshResult.Updated(parsed)
        }
    }

    private fun fetchRepoJson(repoId: String): Result<String> = runCatching {
        val encodedRepo = repoId.split('/').joinToString("/") { encodeSegment(it) }
        val request = Request.Builder()
            .url("https://huggingface.co/api/models/$encodedRepo?blobs=true")
            .header("User-Agent", USER_AGENT)
            .build()
        httpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                error("HTTP ${resp.code}")
            }
            resp.body?.string() ?: error("Empty response")
        }
    }

    private fun fetchSearchJson(query: String): Result<String> = runCatching {
        val encodedQuery = URLEncoder.encode(query, Charsets.UTF_8.name())
        val url = "https://huggingface.co/api/models?search=$encodedQuery&filter=gguf&sort=downloads&direction=-1&limit=8"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()
        httpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                error("HTTP ${resp.code}")
            }
            resp.body?.string() ?: error("Empty response")
        }
    }

    companion object {
        private const val USER_AGENT = "ForgePal-Android/1.0"
        private const val BYTES_PER_GIB = 1024f * 1024f * 1024f
        private val QUANT_REGEX = Regex("(IQ[1-4]_[A-Z0-9_]+|Q[2-8]_[A-Z0-9_]+|Q[2-8]_0|F16|BF16)", RegexOption.IGNORE_CASE)
        private val SPLIT_SHARD_REGEX = Regex("-\\d{5}-of-\\d{5}\\.gguf$", RegexOption.IGNORE_CASE)
        private val SIZE_TOKEN_REGEX = Regex("\\b(\\d+(?:\\.\\d+)?[bB])\\b")
        private val VERSION_MINOR_REGEX = Regex("([A-Za-z]+)(\\d+)\\.\\d+")

        private val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }

        internal fun extractRepoId(rawUrl: String): String? {
            val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return null
            val host = uri.host?.lowercase(Locale.US) ?: return null
            if (host != "huggingface.co" && !host.endsWith(".huggingface.co")) return null
            val parts = uri.rawPath.orEmpty().trim('/').split('/').filter { it.isNotBlank() }
            if (parts.size < 2) return null
            val owner = parts[0]
            val repo = parts[1]
            if (owner.equals("api", ignoreCase = true) || repo.equals("resolve", ignoreCase = true)) {
                return null
            }
            return "$owner/$repo"
        }

        internal fun parseSearchRepoIds(json: String): List<String> = runCatching {
            val arr = JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    if (isGated(obj)) continue
                    val id = obj.optString("id").trim()
                    if (id.contains('/') && !id.contains(' ')) {
                        add(id)
                    }
                }
            }
        }.getOrDefault(emptyList())

        internal fun parseRepoDetails(
            repoId: String,
            json: String,
            preferredFileName: String,
            preferredQuant: String,
            excludeKeys: Set<String> = emptySet(),
        ): ResolvedModelSource? = runCatching {
            val root = JSONObject(json)
            if (isGated(root)) return@runCatching null

            val siblings = root.optJSONArray("siblings") ?: return@runCatching null
            data class Candidate(
                val rfilename: String,
                val fileName: String,
                val sizeBytes: Long,
                val sha256: String,
                val quant: String,
                val score: Int,
            )

            val normPreferredFile = preferredFileName.trim().lowercase(Locale.US)
            val normPreferredQuant = preferredQuant.trim().uppercase(Locale.US)

            val candidates = mutableListOf<Candidate>()
            for (i in 0 until siblings.length()) {
                val sib = siblings.optJSONObject(i) ?: continue
                val rfilename = sib.optString("rfilename").trim()
                if (rfilename.isEmpty()) continue
                val lower = rfilename.lowercase(Locale.US)
                if (!lower.endsWith(".gguf")) continue
                // Skip multimodal projector weights and multi-part shards.
                if (lower.contains("mmproj") || SPLIT_SHARD_REGEX.containsMatchIn(lower)) continue

                val fileName = rfilename.substringAfterLast('/')
                val resolveUrl = buildResolveUrl(repoId, rfilename)
                if ("$resolveUrl|$fileName" in excludeKeys) continue

                val lfs = sib.optJSONObject("lfs")
                val sizeBytes = lfs?.optLong("size", 0L)?.takeIf { it > 0L }
                    ?: sib.optLong("size", 0L).coerceAtLeast(0L)
                val sha256 = lfs?.optString("oid").orEmpty().trim().lowercase(Locale.US)
                    .takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
                    .orEmpty()
                val quant = inferQuant(fileName)

                val score = when {
                    fileName.lowercase(Locale.US) == normPreferredFile -> 100
                    normPreferredQuant.isNotBlank() && quant == normPreferredQuant -> 80
                    quant == "Q4_K_M" -> 70
                    quant == "Q4_K_S" -> 60
                    quant == "Q4_0" || quant == "IQ4_XS" -> 50
                    quant.startsWith("Q4") || quant.startsWith("IQ4") -> 45
                    quant.startsWith("Q5") -> 35
                    quant.startsWith("Q3") || quant.startsWith("IQ3") -> 25
                    else -> 10
                }
                candidates.add(Candidate(rfilename, fileName, sizeBytes, sha256, quant, score))
            }

            val best = candidates.maxWithOrNull(
                compareBy<Candidate> { it.score }
                    .thenBy { !it.rfilename.contains('/') } // prefer root files over subdirectories
                    .thenBy { if (it.sizeBytes > 0L) -it.sizeBytes else Long.MIN_VALUE },
            ) ?: return@runCatching null

            val sizeGb = if (best.sizeBytes > 0L) {
                (best.sizeBytes.toFloat() / BYTES_PER_GIB).coerceAtLeast(0.01f)
            } else {
                0f
            }

            ResolvedModelSource(
                repoId = repoId,
                repoUrl = buildResolveUrl(repoId, best.rfilename),
                fileName = best.fileName,
                fileSizeGb = sizeGb,
                quant = best.quant,
                sha256 = best.sha256,
            )
        }.getOrNull()

        internal fun parseVoicePackDetails(
            repoId: String,
            json: String,
            targetFileName: String,
        ): ResolvedModelSource? = runCatching {
            val root = JSONObject(json)
            if (isGated(root)) return@runCatching null
            val siblings = root.optJSONArray("siblings") ?: return@runCatching null
            val normTarget = targetFileName.trim().lowercase(Locale.US)
            for (i in 0 until siblings.length()) {
                val sib = siblings.optJSONObject(i) ?: continue
                val rfilename = sib.optString("rfilename").trim()
                if (rfilename.isEmpty()) continue
                val fileName = rfilename.substringAfterLast('/')
                if (fileName.lowercase(Locale.US) != normTarget) continue

                val lfs = sib.optJSONObject("lfs")
                val sizeBytes = lfs?.optLong("size", 0L)?.takeIf { it > 0L }
                    ?: sib.optLong("size", 0L).coerceAtLeast(0L)
                val sha256 = lfs?.optString("oid").orEmpty().trim().lowercase(Locale.US)
                    .takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
                    .orEmpty()
                return@runCatching ResolvedModelSource(
                    repoId = repoId,
                    repoUrl = buildResolveUrl(repoId, rfilename),
                    fileName = fileName,
                    fileSizeGb = if (sizeBytes > 0L) (sizeBytes.toFloat() / BYTES_PER_GIB) else 0f,
                    quant = "BIN",
                    sha256 = sha256,
                )
            }
            null
        }.getOrNull()

        internal fun buildSearchQueries(modelName: String, fileName: String = ""): List<String> {
            val queries = LinkedHashSet<String>()
            val cleanName = modelName.trim()
            if (cleanName.isNotEmpty()) {
                queries.add(cleanName)
                queries.add(cleanName.replace('-', ' ').replace(Regex("\\s+"), " ").trim())
            }
            val baseFile = fileName
                .removeSuffix(".gguf")
                .removeSuffix(".GGUF")
                .replace(QUANT_REGEX, "")
                .replace('-', ' ')
                .replace('_', ' ')
                .replace(Regex("\\s+"), " ")
                .trim()
            if (baseFile.length >= 4) {
                queries.add(baseFile)
            }
            // Drop minor version digit for families like "Qwen3.5-4B" -> "Qwen3 4B".
            val simplified = VERSION_MINOR_REGEX.replace(cleanName) { m -> "${m.groupValues[1]}${m.groupValues[2]}" }
                .replace('-', ' ')
                .replace(Regex("\\s+"), " ")
                .trim()
            if (simplified.isNotEmpty()) {
                queries.add(simplified)
            }
            // Also try "<family> <size>" (e.g., "Phi-4-mini", "SmolLM3").
            val sizeMatch = SIZE_TOKEN_REGEX.find(cleanName)
            val familyToken = cleanName.split('-', ' ').firstOrNull().orEmpty()
            if (familyToken.isNotBlank() && sizeMatch != null) {
                queries.add("$familyToken ${sizeMatch.groupValues[1]}")
            }
            if (familyToken.length >= 3) {
                queries.add(familyToken)
            }
            return queries.filter { it.length >= 3 }.take(6)
        }

        internal fun buildResolveUrl(repoId: String, rfilename: String): String {
            val encodedRepo = repoId.split('/').joinToString("/") { encodeSegment(it) }
            val encodedFile = rfilename.trimStart('/').split('/').joinToString("/") { encodeSegment(it) }
            return "https://huggingface.co/$encodedRepo/resolve/main/$encodedFile"
        }

        internal fun inferQuant(fileName: String): String =
            QUANT_REGEX.find(fileName)?.value?.uppercase(Locale.US) ?: "GGUF"

        private fun encodeSegment(segment: String): String =
            URLEncoder.encode(segment, Charsets.UTF_8.name()).replace("+", "%20")

        private fun isGated(obj: JSONObject): Boolean {
            if (!obj.has("gated") || obj.isNull("gated")) return false
            return when (val raw = obj.opt("gated")) {
                null -> false
                is Boolean -> raw
                is String -> raw.isNotBlank() && !raw.equals("false", ignoreCase = true)
                else -> false
            }
        }
    }
}
