package com.example.core.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.example.core.governance.ForgeGateInterceptor
import com.example.core.inference.AgentEvent
import com.example.core.inference.InferenceRequest
import com.example.core.inference.ModelProviderRouter
import com.example.data.local.entity.PersonaEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class VoiceState {
    IDLE,
    LISTENING,
    TRANSCRIBING,
    THINKING,
    SPEAKING,
    AWAITING_APPROVAL,
}

data class VoiceSessionUiState(
    val state: VoiceState = VoiceState.IDLE,
    val isActive: Boolean = false,
    val liveRmsDb: Double = -90.0,
    val noiseFloorDb: Double = -55.0,
    val lastTranscript: String = "",
    val lastResponse: String = "",
    val bargeInCount: Int = 0,
    val statusNote: String = "Voice standby — tap Start for hands-free duplex mode.",
    val sttEngineName: String = "",
    val ttsEngineName: String = "",
    val sttReady: Boolean = false,
    val ttsReady: Boolean = false,
    val voicePackMissing: Boolean = false,
    val missingVoicePackMessage: String? = null,
)

class VoiceSessionManager(
    context: Context,
    private val providerRouter: ModelProviderRouter,
    private val forgeGateInterceptor: ForgeGateInterceptor,
    private val sttEngine: LocalSttEngine = WhisperJniBridge,
    private val ttsEngine: LocalTtsEngine = DeviceLocalTtsEngine(context),
    private val vad: EnergyVad = EnergyVad(),
    private val enablePlatformSttFallback: Boolean = false,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val platformStt: AndroidSpeechRecognizerEngine? = if (enablePlatformSttFallback) {
        AndroidSpeechRecognizerEngine(appContext)
    } else {
        null
    }

    private val _uiState = MutableStateFlow(
        VoiceSessionUiState(
            sttEngineName = resolveActiveSttEngineName(),
            ttsEngineName = ttsEngine.engineName,
            sttReady = sttEngine.isReady || (platformStt?.isAvailable == true),
            ttsReady = ttsEngine.isReady,
        ),
    )
    val uiState: StateFlow<VoiceSessionUiState> = _uiState.asStateFlow()

    private var captureJob: Job? = null
    private var approvalWatcherJob: Job? = null
    private var generationJob: Job? = null
    private var restartListenJob: Job? = null
    private var usingPlatformStt: Boolean = false
    private var activePersonaProvider: () -> PersonaEntity? = { null }
    private var activeSessionId: String = VOICE_SESSION_ID
    private var lastAnnouncedApprovalId: String? = null

    private fun resolveActiveSttEngineName(): String = when {
        sttEngine.isReady -> sttEngine.engineName
        sttEngine === WhisperJniBridge &&
            WhisperJniBridge.isLibraryLoaded &&
            WhisperJniBridge.findInstalledWhisperModel(appContext) != null -> sttEngine.engineName
        platformStt?.isAvailable == true -> platformStt.engineName
        else -> sttEngine.engineName
    }

    fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

    fun refreshVoicePackStatus() {
        val installedFile = if (sttEngine === WhisperJniBridge) {
            WhisperJniBridge.findInstalledWhisperModel(appContext)
        } else {
            null
        }
        val libLoaded = if (sttEngine === WhisperJniBridge) WhisperJniBridge.isLibraryLoaded else true
        val whisperReady = sttEngine !== WhisperJniBridge || (installedFile != null && libLoaded)
        val fallbackAvailable = platformStt?.isAvailable == true
        val missingWhisper = sttEngine === WhisperJniBridge && !whisperReady && !fallbackAvailable
        _uiState.update {
            it.copy(
                sttEngineName = resolveActiveSttEngineName(),
                sttReady = sttEngine.isReady || fallbackAvailable,
                ttsReady = ttsEngine.isReady,
                voicePackMissing = missingWhisper,
                missingVoicePackMessage = when {
                    !missingWhisper -> null
                    installedFile == null -> "Offline whisper.cpp voice pack (.bin) not found in app storage (voice/). Download one in Models → Voice Packs."
                    !libLoaded -> "${installedFile.name} is installed, but libforgepal_whisper.so is not bundled in this build."
                    else -> null
                },
            )
        }
    }

    fun startHandsFree(
        sessionId: String = VOICE_SESSION_ID,
        personaProvider: () -> PersonaEntity?,
    ) = startSession(sessionId, personaProvider)

    @SuppressLint("MissingPermission")
    fun startSession(
        sessionId: String = VOICE_SESSION_ID,
        personaProvider: () -> PersonaEntity?,
    ) {
        if (_uiState.value.isActive) return

        // Hard permission gate: never start microphone FGS or AudioRecord without RECORD_AUDIO.
        if (!hasRecordAudioPermission()) {
            _uiState.update {
                it.copy(
                    isActive = false,
                    state = VoiceState.IDLE,
                    sttReady = sttEngine.isReady,
                    ttsReady = ttsEngine.isReady,
                    statusNote = "Microphone permission is required before starting hands-free voice.",
                )
            }
            return
        }

        // Verify local STT/TTS assets exist and are non-empty before touching native JNI.
        usingPlatformStt = false
        if (!sttEngine.isReady) {
            if (sttEngine === WhisperJniBridge) {
                val modelFile = WhisperJniBridge.findInstalledWhisperModel(appContext)
                val whisperUsable = modelFile != null &&
                    WhisperJniBridge.isLibraryLoaded &&
                    WhisperJniBridge.loadModel(modelFile.absolutePath)

                if (!whisperUsable) {
                    if (platformStt?.isAvailable == true) {
                        usingPlatformStt = true
                    } else {
                        val missingMsg = when {
                            modelFile == null -> "Offline whisper.cpp voice pack (.bin) not found in app storage (voice/). Download a voice pack before starting hands-free transcription."
                            !WhisperJniBridge.isLibraryLoaded -> WhisperJniBridge.unavailableReason
                                ?: "Native whisper.cpp runtime is not bundled in this build."
                            else -> "Could not load ${modelFile.name}. Re-download the offline whisper.cpp voice pack and try again."
                        }
                        val note = when {
                            modelFile == null -> "Voice pack missing — download an offline STT model (.bin) to continue."
                            !WhisperJniBridge.isLibraryLoaded -> "Native offline STT runtime unavailable in this build."
                            else -> "Failed to load offline STT model file."
                        }
                        _uiState.update {
                            it.copy(
                                isActive = false,
                                state = VoiceState.IDLE,
                                sttReady = false,
                                ttsReady = ttsEngine.isReady,
                                voicePackMissing = true,
                                missingVoicePackMessage = missingMsg,
                                statusNote = note,
                            )
                        }
                        return
                    }
                }
            }
        }

        activeSessionId = sessionId
        activePersonaProvider = personaProvider
        vad.reset()

        // Start microphone foreground service only after permission + asset checks succeed.
        VoiceSessionService.startService(appContext)

        _uiState.update {
            it.copy(
                isActive = true,
                state = VoiceState.LISTENING,
                sttEngineName = if (usingPlatformStt) platformStt?.engineName.orEmpty() else sttEngine.engineName,
                voicePackMissing = false,
                missingVoicePackMessage = null,
                statusNote = if (usingPlatformStt) {
                    "Listening via ${platformStt?.engineName}…"
                } else if (sttEngine.isReady) {
                    "Listening (hands-free VAD active)…"
                } else {
                    "Mic & VAD active — waiting for offline STT engine readiness."
                },
                sttReady = sttEngine.isReady || usingPlatformStt,
                ttsReady = ttsEngine.isReady,
            )
        }

        // Announce ForgeGate approvals aloud while in voice mode.
        approvalWatcherJob?.cancel()
        approvalWatcherJob = scope.launch {
            forgeGateInterceptor.pendingApproval.collect { req ->
                if (!_uiState.value.isActive) return@collect
                if (req != null && req.id != lastAnnouncedApprovalId) {
                    lastAnnouncedApprovalId = req.id
                    _uiState.update {
                        it.copy(
                            state = VoiceState.AWAITING_APPROVAL,
                            statusNote = "Approval required for ${req.toolName}. Confirm on screen or with biometric.",
                        )
                    }
                    ttsEngine.speak(
                        "Approval required for tool ${req.toolName.replace('_', ' ')}. Please review and confirm on screen to proceed.",
                    )
                } else if (req == null && _uiState.value.state == VoiceState.AWAITING_APPROVAL) {
                    lastAnnouncedApprovalId = null
                    _uiState.update {
                        it.copy(
                            state = VoiceState.LISTENING,
                            statusNote = "Listening (hands-free VAD active)…",
                        )
                    }
                }
            }
        }

        if (usingPlatformStt) {
            startPlatformListeningCycle()
            return
        }

        captureJob?.cancel()
        captureJob = scope.launch {
            val rawMinBuffer = runCatching {
                AudioRecord.getMinBufferSize(
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
            }.getOrDefault(AudioRecord.ERROR)

            if (rawMinBuffer <= 0) {
                VoiceSessionService.stopService(appContext)
                _uiState.update {
                    it.copy(
                        isActive = false,
                        state = VoiceState.IDLE,
                        statusNote = "Microphone audio configuration unavailable (buffer error $rawMinBuffer).",
                    )
                }
                return@launch
            }

            val bufferSize = rawMinBuffer.coerceAtLeast(FRAME_SAMPLES * 4)

            val recorder = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize,
                )
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: Throwable) {
                null
            }

            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { recorder?.release() }
                VoiceSessionService.stopService(appContext)
                _uiState.update {
                    it.copy(
                        isActive = false,
                        state = VoiceState.IDLE,
                        statusNote = "Unable to initialize microphone. Ensure RECORD_AUDIO permission is granted and no other app holds the mic.",
                    )
                }
                return@launch
            }

            val frame = ShortArray(FRAME_SAMPLES)
            val utteranceBuffer = ArrayList<Short>(SAMPLE_RATE_HZ * 4)
            var recordingUtterance = false

            try {
                try {
                    recorder.startRecording()
                } catch (_: IllegalStateException) {
                    VoiceSessionService.stopService(appContext)
                    _uiState.update {
                        it.copy(
                            isActive = false,
                            state = VoiceState.IDLE,
                            statusNote = "Microphone is busy or unavailable right now. Please try again.",
                        )
                    }
                    return@launch
                } catch (_: SecurityException) {
                    VoiceSessionService.stopService(appContext)
                    _uiState.update {
                        it.copy(
                            isActive = false,
                            state = VoiceState.IDLE,
                            statusNote = "Microphone permission was revoked.",
                        )
                    }
                    return@launch
                }

                while (_uiState.value.isActive) {
                    val read = try {
                        recorder.read(frame, 0, frame.size)
                    } catch (_: IllegalStateException) {
                        break
                    } catch (_: Throwable) {
                        break
                    }
                    if (read <= 0) continue

                    val isTtsSpeaking = ttsEngine.isSpeaking.value || _uiState.value.state == VoiceState.SPEAKING
                    val vadEvent = vad.processFrame(
                        pcm16 = frame,
                        count = read,
                        ttsCurrentlySpeaking = isTtsSpeaking,
                    )

                    _uiState.update {
                        it.copy(
                            liveRmsDb = vad.lastRmsDb,
                            noiseFloorDb = vad.currentNoiseFloorDb,
                        )
                    }

                    when (vadEvent) {
                        VadEvent.BARGE_IN -> {
                            triggerBargeIn()
                            utteranceBuffer.clear()
                            recordingUtterance = true
                            for (i in 0 until read) utteranceBuffer.add(frame[i])
                        }

                        VadEvent.SPEECH_START -> {
                            recordingUtterance = true
                            utteranceBuffer.clear()
                            for (i in 0 until read) utteranceBuffer.add(frame[i])
                            _uiState.update { it.copy(state = VoiceState.LISTENING, statusNote = "Speech detected…") }
                        }

                        VadEvent.SPEECH_CONTINUE -> {
                            if (recordingUtterance && utteranceBuffer.size < MAX_UTTERANCE_SAMPLES) {
                                for (i in 0 until read) utteranceBuffer.add(frame[i])
                            }
                        }

                        VadEvent.SPEECH_END -> {
                            if (recordingUtterance) {
                                recordingUtterance = false
                                val pcm = utteranceBuffer.toShortArray()
                                utteranceBuffer.clear()
                                handleCapturedUtterance(pcm)
                            }
                        }

                        VadEvent.SILENCE -> Unit
                    }
                }
            } finally {
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
                VoiceSessionService.stopService(appContext)
            }
        }
    }

    private fun startPlatformListeningCycle() {
        val sr = platformStt ?: return
        if (!_uiState.value.isActive) return
        sr.startListening(
            callbacks = object : PlatformSttCallbacks {
                override fun onReady() {
                    if (_uiState.value.isActive) {
                        _uiState.update {
                            it.copy(
                                state = VoiceState.LISTENING,
                                statusNote = "Listening via ${sr.engineName}…",
                            )
                        }
                    }
                }

                override fun onRmsDb(rmsDb: Double) {
                    if (_uiState.value.isActive) {
                        _uiState.update { it.copy(liveRmsDb = rmsDb) }
                    }
                }

                override fun onPartialText(text: String) {
                    if (_uiState.value.isActive) {
                        _uiState.update { it.copy(lastTranscript = text) }
                    }
                }

                override fun onFinalText(text: String) {
                    if (!_uiState.value.isActive) return
                    if (text.isBlank()) {
                        schedulePlatformRelisten(300L)
                    } else {
                        handleTranscript(text, relistenWhenDone = true)
                    }
                }

                override fun onError(errorCode: Int, message: String, recoverable: Boolean) {
                    if (!_uiState.value.isActive) return
                    _uiState.update { it.copy(statusNote = message) }
                    if (recoverable) {
                        schedulePlatformRelisten(600L)
                    } else {
                        stopSession()
                    }
                }
            },
        )
    }

    private fun schedulePlatformRelisten(delayMs: Long) {
        restartListenJob?.cancel()
        restartListenJob = scope.launch {
            delay(delayMs)
            // Wait politely while TTS finishes speaking so the mic doesn't transcribe its own voice.
            while (_uiState.value.isActive && ttsEngine.isSpeaking.value) {
                delay(150L)
            }
            if (_uiState.value.isActive && usingPlatformStt) {
                startPlatformListeningCycle()
            }
        }
    }

    fun triggerBargeIn() {
        ttsEngine.stop()
        generationJob?.cancel()
        restartListenJob?.cancel()
        providerRouter.abortAll()
        _uiState.update {
            it.copy(
                state = if (it.isActive) VoiceState.LISTENING else VoiceState.IDLE,
                bargeInCount = it.bargeInCount + 1,
                statusNote = "Barge-in detected — interrupted output and listening…",
            )
        }
        if (_uiState.value.isActive && usingPlatformStt) {
            startPlatformListeningCycle()
        }
    }

    fun stopSession(stopForegroundService: Boolean = true) {
        captureJob?.cancel()
        approvalWatcherJob?.cancel()
        generationJob?.cancel()
        restartListenJob?.cancel()
        platformStt?.stopListening()
        usingPlatformStt = false
        ttsEngine.stop()
        providerRouter.abortAll()
        lastAnnouncedApprovalId = null
        if (stopForegroundService) {
            VoiceSessionService.stopService(appContext)
        }
        _uiState.update {
            it.copy(
                isActive = false,
                state = VoiceState.IDLE,
                liveRmsDb = -90.0,
                statusNote = "Voice standby — tap Start for hands-free duplex mode.",
            )
        }
    }

    fun announceText(text: String) {
        ttsEngine.speak(text)
    }

    private fun handleCapturedUtterance(pcm16: ShortArray) {
        if (pcm16.size < MIN_UTTERANCE_SAMPLES) return
        generationJob?.cancel()
        generationJob = scope.launch {
            _uiState.update { it.copy(state = VoiceState.TRANSCRIBING, statusNote = "Transcribing offline…") }
            when (val result = sttEngine.transcribe(pcm16)) {
                is SttResult.Unavailable -> {
                    _uiState.update {
                        it.copy(
                            state = if (it.isActive) VoiceState.LISTENING else VoiceState.IDLE,
                            statusNote = result.reason,
                        )
                    }
                }

                is SttResult.Success -> {
                    val transcript = result.text.trim()
                    if (transcript.isEmpty()) {
                        _uiState.update {
                            it.copy(
                                state = if (it.isActive) VoiceState.LISTENING else VoiceState.IDLE,
                                statusNote = "Listening (hands-free VAD active)…",
                            )
                        }
                        return@launch
                    }
                    executeVoiceTurn(transcript, relistenWhenDone = false)
                }
            }
        }
    }

    private fun handleTranscript(transcript: String, relistenWhenDone: Boolean) {
        generationJob?.cancel()
        generationJob = scope.launch {
            executeVoiceTurn(transcript.trim(), relistenWhenDone = relistenWhenDone)
        }
    }

    private suspend fun executeVoiceTurn(transcript: String, relistenWhenDone: Boolean) {
        val persona = activePersonaProvider() ?: run {
            _uiState.update {
                it.copy(
                    lastTranscript = transcript,
                    state = if (it.isActive) VoiceState.LISTENING else VoiceState.IDLE,
                    statusNote = "No active persona selected.",
                )
            }
            if (relistenWhenDone) schedulePlatformRelisten(400L)
            return
        }

        _uiState.update {
            it.copy(
                lastTranscript = transcript,
                state = VoiceState.THINKING,
                statusNote = "Generating reply…",
            )
        }

        val responseBuilder = StringBuilder()
        providerRouter.routeGenerate(
            sessionId = activeSessionId,
            persona = persona,
            request = InferenceRequest(prompt = transcript),
        ).collect { event ->
            when (event) {
                is AgentEvent.TokenChunk -> responseBuilder.append(event.text)
                is AgentEvent.ToolCallProposal -> {
                    forgeGateInterceptor.interceptAndExecute(
                        sessionId = activeSessionId,
                        turnId = "voice-${System.currentTimeMillis()}",
                        persona = persona,
                        proposal = event,
                    )
                }
                is AgentEvent.GuardPaused -> {
                    _uiState.update { it.copy(statusNote = event.reason) }
                    ttsEngine.speak(event.reason)
                }
                is AgentEvent.Completed -> {
                    val reply = responseBuilder.toString().ifBlank { event.errorMessage.orEmpty() }
                    _uiState.update {
                        it.copy(
                            lastResponse = reply,
                            state = if (reply.isNotBlank() && it.isActive) VoiceState.SPEAKING else VoiceState.LISTENING,
                            statusNote = if (reply.isNotBlank()) "Speaking reply…" else "Listening…",
                        )
                    }
                    if (reply.isNotBlank()) {
                        ttsEngine.speak(reply)
                    }
                }
                is AgentEvent.UsageMetrics -> Unit
            }
        }
        if (relistenWhenDone && _uiState.value.isActive) {
            schedulePlatformRelisten(450L)
        }
    }

    fun release() {
        stopSession()
        platformStt?.destroy()
        ttsEngine.shutdown()
    }

    companion object {
        const val VOICE_SESSION_ID = "voice-duplex-session"
        const val SAMPLE_RATE_HZ = 16_000
        const val FRAME_SAMPLES = 320 // 20 ms at 16 kHz
        private const val MIN_UTTERANCE_SAMPLES = 3_200 // 200 ms
        private const val MAX_UTTERANCE_SAMPLES = SAMPLE_RATE_HZ * 20
    }
}
