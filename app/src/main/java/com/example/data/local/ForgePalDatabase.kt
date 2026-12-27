package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.local.dao.AuditLogDao
import com.example.data.local.dao.ChatDao
import com.example.data.local.dao.ForgeOrchestratorDao
import com.example.data.local.dao.ModelDao
import com.example.data.local.dao.PersonaDao
import com.example.data.local.dao.PolicyRuleDao
import com.example.data.local.entity.AuditLogEntity
import com.example.data.local.entity.ChatMessageEntity
import com.example.data.local.entity.ChatSessionEntity
import com.example.data.local.entity.ForgeCheckpointEntity
import com.example.data.local.entity.ForgePatchEntity
import com.example.data.local.entity.ForgeRunEntity
import com.example.data.local.entity.ModelEntity
import com.example.data.local.entity.PersonaEntity
import com.example.data.local.entity.PolicyRuleEntity

@Database(
    entities = [
        ModelEntity::class,
        PersonaEntity::class,
        ChatSessionEntity::class,
        ChatMessageEntity::class,
        AuditLogEntity::class,
        PolicyRuleEntity::class,
        ForgeRunEntity::class,
        ForgeCheckpointEntity::class,
        ForgePatchEntity::class,
    ],
    version = 5,
    exportSchema = false,
)
@TypeConverters(ForgePalConverters::class)
abstract class ForgePalDatabase : RoomDatabase() {
    abstract fun modelDao(): ModelDao
    abstract fun personaDao(): PersonaDao
    abstract fun chatDao(): ChatDao
    abstract fun auditLogDao(): AuditLogDao
    abstract fun policyRuleDao(): PolicyRuleDao
    abstract fun forgeOrchestratorDao(): ForgeOrchestratorDao

    companion object {
        const val DATABASE_NAME = "forgepal.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE personas ADD COLUMN isAirGapped INTEGER NOT NULL DEFAULT 0",
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS policy_rules (
                        toolName TEXT NOT NULL PRIMARY KEY,
                        displayName TEXT NOT NULL,
                        description TEXT NOT NULL,
                        actionMode TEXT NOT NULL,
                        allowedPatternsJson TEXT NOT NULL,
                        maxCallsPerTurn INTEGER NOT NULL,
                        requireSemanticJudge INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE personas ADD COLUMN contextLength INTEGER NOT NULL DEFAULT 4096",
                )
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS forge_runs (
                        runId TEXT NOT NULL PRIMARY KEY,
                        workspaceId TEXT NOT NULL,
                        projectName TEXT NOT NULL,
                        userPrompt TEXT NOT NULL,
                        currentStage TEXT NOT NULL,
                        status TEXT NOT NULL,
                        enableAutoFixLoop INTEGER NOT NULL,
                        maxAutoFixRetries INTEGER NOT NULL,
                        retryCount INTEGER NOT NULL,
                        roleConfigJson TEXT NOT NULL,
                        verifyTransport TEXT NOT NULL,
                        signingMode TEXT NOT NULL,
                        totalPromptTokens INTEGER NOT NULL,
                        totalCompletionTokens INTEGER NOT NULL,
                        estimatedCostUsd REAL NOT NULL,
                        outputApkPath TEXT,
                        lastErrorSummary TEXT,
                        createdAtEpochMs INTEGER NOT NULL,
                        updatedAtEpochMs INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_forge_runs_workspaceId ON forge_runs(workspaceId)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS forge_stage_checkpoints (
                        checkpointId TEXT NOT NULL PRIMARY KEY,
                        runId TEXT NOT NULL,
                        stage TEXT NOT NULL,
                        stepKey TEXT NOT NULL,
                        status TEXT NOT NULL,
                        backendLabel TEXT NOT NULL,
                        promptTokens INTEGER NOT NULL,
                        completionTokens INTEGER NOT NULL,
                        estimatedCostUsd REAL NOT NULL,
                        payloadJson TEXT NOT NULL,
                        updatedAtEpochMs INTEGER NOT NULL,
                        FOREIGN KEY(runId) REFERENCES forge_runs(runId) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_forge_stage_checkpoints_runId ON forge_stage_checkpoints(runId)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_forge_stage_checkpoints_runId_stage_stepKey ON forge_stage_checkpoints(runId, stage, stepKey)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS forge_patches (
                        patchId TEXT NOT NULL PRIMARY KEY,
                        runId TEXT NOT NULL,
                        attemptNumber INTEGER NOT NULL,
                        targetFilePath TEXT NOT NULL,
                        unifiedDiff TEXT NOT NULL,
                        rationale TEXT NOT NULL,
                        diagnosticsJson TEXT NOT NULL,
                        status TEXT NOT NULL,
                        createdAtEpochMs INTEGER NOT NULL,
                        resolvedAtEpochMs INTEGER,
                        FOREIGN KEY(runId) REFERENCES forge_runs(runId) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_forge_patches_runId ON forge_patches(runId)",
                )
            }
        }

        @Volatile
        private var instance: ForgePalDatabase? = null

        fun getInstance(context: Context): ForgePalDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    ForgePalDatabase::class.java,
                    DATABASE_NAME,
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
