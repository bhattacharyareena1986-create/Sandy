package com.example.multimodal.video

import android.content.Context
import com.example.di.AppContainer
import com.example.models.HostingProvider
import com.example.providers.ProviderRequest
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

enum class CameraMotion(val wireName: String) {
    ZOOM_IN_SLOW("ZOOM_IN_SLOW"),
    ZOOM_OUT_SLOW("ZOOM_OUT_SLOW"),
    PAN_LEFT_TO_RIGHT("PAN_LEFT_TO_RIGHT"),
    PAN_RIGHT_TO_LEFT("PAN_RIGHT_TO_LEFT"),
    DRIFT_UP("DRIFT_UP");

    companion object {
        fun parse(raw: String?, fallbackIndex: Int): CameraMotion =
            entries.firstOrNull { it.wireName.equals(raw?.trim(), ignoreCase = true) }
                ?: entries[fallbackIndex % entries.size]
    }
}

data class CinemaScene(
    val sceneIndex: Int,
    val durationSec: Int,
    val visualPromptEn: String,
    val cameraMotion: CameraMotion,
    val narrationText: String,
    val subtitleText: String
)

data class CinemaProductionPlan(
    val title: String,
    val detectedLanguage: String,
    val visualStyleLock: String,
    val scenes: List<CinemaScene>,
    val usedFallbackDirector: Boolean = false
)

/**
 * Stage 1: SUPER MIXED MULTI MODEL Deep-Thinking Film Director & Storyboarder for CHRONOS APEX-V.
 * Converts any prompt length (1 sentence to multi-paragraph story, EN/BN/HI/voice-dictated)
 * into a cohesive CinemaProductionPlan JSON with a locked visual style anchor across every scene.
 */
