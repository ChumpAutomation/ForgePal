package com.chumpautomation.forgepal.theforge

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chumpautomation.forgepal.theforge.data.ForgeIsolatedStore
import com.chumpautomation.forgepal.theforge.data.ForgeProvider
import com.chumpautomation.forgepal.theforge.data.ForgeWorkspaceStorage
import com.chumpautomation.forgepal.theforge.network.ForgeCloudClient
import com.chumpautomation.forgepal.theforge.orchestrator.AgentRole
import com.chumpautomation.forgepal.theforge.orchestrator.CompileTransportDispatcher
import com.chumpautomation.forgepal.theforge.orchestrator.DiffApplyResult
import com.chumpautomation.forgepal.theforge.orchestrator.ForgeOrchestrator
import com.chumpautomation.forgepal.theforge.orchestrator.ForgeRoleBackendRouter
import com.chumpautomation.forgepal.theforge.orchestrator.ForgeRunConfig
import com.chumpautomation.forgepal.theforge.orchestrator.OrchestratorCompileResult
import com.chumpautomation.forgepal.theforge.orchestrator.RoleBackendConfig
import com.chumpautomation.forgepal.theforge.orchestrator.SigningMode
import com.chumpautomation.forgepal.theforge.verify.VerifyTransport
import com.example.data.local.ForgePalDatabase
import com.example.data.local.entity.ForgeCheckpointEntity
import com.example.data.local.entity.ForgeRunEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ForgeOrchestratorTest {

    private lateinit var context: Context
    private lateinit var db: ForgePalDatabase
    private lateinit var tempRoot: File
    private lateinit var storage: ForgeWorkspaceStorage
    private lateinit var store: ForgeIsolatedStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(ForgeIsolatedStore.GATE_PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, ForgePalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        tempRoot = File(context.cacheDir, "orch_test_${System.currentTimeMillis()}")
        storage = ForgeWorkspaceStorage(tempRoot)
        store = ForgeIsolatedStore(context)
        store.enableForge(acceptedVersion = 1, provider = ForgeProvider.LOCAL_ONLY)
    }

    @After
    fun tearDown() {
        db.close()
        tempRoot.deleteRecursively()
    }

    private fun localConfig(
        workspaceId: String = "ws_orch",
        enableAutoFix: Boolean = true,
        maxRetries: Int = 3,
    ): ForgeRunConfig = ForgeRunConfig(
        workspaceId = workspaceId,
        projectName = "DemoApp",
        userPrompt = "Build a counter app",
        roleBackends = AgentRole.entries.associateWith { RoleBackendConfig.LocalGguf() },
        verifyTransport = VerifyTransport.ON_DEVICE_COMPILER,
        signingMode = SigningMode.DEBUG_AUTO,
        enableAutoFixLoop = enableAutoFix,
        maxAutoFixRetries = maxRetries,
    )

    private fun validContractJson(includeCycle: Boolean = false): String {
        val mainDep = if (includeCycle) """["app/src/main/java/com/demo/Helper.kt"]""" else "[]"
        val helperDep = """["app/src/main/java/com/demo/MainActivity.kt"]"""
        return """
            {
              "schemaVersion": 1,
              "projectName": "DemoApp",
              "projectType": "ANDROID",
              "packageOrModuleRoot": "com.demo",
              "buildSystem": "GRADLE_KTS",
              "buildCommand": "./gradlew assembleDebug",
              "entryPointFile": "app/src/main/java/com/demo/MainActivity.kt",
              "dependencies": [],
              "files": [
                {
                  "path": "app/src/main/java/com/demo/MainActivity.kt",
                  "purpose": "Main screen",
                  "dependsOn": $mainDep,
                  "generationTier": "ARCHITECT_CRITICAL"
                },
                {
                  "path": "app/src/main/java/com/demo/Helper.kt",
                  "purpose": "Counter helper",
                  "dependsOn": $helperDep,
                  "generationTier": "FREE_BULK"
                }
              ]
            }
        """.trimIndent()
    }

    @Test
    fun orchestrator_executes4StagesAndEnforcesAndroidScaffold() = runTest {
        val writeOrder = mutableListOf<String>()
        val router = ForgeRoleBackendRouter(store, ForgeCloudClient(store)) { role, _, userPrompt, _ ->
            when (role) {
                AgentRole.ARCHITECT -> Result.success(validContractJson())
                AgentRole.BUILDER -> {
                    val path = Regex("""FILE_PATH:\s*(\S+)""").find(userPrompt)?.groupValues?.get(1).orEmpty()
                    synchronized(writeOrder) { writeOrder += path }
                    when {
                        path.endsWith("AndroidManifest.xml") -> Result.success(
                            """<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application android:label="Demo"><activity android:name=".MainActivity"><intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter></activity></application></manifest>""",
                        )
                        path.endsWith(".xml") -> Result.success("<resources/>")
                        path.endsWith("MainActivity.kt") -> Result.success("package com.demo\nclass MainActivity")
                        path.endsWith("Helper.kt") -> Result.success("package com.demo\nobject Helper { val x = 1 }")
                        else -> Result.success("// scaffold $path")
                    }
                }
                AgentRole.AUDITOR -> Result.success("""{"status":"PASS"}""")
                AgentRole.PATCHER -> Result.success("")
            }
        }
        val orchestrator = ForgeOrchestrator(
            dao = db.forgeOrchestratorDao(),
            storage = storage,
            router = router,
            compileDispatcher = CompileTransportDispatcher { _, _, _ ->
                OrchestratorCompileResult(true, 0, "BUILD SUCCESSFUL", "/tmp/demo.apk", emptyList())
            },
        )

        val runId = orchestrator.startRunAndJoin(localConfig())
        val run = db.forgeOrchestratorDao().getRunById(runId)!!
        assertEquals("SUCCEEDED", run.status)
        assertEquals("/tmp/demo.apk", run.outputApkPath)
        assertTrue(storage.loadContract("ws_orch")!!.files.any { it.path == "settings.gradle.kts" })
        assertTrue(storage.loadContract("ws_orch")!!.files.any { it.path == "app/src/main/AndroidManifest.xml" })
        assertTrue(writeOrder.indexOf("app/src/main/java/com/demo/MainActivity.kt") < writeOrder.indexOf("app/src/main/java/com/demo/Helper.kt"))
    }

    @Test
    fun orchestrator_autoFixLoopRetriesUpToCapAndSucceedsOnSecondCompile() = runTest {
        val compileAttempt = AtomicInteger(0)
        val router = ForgeRoleBackendRouter(store, ForgeCloudClient(store)) { role, _, userPrompt, _ ->
            when (role) {
                AgentRole.ARCHITECT -> Result.success(validContractJson())
                AgentRole.BUILDER -> {
                    val path = Regex("""FILE_PATH:\s*(\S+)""").find(userPrompt)?.groupValues?.get(1).orEmpty()
                    when {
                        path.endsWith("AndroidManifest.xml") -> Result.success(
                            """<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application><activity android:name=".MainActivity"><intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter></activity></application></manifest>""",
                        )
                        path.endsWith(".xml") -> Result.success("<resources/>")
                        path.endsWith("Helper.kt") -> Result.success("package com.demo\nobject Helper {\n    val x = badValue\n}")
                        else -> Result.success("package com.demo\nclass MainActivity")
                    }
                }
                AgentRole.AUDITOR -> Result.success("""{"status":"PASS"}""")
                AgentRole.PATCHER -> Result.success(
                    """
                    --- a/app/src/main/java/com/demo/Helper.kt
                    +++ b/app/src/main/java/com/demo/Helper.kt
                    @@ -1,4 +1,4 @@
                     package com.demo
                     object Helper {
                    -    val x = badValue
                    +    val x = 42
                     }
                    """.trimIndent(),
                )
            }
        }
        val orchestrator = ForgeOrchestrator(
            dao = db.forgeOrchestratorDao(),
            storage = storage,
            router = router,
            compileDispatcher = CompileTransportDispatcher { _, _, _ ->
                if (compileAttempt.incrementAndGet() == 1) {
                    OrchestratorCompileResult(
                        success = false,
                        exitCode = 1,
                        rawLog = "e: file:///data/jobs/1/app/src/main/java/com/demo/Helper.kt:3:13 Unresolved reference 'badValue'.",
                        outputApkPath = null,
                    )
                } else {
                    OrchestratorCompileResult(true, 0, "BUILD SUCCESSFUL", "/tmp/fixed.apk")
                }
            },
        )

        val runId = orchestrator.startRunAndJoin(localConfig(enableAutoFix = true, maxRetries = 3))
        val run = db.forgeOrchestratorDao().getRunById(runId)!!
        assertEquals("SUCCEEDED", run.status)
        assertEquals(1, run.retryCount)
        assertTrue(storage.readProjectFile("ws_orch", "app/src/main/java/com/demo/Helper.kt")!!.contains("val x = 42"))
    }

    @Test
    fun orchestrator_respectsEnableAutoFixFalseAndManualSelectedDiagnostics() = runTest {
        val capturedPatchPrompt = StringBuilder()
        val router = ForgeRoleBackendRouter(store, ForgeCloudClient(store)) { role, _, userPrompt, _ ->
            when (role) {
                AgentRole.ARCHITECT -> Result.success(validContractJson())
                AgentRole.BUILDER -> {
                    val path = Regex("""FILE_PATH:\s*(\S+)""").find(userPrompt)?.groupValues?.get(1).orEmpty()
                    when {
                        path.endsWith("AndroidManifest.xml") -> Result.success(
                            """<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application><activity android:name=".MainActivity"><intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter></activity></application></manifest>""",
                        )
                        path.endsWith(".xml") -> Result.success("<resources/>")
                        path.endsWith("Helper.kt") -> Result.success("package com.demo\nobject Helper {\n    val a = errOne\n    val b = errTwo\n}")
                        else -> Result.success("package com.demo\nclass MainActivity")
                    }
                }
                AgentRole.AUDITOR -> Result.success("""{"status":"PASS"}""")
                AgentRole.PATCHER -> {
                    capturedPatchPrompt.append(userPrompt)
                    Result.success(
                        """
                        --- a/app/src/main/java/com/demo/Helper.kt
                        +++ b/app/src/main/java/com/demo/Helper.kt
                        @@ -1,5 +1,5 @@
                         package com.demo
                         object Helper {
                        -    val a = errOne
                        +    val a = 1
                             val b = errTwo
                         }
                        """.trimIndent(),
                    )
                }
            }
        }
        val orchestrator = ForgeOrchestrator(
            dao = db.forgeOrchestratorDao(),
            storage = storage,
            router = router,
            compileDispatcher = CompileTransportDispatcher { _, _, _ ->
                OrchestratorCompileResult(
                    success = false,
                    exitCode = 1,
                    rawLog = """
                        e: file:///x/app/src/main/java/com/demo/Helper.kt:3:13 Unresolved reference 'errOne'.
                        e: file:///x/app/src/main/java/com/demo/Helper.kt:4:13 Unresolved reference 'errTwo'.
                    """.trimIndent(),
                    outputApkPath = null,
                )
            },
        )

        val runId = orchestrator.startRunAndJoin(localConfig(enableAutoFix = false, maxRetries = 3))
        val run = db.forgeOrchestratorDao().getRunById(runId)!!
        assertEquals("PAUSED_FOR_REVIEW", run.status)
        assertEquals(0, run.retryCount)

        val diags = orchestrator.state.value.diagnostics
        assertEquals(2, diags.size)
        val diag1 = diags.first { it.message.contains("errOne") }
        orchestrator.sendSelectedDiagnosticsToPatcher(runId, setOf(diag1.stableId()))

        val diagSection = capturedPatchPrompt.toString().substringBefore("CURRENT_FILE")
        assertTrue("Expected errOne in diagnostics section: $diagSection", diagSection.contains("errOne"))
        assertFalse("Did not expect errTwo in diagnostics section: $diagSection", diagSection.contains("errTwo"))

        val patches = db.forgeOrchestratorDao().observePatchesForRun(runId).first()
        assertEquals(1, patches.size)
        assertEquals("PENDING_REVIEW", patches.single().status)
        // File NOT modified yet until acceptPatch
        assertTrue(storage.readProjectFile("ws_orch", "app/src/main/java/com/demo/Helper.kt")!!.contains("errOne"))

        val applied = orchestrator.acceptPatch(patches.single().patchId)
        assertTrue(applied is DiffApplyResult.Applied)
        assertTrue(storage.readProjectFile("ws_orch", "app/src/main/java/com/demo/Helper.kt")!!.contains("val a = 1"))
    }

    @Test
    fun orchestrator_capsRetriesAtMaxAutoFixRetriesAndHandlesPatchApplyFailure() = runTest {
        val patchCalls = AtomicInteger(0)
        val router = ForgeRoleBackendRouter(store, ForgeCloudClient(store)) { role, _, userPrompt, _ ->
            when (role) {
                AgentRole.ARCHITECT -> Result.success(validContractJson())
                AgentRole.BUILDER -> {
                    val path = Regex("""FILE_PATH:\s*(\S+)""").find(userPrompt)?.groupValues?.get(1).orEmpty()
                    when {
                        path.endsWith("AndroidManifest.xml") -> Result.success(
                            """<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application><activity android:name=".MainActivity"><intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter></activity></application></manifest>""",
                        )
                        path.endsWith(".xml") -> Result.success("<resources/>")
                        else -> Result.success("package com.demo\nobject Helper { val x = 1 }")
                    }
                }
                AgentRole.AUDITOR -> Result.success("""{"status":"PASS"}""")
                AgentRole.PATCHER -> {
                    val n = patchCalls.incrementAndGet()
                    Result.success(
                        """
                        --- a/app/src/main/java/com/demo/Helper.kt
                        +++ b/app/src/main/java/com/demo/Helper.kt
                        @@ -1,2 +1,2 @@
                         package com.demo
                        -object Helper { val x = $n }
                        +object Helper { val x = ${n + 1} }
                        """.trimIndent(),
                    )
                }
            }
        }
        val orchestrator = ForgeOrchestrator(
            dao = db.forgeOrchestratorDao(),
            storage = storage,
            router = router,
            compileDispatcher = CompileTransportDispatcher { _, _, _ ->
                OrchestratorCompileResult(false, 1, "e: file:///x/app/src/main/java/com/demo/Helper.kt:2:1 Still broken", null)
            },
        )
        val runId = orchestrator.startRunAndJoin(localConfig(workspaceId = "ws_cap", enableAutoFix = true, maxRetries = 2))
        assertEquals(2, patchCalls.get())
        assertEquals(2, db.forgeOrchestratorDao().getRunById(runId)!!.retryCount)

        // Test invalid diff context marks APPLY_FAILED and pauses cleanly
        val badRouter = ForgeRoleBackendRouter(store, ForgeCloudClient(store)) { role, _, userPrompt, _ ->
            when (role) {
                AgentRole.ARCHITECT -> Result.success(validContractJson())
                AgentRole.BUILDER -> {
                    val path = Regex("""FILE_PATH:\s*(\S+)""").find(userPrompt)?.groupValues?.get(1).orEmpty()
                    when {
                        path.endsWith("AndroidManifest.xml") -> Result.success(
                            """<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application><activity android:name=".MainActivity"><intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter></activity></application></manifest>""",
                        )
                        path.endsWith(".xml") -> Result.success("<resources/>")
                        else -> Result.success("package com.demo\nobject Helper { val z = 9 }")
                    }
                }
                AgentRole.AUDITOR -> Result.success("""{"status":"PASS"}""")
                AgentRole.PATCHER -> Result.success(
                    """
                    --- a/app/src/main/java/com/demo/Helper.kt
                    +++ b/app/src/main/java/com/demo/Helper.kt
                    @@ -1,1 +1,1 @@
                    -does_not_exist
                    +broken
                    """.trimIndent(),
                )
            }
        }
        val badOrch = ForgeOrchestrator(
            dao = db.forgeOrchestratorDao(),
            storage = storage,
            router = badRouter,
            compileDispatcher = CompileTransportDispatcher { _, _, _ ->
                OrchestratorCompileResult(false, 1, "e: file:///x/app/src/main/java/com/demo/Helper.kt:1:1 Bad", null)
            },
        )
        val badRunId = badOrch.startRunAndJoin(localConfig(workspaceId = "ws_bad", enableAutoFix = true, maxRetries = 3))
        assertEquals("PAUSED_FOR_REVIEW", db.forgeOrchestratorDao().getRunById(badRunId)!!.status)
        val badPatches = db.forgeOrchestratorDao().observePatchesForRun(badRunId).first()
        assertTrue("Expected APPLY_FAILED in $badPatches", badPatches.any { it.status == "APPLY_FAILED" })
    }

    @Test
    fun orchestrator_resumesMidWavePreservingTokensAndSkipsDoneFiles() = runTest {
        val generated = mutableListOf<String>()
        val wsId = "ws_resume"
        val contract = ForgeJsonCodec.parseContract(validContractJson()).getOrThrow()
        storage.createWorkspace(wsId, WorkspaceMeta(wsId, "DemoApp", createdAtEpochMs = 1L, updatedAtEpochMs = 1L))
        storage.saveContract(wsId, contract)
        // File 1 exists and DONE; File 2 marked DONE in DB but deleted on disk!
        storage.writeProjectFile(wsId, "app/src/main/java/com/demo/MainActivity.kt", "package com.demo\nclass MainActivity")

        val dao = db.forgeOrchestratorDao()
        dao.upsertRun(
            ForgeRunEntity(
                runId = "run_res",
                workspaceId = wsId,
                projectName = "DemoApp",
                userPrompt = "Resume test",
                currentStage = "BUILDER",
                status = "PAUSED_BY_USER",
                enableAutoFixLoop = true,
                maxAutoFixRetries = 3,
                retryCount = 0,
                roleConfigJson = "{}",
                verifyTransport = VerifyTransport.ON_DEVICE_COMPILER.name,
                signingMode = SigningMode.DEBUG_AUTO.name,
                totalPromptTokens = 500L,
                totalCompletionTokens = 100L,
                estimatedCostUsd = 0.0,
                createdAtEpochMs = 1L,
                updatedAtEpochMs = 2L,
            ),
        )
        dao.upsertCheckpoint(
            ForgeCheckpointEntity("cp_m", "run_res", "ARCHITECT", "manifest", "DONE", "Local", 100, 20, 0.0, "{}", 1L),
        )
        dao.upsertCheckpoint(
            ForgeCheckpointEntity("cp_f1", "run_res", "BUILDER", "file:app/src/main/java/com/demo/MainActivity.kt", "DONE", "Local", 100, 20, 0.0, "{}", 2L),
        )
        dao.upsertCheckpoint(
            ForgeCheckpointEntity("cp_f2", "run_res", "BUILDER", "file:app/src/main/java/com/demo/Helper.kt", "DONE", "Local", 100, 20, 0.0, "{}", 2L),
        )

        val router = ForgeRoleBackendRouter(store, ForgeCloudClient(store)) { role, _, userPrompt, _ ->
            when (role) {
                AgentRole.BUILDER -> {
                    val path = Regex("""FILE_PATH:\s*(\S+)""").find(userPrompt)?.groupValues?.get(1).orEmpty()
                    synchronized(generated) { generated += path }
                    Result.success("package com.demo\nobject Helper")
                }
                AgentRole.AUDITOR -> Result.success("""{"status":"PASS"}""")
                else -> Result.success("")
            }
        }
        val orch = ForgeOrchestrator(
            dao = dao,
            storage = storage,
            router = router,
            compileDispatcher = CompileTransportDispatcher { _, _, _ ->
                OrchestratorCompileResult(true, 0, "OK", "/tmp/res.apk")
            },
        )
        orch.resumeRunAndJoin("run_res")
        val afterResume = dao.getRunById("run_res")!!
        assertFalse("Should skip MainActivity.kt, got=$generated", generated.contains("app/src/main/java/com/demo/MainActivity.kt"))
        assertTrue("Expected Helper.kt in $generated (status=${afterResume.status}, err=${afterResume.lastErrorSummary})", generated.contains("app/src/main/java/com/demo/Helper.kt"))
        assertTrue("Expected tokens > 500, got ${afterResume.totalPromptTokens}", afterResume.totalPromptTokens > 500L)
    }

    @Test
    fun orchestrator_capsCheckpointPayloadAt64KbWhileSavingFullLogOnDisk() = runTest {
        val hugeLog = buildString {
            repeat(3000) {
                append("e: file:///x/app/src/main/java/com/demo/Helper.kt:1:1 line $it padding padding padding padding\n")
            }
        }
        assertTrue(hugeLog.toByteArray().size > 150_000)

        val router = ForgeRoleBackendRouter(store, ForgeCloudClient(store)) { role, _, userPrompt, _ ->
            when (role) {
                AgentRole.ARCHITECT -> Result.success(validContractJson())
                AgentRole.BUILDER -> {
                    val path = Regex("""FILE_PATH:\s*(\S+)""").find(userPrompt)?.groupValues?.get(1).orEmpty()
                    if (path.endsWith("AndroidManifest.xml")) {
                        Result.success("""<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application><activity android:name=".MainActivity"><intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter></activity></application></manifest>""")
                    } else if (path.endsWith(".xml")) {
                        Result.success("<resources/>")
                    } else {
                        Result.success("package com.demo\nclass Stub")
                    }
                }
                AgentRole.AUDITOR -> Result.success("""{"status":"PASS"}""")
                AgentRole.PATCHER -> Result.success("")
            }
        }
        val orch = ForgeOrchestrator(
            dao = db.forgeOrchestratorDao(),
            storage = storage,
            router = router,
            compileDispatcher = CompileTransportDispatcher { _, _, _ ->
                OrchestratorCompileResult(false, 1, hugeLog, null)
            },
        )
        val runId = orch.startRunAndJoin(localConfig(workspaceId = "ws_log", enableAutoFix = false))
        val runObj = db.forgeOrchestratorDao().getRunById(runId)!!
        val allCps = db.forgeOrchestratorDao().getCheckpointsForRun(runId)
        val compileCp = allCps.firstOrNull { it.stage == "COMPILE" }
            ?: error("Missing COMPILE cp; status=${runObj.status}, err=${runObj.lastErrorSummary}, stages=${allCps.map { it.stage }}")
        assertTrue(compileCp.payloadJson.toByteArray(Charsets.UTF_8).size <= 65_536)
        assertEquals(hugeLog, storage.loadBuildErrors("ws_log"))
    }

    @Test
    fun orchestrator_detectsDependencyCycleInBuilderStage() = runTest {
        val router = ForgeRoleBackendRouter(store, ForgeCloudClient(store)) { role, _, _, _ ->
            if (role == AgentRole.ARCHITECT) Result.success(validContractJson(includeCycle = true))
            else Result.success("")
        }
        val orch = ForgeOrchestrator(
            dao = db.forgeOrchestratorDao(),
            storage = storage,
            router = router,
            compileDispatcher = CompileTransportDispatcher { _, _, _ ->
                OrchestratorCompileResult(true, 0, "OK", null)
            },
        )
        val runId = orch.startRunAndJoin(localConfig(workspaceId = "ws_cycle"))
        val run = db.forgeOrchestratorDao().getRunById(runId)!!
        assertEquals("FAILED", run.status)
        assertTrue(run.lastErrorSummary.orEmpty().contains("cycle", ignoreCase = true))
    }
}
