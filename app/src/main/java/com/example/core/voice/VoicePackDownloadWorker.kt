package com.example.core.voice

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
import com.example.core.security.AuditHashChain
import com.example.data.worker.ModelDownloadWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * Manages offline whisper.cpp (.bin) voice packs in app storage (voice/),
 * sharing ModelDownloadWorker's OkHttp client, notification channel, and Range resume logic.
 */
class VoicePackManager(
    context: Context,
    private val onDownloadError: (String) -> Unit = {},
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val activeCalls = ConcurrentHashMap<String, Call>()

    private val _items = MutableStateFlow<List<VoicePackItem>>(emptyList())
    val items: StateFlow<List<VoicePackItem>> = _items.asStateFlow()

    init {
        refreshFromDisk()
    }

    val voiceDirectory: File
        get() = VoicePackCatalog.voiceDirectory(appContext)

    fun getPackSpec(packId: String): VoicePackSpec? =
        _items.value.firstOrNull { it.spec.id == packId }?.spec
            ?: VoicePackCatalog.DEFAULT_VOICE_PACKS.firstOrNull { it.id == packId }

    fun getActivePackId(): String? = prefs.getString(KEY_ACTIVE_PACK_ID, null)

    fun refreshFromDisk() {
        val dir = voiceDirectory
        val activeId = getActivePackId()
        val rebuilt = VoicePackCatalog.DEFAULT_VOICE_PACKS.map { base ->
            val persistedUrl = prefs.getString(urlKey(base.id), null)?.takeIf { it.isNotBlank() }
            val persistedSha = prefs.getString(shaKey(base.id), null).orEmpty()
            val persistedSize = prefs.getFloat(sizeKey(base.id), base.fileSizeMb).takeIf { it > 0f } ?: base.fileSizeMb
            val spec = base.copy(
                repoUrl = persistedUrl ?: base.repoUrl,
                sha256 = persistedSha.ifBlank { base.sha256 },
                fileSizeMb = persistedSize,
            )
            val safeName = ModelDownloadWorker.sanitizeFileName(spec.fileName)
            val target = File(dir, safeName)
            val part = File(dir, "$safeName.part")
            val existingItem = _items.value.firstOrNull { it.spec.id == spec.id }
            val estimatedBytes = (spec.fileSizeMb * BYTES_PER_MIB).toLong().coerceAtLeast(1L)

            when {
                target.exists() && target.isFile && target.length() > 0L -> {
                    val corrupt = prefs.getBoolean(corruptKey(spec.id), false)
                    VoicePackItem(
                        spec = spec,
                        status = if (corrupt) VoicePackDownloadStatus.CORRUPT else VoicePackDownloadStatus.READY,
                        progress = 1f,
                        localPath = target.absolutePath,
                        isActive = activeId == spec.id || (activeId == null && spec.id == defaultActiveCandidateId()),
                    )
                }

                existingItem?.status == VoicePackDownloadStatus.DOWNLOADING && activeCalls.containsKey(spec.id) -> {
                    existingItem.copy(spec = spec)
                }

                part.exists() && part.length() > 0L -> {
                    val progress = (part.length().toFloat() / estimatedBytes.toFloat()).coerceIn(0.01f, 0.99f)
                    VoicePackItem(
                        spec = spec,
                        status = VoicePackDownloadStatus.PAUSED,
                        progress = progress,
                        localPath = null,
                        isActive = false,
                    )
                }

                else -> {
                    VoicePackItem(
                        spec = spec,
                        status = VoicePackDownloadStatus.NOT_DOWNLOADED,
                        progress = 0f,
                        localPath = null,
                        isActive = false,
                    )
                }
            }
        }
        _items.value = rebuilt
    }

    private fun defaultActiveCandidateId(): String? {
        val dir = voiceDirectory
        return VoicePackCatalog.DEFAULT_VOICE_PACKS.firstOrNull { spec ->
            val file = File(dir, ModelDownloadWorker.sanitizeFileName(spec.fileName))
            file.exists() && file.isFile && file.length() > 0L
        }?.id
    }

    fun selectActivePack(packId: String): Boolean {
        val item = _items.value.firstOrNull { it.spec.id == packId } ?: return false
        if (item.status != VoicePackDownloadStatus.READY || item.localPath.isNullOrBlank()) return false
        prefs.edit().putString(KEY_ACTIVE_PACK_ID, packId).apply()
        refreshFromDisk()
        return true
    }

    fun updatePackSource(
        packId: String,
        repoUrl: String,
        fileSizeBytes: Long,
        sha256: String,
    ) {
        val editor = prefs.edit()
            .putString(urlKey(packId), repoUrl)
            .putString(shaKey(packId), sha256.lowercase())
        if (fileSizeBytes > 0L) {
            editor.putFloat(sizeKey(packId), (fileSizeBytes.toFloat() / BYTES_PER_MIB).coerceAtLeast(1f))
        }
        editor.apply()
        refreshFromDisk()
    }

    fun startOrResumeDownload(pack: VoicePackSpec): Result<String> {
        if (!ModelDownloadWorker.isValidHttpsUrl(pack.repoUrl)) {
            return Result.failure(IllegalArgumentException("Invalid download URL for ${pack.name}."))
        }
        clearPauseFlag(pack.id)
        prefs.edit().remove(corruptKey(pack.id)).apply()
        val enqueue = VoicePackDownloadWorker.enqueue(appContext, pack.id)
        if (enqueue.isFailure) {
            return Result.failure(enqueue.exceptionOrNull() ?: IllegalStateException("Scheduler unavailable"))
        }
        updateItem(pack.id) { it.copy(status = VoicePackDownloadStatus.DOWNLOADING, progress = it.progress.coerceAtLeast(0.01f)) }
        return Result.success("Queued offline voice pack download for ${pack.name}.")
    }

    suspend fun pauseDownload(pack: VoicePackSpec): String = withContext(Dispatchers.IO) {
        prefs.edit().putBoolean(pauseKey(pack.id), true).apply()
        activeCalls[pack.id]?.cancel()
        runCatching {
            WorkManager.getInstance(appContext).cancelUniqueWork(VoicePackDownloadWorker.uniqueWorkName(pack.id))
        }
        updateItem(pack.id) {
            it.copy(
                status = VoicePackDownloadStatus.PAUSED,
                progress = it.progress.coerceIn(0.01f, 0.99f),
            )
        }
        "Paused ${pack.name}. Resume continues from saved bytes."
    }

    suspend fun cancelDownload(packId: String): String = withContext(Dispatchers.IO) {
        clearPauseFlag(packId)
        activeCalls[packId]?.cancel()
        runCatching {
            WorkManager.getInstance(appContext).cancelUniqueWork(VoicePackDownloadWorker.uniqueWorkName(packId))
        }
        val spec = getPackSpec(packId)
        if (spec != null) {
            val part = File(voiceDirectory, "${ModelDownloadWorker.sanitizeFileName(spec.fileName)}.part")
            if (part.exists()) part.delete()
        }
        refreshFromDisk()
        "Cancelled download${spec?.let { " for ${it.name}" } ?: ""}."
    }

    suspend fun verifyPack(pack: VoicePackSpec): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val target = File(voiceDirectory, ModelDownloadWorker.sanitizeFileName(pack.fileName))
        if (!target.exists() || !target.isFile || target.length() <= 0L) {
            refreshFromDisk()
            return@withContext false to "Local file missing for ${pack.name}."
        }
        val computed = AuditHashChain.sha256File(target)
        val matches = pack.sha256.isBlank() || computed.equals(pack.sha256, ignoreCase = true)
        prefs.edit().putBoolean(corruptKey(pack.id), !matches).apply()
        refreshFromDisk()
        if (matches) {
            true to "Verified ${pack.name} (${computed.take(12)}…)."
        } else {
            false to "SHA-256 mismatch for ${pack.name}."
        }
    }

    suspend fun deletePack(pack: VoicePackSpec): String = withContext(Dispatchers.IO) {
        cancelDownload(pack.id)
        val dir = voiceDirectory
        val safeName = ModelDownloadWorker.sanitizeFileName(pack.fileName)
        File(dir, safeName).takeIf { it.exists() }?.delete()
        File(dir, "$safeName.part").takeIf { it.exists() }?.delete()
        prefs.edit().remove(corruptKey(pack.id)).apply()
        if (getActivePackId() == pack.id) {
            prefs.edit().remove(KEY_ACTIVE_PACK_ID).apply()
        }
        refreshFromDisk()
        "Removed local voice pack ${pack.name}."
    }

    internal fun registerActiveCall(packId: String, call: Call) {
        activeCalls[packId] = call
    }

    internal fun unregisterActiveCall(packId: String) {
        activeCalls.remove(packId)
    }

    internal fun clearPauseFlag(packId: String) {
        prefs.edit().remove(pauseKey(packId)).apply()
    }

    internal fun consumePauseFlag(packId: String): Boolean {
        val key = pauseKey(packId)
        val paused = prefs.getBoolean(key, false)
        prefs.edit().remove(key).apply()
        return paused
    }

    internal fun markState(packId: String, status: VoicePackDownloadStatus, progress: Float, localPath: String? = null) {
        updateItem(packId) {
            it.copy(
                status = status,
                progress = progress.coerceIn(0f, 1f),
                localPath = localPath ?: it.localPath,
            )
        }
    }

    internal fun markCorrupt(packId: String, corrupt: Boolean) {
        prefs.edit().putBoolean(corruptKey(packId), corrupt).apply()
    }

    internal fun emitError(message: String) {
        onDownloadError(message)
    }

    private fun updateItem(packId: String, transform: (VoicePackItem) -> VoicePackItem) {
        _items.update { list ->
            list.map { item -> if (item.spec.id == packId) transform(item) else item }
        }
    }

    private fun pauseKey(packId: String) = "voice_pause_$packId"
    private fun corruptKey(packId: String) = "voice_corrupt_$packId"
    private fun urlKey(packId: String) = "voice_url_$packId"
    private fun shaKey(packId: String) = "voice_sha_$packId"
    private fun sizeKey(packId: String) = "voice_size_mb_$packId"

    companion object {
        private const val PREFS_NAME = "forgepal_voice_packs"
        private const val KEY_ACTIVE_PACK_ID = "active_voice_pack_id"
        private const val BYTES_PER_MIB = 1024f * 1024f
    }
}

class VoicePackDownloadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? ForgePalApp ?: return Result.failure()
        val manager = app.container.voicePackManager
        val voiceSessionManager = app.container.voiceSessionManager
        val packId = inputData.getString(KEY_VOICE_PACK_ID)?.takeIf { it.isNotBlank() }
            ?: return Result.failure()
        val spec = manager.getPackSpec(packId) ?: return fail(manager, "Voice pack $packId not found.")

        if (!ModelDownloadWorker.isValidHttpsUrl(spec.repoUrl)) {
            return fail(manager, "Invalid download URL for ${spec.name}.")
        }

        var lastProgress = 0.01f
        var partFile: File? = null

        return try {
            val dir = manager.voiceDirectory
            val safeName = ModelDownloadWorker.sanitizeFileName(spec.fileName)
            val targetFile = File(dir, safeName)
            val resolvedPart = File(dir, "$safeName.part")
            partFile = resolvedPart

            if (!ModelDownloadWorker.isPathInsideDirectory(targetFile, dir) ||
                !ModelDownloadWorker.isPathInsideDirectory(resolvedPart, dir)
            ) {
                return fail(manager, "Resolved voice pack path escaped app storage.")
            }

            ModelDownloadWorker.createNotificationChannel(applicationContext)
            manager.clearPauseFlag(packId)

            var existingBytes = if (resolvedPart.exists()) resolvedPart.length().coerceAtLeast(0L) else 0L
            val estimatedTotalBytes = (spec.fileSizeMb * 1024f * 1024f).toLong().coerceAtLeast(1L)
            lastProgress = if (existingBytes > 0L) {
                (existingBytes.toFloat() / estimatedTotalBytes.toFloat()).coerceIn(0.01f, 0.99f)
            } else {
                0.01f
            }

            manager.markState(packId, VoicePackDownloadStatus.DOWNLOADING, lastProgress)
            tryPromoteForeground(spec.name, (lastProgress * 100f).roundToInt())

            val request = Request.Builder()
                .url(spec.repoUrl.trim())
                .header("User-Agent", "ForgePal-Android/1.0")
                .apply {
                    if (existingBytes > 0L) header("Range", "bytes=$existingBytes-")
                }
                .build()

            val call = ModelDownloadWorker.sharedHttpClient.newCall(request)
            manager.registerActiveCall(packId, call)

            call.execute().use { resp ->
                val body = resp.body
                val decision = ModelDownloadWorker.resolveResumeDecision(
                    httpCode = resp.code,
                    existingBytes = existingBytes,
                    contentLength = body?.contentLength() ?: -1L,
                    contentRangeHeader = resp.header("Content-Range"),
                )
                when (decision) {
                    is ModelDownloadWorker.ResumeDecision.AlreadyComplete -> {
                        finalizePack(spec, resolvedPart, targetFile, manager, voiceSessionManager)
                    }

                    is ModelDownloadWorker.ResumeDecision.RestartFromZeroRetry -> {
                        resolvedPart.delete()
                        Result.retry()
                    }

                    is ModelDownloadWorker.ResumeDecision.RetryableFailure -> {
                        manager.markState(packId, VoicePackDownloadStatus.PAUSED, lastProgress)
                        manager.emitError("Temporary HTTP ${resp.code} while downloading ${spec.name}. Will retry.")
                        Result.retry()
                    }

                    is ModelDownloadWorker.ResumeDecision.FatalFailure -> {
                        resolvedPart.delete()
                        manager.markState(packId, VoicePackDownloadStatus.NOT_DOWNLOADED, 0f)
                        fail(manager, "Download failed for ${spec.name} (HTTP ${resp.code}). Refresh URL or open repo.")
                    }

                    is ModelDownloadWorker.ResumeDecision.StreamToPart -> {
                        if (body == null) return Result.retry()
                        if (!decision.append) existingBytes = 0L
                        val totalBytes = if (decision.totalBytes > 0L) decision.totalBytes else estimatedTotalBytes
                        var downloaded = existingBytes
                        var lastReport = System.currentTimeMillis()

                        body.byteStream().use { input ->
                            FileOutputStream(resolvedPart, decision.append).use { output ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    if (isStopped) throw CancellationException("Stopped")
                                    val read = input.read(buf)
                                    if (read <= 0) break
                                    output.write(buf, 0, read)
                                    downloaded += read

                                    val computed = (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0.01f, 0.99f)
                                    val now = System.currentTimeMillis()
                                    if (computed - lastProgress >= 0.02f || now - lastReport >= 350L) {
                                        lastProgress = computed
                                        lastReport = now
                                        manager.markState(packId, VoicePackDownloadStatus.DOWNLOADING, computed)
                                        tryPromoteForeground(spec.name, (computed * 100f).roundToInt())
                                    }
                                }
                                output.flush()
                            }
                        }
                        finalizePack(spec, resolvedPart, targetFile, manager, voiceSessionManager)
                    }
                }
            }
        } catch (_: CancellationException) {
            handleStop(packId, partFile, lastProgress, manager)
            Result.success()
        } catch (t: Throwable) {
            if (isStopped) {
                handleStop(packId, partFile, lastProgress, manager)
                Result.success()
            } else {
                manager.markState(packId, VoicePackDownloadStatus.PAUSED, lastProgress)
                manager.emitError("Voice pack download paused for ${spec.name}: ${t.message ?: t::class.java.simpleName}")
                Result.retry()
            }
        } finally {
            manager.unregisterActiveCall(packId)
        }
    }

    private fun handleStop(packId: String, partFile: File?, lastProgress: Float, manager: VoicePackManager) {
        if (manager.consumePauseFlag(packId)) {
            manager.markState(packId, VoicePackDownloadStatus.PAUSED, lastProgress.coerceIn(0.01f, 0.99f))
        } else {
            partFile?.delete()
            manager.refreshFromDisk()
        }
    }

    private fun finalizePack(
        spec: VoicePackSpec,
        partFile: File,
        targetFile: File,
        manager: VoicePackManager,
        voiceSessionManager: VoiceSessionManager,
    ): Result {
        if (targetFile.exists()) targetFile.delete()
        if (!partFile.renameTo(targetFile)) {
            partFile.copyTo(targetFile, overwrite = true)
            partFile.delete()
        }
        val computed = AuditHashChain.sha256File(targetFile)
        val verified = if (spec.sha256.isNotBlank()) {
            computed.equals(spec.sha256, ignoreCase = true)
        } else {
            targetFile.length() > 0L
        }
        manager.markCorrupt(spec.id, !verified)
        manager.refreshFromDisk()
        voiceSessionManager.refreshVoicePackStatus()
        return if (verified) {
            Result.success()
        } else {
            fail(manager, "SHA-256 verification failed for ${spec.name}.")
        }
    }

    private fun fail(manager: VoicePackManager, msg: String): Result {
        manager.emitError(msg)
        return Result.failure(Data.Builder().putString(KEY_ERROR, msg).build())
    }

    private suspend fun tryPromoteForeground(name: String, percent: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        runCatching {
            val notification = NotificationCompat.Builder(applicationContext, ModelDownloadWorker.CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Downloading $name")
                .setContentText("${percent.coerceIn(0, 100)}% complete")
                .setProgress(100, percent.coerceIn(0, 100), false)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build()
            val idNum = NOTIFICATION_ID_BASE + (id.hashCode() and 0x7FFF)
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ForegroundInfo(idNum, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                ForegroundInfo(idNum, notification)
            }
            setForeground(info)
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        ModelDownloadWorker.createNotificationChannel(applicationContext)
        val notification = NotificationCompat.Builder(applicationContext, ModelDownloadWorker.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading voice pack")
            .setProgress(100, 0, true)
            .setOngoing(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID_BASE, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID_BASE, notification)
        }
    }

    companion object {
        const val KEY_VOICE_PACK_ID = "voice_pack_id"
        private const val KEY_ERROR = "error"
        private const val NOTIFICATION_ID_BASE = 4300

        fun uniqueWorkName(packId: String): String = "voice_pack_download_$packId"

        fun enqueue(context: Context, packId: String): kotlin.Result<Unit> = runCatching {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = OneTimeWorkRequestBuilder<VoicePackDownloadWorker>()
                .setInputData(Data.Builder().putString(KEY_VOICE_PACK_ID, packId).build())
                .setConstraints(constraints)
                .addTag(uniqueWorkName(packId))
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(uniqueWorkName(packId), ExistingWorkPolicy.REPLACE, request)
        }.map { }
    }
}
