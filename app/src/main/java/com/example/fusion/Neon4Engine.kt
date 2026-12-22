package com.example.fusion

import com.example.data.models.PowerStop
import org.json.JSONArray
import org.json.JSONObject

/**
 * ENGINE #2 (Rank #3): Gemini 4 Neon
 * Grounded in Google DeepMind's official gemini-4-neon Interactions API architecture:
 * - Unified-Context Fast Systems Engineer (1,048,576 unified context window)
 * - Strict Native Tool & Schema Discipline
 * - Long-Decode & Continuation Manager (>65,536 sync output threshold)
 * - Sanitizer blocking minimal thinking_level, temperature/top_p/top_k, and explicit caching
 */
data class NeonBlueprint(
    val id: String,
    val displayName: String,
    val systemDirective: String,
    val enabledByDefault: Boolean = true
)

object Neon4Blueprints {
    const val MODULE_UNIFIED_SYSTEMS = "neon_unified_systems"
    const val MODULE_NATIVE_SCHEMA = "neon_native_tool_schema"
    const val MODULE_LONG_DECODE = "neon_long_decode_continuation"

    fun getBlueprints(): List<NeonBlueprint> = listOf(
        NeonBlueprint(
            id = MODULE_UNIFIED_SYSTEMS,
            displayName = "Unified-Context Fast Systems Engineer",
            systemDirective = "Synthesize large codebases, math, science, and multimodal inputs across a unified 1,048,576-token window with rapid time-to-insight."
        ),
        NeonBlueprint(
            id = MODULE_NATIVE_SCHEMA,
            displayName = "Strict Native Tool & Schema Discipline",
            systemDirective = "Use strict JSON schemas and native function declarations cleanly without raw-text pseudo tool calls."
        ),
        NeonBlueprint(
            id = MODULE_LONG_DECODE,
            displayName = "Long-Decode & Continuation Manager",
            systemDirective = "Monitor output budgets against the 65,536 sync token cap and automatically prepare continuation state / background execution for long code generation."
        )
    )
}

data class NeonRequestPayload(
    val model: String = "gemini-4-neon",
    val input: String,
    val thinkingLevel: String = "high", // low | medium | high | xhigh (NEVER minimal)
    val temperature: Double? = null,
    val topP: Double? = null,
    val topK: Int? = null,
    val cachedContent: String? = null,
    val previousInteractionId: String? = null,
    val thoughtSignatures: List<String> = emptyList(),
    val expectedOutputTokens: Int = 8_192,
    val background: Boolean = false,
    val timeoutMs: Long = Neon4Engine.MAX_INTERACTIVE_TIMEOUT_MS
)

object Neon4Engine {

    const val MODEL_ID = "gemini-4-neon"
    const val UNIFIED_CONTEXT_WINDOW_TOKENS = 1_048_576
    const val SYNC_OUTPUT_CAP_TOKENS = 65_536
    const val MAX_INTERACTIVE_TIMEOUT_MS = 90_000L
    const val MIN_CLIENT_TIMEOUT_MS = 900_000L // 15 minutes (strictly background mode)

    fun mapThinkingLevel(powerStop: PowerStop): String = when (powerStop) {
        PowerStop.DEFAULT -> "medium"
        PowerStop.ULTIMATE_MAX_POWER -> "high"
        PowerStop.MAXIMUM_POWER -> "xhigh"
    }

    /**
     * Enforces official gemini-4-neon Interactions API compatibility rules:
     * - NEVER emits thinking_level = "minimal" (upgrades to "medium").
     * - NEVER emits temperature, top_p, top_k (all nullified).
     * - NEVER emits cachedContent (implicit caching only).
     * - Preserves previousInteractionId and exact thoughtSignatures untouched.
     * - Sets background = true for >65,536 output tokens and enforces 15m timeout ONLY for background jobs;
     *   interactive requests are capped at 90s.
     */
    fun sanitizeNeonPayload(payload: NeonRequestPayload): NeonRequestPayload {
        val safeLevel = when (payload.thinkingLevel.trim().lowercase()) {
            "low", "medium", "high", "xhigh" -> payload.thinkingLevel.trim().lowercase()
            "minimal" -> "medium"
            else -> "high"
        }
        val needsBackground = payload.background || payload.expectedOutputTokens > SYNC_OUTPUT_CAP_TOKENS
        val safeTimeoutMs = if (needsBackground) {
            payload.timeoutMs.coerceAtLeast(MIN_CLIENT_TIMEOUT_MS)
        } else {
            payload.timeoutMs.coerceIn(5_000L, MAX_INTERACTIVE_TIMEOUT_MS)
        }
        return payload.copy(
            model = MODEL_ID,
            thinkingLevel = safeLevel,
            temperature = null,
            topP = null,
            topK = null,
            cachedContent = null,
            previousInteractionId = payload.previousInteractionId,
            thoughtSignatures = payload.thoughtSignatures.distinct(),
            background = needsBackground,
            timeoutMs = safeTimeoutMs
        )
    }

    fun toInteractionsApiJson(payload: NeonRequestPayload): JSONObject {
        val safe = sanitizeNeonPayload(payload)
        return JSONObject().apply {
            put("model", safe.model)
            put("input", safe.input)
            put(
                "generation_config",
                JSONObject().put("thinking_level", safe.thinkingLevel)
            )
            safe.previousInteractionId?.takeIf { it.isNotBlank() }?.let {
                put("previous_interaction_id", it)
            }
            if (safe.thoughtSignatures.isNotEmpty()) {
                put("thought_signatures", JSONArray(safe.thoughtSignatures))
            }
            if (safe.background) {
                put("background", true)
            }
        }
    }

    fun buildCognitiveDirective(
        powerStop: PowerStop,
        tier: EngineTierMode,
        overrides: EngineControlOverrides = EngineControlOverrides()
    ): String {
        val thinkingLevel = mapThinkingLevel(powerStop)
        val activeModules = Neon4Blueprints.getBlueprints()
            .filterNot { it.id in overrides.disabledModuleIds }
        return buildString {
            appendLine("ENGINE IDENTITY: Gemini 4 Neon Systems Architecture (thinking_level=$thinkingLevel, unified_window=$UNIFIED_CONTEXT_WINDOW_TOKENS, tier=${tier.label}).")
            activeModules.forEach { mod ->
                appendLine("- [${mod.displayName}]: ${mod.systemDirective}")
            }
        }
    }
}
