package com.example.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversationDao {

    @Query("SELECT * FROM conversations ORDER BY updatedAt DESC")
    fun observeAllConversations(): Flow<List<ConversationEntity>>

    @Query(
        "SELECT * FROM conversations " +
            "WHERE title LIKE '%' || :query || '%' " +
            "OR lastMessagePreview LIKE '%' || :query || '%' " +
            "ORDER BY updatedAt DESC"
    )
    fun searchConversations(query: String): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations ORDER BY updatedAt DESC")
    suspend fun getAllConversationsOnce(): List<ConversationEntity>

    @Query("SELECT * FROM conversations WHERE id = :conversationId LIMIT 1")
    suspend fun getConversationById(conversationId: String): ConversationEntity?

    // Always preserve IGNORE + @Update for ConversationEntity to prevent ForeignKey.CASCADE wiping child messages.
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertConversation(conversation: ConversationEntity)

    @Update
    suspend fun updateConversation(conversation: ConversationEntity)

    @Query("DELETE FROM conversations WHERE id = :conversationId")
    suspend fun deleteConversationById(conversationId: String)

    @Query("DELETE FROM conversations")
    suspend fun deleteAllConversations()

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY timestamp ASC")
    fun observeMessagesForConversation(conversationId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY timestamp ASC")
    suspend fun getMessagesForConversationOnce(conversationId: String): List<MessageEntity>

    @Query("SELECT * FROM messages ORDER BY timestamp ASC")
    suspend fun getAllMessagesOnce(): List<MessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: MessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessages(messages: List<MessageEntity>)

    @Transaction
    suspend fun restoreConversationSnapshot(
        conversation: ConversationEntity,
        messages: List<MessageEntity>
    ) {
        insertConversation(conversation)
        updateConversation(conversation)
        if (messages.isNotEmpty()) {
            insertMessages(messages)
        }
    }

    @Query("DELETE FROM messages WHERE id = :messageId")
    suspend fun deleteMessageById(messageId: String)

    @Query("DELETE FROM messages WHERE conversationId = :conversationId")
    suspend fun deleteMessagesForConversation(conversationId: String)
}

data class ProviderAggregateRow(
    val providerId: String,
    val totalRequests: Int,
    val successfulRequests: Int,
    val failedRequests: Int,
    val rateLimitErrors: Int,
    val avgLatencyMs: Double,
    val totalTokens: Long
)

@Dao
interface UsageDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRecord(record: UsageRecordEntity)

    @Query(
        "SELECT providerId, " +
            "COUNT(*) AS totalRequests, " +
            "SUM(CASE WHEN success = 1 THEN 1 ELSE 0 END) AS successfulRequests, " +
            "SUM(CASE WHEN success = 0 THEN 1 ELSE 0 END) AS failedRequests, " +
            "SUM(CASE WHEN httpStatus = 429 THEN 1 ELSE 0 END) AS rateLimitErrors, " +
            "AVG(CASE WHEN success = 1 THEN latencyMs ELSE NULL END) AS avgLatencyMs, " +
            "SUM(COALESCE(promptTokens, 0) + COALESCE(completionTokens, 0)) AS totalTokens " +
            "FROM usage_records GROUP BY providerId"
    )
    suspend fun getAggregatedUsageByProvider(): List<ProviderAggregateRow>

    @Query("DELETE FROM usage_records")
    suspend fun clearAllUsageRecords()
}

@Dao
interface DeferredTaskDao {

    @Query("SELECT * FROM deferred_tasks ORDER BY createdAtEpochMs DESC")
    fun observeAllTasks(): Flow<List<DeferredTaskEntity>>

    @Query("SELECT * FROM deferred_tasks WHERE status IN ('QUEUED', 'WAITING_FOR_QUOTA_RESET') ORDER BY nextRetryAtEpochMs ASC")
    suspend fun getPendingTasks(): List<DeferredTaskEntity>

    @Query("SELECT * FROM deferred_tasks WHERE blockedProviderId = :providerId AND status IN ('QUEUED', 'WAITING_FOR_QUOTA_RESET') ORDER BY createdAtEpochMs ASC")
    suspend fun getPendingTasksForProvider(providerId: String): List<DeferredTaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTask(task: DeferredTaskEntity)

    @Query("UPDATE deferred_tasks SET status = :status, attemptCount = :attemptCount, nextRetryAtEpochMs = :nextRetryAtEpochMs, lastError = :lastError, updatedAtEpochMs = :updatedAtEpochMs WHERE id = :id")
    suspend fun updateTaskState(
        id: String,
        status: String,
        attemptCount: Int,
        nextRetryAtEpochMs: Long,
        lastError: String?,
        updatedAtEpochMs: Long
    )

    @Query("DELETE FROM deferred_tasks WHERE status IN ('COMPLETED', 'FAILED', 'CANCELLED')")
    suspend fun clearFinishedTasks()
}

@Dao
interface ProjectVersionDao {

    @Query("SELECT * FROM project_versions WHERE conversationId = :conversationId ORDER BY versionNumber DESC")
    fun observeVersionsForConversation(conversationId: String): Flow<List<ProjectVersionEntity>>

    @Query("SELECT * FROM project_versions WHERE conversationId = :conversationId ORDER BY versionNumber DESC")
    suspend fun getVersionsForConversationOnce(conversationId: String): List<ProjectVersionEntity>

    @Query("SELECT * FROM project_versions ORDER BY createdAtEpochMs ASC")
    suspend fun getAllProjectVersionsOnce(): List<ProjectVersionEntity>

    @Query("SELECT COALESCE(MAX(versionNumber), 0) FROM project_versions WHERE conversationId = :conversationId")
    suspend fun getMaxVersionNumber(conversationId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertVersion(version: ProjectVersionEntity)

    @Query("DELETE FROM project_versions WHERE conversationId = :conversationId")
    suspend fun deleteVersionsForConversation(conversationId: String)
}

@Dao
interface GeminiTestReportDao {

    @Query("SELECT * FROM gemini_test_reports ORDER BY createdAtEpochMs DESC")
    fun observeAllReports(): Flow<List<GeminiTestReportEntity>>

    @Query("SELECT * FROM gemini_test_reports WHERE conversationId = :conversationId ORDER BY createdAtEpochMs DESC")
    fun observeReportsForConversation(conversationId: String): Flow<List<GeminiTestReportEntity>>

    @Query("SELECT * FROM gemini_test_reports WHERE id = :reportId LIMIT 1")
    suspend fun getReportById(reportId: String): GeminiTestReportEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReport(report: GeminiTestReportEntity)

    @Query("DELETE FROM gemini_test_reports WHERE id = :reportId")
    suspend fun deleteReportById(reportId: String)
}
