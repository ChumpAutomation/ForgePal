package com.chumpautomation.forgepal.theforge

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.chumpautomation.forgepal.theforge.compiler.CompilerToolchainManager
import com.chumpautomation.forgepal.theforge.compiler.ToolchainArtifactSpec
import com.chumpautomation.forgepal.theforge.compiler.ToolchainDownloadWorker
import com.chumpautomation.forgepal.theforge.compiler.ToolchainManifest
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ToolchainManagerAndWorkerTest {

    private lateinit var context: Context
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempRoot = File(context.cacheDir, "toolchain_test_${System.nanoTime()}").apply { mkdirs() }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun toolchainManager_detectsNativeBinaryAvailabilityAndPreflight() {
        val fakeNativeDir = File(tempRoot, "nativeLib").apply { mkdirs() }
        val toolchainRoot = File(tempRoot, "toolchain").apply { mkdirs() }

        val mgrEmpty = CompilerToolchainManager(
            context = context,
            nativeLibDirOverride = fakeNativeDir,
            toolchainRootOverride = toolchainRoot,
            supportedAbisOverride = arrayOf("arm64-v8a"),
        )
        assertFalse(mgrEmpty.isNativeCompilerAvailable())
        val statusEmpty = mgrEmpty.inspectStatus()
        assertTrue(statusEmpty.nativeAbiSupported)
        assertFalse(statusEmpty.nativeBinariesPresent)

        File(fakeNativeDir, "libaapt2.so").writeBytes(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()))
        assertFalse(mgrEmpty.isNativeCompilerAvailable())

        File(fakeNativeDir, "libzipalign.so").writeBytes(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()))
        assertTrue(mgrEmpty.isNativeCompilerAvailable())

        val statusReady = mgrEmpty.inspectStatus()
        assertTrue(statusReady.nativeBinariesPresent)

        val mgrWrongAbi = CompilerToolchainManager(
            context = context,
            nativeLibDirOverride = fakeNativeDir,
            toolchainRootOverride = toolchainRoot,
            supportedAbisOverride = arrayOf("x86_64"),
        )
        assertFalse(mgrWrongAbi.isNativeCompilerAvailable())
        assertFalse(mgrWrongAbi.inspectStatus().nativeAbiSupported)

        tempRoot.deleteRecursively()
    }

    @Test
    fun downloadWorker_resumesWithRange206FallsBackOn429AndSetsReadOnly() = runTest {
        val payload = ByteArray(2048) { idx -> ((idx * 31) % 251).toByte() }
        val expectedSha = sha256(payload)
        val primaryHits = AtomicInteger(0)
        val mirrorRangeSeen = AtomicInteger(0)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        server.createContext("/primary/tool.jar") { ex ->
            primaryHits.incrementAndGet()
            val body = "rate limited".toByteArray()
            ex.sendResponseHeaders(429, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/mirror/tool.jar") { ex ->
            val range = ex.requestHeaders.getFirst("Range")
            if (range != null && range.startsWith("bytes=")) {
                mirrorRangeSeen.incrementAndGet()
                val start = range.removePrefix("bytes=").substringBefore('-').toInt()
                val slice = payload.copyOfRange(start, payload.size)
                ex.responseHeaders.add("Content-Range", "bytes $start-${payload.size - 1}/${payload.size}")
                ex.sendResponseHeaders(206, slice.size.toLong())
                ex.responseBody.use { it.write(slice) }
            } else {
                ex.sendResponseHeaders(200, payload.size.toLong())
                ex.responseBody.use { it.write(payload) }
            }
        }
        server.start()

        try {
            val toolchainRoot = File(tempRoot, "tc_resume").apply { mkdirs() }
            val spec = ToolchainArtifactSpec(
                id = "tool",
                relativePath = "libs/tool.jar",
                url = "http://127.0.0.1:$port/primary/tool.jar",
                mirrorUrl = "http://127.0.0.1:$port/mirror/tool.jar",
                sha256 = expectedSha,
                sizeBytes = payload.size.toLong(),
                requiresDexBootstrap = false,
                license = "Apache-2.0",
            )
            val finalFile = File(toolchainRoot, spec.relativePath)
            val partFile = File(finalFile.parentFile!!.apply { mkdirs() }, "${finalFile.name}.part")
            partFile.writeBytes(payload.copyOfRange(0, 1000))

            val result = ToolchainDownloadWorker.downloadAndVerifyArtifact(
                spec = spec,
                toolchainRoot = toolchainRoot,
                allowInsecureForTests = true,
            )
            assertTrue("Expected success, got $result", result.isSuccess)
            assertTrue(primaryHits.get() >= 1)
            assertEquals(1, mirrorRangeSeen.get())
            assertTrue(finalFile.exists())
            assertFalse(partFile.exists())
            assertArrayEquals(payload, finalFile.readBytes())
            assertFalse("Final artifact must be read-only (0444)", finalFile.canWrite())
        } finally {
            server.stop(0)
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun downloadWorker_deletesCorruptPartOnSha256Mismatch() = runTest {
        val goodPayload = ByteArray(1024) { idx -> (idx % 127).toByte() }
        val expectedSha = sha256(goodPayload)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        server.createContext("/corrupt/tool.jar") { ex ->
            val range = ex.requestHeaders.getFirst("Range")
            if (range != null && range.startsWith("bytes=")) {
                val start = range.removePrefix("bytes=").substringBefore('-').toInt()
                val slice = goodPayload.copyOfRange(start, goodPayload.size)
                ex.responseHeaders.add("Content-Range", "bytes $start-${goodPayload.size - 1}/${goodPayload.size}")
                ex.sendResponseHeaders(206, slice.size.toLong())
                ex.responseBody.use { it.write(slice) }
            } else {
                ex.sendResponseHeaders(200, goodPayload.size.toLong())
                ex.responseBody.use { it.write(goodPayload) }
            }
        }
        server.start()

        try {
            val toolchainRoot = File(tempRoot, "tc_corrupt").apply { mkdirs() }
            val spec = ToolchainArtifactSpec(
                id = "tool",
                relativePath = "libs/tool.jar",
                url = "http://127.0.0.1:$port/corrupt/tool.jar",
                mirrorUrl = null,
                sha256 = expectedSha,
                sizeBytes = goodPayload.size.toLong(),
                requiresDexBootstrap = false,
                license = "Apache-2.0",
            )
            val finalFile = File(toolchainRoot, spec.relativePath)
            val partFile = File(finalFile.parentFile!!.apply { mkdirs() }, "${finalFile.name}.part")
            partFile.writeBytes(ByteArray(400) { 0x5A }) // Corrupt prefix

            val result = ToolchainDownloadWorker.downloadAndVerifyArtifact(
                spec = spec,
                toolchainRoot = toolchainRoot,
                allowInsecureForTests = true,
            )
            assertTrue("Expected failure on SHA-256 mismatch", result.isFailure)
            assertFalse("Final file must not exist on mismatch", finalFile.exists())
            assertFalse("Corrupt .part file must be deleted on mismatch", partFile.exists())
        } finally {
            server.stop(0)
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun offlineBundleImport_verifiesManifestRejectsZipSlipAndMarksReadOnly() {
        val toolchainRoot = File(tempRoot, "tc_offline").apply { mkdirs() }
        val fakeNativeDir = File(tempRoot, "nativeLib").apply { mkdirs() }
        File(fakeNativeDir, "libaapt2.so").writeBytes(byteArrayOf(1, 2, 3, 4))
        File(fakeNativeDir, "libzipalign.so").writeBytes(byteArrayOf(1, 2, 3, 4))

        val artifactBytes = "offline-jar-content".toByteArray()
        val manifest = ToolchainManifest(
            version = "test-1",
            minFreeDiskBytes = 1024L,
            recommendedRamMb = 512L,
            artifacts = listOf(
                ToolchainArtifactSpec(
                    id = "stdlib",
                    relativePath = "libs/kotlin-stdlib.jar",
                    url = "https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/2.0.0/kotlin-stdlib-2.0.0.jar",
                    sha256 = sha256(artifactBytes),
                    sizeBytes = artifactBytes.size.toLong(),
                    requiresDexBootstrap = false,
                    license = "Apache-2.0",
                ),
            ),
        )

        val mgr = CompilerToolchainManager(
            context = context,
            nativeLibDirOverride = fakeNativeDir,
            toolchainRootOverride = toolchainRoot,
            supportedAbisOverride = arrayOf("arm64-v8a"),
        )

        // Valid zip
        val goodZip = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zos ->
                zos.putNextEntry(ZipEntry("libs/kotlin-stdlib.jar"))
                zos.write(artifactBytes)
                zos.closeEntry()
            }
        }.toByteArray()

        val ok = mgr.importOfflineBundleZip(ByteArrayInputStream(goodZip), manifest)
        assertTrue("Expected import success, got $ok", ok.isSuccess)
        val extracted = File(toolchainRoot, "libs/kotlin-stdlib.jar")
        assertTrue(extracted.exists())
        assertArrayEquals(artifactBytes, extracted.readBytes())
        assertFalse("Imported artifact must be read-only (0444)", extracted.canWrite())
        assertTrue(ok.getOrThrow().allDexReadOnly)

        // Zip-slip attack
        val evilZip = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zos ->
                zos.putNextEntry(ZipEntry("../evil.jar"))
                zos.write("pwn".toByteArray())
                zos.closeEntry()
            }
        }.toByteArray()

        val bad = mgr.importOfflineBundleZip(ByteArrayInputStream(evilZip), manifest)
        assertTrue("Zip-slip archive must be rejected", bad.isFailure)
        assertFalse(File(tempRoot, "evil.jar").exists())

        tempRoot.deleteRecursively()
    }
}
