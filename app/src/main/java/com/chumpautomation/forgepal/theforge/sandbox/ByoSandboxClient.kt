package com.chumpautomation.forgepal.theforge.sandbox

import android.util.Base64
import com.chumpautomation.forgepal.theforge.compiler.CompilerToolchainManager
import com.chumpautomation.forgepal.theforge.data.ForgeIsolatedStore
import com.chumpautomation.forgepal.theforge.data.ForgeProvider
import com.chumpautomation.forgepal.theforge.data.ForgeWorkspaceStorage
import com.chumpautomation.forgepal.theforge.network.AirGapBoundaryInterceptor
import com.chumpautomation.forgepal.theforge.orchestrator.CompilerDiagnosticParser
import com.chumpautomation.forgepal.theforge.orchestrator.LanHostValidator
import com.chumpautomation.forgepal.theforge.orchestrator.OrchestratorCompileResult
import com.chumpautomation.forgepal.theforge.orchestrator.SigningMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.UnknownHostException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class SandboxHealthInfo(
    val status: String,
    val androidSdkVersion: Int? = null,
    val cacheWarmed: Boolean = false,
)

private object SandboxRequestContext {
    val scheme = ThreadLocal<String?>()
}

/**
 * Prevents DNS-rebinding TOCTOU attacks by enforcing cleartext LAN-only checks and
 * Air-Gap boundaries on the exact same resolved InetAddress list passed to OkHttp's socket connect.
 */
class LanCleartextGuardInterceptor(
    private val dnsResolver: (String) -> List<InetAddress> = { host -> InetAddress.getAllByName(host).toList() },
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val scheme = req.url.scheme.lowercase()
        if (scheme == "http") {
            val formattedHost = if (':' in req.url.host) "[${req.url.host}]" else req.url.host
            val base = "http://$formattedHost:${req.url.port}"
            if (LanHostValidator.validateLanBaseUrl(base, dnsResolver) == null) {
                throw IOException("Blocked cleartext HTTP request to non-LAN host: ${req.url.host}")
            }
        }
        val prev = SandboxRequestContext.scheme.get()
        SandboxRequestContext.scheme.set(scheme)
        return try {
            chain.proceed(req)
        } finally {
            SandboxRequestContext.scheme.set(prev)
        }
    }
}

