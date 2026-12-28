package com.example.thinking

import com.example.data.models.PowerStop
import com.example.data.models.ThinkingMode
import com.example.models.HostingProvider
import com.example.models.ModelMetadata
import com.google.firebase.ai.type.ThinkingLevel

/**
 * Validated per-model reasoning parameter binding compounding ThinkingMode x PowerStop.
 * Guarantees unsupported fields are NEVER injected into API requests, and never mixes
 * reasoning_effort with thinking_level.
 */
data class ProviderReasoningConfiguration(
    val requestedThinkingMode: ThinkingMode,
    val requestedPowerStop: PowerStop,
    val nativeThinkingSupported: Boolean,
    val firebaseThinkingLevel: ThinkingLevel?,
    val openAiReasoningEffort: String?,
    val groqReasoningFormat: String?,
    val openRouterReasoningEnabled: Boolean,
    val appliedModeLabel: String,
    val validationNotes: String,
    val usesStructuredPromptVerification: Boolean
)

/**
 * Registry of exact provider/model native reasoning parameter support grounded in Dec 2026 specs.
 */
object ReasoningCapabilityRegistry {

    private val FIREBASE_LOW_ONLY_MINIMAL_BANNED = setOf(
        "gemini-2.5-pro",
        "gemini-2.5-flash"
    )

    private val FIREBASE_MINIMAL_CAPABLE = setOf(
        "gemini-3.8-flash",
        "gemini-2.5-flash-lite",
        "gemma-3-27b-it"
    )

    private val GROQ_REASONING_MODELS = setOf(
        "openai/gpt-oss-120b",
        "openai/gpt-oss-20b",
        "qwen/qwen3.8-27b"
    )

    private val OPENAI_REASONING_EFFORT_MODELS = setOf(
        "gemini-3.8-flash",
        "gemini-2.5-pro",
        "gemini-2.5-flash",
        "gemini-2.5-flash-lite",
        "openai/gpt-oss-120b",
        "openai/gpt-oss-20b",
        "gpt-oss-120b",
        "qwen-3.8-27b",
        "qwen/qwen3.8-27b"
    )

    fun supportsFirebaseThinkingLevel(officialModelId: String, level: ThinkingLevel): Boolean {
        return when {
            officialModelId in FIREBASE_LOW_ONLY_MINIMAL_BANNED ->
                level == ThinkingLevel.LOW || level == ThinkingLevel.MEDIUM || level == ThinkingLevel.HIGH
            officialModelId in FIREBASE_MINIMAL_CAPABLE || officialModelId.startsWith("gemini-3") || officialModelId.startsWith("gemini-4") ->
                level == ThinkingLevel.MINIMAL || level == ThinkingLevel.LOW ||
                    level == ThinkingLevel.MEDIUM || level == ThinkingLevel.HIGH
            else -> level == ThinkingLevel.LOW || level == ThinkingLevel.MEDIUM || level == ThinkingLevel.HIGH
        }
    }

    fun supportsOpenAiReasoningEffort(model: ModelMetadata): Boolean {
        return model.reasoningEffortParamSupported ||
            model.officialModelId in OPENAI_REASONING_EFFORT_MODELS
    }

    fun requiresGroqParsedFormat(model: ModelMetadata): Boolean {
        return model.groqParsedReasoningRequired ||
            (model.hostingProvider == HostingProvider.GROQ && model.officialModelId in GROQ_REASONING_MODELS)
    }

    fun supportsReasoningObject(model: ModelMetadata): Boolean {
        return model.supportsReasoningObject ||
            model.officialModelId in setOf(
                "deepseek/deepseek-r1:free",
                "nvidia/nemotron-3.5-super-vl:free",
                "google/gemma-4-26b-a4b:free"
            )
    }
}

/**
 * Translates UI (ThinkingMode, PowerStop) cleanly into validated provider-native settings
 * without ever emitting undocumented fields or unsupported enum values.
 */
object NativeThinkingAdapter {

