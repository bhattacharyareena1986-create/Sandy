package com.example.thinking

import com.example.models.HostingProvider
import org.json.JSONObject

/**
 * Sanitized reasoning & token parameters guaranteed compliant with provider specs.
 * Prevents HTTP 400 invalid-parameter rejections and reasoning-budget starvation.
 */
data class SanitizedRequestParams(
    val spec: ModelCapabilitySpec,
    val thinkingLevel: String? = null,
    val thinkingBudget: Int? = null,
    val reasoningEffort: String? = null,
    val groqReasoningFormat: String? = null,
    val includeReasoning: Boolean? = null,
    val openRouterReasoningEnabled: Boolean? = null,
    val maxOutputTokens: Int = RequestParameterSanitizer.DEFAULT_OUTPUT_TOKENS
)

object RequestParameterSanitizer {

    const val MIN_CHAT_OUTPUT_TOKENS = 4096
    const val DEFAULT_OUTPUT_TOKENS = 8192
    const val MIN_BUILD_OUTPUT_TOKENS = 16384

    fun sanitize(
        provider: HostingProvider,
        officialModelId: String,
        requestedEffort: String?,
        isBuildMode: Boolean = false,
        jsonModeOrToolsEnabled: Boolean = false,
        requestedMaxTokens: Int? = null
    ): SanitizedRequestParams {
        val spec = ModelCapabilityRegistry.resolve(provider, officialModelId)
        val raw = requestedEffort?.trim()?.lowercase().orEmpty()

        val floorTokens = if (isBuildMode) MIN_BUILD_OUTPUT_TOKENS else MIN_CHAT_OUTPUT_TOKENS
        val maxAllowed = if (isBuildMode) spec.maxBuildOutputTokens else spec.maxChatOutputTokens
        val safeMaxTokens = if (requestedMaxTokens != null) {
            requestedMaxTokens.coerceIn(256, MAX_ALLOWED_OUTPUT_TOKENS)
        } else {
            maxAllowed.coerceAtLeast(floorTokens).coerceAtMost(MAX_ALLOWED_OUTPUT_TOKENS)
        }

        return when (spec.paramStyle) {
            ReasoningParamStyle.GEMMA4_THINKING_LEVEL -> {
                // Gemma 4 Gemini API ONLY supports "high" (ON) or "minimal" (OFF).
                val gemmaLevel = when (raw) {
                    "", "off", "minimal", "none" -> "minimal"
                    else -> "high" // low / medium / high / xhigh / max -> high
                }
                SanitizedRequestParams(
                    spec = spec,
                    thinkingLevel = gemmaLevel,
                    maxOutputTokens = safeMaxTokens
                )
            }

            ReasoningParamStyle.GEMINI_THINKING_LEVEL -> {
                val safeLevel = when (raw) {
                    "none" -> "low" // Never send "none" to Gemini 3 or Gemini 4
                    "minimal" -> if (spec.supportsMinimal) "minimal" else "low"
                    "low" -> "low"
                    "medium" -> "medium"
                    "high" -> "high"
                    "xhigh", "max", "extreme" -> if (spec.supportsXhigh) "xhigh" else "high"
                    else -> "low"
                }
                val legacyBudget = if (spec.usesLegacyThinkingBudget) {
                    when (safeLevel) {
                        "minimal" -> 0
                        "low" -> 1024
                        "medium" -> 8192
                        else -> if (isBuildMode) 24576 else 16384
                    }
                } else {
                    null
                }
                SanitizedRequestParams(
                    spec = spec,
                    thinkingLevel = safeLevel,
                    thinkingBudget = legacyBudget,
                    maxOutputTokens = safeMaxTokens
                )
            }

            ReasoningParamStyle.GROQ_GPT_OSS_EFFORT,
            ReasoningParamStyle.GROQ_SPARK_EFFORT -> {
                // Strictly {"low", "medium", "high"}.
                val safeEffort = when (raw) {
                    "xhigh", "max", "extreme", "high" -> "high"
                    "medium" -> "medium"
                    else -> "low" // minimal / none / empty -> low
                }
                // Never send "raw" with JSON mode/tools, and NEVER pair include_reasoning + reasoning_format.
                val safeFormat = if (jsonModeOrToolsEnabled) "parsed" else "parsed"
                SanitizedRequestParams(
                    spec = spec,
                    reasoningEffort = safeEffort,
                    groqReasoningFormat = safeFormat,
                    includeReasoning = null,
                    maxOutputTokens = safeMaxTokens
                )
            }

            ReasoningParamStyle.GROQ_QWEN_EFFORT -> {
                // Allow {"none", "default", "low", "medium", "high"} (clamp xhigh -> high).
                val safeEffort = when (raw) {
                    "none" -> "none"
                    "default" -> "default"
                    "low", "minimal" -> "low"
                    "medium" -> "medium"
                    "high", "xhigh", "max", "extreme" -> "high"
                    else -> "default"
                }
                val safeFormat = if (provider == HostingProvider.GROQ && safeEffort != "none") "parsed" else null
                SanitizedRequestParams(
                    spec = spec,
                    reasoningEffort = safeEffort,
                    groqReasoningFormat = safeFormat,
                    includeReasoning = null,
                    maxOutputTokens = safeMaxTokens
                )
            }

            ReasoningParamStyle.OPENAI_REASONING_EFFORT -> {
                val safeEffort = when (raw) {
                    "", "none" -> null
                    "minimal", "low" -> "low"
                    "medium" -> "medium"
                    "high", "xhigh", "max", "extreme" -> if (spec.supportsXhigh) "xhigh" else "high"
                    else -> "medium"
                }
                SanitizedRequestParams(
                    spec = spec,
                    reasoningEffort = safeEffort,
                    maxOutputTokens = safeMaxTokens
                )
            }

            ReasoningParamStyle.OPENROUTER_REASONING_OBJECT -> {
                val enabled = raw !in setOf("", "none", "off", "minimal")
                SanitizedRequestParams(
                    spec = spec,
                    openRouterReasoningEnabled = enabled,
                    maxOutputTokens = safeMaxTokens
                )
            }

            ReasoningParamStyle.NONE -> {
                SanitizedRequestParams(
                    spec = spec,
                    maxOutputTokens = safeMaxTokens
                )
            }
        }
    }

