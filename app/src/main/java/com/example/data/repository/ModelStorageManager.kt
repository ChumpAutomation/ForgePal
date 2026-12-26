package com.example.data.repository

import android.content.Context
import androidx.work.WorkManager
import com.example.core.security.AuditHashChain
import com.example.data.local.entity.ModelEntity
import com.example.data.local.entity.ModelStatus
import com.example.data.local.entity.PolicyDecision
import com.example.data.worker.ModelDownloadWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import okhttp3.Call
import java.io.File
import java.util.concurrent.ConcurrentHashMap

sealed interface StorageActionResult {
    data class Success(val message: String) : StorageActionResult
    data class Failure(val message: String) : StorageActionResult
}

class ModelStorageManager(
    context: Context,
    private val catalogRepository: ModelCatalogRepository,
    private val auditLogRepository: AuditLogRepository,
) {
    private val appContext = context.applicationContext
    private val activeCalls = ConcurrentHashMap<String, Call>()
    private val controlPrefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _downloadErrors = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val downloadErrors: SharedFlow<String> = _downloadErrors.asSharedFlow()

    val modelsDirectory: File
        get() {
            val external = runCatching { appContext.getExternalFilesDir("models") }.getOrNull()
            val base = if (external != null && (external.exists() || external.mkdirs()) && external.canWrite()) {
                external
            } else {
                File(appContext.filesDir, "models")
            }
            if (!base.exists()) runCatching { base.mkdirs() }
            return base
        }

    internal fun emitDownloadError(message: String) {
        _downloadErrors.tryEmit(message)
    }

    internal fun registerActiveCall(modelId: String, call: Call) {
        activeCalls[modelId] = call
    }

    internal fun unregisterActiveCall(modelId: String) {
        activeCalls.remove(modelId)
    }

    internal fun clearPauseFlag(modelId: String) {
        controlPrefs.edit().remove(pauseKey(modelId)).apply()
    }

    internal fun consumePauseFlag(modelId: String): Boolean {
        val key = pauseKey(modelId)
        val paused = controlPrefs.getBoolean(key, false)
        controlPrefs.edit().remove(key).apply()
        return paused
    }

    fun startOrResumeDownload(model: ModelEntity, onResult: (StorageActionResult) -> Unit = {}) {
        if (!ModelDownloadWorker.isValidHttpsUrl(model.repoUrl)) {
            onResult(StorageActionResult.Failure("Invalid download URL for ${model.name}."))
            return
        }
        clearPauseFlag(model.id)
        val enqueued = ModelDownloadWorker.enqueue(appContext, model.id)
        if (enqueued.isFailure) {
            val err = enqueued.exceptionOrNull()?.message ?: "background scheduler unavailable"
            onResult(StorageActionResult.Failure("Could not start download for ${model.name}: $err"))
            return
        }
        val message = if (model.status == ModelStatus.PAUSED) {
            "Resuming ${model.name} via HTTP Range…"
        } else {
            "Queued background download for ${model.name}."
        }
        onResult(StorageActionResult.Success(message))
    }

    suspend fun pauseDownload(model: ModelEntity): StorageActionResult = withContext(Dispatchers.IO) {
        controlPrefs.edit().putBoolean(pauseKey(model.id), true).apply()
        activeCalls[model.id]?.cancel()
        runCatching {
            WorkManager.getInstance(appContext)
                .cancelUniqueWork(ModelDownloadWorker.uniqueWorkName(model.id))
        }

        catalogRepository.updateDownloadProgress(
            id = model.id,
            status = ModelStatus.PAUSED,
            progress = model.progress.coerceIn(0.01f, 0.99f),
        )
        StorageActionResult.Success("Paused ${model.name}. Resume will continue from saved bytes.")
    }

    suspend fun cancelDownload(modelId: String): StorageActionResult = withContext(Dispatchers.IO) {
        clearPauseFlag(modelId)
        activeCalls[modelId]?.cancel()
        runCatching {
            WorkManager.getInstance(appContext)
                .cancelUniqueWork(ModelDownloadWorker.uniqueWorkName(modelId))
        }

        val model = catalogRepository.getModelById(modelId)
        if (model != null) {
            val partFile = File(modelsDirectory, "${ModelDownloadWorker.sanitizeFileName(model.fileName)}.part")
            if (partFile.exists()) partFile.delete()
            catalogRepository.updateModelState(
                id = modelId,
                status = ModelStatus.NOT_DOWNLOADED,
                progress = 0f,
                localPath = null,
            )
            auditLogRepository.appendEntry(
                sessionId = SYSTEM_SESSION_ID,
                toolName = "model.download.cancelled",
                argumentsJson = """{"modelId":"$modelId"}""",
                policyDecision = PolicyDecision.ALLOW,
                userApproved = true,
            )
            StorageActionResult.Success("Cancelled download for ${model.name}.")
        } else {
            StorageActionResult.Success("Cancelled download.")
        }
    }

    suspend fun verifyModelIntegrity(model: ModelEntity): StorageActionResult = withContext(Dispatchers.IO) {
        val path = model.localPath
        if (path.isNullOrBlank()) {
            catalogRepository.updateModelState(model.id, ModelStatus.NOT_DOWNLOADED, 0f, null)
            return@withContext StorageActionResult.Failure("No local file found for ${model.name}.")
        }
        val file = File(path)
        if (!file.exists() || file.length() == 0L) {
            catalogRepository.updateModelState(model.id, ModelStatus.CORRUPT, 0f, null)
            return@withContext StorageActionResult.Failure("Local file missing or empty for ${model.name}.")
        }

        val computedHash = AuditHashChain.sha256File(file)
        val hashMatches = model.sha256.isBlank() || computedHash.equals(model.sha256, ignoreCase = true)
        val ggufCheck = com.example.core.inference.GgufInspector.inspect(file)
        val ggufValid = ggufCheck is com.example.core.inference.GgufInspectionResult.Valid
        val matches = hashMatches && ggufValid
        catalogRepository.updateModelState(
            id = model.id,
            status = if (matches) ModelStatus.READY else ModelStatus.CORRUPT,
            progress = 1f,
            localPath = file.absolutePath,
        )
        auditLogRepository.appendEntry(
            sessionId = SYSTEM_SESSION_ID,
            toolName = "model.verify",
            argumentsJson = """{"modelId":"${model.id}","sha256Prefix":"${computedHash.take(12)}","valid":$matches,"ggufValid":$ggufValid}""",
            policyDecision = if (matches) PolicyDecision.ALLOW else PolicyDecision.BLOCK,
            userApproved = true,
        )
        if (matches) {
            StorageActionResult.Success("Verified ${model.name} (${computedHash.take(12)}…).")
        } else if (!hashMatches) {
            StorageActionResult.Failure("Checksum mismatch detected for ${model.name}.")
        } else {
            StorageActionResult.Failure((ggufCheck as com.example.core.inference.GgufInspectionResult.Invalid).reason)
        }
    }

    suspend fun deleteModelFile(model: ModelEntity): StorageActionResult = withContext(Dispatchers.IO) {
        cancelDownload(model.id)
        model.localPath?.let { path ->
            val file = File(path)
            if (file.exists()) file.delete()
        }
        val partFile = File(modelsDirectory, "${ModelDownloadWorker.sanitizeFileName(model.fileName)}.part")
        if (partFile.exists()) partFile.delete()

        catalogRepository.updateModelState(
            id = model.id,
            status = ModelStatus.NOT_DOWNLOADED,
            progress = 0f,
            localPath = null,
        )
        auditLogRepository.appendEntry(
            sessionId = SYSTEM_SESSION_ID,
            toolName = "model.storage.delete",
            argumentsJson = """{"modelId":"${model.id}","fileName":"${escapeJson(model.fileName)}"}""",
            policyDecision = PolicyDecision.ALLOW,
            userApproved = true,
        )
        StorageActionResult.Success("Removed local file for ${model.name}.")
    }

    suspend fun clearAllDownloadedFiles(): StorageActionResult = withContext(Dispatchers.IO) {
        val localModels = catalogRepository.getModelsWithLocalFiles()
        var deletedCount = 0
        for (model in localModels) {
            clearPauseFlag(model.id)
            runCatching {
                WorkManager.getInstance(appContext)
                    .cancelUniqueWork(ModelDownloadWorker.uniqueWorkName(model.id))
            }
            model.localPath?.let { path ->
                val f = File(path)
                if (f.exists() && f.delete()) deletedCount++
            }
            catalogRepository.updateModelState(
                id = model.id,
                status = ModelStatus.NOT_DOWNLOADED,
                progress = 0f,
                localPath = null,
            )
        }
        modelsDirectory.listFiles()?.forEach { file ->
            if (file.isFile && (file.extension.equals("gguf", true) || file.extension.equals("part", true))) {
                file.delete()
            }
        }
        auditLogRepository.appendEntry(
            sessionId = SYSTEM_SESSION_ID,
            toolName = "model.storage.clear_all",
            argumentsJson = """{"deletedCount":$deletedCount}""",
            policyDecision = PolicyDecision.ALLOW,
            userApproved = true,
        )
        StorageActionResult.Success("Cleared local model storage ($deletedCount file(s)).")
    }

    private fun pauseKey(modelId: String): String = "pause_requested_$modelId"

    private fun escapeJson(raw: String): String =
        raw.replace("\\", "\\\\").replace("\"", "\\\"")

    companion object {
        const val SYSTEM_SESSION_ID = "system-model-manager"
        private const val PREFS_NAME = "forgepal_download_ctrl"
    }
}
