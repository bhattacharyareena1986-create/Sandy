package com.example.multimodal.image

import android.content.Context
import com.example.di.AppContainer
import com.example.models.HostingProvider
import com.example.providers.ProviderRequest
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Structured visual blueprint produced by Stage 1 of LUMINA APEX-X.
 */
data class VisualBlueprint(
    val detectedLanguage: String,
    val intentMode: VisualIntentMode,
    val masterPromptEn: String,
    val negativePrompt: String,
    val recommendedSteps: Int,
    val thinkingSummary: String,
    val usedFallbackEnhancer: Boolean = false
)

enum class VisualIntentMode(val wireName: String) {
    GENERATE("GENERATE"),
    EDIT_REFERENCE("EDIT_REFERENCE"),
    TRANSPARENT_ASSET("TRANSPARENT_ASSET"),
    TYPOGRAPHY_POSTER("TYPOGRAPHY_POSTER");

    companion object {
        fun parse(raw: String?): VisualIntentMode =
            entries.firstOrNull { it.wireName.equals(raw?.trim(), ignoreCase = true) } ?: GENERATE
    }
}

/**
 * Stage 1: SUPER MIXED MULTI MODEL Deep-Thinking Visual Architect.
 * Translates and upgrades any raw prompt (Bengali, Hindi, Banglish, Hinglish, voice-dictated,
 * or 3-word sketches) into a Nano Banana 3-grade VisualBlueprint JSON within a strict 6s budget.
 * Never throws or blocks image generation if the LLM chain fails or times out.
 */
