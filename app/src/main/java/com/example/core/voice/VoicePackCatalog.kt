package com.example.core.voice

import android.content.Context
import java.io.File

enum class VoicePackDownloadStatus {
    NOT_DOWNLOADED,
    DOWNLOADING,
    PAUSED,
    READY,
    CORRUPT,
}

data class VoicePackSpec(
    val id: String,
    val name: String,
    val repoUrl: String,
    val fileName: String,
    val fileSizeMb: Float,
    val language: String,
    val bestUseTag: String,
    val description: String,
    val sha256: String = "",
)

data class VoicePackItem(
    val spec: VoicePackSpec,
    val status: VoicePackDownloadStatus,
    val progress: Float = 0f,
    val localPath: String? = null,
    val isActive: Boolean = false,
)

object VoicePackCatalog {
    const val WHISPER_REPO_URL = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main"

    val DEFAULT_VOICE_PACKS: List<VoicePackSpec> = listOf(
        VoicePackSpec(
            id = "whisper-tiny-en",
            name = "Whisper Tiny (EN)",
            repoUrl = "$WHISPER_REPO_URL/ggml-tiny.en.bin",
            fileName = "ggml-tiny.en.bin",
            fileSizeMb = 75f,
            language = "EN",
            bestUseTag = "Fastest Voice STT",
            description = "Compact English speech-to-text pack with lowest latency and minimal RAM use for hands-free voice turns.",
        ),
        VoicePackSpec(
            id = "whisper-base-en",
            name = "Whisper Base (EN)",
            repoUrl = "$WHISPER_REPO_URL/ggml-base.en.bin",
            fileName = "ggml-base.en.bin",
            fileSizeMb = 142f,
            language = "EN",
            bestUseTag = "Balanced Voice STT",
            description = "Recommended English accuracy-to-speed tradeoff for noisy rooms, technical terms, and natural commands.",
        ),
        VoicePackSpec(
            id = "whisper-small-en",
            name = "Whisper Small (EN)",
            repoUrl = "$WHISPER_REPO_URL/ggml-small.en.bin",
            fileName = "ggml-small.en.bin",
            fileSizeMb = 466f,
            language = "EN",
            bestUseTag = "High Accuracy STT",
            description = "Larger English model for improved punctuation, jargon recognition, and difficult acoustic environments.",
        ),
        VoicePackSpec(
            id = "whisper-tiny-multi",
            name = "Whisper Tiny (Multi)",
            repoUrl = "$WHISPER_REPO_URL/ggml-tiny.bin",
            fileName = "ggml-tiny.bin",
            fileSizeMb = 75f,
            language = "MULTI",
            bestUseTag = "Multilingual STT",
            description = "Lightweight multilingual whisper.cpp model supporting offline speech recognition across major languages.",
        ),
    )

    fun voiceDirectory(context: Context): File {
        val external = runCatching { context.getExternalFilesDir(WhisperJniBridge.VOICE_DIR_NAME) }.getOrNull()
        val base = if (external != null && (external.exists() || external.mkdirs()) && external.canWrite()) {
            external
        } else {
            File(context.filesDir, WhisperJniBridge.VOICE_DIR_NAME)
        }
        if (!base.exists()) runCatching { base.mkdirs() }
        return base
    }
}
