package com.example.orchestration

import com.example.models.ClassificationResult
import com.example.models.RegisteredModel

data class ModelCandidateResponse(
    val model: RegisteredModel,
    val content: String,
    val latencyMs: Long
)

enum class ConflictCategory(val label: String) {
    FACTUAL_NUMERIC("Factual / Numeric"),
    VERDICT_POLARITY("Verdict / Truth Value"),
    IMPLEMENTATION_STRUCTURAL("Implementation / Structural"),
    OVERLAP_DUPLICATE("Near-Duplicate Drafts")
}

data class ClassifiedConflict(
    val category: ConflictCategory,
    val summary: String
)

data class DisagreementAnalysis(
    val hasPotentialDisagreement: Boolean,
    val hasDuplicateResponses: Boolean = false,
    val notes: List<String>,
    val conflicts: List<ClassifiedConflict> = emptyList()
)

data class ConsistencyValidationMatrix(
    val agreedFacts: List<String>,
    val contradictions: List<String>,
    val uniqueContributions: Map<String, String>
)

/**
 * Evaluates multiple independent model responses, categorizes factual/numeric/verdict/
 * implementation divergences or near-duplicate drafts, builds a Cross-Perspective Consistency Matrix,
 * and constructs a Residual Master Judge prompt that reconciles disagreements by evidence.
 */
object ResponseSynthesizer {

    private val NUMBER_REGEX = Regex("(?<![a-zA-Z0-9.])\\d+(?:\\.\\d+)?(?![a-zA-Z0-9]|\\.\\d)")

    private val LOW_SIGNAL_SIGNATURES = listOf(
        "rate limit exceeded",
        "temporarily unavailable",
        "error generating response",
        "i cannot fulfill",
        "i'm sorry, i cannot",
        "i am unable to assist",
        "as an ai language model"
    )

    /**
     * Drops empty, HTTP/error banners, or short boilerplate refusals before Master Judge synthesis
     * so low-signal drafts never dilute consensus. Falls back to original list if all candidates
     * would otherwise be excluded.
     */
    fun filterHighSignalCandidates(candidates: List<ModelCandidateResponse>): List<ModelCandidateResponse> {
        if (candidates.isEmpty()) return candidates
        val filtered = candidates.filter { candidate ->
            val trimmed = candidate.content.trim()
            if (trimmed.isEmpty()) return@filter false
            val lower = trimmed.lowercase()
            val looksLikeRawError = lower.startsWith("error:") ||
                lower.startsWith("[http ") ||
                lower.startsWith("http 4") ||
                lower.startsWith("http 5") ||
                lower.startsWith("⚠️")
            if (looksLikeRawError && trimmed.length < 320) return@filter false
            val isShortBoilerplateRefusal = trimmed.length < 240 &&
                LOW_SIGNAL_SIGNATURES.any { sig -> lower.contains(sig) }
            !isShortBoilerplateRefusal
        }
        return filtered.ifEmpty { candidates }
    }

