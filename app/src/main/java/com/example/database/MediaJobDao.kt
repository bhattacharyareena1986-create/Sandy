package com.example.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface MediaJobDao {
    @Query("SELECT * FROM media_jobs WHERE mediaType = :mediaType ORDER BY createdAtEpochMs DESC")
    fun observeJobsByType(mediaType: String): Flow<List<MediaJobEntity>>

    @Query("SELECT * FROM media_jobs ORDER BY createdAtEpochMs DESC LIMIT :limit")
    fun observeRecentJobs(limit: Int = 10): Flow<List<MediaJobEntity>>

    @Query("SELECT * FROM media_jobs WHERE id = :id LIMIT 1")
    suspend fun getJobById(id: String): MediaJobEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertJob(job: MediaJobEntity)

    @Query(
        "UPDATE media_jobs SET status = :status, statusMessage = :message, " +
            "progressPercent = CASE WHEN :progress > progressPercent THEN :progress ELSE progressPercent END, " +
            "updatedAtEpochMs = :updatedAt WHERE id = :id"
    )
    suspend fun updateProgress(
        id: String,
        status: String,
        message: String,
        progress: Int,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE media_jobs SET status = 'COMPLETED', statusMessage = :message, " +
            "progressPercent = 100, outputFilePath = :outputPath, thumbnailPath = :thumbnailPath, " +
            "modelUsed = :modelUsed, errorMessage = NULL, updatedAtEpochMs = :updatedAt WHERE id = :id"
    )
    suspend fun markCompleted(
        id: String,
        outputPath: String,
        thumbnailPath: String?,
        modelUsed: String,
        message: String = "Completed",
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE media_jobs SET status = 'FAILED', statusMessage = :message, " +
            "errorMessage = :error, updatedAtEpochMs = :updatedAt WHERE id = :id"
    )
    suspend fun markFailed(
        id: String,
        message: String,
        error: String,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM media_jobs WHERE id = :id")
    suspend fun deleteById(id: String)
}
