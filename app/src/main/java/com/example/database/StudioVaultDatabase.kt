package com.example.database

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.sqrt

@Entity(
    tableName = "studio_drafts",
    indices = [Index(value = ["studioType", "updatedAtEpochMs"])]
)
data class StudioDraftEntity(
    @PrimaryKey val id: String,
    val studioType: String,
    val prompt: String,
    val configJson: String,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "studio_preset_packs",
    indices = [Index(value = ["category", "createdAtEpochMs"])]
)
data class StudioPresetPackEntity(
    @PrimaryKey val id: String,
    val name: String,
    val category: String,
    val description: String,
    val promptPrefix: String,
    val negativePrompt: String,
    val brandHexCsv: String,
    val lutPreset: String,
    val cameraRig: String,
    val characterSeedNote: String,
    val isBuiltIn: Boolean,
    val createdAtEpochMs: Long
) {
    fun brandHexList(): List<String> =
        brandHexCsv.split(",").map { it.trim() }.filter { it.startsWith("#") && it.length in 7..9 }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("category", category)
        put("description", description)
        put("prompt_prefix", promptPrefix)
        put("negative_prompt", negativePrompt)
        put("brand_hex_csv", brandHexCsv)
        put("lut_preset", lutPreset)
        put("camera_rig", cameraRig)
        put("character_seed_note", characterSeedNote)
        put("is_built_in", isBuiltIn)
        put("created_at_epoch_ms", createdAtEpochMs)
    }

    companion object {
        fun fromJson(obj: JSONObject): StudioPresetPackEntity = StudioPresetPackEntity(
            id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
            name = obj.optString("name", "Custom Pack").trim().ifBlank { "Custom Pack" },
            category = obj.optString("category", "HYBRID").trim().ifBlank { "HYBRID" },
            description = obj.optString("description", "").trim(),
            promptPrefix = obj.optString("prompt_prefix", "").trim(),
            negativePrompt = obj.optString("negative_prompt", "").trim(),
            brandHexCsv = obj.optString("brand_hex_csv", "").trim(),
            lutPreset = obj.optString("lut_preset", "NATURAL").trim().ifBlank { "NATURAL" },
            cameraRig = obj.optString("camera_rig", "DOLLY_IN").trim().ifBlank { "DOLLY_IN" },
            characterSeedNote = obj.optString("character_seed_note", "").trim(),
            isBuiltIn = false,
            createdAtEpochMs = obj.optLong("created_at_epoch_ms", System.currentTimeMillis())
        )
    }
}

@Entity(
    tableName = "visual_embeddings",
    indices = [Index(value = ["createdAtEpochMs"])]
)
data class VisualEmbeddingEntity(
    @PrimaryKey val jobId: String,
    val prompt: String,
    val imagePath: String,
    val embeddingBytes: ByteArray,
    val createdAtEpochMs: Long
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VisualEmbeddingEntity) return false
        return jobId == other.jobId &&
            prompt == other.prompt &&
            imagePath == other.imagePath &&
            embeddingBytes.contentEquals(other.embeddingBytes) &&
            createdAtEpochMs == other.createdAtEpochMs
    }

    override fun hashCode(): Int {
        var result = jobId.hashCode()
        result = 31 * result + prompt.hashCode()
        result = 31 * result + imagePath.hashCode()
        result = 31 * result + embeddingBytes.contentHashCode()
        result = 31 * result + createdAtEpochMs.hashCode()
        return result
    }
}

@Dao
interface StudioDraftDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(draft: StudioDraftEntity)

    @Query("SELECT * FROM studio_drafts WHERE studioType = :studioType ORDER BY updatedAtEpochMs DESC LIMIT 1")
    suspend fun getLatestForStudio(studioType: String): StudioDraftEntity?

    @Query("SELECT * FROM studio_drafts WHERE studioType = :studioType ORDER BY updatedAtEpochMs DESC LIMIT 1")
    fun observeLatestForStudio(studioType: String): Flow<StudioDraftEntity?>

    @Query("DELETE FROM studio_drafts WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM studio_drafts WHERE studioType = :studioType")
    suspend fun clearForStudio(studioType: String)
}

@Dao
interface StudioPresetPackDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(pack: StudioPresetPackEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(packs: List<StudioPresetPackEntity>)

    @Query("SELECT * FROM studio_preset_packs ORDER BY isBuiltIn DESC, createdAtEpochMs DESC")
    fun observeAll(): Flow<List<StudioPresetPackEntity>>

    @Query("SELECT * FROM studio_preset_packs ORDER BY isBuiltIn DESC, createdAtEpochMs DESC")
    suspend fun getAll(): List<StudioPresetPackEntity>

    @Query("SELECT COUNT(*) FROM studio_preset_packs")
    suspend fun count(): Int

    @Query("DELETE FROM studio_preset_packs WHERE id = :id AND isBuiltIn = 0")
    suspend fun deleteUserPack(id: String)
}

