package com.example.database

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "media_jobs",
    indices = [
        Index(value = ["mediaType", "createdAtEpochMs"]),
        Index(value = ["status"])
    ]
)
data class MediaJobEntity(
    @PrimaryKey val id: String,
    val mediaType: String,           // "IMAGE" or "VIDEO"
    val engineMode: String,          // "CF_FLUX_FREE", "BYOK_IMAGE", "STORYBOARD_FREE", "NEURAL_BYOK_VIDEO"
    val prompt: String,
    val stylePreset: String = "",
    val aspectRatio: String = "1:1", // "1:1", "16:9", "9:16", "4:3"
    val durationSeconds: Int = 0,
    val status: String,              // "QUEUED", "SCRIPTING", "GENERATING_FRAMES", "SYNTHESIZING_AUDIO", "RENDERING_MP4", "COMPLETED", "FAILED"
    val statusMessage: String = "",
    val progressPercent: Int = 0,
    val outputFilePath: String? = null,
    val thumbnailPath: String? = null,
    val referenceImagePath: String? = null,
    val modelUsed: String = "",
    val errorMessage: String? = null,
    val workRequestId: String? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val updatedAtEpochMs: Long = System.currentTimeMillis()
) {
    val isActive: Boolean
        get() = status !in setOf("COMPLETED", "FAILED")
}
