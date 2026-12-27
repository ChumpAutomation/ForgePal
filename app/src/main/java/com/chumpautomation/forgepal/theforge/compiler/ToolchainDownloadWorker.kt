package com.chumpautomation.forgepal.theforge.compiler

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

class ToolchainDownloadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val manager = CompilerToolchainManager(applicationContext)
        val manifest = runCatching { manager.loadManifest() }.getOrElse { err ->
            return@withContext Result.failure(workDataOf("error" to (err.message ?: "Failed to load toolchain manifest")))
        }
        val root = manager.toolchainRootDir()
        val total = manifest.artifacts.size.coerceAtLeast(1)

        manifest.artifacts.forEachIndexed { index, spec ->
            setProgress(
                workDataOf(
                    "artifactId" to spec.id,
                    "completed" to index,
                    "total" to total,
                    "percent" to ((index * 100) / total),
                ),
            )
            val dl = downloadAndVerifyArtifact(spec = spec, toolchainRoot = root)
            if (dl.isFailure) {
                val msg = dl.exceptionOrNull()?.message ?: "Download failed for ${spec.id}"
                return@withContext Result.failure(workDataOf("error" to msg, "artifactId" to spec.id))
            }
            val finalJar = dl.getOrThrow()
            if (spec.requiresDexBootstrap) {
                val dexOut = CompilerToolchainManager.dexFileFor(root, spec.relativePath)
                if (!dexOut.isFile || dexOut.length() == 0L) {
                    val dexRes = manager.bootstrapDexArtifact(finalJar, dexOut)
                    if (dexRes.isFailure) {
                        val msg = dexRes.exceptionOrNull()?.message ?: "DEX bootstrap failed for ${spec.id}"
                        return@withContext Result.failure(workDataOf("error" to msg, "artifactId" to spec.id))
                    }
                }
            }
        }

        setProgress(workDataOf("completed" to total, "total" to total, "percent" to 100))
        Result.success()
    }

    companion object {
        private val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(20L, TimeUnit.SECONDS)
                .readTimeout(120L, TimeUnit.SECONDS)
                .followRedirects(true)
                .build()
        }

        suspend fun downloadAndVerifyArtifact(
            spec: ToolchainArtifactSpec,
            toolchainRoot: File,
            httpClient: OkHttpClient = defaultClient,
            allowInsecureForTests: Boolean = false,
        ): kotlin.Result<File> = withContext(Dispatchers.IO) {
            runCatching {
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
                    return@runCatching finalFile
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

                val downloadTarget = if (spec.extractEntryPath != null) {
                    File(finalFile.parentFile, "${finalFile.name}.archive")
                } else {
                    finalFile
                }
                val partFile = File(finalFile.parentFile, "${finalFile.name}.part")
                val tmpFile = File(finalFile.parentFile, "${finalFile.name}.tmp")

                var downloaded = false
                var lastErr: Throwable? = null
                for (url in urls) {
                    try {
                        downloadWithRangeResume(url, partFile, httpClient)
                        downloaded = true
                        break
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

                if (spec.extractEntryPath != null) {
                    if (tmpFile.exists()) tmpFile.delete()
                    try {
                        ZipFile(partFile).use { zf ->
                            val entry = zf.getEntry(spec.extractEntryPath)
                                ?: throw IOException("Archive missing expected entry '${spec.extractEntryPath}'")
                            zf.getInputStream(entry).use { input ->
                                FileOutputStream(tmpFile).use { out -> input.copyTo(out) }
                            }
                        }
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
                    if (downloadTarget != finalFile) downloadTarget.delete()
                    throw SecurityException("SHA-256 verification failed for artifact '${spec.id}'. Corrupt download deleted.")
                }

                if (partFile.exists()) partFile.delete()
                if (finalFile.exists()) finalFile.delete()
                if (!tmpFile.renameTo(finalFile)) {
                    tmpFile.copyTo(finalFile, overwrite = true)
                    tmpFile.delete()
                }
                finalFile.setReadOnly()
                finalFile
            }
        }

        private fun downloadWithRangeResume(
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

            httpClient.newCall(req).execute().use { res ->
                when {
                    res.code == 429 || res.code == 404 || res.code >= 500 -> {
                        throw HttpRetryableFallbackException("HTTP ${res.code} from $url")
                    }
                    res.code == 416 -> {
                        // Server says existing bytes are past EOF; reset and let next attempt fetch cleanly
                        partFile.delete()
                        throw HttpRetryableFallbackException("HTTP 416 Range Not Satisfiable from $url")
                    }
                    !res.isSuccessful && res.code != 206 -> {
                        throw IOException("HTTP ${res.code} downloading $url")
                    }
                }
                val append = res.code == 206 && existing > 0L
                val input = res.body?.byteStream() ?: throw IOException("Empty response body from $url")
                FileOutputStream(partFile, append).use { out ->
                    input.copyTo(out)
                }
            }
        }

        private class HttpRetryableFallbackException(message: String) : IOException(message)
    }
}
