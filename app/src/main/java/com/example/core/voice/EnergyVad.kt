package com.example.core.voice

import kotlin.math.log10
import kotlin.math.sqrt

enum class VadEvent {
    SILENCE,
    SPEECH_START,
    SPEECH_CONTINUE,
    SPEECH_END,
    BARGE_IN,
}

/**
 * Deterministic energy-based Voice Activity Detector operating on 16 kHz PCM-16 mono frames.
 * Tracks an adaptive noise floor, debounces start/end edges, and detects barge-in interruptions.
 */
class EnergyVad(
    private val sampleRateHz: Int = 16_000,
    private val speechThresholdDeltaDb: Double = 11.0,
    private val bargeInThresholdDeltaDb: Double = 16.0,
    private val minSpeechFramesToStart: Int = 2,
    private val minSpeechFramesForBargeIn: Int = 3,
    private val silenceFramesToEnd: Int = 14,
) {
    private var noiseFloorDb: Double = -55.0
    private var isSpeakingState: Boolean = false
    private var activeFrameStreak: Int = 0
    private var silenceFrameStreak: Int = 0

    var lastRmsDb: Double = -90.0
        private set

    fun reset() {
        isSpeakingState = false
        activeFrameStreak = 0
        silenceFrameStreak = 0
    }

    fun processFrame(pcm16: ShortArray, count: Int = pcm16.size, ttsCurrentlySpeaking: Boolean = false): VadEvent {
        if (count <= 0) return VadEvent.SILENCE

        val rmsDb = computeRmsDb(pcm16, count)
        lastRmsDb = rmsDb

        // Slowly adapt noise floor only during quiet non-speech periods.
        if (!isSpeakingState && !ttsCurrentlySpeaking) {
            noiseFloorDb = (noiseFloorDb * 0.94 + rmsDb * 0.06).coerceIn(-70.0, -32.0)
        }

        val delta = rmsDb - noiseFloorDb
        val threshold = if (ttsCurrentlySpeaking) bargeInThresholdDeltaDb else speechThresholdDeltaDb
        val isAboveThreshold = delta >= threshold && rmsDb > ABSOLUTE_MIN_SPEECH_DB

        if (ttsCurrentlySpeaking) {
            if (isAboveThreshold) {
                activeFrameStreak++
                if (activeFrameStreak >= minSpeechFramesForBargeIn) {
                    isSpeakingState = true
                    silenceFrameStreak = 0
                    activeFrameStreak = 0
                    return VadEvent.BARGE_IN
                }
            } else {
                activeFrameStreak = 0
            }
            return VadEvent.SILENCE
        }

        return if (!isSpeakingState) {
            if (isAboveThreshold) {
                activeFrameStreak++
                if (activeFrameStreak >= minSpeechFramesToStart) {
                    isSpeakingState = true
                    silenceFrameStreak = 0
                    VadEvent.SPEECH_START
                } else {
                    VadEvent.SILENCE
                }
            } else {
                activeFrameStreak = 0
                VadEvent.SILENCE
            }
        } else {
            if (isAboveThreshold) {
                silenceFrameStreak = 0
                VadEvent.SPEECH_CONTINUE
            } else {
                silenceFrameStreak++
                if (silenceFrameStreak >= silenceFramesToEnd) {
                    isSpeakingState = false
                    activeFrameStreak = 0
                    silenceFrameStreak = 0
                    VadEvent.SPEECH_END
                } else {
                    VadEvent.SPEECH_CONTINUE
                }
            }
        }
    }

    val currentNoiseFloorDb: Double get() = noiseFloorDb

    companion object {
        private const val ABSOLUTE_MIN_SPEECH_DB = -42.0

        fun computeRmsDb(samples: ShortArray, count: Int = samples.size): Double {
            if (count <= 0) return -90.0
            var sumSq = 0.0
            for (i in 0 until count) {
                val normalized = samples[i] / 32768.0
                sumSq += normalized * normalized
            }
            val rms = sqrt(sumSq / count.toDouble())
            return if (rms <= 1e-6) -90.0 else (20.0 * log10(rms)).coerceAtLeast(-90.0)
        }
    }
}
