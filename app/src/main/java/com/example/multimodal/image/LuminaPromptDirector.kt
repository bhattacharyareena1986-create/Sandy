package com.example.multimodal.image

import android.content.Context
import com.example.data.models.ThinkingLevelOption
import com.example.di.AppContainer
import com.example.models.HostingProvider
import com.example.providers.ProviderRequest
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Upgraded Stage-1 Visual Prompt Director for LUMINA APEX-X.
 * Respects the user's selected ThinkingLevelOption:
 *  - NORMAL: Instant deterministic composition (no extra LLM latency).
 *  - AUTO_3_GEAR / THINKING / HIGH / EXTREME_SUPER_POWERFUL: LLM-directed visual reasoning
 *    producing a collapsible "Visual Thinking" brief, master English prompt, and negative prompt.
 */
class LuminaPromptDirector(
    private val context: Context
) {
    private val baseArchitect = VisualPromptArchitect(context)

    suspend fun direct(
        rawPrompt: String,
        styleHint: String? = null,
        aspectRatioLabel: String = "1:1",
        hasReferenceImage: Boolean = false,
        thinkingLevel: ThinkingLevelOption = ThinkingLevelOption.AUTO_3_GEAR
    ): VisualBlueprint {
        val cleanPrompt = rawPrompt.trim()
        val fallback = baseArchitect.buildDeterministicFallback(
            cleanPrompt = cleanPrompt,
            styleHint = styleHint,
            aspectRatioLabel = aspectRatioLabel,
            hasReferenceImage = hasReferenceImage
        )
        if (cleanPrompt.isBlank() || !thinkingLevel.enablePromptDirector) {
            return fallback
        }

        val timeoutMs = when (thinkingLevel) {
            ThinkingLevelOption.NORMAL -> return fallback
            ThinkingLevelOption.AUTO_3_GEAR -> 5_500L
            ThinkingLevelOption.THINKING -> 7_500L
            ThinkingLevelOption.HIGH -> 10_000L
            ThinkingLevelOption.EXTREME_SUPER_POWERFUL -> 14_000L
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

                val levelDirective = when (thinkingLevel) {
                    ThinkingLevelOption.EXTREME_SUPER_POWERFUL ->
                        "Apply cinema-grade art direction: exact camera optics, focal depth, volumetric light falloff, micro-surface PBR textures, color harmony hex palette, and composition rule-of-thirds."
                    ThinkingLevelOption.HIGH ->
                        "Apply detailed editorial art direction with precise lighting, lens, textures, and negative constraints."
                    else ->
                        "Produce a crisp, vivid visual prompt with clear subject, style, lighting, and lens."
                }

                val userContent = buildString {
                    appendLine("Thinking level: ${thinkingLevel.label}")
                    appendLine("Direction note: $levelDirective")
                    appendLine("User raw prompt: \"$cleanPrompt\"")
                    if (!styleHint.isNullOrBlank()) appendLine("Style preset: $styleHint")
                    appendLine("Aspect ratio: $aspectRatioLabel")
                    appendLine("Reference image attached: $hasReferenceImage")
                }

                adapter.generateChat(
                    ProviderRequest(
                        model = model,
                        prompt = userContent,
                        systemInstruction = SYSTEM_PROMPT,
                        timeoutMs = (timeoutMs - 500L).coerceAtLeast(3_000L),
                        maxOutputTokens = thinkingLevel.directorMaxTokens,
                        jsonOutputMode = true
                    )
                ).text
            }.getOrNull()
        } ?: return fallback

        return runCatching {
            val jsonBody = llmJson
                .substringAfter("{", "")
                .let { if (it.isNotEmpty()) "{$it" else llmJson }
                .substringBeforeLast("}", "")
                .let { if (it.isNotEmpty()) "$it}" else llmJson }
            val obj = JSONObject(jsonBody)
            val master = obj.optString("master_prompt_en").trim()
            if (master.length < 16) return fallback
            VisualBlueprint(
                detectedLanguage = obj.optString("detected_language").ifBlank { fallback.detectedLanguage },
                intentMode = if (hasReferenceImage) VisualIntentMode.EDIT_REFERENCE else VisualIntentMode.parse(obj.optString("intent_mode")),
                masterPromptEn = master.take(1_800),
                negativePrompt = obj.optString("negative_prompt").ifBlank { fallback.negativePrompt }.take(400),
                recommendedSteps = obj.optInt("recommended_steps", 4).coerceIn(4, 8),
                thinkingSummary = obj.optString("thinking_summary")
                    .ifBlank { "${thinkingLevel.shortLabel}: ${fallback.thinkingSummary}" }
                    .take(180),
                usedFallbackEnhancer = false
            )
        }.getOrElse { fallback }
    }

    companion object {
        private val SYSTEM_PROMPT = """
            You are LuminaPromptDirector, the visual planning brain for LUMINA APEX-X.
            Convert any user prompt (English, Bengali, Hindi, Banglish, Hinglish) into ONE RAW JSON object (no markdown fences):
            {
              "detected_language": "English | Bengali | Hindi | Banglish | Hinglish",
              "intent_mode": "GENERATE | EDIT_REFERENCE | TRANSPARENT_ASSET | TYPOGRAPHY_POSTER",
              "master_prompt_en": "Rich English prompt with subject, environment, lighting, lens, materials, and exact quoted text if requested.",
              "negative_prompt": "Concise defect list",
              "recommended_steps": 4,
              "thinking_summary": "1 concise creative direction line shown inside the collapsible Visual Thinking badge."
            }
            Output ONLY valid JSON.
        """.trimIndent()
    }
}
