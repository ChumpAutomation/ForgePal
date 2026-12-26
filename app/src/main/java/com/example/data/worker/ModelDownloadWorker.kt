package com.example.data.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.ForgePalApp
import com.example.R
import com.example.core.security.AuditHashChain
import com.example.data.local.entity.ModelStatus
import com.example.data.local.entity.PolicyDecision
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

class ModelDownloadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? ForgePalApp
            ?: return Result.failure(errorData("ForgePalApp unavailable."))

        val container = app.container
        val catalogRepo = container.modelCatalogRepository
        val auditRepo = container.auditLogRepository
        val storageManager = container.modelStorageManager

        val modelId = inputData.getString(KEY_MODEL_ID)?.takeIf { it.isNotBlank() }
            ?: return failWithMessage(storageManager, "Missing model ID.")

        var lastProgress = 0.01f
        var partFile: File? = null
        var modelName = modelId

        return try {
            val model = catalogRepo.getModelById(modelId)
                ?: return failWithMessage(storageManager, "Model $modelId not found in catalog.")
            modelName = model.name

            if (!isValidHttpsUrl(model.repoUrl)) {
                return failWithMessage(storageManager, "Invalid or non-HTTPS download URL for ${model.name}.")
            }

            val modelsDir = storageManager.modelsDirectory
            val safeName = sanitizeFileName(model.fileName)
            val targetFile = File(modelsDir, safeName)
            val resolvedPartFile = File(modelsDir, "$safeName.part")
            partFile = resolvedPartFile

            if (!isPathInsideDirectory(targetFile, modelsDir) || !isPathInsideDirectory(resolvedPartFile, modelsDir)) {
                return failWithMessage(storageManager, "Resolved model path escaped app models directory.")
            }

            createNotificationChannel(applicationContext)
            storageManager.clearPauseFlag(modelId)

            var existingBytes = if (resolvedPartFile.exists()) resolvedPartFile.length().coerceAtLeast(0L) else 0L
            val estimatedTotalBytes = (model.fileSizeGb * 1024f * 1024f * 1024f).toLong().coerceAtLeast(1L)
            lastProgress = if (existingBytes > 0L) {
                (existingBytes.toFloat() / estimatedTotalBytes.toFloat()).coerceIn(0.01f, 0.99f)
            } else {
                0.01f
            }

            catalogRepo.updateDownloadProgress(
                id = model.id,
                status = ModelStatus.DOWNLOADING,
                progress = lastProgress,
            )
            tryPromoteForeground(model.name, (lastProgress * 100f).roundToInt())

            runCatching {
                auditRepo.appendEntry(
                    sessionId = SYSTEM_SESSION_ID,
                    toolName = if (existingBytes > 0L) "model.download.resume" else "model.download.start",
                    argumentsJson = """{"modelId":"${model.id}","rangeStart":$existingBytes}""",
                    policyDecision = PolicyDecision.ALLOW,
                    userApproved = true,
                )
            }

            val request = try {
                Request.Builder()
                    .url(model.repoUrl.trim())
                    .header("User-Agent", "ForgePal-Android/1.0")
                    .apply {
                        if (existingBytes > 0L) {
                            header("Range", "bytes=$existingBytes-")
                        }
                    }
                    .build()
            } catch (e: IllegalArgumentException) {
                catalogRepo.updateModelState(model.id, ModelStatus.NOT_DOWNLOADED, 0f, null)
                return failWithMessage(
                    storageManager,
                    "Invalid download URL for ${model.name}: ${e.message ?: "malformed URI"}",
                )
            }

            val call = sharedHttpClient.newCall(request)
            storageManager.registerActiveCall(model.id, call)

            val response = call.execute()
            response.use { resp ->
                val code = resp.code
                val contentRange = resp.header("Content-Range")
                val body = resp.body
                val contentLength = body?.contentLength() ?: -1L

                when (val decision = resolveResumeDecision(code, existingBytes, contentLength, contentRange)) {
                    is ResumeDecision.AlreadyComplete -> {
                        finalizeAndVerify(
                            modelId = model.id,
                            modelName = model.name,
                            expectedSha256 = model.sha256,
                            partFile = resolvedPartFile,
                            targetFile = targetFile,
                            catalogRepo = catalogRepo,
                            auditRepo = auditRepo,
                            storageManager = storageManager,
                        )
                    }

                    is ResumeDecision.RestartFromZeroRetry -> {
                        resolvedPartFile.delete()
                        Result.retry()
                    }

                    is ResumeDecision.RetryableFailure -> {
                        catalogRepo.updateDownloadProgress(model.id, ModelStatus.PAUSED, lastProgress)
                        storageManager.emitDownloadError("Temporary HTTP $code while downloading ${model.name}. Will retry.")
                        Result.retry()
                    }

                    is ResumeDecision.FatalFailure -> {
                        catalogRepo.updateModelState(
                            id = model.id,
                            status = ModelStatus.NOT_DOWNLOADED,
                            progress = 0f,
                            localPath = null,
                        )
                        resolvedPartFile.delete()
                        runCatching {
                            auditRepo.appendEntry(
                                sessionId = SYSTEM_SESSION_ID,
                                toolName = "model.download.failed",
                                argumentsJson = """{"modelId":"${model.id}","httpCode":$code}""",
                                policyDecision = PolicyDecision.ALLOW,
                                userApproved = null,
                            )
                        }
                        failWithMessage(
                            storageManager,
                            "Download failed for ${model.name} (HTTP $code). Verify the Hugging Face URL or open the repo page.",
                        )
                    }

                    is ResumeDecision.StreamToPart -> {
                        if (body == null) {
                            return Result.retry()
                        }
                        if (!decision.append) {
                            existingBytes = 0L
                        }
                        val totalBytes = if (decision.totalBytes > 0L) decision.totalBytes else estimatedTotalBytes
                        var downloadedBytes = existingBytes
                        var lastReportMillis = System.currentTimeMillis()

                        body.byteStream().use { input ->
                            FileOutputStream(resolvedPartFile, decision.append).use { output ->
                                val buffer = ByteArray(BUFFER_BYTES)
                                while (true) {
                                    if (isStopped) {
                                        throw CancellationException("Download worker stopped.")
                                    }
                                    val read = input.read(buffer)
                                    if (read <= 0) break
                                    output.write(buffer, 0, read)
                                    downloadedBytes += read

                                    val computed = (downloadedBytes.toFloat() / totalBytes.toFloat())
                                        .coerceIn(0.01f, 0.99f)
                                    val now = System.currentTimeMillis()
                                    if (computed - lastProgress >= 0.015f || now - lastReportMillis >= 400L) {
                                        lastProgress = computed
                                        lastReportMillis = now
                                        catalogRepo.updateDownloadProgress(
                                            id = model.id,
                                            status = ModelStatus.DOWNLOADING,
                                            progress = computed,
                                        )
                                        setProgress(
                                            Data.Builder()
                                                .putString(KEY_MODEL_ID, model.id)
                                                .putFloat(KEY_PROGRESS, computed)
                                                .putLong(KEY_DOWNLOADED_BYTES, downloadedBytes)
                                                .putLong(KEY_TOTAL_BYTES, totalBytes)
                                                .build(),
                                        )
                                        tryPromoteForeground(model.name, (computed * 100f).roundToInt())
                                    }
                                }
                                output.flush()
                            }
                        }

                        finalizeAndVerify(
                            modelId = model.id,
                            modelName = model.name,
                            expectedSha256 = model.sha256,
                            partFile = resolvedPartFile,
                            targetFile = targetFile,
                            catalogRepo = catalogRepo,
                            auditRepo = auditRepo,
                            storageManager = storageManager,
                        )
                    }
                }
            }
        } catch (_: CancellationException) {
            partFile?.let { file ->
                runCatching {
                    handleStopOrCancel(
                        modelId = modelId,
                        partFile = file,
                        lastProgress = lastProgress,
                        storageManager = storageManager,
                        catalogRepo = catalogRepo,
                        auditRepo = auditRepo,
                    )
                }
            }
            Result.success()
        } catch (t: Throwable) {
            if (isStopped) {
                partFile?.let { file ->
                    runCatching {
                        handleStopOrCancel(
                            modelId = modelId,
                            partFile = file,
                            lastProgress = lastProgress,
                            storageManager = storageManager,
                            catalogRepo = catalogRepo,
                            auditRepo = auditRepo,
                        )
                    }
                }
                Result.success()
            } else {
                val reason = t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
                runCatching {
                    catalogRepo.updateDownloadProgress(modelId, ModelStatus.PAUSED, lastProgress)
                }
                runCatching {
                    auditRepo.appendEntry(
                        sessionId = SYSTEM_SESSION_ID,
                        toolName = "model.download.interrupted",
                        argumentsJson = """{"modelId":"$modelId","bytes":${partFile?.length() ?: 0L}}""",
                        policyDecision = PolicyDecision.ALLOW,
                        userApproved = null,
                    )
                }
                storageManager.emitDownloadError("Download paused for $modelName: $reason")
                Result.retry()
            }
        } finally {
            storageManager.unregisterActiveCall(modelId)
        }
    }

    private suspend fun handleStopOrCancel(
        modelId: String,
        partFile: File,
        lastProgress: Float,
        storageManager: com.example.data.repository.ModelStorageManager,
        catalogRepo: com.example.data.repository.ModelCatalogRepository,
        auditRepo: com.example.data.repository.AuditLogRepository,
    ) {
        val paused = storageManager.consumePauseFlag(modelId)
        if (paused) {
            catalogRepo.updateDownloadProgress(
                id = modelId,
                status = ModelStatus.PAUSED,
                progress = lastProgress.coerceIn(0.01f, 0.99f),
            )
            auditRepo.appendEntry(
                sessionId = SYSTEM_SESSION_ID,
                toolName = "model.download.paused",
                argumentsJson = """{"modelId":"$modelId","bytes":${partFile.length()}}""",
                policyDecision = PolicyDecision.ALLOW,
                userApproved = true,
            )
        } else {
            partFile.delete()
            catalogRepo.updateModelState(
                id = modelId,
                status = ModelStatus.NOT_DOWNLOADED,
                progress = 0f,
                localPath = null,
            )
            auditRepo.appendEntry(
                sessionId = SYSTEM_SESSION_ID,
                toolName = "model.download.cancelled",
                argumentsJson = """{"modelId":"$modelId"}""",
                policyDecision = PolicyDecision.ALLOW,
                userApproved = true,
            )
        }
    }

    private suspend fun finalizeAndVerify(
        modelId: String,
        modelName: String,
        expectedSha256: String,
        partFile: File,
        targetFile: File,
        catalogRepo: com.example.data.repository.ModelCatalogRepository,
        auditRepo: com.example.data.repository.AuditLogRepository,
        storageManager: com.example.data.repository.ModelStorageManager,
    ): Result {
        if (targetFile.exists()) targetFile.delete()
        if (!partFile.renameTo(targetFile)) {
            partFile.copyTo(targetFile, overwrite = true)
            partFile.delete()
        }

        val computedHash = AuditHashChain.sha256File(targetFile)
        val hashMatches = if (expectedSha256.isNotBlank()) {
            computedHash.equals(expectedSha256, ignoreCase = true)
        } else {
            targetFile.length() > 0L
        }
        val ggufCheck = com.example.core.inference.GgufInspector.inspect(targetFile)
        val ggufValid = ggufCheck is com.example.core.inference.GgufInspectionResult.Valid
        val verified = hashMatches && ggufValid

        val finalStatus = if (verified) ModelStatus.READY else ModelStatus.CORRUPT
        catalogRepo.updateModelState(
            id = modelId,
            status = finalStatus,
            progress = 1f,
            localPath = targetFile.absolutePath,
        )
        runCatching {
            auditRepo.appendEntry(
                sessionId = SYSTEM_SESSION_ID,
                toolName = if (verified) "model.download.complete" else "model.checksum.mismatch",
                argumentsJson = """{"modelId":"$modelId","bytes":${targetFile.length()},"sha256Prefix":"${computedHash.take(12)}","verified":$verified,"ggufValid":$ggufValid}""",
                policyDecision = if (verified) PolicyDecision.ALLOW else PolicyDecision.BLOCK,
                userApproved = true,
            )
        }
        return if (verified) {
            Result.success(
                Data.Builder()
                    .putString(KEY_MODEL_ID, modelId)
                    .putString(KEY_LOCAL_PATH, targetFile.absolutePath)
                    .putString(KEY_SHA256, computedHash)
                    .build(),
            )
        } else {
            val failReason = if (!hashMatches) {
                "SHA-256 verification failed for $modelName."
            } else {
                (ggufCheck as com.example.core.inference.GgufInspectionResult.Invalid).reason
            }
            failWithMessage(storageManager, failReason)
        }
    }

    private fun failWithMessage(
        storageManager: com.example.data.repository.ModelStorageManager,
        message: String,
    ): Result {
        storageManager.emitDownloadError(message)
        return Result.failure(errorData(message))
    }

    private fun createForegroundInfo(modelName: String, percent: Int): ForegroundInfo {
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading $modelName")
            .setContentText("${percent.coerceIn(0, 100)}% complete")
            .setProgress(100, percent.coerceIn(0, 100), false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

        val notificationId = NOTIFICATION_ID_BASE + (id.hashCode() and 0x7FFF)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                notificationId,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        createNotificationChannel(applicationContext)
        return createForegroundInfo(modelName = "GGUF model", percent = 0)
    }

    private suspend fun tryPromoteForeground(modelName: String, percent: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            // Gracefully stay as a standard background WorkManager request when notifications are denied.
            return
        }
        try {
            setForeground(createForegroundInfo(modelName, percent))
        } catch (_: SecurityException) {
            // Fallback to background WorkManager execution.
        } catch (_: IllegalStateException) {
            // Fallback when Android 14/15 disallows foreground service start from current state.
        } catch (_: Throwable) {
            // Never crash downloads due to platform foreground-service/notification edge cases.
        }
    }

    private fun errorData(message: String): Data =
        Data.Builder().putString(KEY_ERROR, message).build()

    sealed interface ResumeDecision {
        data class StreamToPart(val append: Boolean, val totalBytes: Long) : ResumeDecision
        data object AlreadyComplete : ResumeDecision
        data object RestartFromZeroRetry : ResumeDecision
        data object RetryableFailure : ResumeDecision
        data object FatalFailure : ResumeDecision
    }

    companion object {
        const val KEY_MODEL_ID = "model_id"
        const val KEY_PROGRESS = "progress"
        const val KEY_DOWNLOADED_BYTES = "downloaded_bytes"
        const val KEY_TOTAL_BYTES = "total_bytes"
        const val KEY_LOCAL_PATH = "local_path"
        const val KEY_SHA256 = "sha256"
        const val KEY_ERROR = "error"
        const val CHANNEL_ID = "model_downloads"
        private const val NOTIFICATION_ID_BASE = 4100
        private const val BUFFER_BYTES = 64 * 1024
        private const val SYSTEM_SESSION_ID = "system-model-manager"

        internal val sharedHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(25, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }

        private val CONTENT_RANGE_TOTAL_REGEX = Regex("""bytes\s+(?:\d+-\d+|\*)/(\d+)""", RegexOption.IGNORE_CASE)

        fun isValidHttpsUrl(rawUrl: String?): Boolean {
            val trimmed = rawUrl?.trim().orEmpty()
            if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return false
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
            return "https".equals(uri.scheme, ignoreCase = true) && !uri.host.isNullOrBlank()
        }

        fun resolveRepoPageUrl(rawUrl: String): String {
            val trimmed = rawUrl.trim()
            val marker = "/resolve/"
            val idx = trimmed.indexOf(marker)
            return if (idx > 0 && trimmed.contains("huggingface.co", ignoreCase = true)) {
                trimmed.substring(0, idx)
            } else {
                trimmed
            }
        }

        fun createNotificationChannel(context: Context) {
            runCatching {
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    ?: return
                if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                    val channel = NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.notification_channel_downloads),
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply {
                        description = context.getString(R.string.notification_channel_downloads_desc)
                        setShowBadge(false)
                    }
                    manager.createNotificationChannel(channel)
                }
            }
        }

        fun uniqueWorkName(modelId: String): String = "model_download_$modelId"

        fun enqueue(context: Context, modelId: String): kotlin.Result<Unit> = runCatching {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
                .setInputData(
                    Data.Builder()
                        .putString(KEY_MODEL_ID, modelId)
                        .build(),
                )
                .setConstraints(constraints)
                .addTag(uniqueWorkName(modelId))
                .build()

            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(
                    uniqueWorkName(modelId),
                    ExistingWorkPolicy.REPLACE,
                    request,
                )
        }.map { }

        fun parseTotalBytesFromContentRange(header: String?): Long {
            if (header.isNullOrBlank()) return -1L
            val match = CONTENT_RANGE_TOTAL_REGEX.find(header.trim()) ?: return -1L
            return match.groupValues.getOrNull(1)?.toLongOrNull() ?: -1L
        }

        fun resolveResumeDecision(
            httpCode: Int,
            existingBytes: Long,
            contentLength: Long,
            contentRangeHeader: String?,
        ): ResumeDecision {
            return when {
                httpCode == 206 -> {
                    val rangeTotal = parseTotalBytesFromContentRange(contentRangeHeader)
                    val total = if (rangeTotal > 0L) {
                        rangeTotal
                    } else if (contentLength > 0L) {
                        existingBytes + contentLength
                    } else {
                        -1L
                    }
                    ResumeDecision.StreamToPart(append = true, totalBytes = total)
                }

                httpCode in 200..299 -> {
                    ResumeDecision.StreamToPart(append = false, totalBytes = contentLength)
                }

                httpCode == 416 -> {
                    val rangeTotal = parseTotalBytesFromContentRange(contentRangeHeader)
                    if (existingBytes > 0L && rangeTotal == existingBytes) {
                        ResumeDecision.AlreadyComplete
                    } else {
                        ResumeDecision.RestartFromZeroRetry
                    }
                }

                httpCode == 429 || httpCode in 500..599 -> ResumeDecision.RetryableFailure
                else -> ResumeDecision.FatalFailure
            }
        }

        fun sanitizeFileName(raw: String): String =
            raw.replace(Regex("[^a-zA-Z0-9._-]"), "_")

        internal fun isPathInsideDirectory(candidate: File, parentDir: File): Boolean {
            val parentPath = parentDir.canonicalPath
            val candidatePath = candidate.canonicalPath
            return candidatePath.startsWith(parentPath + File.separator)
        }
    }
}
