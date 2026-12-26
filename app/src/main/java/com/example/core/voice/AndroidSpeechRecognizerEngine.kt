package com.example.core.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

interface PlatformSttCallbacks {
    fun onReady()
    fun onRmsDb(rmsDb: Double)
    fun onPartialText(text: String)
    fun onFinalText(text: String)
    fun onError(errorCode: Int, message: String, recoverable: Boolean)
}

/**
 * Main-thread safe wrapper around Android's built-in SpeechRecognizer.
 * Prefers API 31+ createOnDeviceSpeechRecognizer when available, otherwise falls back
 * to standard SpeechRecognizer with EXTRA_PREFER_OFFLINE enabled.
 */
class AndroidSpeechRecognizerEngine(
    context: Context,
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var activeCallbacks: PlatformSttCallbacks? = null

    val isUsingOnDeviceApi: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext) }.getOrDefault(false)

    val isAvailable: Boolean
        get() = isUsingOnDeviceApi ||
            runCatching { SpeechRecognizer.isRecognitionAvailable(appContext) }.getOrDefault(false)

    val engineName: String
        get() = if (isUsingOnDeviceApi) {
            "Android On-Device SpeechRecognizer"
        } else {
            "Android SpeechRecognizer (Prefer Offline)"
        }

    fun startListening(
        languageTag: String = Locale.getDefault().toLanguageTag(),
        callbacks: PlatformSttCallbacks,
    ) {
        mainHandler.post {
            activeCallbacks = callbacks
            val sr = ensureRecognizer()
            if (sr == null) {
                callbacks.onError(
                    SpeechRecognizer.ERROR_CLIENT,
                    "No Android SpeechRecognizer service available on this device.",
                    recoverable = false,
                )
                return@post
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
            }
            runCatching {
                sr.cancel()
                sr.startListening(intent)
            }.onFailure { err ->
                callbacks.onError(
                    SpeechRecognizer.ERROR_CLIENT,
                    err.message ?: "Unable to start speech recognition.",
                    recoverable = false,
                )
            }
        }
    }

    fun stopListening() {
        mainHandler.post {
            activeCallbacks = null
            runCatching { recognizer?.cancel() }
        }
    }

    fun destroy() {
        mainHandler.post {
            activeCallbacks = null
            runCatching {
                recognizer?.cancel()
                recognizer?.destroy()
            }
            recognizer = null
        }
    }

    private fun ensureRecognizer(): SpeechRecognizer? {
        if (recognizer != null) return recognizer
        val created = runCatching {
            if (isUsingOnDeviceApi) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
            } else if (runCatching { SpeechRecognizer.isRecognitionAvailable(appContext) }.getOrDefault(false)) {
                SpeechRecognizer.createSpeechRecognizer(appContext)
            } else {
                null
            }
        }.getOrNull() ?: return null

        created.setRecognitionListener(
            object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    activeCallbacks?.onReady()
                }

                override fun onBeginningOfSpeech() = Unit

                override fun onRmsChanged(rmsdB: Float) {
                    // Android SpeechRecognizer typically reports roughly -2 dB to +10 dB.
                    val normalizedDb = (-65.0 + ((rmsdB.toDouble() + 2.0) / 12.0) * 55.0).coerceIn(-85.0, -5.0)
                    activeCallbacks?.onRmsDb(normalizedDb)
                }

                override fun onBufferReceived(buffer: ByteArray?) = Unit

                override fun onEndOfSpeech() = Unit

                override fun onError(error: Int) {
                    val cb = activeCallbacks ?: return
                    val (msg, recoverable) = mapError(error)
                    cb.onError(error, msg, recoverable)
                }

                override fun onResults(results: Bundle?) {
                    val cb = activeCallbacks ?: return
                    val text = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        .orEmpty()
                        .trim()
                    cb.onFinalText(text)
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val text = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        .orEmpty()
                        .trim()
                    if (text.isNotEmpty()) {
                        activeCallbacks?.onPartialText(text)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            },
        )
        recognizer = created
        return created
    }

    private fun mapError(code: Int): Pair<String, Boolean> = when (code) {
        SpeechRecognizer.ERROR_NO_MATCH -> "No speech detected — listening…" to true
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Listening timed out — restarting…" to true
        SpeechRecognizer.ERROR_AUDIO -> "Audio recording error." to true
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Recognizer busy — retrying…" to true
        SpeechRecognizer.ERROR_NETWORK,
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
        -> "Offline speech model unavailable without network." to false
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required." to false
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
        -> "Selected offline speech language is unavailable." to false
        else -> "Speech recognition error ($code)." to false
    }
}
