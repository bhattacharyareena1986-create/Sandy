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
 * Persistent personal memory bank entry storing durable user facts
 * (name, preferred language, tone, goals) locally across sessions.
 */
@Entity(
    tableName = "user_memories",
    indices = [Index(value = ["memoryKey"], unique = true)]
)
data class UserMemoryEntity(
    @PrimaryKey val id: String,
    val memoryKey: String,
    val category: String,
    val value: String,
    val sourceSnippet: String,
    val updatedAtEpochMs: Long
)

@Dao
interface UserMemoryDao {

    @Query("SELECT * FROM user_memories ORDER BY updatedAtEpochMs DESC")
    fun observeAllMemories(): Flow<List<UserMemoryEntity>>

    @Query("SELECT * FROM user_memories ORDER BY updatedAtEpochMs DESC")
    suspend fun getAllMemoriesOnce(): List<UserMemoryEntity>

    @Query("SELECT * FROM user_memories WHERE memoryKey = :key LIMIT 1")
    suspend fun getByKey(key: String): UserMemoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(memory: UserMemoryEntity)

    @Query("DELETE FROM user_memories WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM user_memories")
    suspend fun clearAll()
}
