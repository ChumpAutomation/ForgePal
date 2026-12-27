package com.chumpautomation.forgepal.theforge

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Messenger
import androidx.test.core.app.ApplicationProvider
import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import com.chumpautomation.forgepal.theforge.compiler.ApkCompilerClient
import com.chumpautomation.forgepal.theforge.compiler.ApkZipPackager
import com.chumpautomation.forgepal.theforge.compiler.CompilerBuildRequest
import com.chumpautomation.forgepal.theforge.compiler.DebugKeystoreGenerator
import com.chumpautomation.forgepal.theforge.compiler.ReleaseKeystoreStore
import com.chumpautomation.forgepal.theforge.orchestrator.SigningMode
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ApkCompilerSupportAndIpcTest {

    private lateinit var context: Context
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempRoot = File(context.cacheDir, "ipc_test_${System.nanoTime()}").apply { mkdirs() }
        context.getSharedPreferences(ReleaseKeystoreStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    private fun createMinimalZipWithStoredArsc(outFile: File, arscBytes: ByteArray): File {
        ZipOutputStream(FileOutputStream(outFile)).use { zos ->
            val crc = CRC32().apply { update(arscBytes) }.value
            val arscEntry = ZipEntry("resources.arsc").apply {
                method = ZipEntry.STORED
                size = arscBytes.size.toLong()
                compressedSize = arscBytes.size.toLong()
                this.crc = crc
            }
            zos.putNextEntry(arscEntry)
            zos.write(arscBytes)
            zos.closeEntry()

            val manifestEntry = ZipEntry("AndroidManifest.xml").apply {
                method = ZipEntry.DEFLATED
            }
            zos.putNextEntry(manifestEntry)
            zos.write("<manifest package=\"com.example.demo\"/>".toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        return outFile
    }

    @Test
    fun debugKeystoreGenerator_createsValidRsa2048Pkcs12AcceptedByApkSignerAndVerifier() {
        val keysDir = File(tempRoot, "keys").apply { mkdirs() }
        val material = DebugKeystoreGenerator.ensureDebugKeystore(keysDir)
        assertTrue(material.keystoreFile.isFile)
        assertEquals("android", material.storePassword)
        assertEquals("androiddebugkey", material.keyAlias)
        assertEquals("android", material.keyPassword)

        val ks = KeyStore.getInstance("PKCS12")
        material.keystoreFile.inputStream().use { ks.load(it, material.storePassword.toCharArray()) }
        val privateKey = ks.getKey(material.keyAlias, material.keyPassword.toCharArray()) as PrivateKey
        val cert = ks.getCertificate(material.keyAlias) as X509Certificate
        assertEquals("RSA", privateKey.algorithm)
        cert.checkValidity()

        val unsignedApk = createMinimalZipWithStoredArsc(File(tempRoot, "unsigned.apk"), ByteArray(64) { 0x42 })
        val signedApk = File(tempRoot, "signed.apk")
        val signerConfig = ApkSigner.SignerConfig.Builder(
            material.keyAlias,
            privateKey,
            listOf(cert),
        ).build()

        ApkSigner.Builder(listOf(signerConfig))
            .setInputApk(unsignedApk)
            .setOutputApk(signedApk)
            .setMinSdkVersion(26)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .build()
            .sign()

        val verification = ApkVerifier.Builder(signedApk).setMinCheckedPlatformVersion(26).build().verify()
        assertTrue("ApkVerifier failed: ${verification.errors}", verification.isVerified)
        assertTrue(verification.isVerifiedUsingV2Scheme)
        assertTrue(verification.isVerifiedUsingV3Scheme)

        tempRoot.deleteRecursively()
    }

    @Test
    fun releaseKeystoreStore_encryptsCredentialsAndClearsCleanly() {
        val keysDir = File(tempRoot, "rel_keys").apply { mkdirs() }
        val debugMat = DebugKeystoreGenerator.ensureDebugKeystore(keysDir)
        val p12Bytes = debugMat.keystoreFile.readBytes()

        val store = ReleaseKeystoreStore(context, storageDirOverride = File(tempRoot, "release_store"))
        assertFalse(store.isConfigured())
        assertNull(store.loadKeystoreMaterial())

        val imported = store.importKeystore(
            input = ByteArrayInputStream(p12Bytes),
            storePassword = "android",
            keyAlias = "androiddebugkey",
            keyPassword = "android",
            storeType = "PKCS12",
        )
        assertTrue("Expected import success, got $imported", imported.isSuccess)
        assertTrue(store.isConfigured())

        val loaded = store.loadKeystoreMaterial()
        assertNotNull(loaded)
        assertEquals("android", loaded!!.storePassword)
        assertEquals("androiddebugkey", loaded.keyAlias)
        assertEquals("android", loaded.keyPassword)
        assertTrue(loaded.keystoreFile.isFile)
        assertArrayEquals(p12Bytes, loaded.keystoreFile.readBytes())

        store.clear()
        assertFalse(store.isConfigured())
        assertNull(store.loadKeystoreMaterial())
        assertFalse(loaded.keystoreFile.exists())

        tempRoot.deleteRecursively()
    }

    @Test
    fun apkZipPackager_preservesStoredResourcesArscAndMergesMultiDexAndAssets() {
        val arscBytes = ByteArray(128) { idx -> (idx % 97).toByte() }
        val expectedCrc = CRC32().apply { update(arscBytes) }.value
        val baseApk = createMinimalZipWithStoredArsc(File(tempRoot, "base.apk"), arscBytes)
        val dex1 = File(tempRoot, "classes.dex").apply { writeBytes("dex1-payload".toByteArray()) }
        val dex2 = File(tempRoot, "classes2.dex").apply { writeBytes("dex2-payload".toByteArray()) }
        val assetsDir = File(tempRoot, "assets").apply { mkdirs() }
        File(assetsDir, "hello.txt").writeText("hello-world")
        val outputApk = File(tempRoot, "packaged.apk")

        ApkZipPackager.packageApk(
            baseApk = baseApk,
            dexFiles = listOf(dex1, dex2),
            assetsDir = assetsDir,
            outputUnalignedApk = outputApk,
        )

        ZipFile(outputApk).use { zf ->
            val arscEntry = zf.getEntry("resources.arsc")
            assertNotNull(arscEntry)
            assertEquals("resources.arsc must stay STORED", ZipEntry.STORED, arscEntry.method)
            assertEquals(arscBytes.size.toLong(), arscEntry.size)
            assertEquals(arscBytes.size.toLong(), arscEntry.compressedSize)
            assertEquals(expectedCrc, arscEntry.crc)
            assertArrayEquals(arscBytes, zf.getInputStream(arscEntry).readBytes())

            assertNotNull(zf.getEntry("AndroidManifest.xml"))
            assertArrayEquals("dex1-payload".toByteArray(), zf.getInputStream(zf.getEntry("classes.dex")).readBytes())
            assertArrayEquals("dex2-payload".toByteArray(), zf.getInputStream(zf.getEntry("classes2.dex")).readBytes())
            assertEquals("hello-world", zf.getInputStream(zf.getEntry("assets/hello.txt")).bufferedReader().readText())
        }

        tempRoot.deleteRecursively()
    }

    @Test
    fun apkCompilerClient_handlesServiceDisconnectOomMidBuildWithoutHanging() {
        runBlocking {
            val dummyHandler = Handler(Looper.getMainLooper())
            val dummyRemote = Messenger(dummyHandler)

            val client = ApkCompilerClient(
                context = context,
                bindOverride = { _, conn, _ ->
                    // Simulate connected remote :compiler messenger
                    conn.onServiceConnected(ComponentName(context.packageName, "ApkCompilerService"), dummyRemote.binder)
                    true
                },
                unbindOverride = { },
            )

            val request = CompilerBuildRequest(
                buildId = "oom_test_1",
                workspaceDir = tempRoot.absolutePath,
                outputApkPath = File(tempRoot, "out.apk").absolutePath,
                applicationId = "com.example.oom",
                minSdk = 26,
                targetSdk = 36,
                composeEnabled = true,
                signingMode = SigningMode.DEBUG_AUTO,
            )

            val result = withTimeout(2_000L) {
                val deferred = async {
                    client.compile(
                        request = request,
                        onProgress = { _, _, _, _ -> },
                        onLogLine = { _, _ -> },
                    )
                }
                delay(50L)
                client.simulateServiceDisconnectForTests()
                deferred.await()
            }

            assertFalse(result.success)
            assertEquals(-1, result.exitCode)
            val summary = result.errorSummary.orEmpty().lowercase()
            assertTrue("Expected OOM/memory/BYO advice, got: ${result.errorSummary}", summary.contains("memory") || summary.contains("oom"))
            assertTrue("Expected BYO sandbox advice, got: ${result.errorSummary}", summary.contains("byo") || summary.contains("sandbox"))

            tempRoot.deleteRecursively()
        }
    }
}
