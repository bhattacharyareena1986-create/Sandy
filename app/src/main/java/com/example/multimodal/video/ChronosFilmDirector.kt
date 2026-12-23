package com.example.multimodal.video

import android.content.Context
import com.example.data.models.ThinkingLevelOption
import com.example.di.AppContainer
import com.example.models.HostingProvider
import com.example.providers.ProviderRequest
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Upgraded Stage-1 Film Director for CHRONOS APEX-V.
 * Drives multi-scene storyboard planning (10s to 10 min, 16:9 / 9:16) with
 * ThinkingLevelOption override so users control story planning depth.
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
        val sceneCount = baseBrain.sceneCountForDuration(durationSeconds)
        val secPerScene = (durationSeconds / sceneCount).coerceAtLeast(3)
        val fallback = baseBrain.buildDeterministicPlan(cleanPrompt, aspectRatio, sceneCount, secPerScene)
        if (cleanPrompt.isBlank() || !thinkingLevel.enablePromptDirector) {
            return fallback
        }

        val timeoutMs = when (thinkingLevel) {
            ThinkingLevelOption.NORMAL -> return fallback
            ThinkingLevelOption.AUTO_3_GEAR -> 10_000L
            ThinkingLevelOption.THINKING -> 14_000L
            ThinkingLevelOption.HIGH -> 18_000L
            ThinkingLevelOption.EXTREME_SUPER_POWERFUL -> 24_000L
        }

        val llmJson = withTimeoutOrNull(timeoutMs) {
            runCatching {
                val container = AppContainer.getInstance(context)
                val configured = container.providerManager.getConfiguredProviders()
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
                    ?: return@runCatching null

                val userBrief = buildString {
                    appendLine("Thinking Level: ${thinkingLevel.label}")
                    appendLine("Story/Prompt: \"$cleanPrompt\"")
                    appendLine("Aspect Ratio: $aspectRatio")
                    appendLine("Target Duration: ${durationSeconds}s")
                    appendLine("EXACT Scene Count: $sceneCount")
                    appendLine("Duration per scene: ~${secPerScene}s")
                    appendLine("Maintain consistent character, lighting, and color grade continuity across every scene.")
                }

                adapter.generateChat(
                    ProviderRequest(
                        model = model,
                        prompt = userBrief,
                        systemInstruction = SYSTEM_PROMPT,
                        timeoutMs = (timeoutMs - 1_000L).coerceAtLeast(4_000L),
                        maxOutputTokens = thinkingLevel.directorMaxTokens.coerceAtLeast(600),
                        jsonOutputMode = true
                    )
                ).text
            }.getOrNull()
        } ?: return fallback

        return runCatching {
            val body = llmJson
                .substringAfter("{", "")
                .let { if (it.isNotEmpty()) "{$it" else llmJson }
                .substringBeforeLast("}", "")
                .let { if (it.isNotEmpty()) "$it}" else llmJson }
            val json = JSONObject(body)
            val styleLock = json.optString("visual_style_lock")
                .ifBlank { fallback.visualStyleLock }
                .take(360)
            val arr = json.optJSONArray("scenes") ?: JSONArray()
            if (arr.length() == 0) return fallback

            val scenes = (0 until sceneCount).map { idx ->
                val item = arr.optJSONObject(idx % arr.length()) ?: JSONObject()
                val rawVisual = item.optString("visual_prompt_en")
                    .ifBlank { fallback.scenes[idx % fallback.scenes.size].visualPromptEn }
                val lockedVisual = if (rawVisual.contains(styleLock.take(20), ignoreCase = true)) {
                    rawVisual
                } else {
                    "$rawVisual. Style lock: $styleLock"
                }
                val narration = item.optString("narration_text")
                    .ifBlank { fallback.scenes[idx % fallback.scenes.size].narrationText }
                    .take(260)
                val subtitle = item.optString("subtitle_text")
                    .ifBlank { narration }
                    .take(160)
                CinemaScene(
                    sceneIndex = idx + 1,
                    durationSec = item.optInt("duration_sec", secPerScene).coerceIn(3, 30),
                    visualPromptEn = lockedVisual.take(1_400),
                    cameraMotion = CameraMotion.parse(item.optString("camera_motion"), idx),
                    narrationText = narration,
                    subtitleText = subtitle
                )
            }

            CinemaProductionPlan(
                title = json.optString("title").ifBlank { fallback.title }.take(80),
                detectedLanguage = json.optString("detected_language").ifBlank { fallback.detectedLanguage },
                visualStyleLock = styleLock,
                scenes = scenes,
                usedFallbackDirector = false
            )
        }.getOrElse { fallback }
    }

    companion object {
        private val SYSTEM_PROMPT = """
            You are ChronosFilmDirector, the multi-scene storyboard brain for CHRONOS APEX-V.
            Output ONE RAW JSON object (no markdown fences) with exact schema:
            {
              "title": "Short film title",
              "detected_language": "en-US | bn-IN | hi-IN",
              "visual_style_lock": "Shared color grade, protagonist look, wardrobe, lighting anchor matching the user's requested realism or medium (never force Pixar/3D/anime overrides unless requested).",
              "scenes": [
                {
                  "scene_index": 1,
                  "duration_sec": 6,
                  "visual_prompt_en": "Detailed English frame prompt putting user subject details first and incorporating visual_style_lock.",
                  "camera_motion": "ZOOM_IN_SLOW | ZOOM_OUT_SLOW | PAN_LEFT_TO_RIGHT | PAN_RIGHT_TO_LEFT | DRIFT_UP",
                  "narration_text": "Natural spoken voiceover matching user language with ZERO scene labels or chapter numbers.",
                  "subtitle_text": "Short clean caption."
                }
              ]
            }
            Output ONLY valid JSON matching the exact scene count.
        """.trimIndent()
    }
}
