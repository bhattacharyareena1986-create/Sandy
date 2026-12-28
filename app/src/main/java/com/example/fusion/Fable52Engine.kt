package com.example.fusion

import com.example.data.models.PowerStop

/**
 * ENGINE #5 (Rank #5): Fable 5.2 (Made by the Owner)
 * Restored & upgraded Owner Cognitive Formula uniting structural problem decomposition,
 * sensory precision & UX craft, and adversarial self-polish across all $0.00 free APIs.
 */
object Fable52Engine {

    const val MODEL_ID = "fable-5.2-owner"

    const val MODULE_STRUCTURAL_ARCHITECT = "fable_structural_architect"
    const val MODULE_SENSORY_PRECISION = "fable_sensory_precision"
    const val MODULE_ADVERSARIAL_POLISH = "fable_adversarial_polish"

    fun getBlueprints(): List<CarbonBlueprint> = listOf(
        CarbonBlueprint(
            id = MODULE_STRUCTURAL_ARCHITECT,
            displayName = "Fable Structural Architect",
            inspirationDomain = "Deterministic world-building, system state & pacing",
            systemDirective = "Decompose the task into coherent modules, state transitions, and crisp architectural boundaries before generating final output so apps, games, and narratives feel purposefully engineered.",
            verificationChecklist = listOf("Clear module & state boundaries", "Deterministic end-to-end flow")
        ),
        CarbonBlueprint(
            id = MODULE_SENSORY_PRECISION,
            displayName = "Sensory Precision & Craft Director",
            inspirationDomain = "Expressive UX copy, typography, visual rhythm & detail",
            systemDirective = "Apply vivid yet disciplined domain detail, cohesive Material 3 UI hierarchy, responsive controls, and concise human-grade copy with zero generic filler.",
            verificationChecklist = listOf("Cohesive visual/narrative tone", "Zero generic filler")
        ),
        CarbonBlueprint(
            id = MODULE_ADVERSARIAL_POLISH,
            displayName = "Adversarial Self-Polish & Continuity Audit",
            inspirationDomain = "Continuity verification & zero-stub enforcement",
            systemDirective = "Audit every generated branch, edge case, saved-state invariant, and UI interaction against the user brief; resolve contradictions and eliminate TODOs or dead buttons before finalizing.",
            verificationChecklist = listOf("Zero stubs or dead affordances", "Continuity preserved")
        )
    )

    fun maxRefinementPasses(tier: EngineTierMode): Int = when (tier) {
        EngineTierMode.PAID_FRONTIER -> 3
        EngineTierMode.HYBRID -> 2
        EngineTierMode.FREE_POOL -> 2
    }

    fun stageSummaryForPowerStop(powerStop: PowerStop): String = when (powerStop) {
        PowerStop.DEFAULT -> "Structural Architect + Sensory Craft"
        PowerStop.ULTIMATE_MAX_POWER -> "Structural Architect + Sensory Precision + Continuity Pass"
        PowerStop.MAXIMUM_POWER -> "Full 3-Module Fable 5.2 Owner Formula (Structural + Sensory + Adversarial Polish)"
    }

    fun buildCognitiveDirective(
        powerStop: PowerStop,
        tier: EngineTierMode,
        overrides: EngineControlOverrides = EngineControlOverrides()
    ): String {
        val activeModules = getBlueprints().filterNot { it.id in overrides.disabledModuleIds }
        return buildString {
            appendLine(
                "ENGINE IDENTITY: Fable 5.2 (Made by the Owner — Structural Architecture, Sensory Precision & Adversarial Polish, pipeline=${stageSummaryForPowerStop(powerStop)}, tier=${tier.label}, max_refinement_passes=${maxRefinementPasses(tier)})."
            )
            activeModules.forEach { mod ->
                appendLine("- [${mod.displayName}]: ${mod.systemDirective}")
            }
        }
    }
}