    /**
     * Applies sanitized parameters directly onto an OpenAI-compatible chat/completions JSON payload,
     * guaranteeing mutually exclusive Groq fields are never combined and unsupported keys are absent.
     */
    fun applyToOpenAiPayload(payload: JSONObject, sanitized: SanitizedRequestParams) {
        payload.put("max_tokens", sanitized.maxOutputTokens)
        payload.remove("reasoning_effort")
        payload.remove("reasoning_format")
        payload.remove("include_reasoning")
        payload.remove("reasoning")
        payload.remove("thinking_level")
        payload.remove("thinking_budget")
        payload.remove("thinkingLevel")
        payload.remove("thinkingBudget")
        payload.remove("thinkingConfig")

        sanitized.reasoningEffort?.takeIf { it.isNotBlank() }?.let {
            payload.put("reasoning_effort", it)
        }
        // Strictly mutually exclusive: reasoning_format OR include_reasoning, never both.
        if (!sanitized.groqReasoningFormat.isNullOrBlank()) {
            payload.put("reasoning_format", sanitized.groqReasoningFormat)
        } else if (sanitized.includeReasoning != null) {
            payload.put("include_reasoning", sanitized.includeReasoning)
        }
        sanitized.openRouterReasoningEnabled?.let { enabled ->
            payload.put("reasoning", JSONObject().put("enabled", enabled))
        }
    }

