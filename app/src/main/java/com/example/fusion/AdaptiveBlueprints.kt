package com.example.fusion

/**
 * Adaptive Compound Engine — Cognitive Blueprints & XML Prompt Compiler
 */

typealias AdaptiveEffortLevel = String // "low" | "medium" | "high" | "xhigh" | "max"

object AdaptiveEffort {
    const val LOW = "low"
    const val MEDIUM = "medium"
    const val HIGH = "high"
    const val XHIGH = "xhigh"
    const val MAX = "max"
}

typealias AdaptiveModuleId = String

object AdaptiveModules {
    const val ADAPTIVE_INTERLEAVED_THINKER = "adaptive_interleaved_thinker"
    const val XML_CONTEXT_COMPILER = "xml_context_compiler"
    const val INCIDENT_COMMANDER_LEAD = "incident_commander_lead"
    const val CODE_OWNERSHIP_AUDITOR = "code_ownership_auditor"
    const val COMPLETION_HONESTY_GATE = "completion_honesty_gate"
}

data class AdaptiveBlueprint(
    val id: AdaptiveModuleId,
    val displayName: String,
    val systemDirective: String,
    val verificationChecklist: List<String>,
    val enabledByDefault: Boolean = true
)

object AdaptiveBlueprintRegistry {
    fun getBlueprints(): List<AdaptiveBlueprint> = listOf(
        AdaptiveBlueprint(
            id = AdaptiveModules.ADAPTIVE_INTERLEAVED_THINKER,
            displayName = "Adaptive & Interleaved Thinker",
            systemDirective = "Continuously interleave reasoning passes between research, tool output, and code critiques.",
            verificationChecklist = listOf("Reasoning step executed", "Interleaved context maintained")
        ),
        AdaptiveBlueprint(
            id = AdaptiveModules.XML_CONTEXT_COMPILER,
            displayName = "XML Structured Context Compiler",
            systemDirective = "Compile user tasks and evidence into strict XML boundaries (<role>, <ownership>, <instructions>, <task>).",
            verificationChecklist = listOf("Valid XML tag hierarchy", "Zero unclosed tags")
        ),
        AdaptiveBlueprint(
            id = AdaptiveModules.INCIDENT_COMMANDER_LEAD,
            displayName = "Incident-Commander Subagent Orchestrator",
            systemDirective = "Delegate sub-tasks to parallel specialist agents and resolve contradictions rigorously.",
            verificationChecklist = listOf("Subagent dispatch verified", "Consensus synthesis achieved")
        ),
        AdaptiveBlueprint(
            id = AdaptiveModules.CODE_OWNERSHIP_AUDITOR,
            displayName = "Code Ownership & Direct Fixer",
            systemDirective = "Own the codebase end-to-end. Fix root causes and adjacent blocking defects directly.",
            verificationChecklist = listOf("Root cause identified", "Direct fix implemented")
        ),
        AdaptiveBlueprint(
            id = AdaptiveModules.COMPLETION_HONESTY_GATE,
            displayName = "Anti-Stop Completion & Honesty Gate",
            systemDirective = "Finish the whole task in one pass. Explicitly declare any unverified assumption as unverified.",
            verificationChecklist = listOf("All checklist items complete", "Zero fabricated claims")
        )
    )
}

data class AdaptivePromptParams(
    val userTask: String,
    val codeContext: String? = null,
    val researchContext: String? = null,
    val effort: AdaptiveEffortLevel = AdaptiveEffort.MEDIUM,
    val ownershipMode: String = "full-owner",
    val completionEnforced: Boolean = true
)

fun compileAdaptiveXmlPrompt(params: AdaptivePromptParams): String = buildString {
    appendLine("<role>")
    appendLine("You are an Adaptive Compound AI Agent operating at effort level '${params.effort}'.")
    appendLine("</role>")

    appendLine("<ownership>")
    if (params.ownershipMode == "full-owner") {
        appendLine("You own this codebase end-to-end. Fix confirmed root causes and adjacent blocking defects directly rather than merely listing them.")
    } else {
        appendLine("Act as an expert technical advisor and systems orchestrator.")
    }
    appendLine("</ownership>")

    appendLine("<instructions>")
    appendLine("1. Execute adaptive interleaved thinking across all reasoning and subagent passes.")
    appendLine("2. Adhere strictly to the requested $0.00 cost and safety constraints.")
    if (params.completionEnforced) {
        appendLine("3. Complete every required file, verification check, and fix in this turn. Do NOT stop midway with a list of remaining steps or ask permission to continue.")
    }
    appendLine("</instructions>")

    if (!params.researchContext.isNullOrBlank()) {
        appendLine("<research_evidence>")
        appendLine(params.researchContext)
        appendLine("</research_evidence>")
    }

    if (!params.codeContext.isNullOrBlank()) {
        appendLine("<context>")
        appendLine(params.codeContext)
        appendLine("</context>")
    }

    append("<task>").append(params.userTask).append("</task>\n")

    appendLine("<honesty_contract>")
    appendLine("If a measurement, runtime behavior, or API detail is not verified from tool output or code, explicitly state it is unverified instead of estimating or fabricating.")
    appendLine("</honesty_contract>")
}
