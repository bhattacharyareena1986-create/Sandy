package com.example.database

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * Persistent local Room ledger of completed CHRONOS APEX-V videos stored in app private filesDir.
 */
@Entity(
    tableName = "video_history",
    indices = [Index(value = ["createdAtEpochMs"])]
)
data class VideoHistoryEntity(
    @PrimaryKey val id: String,
    val title: String,
    val prompt: String,
    val genre: String,
    val aspectRatio: String,
    val targetDurationMs: Long,
    val actualDurationMs: Long,
    val filePath: String,
    val modelBadge: String,
    val chaptersCount: Int = 1,
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

@Dao
interface VideoHistoryDao {
    @Query("SELECT * FROM video_history ORDER BY createdAtEpochMs DESC")
    fun observeAllVideos(): Flow<List<VideoHistoryEntity>>

    @Query("SELECT * FROM video_history ORDER BY createdAtEpochMs DESC")
    suspend fun getAllVideosOnce(): List<VideoHistoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(video: VideoHistoryEntity)

    @Query("DELETE FROM video_history WHERE id = :id")
    suspend fun deleteById(id: String)
}
