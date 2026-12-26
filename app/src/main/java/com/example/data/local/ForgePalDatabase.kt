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
import com.example.data.local.dao.ModelDao
import com.example.data.local.dao.PersonaDao
import com.example.data.local.dao.PolicyRuleDao
import com.example.data.local.entity.AuditLogEntity
import com.example.data.local.entity.ChatMessageEntity
import com.example.data.local.entity.ChatSessionEntity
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
    ],
    version = 4,
    exportSchema = false,
)
@TypeConverters(ForgePalConverters::class)
abstract class ForgePalDatabase : RoomDatabase() {
    abstract fun modelDao(): ModelDao
    abstract fun personaDao(): PersonaDao
    abstract fun chatDao(): ChatDao
    abstract fun auditLogDao(): AuditLogDao
    abstract fun policyRuleDao(): PolicyRuleDao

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

        @Volatile
        private var instance: ForgePalDatabase? = null

        fun getInstance(context: Context): ForgePalDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    ForgePalDatabase::class.java,
                    DATABASE_NAME,
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
