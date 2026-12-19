package com.example.database

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val lastMessagePreview: String,
    val messageCount: Int
)

@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversationId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["conversationId"])]
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val role: String, // "user" or "assistant"
    val content: String,
    val timestamp: Long,
    val taskCategory: String? = null,
    val routingSummary: String? = null,
    val latencyMs: Long? = null,
    val isError: Boolean = false,
    val attachmentUri: String? = null,
    val thinkingMode: String? = null,
    val ensembleMode: String? = null,
    val tracesJson: String? = null,
    val artifactsJson: String? = null,
    val previewHtml: String? = null,
    val modelDisplayName: String? = null,
    val terminalState: String? = null,
    val stepsJson: String? = null,
    val activityEventsJson: String? = null
)

@Entity(tableName = "usage_records")
data class UsageRecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val providerId: String,
    val modelId: String,
    val taskCategory: String,
    val success: Boolean,
    val httpStatus: Int?,
    val latencyMs: Long,
    val promptTokens: Int?,
    val completionTokens: Int?,
    val timestamp: Long
)

@Entity(
    tableName = "deferred_tasks",
    indices = [Index(value = ["status", "nextRetryAtEpochMs"])]
)
data class DeferredTaskEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val prompt: String,
    val selectedEngineId: String,
    val thinkingMode: String,
    val blockedProviderId: String,
    val exhaustionType: String,
    val nextRetryAtEpochMs: Long,
    val attemptCount: Int,
    val maxAttempts: Int,
    val status: String, // "QUEUED" | "WAITING_FOR_QUOTA_RESET" | "COMPLETED" | "FAILED" | "CANCELLED"
    val lastError: String? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "project_versions",
    indices = [Index(value = ["conversationId", "versionNumber"])]
)
data class ProjectVersionEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val versionNumber: Int,
    val summary: String,
    val filesJson: String,
    val previewHtml: String? = null,
    val createdAtEpochMs: Long
)

@Entity(
    tableName = "gemini_test_reports",
    indices = [Index(value = ["conversationId", "createdAtEpochMs"])]
)
data class GeminiTestReportEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val projectTitle: String,
    val createdAtEpochMs: Long,
    val overallPassed: Boolean,
    val staticIssuesCount: Int,
    val runtimeErrorsCount: Int,
    val averageFps: Double,
    val minFps: Double,
    val maxFps: Double,
    val reportMarkdown: String,
    val zipBundlePath: String? = null,
    val videoPath: String? = null,
    val videoStatusNote: String,
    val liveLinkUrl: String? = null
)
