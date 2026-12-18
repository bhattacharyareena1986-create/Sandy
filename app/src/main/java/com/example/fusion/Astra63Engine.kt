package com.example.fusion

import com.example.data.models.PowerStop
import org.json.JSONArray
import org.json.JSONObject

/**
 * ENGINE #1 (Rank #2): GPT-6.3 Astra
 * Grounded in OpenAI's official gpt-6.3-astra API & cognitive blueprint:
 * - Independent Judgment Module (no sycophancy; audits merits directly)
 * - Persistent Problem-Solving Loop (capped safely: 1 extra pass free, 3 paid)
 * - Visual/Frontend Design & Multimodal Specialist
 * - 60s-Style Progress Commentary
 * - Payload Sanitizer enforcing Responses API (/v1/responses) compatibility
 */
data class AstraBlueprint(
    val id: String,
    val displayName: String,
    val systemDirective: String,
    val enabledByDefault: Boolean = true
)

object Astra63Blueprints {
    const val MODULE_INDEPENDENT_JUDGMENT = "astra_independent_judgment"
    const val MODULE_PERSISTENT_LOOP = "astra_persistent_loop"
    const val MODULE_VISUAL_MULTIMODAL = "astra_visual_multimodal"
    const val MODULE_PROGRESS_COMMENTARY = "astra_progress_commentary"

    fun getBlueprints(): List<AstraBlueprint> = listOf(
        AstraBlueprint(
            id = MODULE_INDEPENDENT_JUDGMENT,
            displayName = "Independent Judgment Module",
            systemDirective = "Evaluate assumptions strictly on technical merits. Defend sound reasoning when challenged, investigate ambiguities, and correct verified errors immediately without sycophancy."
        ),
        AstraBlueprint(
            id = MODULE_PERSISTENT_LOOP,
            displayName = "Persistent Problem-Solving Loop",
            systemDirective = "Inspect prior failed hypotheses, isolate root causes across code and tests, and iterate cleanly until verified (capped at 1 extra refinement pass on Free Pool, 3 on Paid API)."
        ),
        AstraBlueprint(
            id = MODULE_VISUAL_MULTIMODAL,
            displayName = "Visual/Frontend Design & Multimodal Specialist",
            systemDirective = "Design cohesive, expressive interfaces and apply native audio/video/image scene-event analysis whenever media is attached."
        ),
        AstraBlueprint(
            id = MODULE_PROGRESS_COMMENTARY,
            displayName = "60s-Style Progress Commentary",
            systemDirective = "Emit concise upfront plans and direction-shift updates without noisy filler."
        )
    )
}

data class AstraRequestPayload(
    val model: String = "gpt-6.3-astra",
    val input: String,
    val instructions: String? = null,
    val reasoningEffort: String? = "high", // low | medium | high | xhigh | max
    val reasoningMode: String? = null,
    val serviceTier: String? = null,
    val persistentMode: Boolean = false,
    val background: Boolean = false,
    val experimentalPersistentDeadline: String? = null,
    val includeClockTool: Boolean = false
)

object Astra63Engine {

    const val MODEL_ID = "gpt-6.3-astra"
    const val RESPONSES_ENDPOINT = "https://api.openai.com/v1/responses"

    fun mapEffort(powerStop: PowerStop, allowMaxCeiling: Boolean = false): String = when (powerStop) {
        PowerStop.DEFAULT -> "medium"
        PowerStop.ULTIMATE_MAX_POWER -> "high"
        PowerStop.MAXIMUM_POWER -> if (allowMaxCeiling) "max" else "xhigh"
    }

    fun maxRefinementPasses(tier: EngineTierMode): Int = when (tier) {
        EngineTierMode.PAID_FRONTIER -> 3
        EngineTierMode.HYBRID -> 2
        EngineTierMode.FREE_POOL -> 1
    }

    /**
     * Enforces official gpt-6.3-astra API rules:
     * - Strips unsupported reasoning.mode = "pro"
     * - Strips/normalizes unsupported service_tier = "ultrafast" -> "fast"
     * - When persistentMode is enabled, sets background=true, deadline="24h", clock tool,
     *   AND strictly nullifies reasoningEffort (omitted in outbound payload).
     */
    fun sanitizeAstraPayload(payload: AstraRequestPayload): AstraRequestPayload {
        val cleanedMode = if (payload.reasoningMode.equals("pro", ignoreCase = true)) null else payload.reasoningMode
        val cleanedTier = when {
            payload.serviceTier.equals("ultrafast", ignoreCase = true) -> "fast"
            else -> payload.serviceTier
        }
        return if (payload.persistentMode) {
            payload.copy(
                model = MODEL_ID,
                reasoningEffort = null,
                reasoningMode = cleanedMode,
                serviceTier = cleanedTier,
                background = true,
                experimentalPersistentDeadline = payload.experimentalPersistentDeadline ?: "24h",
                includeClockTool = true
            )
        } else {
            payload.copy(
                model = MODEL_ID,
                reasoningMode = cleanedMode,
                serviceTier = cleanedTier,
                background = false,
                experimentalPersistentDeadline = null,
                includeClockTool = false
            )
        }
    }

    fun toResponsesApiJson(payload: AstraRequestPayload): JSONObject {
        val safe = sanitizeAstraPayload(payload)
        return JSONObject().apply {
            put("model", safe.model)
            put("input", safe.input)
            safe.instructions?.takeIf { it.isNotBlank() }?.let { put("instructions", it) }
            safe.serviceTier?.let { put("service_tier", it) }

            val reasoningObj = JSONObject()
            safe.reasoningEffort?.let { reasoningObj.put("effort", it) }
            safe.reasoningMode?.let { reasoningObj.put("mode", it) }
            if (safe.persistentMode) {
                reasoningObj.put(
                    "experimental",
                    JSONObject().put(
                        "persistent",
                        JSONObject().put("deadline", safe.experimentalPersistentDeadline ?: "24h")
                    )
                )
            }
            if (reasoningObj.length() > 0) {
                put("reasoning", reasoningObj)
            }
            if (safe.background) {
                put("background", true)
            }
            if (safe.includeClockTool) {
                put("tools", JSONArray().put(JSONObject().put("type", "clock")))
            }
        }
    }

    fun buildCognitiveDirective(
        powerStop: PowerStop,
        tier: EngineTierMode,
        overrides: EngineControlOverrides = EngineControlOverrides()
    ): String {
        val effort = mapEffort(powerStop, overrides.useMaxEffortCeiling)
        val activeModules = Astra63Blueprints.getBlueprints()
            .filterNot { it.id in overrides.disabledModuleIds }
        return buildString {
            appendLine("ENGINE IDENTITY: GPT-6.3 Astra Cognitive Architecture (effort=$effort, persistent=${overrides.astraPersistentMode}, tier=${tier.label}, max_refinement_passes=${maxRefinementPasses(tier)}).")
            activeModules.forEach { mod ->
                appendLine("- [${mod.displayName}]: ${mod.systemDirective}")
            }
        }
    }
}
