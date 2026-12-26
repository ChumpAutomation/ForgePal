package com.example

import android.Manifest
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.core.voice.LocalTtsEngine
import com.example.core.voice.VoiceSessionManager
import com.example.core.voice.VoiceState
import com.example.core.voice.WhisperJniBridge
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class Stage7VoiceSafetyTest {

    private class NoOpTtsEngine : LocalTtsEngine {
        override val engineName: String = "NoOpTestTTS"
        override val isReady: Boolean = false
        override val isSpeaking: StateFlow<Boolean> = MutableStateFlow(false)
        override fun speak(text: String) = Unit
        override fun stop() = Unit
        override fun shutdown() = Unit
    }

    @Test
    fun whisperBridge_validatesModelFilePathsAndRejectsMissingOrEmpty() {
        assertFalse(WhisperJniBridge.isValidModelFile(null))
        assertFalse(WhisperJniBridge.isValidModelFile(""))
        assertFalse(WhisperJniBridge.isValidModelFile("   "))
        assertFalse(WhisperJniBridge.isValidModelFile("/nonexistent/whisper-tiny.bin"))

        val emptyFile = File.createTempFile("whisper_empty_", ".bin")
        val validFile = File.createTempFile("whisper_valid_", ".bin").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        try {
            assertFalse(WhisperJniBridge.isValidModelFile(emptyFile.absolutePath))
            assertTrue(WhisperJniBridge.isValidModelFile(validFile.absolutePath))
            assertFalse(WhisperJniBridge.loadModel(emptyFile.absolutePath))
            assertFalse(WhisperJniBridge.loadModel("/nonexistent/whisper-tiny.bin"))
        } finally {
            emptyFile.delete()
            validFile.delete()
        }
    }

    @Test
    fun voiceSessionManager_blocksStartWithoutRecordAudioPermission() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)

        val container = (app as ForgePalApp).container
        val manager = VoiceSessionManager(
            context = app,
            providerRouter = container.providerRouter,
            forgeGateInterceptor = container.forgeGateInterceptor,
            sttEngine = WhisperJniBridge,
            ttsEngine = NoOpTtsEngine(),
        )

        manager.startHandsFree(personaProvider = { null })
        val state = manager.uiState.value
        assertFalse(state.isActive)
        assertEquals(VoiceState.IDLE, state.state)
        assertFalse(state.voicePackMissing)
        assertTrue(state.statusNote.contains("permission", ignoreCase = true))
        manager.release()
    }

    @Test
    fun voiceSessionManager_promptsForVoicePackWhenMissingOnDisk() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)

        // Ensure no stray .bin files exist in voice dirs for this test.
        File(app.filesDir, WhisperJniBridge.VOICE_DIR_NAME).deleteRecursively()
        app.getExternalFilesDir(WhisperJniBridge.VOICE_DIR_NAME)?.deleteRecursively()
        assertNull(WhisperJniBridge.findInstalledWhisperModel(app))

        val container = (app as ForgePalApp).container
        val manager = VoiceSessionManager(
            context = app,
            providerRouter = container.providerRouter,
            forgeGateInterceptor = container.forgeGateInterceptor,
            sttEngine = WhisperJniBridge,
            ttsEngine = NoOpTtsEngine(),
        )

        manager.startHandsFree(personaProvider = { null })
        val state = manager.uiState.value
        assertFalse(state.isActive)
        assertEquals(VoiceState.IDLE, state.state)
        assertTrue(state.voicePackMissing)
        assertNotNull(state.missingVoicePackMessage)
        manager.release()
    }
}
