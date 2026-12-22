package com.example.multimodal.video

import android.content.Context
import android.media.MediaMetadataRetriever
import com.example.data.models.ThinkingLevelOption
import java.io.File

data class VideoChapterPlan(
    val chapterIndex: Int,
    val totalChapters: Int,
    val startMs: Long,
    val targetDurationMs: Long,
    val sceneIndices: List<Int>
)

data class ChronosFusedBlueprint(
    val plan: CinemaProductionPlan,
    val genre: ChronosGenre,
    val targetDurationMs: Long,
    val exactSceneDurationsMs: List<Long>,
    val chapters: List<VideoChapterPlan>,
    val shaderGlsl: String,
    val shaderName: String
)

/**
 * Tri-Modal Fusion Director combining `SUPER MIXED MULTI MODEL` Thinking +
 * `CHRONOS APEX-V` Film Director (`ChronosFilmDirector`).
 *
 * Strictly enforces:
 * - **Exact Duration Lock:** `sum(exactSceneDurationsMs) == targetDurationMs` for every
 *   supported duration from `5s` (`5_000ms`) up to `10 min` (`600_000ms`).
 * - **Chunked 60-Second Chapters:** Splits videos `> 60s` into sequential 60s chapters
 *   so 1–10 minute renders stay memory-safe on Android 11–16 devices.
 * - **Genre & OpenGL VFX Directives:** Auto-detects Cinematic / Anime / 3D / VFX Action /
 *   Documentary and binds matching GLSL shader metadata + style lock tokens.
 */
class ChronosSuperMixedFusionDirector(
    context: Context
) {
    private val filmDirector = ChronosFilmDirector(context)

    suspend fun directFused(
        rawPrompt: String,
        aspectRatio: String,
        durationSeconds: Int,
        requestedGenre: ChronosGenre = ChronosGenre.AUTO,
        thinkingLevel: ThinkingLevelOption = ThinkingLevelOption.AUTO_3_GEAR
    ): ChronosFusedBlueprint {
        val safeSec = durationSeconds.coerceIn(MIN_DURATION_SEC, MAX_DURATION_SEC)
        val targetDurationMs = safeSec * 1_000L
        val resolvedGenre = ChronosVfxShaders.detectGenre(rawPrompt, requestedGenre)

        val basePlan = filmDirector.direct(
            rawPrompt = rawPrompt,
            aspectRatio = aspectRatio,
            durationSeconds = safeSec,
            thinkingLevel = thinkingLevel
        )

        val exactSceneDurationsMs = computeExactSceneDurationsMs(targetDurationMs)
        val desiredSceneCount = exactSceneDurationsMs.size

        // Expand or trim scenes cleanly while preserving style lock & genre VFX directives
        val fusedScenes = (0 until desiredSceneCount).map { idx ->
            val src = basePlan.scenes[idx % basePlan.scenes.size]
            val durSec = ((exactSceneDurationsMs[idx] + 500L) / 1_000L).toInt().coerceAtLeast(1)
            val visualWithGenre = if (src.visualPromptEn.contains(resolvedGenre.displayLabel, ignoreCase = true)) {
                src.visualPromptEn
            } else {
                "${src.visualPromptEn}. ${resolvedGenre.styleLockTokens}"
            }
            src.copy(
                sceneIndex = idx + 1,
                durationSec = durSec,
                visualPromptEn = visualWithGenre.take(1_600)
            )
        }

        val fusedPlan = basePlan.copy(
            visualStyleLock = "${basePlan.visualStyleLock}. ${resolvedGenre.styleLockTokens}".take(420),
            scenes = fusedScenes
        )

        val chapters = buildChapters(exactSceneDurationsMs)

        return ChronosFusedBlueprint(
            plan = fusedPlan,
            genre = resolvedGenre,
            targetDurationMs = targetDurationMs,
            exactSceneDurationsMs = exactSceneDurationsMs,
            chapters = chapters,
            shaderGlsl = ChronosVfxShaders.fragmentShaderForGenre(resolvedGenre),
            shaderName = resolvedGenre.shaderName
        )
    }

    companion object {
        const val MIN_DURATION_SEC = 5
        const val MAX_DURATION_SEC = 600
        const val CHAPTER_MAX_MS = 60_000L
        const val DURATION_TOLERANCE_MS = 500L

        /**
         * Exact mathematical duration allocator guaranteeing:
         * `result.sum() == targetDurationMs` with zero truncation!
         * - 5s -> 2 scenes (2500ms, 2500ms) = 5000ms
         * - 10s -> 2 scenes (5000ms, 5000ms) = 10000ms
         * - 30s -> 6 scenes (5000ms each) = 30000ms
         * - 60s -> 12 scenes (5000ms each) = 60000ms
         * - 300s (5 min) -> 60 scenes across 5 chapters = 300000ms
         * - 600s (10 min) -> 120 scenes across 10 chapters = 600000ms
         */
        fun computeExactSceneDurationsMs(targetDurationMs: Long): List<Long> {
            val safeMs = targetDurationMs.coerceIn(MIN_DURATION_SEC * 1_000L, MAX_DURATION_SEC * 1_000L)
            val sceneCount = when {
                safeMs <= 10_000L -> 2
                safeMs <= 15_000L -> 3
                else -> (safeMs / 5_000L).toInt().coerceIn(3, 120)
            }
            val baseMs = safeMs / sceneCount
            val remainder = safeMs - (baseMs * sceneCount)
            return List(sceneCount) { idx ->
                baseMs + if (idx < remainder) 1L else 0L
            }
        }

        /**
         * Groups scene indices into sequential ~60-second chapters for chunked disk-backed rendering.
         */
        fun buildChapters(sceneDurationsMs: List<Long>, maxChapterMs: Long = CHAPTER_MAX_MS): List<VideoChapterPlan> {
            if (sceneDurationsMs.isEmpty()) return emptyList()
            val rawGroups = mutableListOf<Pair<Long, MutableList<Int>>>()
            var startCursor = 0L
            var currentDuration = 0L
            var currentIndices = mutableListOf<Int>()

            for ((idx, dur) in sceneDurationsMs.withIndex()) {
                if (currentIndices.isNotEmpty() && currentDuration + dur > maxChapterMs) {
                    rawGroups.add(startCursor to currentIndices)
                    startCursor += currentDuration
                    currentDuration = 0L
                    currentIndices = mutableListOf()
                }
                currentIndices.add(idx)
                currentDuration += dur
            }
            if (currentIndices.isNotEmpty()) {
                rawGroups.add(startCursor to currentIndices)
            }

            val total = rawGroups.size
            return rawGroups.mapIndexed { chapterIdx, (chapterStart, indices) ->
                val chapterDuration = indices.sumOf { sceneDurationsMs[it] }
                VideoChapterPlan(
                    chapterIndex = chapterIdx + 1,
                    totalChapters = total,
                    startMs = chapterStart,
                    targetDurationMs = chapterDuration,
                    sceneIndices = indices
                )
            }
        }

        /**
         * Verifies the rendered MP4 file duration on disk using [MediaMetadataRetriever].
         */
        fun verifyRenderedDurationMs(file: File): Long {
            if (!file.exists() || file.length() == 0L) return -1L
            val retriever = MediaMetadataRetriever()
            return try {
                retriever.setDataSource(file.absolutePath)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: -1L
            } catch (_: Throwable) {
                -1L
            } finally {
                runCatching { retriever.release() }
            }
        }
    }
}
