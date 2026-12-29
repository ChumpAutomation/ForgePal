package com.chumpautomation.forgepal.theforge.compiler

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/**
 * Streams and SHA-256-verifies toolchain archives in the background with minimal heap usage.
 * Never runs D8 or bytecode-to-DEX conversion in the main app process; heavy DEX optimization
 * runs exclusively inside the isolated `:compiler` process via [ApkCompilerService].
 */
class ToolchainDownloadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (runAttemptCount >= MAX_RETRY_ATTEMPTS) {
            return@withContext Result.failure(
                workDataOf(
                    "error" to "Toolchain download stopped after repeated failures. Tap Download to retry or import the offline bundle.",
                    "phase" to "failed",
                ),
            )
        }

        val manager = CompilerToolchainManager(applicationContext)
        val manifest = runCatching { manager.loadManifest() }.getOrElse { err ->
            if (err is CancellationException) throw err
            return@withContext Result.failure(
                workDataOf(
                    "error" to (err.message ?: "Failed to load toolchain manifest"),
                    "phase" to "failed",
                ),
            )
        }
        val root = manager.toolchainRootDir()
        val total = manifest.artifacts.size.coerceAtLeast(1)

        manifest.artifacts.forEachIndexed { index, spec ->
            currentCoroutineContext().ensureActive()
            setProgress(
                workDataOf(
                    "artifactId" to spec.id,
                    "completed" to index,
                    "total" to total,
                    "percent" to ((index * 100) / total),
                    "phase" to "downloading",
                ),
            )
            val dl = downloadAndVerifyArtifact(spec = spec, toolchainRoot = root)
            if (dl.isFailure) {
                val err = dl.exceptionOrNull()
                if (err is CancellationException) throw err
                val msg = err?.message ?: "Download failed for ${spec.id}"
                return@withContext Result.failure(
                    workDataOf(
                        "error" to msg,
                        "artifactId" to spec.id,
                        "phase" to "failed",
                    ),
                )
            }
        }

        setProgress(
            workDataOf(
                "completed" to total,
                "total" to total,
                "percent" to 100,
                "phase" to "downloaded",
            ),
        )
        Result.success()
    }

    companion object {
        const val MAX_RETRY_ATTEMPTS = 3
        private const val COPY_BUFFER_BYTES = 16 * 1024

        private val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(20L, TimeUnit.SECONDS)
                .readTimeout(60L, TimeUnit.SECONDS)
                .followRedirects(true)
                .build()
        }

        suspend fun downloadAndVerifyArtifact(
            spec: ToolchainArtifactSpec,
            toolchainRoot: File,
            httpClient: OkHttpClient = defaultClient,
            allowInsecureForTests: Boolean = false,
        ): kotlin.Result<File> = withContext(Dispatchers.IO) {
            try {
                val normalizedRel = spec.relativePath.replace('\\', '/')
                require(!normalizedRel.startsWith("/") && !normalizedRel.contains("..")) {
                    "Unsafe artifact relative path: $normalizedRel"
                }
                val finalFile = File(toolchainRoot, normalizedRel)
                val canonicalRoot = toolchainRoot.canonicalFile
                require(finalFile.canonicalFile.path.startsWith(canonicalRoot.path + File.separator)) {
                    "Artifact path escapes toolchain root: $normalizedRel"
                }
                finalFile.parentFile?.mkdirs()

                if (finalFile.isFile && finalFile.length() > 0L &&
                    (!CompilerToolchainManager.isPinnedSha(spec.sha256) ||
                        CompilerToolchainManager.verifySha256(finalFile, spec.sha256))
                ) {
                    finalFile.setReadOnly()
                    return@withContext kotlin.Result.success(finalFile)
                }

                val urls = buildList {
                    add(spec.url)
                    if (!spec.mirrorUrl.isNullOrBlank()) add(spec.mirrorUrl)
                }
                urls.forEach { url ->
                    if (!allowInsecureForTests && !url.startsWith("https://", ignoreCase = true)) {
                        throw SecurityException("Toolchain downloads must use HTTPS: $url")
                    }
                }

                val partFile = File(finalFile.parentFile, "${finalFile.name}.part")
                val tmpFile = File(finalFile.parentFile, "${finalFile.name}.tmp")

                var downloaded = false
                var lastErr: Throwable? = null
                for (url in urls) {
                    currentCoroutineContext().ensureActive()
                    try {
                        downloadWithRangeResume(url, partFile, httpClient)
                        downloaded = true
                        break
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: HttpRetryableFallbackException) {
                        lastErr = e
                        continue
                    } catch (e: IOException) {
                        lastErr = e
                        continue
                    }
                }
                if (!downloaded) {
                    throw lastErr ?: IOException("Failed to download ${spec.id}")
                }

                currentCoroutineContext().ensureActive()
                if (spec.extractEntryPath != null) {
                    if (tmpFile.exists()) tmpFile.delete()
                    try {
                        ZipFile(partFile).use { zf ->
                            val entry = zf.getEntry(spec.extractEntryPath)
                                ?: throw IOException("Archive missing expected entry '${spec.extractEntryPath}'")
                            zf.getInputStream(entry).use { input ->
                                FileOutputStream(tmpFile).use { out ->
                                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                                    while (true) {
                                        currentCoroutineContext().ensureActive()
                                        val read = input.read(buffer)
                                        if (read <= 0) break
                                        out.write(buffer, 0, read)
                                    }
                                }
                            }
                        }
                    } catch (ce: CancellationException) {
                        tmpFile.delete()
                        throw ce
                    } catch (t: Throwable) {
                        tmpFile.delete()
                        partFile.delete()
                        throw t
                    }
                } else {
                    if (tmpFile.exists()) tmpFile.delete()
                    if (!partFile.renameTo(tmpFile)) {
                        partFile.copyTo(tmpFile, overwrite = true)
                        partFile.delete()
                    }
                }

                // Always verify SHA-256 when pinned; delete corrupt .part / .tmp immediately on mismatch
                if (CompilerToolchainManager.isPinnedSha(spec.sha256) &&
                    !CompilerToolchainManager.verifySha256(tmpFile, spec.sha256)
                ) {
                    tmpFile.delete()
                    partFile.delete()
                    throw SecurityException("SHA-256 verification failed for artifact '${spec.id}'. Corrupt download deleted.")
                }

                if (partFile.exists()) partFile.delete()
                if (finalFile.exists()) finalFile.delete()
                if (!tmpFile.renameTo(finalFile)) {
                    tmpFile.copyTo(finalFile, overwrite = true)
                    tmpFile.delete()
                }
                finalFile.setReadOnly()
                kotlin.Result.success(finalFile)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                kotlin.Result.failure(t)
            }
        }

        private suspend fun downloadWithRangeResume(
            url: String,
            partFile: File,
            httpClient: OkHttpClient,
        ) {
            val existing = if (partFile.exists()) partFile.length().coerceAtLeast(0L) else 0L
            val req = Request.Builder()
                .url(url)
                .apply {
                    if (existing > 0L) header("Range", "bytes=$existing-")
                }
                .build()

            val call = httpClient.newCall(req)
            val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause != null) {
                    call.cancel()
                }
            }
            try {
                call.execute().use { res ->
                    when {
                        res.code == 429 || res.code == 404 || res.code >= 500 -> {
                            throw HttpRetryableFallbackException("HTTP ${res.code} from $url")
                        }
                        res.code == 416 -> {
                            partFile.delete()
                            throw HttpRetryableFallbackException("HTTP 416 Range Not Satisfiable from $url")
                        }
                        !res.isSuccessful && res.code != 206 -> {
                            throw IOException("HTTP ${res.code} downloading $url")
                        }
                    }
                    val append = res.code == 206 && existing > 0L
                    val input = res.body?.byteStream() ?: throw IOException("Empty response body from $url")
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    FileOutputStream(partFile, append).use { out ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            out.write(buffer, 0, read)
                        }
                    }
                }
            } catch (ioe: IOException) {
                currentCoroutineContext().ensureActive()
                throw ioe
            } finally {
                cancelHandle?.dispose()
            }
        }

        private class HttpRetryableFallbackException(message: String) : IOException(message)
    }
}
