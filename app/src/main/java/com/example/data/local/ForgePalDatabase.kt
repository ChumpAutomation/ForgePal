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
import com.example.data.local.dao.PersonaKnowledgeDao
import com.example.data.local.dao.PolicyRuleDao
import com.example.data.local.entity.AuditLogEntity
import com.example.data.local.entity.ChatMessageEntity
import com.example.data.local.entity.ChatSessionEntity
import com.example.data.local.entity.ForgeCheckpointEntity
import com.example.data.local.entity.ForgePatchEntity
import com.example.data.local.entity.ForgeRunEntity
import com.example.data.local.entity.ModelEntity
import com.example.data.local.entity.PersonaChunkEntity
import com.example.data.local.entity.PersonaDocumentEntity
import com.example.data.local.entity.PersonaEntity
import com.example.data.local.entity.PersonaToolBindingEntity
import com.example.data.local.entity.PolicyRuleEntity
import com.example.data.local.entity.QuickNoteEntity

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
        PersonaDocumentEntity::class,
        PersonaChunkEntity::class,
        PersonaToolBindingEntity::class,
        QuickNoteEntity::class,
    ],
    version = 6,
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
    abstract fun personaKnowledgeDao(): PersonaKnowledgeDao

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

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE personas ADD COLUMN category TEXT NOT NULL DEFAULT 'Everyday Helpers'")
                db.execSQL("ALTER TABLE personas ADD COLUMN isSpicy18Plus INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE personas ADD COLUMN allowOutsideFetch INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE personas ADD COLUMN outsideFetchMode TEXT NOT NULL DEFAULT 'OFF'")
                db.execSQL("ALTER TABLE personas ADD COLUMN boundToolsJson TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE personas ADD COLUMN toneSarcasm REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE personas ADD COLUMN toneVerbosity REAL NOT NULL DEFAULT 0.5")
                db.execSQL("ALTER TABLE personas ADD COLUMN toneChaos REAL NOT NULL DEFAULT 0.0")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS persona_documents (
                        docId TEXT NOT NULL PRIMARY KEY,
                        personaId TEXT NOT NULL,
                        displayName TEXT NOT NULL,
                        localFilePath TEXT NOT NULL,
                        sha256 TEXT NOT NULL,
                        pageCount INTEGER NOT NULL,
                        chunkCount INTEGER NOT NULL,
                        status TEXT NOT NULL,
                        errorMessage TEXT,
                        addedAtEpochMs INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_persona_documents_personaId ON persona_documents(personaId)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS persona_doc_chunks (
                        chunkId TEXT NOT NULL PRIMARY KEY,
                        docId TEXT NOT NULL,
                        personaId TEXT NOT NULL,
                        pageNumber INTEGER NOT NULL,
                        sectionHeading TEXT NOT NULL,
                        content TEXT NOT NULL,
                        FOREIGN KEY(docId) REFERENCES persona_documents(docId) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_persona_doc_chunks_docId ON persona_doc_chunks(docId)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_persona_doc_chunks_personaId ON persona_doc_chunks(personaId)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS persona_tool_bindings (
                        bindingId TEXT NOT NULL PRIMARY KEY,
                        personaId TEXT NOT NULL,
                        toolId TEXT NOT NULL,
                        displayName TEXT NOT NULL,
                        kind TEXT NOT NULL,
                        uriOrUrlTemplate TEXT NOT NULL,
                        encryptedHeadersJson TEXT NOT NULL,
                        permissionMode TEXT NOT NULL,
                        enabled INTEGER NOT NULL,
                        createdAtEpochMs INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_persona_tool_bindings_personaId ON persona_tool_bindings(personaId)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS everyday_quick_notes (
                        noteId TEXT NOT NULL PRIMARY KEY,
                        title TEXT NOT NULL,
                        content TEXT NOT NULL,
                        sourceLabel TEXT NOT NULL,
                        createdAtEpochMs INTEGER NOT NULL,
                        updatedAtEpochMs INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_everyday_quick_notes_createdAtEpochMs ON everyday_quick_notes(createdAtEpochMs)",
                )

                ensureFts5VirtualTable(db)
            }
        }

        @Volatile
        var isFts5Supported: Boolean = false

        fun ensureFts5VirtualTable(db: SupportSQLiteDatabase) {
            var existingSql: String? = null
            runCatching {
                db.query(
                    "SELECT sql FROM sqlite_master WHERE type='table' AND name='persona_doc_chunks_fts'",
                ).use { cursor ->
                    if (cursor.moveToFirst()) {
                        existingSql = cursor.getString(0)
                    }
                }
            }
            val existing = existingSql
            if (!existing.isNullOrBlank()) {
                isFts5Supported = existing.contains("fts5", ignoreCase = true)
            } else {
                isFts5Supported = try {
                    db.execSQL(
                        """
                        CREATE VIRTUAL TABLE IF NOT EXISTS persona_doc_chunks_fts USING fts5(
                            chunkId UNINDEXED,
                            documentId UNINDEXED,
                            personaId UNINDEXED,
                            pageNumber UNINDEXED,
                            sectionHeading,
                            content
                        )
                        """.trimIndent(),
                    )
                    true
                } catch (_: android.database.sqlite.SQLiteException) {
                    try {
                        db.execSQL(
                            """
                            CREATE VIRTUAL TABLE IF NOT EXISTS persona_doc_chunks_fts USING fts4(
                                chunkId,
                                documentId,
                                personaId,
                                pageNumber,
                                sectionHeading,
                                content,
                                notindexed=chunkId,
                                notindexed=documentId,
                                notindexed=personaId,
                                notindexed=pageNumber
                            )
                            """.trimIndent(),
                        )
                    } catch (_: android.database.sqlite.SQLiteException) {
                        db.execSQL(
                            """
                            CREATE VIRTUAL TABLE IF NOT EXISTS persona_doc_chunks_fts USING fts4(
                                chunkId,
                                documentId,
                                personaId,
                                pageNumber,
                                sectionHeading,
                                content
                            )
                            """.trimIndent(),
                        )
                    }
                    false
                }
            }
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS trg_persona_doc_chunks_ai
                AFTER INSERT ON persona_doc_chunks
                BEGIN
                    INSERT INTO persona_doc_chunks_fts(chunkId, documentId, personaId, pageNumber, sectionHeading, content)
                    VALUES (new.chunkId, new.docId, new.personaId, new.pageNumber, new.sectionHeading, new.content);
                END
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS trg_persona_doc_chunks_ad
                AFTER DELETE ON persona_doc_chunks
                BEGIN
                    DELETE FROM persona_doc_chunks_fts WHERE chunkId = old.chunkId;
                END
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS trg_persona_doc_chunks_au
                AFTER UPDATE ON persona_doc_chunks
                BEGIN
                    DELETE FROM persona_doc_chunks_fts WHERE chunkId = old.chunkId;
                    INSERT INTO persona_doc_chunks_fts(chunkId, documentId, personaId, pageNumber, sectionHeading, content)
                    VALUES (new.chunkId, new.docId, new.personaId, new.pageNumber, new.sectionHeading, new.content);
                END
                """.trimIndent(),
            )
        }

        val FTS5_CALLBACK = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                ensureFts5VirtualTable(db)
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                ensureFts5VirtualTable(db)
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
                    .addMigrations(
                        MIGRATION_1_2,
                        MIGRATION_2_3,
                        MIGRATION_3_4,
                        MIGRATION_4_5,
                        MIGRATION_5_6,
                    )
                    .addCallback(FTS5_CALLBACK)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
