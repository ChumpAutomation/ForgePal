package com.example

import com.example.data.remote.HuggingFaceUrlResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class Stage8UrlResolverTest {

    @Test
    fun extractRepoId_parsesHuggingFaceUrlsAndRejectsOthers() {
        assertEquals(
            "Qwen/Qwen3-4B-GGUF",
            HuggingFaceUrlResolver.extractRepoId(
                "https://huggingface.co/Qwen/Qwen3-4B-GGUF/resolve/main/Qwen3-4B-Q4_K_M.gguf",
            ),
        )
        assertEquals(
            "bartowski/microsoft_Phi-4-mini-instruct-GGUF",
            HuggingFaceUrlResolver.extractRepoId(
                "https://huggingface.co/bartowski/microsoft_Phi-4-mini-instruct-GGUF",
            ),
        )
        assertNull(HuggingFaceUrlResolver.extractRepoId("https://example.com/owner/repo/file.gguf"))
        assertNull(HuggingFaceUrlResolver.extractRepoId("not-a-url"))
    }

    @Test
    fun parseSearchRepoIds_skipsGatedRepositories() {
        val sample = """
            [
              {"id": "google/gated-model-gguf", "gated": "manual"},
              {"id": "org/bool-gated-gguf", "gated": true},
              {"id": "Qwen/Qwen3-4B-GGUF", "gated": false},
              {"id": "ggml-org/SmolLM3-3B-GGUF"}
            ]
        """.trimIndent()
        val ids = HuggingFaceUrlResolver.parseSearchRepoIds(sample)
        assertEquals(listOf("Qwen/Qwen3-4B-GGUF", "ggml-org/SmolLM3-3B-GGUF"), ids)
    }

    @Test
    fun parseRepoDetails_picksBestNonMmprojGgufAndExtractsSha256AndSize() {
        val sha = "a".repeat(64)
        val json = """
            {
              "id": "Qwen/Qwen3-4B-GGUF",
              "gated": false,
              "siblings": [
                {"rfilename": "README.md"},
                {"rfilename": "mmproj-model-f16.gguf", "size": 500000000},
                {"rfilename": "model-q4_k_m-00001-of-00002.gguf", "size": 1000000000},
                {
                  "rfilename": "Qwen3-4B-Q4_K_M.gguf",
                  "lfs": {"size": 2684354560, "oid": "$sha"}
                },
                {"rfilename": "Qwen3-4B-Q8_0.gguf", "size": 4294967296}
              ]
            }
        """.trimIndent()

        val resolved = HuggingFaceUrlResolver.parseRepoDetails(
            repoId = "Qwen/Qwen3-4B-GGUF",
            json = json,
            preferredFileName = "old-name.gguf",
            preferredQuant = "Q4_K_M",
        )
        assertNotNull(resolved)
        assertEquals("Qwen3-4B-Q4_K_M.gguf", resolved!!.fileName)
        assertEquals(
            "https://huggingface.co/Qwen/Qwen3-4B-GGUF/resolve/main/Qwen3-4B-Q4_K_M.gguf",
            resolved.repoUrl,
        )
        assertEquals("Q4_K_M", resolved.quant)
        assertEquals(sha, resolved.sha256)
        assertEquals(2.5f, resolved.fileSizeGb, 0.02f)

        // Excluded key skips already-used URL/file pair and picks next best.
        val fallback = HuggingFaceUrlResolver.parseRepoDetails(
            repoId = "Qwen/Qwen3-4B-GGUF",
            json = json,
            preferredFileName = "old-name.gguf",
            preferredQuant = "Q4_K_M",
            excludeKeys = setOf(resolved.uniqueKey),
        )
        assertNotNull(fallback)
        assertEquals("Qwen3-4B-Q8_0.gguf", fallback!!.fileName)
    }

    @Test
    fun parseRepoDetails_rejectsGatedRepo() {
        val json = """{"id":"org/gated","gated":"auto","siblings":[{"rfilename":"m.gguf","size":1234}]}"""
        assertNull(HuggingFaceUrlResolver.parseRepoDetails("org/gated", json, "m.gguf", "Q4_K_M"))
    }

    @Test
    fun buildSearchQueries_producesCleanFallbackQueries() {
        val queries = HuggingFaceUrlResolver.buildSearchQueries("Qwen3.5-4B", "qwen3.5-4b-q4_k_m.gguf")
        assertTrue(queries.contains("Qwen3.5-4B"))
        assertTrue(queries.any { it.contains("Qwen3") })
        assertFalse(queries.any { it.contains(".gguf") })
    }
}
