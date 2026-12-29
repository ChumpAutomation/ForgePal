package com.chumpautomation.forgepal.theforge

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import androidx.test.core.app.ApplicationProvider
import com.chumpautomation.forgepal.theforge.compiler.ApkCompilerProtocol
import com.chumpautomation.forgepal.theforge.compiler.ApkCompilerService
import com.chumpautomation.forgepal.theforge.compiler.CompilerBuildResult
import com.chumpautomation.forgepal.theforge.compiler.CompilerToolchainManager
import com.chumpautomation.forgepal.theforge.compiler.ToolchainArtifactSpec
import com.chumpautomation.forgepal.theforge.compiler.ToolchainDownloadWorker
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.tools.ToolProvider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ToolchainCrashRegressionTest {

    private lateinit var context: Context
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempRoot = File(context.cacheDir, "tc_crash_reg_${System.nanoTime()}").apply { mkdirs() }
    }

    @Test
    fun downloadWorker_neverInvokesD8OrBootstrapDexAndCapsRetries() {
        val workerSource = File(
            System.getProperty("user.dir") ?: ".",
            "src/main/java/com/chumpautomation/forgepal/theforge/compiler/ToolchainDownloadWorker.kt",
        ).let { if (it.isFile) it else File("app/src/main/java/com/chumpautomation/forgepal/theforge/compiler/ToolchainDownloadWorker.kt") }
        assertTrue("Expected ToolchainDownloadWorker.kt to exist at ${workerSource.absolutePath}", workerSource.isFile)
        val text = workerSource.readText(Charsets.UTF_8)
        assertFalse("Worker must never call bootstrapDexArtifact()", text.contains("bootstrapDexArtifact("))
        assertFalse("Worker must never call D8.run()", text.contains("D8.run("))
        assertTrue("Worker must cap runAttemptCount retries", text.contains("runAttemptCount >= MAX_RETRY_ATTEMPTS"))
        assertEquals(3, ToolchainDownloadWorker.MAX_RETRY_ATTEMPTS)
    }

    @Test
    fun downloadAndVerifyArtifact_cancelsCooperativelyMidStream() = runBlocking {
        val started = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        server.createContext("/slow.jar") { ex ->
            ex.sendResponseHeaders(200, 0)
            started.countDown()
            try {
                ex.responseBody.use { out ->
                    val chunk = ByteArray(1024) { 0x41 }
                    repeat(500) {
                        out.write(chunk)
                        out.flush()
                        Thread.sleep(50L)
                    }
                }
            } catch (_: Throwable) {
                // Expected when client cancels mid-stream
            }
        }
        server.start()

        try {
            val spec = ToolchainArtifactSpec(
                id = "slow_jar",
                relativePath = "compiler/slow.jar",
                url = "http://127.0.0.1:$port/slow.jar",
                sha256 = "0".repeat(64),
                sizeBytes = 512_000L,
                requiresDexBootstrap = true,
                license = "Apache-2.0",
            )
            val job = async(Dispatchers.IO) {
                ToolchainDownloadWorker.downloadAndVerifyArtifact(
                    spec = spec,
                    toolchainRoot = tempRoot,
                    allowInsecureForTests = true,
                )
            }
            assertTrue("HTTP stream did not start", started.await(5, TimeUnit.SECONDS))
            delay(100L)
            val cancelStart = System.currentTimeMillis()
            job.cancelAndJoin()
            val elapsedMs = System.currentTimeMillis() - cancelStart
            assertTrue("Download must stop quickly on cancellation, took ${elapsedMs}ms", elapsedMs < 3_000L)
            assertTrue(job.isCancelled)
        } finally {
            server.stop(0)
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun bootstrapDexArtifact_refusesLargeJarOutsideCompilerProcess() {
        val largeJar = File(tempRoot, "kotlin-compiler-large.jar")
        RandomAccessFile(largeJar, "rw").use { raf ->
            raf.setLength(CompilerToolchainManager.LARGE_JAR_ISOLATION_THRESHOLD_BYTES + 1024L)
        }
        val outDex = File(tempRoot, "kotlin-compiler-large.dex.jar")
        val mgr = CompilerToolchainManager(context, toolchainRootOverride = tempRoot)

        try {
            val res = mgr.bootstrapDexArtifact(
                inputJar = largeJar,
                outputDexJar = outDex,
                allowMainProcessForTests = false,
            )
            assertTrue("Expected failure for >8 MB JAR outside :compiler process", res.isFailure)
            val msg = res.exceptionOrNull()?.message.orEmpty()
            assertTrue("Expected :compiler isolation message, got: $msg", msg.contains(":compiler"))
            assertFalse(outDex.exists())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun bootstrapDexArtifact_shardsMultiClassJarPreservesServicesSkipsModuleInfoAndMarksReadOnly() {
        val srcDir = File(tempRoot, "src").apply { mkdirs() }
        val clsDir = File(tempRoot, "cls").apply { mkdirs() }
        val sources = (1..3).map { idx ->
            File(srcDir, "Demo$idx.java").apply {
                writeText("public class Demo$idx { public static int v() { return $idx; } }")
            }
        }
        val javac = ToolProvider.getSystemJavaCompiler()
        assertNotNull("Expected system javac for synthetic class generation", javac)
        val rc = javac.run(null, null, null, "-d", clsDir.absolutePath, *sources.map { it.absolutePath }.toTypedArray())
        assertEquals(0, rc)

        val inputJar = File(tempRoot, "multi.jar")
        ZipOutputStream(FileOutputStream(inputJar)).use { zos ->
            for (idx in 1..3) {
                val f = File(clsDir, "Demo$idx.class")
                zos.putNextEntry(ZipEntry("Demo$idx.class"))
                zos.write(f.readBytes())
                zos.closeEntry()
            }
            // Add entries that must be filtered out
            zos.putNextEntry(ZipEntry("module-info.class"))
            zos.write(byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte()))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("META-INF/versions/17/Demo1.class"))
            zos.write(byteArrayOf(1, 2, 3))
            zos.closeEntry()
            // Add signature that should be stripped
            zos.putNextEntry(ZipEntry("META-INF/TEST.SF"))
            zos.write("Signature-Version: 1.0".toByteArray())
            zos.closeEntry()
            // Add service resource that MUST be preserved
            zos.putNextEntry(ZipEntry("META-INF/services/test.Service"))
            zos.write("Demo1".toByteArray())
            zos.closeEntry()
        }

        val outDex = File(tempRoot, "multi.dex.jar")
        val shardCallbacks = mutableListOf<Pair<Int, Int>>()
        val mgr = CompilerToolchainManager(context, toolchainRootOverride = tempRoot)

        try {
            val res = mgr.bootstrapDexArtifact(
                inputJar = inputJar,
                outputDexJar = outDex,
                minSdk = 26,
                allowMainProcessForTests = true,
                maxClassesPerShard = 2,
                onShardProgress = { done, total -> shardCallbacks += done to total },
            )
            assertTrue("Expected sharded DEX bootstrap success, got $res", res.isSuccess)
            assertTrue(outDex.isFile)
            assertFalse("Output .dex.jar must be read-only (0444)", outDex.canWrite())
            assertEquals(listOf(1 to 2, 2 to 2), shardCallbacks)

            ZipFile(outDex).use { zf ->
                val names = zf.entries().toList().map { it.name }.toSet()
                assertTrue("Missing classes.dex: $names", names.contains("classes.dex"))
                assertTrue("Missing classes2.dex from shard 2: $names", names.contains("classes2.dex"))
                assertTrue("Missing preserved service file: $names", names.contains("META-INF/services/test.Service"))
                assertFalse("module-info.class must be skipped", names.contains("module-info.class"))
                assertFalse("META-INF/TEST.SF must be stripped", names.contains("META-INF/TEST.SF"))
                val svcText = zf.getInputStream(zf.getEntry("META-INF/services/test.Service")).bufferedReader().readText()
                assertEquals("Demo1", svcText)
            }
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun apkCompilerService_handlesMsgBootstrapDex() {
        val called = AtomicBoolean(false)
        val resultRef = AtomicReference<CompilerBuildResult?>()
        val latch = CountDownLatch(1)

        ApkCompilerService.dexBootstrapExecutorProvider = { _, onProgress, onLog ->
            called.set(true)
            onProgress(1, 1, "dex_bootstrap", "Optimizing shard 1/1")
            onLog("Done", false)
            CompilerBuildResult(
                buildId = ApkCompilerProtocol.DEX_BOOTSTRAP_BUILD_ID,
                success = true,
                exitCode = 0,
                rawLog = "Done",
            )
        }

        val controller = Robolectric.buildService(ApkCompilerService::class.java).create()
        try {
            val serviceMessenger = Messenger(controller.get().onBind(null))
            val replyMessenger = Messenger(
                object : Handler(Looper.getMainLooper()) {
                    override fun handleMessage(msg: Message) {
                        if (msg.what == ApkCompilerProtocol.MSG_BUILD_RESULT) {
                            resultRef.set(ApkCompilerProtocol.decodeBuildResult(msg.data))
                            latch.countDown()
                        }
                    }
                },
            )
            serviceMessenger.send(
                Message.obtain(null, ApkCompilerProtocol.MSG_BOOTSTRAP_DEX).apply {
                    replyTo = replyMessenger
                    data = ApkCompilerProtocol.encodeCancelBuild(ApkCompilerProtocol.DEX_BOOTSTRAP_BUILD_ID)
                },
            )

            val deadline = System.currentTimeMillis() + 5_000L
            while (latch.count > 0 && System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20L)
            }
            shadowOf(Looper.getMainLooper()).idle()

            assertTrue("Expected dexBootstrapExecutorProvider to be invoked", called.get())
            val res = resultRef.get()
            assertNotNull("Expected MSG_BUILD_RESULT reply", res)
            assertTrue(res!!.success)
            assertEquals(ApkCompilerProtocol.DEX_BOOTSTRAP_BUILD_ID, res.buildId)
        } finally {
            ApkCompilerService.dexBootstrapExecutorProvider = null
            controller.destroy()
            tempRoot.deleteRecursively()
        }
    }
}
