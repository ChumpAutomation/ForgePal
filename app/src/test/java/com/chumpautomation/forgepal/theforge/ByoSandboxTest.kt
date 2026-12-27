package com.chumpautomation.forgepal.theforge

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.chumpautomation.forgepal.theforge.data.ForgeIsolatedStore
import com.chumpautomation.forgepal.theforge.data.ForgeProvider
import com.chumpautomation.forgepal.theforge.data.ForgeWorkspaceStorage
import com.chumpautomation.forgepal.theforge.network.AirGapBoundaryInterceptor
import com.chumpautomation.forgepal.theforge.orchestrator.SigningMode
import com.chumpautomation.forgepal.theforge.sandbox.ByoSandboxClient
import com.chumpautomation.forgepal.theforge.sandbox.ByoSandboxStore
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ByoSandboxTest {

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
    fun byoSandboxStore_defaultsEmptyEncryptsAndEnforcesHttpsOnPublicHosts() {
        val store = ByoSandboxStore(context)
        val initial = store.config.value
        assertEquals("", initial.serverUrl)
        assertEquals("", initial.apiToken)
        assertFalse(initial.isConfigured)

        val badHttp = store.save("http://sandbox.example.com", "tok", "Public", allowHttpOnLan = false)
        assertTrue(badHttp.isFailure)

        val badLanWithoutFlag = store.save("http://192.168.1.50:8080", "tok", "LAN", allowHttpOnLan = false)
        assertTrue(badLanWithoutFlag.isFailure)

        val okLan = store.save("http://192.168.1.50:8080/", "tok-lan", "Home LAN", allowHttpOnLan = true)
        assertTrue(okLan.isSuccess)
        assertEquals("http://192.168.1.50:8080", store.config.value.serverUrl)
        assertTrue(store.config.value.isConfigured)

        val parsed = store.parsePairingJson("""{"serverUrl":"https://your-sandbox.example.com","apiToken":"tok-123"}""")
        assertTrue(parsed.isSuccess)
        assertEquals("https://your-sandbox.example.com" to "tok-123", parsed.getOrThrow())

        val okHttps = store.save("https://your-sandbox.example.com", "tok-123", "My Sandbox", allowHttpOnLan = false)
        assertTrue(okHttps.isSuccess)

        val reloaded = ByoSandboxStore(context)
        assertEquals("https://your-sandbox.example.com", reloaded.config.value.serverUrl)
        assertEquals("tok-123", reloaded.config.value.apiToken)

        store.clear()
        assertFalse(store.config.value.isConfigured)
        assertEquals("", store.config.value.serverUrl)
        assertEquals("", store.config.value.apiToken)
    }

    @Test
    fun byoSandboxClient_blocksRemoteWhenAirGappedOrLocalOnly() = runTest {
        val gateStore = ForgeIsolatedStore(context)
        val sandboxStore = ByoSandboxStore(context)
        sandboxStore.save("https://your-sandbox.example.com", "tok-secret", "Cloud", allowHttpOnLan = false)
        val tempRoot = File(context.cacheDir, "byo_block_${System.currentTimeMillis()}")
        val storage = ForgeWorkspaceStorage(tempRoot)
        val client = ByoSandboxClient(gateStore, sandboxStore, storage)
        val outDir = File(tempRoot, "out")

        // Disabled gate
        val r1 = client.runRemoteBuild("ws_1", SigningMode.DEBUG_AUTO, outDir, { _, _ -> }, { _, _ -> })
        assertFalse(r1.success)
        assertTrue(r1.rawLog.contains(AirGapBoundaryInterceptor.AIR_GAP_BLOCKED_MESSAGE))

        // LOCAL_ONLY mode
        gateStore.enableForge(acceptedVersion = 1, provider = ForgeProvider.LOCAL_ONLY)
        val r2 = client.runRemoteBuild("ws_1", SigningMode.DEBUG_AUTO, outDir, { _, _ -> }, { _, _ -> })
        assertFalse(r2.success)
        assertTrue(r2.rawLog.contains(AirGapBoundaryInterceptor.AIR_GAP_BLOCKED_MESSAGE))

        tempRoot.deleteRecursively()
    }

    @Test
    fun byoSandboxClient_syncsTextAndBinaryStreamsSseWithReconnectDedupAndDownloadsArtifact() = runTest {
        val fakeApk = ByteArray(1024) { i -> (i % 251).toByte() }
        val sseCalls = AtomicInteger(0)
        val rangeSeen = AtomicInteger(0)
        var syncedBody = ""

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        server.createContext("/health") { ex ->
            val body = """{"status":"ok","androidSdkVersion":36,"cacheWarmed":true}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/api/v1/projects/ws_byo/sync") { ex ->
            syncedBody = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            val body = """{"synced":2,"skipped":0}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/api/v1/projects/ws_byo/builds") { ex ->
            val body = """{"buildId":"b_123"}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/api/v1/builds/b_123/events") { ex ->
            val call = sseCalls.incrementAndGet()
            ex.responseHeaders.add("Content-Type", "text/event-stream")
            if (call == 1) {
                // Send event 1 and abruptly close to trigger reconnect replay
                val chunk = "id: 1\ndata: {\"seq\":1,\"progressPercent\":35,\"message\":\"Compiling Kotlin\"}\n\n".toByteArray()
                ex.sendResponseHeaders(200, chunk.size.toLong())
                ex.responseBody.use { it.write(chunk) }
            } else {
                // Replay event 1 + send event 2 + completion
                val chunk = (
                    "id: 1\ndata: {\"seq\":1,\"progressPercent\":35,\"message\":\"Compiling Kotlin\"}\n\n" +
                        "id: 2\ndata: {\"seq\":2,\"progressPercent\":100,\"message\":\"BUILD SUCCESSFUL\",\"done\":true,\"success\":true}\n\n"
                    ).toByteArray()
                ex.sendResponseHeaders(200, chunk.size.toLong())
                ex.responseBody.use { it.write(chunk) }
            }
        }
        server.createContext("/api/v1/builds/b_123/artifact") { ex ->
            val range = ex.requestHeaders.getFirst("Range")
            if (range != null && range.startsWith("bytes=")) {
                rangeSeen.incrementAndGet()
                val start = range.removePrefix("bytes=").substringBefore('-').toInt()
                val slice = fakeApk.copyOfRange(start, fakeApk.size)
                ex.responseHeaders.add("Content-Range", "bytes $start-${fakeApk.size - 1}/${fakeApk.size}")
                ex.sendResponseHeaders(206, slice.size.toLong())
                ex.responseBody.use { it.write(slice) }
            } else {
                // Chunked transfer with no Content-Length
                ex.sendResponseHeaders(200, 0)
                ex.responseBody.use { it.write(fakeApk) }
            }
        }
        server.start()

        val tempRoot = File(context.cacheDir, "byo_flow_${System.currentTimeMillis()}")
        try {
            val gateStore = ForgeIsolatedStore(context)
            gateStore.enableForge(acceptedVersion = 1, provider = ForgeProvider.LOCAL_ONLY)
            val sandboxStore = ByoSandboxStore(context)
            sandboxStore.save("http://127.0.0.1:$port", "tok-local", "Local Test", allowHttpOnLan = true)

            val storage = ForgeWorkspaceStorage(tempRoot)
            storage.createWorkspace("ws_byo", WorkspaceMeta("ws_byo", "ByoDemo", createdAtEpochMs = 1L, updatedAtEpochMs = 1L))
            storage.writeProjectFile("ws_byo", "app/src/main/java/Main.kt", "fun main() {}")
            val binFile = File(storage.getTreeDirectory("ws_byo"), "app/src/main/res/drawable/icon.png")
            binFile.parentFile!!.mkdirs()
            binFile.writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))

            val client = ByoSandboxClient(gateStore, sandboxStore, storage)
            val health = client.checkHealth("http://127.0.0.1:$port", "tok-local", allowHttpOnLan = true)
            assertTrue(health.isSuccess)
            assertEquals(36, health.getOrThrow().androidSdkVersion)

            val logLines = mutableListOf<String>()
            val outDir = File(tempRoot, "out")
            val result = client.runRemoteBuild(
                workspaceId = "ws_byo",
                signingMode = SigningMode.DEBUG_AUTO,
                outputDir = outDir,
                onProgress = { _, _ -> },
                onLogLine = { line, _ -> logLines += line },
            )
            assertTrue("Expected success, got ${result.rawLog}", result.success)
            assertTrue(syncedBody.contains("Main.kt"))
            assertTrue(syncedBody.contains("base64"))
            assertEquals(1, logLines.count { it.contains("Compiling Kotlin") })
            assertTrue(logLines.any { it.contains("BUILD SUCCESSFUL") })
            assertArrayEquals(fakeApk, File(result.outputApkPath!!).readBytes())
        } finally {
            server.stop(0)
            tempRoot.deleteRecursively()
        }
    }
}
