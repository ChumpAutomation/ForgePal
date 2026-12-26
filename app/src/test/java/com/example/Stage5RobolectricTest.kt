package com.example

import com.example.core.server.LocalApiServer
import com.example.core.voice.EnergyVad
import com.example.core.voice.VadEvent
import com.example.data.local.entity.ModelEntity
import com.example.data.local.entity.ModelStatus
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class Stage5RobolectricTest {

    private fun filledFrame(amplitude: Short, count: Int = 320): ShortArray =
        ShortArray(count) { amplitude }

    @Test
    fun energyVad_detectsSpeechLifecycle() {
        val vad = EnergyVad(
            minSpeechFramesToStart = 2,
            minSpeechFramesForBargeIn = 3,
            silenceFramesToEnd = 4,
        )
        val quiet = filledFrame(10)
        val loud = filledFrame(6000)

        assertEquals(VadEvent.SILENCE, vad.processFrame(quiet))
        assertEquals(VadEvent.SILENCE, vad.processFrame(loud))
        assertEquals(VadEvent.SPEECH_START, vad.processFrame(loud))
        assertEquals(VadEvent.SPEECH_CONTINUE, vad.processFrame(loud))
        assertEquals(VadEvent.SPEECH_CONTINUE, vad.processFrame(quiet))
        assertEquals(VadEvent.SPEECH_CONTINUE, vad.processFrame(quiet))
        assertEquals(VadEvent.SPEECH_CONTINUE, vad.processFrame(quiet))
        assertEquals(VadEvent.SPEECH_END, vad.processFrame(quiet))
        assertEquals(VadEvent.SILENCE, vad.processFrame(quiet))
    }

    @Test
    fun energyVad_triggersBargeInOnlyWhenSustainedDuringTts() {
        val vad = EnergyVad(minSpeechFramesForBargeIn = 3)
        val loud = filledFrame(8000)
        val quiet = filledFrame(10)

        // Single brief spike should not barge in.
        assertEquals(VadEvent.SILENCE, vad.processFrame(loud, ttsCurrentlySpeaking = true))
        assertEquals(VadEvent.SILENCE, vad.processFrame(quiet, ttsCurrentlySpeaking = true))

        // Three consecutive loud frames trigger barge-in.
        assertEquals(VadEvent.SILENCE, vad.processFrame(loud, ttsCurrentlySpeaking = true))
        assertEquals(VadEvent.SILENCE, vad.processFrame(loud, ttsCurrentlySpeaking = true))
        assertEquals(VadEvent.BARGE_IN, vad.processFrame(loud, ttsCurrentlySpeaking = true))
    }

    @Test
    fun localApiServer_verifiesBearerTokenSafely() {
        val token = LocalApiServer.generateSecureToken()
        assertTrue(token.startsWith("fp-"))
        assertEquals(35, token.length)
        assertNotEquals(token, LocalApiServer.generateSecureToken())

        assertTrue(LocalApiServer.verifyBearerToken("Bearer $token", token, authEnabled = true))
        assertTrue(LocalApiServer.verifyBearerToken("bearer $token", token, authEnabled = true))
        assertFalse(LocalApiServer.verifyBearerToken("Bearer wrong-token", token, authEnabled = true))
        assertFalse(LocalApiServer.verifyBearerToken(token, token, authEnabled = true))
        assertFalse(LocalApiServer.verifyBearerToken(null, token, authEnabled = true))
        assertFalse(LocalApiServer.verifyBearerToken("Bearer ", token, authEnabled = true))
        assertFalse(LocalApiServer.verifyBearerToken("Bearer $token", "", authEnabled = true))
        assertTrue(LocalApiServer.verifyBearerToken(null, token, authEnabled = false))
    }

    @Test
    fun localApiServer_parsesOpenAiChatCompletionRequest() {
        val valid = """
            {
              "model": "qwen3.5-4b",
              "stream": true,
              "temperature": 0.4,
              "max_tokens": 256,
              "messages": [
                {"role": "system", "content": "Be concise."},
                {"role": "user", "content": "First"},
                {"role": "user", "content": "Summarize status."}
              ]
            }
        """.trimIndent()
        val parsed = LocalApiServer.parseChatCompletionRequest(valid)
        assertNotNull(parsed)
        assertEquals("qwen3.5-4b", parsed!!.model)
        assertEquals("Be concise.", parsed.systemPrompt)
        assertEquals("Summarize status.", parsed.userPrompt)
        assertTrue(parsed.stream)
        assertEquals(0.4f, parsed.temperature!!, 0.001f)
        assertEquals(256, parsed.maxTokens)

        assertNull(LocalApiServer.parseChatCompletionRequest("""{"messages":[]}"""))
        assertNull(LocalApiServer.parseChatCompletionRequest("not-json"))
    }

    @Test
    fun localApiServer_formatsModelsCompletionsAndSseChunks() {
        val models = listOf(
            ModelEntity(
                id = "m-not-ready",
                name = "Pending",
                repoUrl = "https://huggingface.co/a/b/resolve/main/p.gguf",
                fileName = "p.gguf",
                fileSizeGb = 2.0f,
                quant = "Q4_K_M",
                bestUseTag = "General",
                ramTier = "6GB",
                description = "test",
                sha256 = "",
                localPath = null,
                status = ModelStatus.NOT_DOWNLOADED,
                progress = 0f,
                isCustom = false,
            ),
            ModelEntity(
                id = "m-ready",
                name = "Ready",
                repoUrl = "https://huggingface.co/a/b/resolve/main/r.gguf",
                fileName = "r.gguf",
                fileSizeGb = 1.0f,
                quant = "Q4_K_M",
                bestUseTag = "Fast",
                ramTier = "4GB",
                description = "test",
                sha256 = "",
                localPath = "/models/r.gguf",
                status = ModelStatus.READY,
                progress = 1f,
                isCustom = false,
            ),
        )
        val modelsObj = JSONObject(LocalApiServer.formatOpenAiModelsJson(models))
        assertEquals("list", modelsObj.getString("object"))
        assertEquals("m-ready", modelsObj.getJSONArray("data").getJSONObject(0).getString("id"))

        val completion = JSONObject(
            LocalApiServer.formatOpenAiCompletionJson(
                id = "chatcmpl-1",
                createdSec = 100L,
                model = "m-ready",
                content = "Hello offline",
                promptTokens = 5,
                completionTokens = 3,
            ),
        )
        assertEquals("chat.completion", completion.getString("object"))
        assertEquals(8, completion.getJSONObject("usage").getInt("total_tokens"))
        assertEquals(
            "Hello offline",
            completion.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content"),
        )

        val sse = LocalApiServer.formatOpenAiSseChunk("chatcmpl-1", 100L, "m-ready", "Hi")
        assertTrue(sse.startsWith("data: "))
        assertTrue(sse.endsWith("\n\n"))
        val sseJson = JSONObject(sse.removePrefix("data: ").trim())
        assertEquals(
            "Hi",
            sseJson.getJSONArray("choices").getJSONObject(0).getJSONObject("delta").getString("content"),
        )

        // Should never throw on headless JVMs.
        LocalApiServer.detectLocalLanIpv4()
    }
}