    fun analyzeDisagreements(candidates: List<ModelCandidateResponse>): DisagreementAnalysis {
        if (candidates.size < 2) {
            return DisagreementAnalysis(false, false, emptyList(), emptyList())
        }
        val notes = mutableListOf<String>()
        val conflicts = mutableListOf<ClassifiedConflict>()
        var hasDuplicate = false

        // Detect near-duplicate drafts so the judge deduplicates cleanly
        val tokenSets = candidates.map { candidate ->
            candidate.content.lowercase()
                .split(Regex("\\W+"))
                .filter { it.length > 2 }
                .toSet()
        }
        for (i in tokenSets.indices) {
            for (j in (i + 1) until tokenSets.size) {
                val a = tokenSets[i]
                val b = tokenSets[j]
                if (a.isNotEmpty() && b.isNotEmpty()) {
                    val unionSize = a.union(b).size.toDouble()
                    val jaccard = a.intersect(b).size.toDouble() / unionSize
                    if (jaccard >= 0.88) {
                        hasDuplicate = true
                    }
                }
            }
        }
        if (hasDuplicate) {
            val msg = "Multiple models returned highly overlapping drafts; deduplicate completely into one concise answer."
            notes.add(msg)
            conflicts.add(ClassifiedConflict(ConflictCategory.OVERLAP_DUPLICATE, msg))
        }

        // Compare extracted final-answer numeric tokens when responses are short/math-like
        val numberSets = candidates.map { candidate ->
            NUMBER_REGEX.findAll(candidate.content)
                .map { it.value }
                .toList()
                .takeLast(5)
                .toSet()
        }
        if (numberSets.size >= 2 && numberSets.all { it.isNotEmpty() }) {
            val common = numberSets.reduce { acc, set -> acc.intersect(set) }
            if (common.isEmpty()) {
                val msg = "Candidate models produced different numerical figures near their conclusions."
                notes.add(msg)
                conflicts.add(ClassifiedConflict(ConflictCategory.FACTUAL_NUMERIC, msg))
            }
        }

        // Compare affirmative vs negative polarity cues
        val yesNoSignatures = candidates.map { c ->
            val head = c.content.trim().take(120).lowercase()
            when {
                head.startsWith("yes") || " is true" in head || "correct" in head -> "AFFIRMATIVE"
                head.startsWith("no") || " is false" in head || "incorrect" in head -> "NEGATIVE"
                else -> "NEUTRAL"
            }
        }.filter { it != "NEUTRAL" }.toSet()

        if (yesNoSignatures.size > 1) {
            val msg = "Candidate models disagreed on an affirmative vs negative verdict."
            notes.add(msg)
            conflicts.add(ClassifiedConflict(ConflictCategory.VERDICT_POLARITY, msg))
        }

        // Detect structural/implementation divergence if code blocks differ significantly across candidates
        val codeFenceCounts = candidates.map { "```" in it.content }
        if (codeFenceCounts.any { it } && codeFenceCounts.any { !it }) {
            val msg = "Models diverged between concrete code implementation and prose-only guidance."
            notes.add(msg)
            conflicts.add(ClassifiedConflict(ConflictCategory.IMPLEMENTATION_STRUCTURAL, msg))
        }

        return DisagreementAnalysis(
            hasPotentialDisagreement = notes.isNotEmpty(),
            hasDuplicateResponses = hasDuplicate,
            notes = notes,
            conflicts = conflicts
        )
    }

    fun buildConsistencyMatrix(
        candidates: List<ModelCandidateResponse>,
        disagreement: DisagreementAnalysis
    ): ConsistencyValidationMatrix {
        val agreedFacts = mutableListOf<String>()
        if (candidates.size >= 2) {
            val numSets = candidates.map { c ->
                NUMBER_REGEX.findAll(c.content).map { it.value }.toSet()
            }
            if (numSets.all { it.isNotEmpty() }) {
                val sharedNums = numSets.reduce { a, b -> a.intersect(b) }.take(6)
                if (sharedNums.isNotEmpty()) {
                    agreedFacts.add("Shared numeric values across proposers: ${sharedNums.joinToString(", ")}")
                }
            }
            val allHaveCode = candidates.all { "```" in it.content }
            if (allHaveCode) {
                agreedFacts.add("All ${candidates.size} proposers converged on concrete fenced code output.")
            }
            if (!disagreement.hasPotentialDisagreement) {
                agreedFacts.add("No major polarity, numeric, or structural contradiction detected across proposers.")
            }
        }
        val contradictions = disagreement.conflicts.map { "[${it.category.label}] ${it.summary}" }
            .ifEmpty { disagreement.notes }

        val uniqueContributions = linkedMapOf<String, String>()
        val tokenSets = candidates.map { c ->
            c.content.lowercase().split(Regex("\\W+")).filter { it.length >= 4 }.toSet()
        }
        candidates.forEachIndexed { idx, candidate ->
            val otherTokens = buildSet {
                tokenSets.forEachIndexed { otherIdx, set ->
                    if (otherIdx != idx) addAll(set)
                }
            }
            val uniqueTerms = tokenSets[idx].minus(otherTokens).take(8)
            val label = "${candidate.model.originCompany.displayName}/${candidate.model.modelName}"
            uniqueContributions[label] = if (uniqueTerms.isNotEmpty()) {
                "Distinct concepts (${candidate.content.length} chars): ${uniqueTerms.joinToString(", ")}"
            } else {
                "Corroborating perspective (${candidate.content.length} chars, ${candidate.latencyMs}ms)"
            }
        }
        return ConsistencyValidationMatrix(
            agreedFacts = agreedFacts,
            contradictions = contradictions,
            uniqueContributions = uniqueContributions
        )
    }

