package com.example.thinking

import com.example.models.HostingProvider

/**
 * Centralized per-model capability specification grounded in official provider docs.
 * Used by [RequestParameterSanitizer] before every outgoing HTTP / SDK call so zero
 * invalid parameters cause HTTP 400 errors.
 */
enum class ReasoningParamStyle {
    NONE,
    GEMMA4_THINKING_LEVEL,      // "high" (ON) or "minimal" (OFF) only
    GEMINI_THINKING_LEVEL,      // "low" | "medium" | "high" (optional "xhigh" on Hydrogen/Neon)
    GROQ_GPT_OSS_EFFORT,        // "low" | "medium" | "high" + parsed/hidden format
    GROQ_QWEN_EFFORT,           // "none" | "default" | "low" | "medium" | "high"
    GROQ_SPARK_EFFORT,          // "low" | "medium" | "high" (clamped safely)
    OPENAI_REASONING_EFFORT,    // standard OpenAI-compatible reasoning_effort
    OPENROUTER_REASONING_OBJECT // {"reasoning": {"enabled": true/false}}
}

data class ModelCapabilitySpec(
    val canonicalIdPattern: String,
    val provider: HostingProvider?,
    val paramStyle: ReasoningParamStyle,
    val allowedEffortValues: Set<String>,
    val supportsXhigh: Boolean = false,
    val supportsMinimal: Boolean = false,
    val supportsNoneEffort: Boolean = false,
    val maxChatOutputTokens: Int = 8192,
    val maxBuildOutputTokens: Int = 16384,
    val supportsJsonModeReasoningFormat: Boolean = false,
    val minSafeOutputTokens: Int = 4096
)

object ModelCapabilityRegistry {

    private val gemma4Spec = ModelCapabilitySpec(
        canonicalIdPattern = "gemma-4",
        provider = null,
        paramStyle = ReasoningParamStyle.GEMMA4_THINKING_LEVEL,
        allowedEffortValues = setOf("minimal", "high"),
        supportsXhigh = false,
        supportsMinimal = true,
        supportsNoneEffort = false,
        maxChatOutputTokens = 8192,
        maxBuildOutputTokens = 16384
    )

    private val gemini4XhighSpec = ModelCapabilitySpec(
        canonicalIdPattern = "gemini-4-hydrogen|gemini-4-neon",
        provider = null,
        paramStyle = ReasoningParamStyle.GEMINI_THINKING_LEVEL,
        allowedEffortValues = setOf("low", "medium", "high", "xhigh"),
        supportsXhigh = true,
        supportsMinimal = false,
        supportsNoneEffort = false,
        maxChatOutputTokens = 16384,
        maxBuildOutputTokens = 32768
    )

    private val gemini34StandardSpec = ModelCapabilitySpec(
        canonicalIdPattern = "gemini-4|gemini-3.8-flash",
        provider = null,
        paramStyle = ReasoningParamStyle.GEMINI_THINKING_LEVEL,
        allowedEffortValues = setOf("low", "medium", "high"),
        supportsXhigh = false,
        supportsMinimal = false,
        supportsNoneEffort = false,
        maxChatOutputTokens = 16384,
        maxBuildOutputTokens = 32768
    )

    private val geminiFlashLiteSpec = ModelCapabilitySpec(
        canonicalIdPattern = "gemini-3.5-flash-lite|gemini-3.6-flash",
        provider = null,
        paramStyle = ReasoningParamStyle.GEMINI_THINKING_LEVEL,
        allowedEffortValues = setOf("minimal", "low", "medium", "high"),
        supportsXhigh = false,
        supportsMinimal = true,
        supportsNoneEffort = false,
        maxChatOutputTokens = 8192,
        maxBuildOutputTokens = 16384
    )

    private val groqGptOssSpec = ModelCapabilitySpec(
        canonicalIdPattern = "openai/gpt-oss-",
        provider = HostingProvider.GROQ,
        paramStyle = ReasoningParamStyle.GROQ_GPT_OSS_EFFORT,
        allowedEffortValues = setOf("low", "medium", "high"),
        supportsXhigh = false,
        supportsMinimal = false,
        supportsNoneEffort = false,
        maxChatOutputTokens = 8192,
        maxBuildOutputTokens = 16384,
        supportsJsonModeReasoningFormat = true
    )

