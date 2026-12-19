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
        ProjectVersionEntity::class,
        GeminiTestReportEntity::class
    ],
    version = 4,
    exportSchema = false
)
abstract class SuperMixedDatabase : RoomDatabase() {
    abstract fun conversationDao(): ConversationDao
    abstract fun usageDao(): UsageDao
    abstract fun deferredTaskDao(): DeferredTaskDao
    abstract fun projectVersionDao(): ProjectVersionDao
    abstract fun geminiTestReportDao(): GeminiTestReportDao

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

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS gemini_test_reports (
                        id TEXT NOT NULL PRIMARY KEY,
                        conversationId TEXT NOT NULL,
                        projectTitle TEXT NOT NULL,
                        createdAtEpochMs INTEGER NOT NULL,
                        overallPassed INTEGER NOT NULL,
                        staticIssuesCount INTEGER NOT NULL,
                        runtimeErrorsCount INTEGER NOT NULL,
                        averageFps REAL NOT NULL,
                        minFps REAL NOT NULL,
                        maxFps REAL NOT NULL,
                        reportMarkdown TEXT NOT NULL,
                        zipBundlePath TEXT,
                        videoPath TEXT,
                        videoStatusNote TEXT NOT NULL,
                        liveLinkUrl TEXT
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_gemini_test_reports_conversationId_createdAtEpochMs " +
                        "ON gemini_test_reports (conversationId, createdAtEpochMs)"
                )
            }
        }

        @Volatile
        private var INSTANCE: SuperMixedDatabase? = null

        @Volatile
        var isUsingFallbackInMemoryDb: Boolean = false
            private set

        @Volatile
        var databaseFallbackReason: String? = null
            private set

        fun getInstance(context: Context): SuperMixedDatabase {
            val appContext = context.applicationContext
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: run {
                    val diskDb = runCatching {
                        Room.databaseBuilder(
                            appContext,
                            SuperMixedDatabase::class.java,
                            "super_mixed_multi_model.db"
                        )
                            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                            .fallbackToDestructiveMigration(dropAllTables = true)
                            .build()
                    }
                    diskDb.getOrElse { err ->
                        android.util.Log.e("SuperMixedDatabase", "Disk DB init failed; falling back to in-memory Room DB", err)
                        isUsingFallbackInMemoryDb = true
                        databaseFallbackReason = err.localizedMessage ?: err::class.java.simpleName
                        Room.inMemoryDatabaseBuilder(
                            appContext,
                            SuperMixedDatabase::class.java
                        )
                            .fallbackToDestructiveMigration(dropAllTables = true)
                            .build()
                    }.also { INSTANCE = it }
                }
            }
        }
    }
}