    fun resolveReasoningEffort(mode: ThinkingMode, power: PowerStop): String {
        return when {
            power == PowerStop.MAXIMUM_POWER ||
                mode == ThinkingMode.SUPER_EXTREME ||
                (mode == ThinkingMode.CRITICAL && power == PowerStop.ULTIMATE_MAX_POWER) -> "xhigh"
            power == PowerStop.ULTIMATE_MAX_POWER || mode == ThinkingMode.CRITICAL -> "high"
            mode == ThinkingMode.HIGH -> "medium"
            else -> "low"
        }
    }

    fun resolveForModel(
        model: ModelMetadata,
        thinkingMode: ThinkingMode,
        powerStop: PowerStop = PowerStop.DEFAULT
    ): ProviderReasoningConfiguration {
        val compoundedEffort = resolveReasoningEffort(thinkingMode, powerStop)

        if (model.hostingProvider == HostingProvider.FIREBASE_AI_LOGIC) {
            val isGemma = model.officialModelId.contains("gemma", ignoreCase = true)
            if (isGemma) {
                val gemmaSanitized = RequestParameterSanitizer.sanitize(
                    provider = model.hostingProvider,
                    officialModelId = model.officialModelId,
                    requestedEffort = if (thinkingMode == ThinkingMode.NORMAL && powerStop == PowerStop.DEFAULT) "minimal" else compoundedEffort
                )
                val gemmaLevel = if (gemmaSanitized.thinkingLevel == "minimal") ThinkingLevel.MINIMAL else ThinkingLevel.HIGH
                val gemmaLabel = if (gemmaLevel == ThinkingLevel.MINIMAL) "MINIMAL" else "HIGH"
                return ProviderReasoningConfiguration(
                    requestedThinkingMode = thinkingMode,
                    requestedPowerStop = powerStop,
                    nativeThinkingSupported = true,
                    firebaseThinkingLevel = gemmaLevel,
                    openAiReasoningEffort = null,
                    groqReasoningFormat = null,
                    openRouterReasoningEnabled = false,
                    appliedModeLabel = "Gemma4.ThinkingLevel.$gemmaLabel (${powerStop.displayName})",
                    validationNotes = "Gemma 4 official spec allows only HIGH (on) or MINIMAL (off) -> $gemmaLabel",
                    usesStructuredPromptVerification = thinkingMode != ThinkingMode.NORMAL || powerStop != PowerStop.DEFAULT
                )
            }
            val targetLevel = when (compoundedEffort) {
                "minimal", "low" -> {
                    if (thinkingMode == ThinkingMode.NORMAL &&
                        powerStop == PowerStop.DEFAULT &&
                        ReasoningCapabilityRegistry.supportsFirebaseThinkingLevel(
                            model.officialModelId,
                            ThinkingLevel.MINIMAL
                        )
                    ) {
                        ThinkingLevel.MINIMAL
                    } else {
                        ThinkingLevel.LOW
                    }
                }
                "medium" -> ThinkingLevel.MEDIUM
                else -> ThinkingLevel.HIGH
            }

            val levelLabel = when (targetLevel) {
                ThinkingLevel.MINIMAL -> "MINIMAL"
                ThinkingLevel.LOW -> "LOW"
                ThinkingLevel.MEDIUM -> "MEDIUM"
                ThinkingLevel.HIGH -> "HIGH"
                else -> targetLevel.toString()
            }

            return ProviderReasoningConfiguration(
                requestedThinkingMode = thinkingMode,
                requestedPowerStop = powerStop,
                nativeThinkingSupported = model.supportsNativeThinking,
                firebaseThinkingLevel = if (model.supportsNativeThinking) targetLevel else null,
                openAiReasoningEffort = null,
                groqReasoningFormat = null,
                openRouterReasoningEnabled = false,
                appliedModeLabel = if (model.supportsNativeThinking) {
                    "Firebase.ThinkingLevel.$levelLabel (${powerStop.displayName})"
                } else {
                    "Standard (${powerStop.displayName})"
                },
                validationNotes = "Compounded (${thinkingMode.displayName}, ${powerStop.displayName}) -> Firebase ThinkingLevel=$levelLabel",
                usesStructuredPromptVerification = thinkingMode != ThinkingMode.NORMAL || powerStop != PowerStop.DEFAULT
            )
        }

        if (ReasoningCapabilityRegistry.supportsReasoningObject(model)) {
            val enabled = thinkingMode != ThinkingMode.NORMAL || powerStop != PowerStop.DEFAULT
            return ProviderReasoningConfiguration(
                requestedThinkingMode = thinkingMode,
                requestedPowerStop = powerStop,
                nativeThinkingSupported = true,
                firebaseThinkingLevel = null,
                openAiReasoningEffort = null,
                groqReasoningFormat = null,
                openRouterReasoningEnabled = enabled,
                appliedModeLabel = "reasoning={enabled:$enabled}",
                validationNotes = "OpenRouter reasoning object enabled=$enabled for ${model.officialModelId}",
                usesStructuredPromptVerification = enabled
            )
        }

        val isGroq = model.hostingProvider == HostingProvider.GROQ
        val isGroqGptOss = isGroq && model.officialModelId.contains("gpt-oss", ignoreCase = true)
        val isGroqQwen = isGroq && model.officialModelId.contains("qwen", ignoreCase = true)

        val supportsEffort = isGroqGptOss || isGroqQwen || ReasoningCapabilityRegistry.supportsOpenAiReasoningEffort(model)
        if (supportsEffort) {
            val sanitized = RequestParameterSanitizer.sanitize(
                provider = model.hostingProvider,
                officialModelId = model.officialModelId,
                requestedEffort = compoundedEffort
            )
            val clampedEffort = sanitized.reasoningEffort ?: compoundedEffort
            val groqFormat = sanitized.groqReasoningFormat
            val formatSuffix = groqFormat?.let { " + reasoning_format=$it" }.orEmpty()
            return ProviderReasoningConfiguration(
                requestedThinkingMode = thinkingMode,
                requestedPowerStop = powerStop,
                nativeThinkingSupported = true,
                firebaseThinkingLevel = null,
                openAiReasoningEffort = clampedEffort,
                groqReasoningFormat = groqFormat,
                openRouterReasoningEnabled = false,
                appliedModeLabel = "reasoning_effort=$clampedEffort$formatSuffix",
                validationNotes = "Validated reasoning_effort=$clampedEffort$formatSuffix for ${model.officialModelId}",
                usesStructuredPromptVerification = thinkingMode != ThinkingMode.NORMAL || powerStop != PowerStop.DEFAULT
            )
        }

        return ProviderReasoningConfiguration(
            requestedThinkingMode = thinkingMode,
            requestedPowerStop = powerStop,
            nativeThinkingSupported = false,
            firebaseThinkingLevel = null,
            openAiReasoningEffort = null,
            groqReasoningFormat = null,
            openRouterReasoningEnabled = false,
            appliedModeLabel = "Prompt-Guided (${thinkingMode.displayName} / ${powerStop.displayName})",
            validationNotes = "${model.officialModelId} omits unsupported reasoning fields; uses structured verification",
            usesStructuredPromptVerification = thinkingMode != ThinkingMode.NORMAL || powerStop != PowerStop.DEFAULT
        )
    }
}

object ThinkingModeManager {
    fun allModes(): List<ThinkingMode> = ThinkingMode.entries
    fun allPowerStops(): List<PowerStop> = PowerStop.entries

    fun badgeSummary(mode: ThinkingMode): String = when (mode) {
        ThinkingMode.NORMAL -> "Fast route • low native reasoning"
        ThinkingMode.HIGH -> "Deep native reasoning • red-team verification"
        ThinkingMode.CRITICAL -> "Decompose -> parallel specialists -> red-team -> synthesis"
        ThinkingMode.SUPER_EXTREME -> "All healthy free models in parallel + research + verification"
    }
}
