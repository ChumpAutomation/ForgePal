package com.chumpautomation.forgepal.theforge.sandbox

import android.util.Base64
import com.chumpautomation.forgepal.theforge.data.ForgeIsolatedStore
import com.chumpautomation.forgepal.theforge.data.ForgeProvider
import com.chumpautomation.forgepal.theforge.data.ForgeWorkspaceStorage
import com.chumpautomation.forgepal.theforge.network.AirGapBoundaryInterceptor
import com.chumpautomation.forgepal.theforge.orchestrator.CompilerDiagnosticParser
import com.chumpautomation.forgepal.theforge.orchestrator.LanHostValidator
import com.chumpautomation.forgepal.theforge.orchestrator.OrchestratorCompileResult
import com.chumpautomation.forgepal.theforge.orchestrator.SigningMode
import com.example.core.security.ApiCredentialStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class SandboxHealthInfo(
    val status: String,
    val androidSdkVersion: Int? = null,
    val cacheWarmed: Boolean = false,
)

class ByoSandboxClient(
    private val gateStore: ForgeIsolatedStore,
    private val sandboxStore: ByoSandboxStore,
    private val storage: ForgeWorkspaceStorage,
    private val httpClient: OkHttpClient = defaultHttpClient(),
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun checkHealth(
        serverUrl: String,
        apiToken: String,
        allowHttpOnLan: Boolean,
    ): Result<SandboxHealthInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val validated = ByoSandboxStore.validateSandboxUrl(serverUrl, allowHttpOnLan)
                ?: throw IllegalArgumentException("Invalid sandbox URL or insecure HTTP for public host.")
            val isLan = ApiCredentialStore.isLocalOrLanUrl(validated) ||
                LanHostValidator.validateLanBaseUrl(validated) != null
            if (!isLan && !isCloudAllowed()) {
                throw IOException(AirGapBoundaryInterceptor.AIR_GAP_BLOCKED_MESSAGE)
            }
            val req = Request.Builder()
                .url("$validated/health")
                .header("Authorization", "Bearer ${apiToken.trim()}")
                .build()
            httpClient.newCall(req).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                if (!res.isSuccessful) throw IOException("Health check HTTP ${res.code}: ${raw.take(200)}")
                val obj = json.parseToJsonElement(raw).jsonObject
                SandboxHealthInfo(
                    status = obj["status"]?.jsonPrimitive?.content ?: "ok",
                    androidSdkVersion = obj["androidSdkVersion"]?.jsonPrimitive?.intOrNull,
                    cacheWarmed = obj["cacheWarmed"]?.jsonPrimitive?.booleanOrNull ?: false,
                )
            }
        }
    }

    suspend fun runRemoteBuild(
        workspaceId: String,
        signingMode: SigningMode,
        outputDir: File,
        onProgress: (Int, String) -> Unit,
        onLogLine: (String, Boolean) -> Unit,
    ): OrchestratorCompileResult = withContext(Dispatchers.IO) {
        val cfg = sandboxStore.config.value
        if (!cfg.isConfigured) {
            return@withContext OrchestratorCompileResult(
                success = false,
                exitCode = -1,
                rawLog = "BYO Remote Cloud Sandbox is not configured. Open BYO Sandbox Setup to enter your Server URL and API Token.",
            )
        }
        val base = ByoSandboxStore.validateSandboxUrl(cfg.serverUrl, cfg.allowHttpOnLan)
            ?: return@withContext OrchestratorCompileResult(
                success = false,
                exitCode = -1,
                rawLog = "Invalid BYO sandbox URL or insecure cleartext HTTP on public host.",
            )
        val isLan = ApiCredentialStore.isLocalOrLanUrl(base) ||
            LanHostValidator.validateLanBaseUrl(base) != null
        if (!isLan && !isCloudAllowed()) {
            return@withContext OrchestratorCompileResult(
                success = false,
                exitCode = -1,
                rawLog = "${AirGapBoundaryInterceptor.AIR_GAP_BLOCKED_MESSAGE}: Enable Hybrid Mode with a cloud provider before calling a remote sandbox.",
            )
        }

        val logBuffer = StringBuilder()
        fun emit(line: String, isErr: Boolean = false) {
            logBuffer.appendLine(line)
            onLogLine(line, isErr)
        }

        try {
            val treeDir = storage.getTreeDirectory(workspaceId)
            onProgress(5, "Syncing workspace to sandbox...")
            val syncPayload = buildSyncPayload(treeDir)
            val syncReq = Request.Builder()
                .url("$base/api/v1/projects/$workspaceId/sync")
                .header("Authorization", "Bearer ${cfg.apiToken}")
                .post(syncPayload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            httpClient.newCall(syncReq).execute().use { res ->
                if (!res.isSuccessful) {
                    val err = "Sync failed HTTP ${res.code}: ${res.body?.string().orEmpty().take(300)}"
                    emit(err, true)
                    return@withContext OrchestratorCompileResult(false, res.code, logBuffer.toString())
                }
            }

            val buildBody = buildJsonObject {
                put("buildType", if (signingMode == SigningMode.RELEASE_USER_KEYSTORE) "RELEASE" else "DEBUG")
            }.toString()
            val buildReq = Request.Builder()
                .url("$base/api/v1/projects/$workspaceId/builds")
                .header("Authorization", "Bearer ${cfg.apiToken}")
                .post(buildBody.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            val buildId = httpClient.newCall(buildReq).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    val err = "Start build failed HTTP ${res.code}: ${raw.take(300)}"
                    emit(err, true)
                    return@withContext OrchestratorCompileResult(false, res.code, logBuffer.toString())
                }
                json.parseToJsonElement(raw).jsonObject["buildId"]?.jsonPrimitive?.content
                    ?: throw IOException("Sandbox did not return buildId.")
            }

            // Stream SSE events with automatic replay deduplication
            val seenSeq = mutableSetOf<Int>()
            var lastEventId: String? = null
            var completed = false
            var succeeded = false
            var reconnects = 0

            while (!completed && reconnects <= 3) {
                val evReq = Request.Builder()
                    .url("$base/api/v1/builds/$buildId/events")
                    .header("Authorization", "Bearer ${cfg.apiToken}")
                    .header("Accept", "text/event-stream")
                    .apply {
                        if (!lastEventId.isNullOrBlank()) {
                            header("Last-Event-ID", lastEventId)
                        }
                    }
                    .build()
                try {
                    httpClient.newCall(evReq).execute().use { res ->
                        if (!res.isSuccessful) throw IOException("SSE HTTP ${res.code}")
                        val bodyStream = res.body?.byteStream() ?: throw IOException("Empty SSE stream")
                        BufferedReader(InputStreamReader(bodyStream, Charsets.UTF_8)).use { reader ->
                            var curId: String? = null
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.startsWith("id:")) {
                                    curId = line.removePrefix("id:").trim()
                                    lastEventId = curId
                                } else if (line.startsWith("data:")) {
                                    val data = line.removePrefix("data:").trim()
                                    if (data.isEmpty()) continue
                                    val obj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: continue
                                    val seq = obj["seq"]?.jsonPrimitive?.intOrNull
                                    if (seq != null && !seenSeq.add(seq)) {
                                        continue
                                    }
                                    val pct = obj["progressPercent"]?.jsonPrimitive?.intOrNull ?: 0
                                    val msg = obj["message"]?.jsonPrimitive?.content.orEmpty()
                                    if (msg.isNotBlank()) {
                                        onProgress(pct, msg)
                                        emit(msg, false)
                                    }
                                    if (obj["done"]?.jsonPrimitive?.booleanOrNull == true) {
                                        completed = true
                                        succeeded = obj["success"]?.jsonPrimitive?.booleanOrNull ?: false
                                        break
                                    }
                                }
                            }
                        }
                    }
                    if (!completed) reconnects++
                } catch (ioe: IOException) {
                    reconnects++
                    if (reconnects > 3) {
                        emit("SSE connection lost after retries: ${ioe.message}", true)
                    }
                }
            }

            if (!succeeded) {
                val diags = CompilerDiagnosticParser.parse(logBuffer.toString(), treeDir)
                return@withContext OrchestratorCompileResult(false, 1, logBuffer.toString(), null, diags)
            }

            // Stream artifact with HTTP Range resume support
            if (!outputDir.exists()) outputDir.mkdirs()
            val safeBuildId = buildId.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "build" }
            val targetApk = File(outputDir, "$safeBuildId.apk")
            downloadArtifactResumable("$base/api/v1/builds/$buildId/artifact", cfg.apiToken, targetApk)
            onProgress(100, "Artifact downloaded.")
            OrchestratorCompileResult(
                success = true,
                exitCode = 0,
                rawLog = logBuffer.toString(),
                outputApkPath = targetApk.absolutePath,
            )
        } catch (t: Throwable) {
            emit("BYO sandbox error: ${t.message ?: t.javaClass.simpleName}", true)
            OrchestratorCompileResult(
                success = false,
                exitCode = -1,
                rawLog = logBuffer.toString(),
                diagnostics = CompilerDiagnosticParser.parse(logBuffer.toString()),
            )
        }
    }

    private fun downloadArtifactResumable(url: String, apiToken: String, target: File) {
        val partFile = File(target.parentFile, "${target.name}.part")
        var lastError: IOException? = null
        for (attempt in 1..3) {
            val existing = if (partFile.exists()) partFile.length().coerceAtLeast(0L) else 0L
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $apiToken")
                .apply {
                    if (existing > 0L) header("Range", "bytes=$existing-")
                }
                .build()
            try {
                httpClient.newCall(req).execute().use { res ->
                    if (!res.isSuccessful && res.code != 206) {
                        throw IOException("Artifact download HTTP ${res.code}")
                    }
                    val append = res.code == 206 && existing > 0L
                    val input = res.body?.byteStream() ?: throw IOException("Empty artifact body")
                    FileOutputStream(partFile, append).use { out ->
                        input.copyTo(out)
                    }
                }
                lastError = null
                break
            } catch (ioe: IOException) {
                lastError = ioe
                if (attempt == 3) throw ioe
            }
        }
        if (lastError != null) throw lastError
        if (target.exists()) target.delete()
        if (!partFile.renameTo(target)) {
            partFile.copyTo(target, overwrite = true)
            partFile.delete()
        }
    }

    private fun buildSyncPayload(treeDir: File): String = buildJsonObject {
        putJsonArray("files") {
            if (treeDir.exists()) {
                treeDir.walkTopDown()
                    .filter { it.isFile }
                    .forEach { file ->
                        val rel = file.relativeTo(treeDir).invariantSeparatorsPath
                        val bytes = file.readBytes()
                        val sha = sha256Hex(bytes)
                        val isBinary = isBinaryFile(rel, bytes)
                        addJsonObject {
                            put("path", rel)
                            put("sha256", sha)
                            if (isBinary) {
                                put("encoding", "base64")
                                put("content", Base64.encodeToString(bytes, Base64.NO_WRAP))
                            } else {
                                put("encoding", "utf-8")
                                put("content", String(bytes, Charsets.UTF_8))
                            }
                        }
                    }
            }
        }
    }.toString()

    private fun isBinaryFile(relPath: String, bytes: ByteArray): Boolean {
        val ext = relPath.substringAfterLast('.', "").lowercase()
        if (ext in BINARY_EXTENSIONS) return true
        return bytes.take(512).any { it == 0.toByte() }
    }

    private fun isCloudAllowed(): Boolean {
        val gate = gateStore.gateState.value
        return gate.isHybridActive && gate.activeProvider != ForgeProvider.LOCAL_ONLY
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val BINARY_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif", "ttf", "otf", "jar", "keystore", "jks", "p12")

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(20L, TimeUnit.SECONDS)
            .readTimeout(120L, TimeUnit.SECONDS)
            .writeTimeout(60L, TimeUnit.SECONDS)
            .build()
    }
}
