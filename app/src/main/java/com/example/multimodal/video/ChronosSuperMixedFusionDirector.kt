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
        thinkingLevel: ThinkingLevelOption = ThinkingLevelOption.AUTO_3_GEAR,
        voiceoverMuted: Boolean = false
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
            storyTitle = basePlan.title,
            rawPrompt = rawPrompt,
            voiceoverMuted = voiceoverMuted
        )

        val explicitScript = hasExplicitSpokenScript(rawPrompt)
        val resolvedAudioMode = when {
            voiceoverMuted -> ChronosAudioMode.SCENIC_AMBIENT
            !explicitScript && isVisualScenicPromptWithoutStory(rawPrompt) -> ChronosAudioMode.SCENIC_AMBIENT
            explicitScript && basePlan.audioMode !in setOf(ChronosAudioMode.DIALOGUE, ChronosAudioMode.VOICE_ACTING_SCRIPT) ->
                ChronosAudioMode.VOICE_ACTING_SCRIPT
            else -> basePlan.audioMode
        }
        val fusedPlan = basePlan.copy(
            visualStyleLock = "${basePlan.visualStyleLock}. ${resolvedGenre.styleLockTokens}".take(2_400),
            scenes = fusedScenes,
            audioMode = resolvedAudioMode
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
        const val MAX_SUBTITLE_CHARS = 90

        private data class NarrativeAct(
            val label: String,
            val lightingShift: String,
            val cameraHint: String
        )

        private val FOUR_ACT_ARCS = listOf(
            NarrativeAct(
                label = "Act 1 • World Setup",
                lightingShift = "soft golden dawn mist and wide atmospheric depth",
                cameraHint = "slow establishing reveal"
            ),
            NarrativeAct(
                label = "Act 2 • Rising Momentum",
                lightingShift = "crisp directional rim lighting with dynamic contrast",
                cameraHint = "sweeping kinetic tracking shot"
            ),
            NarrativeAct(
                label = "Act 3 • Dramatic Climax",
                lightingShift = "high-contrast dramatic volumetric flares and saturated highlights",
                cameraHint = "heroic close-up push-in"
            ),
            NarrativeAct(
                label = "Act 4 • Resolution & Outro",
                lightingShift = "serene twilight glow fading into cinematic amber warmth",
                cameraHint = "wide reflective pull-back"
            )
        )

        private val DISTINCT_SHOT_VARIATIONS = listOf(
            "wide establishing vista",
            "low-angle foreground silhouette",
            "lateral tracking mid-shot",
            "intimate macro texture detail",
            "golden-hour side angle",
            "high overhead aerial view",
            "over-the-shoulder depth framing",
            "backlit atmospheric rim-light shot",
            "mirror-reflection twilight composition",
            "upward vertical scale tilt",
            "balanced environmental portrait",
            "serene distant horizon pull-back"
        )

        private val ROTATING_CAMERA_MOTIONS = listOf(
            CameraMotion.PUSH_IN,
            CameraMotion.PAN_RIGHT,
            CameraMotion.ORBIT_DRIFT,
            CameraMotion.TILT_UP,
            CameraMotion.PAN_LEFT,
            CameraMotion.PULL_OUT,
            CameraMotion.LOCKED_CINEMA
        )

        private val EXPLICIT_NARRATION_REGEX = Regex(
            """\b(narrat\w*|voice\s*over|voiceover|voice[- ]?acting|monologue|script|story\s*about|tell\s+a\s+story|say|speak|dialogue|documentary\s+about|explain|describe|golpo|kahani|katha|bol[eo])\b|গল্প|বর্ণনা|কাহিনি|সংলাপ|কথা\s+বলো|कहानी|वर्णन|संवाद|बोलो""",
            RegexOption.IGNORE_CASE
        )

        fun hasExplicitSpokenScript(prompt: String): Boolean {
            val trimmed = prompt.trim()
            if (trimmed.isEmpty()) return false
            if (trimmed.contains("\"") || Regex("""(?m)^\s*[A-Z][a-zA-Z]{1,18}\s*:\s*\S+""").containsMatchIn(trimmed)) {
                return true
            }
            return Regex("""\b(voice[- ]?acting|script|dialogue|monologue|spoken\s+lines?)\b""", RegexOption.IGNORE_CASE)
                .containsMatchIn(trimmed)
        }

        private val CAMERA_DIRECTION_REGEX = Regex(
            """\b(slow\s+pan|drone\s+shot|aerial\s+shot|tracking\s+shot|dolly|zoom\s+in|zoom\s+out|close[- ]?up|wide\s+shot|establishing\s+shot|4k|8k|hdr|cinematic\s+lighting|depth\s+of\s+field|bokeh|anamorphic|35mm|unreal\s+engine|photorealistic|hyperrealistic|film\s+grain|volumetric|fps|aspect\s+ratio)\b""",
            RegexOption.IGNORE_CASE
        )

        private val SCENIC_KEYWORDS_REGEX = Regex(
            """\b(beach|sunset|sunrise|dawn|dusk|twilight|ocean|sea|mountain|mountains|forest|waterfall|river|lake|sky|clouds|rain|snow|desert|meadow|island|cliff|stars|nebula|galaxy|cityscape|skyline|nature|landscape|horizon|aurora|mist|misty|fog|foggy|garden|valley|canyon|waves|shore|temple|mandir|volcano|castle|palace|village|surjasto|surjodoy|somudro|pahar|bristi|nodi|akash|jhorna|jongol|bagan|suryast|suryoday|samudra|pahad|barish|nadi|badal|jharna|himalaya\w*|sundarbans)\b|সূর্যাস্ত|সূর্যোদয়|সমুদ্র|পাহাড়|পাহাড়|নদী|বৃষ্টি|আকাশ|জঙ্গল|ঝর্ণা|মেঘ|সৈকত|ভোর|গোধূলি|सूर्यास्त|सूर्योदय|समुद्र|पहाड़|पहाड़|नदी|बारिश|आकाश|जंगल|झरना|बादल|समुद्र\s*तट|प्रकृति|पर्वत""",
            RegexOption.IGNORE_CASE
        )

        private val PROMPT_COMMAND_VERBS_REGEX = Regex(
            """\b(create|generate|make|render|produce|build|draw|paint|show\s+me|give\s+me|design|animate|banao|baniye|dao|banado|bna\s+do|tayari|karo)\b|বানাও|তৈরি\s*করো|দাও|बनाओ|बनाइए|तैयार\s*करो|दिखाओ""",
            RegexOption.IGNORE_CASE
        )

        fun looksLikeCameraDirectionOnly(text: String): Boolean {
            val cleaned = text.trim()
            if (cleaned.isEmpty()) return true
            val stripped = CAMERA_DIRECTION_REGEX.replace(cleaned, "")
                .replace(Regex("[^a-zA-Z0-9\\u0980-\\u09FF\\u0900-\\u097F]+"), " ")
                .trim()
            return stripped.split(Regex("\\s+")).count { it.length >= 3 } <= 2
        }

        /**
         * Returns true when a narration/subtitle candidate simply echoes back the user's raw prompt
         * or imperative creation commands (e.g., "Generate a 60s anime video of...").
         */
        fun looksLikeRawPromptEcho(candidate: String, rawPrompt: String): Boolean {
            val c = candidate.trim()
            if (c.isEmpty()) return true
            val normC = c.lowercase()
                .replace(Regex("[^a-z0-9\\u0980-\\u09FF\\u0900-\\u097F]+"), " ")
                .trim()
            val normP = rawPrompt.trim().lowercase()
                .replace(Regex("[^a-z0-9\\u0980-\\u09FF\\u0900-\\u097F]+"), " ")
                .trim()
            if (normC.isEmpty()) return true
            if (normP.isNotEmpty()) {
                if (normC == normP) return true
                if (normP.length >= 16 && (normC.contains(normP) || normP.contains(normC) && normC.length >= (normP.length * 0.65).toInt())) {
                    return true
                }
                val cTokens = normC.split(" ").filter { it.length >= 3 }.toSet()
                val pTokens = normP.split(" ").filter { it.length >= 3 }.toSet()
                if (cTokens.size >= 4 && pTokens.isNotEmpty()) {
                    val overlap = cTokens.intersect(pTokens).size.toFloat() / cTokens.size.toFloat()
                    if (overlap >= 0.72f) return true
                }
            }
            if (PROMPT_COMMAND_VERBS_REGEX.containsMatchIn(c) && (c.contains("video", ignoreCase = true) || c.contains("anime", ignoreCase = true) || c.contains("sec", ignoreCase = true) || c.contains("4k", ignoreCase = true))) {
                return true
            }
            return false
        }

        /**
         * Returns true when a prompt describes pure visual scenery/camera mood without explicitly
         * requesting spoken narration, dialogue, or a story arc.
         */
        fun isVisualScenicPromptWithoutStory(prompt: String): Boolean {
            val trimmed = prompt.trim()
            if (trimmed.isEmpty()) return true
            if (EXPLICIT_NARRATION_REGEX.containsMatchIn(trimmed)) return false
            // Multi-sentence story prompts or quoted dialogue imply storytelling narration
            val sentenceCount = trimmed.split(Regex("[.!?।]+")).count { it.trim().split(Regex("\\s+")).size >= 4 }
            if (sentenceCount >= 3 || trimmed.contains("\"")) return false
            return SCENIC_KEYWORDS_REGEX.containsMatchIn(trimmed) || CAMERA_DIRECTION_REGEX.containsMatchIn(trimmed)
        }

        fun trimToWordBudget(text: String, maxWords: Int): String {
            val clean = NarrationSanitizer.cleanNarrationForSpeech(text)
            if (clean.isEmpty() || maxWords <= 0) return ""
            val words = clean.split(Regex("\\s+")).filter { it.isNotBlank() }
            if (words.size <= maxWords) return clean
            val sliced = words.take(maxWords).joinToString(" ")
            val clauseEnd = maxOf(
                sliced.lastIndexOf('.'),
                sliced.lastIndexOf('!'),
                sliced.lastIndexOf('?'),
                sliced.lastIndexOf('।'),
                sliced.lastIndexOf(';'),
                sliced.lastIndexOf(',')
            )
            return if (clauseEnd >= sliced.length / 2) {
                sliced.substring(0, clauseEnd).trim() + if (sliced[clauseEnd] in listOf('.', '!', '?', '।')) sliced[clauseEnd] else ""
            } else {
                sliced.trimEnd(',', ';', ':', '-')
            }
        }

        /**
         * Expands base storyboard scenes across 1–10 minute chapters with:
         * - 4-Act visual progression (lighting & shot variation per scene)
         * - Distinct camera motion rotation per scene
         * - Zero hardcoded filler prefixes & zero repeated consecutive narration/subtitles
         * - Blank narration/subtitle when voiceover is muted or prompt is purely scenic
         * - Quota-safe visual keyframe grouping (`<= MAX_UNIQUE_KEYFRAME_SLOTS` unique visual slots)
         */
        fun buildFusedScenes(
            baseScenes: List<CinemaScene>,
            exactSceneDurationsMs: List<Long>,
            chapters: List<VideoChapterPlan>,
            genre: ChronosGenre,
            storyTitle: String = "Story",
            rawPrompt: String = "",
            voiceoverMuted: Boolean = false
        ): List<CinemaScene> {
            val safeBase = if (baseScenes.isNotEmpty()) baseScenes else listOf(
                CinemaScene(
                    sceneIndex = 1,
                    durationSec = 5,
                    visualPromptEn = "Cinematic wide shot of $storyTitle",
                    cameraMotion = CameraMotion.ZOOM_IN_SLOW,
                    narrationText = "",
                    subtitleText = ""
                )
            )
            val totalScenes = exactSceneDurationsMs.size
            val chapterBySceneIdx = IntArray(totalScenes)
            chapters.forEach { ch ->
                ch.sceneIndices.forEach { sIdx ->
                    if (sIdx in 0 until totalScenes) chapterBySceneIdx[sIdx] = ch.chapterIndex
                }
            }

            val explicitScript = hasExplicitSpokenScript(rawPrompt)
            val scenicSilence = rawPrompt.isNotBlank() && !explicitScript && isVisualScenicPromptWithoutStory(rawPrompt)
            val uniqueKeyframeCount = minOf(safeBase.size, MAX_UNIQUE_KEYFRAME_SLOTS).coerceAtLeast(1)
            val seenNarrations = mutableSetOf<String>()
            var lastNarration = ""

            return (0 until totalScenes).map { idx ->
                val slotIdx = idx % uniqueKeyframeCount
                val src = safeBase[slotIdx]
                val sceneDurMs = exactSceneDurationsMs[idx]
                val durSec = ((sceneDurMs + 500L) / 1_000L).toInt().coerceAtLeast(1)
                val chapterNum = chapterBySceneIdx[idx].coerceAtLeast(1)
                val effectiveProgressIdx = if (totalScenes > MAX_UNIQUE_KEYFRAME_SLOTS) idx % MAX_UNIQUE_KEYFRAME_SLOTS else idx
                val effectiveTotalForAct = if (totalScenes > MAX_UNIQUE_KEYFRAME_SLOTS) MAX_UNIQUE_KEYFRAME_SLOTS else totalScenes
                val progress = if (effectiveTotalForAct <= 1) 0f else effectiveProgressIdx.toFloat() / (effectiveTotalForAct - 1).toFloat()
                val actIndex = when {
                    progress < 0.25f -> 0
                    progress < 0.55f -> 1
                    progress < 0.82f -> 2
                    else -> 3
                }
                val act = FOUR_ACT_ARCS[actIndex]
                val variationSlot = if (totalScenes > MAX_UNIQUE_KEYFRAME_SLOTS) idx % MAX_UNIQUE_KEYFRAME_SLOTS else idx
                val shotVariation = DISTINCT_SHOT_VARIATIONS[variationSlot % DISTINCT_SHOT_VARIATIONS.size]
                val motion = ROTATING_CAMERA_MOTIONS[(idx + chapterNum) % ROTATING_CAMERA_MOTIONS.size]

                val animeDirective = if (genre == ChronosGenre.ANIME_SAKUGA) {
                    "cel-shaded high-budget anime cinematography, Makoto Shinkai and Initial D inspired lighting, crisp ink linework, strictly anime illustration (NO photorealistic live action)"
                } else {
                    genre.styleLockTokens
                }
                val masterBibleAnchor = "Consistent hero subject bible across all shots: identical main subject design, color, body silhouette, environment, and lighting continuity matching '$storyTitle'."
                val baseVisualWithGenre = if (src.visualPromptEn.contains(genre.displayLabel, ignoreCase = true) ||
                    (genre == ChronosGenre.ANIME_SAKUGA && src.visualPromptEn.contains("cel-shaded", ignoreCase = true))
                ) {
                    "${src.visualPromptEn}. $masterBibleAnchor"
                } else {
                    "$animeDirective. $masterBibleAnchor ${src.visualPromptEn}"
                }
                val finalVisual = "$baseVisualWithGenre, $shotVariation, ${act.lightingShift}, ${act.cameraHint}".take(4_000)

                val isExplicitVoiceScript = explicitScript || src.audioMode in setOf(
                    ChronosAudioMode.VOICE_ACTING_SCRIPT,
                    ChronosAudioMode.DIALOGUE
                )
                val wordBudget = if (isExplicitVoiceScript) {
                    ((sceneDurMs / 1_000.0) * 3.0).toInt().coerceIn(24, 90)
                } else {
                    ((sceneDurMs / 1_000.0) * 2.1).toInt().coerceIn(5, 30)
                }
                val srcNonSpoken = src.audioMode in setOf(
                    ChronosAudioMode.SCENIC_AMBIENT,
                    ChronosAudioMode.PURE_SFX_AMBIENT,
                    ChronosAudioMode.SILENT
                )
                val candidateNarration = if (voiceoverMuted || scenicSilence || (srcNonSpoken && !isExplicitVoiceScript)) {
                    ""
                } else {
                    val cleaned = NarrationSanitizer.cleanNarrationForSpeech(src.narrationText)
                    if (cleaned.isBlank() ||
                        looksLikeCameraDirectionOnly(cleaned) ||
                        looksLikeRawPromptEcho(cleaned, rawPrompt)
                    ) {
                        ""
                    } else {
                        trimToWordBudget(cleaned, wordBudget)
                    }
                }

                val normalizedKey = candidateNarration.lowercase()
                val uniqueNarration = if (
                    candidateNarration.isBlank() ||
                    normalizedKey == lastNarration ||
                    (idx >= safeBase.size && normalizedKey in seenNarrations)
                ) {
                    ""
                } else {
                    candidateNarration
                }
                if (uniqueNarration.isNotBlank()) {
                    lastNarration = uniqueNarration.lowercase()
                    seenNarrations.add(lastNarration)
                }

                val uniqueSubtitle = if (voiceoverMuted || uniqueNarration.isBlank()) {
                    ""
                } else {
                    val subSource = src.subtitleText.trim().ifBlank { uniqueNarration }
                    NarrationSanitizer.sanitizeForSubtitle(trimToWordBudget(subSource, wordBudget), MAX_SUBTITLE_CHARS)
                }

                val resolvedShotAudioMode = when {
                    voiceoverMuted -> ChronosAudioMode.SCENIC_AMBIENT
                    scenicSilence -> if (src.audioMode in setOf(ChronosAudioMode.PURE_SFX_AMBIENT, ChronosAudioMode.SILENT)) src.audioMode else ChronosAudioMode.SCENIC_AMBIENT
                    uniqueNarration.isBlank() -> if (src.audioMode in setOf(ChronosAudioMode.PURE_SFX_AMBIENT, ChronosAudioMode.SILENT)) src.audioMode else ChronosAudioMode.SCENIC_AMBIENT
                    else -> src.audioMode
                }

                CinemaScene(
                    sceneIndex = idx + 1,
                    durationSec = durSec,
                    visualPromptEn = finalVisual,
                    cameraMotion = motion,
                    narrationText = uniqueNarration,
                    subtitleText = uniqueSubtitle,
                    lightingMood = src.lightingMood.ifBlank { act.lightingShift },
                    colorGradePreset = src.colorGradePreset.ifBlank { genre.shaderName },
                    audioMode = resolvedShotAudioMode,
                    soundscapeCue = src.soundscapeCue.ifBlank { if (scenicSilence) rawPrompt.take(80) else "" }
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
