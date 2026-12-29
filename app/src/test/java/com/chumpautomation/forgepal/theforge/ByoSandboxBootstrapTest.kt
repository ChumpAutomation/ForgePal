package com.chumpautomation.forgepal.theforge

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.chumpautomation.forgepal.theforge.data.ForgeIsolatedStore
import com.chumpautomation.forgepal.theforge.data.ForgeProvider
import com.chumpautomation.forgepal.theforge.data.ForgeWorkspaceStorage
import com.chumpautomation.forgepal.theforge.network.AirGapBoundaryInterceptor
import com.chumpautomation.forgepal.theforge.sandbox.ByoSandboxClient
import com.chumpautomation.forgepal.theforge.sandbox.ByoSandboxConfig
import com.chumpautomation.forgepal.theforge.sandbox.ByoSandboxSetupDialog
import com.chumpautomation.forgepal.theforge.sandbox.ByoSandboxStore
import com.chumpautomation.forgepal.theforge.sandbox.RemoteSigningPolicy
import com.chumpautomation.forgepal.theforge.sandbox.SandboxBootstrapState
import com.chumpautomation.forgepal.theforge.sandbox.SandboxBundlePackager
import com.chumpautomation.forgepal.theforge.sandbox.SandboxHealthInfo
import com.chumpautomation.forgepal.theforge.sandbox.SandboxSyncMetadata
import com.example.ui.theme.ForgePalTheme
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ByoSandboxBootstrapTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(ByoSandboxStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        context.getSharedPreferences(ForgeIsolatedStore.GATE_PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun bootstrapToolchain_uploadsOnceThenSkipsIdempotentlyAndPersistsVersionsAndSha256() = runTest {
        val checkCalls = AtomicInteger(0)
        val uploadCalls = AtomicInteger(0)
        var savedSha = ""
        var savedCompiler = ""
        var savedSigner = ""
        var savedPolicy = ""
        var firstIdemKey = ""
        var secondIdemKey = ""

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        server.createContext(ByoSandboxClient.BOOTSTRAP_PATH) { ex ->
            val phase = ex.requestHeaders.getFirst("X-ForgePal-Bootstrap-Phase").orEmpty()
            val policy = ex.requestHeaders.getFirst("X-ForgePal-Signing-Policy").orEmpty()
            val comp = ex.requestHeaders.getFirst("X-ForgePal-Compiler-Version").orEmpty()
            val signer = ex.requestHeaders.getFirst("X-ForgePal-Signer-Version").orEmpty()
            val shaHeader = ex.requestHeaders.getFirst("X-ForgePal-Bundle-Sha256").orEmpty()
            val idem = ex.requestHeaders.getFirst("Idempotency-Key").orEmpty()

            if (phase == "check") {
                val n = checkCalls.incrementAndGet()
                if (n == 1) firstIdemKey = idem else secondIdemKey = idem
                val body = if (savedSha.isNotEmpty() && savedSha == shaHeader) {
                    """{"status":"up_to_date","synced":true,"compilerVersion":"$savedCompiler","signerVersion":"$savedSigner","bundleVersion":"$savedCompiler+$savedSigner","bundleSha256":"$savedSha","signingPolicy":"$savedPolicy"}"""
                } else {
                    """{"status":"upload_required","signingPolicy":"EPHEMERAL_DEBUG_ONLY"}"""
                }.toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            } else {
                uploadCalls.incrementAndGet()
                val zipBytes = ex.requestBody.readBytes()
                val computedSha = sha256Hex(zipBytes)
                assertEquals(shaHeader, computedSha)
                savedSha = computedSha
                savedCompiler = comp
                savedSigner = signer
                savedPolicy = policy
                val body = """{"status":"synced","compilerVersion":"$comp","signerVersion":"$signer","bundleVersion":"$comp+$signer","bundleSha256":"$computedSha","signingPolicy":"$policy"}""".toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(201, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
        }
        server.start()

        val stagingDir = File(context.cacheDir, "bootstrap_stage_${System.currentTimeMillis()}")
        val wsRoot = File(context.cacheDir, "bootstrap_ws_${System.currentTimeMillis()}")
        try {
            val gateStore = ForgeIsolatedStore(context)
            gateStore.enableForge(acceptedVersion = 1, provider = ForgeProvider.LOCAL_ONLY)
            val sandboxStore = ByoSandboxStore(context)
            val url = "http://127.0.0.1:$port"
            sandboxStore.save(url, "tok-local", "Loopback Sandbox", allowHttpOnLan = true)

            val client = ByoSandboxClient(
                gateStore = gateStore,
                sandboxStore = sandboxStore,
                storage = ForgeWorkspaceStorage(wsRoot),
                stagingRootDir = stagingDir,
            )

            val first = client.bootstrapToolchain(url, "tok-local", allowHttpOnLan = true)
            assertTrue("First bootstrap failed: ${first.exceptionOrNull()}", first.isSuccess)
            val synced1 = first.getOrThrow()
            assertFalse(synced1.skippedUpload)
            assertEquals(1, uploadCalls.get())
            assertEquals(RemoteSigningPolicy.EPHEMERAL_DEBUG_ONLY.wireValue, synced1.signingPolicy)
            assertEquals(savedSha, sandboxStore.config.value.syncMetadata.bundleSha256)
            assertEquals(savedCompiler, sandboxStore.config.value.syncMetadata.compilerVersion)
            assertEquals(savedSigner, sandboxStore.config.value.syncMetadata.signerVersion)

            val second = client.bootstrapToolchain(url, "tok-local", allowHttpOnLan = true)
            assertTrue(second.isSuccess)
            val synced2 = second.getOrThrow()
            assertTrue("Second bootstrap must be idempotent and skip upload", synced2.skippedUpload)
            assertEquals(1, uploadCalls.get())
            assertEquals(firstIdemKey, secondIdemKey)

            // Verify no leftover .tmp bundle files
            val leftover = stagingDir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }
            assertTrue("Expected zero leftover temp bundles: $leftover", leftover.isEmpty())
        } finally {
            server.stop(0)
            stagingDir.deleteRecursively()
            wsRoot.deleteRecursively()
        }
    }

    @Test
    fun bootstrapToolchain_retriesTransientFailureAndRollsBackOnHashMismatch() = runTest {
        val uploadAttempts = AtomicInteger(0)
        val seenKeys = mutableListOf<String>()
        var mode = "retry_then_ok"

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        server.createContext(ByoSandboxClient.BOOTSTRAP_PATH) { ex ->
            val phase = ex.requestHeaders.getFirst("X-ForgePal-Bootstrap-Phase").orEmpty()
            val comp = ex.requestHeaders.getFirst("X-ForgePal-Compiler-Version").orEmpty()
            val signer = ex.requestHeaders.getFirst("X-ForgePal-Signer-Version").orEmpty()
            val bundleVer = ex.requestHeaders.getFirst("X-ForgePal-Bundle-Version").orEmpty()
            val shaHeader = ex.requestHeaders.getFirst("X-ForgePal-Bundle-Sha256").orEmpty()
            val idem = ex.requestHeaders.getFirst("Idempotency-Key").orEmpty()
            if (phase == "check") {
                val body = """{"status":"upload_required","signingPolicy":"EPHEMERAL_DEBUG_ONLY"}""".toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
                return@createContext
            }
            ex.requestBody.readBytes()
            val n = uploadAttempts.incrementAndGet()
            seenKeys += idem
            when (mode) {
                "retry_then_ok" -> {
                    if (n == 1) {
                        val body = """{"error":"temporary overload"}""".toByteArray()
                        ex.sendResponseHeaders(503, body.size.toLong())
                        ex.responseBody.use { it.write(body) }
                    } else {
                        val body = """{"status":"synced","compilerVersion":"$comp","signerVersion":"$signer","bundleVersion":"$bundleVer","bundleSha256":"$shaHeader","signingPolicy":"EPHEMERAL_DEBUG_ONLY"}""".toByteArray()
                        ex.responseHeaders.add("Content-Type", "application/json")
                        ex.sendResponseHeaders(200, body.size.toLong())
                        ex.responseBody.use { it.write(body) }
                    }
                }
                "hash_mismatch" -> {
                    val body = """{"status":"synced","compilerVersion":"$comp","signerVersion":"$signer","bundleVersion":"$bundleVer","bundleSha256":"0000000000000000000000000000000000000000000000000000000000000000","signingPolicy":"EPHEMERAL_DEBUG_ONLY"}""".toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                "forbidden_policy" -> {
                    val body = """{"status":"synced","compilerVersion":"$comp","signerVersion":"$signer","bundleVersion":"$bundleVer","bundleSha256":"$shaHeader","signingPolicy":"RELEASE_KEY_PERSISTENT"}""".toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
            }
        }
        server.start()

        val stagingDir = File(context.cacheDir, "bootstrap_retry_${System.currentTimeMillis()}")
        val wsRoot = File(context.cacheDir, "bootstrap_retry_ws_${System.currentTimeMillis()}")
        try {
            val gateStore = ForgeIsolatedStore(context)
            gateStore.enableForge(acceptedVersion = 1, provider = ForgeProvider.LOCAL_ONLY)
            val sandboxStore = ByoSandboxStore(context)
            val url = "http://127.0.0.1:$port"
            sandboxStore.save(url, "tok-local", "Retry Test", allowHttpOnLan = true)

            val client = ByoSandboxClient(
                gateStore = gateStore,
                sandboxStore = sandboxStore,
                storage = ForgeWorkspaceStorage(wsRoot),
                stagingRootDir = stagingDir,
                maxBootstrapUploadAttempts = 3,
            )

            // Transient 503 retries cleanly and succeeds on attempt 2 with same Idempotency-Key
            val ok = client.bootstrapToolchain(url, "tok-local", allowHttpOnLan = true)
            assertTrue(ok.isSuccess)
            assertEquals(2, uploadAttempts.get())
            assertEquals(seenKeys[0], seenKeys[1])
            val prevMeta = sandboxStore.config.value.syncMetadata
            assertTrue(prevMeta.isSynced)

            // Hash mismatch rolls back and preserves previous valid metadata
            mode = "hash_mismatch"
            val badHash = client.bootstrapToolchain(url, "tok-local", allowHttpOnLan = true)
            assertTrue(badHash.isFailure)
            assertTrue(client.bootstrapState.value is SandboxBootstrapState.Failed)
            assertTrue((client.bootstrapState.value as SandboxBootstrapState.Failed).rolledBack)
            assertTrue((client.bootstrapState.value as SandboxBootstrapState.Failed).localFallbackIntact)
            assertEquals(prevMeta, sandboxStore.config.value.syncMetadata)

            // Forbidden persistent release signing policy is rejected
            mode = "forbidden_policy"
            val badPolicy = client.bootstrapToolchain(url, "tok-local", allowHttpOnLan = true)
            assertTrue(badPolicy.isFailure)
            assertTrue(badPolicy.exceptionOrNull()?.message.orEmpty().contains("EPHEMERAL_DEBUG_ONLY"))

            assertTrue(stagingDir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
        } finally {
            server.stop(0)
            stagingDir.deleteRecursively()
            wsRoot.deleteRecursively()
        }
    }

    @Test
    fun signingKeyExclusion_andLanCleartextAndAirGapGuards() = runTest {
        val tempRoot = File(context.cacheDir, "byo_guards_${System.currentTimeMillis()}")
        try {
            // Confirm signing material filter catches keystores/certs
            assertTrue(SandboxBundlePackager.isForbiddenSigningPath("keys/my-upload-key.jks"))
            assertTrue(SandboxBundlePackager.isForbiddenSigningPath("app/debug.p12"))
            assertTrue(SandboxBundlePackager.isForbiddenSigningPath("release.keystore"))
            assertTrue(SandboxBundlePackager.isForbiddenSigningPath("certs/signing.pem"))
            assertFalse(SandboxBundlePackager.isForbiddenSigningPath("app/src/main/java/Main.kt"))

            val wsStorage = ForgeWorkspaceStorage(tempRoot)
            wsStorage.createWorkspace("ws_sec", WorkspaceMeta("ws_sec", "Sec", createdAtEpochMs = 1L, updatedAtEpochMs = 1L))
            wsStorage.writeProjectFile("ws_sec", "Main.kt", "fun main() {}")
            wsStorage.writeProjectFile("ws_sec", "my-upload-key.jks", "SECRET-KEYSTORE")
            wsStorage.writeProjectFile("ws_sec", "debug.p12", "SECRET-P12")
            wsStorage.writeProjectFile("ws_sec", "local.properties", "sdk.dir=/secret")
            wsStorage.writeProjectFile("ws_sec", ".env", "API_KEY=secret")
            wsStorage.writeProjectFile("ws_sec", "release_keys/prod.bin", "SECRET")

            val rebindDns: (String) -> List<InetAddress> = { host ->
                when (host) {
                    "rebind.local" -> listOf(InetAddress.getByName("8.8.8.8"))
                    "lanbox.local" -> listOf(InetAddress.getByName("192.168.1.42"))
                    "::1", "[::1]" -> listOf(InetAddress.getByName("::1"))
                    else -> listOf(InetAddress.getByName("8.8.8.8"))
                }
            }
            val gateStore = ForgeIsolatedStore(context)
            val sandboxStore = ByoSandboxStore(context, dnsResolver = rebindDns)
            val client = ByoSandboxClient(
                gateStore = gateStore,
                sandboxStore = sandboxStore,
                storage = wsStorage,
                stagingRootDir = File(tempRoot, "stage"),
                dnsResolver = rebindDns,
            )

            // Workspace sync payload must omit .jks/.p12/secrets
            val syncPayload = client.buildSyncPayload(wsStorage.getTreeDirectory("ws_sec"))
            assertTrue(syncPayload.contains("Main.kt"))
            assertFalse(syncPayload.contains("my-upload-key.jks"))
            assertFalse(syncPayload.contains("debug.p12"))
            assertFalse(syncPayload.contains("local.properties"))
            assertFalse(syncPayload.contains(".env"))
            assertFalse(syncPayload.contains("release_keys"))

            // Bundle manifest enforces EPHEMERAL_DEBUG_ONLY
            val staged = SandboxBundlePackager.stageBundle(File(tempRoot, "stage"), toolchainManager = null)
            try {
                ZipFile(staged.bundleFile).use { zip ->
                    val manifestText = zip.getInputStream(zip.getEntry(SandboxBundlePackager.MANIFEST_ENTRY_NAME)).bufferedReader().readText()
                    assertTrue(manifestText.contains("\"EPHEMERAL_DEBUG_ONLY\""))
                    assertTrue(manifestText.contains("\"allowPersistentReleaseKeys\":false"))
                }
            } finally {
                staged.bundleFile.delete()
            }

            // LAN HTTP cleartext guards (including DNS rebind .local -> 8.8.8.8 and IPv6 loopback)
            assertEquals(null, ByoSandboxStore.validateSandboxUrl("http://sandbox.example.com", allowHttpOnLan = true, dnsResolver = rebindDns))
            assertEquals(null, ByoSandboxStore.validateSandboxUrl("http://rebind.local:8080", allowHttpOnLan = true, dnsResolver = rebindDns))
            assertEquals(null, ByoSandboxStore.validateSandboxUrl("http://lanbox.local:8080", allowHttpOnLan = false, dnsResolver = rebindDns))
            assertEquals("http://lanbox.local:8080", ByoSandboxStore.validateSandboxUrl("http://lanbox.local:8080/", allowHttpOnLan = true, dnsResolver = rebindDns))
            assertEquals("http://[::1]:8080", ByoSandboxStore.validateSandboxUrl("http://[::1]:8080/", allowHttpOnLan = true, dnsResolver = rebindDns))

            // Air-Gap blocks public HTTPS bootstrap
            val airGapRes = client.bootstrapToolchain("https://your-sandbox.example.com", "tok", allowHttpOnLan = false)
            assertTrue(airGapRes.isFailure)
            assertTrue(airGapRes.exceptionOrNull()?.message.orEmpty().contains(AirGapBoundaryInterceptor.AIR_GAP_BLOCKED_MESSAGE))
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun byoSandboxSetupDialog_saveTriggersSyncAndDisplaysVersionsAndSha256() {
        val fakeSha = "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789"
        var syncTriggered = false
        var savedCfg: ByoSandboxConfig? = null

        composeRule.setContent {
            ForgePalTheme {
                ByoSandboxSetupDialog(
                    initialConfig = ByoSandboxConfig(syncMetadata = SandboxSyncMetadata()),
                    onDismiss = {},
                    onSave = {
                        savedCfg = it
                        Result.success(it)
                    },
                    onClear = {},
                    onTestConnection = { _, _, _ -> Result.success(SandboxHealthInfo("ok", 36, true)) },
                    onOpenHostGuideFaq = {},
                    onBootstrapToolchain = { _, _, _, onState ->
                        syncTriggered = true
                        val synced = SandboxBootstrapState.Synced(
                            compilerVersion = "2026.12.1",
                            signerVersion = "apksig-8.7.3-ephemeral",
                            bundleVersion = "2026.12.1+apksig-8.7.3-ephemeral",
                            bundleSha256 = fakeSha,
                            signingPolicy = RemoteSigningPolicy.EPHEMERAL_DEBUG_ONLY.wireValue,
                            skippedUpload = false,
                        )
                        onState(synced)
                        Result.success(synced)
                    },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("byo_sandbox_url_input").performTextReplacement("https://your-sandbox.example.com")
        composeRule.onNodeWithTag("byo_sandbox_token_input").performTextReplacement("tok-demo")
        composeRule.onNodeWithTag("byo_sandbox_save_button").performClick()
        composeRule.waitForIdle()

        assertTrue("Expected Save & Sync to trigger bootstrap", syncTriggered)
        assertEquals("https://your-sandbox.example.com", savedCfg?.serverUrl)
        composeRule.onNodeWithTag("byo_sandbox_sync_status")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("2026.12.1", substring = true)
            .assertTextContains("apksig-8.7.3-ephemeral", substring = true)
            .assertTextContains(fakeSha, substring = true)
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
