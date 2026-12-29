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
    GEMINI_THINKING_LEVEL,      // "low" | "medium" | "high" (optional "xhigh" on Neon)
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
    val minSafeOutputTokens: Int = 4096,
    val usesLegacyThinkingBudget: Boolean = false
)

object ModelCapabilityRegistry {

    private val gemma3Spec = ModelCapabilitySpec(
        canonicalIdPattern = "gemma-3|gemma-4",
        provider = null,
        paramStyle = ReasoningParamStyle.GEMMA4_THINKING_LEVEL,
        allowedEffortValues = setOf("minimal", "high"),
        supportsXhigh = false,
        supportsMinimal = true,
        supportsNoneEffort = false,
        maxChatOutputTokens = 8192,
        maxBuildOutputTokens = 16384
    )

    private val gemini25StandardSpec = ModelCapabilitySpec(
        canonicalIdPattern = "gemini-2.5-pro|gemini-2.5-flash",
        provider = null,
        paramStyle = ReasoningParamStyle.GEMINI_THINKING_LEVEL,
        allowedEffortValues = setOf("low", "medium", "high"),
        supportsXhigh = false,
        supportsMinimal = false,
        supportsNoneEffort = false,
        maxChatOutputTokens = 16384,
        maxBuildOutputTokens = 32768,
        usesLegacyThinkingBudget = true
    )

    private val gemini3And4ThinkingSpec = ModelCapabilitySpec(
        canonicalIdPattern = "gemini-3*|gemini-4*|gemini-helium*",
        provider = null,
        paramStyle = ReasoningParamStyle.GEMINI_THINKING_LEVEL,
        allowedEffortValues = setOf("minimal", "low", "medium", "high", "xhigh"),
        supportsXhigh = true,
        supportsMinimal = true,
        supportsNoneEffort = false,
        maxChatOutputTokens = 16384,
        maxBuildOutputTokens = 32768,
        usesLegacyThinkingBudget = false
    )

    private val gemini4CarbonSpec = ModelCapabilitySpec(
        canonicalIdPattern = "gemini-4-carbon|gemini-4-argon",
        provider = null,
        paramStyle = ReasoningParamStyle.GEMINI_THINKING_LEVEL,
        allowedEffortValues = setOf("low", "medium", "high"),
        supportsXhigh = false,
        supportsMinimal = false,
        supportsNoneEffort = false,
        maxChatOutputTokens = 16384,
        maxBuildOutputTokens = 32768,
        usesLegacyThinkingBudget = false
    )

    private val gemini4XhighSpec = ModelCapabilitySpec(
        canonicalIdPattern = "gemini-4-neon",
        provider = null,
        paramStyle = ReasoningParamStyle.GEMINI_THINKING_LEVEL,
        allowedEffortValues = setOf("low", "medium", "high", "xhigh"),
        supportsXhigh = true,
        supportsMinimal = false,
        supportsNoneEffort = false,
        maxChatOutputTokens = 16384,
        maxBuildOutputTokens = 32768,
        usesLegacyThinkingBudget = false
    )

    private val geminiFlashLiteSpec = ModelCapabilitySpec(
        canonicalIdPattern = "gemini-2.5-flash-lite",
        provider = null,
        paramStyle = ReasoningParamStyle.GEMINI_THINKING_LEVEL,
        allowedEffortValues = setOf("minimal", "low", "medium", "high"),
        supportsXhigh = false,
        supportsMinimal = true,
        supportsNoneEffort = false,
        maxChatOutputTokens = 8192,
        maxBuildOutputTokens = 16384,
        usesLegacyThinkingBudget = true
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

    private val groqQwenSpec = ModelCapabilitySpec(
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

    private val cerebrasGptOssSpec = ModelCapabilitySpec(
        canonicalIdPattern = "gpt-oss-120b",
        provider = HostingProvider.CEREBRAS,
        paramStyle = ReasoningParamStyle.OPENAI_REASONING_EFFORT,
        allowedEffortValues = setOf("low", "medium", "high"),
        supportsXhigh = false,
        supportsMinimal = false,
        supportsNoneEffort = false,
        maxChatOutputTokens = 8192,
        maxBuildOutputTokens = 16384
    )

    private val qwen3Spec = ModelCapabilitySpec(
        canonicalIdPattern = "qwen-3-32b|qwen-3.8-27b",
        provider = HostingProvider.CEREBRAS,
        paramStyle = ReasoningParamStyle.GROQ_QWEN_EFFORT,
        allowedEffortValues = setOf("none", "default", "low", "medium", "high"),
        supportsXhigh = false,
        supportsMinimal = false,
        supportsNoneEffort = true,
        maxChatOutputTokens = 8192,
        maxBuildOutputTokens = 16384,
        supportsJsonModeReasoningFormat = false
    )

    private val openRouterReasoningObjSpec = ModelCapabilitySpec(
        canonicalIdPattern = "deepseek/deepseek-r1:free|nvidia/nemotron-3.5-super-vl:free|google/gemma-4-26b-a4b:free",
        provider = HostingProvider.OPENROUTER_FREE,
        paramStyle = ReasoningParamStyle.OPENROUTER_REASONING_OBJECT,
        allowedEffortValues = emptySet(),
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

        if (cleanId.contains("gemma-3") || (cleanId.contains("gemma-4") && provider != HostingProvider.OPENROUTER_FREE)) {
            return gemma3Spec
        }
        if (cleanId == "gemini-4-carbon" || cleanId == "gemini-4-argon") {
            return gemini4CarbonSpec
        }
        if (cleanId == "gemini-4-neon") {
            return gemini4XhighSpec
        }
        if (cleanId.startsWith("gemini-3") || cleanId.startsWith("gemini-4") || cleanId.startsWith("gemini-helium")) {
            return gemini3And4ThinkingSpec
        }
        if (cleanId == "gemini-2.5-pro" || cleanId == "gemini-2.5-flash") {
            return gemini25StandardSpec
        }
        if (cleanId == "gemini-2.5-flash-lite") {
            return geminiFlashLiteSpec
        }
        if (provider == HostingProvider.GROQ) {
            return when {
                cleanId.startsWith("openai/gpt-oss-") -> groqGptOssSpec
                cleanId.contains("qwen") -> groqQwenSpec
                else -> standardNoThinkingSpec
            }
        }
        if (provider == HostingProvider.CEREBRAS) {
            return when {
                cleanId.contains("gpt-oss") -> cerebrasGptOssSpec
                cleanId.contains("qwen-3") -> qwen3Spec
                else -> standardNoThinkingSpec
            }
        }
        if (provider == HostingProvider.OPENROUTER_FREE) {
            return when (cleanId) {
                "deepseek/deepseek-r1:free",
                "nvidia/nemotron-3.5-super-vl:free",
                "google/gemma-4-26b-a4b:free" -> openRouterReasoningObjSpec
                else -> standardNoThinkingSpec
            }
        }
        return standardNoThinkingSpec
    }
}
