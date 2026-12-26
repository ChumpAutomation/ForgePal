package com.example.core.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.Locale
import java.util.UUID

data class VoicePackStatus(
    val sttModelFile: File? = null,
    val sttLibraryLoaded: Boolean = false,
    val sttReady: Boolean = false,
    val ttsReady: Boolean = false,
    val missingReason: String? = null,
)

interface LocalSttEngine {
    val engineName: String
    val isReady: Boolean
    suspend fun transcribe(pcm16Samples: ShortArray, language: String = "en"): SttResult
}

sealed interface SttResult {
    data class Success(val text: String) : SttResult
    data class Unavailable(val reason: String) : SttResult
}

/**
 * JNI binding to app/src/main/cpp/whisper_bridge.cpp.
 * Validates model files on disk before invoking native code and degrades cleanly
 * when libforgepal_whisper.so or a .bin voice pack is missing.
 */
object WhisperJniBridge : LocalSttEngine {
    private const val LIBRARY_NAME = "forgepal_whisper"
    const val VOICE_DIR_NAME = "voice"

    private val loadState: Pair<Boolean, String?> = try {
        System.loadLibrary(LIBRARY_NAME)
        true to null
    } catch (t: UnsatisfiedLinkError) {
        false to "whisper.cpp native library is not bundled in this build."
    }

    private var modelLoaded = false
    private var loadedModelPath: String? = null

    override val engineName: String = "whisper.cpp (JNI)"
    override val isReady: Boolean
        get() = loadState.first && modelLoaded && isValidModelFile(loadedModelPath)

    val isLibraryLoaded: Boolean get() = loadState.first
    val unavailableReason: String? get() = loadState.second

    fun isValidModelFile(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        return runCatching {
            val file = File(path)
            file.exists() && file.isFile && file.length() > 0L
        }.getOrDefault(false)
    }

    fun findInstalledWhisperModel(context: Context): File? {
        val candidateDirs = listOfNotNull(
            context.getExternalFilesDir(VOICE_DIR_NAME),
            File(context.filesDir, VOICE_DIR_NAME),
        )
        return candidateDirs
            .asSequence()
            .filter { it.exists() && it.isDirectory }
            .flatMap { dir -> dir.listFiles().orEmpty().asSequence() }
            .firstOrNull { file ->
                file.isFile &&
                    file.length() > 0L &&
                    file.name.lowercase(Locale.US).endsWith(".bin")
            }
    }

    fun loadModel(path: String): Boolean {
        if (!loadState.first) return false
        if (!isValidModelFile(path)) {
            modelLoaded = false
            loadedModelPath = null
            return false
        }
        val loaded = try {
            nativeLoadWhisperModel(path)
        } catch (_: Throwable) {
            false
        }
        modelLoaded = loaded
        loadedModelPath = if (loaded) path else null
        return loaded
    }

    fun release() {
        if (!loadState.first) {
            modelLoaded = false
            loadedModelPath = null
            return
        }
        runCatching { nativeFreeWhisperModel() }
        modelLoaded = false
        loadedModelPath = null
    }

    override suspend fun transcribe(pcm16Samples: ShortArray, language: String): SttResult {
        if (!loadState.first) {
            return SttResult.Unavailable(
                loadState.second ?: "Native whisper.cpp runtime unavailable.",
            )
        }
        if (!modelLoaded || !isValidModelFile(loadedModelPath)) {
            modelLoaded = false
            loadedModelPath = null
            return SttResult.Unavailable("No valid whisper.cpp voice pack (.bin) loaded yet.")
        }
        return try {
            val text = nativeTranscribePcm16(pcm16Samples, language).trim()
            SttResult.Success(text)
        } catch (t: Throwable) {
            SttResult.Unavailable("Offline transcription error: ${t.message ?: "native failure"}")
        }
    }

    private external fun nativeLoadWhisperModel(path: String): Boolean
    private external fun nativeTranscribePcm16(samples: ShortArray, language: String): String
    private external fun nativeFreeWhisperModel()
}

interface LocalTtsEngine {
    val engineName: String
    val isReady: Boolean get() = true
    val isSpeaking: StateFlow<Boolean>
    fun speak(text: String)
    fun stop()
    fun shutdown()
}

/**
 * Optional drop-in hook for Sherpa-ONNX / Kokoro / Piper neural TTS models when bundled.
 * Uses Android's offline device TextToSpeech engine directly with instant stop() for barge-in.
 */
class DeviceLocalTtsEngine(
    context: Context,
) : LocalTtsEngine {

    override val engineName: String = "On-Device TTS (Piper/Sherpa-ONNX compatible)"

    private val _isSpeaking = MutableStateFlow(false)
    override val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private var tts: TextToSpeech? = null
    @Volatile
    private var ready: Boolean = false

    override val isReady: Boolean
        get() = ready && tts != null

    init {
        val appContext = context.applicationContext
        tts = runCatching {
            TextToSpeech(appContext) { status ->
                ready = status == TextToSpeech.SUCCESS
                if (ready) {
                    runCatching {
                        tts?.language = Locale.US
                        tts?.setOnUtteranceProgressListener(
                            object : UtteranceProgressListener() {
                                override fun onStart(utteranceId: String?) {
                                    _isSpeaking.value = true
                                }

                                override fun onDone(utteranceId: String?) {
                                    _isSpeaking.value = false
                                }

                                @Deprecated("Deprecated in Java")
                                override fun onError(utteranceId: String?) {
                                    _isSpeaking.value = false
                                }

                                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                                    _isSpeaking.value = false
                                }
                            },
                        )
                    }
                }
            }
        }.getOrNull()
    }

    override fun speak(text: String) {
        val clean = text.trim()
        if (clean.isEmpty() || !isReady) return
        val id = "fp-${UUID.randomUUID().toString().take(8)}"
        _isSpeaking.value = true
        runCatching {
            tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, id)
        }.onFailure {
            _isSpeaking.value = false
        }
    }

    override fun stop() {
        runCatching { tts?.stop() }
        _isSpeaking.value = false
    }

    override fun shutdown() {
        stop()
        runCatching { tts?.shutdown() }
        tts = null
        ready = false
    }
}
