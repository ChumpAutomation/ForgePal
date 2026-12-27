package com.chumpautomation.forgepal.theforge

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.android.apksig.ApkVerifier
import com.chumpautomation.forgepal.theforge.compiler.ApkInstallAction
import com.chumpautomation.forgepal.theforge.compiler.ApkInstallHelper
import com.chumpautomation.forgepal.theforge.compiler.CompilerBuildRequest
import com.chumpautomation.forgepal.theforge.compiler.CompilerToolchainManager
import com.chumpautomation.forgepal.theforge.compiler.D8RunnerAdapter
import com.chumpautomation.forgepal.theforge.compiler.ForgeZipExporter
import com.chumpautomation.forgepal.theforge.compiler.KotlinJavaCompilerAdapter
import com.chumpautomation.forgepal.theforge.compiler.OnDeviceApkPipeline
import com.chumpautomation.forgepal.theforge.compiler.ProcessExecutionResult
import com.chumpautomation.forgepal.theforge.compiler.ProcessRunner
import com.chumpautomation.forgepal.theforge.compiler.ReleaseKeystoreStore
import com.chumpautomation.forgepal.theforge.data.ForgeWorkspaceStorage
import com.chumpautomation.forgepal.theforge.orchestrator.SigningMode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OnDevicePipelineInstallExportTest {

    private lateinit var context: Context
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempRoot = File(context.cacheDir, "pipe_test_${System.nanoTime()}").apply { mkdirs() }
    }

    private fun writeMinimalWorkspace(dir: File) {
        val manifest = File(dir, "app/src/main/AndroidManifest.xml").apply { parentFile!!.mkdirs() }
        manifest.writeText(
            """<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.example.demo"><application android:label="Demo"/></manifest>""",
        )
        val resStrings = File(dir, "app/src/main/res/values/strings.xml").apply { parentFile!!.mkdirs() }
        resStrings.writeText("""<resources><string name="app_name">Demo</string></resources>""")
        val ktFile = File(dir, "app/src/main/java/com/example/demo/MainActivity.kt").apply { parentFile!!.mkdirs() }
        ktFile.writeText("package com.example.demo\nclass MainActivity")
        val assetFile = File(dir, "app/src/main/assets/config.json").apply { parentFile!!.mkdirs() }
        assetFile.writeText("""{"ok":true}""")
    }

    private fun createBaseApk(outFile: File) {
        val arscBytes = ByteArray(64) { 0x33 }
        ZipOutputStream(FileOutputStream(outFile)).use { zos ->
            val crc = CRC32().apply { update(arscBytes) }.value
            zos.putNextEntry(
                ZipEntry("resources.arsc").apply {
                    method = ZipEntry.STORED
                    size = arscBytes.size.toLong()
                    compressedSize = arscBytes.size.toLong()
                    this.crc = crc
                },
            )
            zos.write(arscBytes)
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("AndroidManifest.xml").apply { method = ZipEntry.DEFLATED })
            zos.write("<manifest package=\"com.example.demo\"/>".toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
    }

    @Test
    fun onDevicePipeline_runsAll5StagesProducesVerifiedSignedApkAndCleansTempDir() = runTest {
        val workspaceDir = File(tempRoot, "ws").apply { mkdirs() }
        writeMinimalWorkspace(workspaceDir)
        val nativeDir = File(tempRoot, "nativeLib").apply { mkdirs() }
        File(nativeDir, "libaapt2.so").writeBytes(byteArrayOf(1, 2, 3))
        File(nativeDir, "libzipalign.so").writeBytes(byteArrayOf(1, 2, 3))
        val toolchainRoot = File(tempRoot, "toolchain").apply { mkdirs() }
        val tmpParent = File(tempRoot, "compiler_tmp").apply { mkdirs() }
        val outApk = File(tempRoot, "dist/app-debug.apk")
        val keysDir = File(tempRoot, "keys").apply { mkdirs() }

        val commandsSeen = mutableListOf<List<String>>()
        val ldPathsSeen = mutableListOf<String?>()
        val stagesSeen = mutableListOf<Int>()

        val fakeProcessRunner = ProcessRunner { cmd, env, _ ->
            commandsSeen += cmd
            ldPathsSeen += env["LD_LIBRARY_PATH"]
            val exe = File(cmd.first()).name
            if (exe == "libaapt2.so" && cmd.contains("compile")) {
                val outIdx = cmd.indexOf("-o")
                File(cmd[outIdx + 1]).apply { parentFile?.mkdirs(); writeBytes(byteArrayOf(1, 2)) }
            } else if (exe == "libaapt2.so" && cmd.contains("link")) {
                val outIdx = cmd.indexOf("-o")
                createBaseApk(File(cmd[outIdx + 1]))
                val javaIdx = cmd.indexOf("--java")
                if (javaIdx >= 0) {
                    val rJava = File(cmd[javaIdx + 1], "com/example/demo/R.java").apply { parentFile!!.mkdirs() }
                    rJava.writeText("package com.example.demo; public final class R {}")
                }
            } else if (exe == "libzipalign.so") {
                val src = File(cmd[cmd.size - 2])
                val dst = File(cmd[cmd.size - 1])
                src.copyTo(dst, overwrite = true)
            }
            ProcessExecutionResult(0, "", "")
        }

        val fakeCompiler = KotlinJavaCompilerAdapter { _, _, _, classesDir, _ ->
            classesDir.mkdirs()
            File(classesDir, "MainActivity.class").writeBytes(byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte()))
            ProcessExecutionResult(0, "compiled", "")
        }

        val fakeD8 = D8RunnerAdapter { _, dexOutDir, _, _ ->
            dexOutDir.mkdirs()
            val dex = File(dexOutDir, "classes.dex").apply { writeBytes("dex\n035\u0000dummy".toByteArray()) }
            ProcessExecutionResult(0, "d8 ok ${dex.name}", "")
        }

        val pipeline = OnDeviceApkPipeline(
            toolchainManager = CompilerToolchainManager(
                context = context,
                nativeLibDirOverride = nativeDir,
                toolchainRootOverride = toolchainRoot,
                supportedAbisOverride = arrayOf("arm64-v8a"),
            ),
            releaseKeystoreStore = ReleaseKeystoreStore(context, storageDirOverride = File(tempRoot, "rel_keys")),
            keysDir = keysDir,
            tmpParentDir = tmpParent,
            processRunner = fakeProcessRunner,
            kotlinJavaCompiler = fakeCompiler,
            d8Runner = fakeD8,
        )

        val request = CompilerBuildRequest(
            buildId = "build_ok_1",
            workspaceDir = workspaceDir.absolutePath,
            outputApkPath = outApk.absolutePath,
            applicationId = "com.example.demo",
            minSdk = 26,
            targetSdk = 36,
            composeEnabled = true,
            signingMode = SigningMode.DEBUG_AUTO,
        )

        val result = pipeline.execute(
            request = request,
            nativeLibDir = nativeDir,
            onProgress = { stageIdx, _, _, _ ->
                if (stagesSeen.lastOrNull() != stageIdx) stagesSeen += stageIdx
            },
            onLogLine = { _, _ -> },
        )

        assertTrue("Expected pipeline success, got: ${result.errorSummary}\n${result.rawLog}", result.success)
        assertEquals(listOf(1, 2, 3, 4, 5), stagesSeen)
        assertTrue(commandsSeen.any { it.first() == File(nativeDir, "libaapt2.so").absolutePath })
        assertTrue(commandsSeen.any { it.first() == File(nativeDir, "libzipalign.so").absolutePath })
        assertTrue(ldPathsSeen.all { it == nativeDir.absolutePath })
        assertNotNull(result.apkPath)
        val signedApk = File(result.apkPath!!)
        assertTrue(signedApk.isFile)
        val verified = ApkVerifier.Builder(signedApk).setMinCheckedPlatformVersion(26).build().verify()
        assertTrue("ApkVerifier failed: ${verified.errors}", verified.isVerified)
        assertFalse("Temp build dir must be cleaned in finally", File(tmpParent, "build_ok_1").exists())

        tempRoot.deleteRecursively()
    }

    @Test
    fun onDevicePipeline_cleansTempDirAndParsesDiagnosticsOnFailure() = runTest {
        val workspaceDir = File(tempRoot, "ws_fail").apply { mkdirs() }
        writeMinimalWorkspace(workspaceDir)
        val nativeDir = File(tempRoot, "nativeLib_fail").apply { mkdirs() }
        File(nativeDir, "libaapt2.so").writeBytes(byteArrayOf(1, 2, 3))
        File(nativeDir, "libzipalign.so").writeBytes(byteArrayOf(1, 2, 3))
        val tmpParent = File(tempRoot, "compiler_tmp_fail").apply { mkdirs() }

        val pipeline = OnDeviceApkPipeline(
            toolchainManager = CompilerToolchainManager(
                context = context,
                nativeLibDirOverride = nativeDir,
                toolchainRootOverride = File(tempRoot, "tc_fail").apply { mkdirs() },
                supportedAbisOverride = arrayOf("arm64-v8a"),
            ),
            releaseKeystoreStore = ReleaseKeystoreStore(context, storageDirOverride = File(tempRoot, "rel_fail")),
            keysDir = File(tempRoot, "keys_fail").apply { mkdirs() },
            tmpParentDir = tmpParent,
            processRunner = ProcessRunner { cmd, _, _ ->
                if (cmd.contains("compile")) {
                    File(cmd[cmd.indexOf("-o") + 1]).apply { parentFile?.mkdirs(); writeBytes(byteArrayOf(1)) }
                } else if (cmd.contains("link")) {
                    createBaseApk(File(cmd[cmd.indexOf("-o") + 1]))
                }
                ProcessExecutionResult(0, "", "")
            },
            kotlinJavaCompiler = KotlinJavaCompilerAdapter { _, _, _, _, _ ->
                ProcessExecutionResult(
                    1,
                    "",
                    "e: file://${workspaceDir.absolutePath}/app/src/main/java/com/example/demo/MainActivity.kt:2:7 Unresolved reference 'Foo'.",
                )
            },
            d8Runner = D8RunnerAdapter { _, _, _, _ -> ProcessExecutionResult(0, "", "") },
        )

        val result = pipeline.execute(
            request = CompilerBuildRequest(
                buildId = "build_fail_1",
                workspaceDir = workspaceDir.absolutePath,
                outputApkPath = File(tempRoot, "fail.apk").absolutePath,
                applicationId = "com.example.demo",
            ),
            nativeLibDir = nativeDir,
            onProgress = { _, _, _, _ -> },
            onLogLine = { _, _ -> },
        )

        assertFalse(result.success)
        assertTrue("Expected parsed diagnostics, got ${result.diagnostics}", result.diagnostics.isNotEmpty())
        assertTrue(result.diagnostics.first().message.contains("Unresolved reference"))
        assertFalse("Temp dir must be cleaned even on failure", File(tmpParent, "build_fail_1").exists())

        tempRoot.deleteRecursively()
    }

    @Test
    fun apkInstallHelper_checksUnknownSourcesPermissionAndUsesFileProviderAuthority() {
        val apkFile = File(context.cacheDir, "apks/demo.apk").apply {
            parentFile!!.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }

        val blocked = ApkInstallHelper.buildInstallIntent(
            context = context,
            apkFile = apkFile,
            canInstallOverride = false,
            uriOverride = { "content://${context.packageName}.fileprovider/apks/demo.apk".let(android.net.Uri::parse) },
        )
        assertTrue(blocked is ApkInstallAction.RequestUnknownSources)
        assertEquals(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            (blocked as ApkInstallAction.RequestUnknownSources).settingsIntent.action,
        )

        val allowed = ApkInstallHelper.buildInstallIntent(
            context = context,
            apkFile = apkFile,
            canInstallOverride = true,
            uriOverride = { android.net.Uri.parse("content://${context.packageName}.fileprovider/apks/demo.apk") },
        )
        assertTrue(allowed is ApkInstallAction.LaunchInstaller)
        val intent = (allowed as ApkInstallAction.LaunchInstaller).intent
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("application/vnd.android.package-archive", intent.type)
        assertEquals("content://${context.packageName}.fileprovider/apks/demo.apk", intent.data.toString())
        assertTrue((intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)

        apkFile.parentFile?.deleteRecursively()
    }

    @Test
    fun forgeZipExporter_producesCleanAndroidStudioZipExcludingTransientDirs() {
        val storage = ForgeWorkspaceStorage(File(tempRoot, "ws_root"))
        storage.createWorkspace("ws_exp", WorkspaceMeta("ws_exp", "MyCoolApp", createdAtEpochMs = 1L, updatedAtEpochMs = 1L))
        storage.writeProjectFile("ws_exp", "settings.gradle.kts", "rootProject.name = \"MyCoolApp\"")
        storage.writeProjectFile("ws_exp", "app/src/main/AndroidManifest.xml", "<manifest/>")
        val junk = File(storage.getTreeDirectory("ws_exp"), "app/build/tmp/junk.txt").apply { parentFile!!.mkdirs() }
        junk.writeText("skip-me")

        val exportDir = File(tempRoot, "exports")
        val res = ForgeZipExporter.exportWorkspaceZip(storage, "ws_exp", "MyCoolApp", exportDir)
        assertTrue("Expected export success, got $res", res.isSuccess)
        val zipFile = res.getOrThrow()
        assertTrue(zipFile.isFile)

        ZipFile(zipFile).use { zf ->
            val names = zf.entries().toList().map { it.name }
            assertTrue("Missing settings.gradle.kts in $names", names.contains("settings.gradle.kts"))
            assertTrue("Missing manifest in $names", names.contains("app/src/main/AndroidManifest.xml"))
            assertTrue("Must exclude app/build/ entries: $names", names.none { it.startsWith("app/build/") })
            assertTrue("No backslash paths allowed", names.none { it.contains('\\') })
            assertTrue("No .. traversal entries allowed", names.none { it.contains("..") })
        }

        tempRoot.deleteRecursively()
    }
}
