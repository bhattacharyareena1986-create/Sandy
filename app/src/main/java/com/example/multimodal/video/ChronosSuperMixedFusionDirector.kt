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
        val chapters = buildChapters(exactSceneDurationsMs)
        val fusedScenes = buildFusedScenes(
            baseScenes = basePlan.scenes,
            exactSceneDurationsMs = exactSceneDurationsMs,
            chapters = chapters,
            genre = resolvedGenre,
            storyTitle = basePlan.title
        )

        val fusedPlan = basePlan.copy(
            visualStyleLock = "${basePlan.visualStyleLock}. ${resolvedGenre.styleLockTokens}".take(420),
            scenes = fusedScenes
        )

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
        const val MAX_UNIQUE_KEYFRAME_SLOTS = 12

        private data class NarrativeAct(
            val label: String,
            val lightingShift: String,
            val cameraHint: String,
            val beatTemplates: List<String>
        )

        private val FOUR_ACT_ARCS = listOf(
            NarrativeAct(
                label = "Act 1 • World Setup",
                lightingShift = "soft golden dawn mist and wide atmospheric depth",
                cameraHint = "slow establishing reveal",
                beatTemplates = listOf(
                    "As the story opens",
                    "Beneath the shifting light",
                    "Every quiet detail sets the stage",
                    "Stepping deeper into this opening moment"
                )
            ),
            NarrativeAct(
                label = "Act 2 • Rising Momentum",
                lightingShift = "crisp directional rim lighting with dynamic contrast",
                cameraHint = "sweeping kinetic tracking shot",
                beatTemplates = listOf(
                    "Momentum begins to build",
                    "New layers of motion unfold",
                    "Tension ripples across the scene",
                    "Each frame pushes the journey forward"
                )
            ),
            NarrativeAct(
                label = "Act 3 • Dramatic Climax",
                lightingShift = "high-contrast dramatic volumetric flares and saturated highlights",
                cameraHint = "heroic close-up push-in",
                beatTemplates = listOf(
                    "Everything converges at the turning point",
                    "At peak intensity the world transforms",
                    "A decisive surge reshapes the horizon",
                    "In the heart of the climax"
                )
            ),
            NarrativeAct(
                label = "Act 4 • Resolution & Outro",
                lightingShift = "serene twilight glow fading into cinematic amber warmth",
                cameraHint = "wide reflective pull-back",
                beatTemplates = listOf(
                    "As the storm settles",
                    "A calm horizon welcomes the aftermath",
                    "Echoes of the journey linger softly",
                    "Finally, the frame holds on a timeless close"
                )
            )
        )

        private val ROTATING_CAMERA_MOTIONS = listOf(
            CameraMotion.ZOOM_IN_SLOW,
            CameraMotion.PAN_LEFT_TO_RIGHT,
            CameraMotion.PAN_RIGHT_TO_LEFT,
            CameraMotion.DRIFT_UP,
            CameraMotion.ZOOM_OUT_SLOW
        )

        /**
         * Expands base storyboard scenes across 1–10 minute chapters with:
         * - 4-Act narrative progression (Setup -> Rising Action -> Climax -> Resolution)
         * - Distinct camera motion rotation per scene
         * - Unique chapter-specific spoken narration (never repeats verbatim across consecutive chapters)
         * - Quota-safe visual keyframe grouping (`<= MAX_UNIQUE_KEYFRAME_SLOTS` unique base visual prompts)
         */
        fun buildFusedScenes(
            baseScenes: List<CinemaScene>,
            exactSceneDurationsMs: List<Long>,
            chapters: List<VideoChapterPlan>,
            genre: ChronosGenre,
            storyTitle: String = "Story"
        ): List<CinemaScene> {
            val safeBase = if (baseScenes.isNotEmpty()) baseScenes else listOf(
                CinemaScene(
                    sceneIndex = 1,
                    durationSec = 5,
                    visualPromptEn = "Cinematic wide shot of $storyTitle",
                    cameraMotion = CameraMotion.ZOOM_IN_SLOW,
                    narrationText = storyTitle,
                    subtitleText = storyTitle
                )
            )
            val totalScenes = exactSceneDurationsMs.size
            val totalChapters = chapters.size.coerceAtLeast(1)

            val chapterBySceneIdx = IntArray(totalScenes)
            chapters.forEach { ch ->
                ch.sceneIndices.forEach { sIdx ->
                    if (sIdx in 0 until totalScenes) chapterBySceneIdx[sIdx] = ch.chapterIndex
                }
            }

            // Cap unique base visual prompts to protect Cloudflare 10,000 neurons/day free quota
            val uniqueKeyframeCount = minOf(safeBase.size, MAX_UNIQUE_KEYFRAME_SLOTS).coerceAtLeast(1)

            return (0 until totalScenes).map { idx ->
                val src = safeBase[idx % uniqueKeyframeCount]
                val durSec = ((exactSceneDurationsMs[idx] + 500L) / 1_000L).toInt().coerceAtLeast(1)
                val chapterNum = chapterBySceneIdx[idx].coerceAtLeast(1)
                val progress = if (totalScenes <= 1) 0f else idx.toFloat() / (totalScenes - 1).toFloat()
                val actIndex = when {
                    progress < 0.25f -> 0
                    progress < 0.55f -> 1
                    progress < 0.82f -> 2
                    else -> 3
                }
                val act = FOUR_ACT_ARCS[actIndex]
                val motion = ROTATING_CAMERA_MOTIONS[(idx + chapterNum) % ROTATING_CAMERA_MOTIONS.size]

                // When expanding beyond safeBase.size, keep the base visual prompt cleanly mapped to its keyframe slot
                // so StoryboardMp4Renderer reuses the <=12 rendered AI keyframes instead of burning 120 daily calls.
                val baseVisualWithGenre = if (src.visualPromptEn.contains(genre.displayLabel, ignoreCase = true)) {
                    src.visualPromptEn
                } else {
                    "${src.visualPromptEn}. ${genre.styleLockTokens}"
                }
                val finalVisual = if (totalScenes <= MAX_UNIQUE_KEYFRAME_SLOTS) {
                    "$baseVisualWithGenre, ${act.lightingShift}, ${act.cameraHint}".take(1_600)
                } else {
                    baseVisualWithGenre.take(1_600)
                }

                // Guarantee distinct natural storytelling across chapters without robotic "(Ch.1)" or "— advancing toward..." tags
                val cleanBaseNarration = NarrationSanitizer.cleanNarrationForSpeech(
                    src.narrationText.trim().ifBlank { storyTitle }
                ).removeSuffix(".")
                val cycle = idx / safeBase.size
                val beatPrefix = act.beatTemplates[(idx + chapterNum) % act.beatTemplates.size]
                val uniqueNarration = if (totalChapters == 1 && cycle == 0) {
                    cleanBaseNarration.take(260)
                } else {
                    "$beatPrefix, ${cleanBaseNarration.replaceFirstChar { it.lowercase() }}.".take(260)
                }
                val uniqueSubtitle = if (totalChapters == 1 && cycle == 0) {
                    NarrationSanitizer.sanitizeForSubtitle(src.subtitleText.trim().ifBlank { uniqueNarration }, 160)
                } else {
                    NarrationSanitizer.sanitizeForSubtitle(cleanBaseNarration, 160)
                }

                CinemaScene(
                    sceneIndex = idx + 1,
                    durationSec = durSec,
                    visualPromptEn = finalVisual,
                    cameraMotion = motion,
                    narrationText = uniqueNarration,
                    subtitleText = uniqueSubtitle
                )
            }
        }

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
