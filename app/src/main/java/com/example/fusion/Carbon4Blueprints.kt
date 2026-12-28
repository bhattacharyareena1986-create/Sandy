package com.example.fusion

import com.example.data.models.PowerStop

/**
 * ENGINE #4 (Rank #4): Carbon 4
 * Formalizes the 4 Cognitive Blueprints & 5-Layer RMoA scaling for Carbon 4:
 * - gemini_carbon_architect
 * - claude_code_craft_critic
 * - web_research_grounder
 * - residual_master_judge
 */
data class CarbonBlueprint(
    val id: String,
    val displayName: String,
    val inspirationDomain: String,
    val systemDirective: String,
    val verificationChecklist: List<String>,
    val enabledByDefault: Boolean = true
)

object Carbon4Blueprints {
    const val GEMINI_CARBON_ARCHITECT = "gemini_carbon_architect"
    const val CLAUDE_CODE_CRAFT_CRITIC = "claude_code_craft_critic"
    const val WEB_RESEARCH_GROUNDER = "web_research_grounder"
    const val RESIDUAL_MASTER_JUDGE = "residual_master_judge"

    fun getBlueprints(): List<CarbonBlueprint> = listOf(
        CarbonBlueprint(
            id = GEMINI_CARBON_ARCHITECT,
            displayName = "Gemini Carbon Architect",
            inspirationDomain = "Deep systems architecture & multimodal planning",
            systemDirective = "Produce first-principles state machines, clear component boundaries, and zero-omission architecture blueprints.",
            verificationChecklist = listOf("State transitions valid", "UI & layout responsive")
        ),
        CarbonBlueprint(
            id = CLAUDE_CODE_CRAFT_CRITIC,
            displayName = "Claude Code-Craft & Red-Team Critic",
            inspirationDomain = "Adversarial debugging & strict edge-case auditing",
            systemDirective = "Audit drafts for concurrency bugs, edge-case failures, security leaks, and hallucinated claims.",
            verificationChecklist = listOf("Zero bugs/missing requirements", "No unverified claims")
        ),
        CarbonBlueprint(
            id = WEB_RESEARCH_GROUNDER,
            displayName = "Live Web-Research Grounder",
            inspirationDomain = "Real-time evidence & citation grounding",
            systemDirective = "Ground technical API/version claims with live search facts when online; disclose offline fallback honestly.",
            verificationChecklist = listOf("Citations authentic", "Zero fabricated URLs")
        ),
        CarbonBlueprint(
            id = RESIDUAL_MASTER_JUDGE,
            displayName = "Residual Master Judge (RMoA)",
            inspirationDomain = "Attention-MoA / RMoA residual synthesis",
            systemDirective = "Synthesize y_final = R(originalPrompt, webContext, proposerDrafts, criticDefects), resolving every flagged defect without dropping constraints.",
            verificationChecklist = listOf("All defects resolved", "Single cohesive output")
        )
    )

    fun stageSummaryForPowerStop(powerStop: PowerStop): String = when (powerStop) {
        PowerStop.DEFAULT -> "1 Fused Specialist + Mandatory Self-Audit"
        PowerStop.ULTIMATE_MAX_POWER -> "Conditional Web Ground + 2 Parallel Specialists + Residual Judge"
        PowerStop.MAXIMUM_POWER -> "Stage 1 Web Ground + 3 Parallel Proposers + Adversarial JSON Critic + Residual Master Judge"
    }

    fun buildCognitiveDirective(
        powerStop: PowerStop,
        tier: EngineTierMode,
        overrides: EngineControlOverrides = EngineControlOverrides()
    ): String {
        val activeModules = getBlueprints().filterNot { it.id in overrides.disabledModuleIds }
        return buildString {
            appendLine("ENGINE IDENTITY: Carbon 4 Compound RMoA Engine (pipeline=${stageSummaryForPowerStop(powerStop)}, tier=${tier.label}).")
            activeModules.forEach { mod ->
                appendLine("- [${mod.displayName}]: ${mod.systemDirective}")
            }
        }
    }
}
