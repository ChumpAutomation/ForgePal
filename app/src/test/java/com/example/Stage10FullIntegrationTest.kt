package com.example

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.github.GitHubPushClient
import com.example.core.governance.CalculatorTool
import com.example.core.governance.ToolRegistry
import com.example.core.inference.ChatTurn
import com.example.core.inference.InferenceRequest
import com.example.core.inference.LlamaJniBridge
import com.example.core.inference.OpenRouterCloudEngine
import com.example.core.security.ApiCredentialStore
import com.example.core.server.LocalApiServer
import com.example.data.local.ForgePalDatabase
import com.example.data.local.entity.ModelEntity
import com.example.data.local.entity.ModelStatus
import com.example.data.repository.ModelCatalogRepository
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class Stage10FullIntegrationTest {

    @Test
    fun llamaBridge_formatsMultiTurnHistoryInChatMlFallback() {
        val messages = LlamaJniBridge.buildPromptMessages(
            systemPrompt = "You are concise.",
            history = listOf(
                ChatTurn("user", "Remember 42"),
                ChatTurn("assistant", "Got it, 42."),
            ),
            userPrompt = "What number?",
        )
        val formatted = LlamaJniBridge.formatChatMlFallback(messages)
        assertTrue(formatted.contains("<|im_start|>system\nYou are concise.<|im_end|>"))
        assertTrue(formatted.contains("<|im_start|>user\nRemember 42<|im_end|>"))
        assertTrue(formatted.contains("<|im_start|>assistant\nGot it, 42.<|im_end|>"))
        assertTrue(formatted.contains("<|im_start|>user\nWhat number?<|im_end|>"))
        assertTrue(formatted.endsWith("<|im_start|>assistant\n"))
    }

    @Test
    fun cloudEngine_includesHistoryOmitsOptionalStreamOptionsAndScrubsKeys() {
        val body = OpenRouterCloudEngine.buildRequestBodyJson(
            modelId = "gpt-4.1-mini",
            request = InferenceRequest(
                prompt = "Follow up",
                systemPrompt = "Sys",
                history = listOf(
                    ChatTurn("user", "First"),
                    ChatTurn("assistant", "Reply"),
                ),
            ),
            includeStreamOptions = false,
        )
        val obj = JSONObject(body)
        assertFalse(obj.has("stream_options"))
        val msgs = obj.getJSONArray("messages")
        assertEquals(4, msgs.length())
        assertEquals("system", msgs.getJSONObject(0).getString("role"))
        assertEquals("user", msgs.getJSONObject(1).getString("role"))
        assertEquals("assistant", msgs.getJSONObject(2).getString("role"))
        assertEquals("user", msgs.getJSONObject(3).getString("role"))

        val err = OpenRouterCloudEngine.extractErrorDetail(
            rawBody = """{"error":{"message":"Invalid key sk-secret-1234"}}""",
            secretKey = "sk-secret-1234",
        )
        assertFalse(err.contains("sk-secret-1234"))
        assertTrue(err.contains("Invalid key"))
    }

    @Test
    fun apiCredentialStore_allowsExplicitLocalByokWhileKeepingStrictToolValidation() {
        assertNull(ApiCredentialStore.validateAndNormalizeBaseUrl("http://127.0.0.1:11434/v1"))
        assertEquals(
            "http://127.0.0.1:11434/v1",
            ApiCredentialStore.validateByokBaseUrl("http://127.0.0.1:11434/v1/", allowLocalEndpoint = true),
        )
        assertEquals(
            "http://192.168.1.42:1234/v1",
            ApiCredentialStore.validateByokBaseUrl("http://192.168.1.42:1234/v1", allowLocalEndpoint = true),
        )
        assertNull(
            ApiCredentialStore.validateByokBaseUrl("http://api.openai.com/v1", allowLocalEndpoint = true),
        )
    }

    @Test
    fun localApiServer_preservesMultiTurnHistory() {
        val raw = """
            {
              "model": "qwen35-4b-q4km",
              "stream": true,
              "messages": [
                {"role": "system", "content": "Be brief"},
                {"role": "user", "content": "Hi"},
                {"role": "assistant", "content": "Hello!"},
                {"role": "user", "content": "Summarize"}
              ]
            }
        """.trimIndent()
        val parsed = LocalApiServer.parseChatCompletionRequest(raw)
        assertNotNull(parsed)
        assertEquals("Be brief", parsed!!.systemPrompt)
        assertEquals("Summarize", parsed.userPrompt)
        assertEquals(2, parsed.history.size)
        assertEquals("user", parsed.history[0].role)
        assertEquals("Hi", parsed.history[0].content)
        assertEquals("assistant", parsed.history[1].role)
        assertEquals("Hello!", parsed.history[1].content)
    }

    @Test
    fun toolRegistry_buildsLocalToolPrompt() {
        val registry = ToolRegistry(listOf(CalculatorTool()))
        val prompt = registry.buildLocalToolSystemPrompt()
        assertTrue(prompt.contains("calculator"))
        assertTrue(prompt.contains("\"tool\""))
    }

    @Test
    fun modelCatalogRepository_repairsLegacyBrokenUrlsOnSeed() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = Room.inMemoryDatabaseBuilder(ctx, ForgePalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.modelDao()
            val legacyUrl = ModelCatalogRepository.LEGACY_BROKEN_URLS.getValue("qwen35-0.8b-q4km")
            dao.upsertModel(
                ModelEntity(
                    id = "qwen35-0.8b-q4km",
                    name = "Qwen3.5-0.8B",
                    repoUrl = legacyUrl,
                    fileName = "qwen3.5-0.8b-q4_k_m.gguf",
                    fileSizeGb = 0.55f,
                    quant = "Q4_K_M",
                    bestUseTag = "Ultra-Fast Utility",
                    description = "desc",
                    sha256 = "",
                    status = ModelStatus.NOT_DOWNLOADED,
                    ramTier = "4GB+",
                ),
            )
            val repo = ModelCatalogRepository(dao)
            repo.ensureDefaultCatalogSeeded()
            val repaired = repo.getModelById("qwen35-0.8b-q4km")
            assertNotNull(repaired)
            assertEquals("Qwen3-0.6B", repaired!!.name)
            assertEquals(
                "https://huggingface.co/unsloth/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q4_K_M.gguf",
                repaired.repoUrl,
            )
            assertEquals("Qwen3-0.6B-Q4_K_M.gguf", repaired.fileName)
        } finally {
            db.close()
        }
    }

    @Test
    fun gitHubPushClient_validatesInputsAndConfinesWorkspaceFiles() {
        assertEquals("acme/forgepal", GitHubPushClient.validateOwnerRepo("https://github.com/acme/forgepal.git"))
        assertNull(GitHubPushClient.validateOwnerRepo("../evil"))
        assertEquals("main", GitHubPushClient.validateBranch("main"))
        assertNull(GitHubPushClient.validateBranch("../main"))
        assertEquals("apps/mobile", GitHubPushClient.normalizeRelativeSubdir("apps\\mobile/"))
        assertNull(GitHubPushClient.normalizeRelativeSubdir("../escape"))
        assertFalse(GitHubPushClient.isSafeRelativePath("/etc/passwd"))
        assertFalse(GitHubPushClient.isSafeRelativePath("a/../b.txt"))
        assertTrue(GitHubPushClient.isSafeRelativePath("src/index.kt"))

        val err = GitHubPushClient.extractGitHubError("""{"message":"Bad ghp_secret999"}""", "ghp_secret999")
        assertFalse(err.contains("ghp_secret999"))

        val tempDir = File.createTempFile("fp_ws_", "").apply { delete(); mkdirs() }
        try {
            File(tempDir, "README.md").writeText("# ForgePal")
            val client = GitHubPushClient(tempDir)
            val payloads = client.collectWorkspacePayloads()
            assertEquals(1, payloads.size)
            assertEquals("README.md", payloads[0].relativePath)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
