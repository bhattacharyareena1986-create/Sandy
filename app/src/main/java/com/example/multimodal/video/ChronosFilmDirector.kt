package com.example.multimodal.video

import android.content.Context
import com.example.data.models.MoADepth
import com.example.data.models.PipelineEvent
import com.example.data.models.PowerStop
import com.example.data.models.ThinkingLevelOption
import com.example.data.models.ThinkingMode
import com.example.di.AppContainer
import com.example.models.HostingProvider
import com.example.multimodal.DirectorJsonRepair
import com.example.providers.ProviderRequest
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Upgraded Stage-1 Film Director for CHRONOS APEX-V.
 * Drives multi-scene storyboard planning (5s to 10 min, 16:9 / 9:16) powered by the real
 * `SuperMixedEngine` multi-model brain when >= 2 providers are configured (graceful
 * single-best-adapter fallback when 1 key exists), with `maxOutputTokens >= 4096` and
 * strict JSON repair via [DirectorJsonRepair].
 */
class ChronosFilmDirector(
    private val context: Context
) {
    private val baseBrain = CinemaDirectorBrain(context)

    fun sceneCountForDuration(durationSeconds: Int): Int = baseBrain.sceneCountForDuration(durationSeconds)

    suspend fun direct(
        rawPrompt: String,
        aspectRatio: String,
        durationSeconds: Int,
        thinkingLevel: ThinkingLevelOption = ThinkingLevelOption.AUTO_3_GEAR
    ): CinemaProductionPlan {
        val cleanPrompt = rawPrompt.trim()
        val sceneCount = (durationSeconds / 5).coerceIn(3, 12)
        val secPerScene = (durationSeconds / sceneCount).coerceAtLeast(3)
        val explicitScriptMode = ChronosSuperMixedFusionDirector.hasExplicitSpokenScript(cleanPrompt)
        val isScenicOnly = !explicitScriptMode && ChronosSuperMixedFusionDirector.isVisualScenicPromptWithoutStory(cleanPrompt)
        val defaultAudioMode = when {
            explicitScriptMode -> ChronosAudioMode.VOICE_ACTING_SCRIPT
            isScenicOnly -> ChronosAudioMode.SCENIC_AMBIENT
            else -> ChronosAudioMode.NARRATED
        }
        val baseFallback = baseBrain.buildDeterministicPlan(cleanPrompt, aspectRatio, sceneCount, secPerScene)
        val fallback = baseFallback.copy(
            audioMode = defaultAudioMode,
            scenes = baseFallback.scenes.map { it.copy(audioMode = defaultAudioMode) }
        )
        if (cleanPrompt.isBlank() || !thinkingLevel.enablePromptDirector) {
            return fallback
        }

        val timeoutMs = when (thinkingLevel) {
            ThinkingLevelOption.NORMAL -> return fallback
            ThinkingLevelOption.AUTO_3_GEAR -> 16_000L
            ThinkingLevelOption.THINKING -> 24_000L
            ThinkingLevelOption.HIGH -> 34_000L
            ThinkingLevelOption.EXTREME_SUPER_POWERFUL -> 42_000L
        }
        val dynamicMaxTokens = maxOf(MIN_DIRECTOR_MAX_TOKENS, thinkingLevel.directorMaxTokens, sceneCount * 420)
            .coerceIn(MIN_DIRECTOR_MAX_TOKENS, 8_192)

        val userBrief = buildString {
            appendLine("Thinking Level: ${thinkingLevel.label}")
            appendLine("Story/Prompt: \"$cleanPrompt\"")
            appendLine("Aspect Ratio: $aspectRatio")
            appendLine("Target Duration: ${durationSeconds}s")
            appendLine("EXACT Scene Count: $sceneCount")
            appendLine("Duration per scene: ~${secPerScene}s")
            appendLine("Every scene MUST describe a genuinely distinct visual shot (different angle, distance, lighting moment, or subject action).")
            when {
                isScenicOnly -> appendLine("Purely scenic visual prompt: set audio_mode to SCENIC_AMBIENT (or PURE_SFX_AMBIENT / SILENT), set narration_text and subtitle_text to empty string \"\", and provide a rich soundscape_cue.")
                explicitScriptMode -> appendLine("Explicit spoken script / voice acting detected: set audio_mode to VOICE_ACTING_SCRIPT (or DIALOGUE), preserve the full spoken character lines in narration_line without summarizing or truncating them, and never read camera directions aloud.")
                else -> appendLine("Set audio_mode to NARRATED (or DIALOGUE if spoken dialogue fits). Each narration_text must be 8-14 natural spoken words fitting ~5s. Never repeat identical narration across consecutive scenes. Never read camera directions aloud.")
            }
            appendLine("Maintain consistent characterAndWorldLock, lighting, and color grade continuity across every scene.")
        }

        val (rawJson, usedBrainMode) = withTimeoutOrNull(timeoutMs) {
            runCatching {
                val container = AppContainer.getInstance(context)
                val configured = container.providerManager.getConfiguredProviders()
                if (configured.isEmpty()) return@runCatching null

                // 1) Multi-model SuperMixedEngine fusion when >= 2 providers configured
                if (configured.size >= 2) {
                    val smPrompt = "$SYSTEM_PROMPT\n\n$userBrief\nReturn ONLY the raw JSON object."
                    var completedText: String? = null
                    val depth = when (thinkingLevel) {
                        ThinkingLevelOption.EXTREME_SUPER_POWERFUL -> MoADepth.MAX
                        ThinkingLevelOption.HIGH -> MoADepth.DEEP
                        else -> MoADepth.FAST
                    }
                    val mappedThinkingMode = when (thinkingLevel) {
                        ThinkingLevelOption.EXTREME_SUPER_POWERFUL -> ThinkingMode.SUPER_EXTREME
                        ThinkingLevelOption.HIGH -> ThinkingMode.HIGH
                        ThinkingLevelOption.THINKING -> ThinkingMode.CRITICAL
                        else -> ThinkingMode.HIGH
                    }
                    runCatching {
                        container.superMixedEngine.processPrompt(
                            prompt = smPrompt,
                            history = emptyList(),
                            collaborationEnabled = true,
                            depth = depth,
                            thinkingMode = mappedThinkingMode,
                            powerStop = PowerStop.DEFAULT,
                            thinkingLevelOverride = thinkingLevel
                        ).collect { event ->
                            if (event is PipelineEvent.Completed && event.finalAnswerMarkdown.isNotBlank()) {
                                completedText = event.finalAnswerMarkdown
                            }
                        }
                    }
                    val smText = completedText?.trim()
                    if (!smText.isNullOrBlank() && DirectorJsonRepair.extractJsonObject(smText) != null) {
                        return@runCatching smText to "SUPER_MIXED_MULTI_MODEL"
                    }
                }

                // 2) Graceful single-best-adapter fallback
                val preferredOrder = listOf(
                    HostingProvider.GEMINI_PLATFORM_DIRECT,
                    HostingProvider.GROQ,
                    HostingProvider.CEREBRAS,
                    HostingProvider.FIREBASE_AI_LOGIC,
                    HostingProvider.OPENROUTER_FREE,
                    HostingProvider.MISTRAL_DIRECT
                )
                val provider = preferredOrder.firstOrNull { it in configured }
                    ?: configured.firstOrNull()
                    ?: return@runCatching null

                val adapter = container.providerManager.getAdapter(provider) ?: return@runCatching null
                val model = container.modelRegistry
                    .getModelsByProvider(provider)
                    .firstOrNull { it.isStrictlyZeroCost }
                    ?: container.modelRegistry.getModelsByProvider(provider).firstOrNull()
                    ?: return@runCatching null

                val singleText = adapter.generateChat(
                    ProviderRequest(
                        model = model,
                        prompt = userBrief,
                        systemInstruction = SYSTEM_PROMPT,
                        timeoutMs = (timeoutMs - 1_500L).coerceAtLeast(6_000L),
                        maxOutputTokens = dynamicMaxTokens,
                        jsonOutputMode = true
                    )
                ).text
                singleText to "SINGLE_ADAPTER_${provider.name}"
            }.getOrNull()
        } ?: return fallback

        val json = DirectorJsonRepair.extractJsonObject(rawJson) ?: return fallback
        val styleLock = json.optString("character_and_world_lock")
            .ifBlank { json.optString("visual_style_lock") }
            .ifBlank { fallback.visualStyleLock }
            .take(2_400)
        val planAudioMode = if (isScenicOnly) {
            val parsed = ChronosAudioMode.parse(json.optString("audio_mode"), ChronosAudioMode.SCENIC_AMBIENT)
            if (parsed in setOf(ChronosAudioMode.SCENIC_AMBIENT, ChronosAudioMode.PURE_SFX_AMBIENT, ChronosAudioMode.SILENT)) {
                parsed
            } else {
                ChronosAudioMode.SCENIC_AMBIENT
            }
        } else {
            ChronosAudioMode.parse(json.optString("audio_mode"), defaultAudioMode)
        }
        val arr = json.optJSONArray("scenes") ?: JSONArray()
        if (arr.length() == 0) return fallback

        var prevNarration = ""
        val scenes = (0 until sceneCount).map { idx ->
            val item = arr.optJSONObject(idx % arr.length()) ?: JSONObject()
            val rawVisual = item.optString("unique_visual_prompt")
                .ifBlank { item.optString("visual_prompt_en") }
                .ifBlank { fallback.scenes[idx % fallback.scenes.size].visualPromptEn }
            val lockedVisual = if (rawVisual.contains(styleLock.take(20), ignoreCase = true)) {
                rawVisual
            } else {
                "$rawVisual. Style lock: $styleLock"
            }
            val shotAudioMode = if (isScenicOnly) {
                val parsed = ChronosAudioMode.parse(item.optString("audio_mode"), planAudioMode)
                if (parsed in setOf(ChronosAudioMode.SCENIC_AMBIENT, ChronosAudioMode.PURE_SFX_AMBIENT, ChronosAudioMode.SILENT)) {
                    parsed
                } else {
                    ChronosAudioMode.SCENIC_AMBIENT
                }
            } else {
                ChronosAudioMode.parse(item.optString("audio_mode"), planAudioMode)
            }
            val isNonSpokenMode = shotAudioMode in setOf(
                ChronosAudioMode.SCENIC_AMBIENT,
                ChronosAudioMode.PURE_SFX_AMBIENT,
                ChronosAudioMode.SILENT
            )
            val rawNarration = if (isNonSpokenMode) {
                ""
            } else {
                item.optString("narration_line")
                    .ifBlank { item.optString("narration_text") }
                    .trim()
            }
            val maxNarrationChars = if (explicitScriptMode || shotAudioMode == ChronosAudioMode.VOICE_ACTING_SCRIPT) 1_200 else 360
            val cleanedNarration = NarrationSanitizer.cleanNarrationForSpeech(rawNarration).take(maxNarrationChars)
            val narration = if (cleanedNarration.equals(prevNarration, ignoreCase = true)) {
                ""
            } else {
                cleanedNarration
            }
            if (narration.isNotBlank()) prevNarration = narration

            val subtitle = if (narration.isBlank()) {
                ""
            } else {
                NarrationSanitizer.sanitizeForSubtitle(
                    item.optString("subtitle_text").ifBlank { narration },
                    maxChars = 90
                )
            }
            CinemaScene(
                sceneIndex = idx + 1,
                durationSec = item.optInt("duration_sec", secPerScene).coerceIn(3, 30),
                visualPromptEn = lockedVisual.take(4_000),
                cameraMotion = CameraMotion.parse(item.optString("camera_motion"), idx),
                narrationText = narration,
                subtitleText = subtitle,
                lightingMood = item.optString("lighting_mood").take(180),
                colorGradePreset = item.optString("color_grade_preset").take(80),
                audioMode = shotAudioMode,
                soundscapeCue = item.optString("soundscape_cue").take(180)
            )
        }

        return CinemaProductionPlan(
            title = json.optString("title").ifBlank { fallback.title }.take(80),
            detectedLanguage = json.optString("detected_language").ifBlank { fallback.detectedLanguage },
            visualStyleLock = styleLock,
            scenes = scenes,
            usedFallbackDirector = false,
            audioMode = planAudioMode,
            brainMode = usedBrainMode
        )
    }

    companion object {
        const val MIN_DIRECTOR_MAX_TOKENS = 4_096

        private val SYSTEM_PROMPT = """
            You are ChronosFilmDirector, the multi-scene storyboard brain for CHRONOS APEX-V.
            Output ONE RAW JSON object (no markdown fences) with exact schema:
            {
              "title": "Short film title",
              "detected_language": "en-US | bn-IN | hi-IN",
              "character_and_world_lock": "Shared color grade, protagonist look, wardrobe, lighting anchor matching the user's requested realism or medium.",
              "audio_mode": "SCENIC_AMBIENT | PURE_SFX_AMBIENT | SILENT | NARRATED | DIALOGUE | VOICE_ACTING_SCRIPT",
              "scenes": [
                {
                  "scene_index": 1,
                  "duration_sec": 5,
                  "unique_visual_prompt": "Detailed English frame prompt describing a genuinely DISTINCT visual shot (unique framing, angle, action, or environment detail) with character_and_world_lock woven in.",
                  "camera_motion": "PUSH_IN | PULL_OUT | PAN_LEFT | PAN_RIGHT | TILT_UP | ORBIT_DRIFT | LOCKED_CINEMA",
                  "lighting_mood": "Short lighting descriptor",
                  "color_grade_preset": "CINEMATIC_WARM | COOL_TWILIGHT | GOLDEN_HOUR | NATURAL_DOC | NEON_NOIR",
                  "audio_mode": "SCENIC_AMBIENT | PURE_SFX_AMBIENT | SILENT | NARRATED | DIALOGUE | VOICE_ACTING_SCRIPT",
                  "narration_line": "Natural spoken line matching user language with ZERO scene labels, ZERO filler clichés, ZERO camera directions. Empty string \"\" for SCENIC_AMBIENT / PURE_SFX_AMBIENT / SILENT.",
                  "subtitle_text": "Short clean caption (<=90 chars) matching narration_line, or empty string \"\" if silent.",
                  "soundscape_cue": "e.g. ocean waves, distant wind, soft rain, quiet forest breeze"
                }
              ]
            }
            Output ONLY valid JSON matching the exact scene count.
        """.trimIndent()
    }
}
