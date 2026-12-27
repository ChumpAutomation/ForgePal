package com.chumpautomation.forgepal.theforge

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.chumpautomation.forgepal.theforge.data.ForgeWorkspaceStorage
import com.chumpautomation.forgepal.theforge.orchestrator.CompilerDiagnosticParser
import com.chumpautomation.forgepal.theforge.orchestrator.DiffApplyResult
import com.chumpautomation.forgepal.theforge.orchestrator.StaticProjectAuditor
import com.chumpautomation.forgepal.theforge.orchestrator.UnifiedDiffEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ForgeParsingAndAuditTest {

    @Test
    fun diagnosticParser_parsesAapt2KotlincEcjD8AndGradleFormats() {
        val treeRoot = File("/data/jobs/demo")
        val log = """
            app/src/main/res/layout/activity_main.xml:14: error: resource drawable/missing not found.
            e: file:///data/jobs/demo/app/src/main/java/com/example/MainActivity.kt:14:9 Unresolved reference 'Foo'.
            e: file:///data/jobs/demo/app/src/main/java/com/example/MainActivity.kt:14:9 Unresolved reference 'Foo'.
            app/src/main/java/com/example/Foo.kt:5:3: error: Expecting a top level declaration
            1. ERROR in /data/jobs/demo/app/src/main/java/com/example/R.java (at line 12)
            	int bad = ;
            	          ^
            Syntax error on token ";", Expression expected
            ERROR: D8: Cannot fit requested classes in a single dex file
            FAILURE: Build failed with an exception.
        """.trimIndent()

        val diags = CompilerDiagnosticParser.parse(log, workspaceTreeRoot = treeRoot)
        assertEquals(6, diags.size)

        val aapt = diags.first { it.filePath.endsWith("activity_main.xml") }
        assertEquals(14, aapt.line)
        assertEquals("error", aapt.severity)
        assertTrue(aapt.message.contains("resource drawable/missing not found"))

        val kotlinUri = diags.filter { it.filePath == "app/src/main/java/com/example/MainActivity.kt" }
        assertEquals(1, kotlinUri.size) // deduplicated
        assertEquals(14, kotlinUri.single().line)
        assertEquals(9, kotlinUri.single().column)
        assertTrue(kotlinUri.single().message.contains("Unresolved reference"))

        val kotlinColon = diags.first { it.filePath == "app/src/main/java/com/example/Foo.kt" }
        assertEquals(5, kotlinColon.line)
        assertEquals(3, kotlinColon.column)

        val ecj = diags.first { it.filePath == "app/src/main/java/com/example/R.java" }
        assertEquals(12, ecj.line)
        assertTrue(ecj.message.contains("Syntax error"))

        assertTrue(diags.any { it.message.contains("D8:") })
        assertTrue(diags.any { it.message.contains("Build failed with an exception") })
    }

    @Test
    fun unifiedDiffEngine_appliesExactAndFuzzHunksAndRejectsTraversalAndConflict() {
        val original = """
            package com.demo

            fun greet(): String {
                val label = "old"
                return label
            }
        """.trimIndent()

        val cleanDiffText = """
            ```diff
            --- a/app/src/main/java/com/demo/Greet.kt
            +++ b/app/src/main/java/com/demo/Greet.kt
            @@ -3,4 +3,4 @@
             fun greet(): String {
            -    val label = "old"
            +    val label = "new"
                 return label
             }
            ```
        """.trimIndent()
        val cleanDiff = UnifiedDiffEngine.parseDiffs(cleanDiffText).single()
        assertEquals("app/src/main/java/com/demo/Greet.kt", cleanDiff.targetPath)
        val cleanRes = UnifiedDiffEngine.applyDiff(original, cleanDiff)
        assertTrue(cleanRes is DiffApplyResult.Applied)
        assertTrue((cleanRes as DiffApplyResult.Applied).updatedContent.contains("\"new\""))
        assertFalse(cleanRes.updatedContent.contains("\"old\""))

        // Shifted by +2 lines (within ±3 fuzz)
        val shiftedDiff = UnifiedDiffEngine.parseDiffs(
            """
            --- a/app/src/main/java/com/demo/Greet.kt
            +++ b/app/src/main/java/com/demo/Greet.kt
            @@ -5,4 +5,4 @@
             fun greet(): String {
            -    val label = "old"
            +    val label = "fuzzed"
                 return label
             }
            """.trimIndent(),
        ).single()
        val fuzzRes = UnifiedDiffEngine.applyDiff(original, shiftedDiff, maxFuzzLines = 3)
        assertTrue(fuzzRes is DiffApplyResult.Applied)
        assertTrue((fuzzRes as DiffApplyResult.Applied).updatedContent.contains("\"fuzzed\""))

        // Path traversal rejected without modifying workspace
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val root = File(ctx.cacheDir, "diff_engine_test_${System.currentTimeMillis()}")
        val storage = ForgeWorkspaceStorage(root)
        storage.createWorkspace(
            "ws_diff",
            WorkspaceMeta("ws_diff", "DiffDemo", createdAtEpochMs = 1L, updatedAtEpochMs = 1L),
        )
        storage.writeProjectFile("ws_diff", "app/src/main/java/com/demo/Greet.kt", original)

        val evilDiff = UnifiedDiffEngine.parseDiffs(
            """
            --- a/../../evil.kt
            +++ b/../../evil.kt
            @@ -1,1 +1,1 @@
            -a
            +b
            """.trimIndent(),
        ).single()
        val unsafeRes = UnifiedDiffEngine.applyToWorkspace(storage, "ws_diff", evilDiff)
        assertTrue(unsafeRes is DiffApplyResult.UnsafePath)
        assertFalse(File(root, "evil.kt").exists())

        // Conflicting context fails without corrupting file bytes
        val conflictDiff = UnifiedDiffEngine.parseDiffs(
            """
            --- a/app/src/main/java/com/demo/Greet.kt
            +++ b/app/src/main/java/com/demo/Greet.kt
            @@ -3,3 +3,3 @@
             fun nonexistent(): String {
            -    val label = "missing"
            +    val label = "broken"
             }
            """.trimIndent(),
        ).single()
        val conflictRes = UnifiedDiffEngine.applyToWorkspace(storage, "ws_diff", conflictDiff)
        assertTrue(conflictRes is DiffApplyResult.ApplyFailed)
        assertEquals(original, storage.readProjectFile("ws_diff", "app/src/main/java/com/demo/Greet.kt"))

        root.deleteRecursively()
    }

    @Test
    fun staticAuditor_rejectsXxeDetectsPermissionsAndFlagsFullGradleEscalation() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val root = File(ctx.cacheDir, "static_audit_test_${System.currentTimeMillis()}")
        val storage = ForgeWorkspaceStorage(root)
        storage.createWorkspace(
            "ws_audit",
            WorkspaceMeta("ws_audit", "AuditDemo", createdAtEpochMs = 1L, updatedAtEpochMs = 1L),
        )

        val contract = ForgeContract(
            schemaVersion = 1,
            projectName = "AuditDemo",
            projectType = ForgeProjectType.ANDROID,
            packageOrModuleRoot = "com.example.audit",
            buildSystem = ForgeBuildSystem.GRADLE_KTS,
            buildCommand = "./gradlew assembleDebug",
            entryPointFile = "app/src/main/java/com/example/audit/MainActivity.kt",
            files = listOf(
                ForgeFileSpec("app/src/main/AndroidManifest.xml", "Manifest"),
                ForgeFileSpec("app/src/main/res/xml/bad.xml", "Bad XML with XXE"),
                ForgeFileSpec("app/build.gradle.kts", "Gradle build"),
                ForgeFileSpec("app/src/main/java/com/example/audit/MainActivity.kt", "Main"),
            ),
        )

        storage.writeProjectFile(
            "ws_audit",
            "app/src/main/AndroidManifest.xml",
            """
            <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                <application android:label="AuditDemo">
                    <activity android:name=".MainActivity" />
                </application>
            </manifest>
            """.trimIndent(),
        )
        storage.writeProjectFile(
            "ws_audit",
            "app/src/main/res/xml/bad.xml",
            """
            <?xml version="1.0" encoding="utf-8"?>
            <!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
            <root>&xxe;</root>
            """.trimIndent(),
        )
        storage.writeProjectFile(
            "ws_audit",
            "app/build.gradle.kts",
            """
            dependencies {
                implementation("androidx.room:room-runtime:2.7.0")
                ksp("androidx.room:room-compiler:2.7.0")
            }
            """.trimIndent(),
        )
        storage.writeProjectFile(
            "ws_audit",
            "app/src/main/java/com/example/audit/MainActivity.kt",
            """
            package com.example.audit
            import android.hardware.camera2.CameraManager
            import java.net.HttpURLConnection
            class MainActivity
            """.trimIndent(),
        )

        val report = StaticProjectAuditor.audit(storage, "ws_audit", contract)
        assertTrue(report.requiresFullGradleEscalation)
        assertTrue(report.escalationReasons.any { it.contains("ksp", ignoreCase = true) || it.contains("room", ignoreCase = true) })
        assertTrue(report.diagnostics.any { it.filePath.endsWith("bad.xml") && it.severity == "error" })
        assertTrue(report.diagnostics.any { it.message.contains("LAUNCHER", ignoreCase = true) })
        assertTrue(report.diagnostics.any { it.message.contains("INTERNET") })
        assertTrue(report.diagnostics.any { it.message.contains("CAMERA") })
        assertTrue(report.diagnostics.any { it.severity.equals("ESCALATION_RECOMMENDED", ignoreCase = true) || it.message.contains("ESCALATION_RECOMMENDED") })

        root.deleteRecursively()
    }
}