@Dao
interface VisualEmbeddingDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: VisualEmbeddingEntity)

    @Query("SELECT * FROM visual_embeddings ORDER BY createdAtEpochMs DESC LIMIT :limit")
    suspend fun getRecent(limit: Int = 200): List<VisualEmbeddingEntity>

    @Query("SELECT COUNT(*) FROM visual_embeddings")
    suspend fun count(): Int

    @Query("DELETE FROM visual_embeddings WHERE jobId = :jobId")
    suspend fun deleteByJobId(jobId: String)
}

@Database(
    entities = [
        StudioDraftEntity::class,
        StudioPresetPackEntity::class,
        VisualEmbeddingEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class StudioVaultDatabase : RoomDatabase() {
    abstract fun studioDraftDao(): StudioDraftDao
    abstract fun studioPresetPackDao(): StudioPresetPackDao
    abstract fun visualEmbeddingDao(): VisualEmbeddingDao

    companion object {
        @Volatile
        private var INSTANCE: StudioVaultDatabase? = null

        fun getInstance(context: Context): StudioVaultDatabase {
            val appContext = context.applicationContext
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: runCatching {
                    Room.databaseBuilder(
                        appContext,
                        StudioVaultDatabase::class.java,
                        "studio_vault_v1.db"
                    ).build()
                }.getOrElse {
                    Room.inMemoryDatabaseBuilder(
                        appContext,
                        StudioVaultDatabase::class.java
                    ).build()
                }.also { INSTANCE = it }
            }
        }
    }
}

data class VisualSimilarityMatch(
    val entity: VisualEmbeddingEntity,
    val similarity: Float
)

class StudioVaultRepository(
    private val database: StudioVaultDatabase
) {
    val draftDao: StudioDraftDao get() = database.studioDraftDao()
    val presetPackDao: StudioPresetPackDao get() = database.studioPresetPackDao()
    val visualEmbeddingDao: VisualEmbeddingDao get() = database.visualEmbeddingDao()

    suspend fun ensureSeededPresetPacks() {
        if (presetPackDao.count() == 0) {
            presetPackDao.insertAllIgnore(builtInPresetPacks())
        }
    }

    suspend fun saveLatestDraft(studioType: String, prompt: String, configJson: String) {
        if (prompt.isBlank() && configJson.isBlank()) return
        draftDao.upsert(
            StudioDraftEntity(
                id = "${studioType.uppercase()}_LATEST",
                studioType = studioType.uppercase(),
                prompt = prompt,
                configJson = configJson,
                updatedAtEpochMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun loadLatestDraft(studioType: String): StudioDraftEntity? =
        draftDao.getLatestForStudio(studioType.uppercase())

    suspend fun clearLatestDraft(studioType: String) {
        draftDao.clearForStudio(studioType.uppercase())
    }

    suspend fun savePresetPack(pack: StudioPresetPackEntity) {
        presetPackDao.upsert(pack)
    }

    suspend fun deleteUserPresetPack(id: String) {
        presetPackDao.deleteUserPack(id)
    }

    suspend fun exportPresetPacksJson(): String {
        val packs = presetPackDao.getAll()
        val arr = JSONArray()
        packs.forEach { arr.put(it.toJson()) }
        return JSONObject().apply {
            put("schema", "sandy_studio_preset_packs_v1")
            put("exported_at", System.currentTimeMillis())
            put("packs", arr)
        }.toString(2)
    }

    suspend fun importPresetPacksJson(rawJson: String): Int {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return 0
        val arr = if (trimmed.startsWith("[")) {
            JSONArray(trimmed)
        } else {
            JSONObject(trimmed).optJSONArray("packs") ?: JSONArray()
        }
        var imported = 0
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val entity = StudioPresetPackEntity.fromJson(obj)
            presetPackDao.upsert(entity)
            imported++
        }
        return imported
    }

    suspend fun saveVisualEmbedding(
        jobId: String,
        prompt: String,
        imagePath: String,
        embedding: FloatArray
    ) {
        visualEmbeddingDao.upsert(
            VisualEmbeddingEntity(
                jobId = jobId,
                prompt = prompt,
                imagePath = imagePath,
                embeddingBytes = floatsToBytes(embedding),
                createdAtEpochMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun searchSimilarImages(
        queryEmbedding: FloatArray,
        topK: Int = 12,
        minSimilarity: Float = 0.05f
    ): List<VisualSimilarityMatch> {
        val all = visualEmbeddingDao.getRecent(limit = 300)
        return all.map { entity ->
            val vec = bytesToFloats(entity.embeddingBytes)
            VisualSimilarityMatch(
                entity = entity,
                similarity = cosineSimilarity(queryEmbedding, vec)
            )
        }
            .filter { it.similarity >= minSimilarity }
            .sortedByDescending { it.similarity }
            .take(topK.coerceAtLeast(1))
    }

    companion object {
        const val STUDIO_IMAGE = "IMAGE"
        const val STUDIO_VIDEO = "VIDEO"

        fun floatsToBytes(floats: FloatArray): ByteArray {
            val buf = ByteBuffer.allocate(floats.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            floats.forEach { buf.putFloat(it) }
            return buf.array()
        }

        fun bytesToFloats(bytes: ByteArray): FloatArray {
            if (bytes.size < 4) return FloatArray(0)
            val count = bytes.size / 4
            val buf = ByteBuffer.wrap(bytes, 0, count * 4).order(ByteOrder.LITTLE_ENDIAN)
            return FloatArray(count) { buf.getFloat() }
        }

        fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
            val len = minOf(a.size, b.size)
            if (len == 0) return 0f
            var dot = 0.0
            var normA = 0.0
            var normB = 0.0
            for (i in 0 until len) {
                val av = a[i].toDouble()
                val bv = b[i].toDouble()
                dot += av * bv
                normA += av * av
                normB += bv * bv
            }
            val denom = sqrt(normA) * sqrt(normB)
            if (denom <= 1e-12) return 0f
            return (dot / denom).toFloat().coerceIn(-1f, 1f)
        }

        fun builtInPresetPacks(): List<StudioPresetPackEntity> = listOf(
            StudioPresetPackEntity(
                id = "builtin_cyberpunk_neon",
                name = "Cyberpunk Neon Noir",
                category = "STYLE",
                description = "Wet asphalt reflections, volumetric cyan/magenta neon rim light, anamorphic bokeh.",
                promptPrefix = "cinematic cyberpunk rain-soaked neon street, volumetric cyan and magenta reflections, anamorphic 35mm flare",
                negativePrompt = "washed out, flat daylight, pastel, blurry limbs",
                brandHexCsv = "#00F5D4,#FF007F,#120D31",
                lutPreset = "CYBERPUNK",
                cameraRig = "DOLLY_IN",
                characterSeedNote = "Keep high-contrast rim reflection and dark trench textures consistent.",
                isBuiltIn = true,
                createdAtEpochMs = 1L
            ),
            StudioPresetPackEntity(
                id = "builtin_south_asian_festive",
                name = "Bengal Festive Poster",
                category = "HYBRID",
                description = "Rich vermilion & marigold festive glow suited for Bengali/Hindi poster typography.",
                promptPrefix = "royal Bengal festive editorial aesthetic, marigold garlands, warm golden diya bokeh, rich silk texture",
                negativePrompt = "garbled lettering, cluttered background behind headline",
                brandHexCsv = "#D9381E,#F4A261,#26130C",
                lutPreset = "GOLDEN_HOUR",
                cameraRig = "CRANE_UP",
                characterSeedNote = "Preserve traditional silk zari weave & warm candlelight tone.",
                isBuiltIn = true,
                createdAtEpochMs = 2L
            ),
            StudioPresetPackEntity(
                id = "builtin_kodak_cinema",
                name = "Kodak 2383 Cinema",
                category = "STYLE",
                description = "Classic celluloid film contrast, halation highlights, 35mm prime depth.",
                promptPrefix = "shot on 35mm Kodak 2383 film print, natural skin tones, gentle highlight halation, tactile grain",
                negativePrompt = "oversharpened digital HDR, plastic skin",
                brandHexCsv = "#C89B3C,#1C252C,#E6D5B8",
                lutPreset = "KODAK_2383",
                cameraRig = "TRUCK_LEFT",
                characterSeedNote = "Consistent film grain and warm midtone skin rendering.",
                isBuiltIn = true,
                createdAtEpochMs = 3L
            ),
            StudioPresetPackEntity(
                id = "builtin_noir_monochrome",
                name = "High-Contrast Noir B&W",
                category = "CHARACTER",
                description = "Hard Venetian shadow bars, silver gelatin contrast, dramatic character silhouette.",
                promptPrefix = "classic silver gelatin black and white noir cinema, hard chiaroscuro shadow, crisp rim light",
                negativePrompt = "neon color, flat grey midtones, low contrast",
                brandHexCsv = "#111111,#EAEAEA,#7A7A7A",
                lutPreset = "NOIR_BW",
                cameraRig = "DUTCH_TILT",
                characterSeedNote = "Strict monochrome tonal separation and dramatic sidelight.",
                isBuiltIn = true,
                createdAtEpochMs = 4L
            )
        )
    }
}