class VisualPromptArchitect(
    private val context: Context
) {

    suspend fun architect(
        rawPrompt: String,
        styleHint: String? = null,
        aspectRatioLabel: String = "1:1",
        hasReferenceImage: Boolean = false
    ): VisualBlueprint {
        val cleanPrompt = rawPrompt.trim()
        val fallback = buildDeterministicFallback(cleanPrompt, styleHint, aspectRatioLabel, hasReferenceImage)
        if (cleanPrompt.isBlank()) return fallback

        val llmJson = withTimeoutOrNull(STAGE1_TIMEOUT_MS) {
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

                val userContent = buildString {
                    appendLine("User raw prompt: \"$cleanPrompt\"")
                    if (!styleHint.isNullOrBlank()) appendLine("Requested style: $styleHint")
                    appendLine("Aspect ratio: $aspectRatioLabel")
                    appendLine("Reference image attached: $hasReferenceImage")
                }

                adapter.generateChat(
                    ProviderRequest(
                        model = model,
                        prompt = userContent,
                        systemInstruction = VISUAL_REASONING_SYSTEM_PROMPT,
                        timeoutMs = 5_500L,
                        jsonOutputMode = true
                    )
                ).text
            }.getOrNull()
        } ?: return fallback

        return parseBlueprintJson(llmJson, fallback, hasReferenceImage)
    }

    private fun parseBlueprintJson(
        rawText: String,
        fallback: VisualBlueprint,
        hasReferenceImage: Boolean
    ): VisualBlueprint = runCatching {
        val jsonBody = rawText
            .substringAfter("{", "")
            .let { if (it.isNotEmpty()) "{$it" else rawText }
            .substringBeforeLast("}", "")
            .let { if (it.isNotEmpty()) "$it}" else rawText }
        val obj = JSONObject(jsonBody)

        val masterPrompt = obj.optString("master_prompt_en").trim()
        if (masterPrompt.length < 16) return fallback

        val intent = if (hasReferenceImage) {
            VisualIntentMode.EDIT_REFERENCE
        } else {
            VisualIntentMode.parse(obj.optString("intent_mode"))
        }

        VisualBlueprint(
            detectedLanguage = obj.optString("detected_language").ifBlank { fallback.detectedLanguage },
            intentMode = intent,
            masterPromptEn = masterPrompt.take(1_800),
            negativePrompt = obj.optString("negative_prompt").ifBlank { fallback.negativePrompt }.take(400),
            recommendedSteps = obj.optInt("recommended_steps", ImageProviderRouter.FLUX_2_DEV_DEFAULT_STEPS).coerceIn(4, 28),
            thinkingSummary = obj.optString("thinking_summary")
                .ifBlank { fallback.thinkingSummary }
                .take(140),
            usedFallbackEnhancer = false
        )
    }.getOrElse { fallback }

    internal fun buildDeterministicFallback(
        cleanPrompt: String,
        styleHint: String?,
        aspectRatioLabel: String,
        hasReferenceImage: Boolean
    ): VisualBlueprint {
        val lower = cleanPrompt.lowercase()
        val detectedLang = detectLanguage(cleanPrompt)
        val intent = when {
            hasReferenceImage -> VisualIntentMode.EDIT_REFERENCE
            lower.contains("transparent") || lower.contains("png") || lower.contains("sticker") || lower.contains("icon") ->
                VisualIntentMode.TRANSPARENT_ASSET
            lower.contains("poster") || lower.contains("banner") || lower.contains("logo") || lower.contains("typography") ->
                VisualIntentMode.TYPOGRAPHY_POSTER
            else -> VisualIntentMode.GENERATE
        }
        val trimmedHint = styleHint?.trim().orEmpty()
        val isAutoExact = trimmedHint.isEmpty() ||
            trimmedHint.equals("Auto (Exact Prompt)", ignoreCase = true) ||
            trimmedHint.equals("Auto", ignoreCase = true)
        val preservedPrompt = cleanPrompt.ifBlank { "Serene futuristic studio portrait" }.take(1_800)
        val master = if (isAutoExact) {
            preservedPrompt
        } else {
            val lens = when (aspectRatioLabel) {
                "16:9" -> "35mm anamorphic cinema lens, wide balanced framing"
                "9:16" -> "50mm portrait lens, vertical hero composition"
                "4:3" -> "35mm editorial lens, classic balanced framing"
                else -> "50mm f/1.4 prime lens, centered subject geometry"
            }
            buildString {
                append(preservedPrompt)
                append(", ")
                append("$trimmedHint aesthetic, ")
                append(lens)
                append(", directional key light with crisp rim separation, subtle volumetric atmosphere, ")
                append("physically-based surface textures, natural color harmony, ultra-sharp editorial finish, ")
                append("accurate anatomy, clean framing.")
            }
        }
        return VisualBlueprint(
            detectedLanguage = detectedLang,
            intentMode = intent,
            masterPromptEn = master,
            negativePrompt = DEFAULT_NEGATIVE_PROMPT,
            recommendedSteps = if (isAutoExact) 24 else ImageProviderRouter.FLUX_2_DEV_DEFAULT_STEPS,
            thinkingSummary = if (isAutoExact) {
                "Exact prompt preserved for $aspectRatioLabel frame."
            } else {
                "Composed $aspectRatioLabel frame with ${trimmedHint.lowercase()} lighting and lens geometry."
            },
            usedFallbackEnhancer = true
        )
    }

    private fun detectLanguage(text: String): String {
        val hasBengali = text.any { it in '\u0980'..'\u09FF' }
        val hasDevanagari = text.any { it in '\u0900'..'\u097F' }
        return when {
            hasBengali -> "Bengali"
            hasDevanagari -> "Hindi"
            else -> "English"
        }
    }

    companion object {
        const val STAGE1_TIMEOUT_MS = 6_000L
        const val DEFAULT_NEGATIVE_PROMPT =
            "deformed hands, extra fingers, distorted anatomy, blurry text, misspelled lettering, watermarks, low resolution noise, jpeg artifacts, overexposed highlights"

        private val VISUAL_REASONING_SYSTEM_PROMPT = """
            You are the Stage-1 Deep-Thinking Visual Architect inside LUMINA APEX-X.
            Convert the user's raw prompt (any language: English, Bengali, Hindi, Banglish, Hinglish, or short voice notes) into a single RAW JSON object (NO markdown fences, NO prose).

            Exact JSON schema:
            {
              "detected_language": "English | Bengali | Hindi | Banglish | Hinglish",
              "intent_mode": "GENERATE | EDIT_REFERENCE | TRANSPARENT_ASSET | TYPOGRAPHY_POSTER",
              "master_prompt_en": "Ultra-detailed English prompt specifying exact subject anatomy, spatial layout, camera lens (e.g. 35mm, 85mm f/1.4), key/rim/volumetric lighting geometry, physically-based textures, color hex palette, and exact quoted spelling for any requested text.",
              "negative_prompt": "Concise list of defects to avoid",
              "recommended_steps": 26,
              "thinking_summary": "1 crisp human-readable line summarizing the creative direction (max 110 chars)"
            }
            Rules:
            - recommended_steps MUST be an integer between 4 and 28 (prefer 24-28 for FLUX.2-dev studio photorealism and tactile materials).
            - Always translate non-English concepts naturally into vivid English while preserving culturally authentic clothing, architecture, and exact quoted text.
            - Output ONLY valid JSON.
        """.trimIndent()
    }
}
