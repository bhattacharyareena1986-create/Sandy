package com.example.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ConversationEntity::class,
        MessageEntity::class,
        UsageRecordEntity::class,
        DeferredTaskEntity::class,
        ProjectVersionEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class SuperMixedDatabase : RoomDatabase() {
    abstract fun conversationDao(): ConversationDao
    abstract fun usageDao(): UsageDao
    abstract fun deferredTaskDao(): DeferredTaskDao
    abstract fun projectVersionDao(): ProjectVersionDao

    companion object {
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN thinkingMode TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN ensembleMode TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN tracesJson TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN artifactsJson TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN previewHtml TEXT")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS deferred_tasks (
                        id TEXT NOT NULL PRIMARY KEY,
                        conversationId TEXT NOT NULL,
                        prompt TEXT NOT NULL,
                        selectedEngineId TEXT NOT NULL,
                        thinkingMode TEXT NOT NULL,
                        blockedProviderId TEXT NOT NULL,
                        exhaustionType TEXT NOT NULL,
                        nextRetryAtEpochMs INTEGER NOT NULL,
                        attemptCount INTEGER NOT NULL,
                        maxAttempts INTEGER NOT NULL,
                        status TEXT NOT NULL,
                        lastError TEXT,
                        createdAtEpochMs INTEGER NOT NULL,
                        updatedAtEpochMs INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_deferred_tasks_status_nextRetryAtEpochMs " +
                        "ON deferred_tasks (status, nextRetryAtEpochMs)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS project_versions (
                        id TEXT NOT NULL PRIMARY KEY,
                        conversationId TEXT NOT NULL,
                        versionNumber INTEGER NOT NULL,
                        summary TEXT NOT NULL,
                        filesJson TEXT NOT NULL,
                        previewHtml TEXT,
                        createdAtEpochMs INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_project_versions_conversationId_versionNumber " +
                        "ON project_versions (conversationId, versionNumber)"
                )
            }
        }

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN modelDisplayName TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN terminalState TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN stepsJson TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN activityEventsJson TEXT")
            }
        }

        @Volatile
        private var INSTANCE: SuperMixedDatabase? = null

        fun getInstance(context: Context): SuperMixedDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    SuperMixedDatabase::class.java,
                    "super_mixed_multi_model.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