class ByoSandboxClient(
    private val gateStore: ForgeIsolatedStore,
    private val sandboxStore: ByoSandboxStore,
    private val storage: ForgeWorkspaceStorage,
    private val toolchainManager: CompilerToolchainManager? = null,
    private val stagingRootDir: File? = null,
    private val maxBootstrapUploadAttempts: Int = 3,
    private val dnsResolver: (String) -> List<InetAddress> = { host -> InetAddress.getAllByName(host).toList() },
    httpClient: OkHttpClient? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val resolvedHttpClient: OkHttpClient = httpClient ?: defaultHttpClient(
        dnsResolver = dnsResolver,
        cloudAllowedProvider = { isCloudAllowed() },
    )

    private val _bootstrapState = MutableStateFlow<SandboxBootstrapState>(SandboxBootstrapState.Idle)
    val bootstrapState: StateFlow<SandboxBootstrapState> = _bootstrapState.asStateFlow()

    private suspend inline fun <T> executeCancellable(
        request: Request,
        crossinline block: (Response) -> T,
    ): T {
        val call = resolvedHttpClient.newCall(request)
        val job = currentCoroutineContext()[Job]
        val cancelHandle = job?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                call.cancel()
            }
        }
        return try {
            call.execute().use(block)
        } catch (ioe: IOException) {
            if (job?.isActive == false) {
                throw CancellationException("Sandbox HTTP call cancelled.", ioe)
            }
            throw ioe
        } finally {
            cancelHandle?.dispose()
        }
    }

    suspend fun checkHealth(
        serverUrl: String,
        apiToken: String,
        allowHttpOnLan: Boolean,
    ): Result<SandboxHealthInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val validated = ByoSandboxStore.validateSandboxUrl(serverUrl, allowHttpOnLan, dnsResolver)
                ?: throw IllegalArgumentException("Invalid sandbox URL or insecure HTTP for non-LAN host.")
            val isLan = LanHostValidator.validateLanBaseUrl(validated, dnsResolver) != null
            if (!isLan && !isCloudAllowed()) {
                throw IOException(AirGapBoundaryInterceptor.AIR_GAP_BLOCKED_MESSAGE)
            }
            val req = Request.Builder()
                .url("$validated/health")
                .header("Authorization", "Bearer ${apiToken.trim()}")
                .build()
            executeCancellable(req) { res ->
                val raw = res.body?.string().orEmpty()
                if (!res.isSuccessful) throw IOException("Health check HTTP ${res.code}: ${raw.take(200)}")
                val obj = json.parseToJsonElement(raw).jsonObject
                SandboxHealthInfo(
                    status = obj["status"]?.jsonPrimitive?.content ?: "ok",
                    androidSdkVersion = obj["androidSdkVersion"]?.jsonPrimitive?.intOrNull,
                    cacheWarmed = obj["cacheWarmed"]?.jsonPrimitive?.booleanOrNull ?: false,
                )
            }
        }.onFailure { if (it is CancellationException) throw it }
    }

    /**
     * Post-auth idempotent toolchain bootstrap flow (`POST /v1/sandbox/bootstrap`).
     * Uploads a hash-verified compiler/signer manifest + available local artifacts while enforcing
     * `EPHEMERAL_DEBUG_ONLY` signing (never transmitting release keystores) and rolling back cleanly
     * on any error or interruption so local on-device compilation remains intact.
     */
    suspend fun bootstrapToolchain(
        serverUrl: String,
        apiToken: String,
        allowHttpOnLan: Boolean,
        onState: (SandboxBootstrapState) -> Unit = {},
    ): Result<SandboxBootstrapState.Synced> = withContext(Dispatchers.IO) {
        fun emitState(state: SandboxBootstrapState) {
            _bootstrapState.value = state
            onState(state)
        }

        val cleanToken = apiToken.trim()
        if (cleanToken.isEmpty()) {
            val msg = "API token is required before syncing toolchain."
            emitState(SandboxBootstrapState.Failed(msg, rolledBack = true, localFallbackIntact = true))
            return@withContext Result.failure(IllegalArgumentException(msg))
        }

        val base = ByoSandboxStore.validateSandboxUrl(serverUrl, allowHttpOnLan, dnsResolver)
            ?: run {
                val msg = if (allowHttpOnLan) {
                    "Invalid sandbox URL or insecure cleartext HTTP for non-LAN host."
                } else {
                    "HTTPS required for public sandbox URL (enable 'Allow HTTP on LAN' for RFC1918/loopback)."
                }
                emitState(SandboxBootstrapState.Failed(msg, rolledBack = true, localFallbackIntact = true))
                return@withContext Result.failure(IllegalArgumentException(msg))
            }

        val isLan = LanHostValidator.validateLanBaseUrl(base, dnsResolver) != null
        if (!isLan && !isCloudAllowed()) {
            val msg = "${AirGapBoundaryInterceptor.AIR_GAP_BLOCKED_MESSAGE}: Enable Hybrid Mode with a cloud provider before syncing to a public remote sandbox. Local compiler stays active."
            emitState(SandboxBootstrapState.Failed(msg, rolledBack = true, localFallbackIntact = true))
            return@withContext Result.failure(IOException(msg))
        }

        var stagedBundle: StagedBootstrapBundle? = null
        val previousSync = sandboxStore.config.value.syncMetadata
        val syncStartedAtMs = System.currentTimeMillis()

        try {
            emitState(SandboxBootstrapState.Packaging)
            val stagingDir = stagingRootDir ?: File(System.getProperty("java.io.tmpdir"), "forgepal_sandbox_bootstrap")
            val bundle = SandboxBundlePackager.stageBundle(
                stagingDir = stagingDir,
                toolchainManager = toolchainManager,
            )
            stagedBundle = bundle
            val idempotencyKey = "${bundle.bundleVersion}:${bundle.bundleSha256}"

            // Phase 1: Idempotent version + hash check
            emitState(SandboxBootstrapState.CheckingVersion)
            val checkBody = buildJsonObject {
                put("phase", "check")
                put("compilerVersion", bundle.compilerVersion)
                put("signerVersion", bundle.signerVersion)
                put("bundleVersion", bundle.bundleVersion)
                put("bundleSha256", bundle.bundleSha256)
                put("sizeBytes", bundle.sizeBytes)
                put("includedArtifactCount", bundle.includedArtifactCount)
                put("signingPolicy", bundle.signingPolicy.wireValue)
                put("allowPersistentReleaseKeys", false)
            }.toString()

            val checkReq = Request.Builder()
                .url("$base$BOOTSTRAP_PATH")
                .header("Authorization", "Bearer $cleanToken")
                .header("Idempotency-Key", idempotencyKey)
                .header("X-ForgePal-Bootstrap-Phase", "check")
                .header("X-ForgePal-Compiler-Version", bundle.compilerVersion)
                .header("X-ForgePal-Signer-Version", bundle.signerVersion)
                .header("X-ForgePal-Bundle-Version", bundle.bundleVersion)
                .header("X-ForgePal-Bundle-Sha256", bundle.bundleSha256)
                .header("X-ForgePal-Signing-Policy", bundle.signingPolicy.wireValue)
                .post(checkBody.toRequestBody(JSON_MEDIA_TYPE))
                .build()

            var serverNeedsUpload = false
            executeCancellable(checkReq) { res ->
                val raw = res.body?.string().orEmpty()
                if (res.code == 400 || res.code == 401 || res.code == 403 || res.code == 404 || res.code == 405) {
                    throw IOException("Bootstrap check rejected (HTTP ${res.code}): ${raw.take(240)}")
                }
                if (!res.isSuccessful && res.code != 409) {
                    throw IOException("Bootstrap check failed (HTTP ${res.code}): ${raw.take(240)}")
                }
                if (raw.isBlank()) {
                    throw IOException("Bootstrap check returned empty response (HTTP ${res.code}).")
                }
                val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                    ?: throw IOException("Bootstrap check returned invalid JSON (HTTP ${res.code}).")
                val policy = obj["signingPolicy"]?.jsonPrimitive?.content?.trim().orEmpty()
                if (policy.isEmpty() || policy != RemoteSigningPolicy.EPHEMERAL_DEBUG_ONLY.wireValue) {
                    throw SecurityException(
                        "Remote sandbox returned invalid signingPolicy '${policy.ifBlank { "missing" }}'; only EPHEMERAL_DEBUG_ONLY is allowed.",
                    )
                }
                val status = obj["status"]?.jsonPrimitive?.content.orEmpty().lowercase()
                val alreadySynced = res.isSuccessful && (
                    status == "up_to_date" || obj["synced"]?.jsonPrimitive?.booleanOrNull == true
                    )
                if (alreadySynced) {
                    val verified = verifyBootstrapResponse(obj, bundle, skippedUpload = true)
                    persistSyncIfMatching(base, verified)
                    emitState(verified)
                    return@executeCancellable verified
                }
                if (res.code == 409 || status == "upload_required" || status == "missing" || status == "stale") {
                    serverNeedsUpload = true
                    null
                } else {
                    throw IOException("Bootstrap check returned unrecognized status '${status.ifBlank { "none" }}'.")
                }
            }?.let { return@withContext Result.success(it) }

            if (!serverNeedsUpload) {
                throw IOException("Bootstrap check returned unexpected state.")
            }

            // Phase 2: Hash-verified bundle upload with bounded retries
            val parentJob = currentCoroutineContext()[Job]
            val maxAttempts = maxBootstrapUploadAttempts.coerceAtLeast(1)
            var lastError: Exception? = null

            for (attempt in 1..maxAttempts) {
                if (parentJob?.isActive == false) {
                    throw CancellationException("Bootstrap upload cancelled.")
                }
                emitState(
                    SandboxBootstrapState.Uploading(
                        bytesSent = 0L,
                        totalBytes = bundle.sizeBytes,
                        attempt = attempt,
                        maxAttempts = maxAttempts,
                        message = if (attempt == 1) {
                            "Uploading compiler/signer bundle (${bundle.bundleVersion})..."
                        } else {
                            "Retrying bundle upload ($attempt/$maxAttempts)..."
                        },
                    ),
                )

                val uploadBody = ProgressFileRequestBody(
                    file = bundle.bundleFile,
                    mediaType = ZIP_MEDIA_TYPE,
                    parentJob = parentJob,
                ) { sent, total ->
                    emitState(
                        SandboxBootstrapState.Uploading(
                            bytesSent = sent,
                            totalBytes = total,
                            attempt = attempt,
                            maxAttempts = maxAttempts,
                            message = if (attempt == 1) {
                                "Uploading compiler/signer bundle..."
                            } else {
                                "Retrying bundle upload ($attempt/$maxAttempts)..."
                            },
                        ),
                    )
                }

                val uploadReq = Request.Builder()
                    .url("$base$BOOTSTRAP_PATH")
                    .header("Authorization", "Bearer $cleanToken")
                    .header("Idempotency-Key", idempotencyKey)
                    .header("X-ForgePal-Bootstrap-Phase", "upload")
                    .header("X-ForgePal-Compiler-Version", bundle.compilerVersion)
                    .header("X-ForgePal-Signer-Version", bundle.signerVersion)
                    .header("X-ForgePal-Bundle-Version", bundle.bundleVersion)
                    .header("X-ForgePal-Bundle-Sha256", bundle.bundleSha256)
                    .header("X-ForgePal-Signing-Policy", bundle.signingPolicy.wireValue)
                    .post(uploadBody)
                    .build()

                try {
                    val result = executeCancellable(uploadReq) { res ->
                        val raw = res.body?.string().orEmpty()
                        if (res.code == 422 || raw.contains("hash_mismatch", ignoreCase = true)) {
                            throw IllegalStateException(
                                "Bundle SHA-256 mismatch reported by server (HTTP ${res.code}). Upload rolled back.",
                            )
                        }
                        if (res.code == 400 || res.code == 401 || res.code == 403 || res.code == 404 || res.code == 405) {
                            throw IllegalStateException(
                                "Bootstrap upload rejected (HTTP ${res.code}): ${raw.take(240)}",
                            )
                        }
                        if (res.code == 408 || res.code == 429 || res.code >= 500) {
                            throw IOException("Transient server error HTTP ${res.code}: ${raw.take(200)}")
                        }
                        if (!res.isSuccessful) {
                            throw IllegalStateException("Bootstrap upload failed HTTP ${res.code}: ${raw.take(240)}")
                        }

                        emitState(SandboxBootstrapState.Verifying)
                        val obj = json.parseToJsonElement(raw).jsonObject
                        val verified = verifyBootstrapResponse(obj, bundle, skippedUpload = false)
                        persistSyncIfMatching(base, verified)
                        emitState(verified)
                        verified
                    }
                    return@withContext Result.success(result)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (ioe: IOException) {
                    if (parentJob?.isActive == false) {
                        throw CancellationException("Bootstrap upload cancelled.", ioe)
                    }
                    lastError = ioe
                    if (attempt < maxAttempts) {
                        delay(150L * attempt)
                    }
                }
            }

            throw lastError ?: IOException("Bootstrap upload failed after $maxAttempts attempts.")
        } catch (ce: CancellationException) {
            restoreSyncMetadataIfUnchanged(previousSync, base, syncStartedAtMs)
            emitState(
                SandboxBootstrapState.Failed(
                    message = "Toolchain sync cancelled. Rolled back cleanly; local compiler intact.",
                    rolledBack = true,
                    localFallbackIntact = true,
                ),
            )
            throw ce
        } catch (t: Throwable) {
            restoreSyncMetadataIfUnchanged(previousSync, base, syncStartedAtMs)
            val msg = t.message ?: t.javaClass.simpleName
            emitState(
                SandboxBootstrapState.Failed(
                    message = "$msg Local compiler fallback remains intact.",
                    rolledBack = true,
                    localFallbackIntact = true,
                ),
            )
            return@withContext Result.failure(t)
        } finally {
            stagedBundle?.bundleFile?.let { file ->
                if (file.exists()) {
                    file.delete()
                }
            }
        }
    }

    private fun verifyBootstrapResponse(
        obj: kotlinx.serialization.json.JsonObject,
        bundle: StagedBootstrapBundle,
        skippedUpload: Boolean,
    ): SandboxBootstrapState.Synced {
        val policy = obj["signingPolicy"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (policy != RemoteSigningPolicy.EPHEMERAL_DEBUG_ONLY.wireValue) {
            throw SecurityException(
                "Remote sandbox returned forbidden signingPolicy '${policy.ifBlank { "missing" }}'; only EPHEMERAL_DEBUG_ONLY is permitted.",
            )
        }
        val remoteSha = obj["bundleSha256"]?.jsonPrimitive?.content?.trim()?.lowercase().orEmpty()
        if (remoteSha.isEmpty() || !remoteSha.equals(bundle.bundleSha256, ignoreCase = true)) {
            throw IllegalStateException(
                "Bundle SHA-256 mismatch: expected ${bundle.bundleSha256.take(12)}, server echoed '${remoteSha.take(12).ifBlank { "empty" }}'.",
            )
        }
        val remoteCompiler = obj["compilerVersion"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (remoteCompiler.isEmpty() || remoteCompiler != bundle.compilerVersion) {
            throw IllegalStateException(
                "Compiler version mismatch: expected ${bundle.compilerVersion}, server reported '${remoteCompiler.ifBlank { "missing" }}'.",
            )
        }
        val remoteSigner = obj["signerVersion"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (remoteSigner.isEmpty() || remoteSigner != bundle.signerVersion) {
            throw IllegalStateException(
                "Signer version mismatch: expected ${bundle.signerVersion}, server reported '${remoteSigner.ifBlank { "missing" }}'.",
            )
        }
        val remoteBundleVersion = obj["bundleVersion"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (remoteBundleVersion.isEmpty() || remoteBundleVersion != bundle.bundleVersion) {
            throw IllegalStateException(
                "Bundle version mismatch: expected ${bundle.bundleVersion}, server reported '${remoteBundleVersion.ifBlank { "missing" }}'.",
            )
        }
        return SandboxBootstrapState.Synced(
            compilerVersion = remoteCompiler,
            signerVersion = remoteSigner,
            bundleVersion = remoteBundleVersion,
            bundleSha256 = bundle.bundleSha256,
            signingPolicy = RemoteSigningPolicy.EPHEMERAL_DEBUG_ONLY.wireValue,
            skippedUpload = skippedUpload,
            serverMessage = obj["message"]?.jsonPrimitive?.content.orEmpty(),
        )
    }

    private fun persistSyncIfMatching(serverUrl: String, synced: SandboxBootstrapState.Synced) {
        val currentUrl = sandboxStore.config.value.serverUrl.trim().trimEnd('/')
        if (currentUrl.equals(serverUrl.trim().trimEnd('/'), ignoreCase = true)) {
            sandboxStore.saveSyncMetadata(
                SandboxSyncMetadata(
                    syncedServerUrl = serverUrl.trim().trimEnd('/'),
                    compilerVersion = synced.compilerVersion,
                    signerVersion = synced.signerVersion,
                    bundleVersion = synced.bundleVersion,
                    bundleSha256 = synced.bundleSha256,
                    signingPolicy = synced.signingPolicy,
                    syncedAtEpochMs = System.currentTimeMillis(),
                ),
            )
        }
    }

    private fun restoreSyncMetadataIfUnchanged(
        previous: SandboxSyncMetadata,
        serverUrl: String,
        startedAtMs: Long,
    ) {
        val cfg = sandboxStore.config.value
        val sameServer = cfg.serverUrl.trim().trimEnd('/').equals(serverUrl.trim().trimEnd('/'), ignoreCase = true)
        if (sameServer && cfg.syncMetadata != previous && cfg.syncMetadata.syncedAtEpochMs <= startedAtMs) {
            sandboxStore.saveSyncMetadata(previous)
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
        val base = ByoSandboxStore.validateSandboxUrl(cfg.serverUrl, cfg.allowHttpOnLan, dnsResolver)
            ?: return@withContext OrchestratorCompileResult(
                success = false,
                exitCode = -1,
                rawLog = "Invalid BYO sandbox URL or insecure cleartext HTTP on non-LAN host.",
            )
        val isLan = LanHostValidator.validateLanBaseUrl(base, dnsResolver) != null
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
            executeCancellable(syncReq) { res ->
                if (!res.isSuccessful) {
                    val err = "Sync failed HTTP ${res.code}: ${res.body?.string().orEmpty().take(300)}"
                    emit(err, true)
                    return@executeCancellable OrchestratorCompileResult(false, res.code, logBuffer.toString())
                }
                null
            }?.let { return@withContext it }

            if (signingMode == SigningMode.RELEASE_USER_KEYSTORE) {
                emit("Policy note: release signing keys remain strictly on-device; remote worker builds use EPHEMERAL_DEBUG_ONLY signing.", false)
            }
            val buildBody = buildJsonObject {
                put("buildType", "DEBUG")
                put("signingPolicy", RemoteSigningPolicy.EPHEMERAL_DEBUG_ONLY.wireValue)
            }.toString()
            val buildReq = Request.Builder()
                .url("$base/api/v1/projects/$workspaceId/builds")
                .header("Authorization", "Bearer ${cfg.apiToken}")
                .post(buildBody.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            val buildId = executeCancellable(buildReq) { res ->
                val raw = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    val err = "Start build failed HTTP ${res.code}: ${raw.take(300)}"
                    emit(err, true)
                    return@executeCancellable ""
                }
                json.parseToJsonElement(raw).jsonObject["buildId"]?.jsonPrimitive?.content
                    ?: throw IOException("Sandbox did not return buildId.")
            }
            if (buildId.isEmpty()) {
                return@withContext OrchestratorCompileResult(false, 1, logBuffer.toString())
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
                    executeCancellable(evReq) { res ->
                        if (!res.isSuccessful) throw IOException("SSE HTTP ${res.code}")
                        val bodyStream = res.body?.byteStream() ?: throw IOException("Empty SSE stream")
                        BufferedReader(InputStreamReader(bodyStream, Charsets.UTF_8)).use { reader ->
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.startsWith("id:")) {
                                    lastEventId = line.removePrefix("id:").trim()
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
                } catch (ce: CancellationException) {
                    throw ce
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
        } catch (ce: CancellationException) {
            throw ce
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

    private suspend fun downloadArtifactResumable(url: String, apiToken: String, target: File) {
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
                executeCancellable(req) { res ->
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
            } catch (ce: CancellationException) {
                throw ce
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

    internal fun buildSyncPayload(treeDir: File): String = buildJsonObject {
        putJsonArray("files") {
            if (treeDir.exists()) {
                val canonicalTree = treeDir.canonicalFile
                treeDir.walkTopDown()
                    .onEnter { dir ->
                        if (dir == treeDir) return@onEnter true
                        if (Files.isSymbolicLink(dir.toPath())) return@onEnter false
                        val relDir = dir.relativeTo(treeDir).invariantSeparatorsPath
                        !SandboxBundlePackager.isExcludedWorkspacePath(relDir)
                    }
                    .filter { it.isFile }
                    .forEach { file ->
                        if (Files.isSymbolicLink(file.toPath())) {
                            return@forEach
                        }
                        val canonicalFile = runCatching { file.canonicalFile }.getOrNull() ?: return@forEach
                        if (!canonicalFile.path.startsWith(canonicalTree.path + File.separator)) {
                            return@forEach
                        }
                        val rel = file.relativeTo(treeDir).invariantSeparatorsPath
                        if (SandboxBundlePackager.isExcludedWorkspacePath(rel)) {
                            return@forEach
                        }
                        val bytes = canonicalFile.readBytes()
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

    private class ProgressFileRequestBody(
        private val file: File,
        private val mediaType: MediaType,
        private val parentJob: Job?,
        private val onProgress: (Long, Long) -> Unit,
    ) : RequestBody() {
        override fun contentType(): MediaType = mediaType
        override fun contentLength(): Long = file.length()
        override fun writeTo(sink: BufferedSink) {
            val total = file.length()
            val buffer = ByteArray(32 * 1024)
            var sent = 0L
            FileInputStream(file).use { input ->
                while (true) {
                    if (parentJob?.isActive == false) {
                        throw IOException("Upload cancelled.")
                    }
                    val read = input.read(buffer)
                    if (read <= 0) break
                    sink.write(buffer, 0, read)
                    sent += read
                    onProgress(sent, total)
                }
            }
        }
    }

    companion object {
        const val BOOTSTRAP_PATH = "/v1/sandbox/bootstrap"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val ZIP_MEDIA_TYPE = "application/zip".toMediaType()
        private val BINARY_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif", "ttf", "otf", "jar")

        fun defaultHttpClient(
            dnsResolver: (String) -> List<InetAddress> = { host -> InetAddress.getAllByName(host).toList() },
            cloudAllowedProvider: () -> Boolean = { true },
        ): OkHttpClient = OkHttpClient.Builder()
            .addInterceptor(LanCleartextGuardInterceptor(dnsResolver))
            .dns(
                object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        val addresses = dnsResolver(hostname)
                        if (addresses.isEmpty()) {
                            throw UnknownHostException("No addresses resolved for $hostname")
                        }
                        val allLan = addresses.all(LanHostValidator::isAllowedLanAddress)
                        val scheme = SandboxRequestContext.scheme.get()
                        if (scheme == "http" && !allLan) {
                            throw UnknownHostException("Blocked cleartext DNS resolution to non-LAN address for $hostname")
                        }
                        if (!allLan && !cloudAllowedProvider()) {
                            throw UnknownHostException("AIR_GAP_BLOCKED: DNS resolution to public address blocked for $hostname")
                        }
                        return addresses
                    }
                },
            )
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(20L, TimeUnit.SECONDS)
            .readTimeout(120L, TimeUnit.SECONDS)
            .writeTimeout(60L, TimeUnit.SECONDS)
            .build()
    }
}