    private val groqQwen38Spec = ModelCapabilitySpec(
        canonicalIdPattern = "qwen/qwen3.8-27b",
        provider = HostingProvider.GROQ,
        paramStyle = ReasoningParamStyle.GROQ_QWEN_EFFORT,
        allowedEffortValues = setOf("none", "default", "low", "medium", "high"),
        supportsXhigh = false,
        supportsMinimal = false,
        supportsNoneEffort = true,
        maxChatOutputTokens = 8192,
        maxBuildOutputTokens = 16384,
        supportsJsonModeReasoningFormat = true
    )

    private val groqMuseSparkSpec = ModelCapabilitySpec(
        canonicalIdPattern = "meta-models/muse-spark-open",
        provider = HostingProvider.GROQ,
        paramStyle = ReasoningParamStyle.GROQ_SPARK_EFFORT,
        allowedEffortValues = setOf("low", "medium", "high"),
        supportsXhigh = false,
        supportsMinimal = false,
        supportsNoneEffort = false,
        maxChatOutputTokens = 8192,
        maxBuildOutputTokens = 16384,
        supportsJsonModeReasoningFormat = true
    )

    private val openRouterReasoningObjSpec = ModelCapabilitySpec(
        canonicalIdPattern = "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free",
        provider = HostingProvider.OPENROUTER_FREE,
        paramStyle = ReasoningParamStyle.OPENROUTER_REASONING_OBJECT,
        allowedEffortValues = emptySet(),
        maxChatOutputTokens = 8192,
        maxBuildOutputTokens = 16384
    )

    private val openRouterEffortSpec = ModelCapabilitySpec(
        canonicalIdPattern = "meta/muse-ember-1.1:free|z-ai/glm-5.3:free|nvidia/nemotron-3-ultra-550b-a55b:free",
        provider = HostingProvider.OPENROUTER_FREE,
        paramStyle = ReasoningParamStyle.OPENAI_REASONING_EFFORT,
        allowedEffortValues = setOf("low", "medium", "high"),
        supportsXhigh = false,
        supportsMinimal = false,
        supportsNoneEffort = false,
        maxChatOutputTokens = 8192,
        maxBuildOutputTokens = 16384
    )

    private val standardNoThinkingSpec = ModelCapabilitySpec(
        canonicalIdPattern = "*",
        provider = null,
        paramStyle = ReasoningParamStyle.NONE,
        allowedEffortValues = emptySet(),
        maxChatOutputTokens = 8192,
        maxBuildOutputTokens = 16384
    )

    fun resolve(provider: HostingProvider, officialModelId: String): ModelCapabilitySpec {
        val cleanId = officialModelId.trim().lowercase().removePrefix("models/")

        if (cleanId.contains("gemma-4")) {
            return gemma4Spec
        }
        if (cleanId == "gemini-4-hydrogen" || cleanId == "gemini-4-neon") {
            return gemini4XhighSpec
        }
        if (cleanId.startsWith("gemini-4") || cleanId == "gemini-3.8-flash") {
            return gemini34StandardSpec
        }
        if (cleanId == "gemini-3.5-flash-lite") {
            return geminiFlashLiteSpec
        }
        if (cleanId == "gemini-3.6-flash") {
            return gemini34StandardSpec.copy(canonicalIdPattern = "gemini-3.6-flash")
        }
        if (provider == HostingProvider.GROQ) {
            return when {
                cleanId.startsWith("openai/gpt-oss-") -> groqGptOssSpec
                cleanId.contains("qwen3.8") || cleanId.contains("qwen/qwen3.8") -> groqQwen38Spec
                cleanId.contains("muse-spark-open") -> groqMuseSparkSpec
                else -> standardNoThinkingSpec
            }
        }
        if (provider == HostingProvider.OPENROUTER_FREE) {
            return when {
                cleanId == "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free" -> openRouterReasoningObjSpec
                cleanId in setOf(
                    "meta/muse-ember-1.1:free",
                    "z-ai/glm-5.3:free",
                    "nvidia/nemotron-3-ultra-550b-a55b:free"
                ) -> openRouterEffortSpec
                else -> standardNoThinkingSpec
            }
        }
        return standardNoThinkingSpec
    }
}
