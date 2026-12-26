package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.core.inference.LlamaJniBridge
import com.example.core.voice.VoicePackCatalog
import com.example.core.voice.VoicePackManager
import com.example.core.voice.VoicePackDownloadStatus
import com.example.core.voice.WhisperJniBridge
import com.example.data.remote.HuggingFaceUrlResolver
import com.example.data.worker.ModelDownloadWorker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class Stage9VoicePacksAndRuntimeTest {

    @Test
    fun voicePackCatalog_hasUniqueValidHttpsBinEntries() {
        val packs = VoicePackCatalog.DEFAULT_VOICE_PACKS
        assertTrue(packs.size >= 4)
        assertEquals(packs.size, packs.map { it.id }.toSet().size)
        assertEquals(packs.size, packs.map { it.fileName }.toSet().size)
        packs.forEach { spec ->
            assertTrue("Expected valid HTTPS URL for ${spec.id}", ModelDownloadWorker.isValidHttpsUrl(spec.repoUrl))
            assertTrue("Expected .bin file for ${spec.id}", spec.fileName.endsWith(".bin"))
            assertTrue("Expected positive size for ${spec.id}", spec.fileSizeMb > 0f)
        }
    }

    @Test
    fun parseVoicePackDetails_extractsUrlSizeAndLfsSha256() {
        val sha = "a".repeat(64)
        val json = """
            {
              "id": "ggerganov/whisper.cpp",
              "gated": false,
              "siblings": [
                {
                  "rfilename": "ggml-base.en.bin",
                  "lfs": { "oid": "$sha", "size": 147964211 }
                }
              ]
            }
        """.trimIndent()

        val parsed = HuggingFaceUrlResolver.parseVoicePackDetails(
            repoId = "ggerganov/whisper.cpp",
            json = json,
            targetFileName = "ggml-base.en.bin",
        )
        assertNotNull(parsed)
        assertEquals("https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.en.bin", parsed?.repoUrl)
        assertEquals(sha, parsed?.sha256)
        assertTrue((parsed?.fileSizeGb ?: 0f) > 0.1f)
    }

    @Test
    fun voicePackManager_detectsInstalledAndPartialFilesInVoiceDirectory() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val voiceDir = VoicePackCatalog.voiceDirectory(context)
        voiceDir.listFiles()?.forEach { it.delete() }

        val tiny = File(voiceDir, "ggml-tiny.en.bin").apply { writeBytes(ByteArray(2048) { 7 }) }
        val basePart = File(voiceDir, "ggml-base.en.bin.part").apply { writeBytes(ByteArray(1024) { 3 }) }

        try {
            val manager = VoicePackManager(context)
            val items = manager.items.value
            val tinyItem = items.first { it.spec.id == "whisper-tiny-en" }
            val baseItem = items.first { it.spec.id == "whisper-base-en" }

            assertEquals(VoicePackDownloadStatus.READY, tinyItem.status)
            assertTrue(tinyItem.isActive)
            assertEquals(VoicePackDownloadStatus.PAUSED, baseItem.status)
            assertNotNull(WhisperJniBridge.findInstalledWhisperModel(context))
        } finally {
            tiny.delete()
            basePart.delete()
        }
    }

    @Test
    fun llamaUnavailableMessage_isUserFriendlyWithoutDlopenJargon() {
        val msg = LlamaJniBridge.DEFAULT_UNAVAILABLE_MESSAGE
        assertFalse(msg.contains("dlopen"))
        assertFalse(msg.contains("Cloud BYOK"))
        assertFalse(msg.contains("NDK"))
        assertTrue(msg.contains("arm64-v8a"))
    }
}