    /**
     * Populates a Gemini `generationConfig` `thinkingConfig` JSON object with strict mutual
     * exclusion: Gemini 2.5* emits ONLY `thinkingBudget` (strips `thinkingLevel`), whereas
     * Gemini 3+ / 4 / helium / Gemma emits ONLY `thinkingLevel` (strips `thinkingBudget`).
     */
    fun buildExclusiveGeminiThinkingConfig(
        sanitized: SanitizedRequestParams,
        overrideLegacyBudget: Int? = null
    ): JSONObject {
        val cfg = JSONObject()
        cfg.remove("thinkingLevel")
        cfg.remove("thinkingBudget")
        cfg.remove("thinking_level")
        cfg.remove("thinking_budget")
        if (sanitized.spec.usesLegacyThinkingBudget) {
            val budget = (overrideLegacyBudget ?: sanitized.thinkingBudget ?: 1024).coerceIn(0, 24_576)
            cfg.put("thinkingBudget", budget)
        } else if (sanitized.thinkingLevel != null) {
            cfg.put("thinkingLevel", sanitized.thinkingLevel.uppercase())
        }
        return cfg
    }

    /**
     * Pure JVM-safe mutual-exclusion helper returning strictly ONE Gemini thinking key:
     * - Gemini 2.5* (`usesLegacyThinkingBudget == true`): ONLY `"thinkingBudget"` (never `"thinkingLevel"`).
     * - Gemini 3+/4 / Gemma (`usesLegacyThinkingBudget == false`): ONLY `"thinkingLevel"` (never `"thinkingBudget"`).
     */
    fun sanitizeThinkingConfigMap(
        provider: HostingProvider,
        officialModelId: String,
        requestedLevel: String?,
        requestedBudget: Int? = null,
        isBuildMode: Boolean = false
    ): Map<String, Any> {
        val sanitized = sanitize(
            provider = provider,
            officialModelId = officialModelId,
            requestedEffort = requestedLevel,
            isBuildMode = isBuildMode
        )
        return if (sanitized.spec.usesLegacyThinkingBudget) {
            val budget = (requestedBudget ?: sanitized.thinkingBudget ?: 1024).coerceIn(0, 24_576)
            mapOf("thinkingBudget" to budget)
        } else {
            val level = (sanitized.thinkingLevel ?: "low").uppercase()
            mapOf("thinkingLevel" to level)
        }
    }

    const val MIN_TEMPERATURE = 0.0
    const val DEFAULT_TEMPERATURE = 0.4
    const val MAX_TEMPERATURE = 1.5
    const val MAX_ALLOWED_OUTPUT_TOKENS = 32768
    const val MAX_STUDIO_FREE_TOKENS = MAX_ALLOWED_OUTPUT_TOKENS

    fun clampTemperature(value: Double?): Double =
        (value ?: DEFAULT_TEMPERATURE).coerceIn(MIN_TEMPERATURE, MAX_TEMPERATURE)

    fun clampStudioMaxTokens(requested: Int?, isBuildMode: Boolean, specMax: Int = MAX_ALLOWED_OUTPUT_TOKENS): Int {
        val effective = requested ?: if (isBuildMode) minOf(specMax, MAX_ALLOWED_OUTPUT_TOKENS) else DEFAULT_OUTPUT_TOKENS
        val floor = if (requested != null) 256 else if (isBuildMode) MIN_BUILD_OUTPUT_TOKENS else DEFAULT_OUTPUT_TOKENS
        val ceiling = if (requested != null) MAX_ALLOWED_OUTPUT_TOKENS else minOf(specMax, MAX_ALLOWED_OUTPUT_TOKENS)
        return effective.coerceIn(minOf(floor, ceiling), maxOf(floor, ceiling))
    }

    fun applyStudioOverrides(
        payload: JSONObject,
        temperature: Double?,
        supportsJsonMode: Boolean,
        jsonOutputMode: Boolean
    ) {
        payload.put("temperature", clampTemperature(temperature))
        if (jsonOutputMode && supportsJsonMode) {
            payload.put("response_format", JSONObject().put("type", "json_object"))
        } else {
            payload.remove("response_format")
        }
    }
}
