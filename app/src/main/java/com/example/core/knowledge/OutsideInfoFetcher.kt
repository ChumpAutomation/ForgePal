package com.example.core.knowledge

import com.example.data.local.entity.OutsideFetchMode
import com.example.data.local.entity.PersonaEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Opt-in, zero-API-key outside information fetcher strictly gated by both persona settings
 * and global Air-Gap mode. All network calls are cooperatively cancellable.
 */
class OutsideInfoFetcher(
    private val httpClient: OkHttpClient = defaultClient,
    private val wikipediaBaseUrl: String = WIKIPEDIA_SUMMARY_BASE_URL,
    private val duckDuckGoBaseUrl: String = DUCKDUCKGO_API_BASE_URL,
    private val customSearchEndpoint: String? = null,
    private val allowInsecureForTests: Boolean = false,
) {
    suspend fun fetchIfAllowed(
        persona: PersonaEntity,
        userQuery: String,
        isGlobalAirGapActive: Boolean,
        localHasStrongMatch: Boolean,
        maxTokens: Int = DEFAULT_OUTSIDE_MAX_TOKENS,
    ): List<CitationSource> = withContext(Dispatchers.IO) {
        if (!canFetchOutside(persona, isGlobalAirGapActive, localHasStrongMatch)) {
            return@withContext emptyList()
        }
        val cleanQuery = userQuery.trim()
        if (cleanQuery.isEmpty()) return@withContext emptyList()

        val results = mutableListOf<CitationSource>()
        val pastedUrl = URL_REGEX.find(cleanQuery)?.value
        if (pastedUrl != null && isUrlPermitted(pastedUrl, allowInsecureForTests)) {
            fetchReadableUrl(pastedUrl)?.let { results += it }
        }

        if (results.isEmpty() && !customSearchEndpoint.isNullOrBlank() &&
            isUrlPermitted(customSearchEndpoint, allowInsecureForTests)
        ) {
            fetchCustomSearch(customSearchEndpoint, cleanQuery)?.let { results.addAll(it) }
        }

        if (results.isEmpty()) {
            val encoded = URLEncoder.encode(cleanQuery.replace(URL_REGEX, "").trim().ifEmpty { cleanQuery }, "UTF-8")
            fetchWikipediaSummary(encoded)?.let { results += it }
            if (results.isEmpty()) {
                fetchDuckDuckGoInstantAnswer(encoded)?.let { results += it }
            }
        }

        val charBudget = (maxTokens * PersonaContextRetriever.CHARS_PER_TOKEN).coerceAtLeast(200)
        var used = 0
        results.mapNotNull { src ->
            val rem = charBudget - used
            if (rem < 60) return@mapNotNull null
            val trimmed = src.excerpt.trim().take(rem)
            if (trimmed.isEmpty()) return@mapNotNull null
            used += trimmed.length
            src.copy(excerpt = trimmed)
        }
    }

    private suspend fun fetchReadableUrl(url: String): CitationSource? {
        val html = executeGetCancellable(url) ?: return null
        val title = TITLE_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim().orEmpty().ifEmpty { url }
        val text = stripHtmlToPlainText(html)
        if (text.length < 20) return null
        return CitationSource(
            docName = title.take(80),
            pageNumber = 0,
            excerpt = text.take(1600),
            url = url,
            isOutsideSource = true,
        )
    }

    private suspend fun fetchWikipediaSummary(encodedQuery: String): CitationSource? {
        val url = "${wikipediaBaseUrl.trimEnd('/')}/$encodedQuery"
        if (!isUrlPermitted(url, allowInsecureForTests)) return null
        val body = executeGetCancellable(url) ?: return null
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val extract = json.optString("extract").trim()
        if (extract.isEmpty()) return null
        val title = json.optString("title").trim().ifEmpty { "Wikipedia" }
        val pageUrl = json.optJSONObject("content_urls")
            ?.optJSONObject("desktop")
            ?.optString("page")
            ?.takeIf { it.isNotBlank() }
            ?: url
        return CitationSource(
            docName = title,
            pageNumber = 0,
            excerpt = extract,
            url = pageUrl,
            isOutsideSource = true,
        )
    }

    private suspend fun fetchDuckDuckGoInstantAnswer(encodedQuery: String): CitationSource? {
        val sep = if (duckDuckGoBaseUrl.contains("?")) "&" else "?"
        val url = "$duckDuckGoBaseUrl${sep}q=$encodedQuery&format=json&no_html=1&skip_disambig=1"
        if (!isUrlPermitted(url, allowInsecureForTests)) return null
        val body = executeGetCancellable(url) ?: return null
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val abstractText = json.optString("AbstractText").trim()
        val answer = json.optString("Answer").trim()
        val text = abstractText.ifEmpty { answer }
        if (text.isEmpty()) return null
        val heading = json.optString("Heading").trim().ifEmpty { "Web Reference" }
        val srcUrl = json.optString("AbstractURL").trim().ifEmpty { null }
        return CitationSource(
            docName = heading,
            pageNumber = 0,
            excerpt = text,
            url = srcUrl,
            isOutsideSource = true,
        )
    }

    private suspend fun fetchCustomSearch(endpoint: String, query: String): List<CitationSource>? {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = if (endpoint.contains("{query}")) {
            endpoint.replace("{query}", encoded)
        } else {
            val sep = if (endpoint.contains("?")) "&" else "?"
            "$endpoint${sep}q=$encoded"
        }
        val body = executeGetCancellable(url) ?: return null
        val json = runCatching { JSONObject(body) }.getOrNull()
        if (json == null) {
            val plain = stripHtmlToPlainText(body).take(1200)
            if (plain.isEmpty()) return null
            return listOf(CitationSource(docName = "Custom Search", excerpt = plain, url = url, isOutsideSource = true))
        }
        val arr = json.optJSONArray("results") ?: return null
        return buildList {
            for (i in 0 until minOf(arr.length(), 3)) {
                val obj = arr.optJSONObject(i) ?: continue
                val snippet = obj.optString("snippet").ifEmpty { obj.optString("content") }.trim()
                if (snippet.isEmpty()) continue
                add(
                    CitationSource(
                        docName = obj.optString("title", "Search Result").trim().ifEmpty { "Search Result" },
                        excerpt = snippet,
                        url = obj.optString("url").trim().ifEmpty { null },
                        isOutsideSource = true,
                    ),
                )
            }
        }
    }

    private suspend fun executeGetCancellable(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "ForgePal-Android/1.0")
            .get()
            .build()
        val call = httpClient.newCall(req)
        val handle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        return try {
            call.execute().use { res ->
                currentCoroutineContext().ensureActive()
                if (!res.isSuccessful) return null
                res.body?.string()?.take(MAX_RESPONSE_CHARS)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            null
        } finally {
            handle?.dispose()
        }
    }

    companion object {
        const val WIKIPEDIA_SUMMARY_BASE_URL = "https://en.wikipedia.org/api/rest_v1/page/summary"
        const val DUCKDUCKGO_API_BASE_URL = "https://api.duckduckgo.com/"
        const val DEFAULT_OUTSIDE_MAX_TOKENS = 600
        private const val MAX_RESPONSE_CHARS = 128_000

        private val URL_REGEX = Regex("""https?://[^\s<>"]+""", RegexOption.IGNORE_CASE)
        private val TITLE_REGEX = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val SCRIPT_STYLE_REGEX = Regex("""<(script|style|noscript|svg)[^>]*>.*?</\1>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
        private val WS_REGEX = Regex("""\s+""")

        private val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(8L, TimeUnit.SECONDS)
                .readTimeout(12L, TimeUnit.SECONDS)
                .followRedirects(true)
                .build()
        }

        fun canFetchOutside(
            persona: PersonaEntity,
            isGlobalAirGapActive: Boolean,
            localHasStrongMatch: Boolean,
        ): Boolean {
            if (isGlobalAirGapActive || persona.isAirGapped || !persona.allowOutsideFetch) return false
            return when (persona.outsideFetchMode.uppercase()) {
                OutsideFetchMode.ALWAYS_ALLOWED -> true
                OutsideFetchMode.FALLBACK_WHEN_NOT_IN_PDF -> !localHasStrongMatch
                else -> false
            }
        }

        fun stripHtmlToPlainText(html: String): String =
            html.replace(SCRIPT_STYLE_REGEX, " ")
                .replace(HTML_TAG_REGEX, " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&nbsp;", " ")
                .replace(WS_REGEX, " ")
                .trim()

        private fun isUrlPermitted(url: String, allowInsecureForTests: Boolean): Boolean =
            url.startsWith("https://", ignoreCase = true) ||
                (allowInsecureForTests && url.startsWith("http://127.0.0.1"))
    }
}
