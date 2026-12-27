package com.chumpautomation.forgepal.theforge

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.ForgePalApp
import com.example.data.local.ForgePalDatabase
import com.example.data.local.entity.ForgeCheckpointEntity
import com.example.data.local.entity.ForgePatchEntity
import com.example.data.local.entity.ForgeRunEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ForgeDatabaseMigrationTest {

    @Test
    fun migration4To5_preservesExistingTablesAndCreatesForgeTablesWithCascade() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_4_5_test_${System.currentTimeMillis()}.db"
        val callback = object : SupportSQLiteOpenHelper.Callback(4) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS personas (
                        id TEXT NOT NULL PRIMARY KEY,
                        name TEXT NOT NULL,
                        contextLength INTEGER NOT NULL DEFAULT 4096
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "INSERT INTO personas (id, name, contextLength) VALUES ('p1', 'Architect', 8192)",
                )
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(callback)
                .build(),
        )
        val db = helper.writableDatabase
        db.execSQL("PRAGMA foreign_keys=ON")

        ForgePalDatabase.MIGRATION_4_5.migrate(db)

        // Existing table data preserved
        db.query("SELECT id, name, contextLength FROM personas WHERE id = 'p1'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Architect", cursor.getString(1))
            assertEquals(8192, cursor.getInt(2))
        }

        // Verify new tables exist and foreign key cascade works
        db.execSQL(
            """
            INSERT INTO forge_runs (
                runId, workspaceId, projectName, userPrompt, currentStage, status,
                enableAutoFixLoop, maxAutoFixRetries, retryCount, roleConfigJson,
                verifyTransport, signingMode, totalPromptTokens, totalCompletionTokens,
                estimatedCostUsd, outputApkPath, lastErrorSummary, createdAtEpochMs, updatedAtEpochMs
            ) VALUES (
                'run_1', 'ws_1', 'Demo', 'Build app', 'ARCHITECT', 'RUNNING',
                1, 3, 0, '{}',
                'ON_DEVICE_COMPILER', 'DEBUG_AUTO', 10, 20,
                0.01, NULL, NULL, 1000, 1000
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            INSERT INTO forge_stage_checkpoints (
                checkpointId, runId, stage, stepKey, status, backendLabel,
                promptTokens, completionTokens, estimatedCostUsd, payloadJson, updatedAtEpochMs
            ) VALUES (
                'cp_1', 'run_1', 'ARCHITECT', 'manifest', 'DONE', 'Local GGUF',
                10, 20, 0.01, '{}', 1000
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            INSERT INTO forge_patches (
                patchId, runId, attemptNumber, targetFilePath, unifiedDiff,
                rationale, diagnosticsJson, status, createdAtEpochMs, resolvedAtEpochMs
            ) VALUES (
                'patch_1', 'run_1', 1, 'app/src/main/java/Main.kt', '@@ -1 +1 @@',
                'Fix import', '[]', 'PENDING_REVIEW', 1000, NULL
            )
            """.trimIndent(),
        )

        db.execSQL("DELETE FROM forge_runs WHERE runId = 'run_1'")
        db.query("SELECT COUNT(*) FROM forge_stage_checkpoints").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
        }
        db.query("SELECT COUNT(*) FROM forge_patches").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
        }

        helper.close()
        context.deleteDatabase(dbName)

        // Verify Room v5 DAO CRUD + cascade delete
        val roomDb = Room.inMemoryDatabaseBuilder(context, ForgePalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = roomDb.forgeOrchestratorDao()
            val run = ForgeRunEntity(
                runId = "r1",
                workspaceId = "ws1",
                projectName = "Weather",
                userPrompt = "Make weather app",
                currentStage = "ARCHITECT",
                status = "RUNNING",
                enableAutoFixLoop = true,
                maxAutoFixRetries = 3,
                retryCount = 0,
                roleConfigJson = "{}",
                verifyTransport = "ON_DEVICE_COMPILER",
                signingMode = "DEBUG_AUTO",
                totalPromptTokens = 5,
                totalCompletionTokens = 15,
                estimatedCostUsd = 0.02,
                outputApkPath = null,
                lastErrorSummary = null,
                createdAtEpochMs = 1L,
                updatedAtEpochMs = 2L,
            )
            dao.upsertRun(run)
            assertNotNull(dao.getRunById("r1"))
            assertEquals(1, dao.observeRunsForWorkspace("ws1").first().size)

            dao.upsertCheckpoint(
                ForgeCheckpointEntity(
                    checkpointId = "cp1",
                    runId = "r1",
                    stage = "ARCHITECT",
                    stepKey = "manifest",
                    status = "DONE",
                    backendLabel = "Local",
                    promptTokens = 5,
                    completionTokens = 15,
                    estimatedCostUsd = 0.02,
                    payloadJson = "{}",
                    updatedAtEpochMs = 2L,
                ),
            )
            assertEquals(1, dao.getCheckpointsForRun("r1").size)

            dao.upsertPatch(
                ForgePatchEntity(
                    patchId = "p1",
                    runId = "r1",
                    attemptNumber = 1,
                    targetFilePath = "Main.kt",
                    unifiedDiff = "--- a/Main.kt\n+++ b/Main.kt\n",
                    rationale = "Fix typo",
                    diagnosticsJson = "[]",
                    status = "PENDING_REVIEW",
                    createdAtEpochMs = 2L,
                    resolvedAtEpochMs = null,
                ),
            )
            dao.updatePatchStatus("p1", "ACCEPTED", 5L)
            assertEquals("ACCEPTED", dao.observePatchesForRun("r1").first().single().status)

            dao.deleteRun("r1")
            assertEquals(0, dao.getCheckpointsForRun("r1").size)
            assertEquals(0, dao.observePatchesForRun("r1").first().size)
        } finally {
            roomDb.close()
        }
    }

    @Test
    fun forgeContracts_backwardsCompatibleDefaultsAndStableDiagnosticId() {
        val legacyJson = """
            {
              "schemaVersion": 1,
              "projectName": "LegacyApp",
              "projectType": "ANDROID",
              "packageOrModuleRoot": "com.example.legacy",
              "buildSystem": "GRADLE_KTS",
              "buildCommand": "./gradlew assembleDebug",
              "entryPointFile": "app/src/main/java/com/example/legacy/MainActivity.kt",
              "dependencies": [],
              "files": [
                {
                  "path": "app/src/main/java/com/example/legacy/MainActivity.kt",
                  "purpose": "Main screen"
                }
              ]
            }
        """.trimIndent()

        val contract = ForgeJsonCodec.parseContract(legacyJson).getOrThrow()
        assertEquals(26, contract.minSdk)
        assertEquals(36, contract.targetSdk)
        assertEquals(null, contract.applicationId)
        assertTrue(contract.composeEnabled)
        assertTrue(VerificationTransport.entries.contains(VerificationTransport.ON_DEVICE_COMPILER))
        assertTrue(VerificationTransport.entries.contains(VerificationTransport.BYO_REMOTE_SANDBOX))

        val d1: CompilerDiagnostic = CompilerErrorDiagnostic(
            filePath = "app/src/main/java/Main.kt",
            line = 12,
            column = 5,
            severity = "error",
            message = "Unresolved reference: Foo",
            rawLine = "e: Main.kt:12:5 Unresolved reference: Foo",
        )
        val d2 = d1.copy()
        val d3 = d1.copy(line = 13)
        assertEquals(d1.stableId(), d2.stableId())
        assertNotEquals(d1.stableId(), d3.stableId())
    }

    @Test
    fun processNameGuard_detectsCompilerSuffix() {
        assertTrue(ForgePalApp.isCompilerProcessName("com.aistudio.forgepal.xkmrqv:compiler"))
        assertFalse(ForgePalApp.isCompilerProcessName("com.aistudio.forgepal.xkmrqv"))
        assertFalse(ForgePalApp.isCompilerProcessName(null))
    }
}