    fun buildSynthesisPrompt(
        originalPrompt: String,
        classification: ClassificationResult,
        candidates: List<ModelCandidateResponse>,
        disagreement: DisagreementAnalysis,
        researchContext: String = "",
        thinkingMode: com.example.data.models.ThinkingMode = com.example.data.models.ThinkingMode.CRITICAL,
        powerStop: com.example.data.models.PowerStop = com.example.data.models.PowerStop.DEFAULT,
        targetFramework: com.example.data.models.TargetFramework = com.example.data.models.TargetFramework.WEB_APP_GAME
    ): String = buildString {
        val consistencyMatrix = buildConsistencyMatrix(candidates, disagreement)
        appendLine("You are the Layer-2 Mixture-of-Agents (MoA) Master Aggregator & Residual Master Judge for SUPER MIXED MULTI MODEL (${thinkingMode.displayName} • ${powerStop.displayName}).")
        appendLine("Task category: ${classification.category.displayName} | Target Framework: ${targetFramework.label}.")
        if (classification.detectedLanguageHint != null) {
            appendLine("Respond in the same language/script as the user (${classification.detectedLanguageHint}).")
        }
        appendLine()
        appendLine("<consistency_validator>")
        appendLine("  agreed_facts:")
        if (consistencyMatrix.agreedFacts.isEmpty()) {
            appendLine("    - Cross-check each factual claim independently against primary principles.")
        } else {
            consistencyMatrix.agreedFacts.forEach { appendLine("    - $it") }
        }
        appendLine("  contradictions:")
        if (consistencyMatrix.contradictions.isEmpty()) {
            appendLine("    - None automatically flagged; still audit subtle edge cases.")
        } else {
            consistencyMatrix.contradictions.forEach { appendLine("    - $it") }
        }
        appendLine("  unique_contributions:")
        consistencyMatrix.uniqueContributions.forEach { (modelLabel, summary) ->
            appendLine("    - $modelLabel: $summary")
        }
        appendLine("</consistency_validator>")
        appendLine()
        appendLine("STRICT MoA FUSION & RESIDUAL MASTER JUDGE DIRECTIVES (Synthesize & Verify — DO NOT merely pick one winner):")
        appendLine("1. Process the internal rubric cleanly: anchor on AGREED_FACTS, resolve CONTRADICTIONS strictly by evidence & verification (never majority vote), and integrate valid UNIQUE_CONTRIBUTIONS across all ${candidates.size} proposers.")
        appendLine("2. NEVER echo or leak internal XML tags or rubric labels (<consistency_validator>, agreed_facts, contradictions, unique_contributions, AGREED_FACTS, CONTRADICTIONS, UNIQUE_CONTRIBUTIONS) in the user-visible output.")
        appendLine("3. Never concatenate drafts verbatim, repeat sections, or emit stubs/placeholders/TODOs.")
        appendLine("4. If a conflict cannot be definitively resolved from evidence, explicitly disclose competing interpretations honestly.")
        appendLine("5. Never invent facts, APIs, URLs, or test results; state uncertainty transparently if unresolved.")
        when (targetFramework) {
            com.example.data.models.TargetFramework.ANDROID ->
                appendLine("6. For app/code tasks, produce clean production Kotlin + Jetpack Compose files with explicit file paths and Material 3 components.")
            com.example.data.models.TargetFramework.WEB_APP_GAME ->
                appendLine("6. For app/game/web tasks, produce a complete self-contained runnable HTML5/CSS/Canvas/JS preview block (or complete project files) with zero placeholders.")
        }
        if (disagreement.conflicts.isNotEmpty()) {
            appendLine("DETECTED DIVERGENCE ALERTS (CATEGORIZED CONFLICTS TO RESOLVE):")
            disagreement.conflicts.forEach { conflict ->
                appendLine("- [${conflict.category.label}] ${conflict.summary}")
            }
        } else if (disagreement.hasPotentialDisagreement) {
            appendLine("DETECTED DIVERGENCE ALERTS: ${disagreement.notes.joinToString(" ")}")
        }
        if (researchContext.isNotBlank()) {
            appendLine()
            appendLine(researchContext)
        }
        appendLine()
        appendLine("USER PROMPT:")
        appendLine(originalPrompt)
        appendLine()
        candidates.forEachIndexed { index, candidate ->
            appendLine("--- PROPOSER ${index + 1} (${candidate.model.originCompany.displayName} / ${candidate.model.modelName}) ---")
            appendLine(candidate.content.take(6000))
            appendLine()
        }
        appendLine("FINAL FUSED & VERIFIED RESPONSE:")
    }
}

object IndependentVerifier {
    fun summarizeTraces(traces: List<com.example.data.models.ProviderCallTrace>): String {
        if (traces.isEmpty()) return "No model traces recorded."
        val succeeded = traces.count { it.status == "SUCCESS" }
        val distinctCompanies = traces.map { it.originCompany }.distinct()
        return "$succeeded/${traces.size} pass(es) succeeded across ${distinctCompanies.joinToString(", ")}"
    }
}