class CinemaDirectorBrain(
    private val context: Context
) {

    fun sceneCountForDuration(durationSeconds: Int): Int = when {
        durationSeconds <= 15 -> 2
        durationSeconds <= 45 -> 5
        durationSeconds <= 90 -> 8
        durationSeconds <= 150 -> 12
        durationSeconds <= 210 -> 16
        durationSeconds <= 330 -> 20
        durationSeconds <= 450 -> 25
        else -> 30
    }

    suspend fun direct(
        rawPrompt: String,
        aspectRatio: String,
        durationSeconds: Int
    ): CinemaProductionPlan {
        val cleanPrompt = rawPrompt.trim()
        val sceneCount = sceneCountForDuration(durationSeconds)
        val secPerScene = (durationSeconds / sceneCount).coerceAtLeast(3)
        val fallback = buildDeterministicPlan(cleanPrompt, aspectRatio, sceneCount, secPerScene)
        if (cleanPrompt.isBlank()) return fallback

        val llmJson = withTimeoutOrNull(14_000L) {
            runCatching {
                val container = AppContainer.getInstance(context)
                val configured = container.providerManager.getConfiguredProviders()
                val preferredOrder = listOf(
                    HostingProvider.GEMINI_PLATFORM_DIRECT,
                    HostingProvider.GROQ,
                    HostingProvider.CEREBRAS,
                    HostingProvider.OPENROUTER_FREE,
                    HostingProvider.MISTRAL_DIRECT,
                    HostingProvider.FIREBASE_AI_LOGIC
                )
                val provider = preferredOrder.firstOrNull { it in configured }
                    ?: configured.firstOrNull()
                    ?: return@runCatching null

                val adapter = container.providerManager.getAdapter(provider) ?: return@runCatching null
                val model = container.modelRegistry
                    .getModelsByProvider(provider)
                    .firstOrNull { it.isStrictlyZeroCost }
                    ?: return@runCatching null

                val userBrief = """
                    Story/Prompt: "$cleanPrompt"
                    Aspect Ratio: $aspectRatio
                    Target Duration: ${durationSeconds}s
                    EXACT Scene Count: $sceneCount
                    Duration per scene: ~${secPerScene}s
                """.trimIndent()

                adapter.generateChat(
                    ProviderRequest(
                        model = model,
                        prompt = userBrief,
                        systemInstruction = DIRECTOR_SYSTEM_PROMPT,
                        timeoutMs = 13_000L,
                        jsonOutputMode = true
                    )
                ).text
            }.getOrNull()
        } ?: return fallback

        return parsePlanJson(llmJson, fallback, sceneCount, secPerScene)
    }

    private fun parsePlanJson(
        raw: String,
        fallback: CinemaProductionPlan,
        sceneCount: Int,
        secPerScene: Int
    ): CinemaProductionPlan = runCatching {
        val body = raw
            .substringAfter("{", "")
            .let { if (it.isNotEmpty()) "{$it" else raw }
            .substringBeforeLast("}", "")
            .let { if (it.isNotEmpty()) "$it}" else raw }
        val json = JSONObject(body)
        val styleLock = json.optString("visual_style_lock")
            .ifBlank { fallback.visualStyleLock }
            .take(360)
        val arr = json.optJSONArray("scenes") ?: JSONArray()
        if (arr.length() == 0) return fallback

        val scenes = (0 until sceneCount).map { idx ->
            val item = arr.optJSONObject(idx % arr.length()) ?: JSONObject()
            val rawVisual = item.optString("visual_prompt_en").ifBlank {
                "${fallback.scenes[idx % fallback.scenes.size].visualPromptEn}"
            }
            val lockedVisual = if (rawVisual.contains(styleLock.take(24), ignoreCase = true)) {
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

    internal fun buildDeterministicPlan(
        cleanPrompt: String,
        aspectRatio: String,
        sceneCount: Int,
        secPerScene: Int
    ): CinemaProductionPlan {
        val lang = detectLanguage(cleanPrompt)
        val styleLock = "Consistent cinematic film photography, rich natural color grade, soft atmospheric depth, coherent protagonist and lighting across all shots, $aspectRatio framing, zero watermarks."
        val sentences = cleanPrompt
            .split(Regex("[.!?।\\n]+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(cleanPrompt.ifBlank { "A peaceful sunrise over misty mountains" }) }

        val scenes = (0 until sceneCount).map { idx ->
            val narration = sentences[idx % sentences.size].take(220)
            val beatLabel = when {
                idx == 0 -> "opening establishing wide shot"
                idx == sceneCount - 1 -> "final emotional closing shot"
                idx % 2 == 0 -> "medium storytelling frame with expressive lighting"
                else -> "close-up cinematic detail shot"
            }
            CinemaScene(
                sceneIndex = idx + 1,
                durationSec = secPerScene,
                visualPromptEn = "$cleanPrompt, scene ${idx + 1} of $sceneCount, $beatLabel. Style lock: $styleLock",
                cameraMotion = CameraMotion.entries[idx % CameraMotion.entries.size],
                narrationText = narration,
                subtitleText = narration.take(120)
            )
        }

        return CinemaProductionPlan(
            title = cleanPrompt.take(48).ifBlank { "Chronos Cinema" },
            detectedLanguage = lang,
            visualStyleLock = styleLock,
            scenes = scenes,
            usedFallbackDirector = true
        )
    }

    private fun detectLanguage(text: String): String = when {
        text.any { it in '\u0980'..'\u09FF' } -> "bn-IN"
        text.any { it in '\u0900'..'\u097F' } -> "hi-IN"
        else -> "en-US"
    }

    companion object {
        private val DIRECTOR_SYSTEM_PROMPT = """
            You are the Stage-1 Deep-Thinking Film Director inside CHRONOS APEX-V.
            Convert the user's video idea into ONE RAW JSON object (NO markdown fences, NO prose).

            Exact JSON schema:
            {
              "title": "Cinematic title",
              "detected_language": "en-US | bn-IN | hi-IN",
              "visual_style_lock": "Consistent color grade, character design, wardrobe, and lighting anchor injected into every scene.",
              "scenes": [
                {
                  "scene_index": 1,
                  "duration_sec": 6,
                  "visual_prompt_en": "Detailed English frame prompt for FLUX/Nano Banana with visual_style_lock woven in.",
                  "camera_motion": "ZOOM_IN_SLOW | ZOOM_OUT_SLOW | PAN_LEFT_TO_RIGHT | PAN_RIGHT_TO_LEFT | DRIFT_UP",
                  "narration_text": "Natural spoken narration matching the user's requested language (Bengali, Hindi, or English).",
                  "subtitle_text": "Short clean subtitle text."
                }
              ]
            }
            Output ONLY valid JSON matching the exact scene count requested.
        """.trimIndent()
    }
}
