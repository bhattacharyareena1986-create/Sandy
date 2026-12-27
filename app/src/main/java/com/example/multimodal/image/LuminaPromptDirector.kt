package com.example.multimodal.image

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

data class LuminaMasterPlan(
    val blueprint: VisualBlueprint,
    val qualityRubric: String = "",
    val lightingMood: String = "",
    val brainMode: String = "DETERMINISTIC_FALLBACK"
)

/**
 * Upgraded Stage-1 Visual Prompt Director for LUMINA APEX-X.
 *
 * Powers image planning with the real `SuperMixedEngine` multi-model brain when 2+ providers
 * are configured (falling back cleanly to the single best configured adapter when 1 key is
 * present, never silently truncating templates). Uses `maxOutputTokens >= 2048` and strict
 * JSON extraction/repair via [DirectorJsonRepair].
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
    ): VisualBlueprint = directMasterPlan(
        rawPrompt = rawPrompt,
        styleHint = styleHint,
        aspectRatioLabel = aspectRatioLabel,
        hasReferenceImage = hasReferenceImage,
        thinkingLevel = thinkingLevel
    ).blueprint

    suspend fun directMasterPlan(
        rawPrompt: String,
        styleHint: String? = null,
        aspectRatioLabel: String = "1:1",
        hasReferenceImage: Boolean = false,
        thinkingLevel: ThinkingLevelOption = ThinkingLevelOption.AUTO_3_GEAR
    ): LuminaMasterPlan {
        val cleanPrompt = rawPrompt.trim()
        val fallbackBlueprint = baseArchitect.buildDeterministicFallback(
            cleanPrompt = cleanPrompt,
            styleHint = styleHint,
            aspectRatioLabel = aspectRatioLabel,
            hasReferenceImage = hasReferenceImage
        )
        val fallback = LuminaMasterPlan(
            blueprint = fallbackBlueprint,
            qualityRubric = "Sharp subject focus, accurate anatomy, clean composition, zero artifacts, faithful to prompt.",
            brainMode = "DETERMINISTIC_FALLBACK"
        )
        if (cleanPrompt.isBlank() || !thinkingLevel.enablePromptDirector) {
            return fallback
        }

        val timeoutMs = when (thinkingLevel) {
            ThinkingLevelOption.NORMAL -> return fallback
            ThinkingLevelOption.AUTO_3_GEAR -> 9_000L
            ThinkingLevelOption.THINKING -> 12_000L
            ThinkingLevelOption.HIGH -> 16_000L
            ThinkingLevelOption.EXTREME_SUPER_POWERFUL -> 22_000L
        }
        val minTokens = maxOf(thinkingLevel.directorMaxTokens, MIN_DIRECTOR_MAX_TOKENS)

        val levelDirective = when (thinkingLevel) {
            ThinkingLevelOption.EXTREME_SUPER_POWERFUL ->
                "Apply cinema-grade art direction: exact camera optics, focal depth, volumetric light falloff, micro-surface PBR textures, color harmony palette, and rule-of-thirds composition."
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

        val (rawJson, usedBrainMode) = withTimeoutOrNull(timeoutMs) {
            runCatching {
                val container = AppContainer.getInstance(context)
                val configured = container.providerManager.getConfiguredProviders()
                if (configured.isEmpty()) return@runCatching null

                // 1) Multi-model SuperMixedEngine fusion when >= 2 providers configured
                if (configured.size >= 2) {
                    val superMixedPrompt = "$SYSTEM_PROMPT\n\n$userContent\nReturn ONLY the raw JSON object."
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
                            prompt = superMixedPrompt,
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

                // 2) Graceful single-best-adapter fallback (never silent template truncation)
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
                        prompt = userContent,
                        systemInstruction = SYSTEM_PROMPT,
                        timeoutMs = (timeoutMs - 800L).coerceAtLeast(3_000L),
                        maxOutputTokens = minTokens,
                        jsonOutputMode = true
                    )
                ).text
                singleText to "SINGLE_ADAPTER_${provider.name}"
            }.getOrNull()
        } ?: return fallback

        val obj = DirectorJsonRepair.extractJsonObject(rawJson) ?: return fallback
        val master = obj.optString("master_prompt_en").trim()
        if (master.length < 16) return fallback

        val blueprint = VisualBlueprint(
            detectedLanguage = obj.optString("detected_language").ifBlank { fallbackBlueprint.detectedLanguage },
            intentMode = if (hasReferenceImage) VisualIntentMode.EDIT_REFERENCE else VisualIntentMode.parse(obj.optString("intent_mode")),
            masterPromptEn = master.take(1_800),
            negativePrompt = obj.optString("negative_prompt").ifBlank { fallbackBlueprint.negativePrompt }.take(400),
            recommendedSteps = obj.optInt("recommended_steps", ImageProviderRouter.FLUX_2_DEV_DEFAULT_STEPS).coerceIn(4, 28),
            thinkingSummary = obj.optString("thinking_summary")
                .ifBlank { "${thinkingLevel.shortLabel}: ${fallbackBlueprint.thinkingSummary}" }
                .take(180),
            usedFallbackEnhancer = false
        )
        return LuminaMasterPlan(
            blueprint = blueprint,
            qualityRubric = obj.optString("quality_rubric")
                .ifBlank { fallback.qualityRubric }
                .take(360),
            lightingMood = obj.optString("lighting_mood").take(120),
            brainMode = usedBrainMode
        )
    }

    companion object {
        const val MIN_DIRECTOR_MAX_TOKENS = 2_048

        private val SYSTEM_PROMPT = """
            You are LuminaPromptDirector, the visual planning brain for LUMINA APEX-X.
            Convert any user prompt (English, Bengali, Hindi, Banglish, Hinglish) into ONE RAW JSON object (no markdown fences):
            {
              "detected_language": "English | Bengali | Hindi | Banglish | Hinglish",
              "intent_mode": "GENERATE | EDIT_REFERENCE | TRANSPARENT_ASSET | TYPOGRAPHY_POSTER",
              "master_prompt_en": "Rich English prompt with subject, tangible PBR micro-textures (cotton-rag weave, metal grain, raking 35-degree softbox light, ambient occlusion contact shadow), lens optics, and exact quoted text if requested.",
              "negative_prompt": "Concise defect list (flat solid color fill, smooth plastic CGI gradient, clipped highlights)",
              "recommended_steps": 26,
              "lighting_mood": "Short lighting & color palette description",
              "quality_rubric": "Concrete visual acceptance checklist for self-audit (subject accuracy, material PBR grain, anatomy, text spelling, lighting, framing).",
              "thinking_summary": "1 concise creative direction line shown inside the collapsible Visual Thinking badge."
            }
            Output ONLY valid JSON.
        """.trimIndent()
    }
}
