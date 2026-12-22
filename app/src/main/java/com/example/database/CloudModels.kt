package com.example.database

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@Keep
@IgnoreExtraProperties
data class UserProfileDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "",
    val email: String = "",
    val themeMode: String = "LIGHT",
    val preferredLanguage: String = "Auto-Detect",
    val selectedEngineId: String = "",
    val defaultThinkingMode: String = "CRITICAL",
    val defaultPowerStop: String = "DEFAULT",
    val targetFramework: String = "WEB_APP_GAME",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudConversationDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "",
    val lastMessagePreview: String = "",
    val messageCount: Long = 0L,
    val createdAtEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudMessageDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val conversationId: String = "",
    val role: String = "user",
    val content: String = "",
    val timestampEpochMs: Long = 0L,
    val taskCategory: String? = null,
    val routingSummary: String? = null,
    val latencyMs: Long? = null,
    val errorFlag: Boolean = false,
    val thinkingMode: String? = null,
    val ensembleMode: String? = null,
    val tracesJson: String? = null,
    val artifactsJson: String? = null,
    val previewHtml: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudProjectVersionDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val conversationId: String = "",
    val versionNumber: Long = 1L,
    val summary: String = "",
    val filesJson: String = "[]",
    val previewHtml: String? = null,
    val createdAtEpochMs: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)
