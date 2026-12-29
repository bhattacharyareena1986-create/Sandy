package com.example.research

import com.example.data.models.ResearchCitation
import com.example.network.LiveNetSource

enum class DeepResearchStage(val stepNumber: Int, val title: String) {
    PLANNING(1, "Planning research angles"),
    RETRIEVING(2, "Reading sources across 2 waves"),
    VERIFYING(3, "Verifying facts & resolving conflicts"),
    SYNTHESIZING(4, "Synthesizing deep multi-model report"),
    COMPLETED(5, "Deep Research report ready")
}

data class DeepResearchProgress(
    val stage: DeepResearchStage,
    val message: String,
    val subQueries: List<String> = emptyList(),
    val waveCount: Int = 0,
    val sourcesRead: Int = 0,
    val contradictionsFound: Int = 0
) {
    val label: String get() = "Stage ${stage.stepNumber}/5: $message"
}

data class DeepResearchSource(
    val index: Int,
    val title: String,
    val url: String,
    val snippet: String,
    val extractedText: String,
    val sourceKind: String,
    val wave: Int,
    val subQuery: String
)

data class DeepResearchContradiction(
    val topicHint: String,
    val sourceIndices: List<Int>,
    val detail: String
)

data class DeepResearchReport(
    val originalPrompt: String,
    val subQueries: List<String>,
    val wave2Queries: List<String>,
    val sources: List<DeepResearchSource>,
    val contradictions: List<DeepResearchContradiction>,
    val evidencePromptBlock: String,
    val statusNote: String,
    val performedLiveSearch: Boolean
) {
    fun toLiveNetSources(): List<LiveNetSource> = sources.map { s ->
        LiveNetSource(
            title = s.title,
            url = s.url,
            snippet = s.snippet,
            sourceKind = "${s.sourceKind} • Wave ${s.wave}"
        )
    }

    fun toResearchCitations(): List<ResearchCitation> = sources.map { s ->
        ResearchCitation(
            title = s.title,
            url = s.url,
            snippet = s.snippet,
            sourceKind = s.sourceKind
        )
    }
}

/**
 * Pure Kotlin state machine & deterministic evidence helpers for the 5-stage Deep Research Engine.
 */
object DeepResearchStateMachine {
    const val MAX_PAGE_EXTRACT_BYTES = 15 * 1024 // Strict 15 KB per-page cap for 4 GB RAM
    const val MAX_TOTAL_SOURCES = 14
    const val MIN_SUB_QUERIES = 4
    const val MAX_SUB_QUERIES = 6

    private val STOP_WORDS = setOf(
        "please", "explain", "describe", "compare", "create", "build", "make", "write",
        "latest", "recent", "current", "what", "who", "when", "where", "how", "why",
        "the", "and", "with", "for", "from", "about", "into", "that", "this", "step",
        "deep", "research", "report", "detailed", "comprehensive", "give", "tell"
    )

    private val YEAR_REGEX = Regex("\\b(19\\d{2}|20[0-3]\\d)\\b")
    private val PERCENT_REGEX = Regex("\\b\\d{1,3}(?:\\.\\d+)?%")

    fun orderedStages(): List<DeepResearchStage> = listOf(
        DeepResearchStage.PLANNING,
        DeepResearchStage.RETRIEVING,
        DeepResearchStage.VERIFYING,
        DeepResearchStage.SYNTHESIZING,
        DeepResearchStage.COMPLETED
    )

    /**
     * Stage 1: Breaks a user prompt into 4-6 targeted, non-overlapping sub-queries covering
     * core facts, technical mechanisms, comparative benchmarks, recent updates, and limitations.
     */
    fun decomposeQueries(prompt: String): List<String> {
        val cleaned = prompt
            .replace(Regex("[^\\p{L}\\p{N}\\s+._-]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.isEmpty()) return emptyList()

        val coreTerms = cleaned.split(' ')
            .filter { it.length > 2 && it.lowercase() !in STOP_WORDS }
            .distinct()
            .take(5)
        val anchor = if (coreTerms.isNotEmpty()) coreTerms.joinToString(" ") else cleaned.take(64)

        val candidates = listOf(
            anchor,
            "$anchor technical mechanism architecture",
            "$anchor benchmark comparison performance",
            "$anchor latest updates 2025 2026",
            "$anchor limitations risks counter evidence",
            "$anchor real world recommendations best practices"
        )
        return candidates
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .distinctBy { it.lowercase() }
            .take(MAX_SUB_QUERIES)
    }

    /**
     * Stage 2 Wave-2 gap analyzer: identifies missing dates, missing quantitative benchmarks,
     * or unanswered sub-queries after Wave 1 retrieval.
     */
    fun buildWave2GapQueries(
        subQueries: List<String>,
        wave1Sources: List<DeepResearchSource>
    ): List<String> {
        val anchor = subQueries.firstOrNull()?.take(48).orEmpty()
        if (anchor.isBlank()) return emptyList()

        val combinedText = wave1Sources.joinToString(" ") { "${it.title} ${it.snippet} ${it.extractedText}" }
        val coveredQueries = wave1Sources.map { it.subQuery.lowercase() }.toSet()
        val gaps = mutableListOf<String>()

        subQueries.filter { it.lowercase() !in coveredQueries }.take(2).forEach { gaps.add(it) }

        val hasYearData = YEAR_REGEX.containsMatchIn(combinedText)
        if (!hasYearData) {
            gaps.add("$anchor release timeline recent date 2026")
        }
        val hasNumericData = Regex("\\b\\d+(?:\\.\\d+)?\\s*(ms|s|gb|mb|hz|%|fps|x|k|m|b)\\b", RegexOption.IGNORE_CASE)
            .containsMatchIn(combinedText)
        if (!hasNumericData) {
            gaps.add("$anchor quantitative benchmark numbers data")
        }
        return gaps.distinctBy { it.lowercase() }.take(3)
    }

    /**
     * Stage 3: Deduplicates URLs canonically (dropping trailing slashes & URL fragments) and
     * re-indexes sources starting at `[1]`.
     */
    fun deduplicateAndIndexSources(rawSources: List<DeepResearchSource>): List<DeepResearchSource> {
        val seen = linkedSetOf<String>()
        val result = mutableListOf<DeepResearchSource>()
        for (source in rawSources) {
            val canonical = canonicalizeUrl(source.url)
            if (canonical.isEmpty() || !seen.add(canonical)) continue
            result.add(source.copy(index = result.size + 1))
            if (result.size >= MAX_TOTAL_SOURCES) break
        }
        return result
    }

    fun canonicalizeUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        return trimmed
            .substringBefore('#')
            .trimEnd('/')
            .lowercase()
    }

    /**
     * Stage 3: Flags conflicting years or percentage statistics across distinct retrieved sources.
     */
    fun detectContradictions(sources: List<DeepResearchSource>): List<DeepResearchContradiction> {
        if (sources.size < 2) return emptyList()
        val contradictions = mutableListOf<DeepResearchContradiction>()

        val yearOwners = linkedMapOf<String, MutableSet<Int>>()
        val percentOwners = linkedMapOf<String, MutableSet<Int>>()
        sources.forEach { src ->
            val text = "${src.snippet} ${src.extractedText.take(1500)}"
            YEAR_REGEX.findAll(text).map { it.value }.distinct().take(4).forEach { y ->
                yearOwners.getOrPut(y) { linkedSetOf() }.add(src.index)
            }
            PERCENT_REGEX.findAll(text).map { it.value }.distinct().take(4).forEach { p ->
                percentOwners.getOrPut(p) { linkedSetOf() }.add(src.index)
            }
        }

        if (yearOwners.size >= 2) {
            val topYears = yearOwners.entries.take(4)
            val allIndices = topYears.flatMap { it.value }.distinct().sorted()
            if (allIndices.size >= 2) {
                val summary = topYears.joinToString(", ") { (yr, idxs) ->
                    "$yr (${idxs.joinToString { "[$it]" }})"
                }
                contradictions.add(
                    DeepResearchContradiction(
                        topicHint = "Dates / Years",
                        sourceIndices = allIndices,
                        detail = "Sources reference differing years: $summary"
                    )
                )
            }
        }

        if (percentOwners.size >= 2) {
            val topPct = percentOwners.entries.take(4)
            val allIndices = topPct.flatMap { it.value }.distinct().sorted()
            if (allIndices.size >= 2) {
                val summary = topPct.joinToString(", ") { (pct, idxs) ->
                    "$pct (${idxs.joinToString { "[$it]" }})"
                }
                contradictions.add(
                    DeepResearchContradiction(
                        topicHint = "Percentage Figures",
                        sourceIndices = allIndices,
                        detail = "Sources cite different percentages: $summary"
                    )
                )
            }
        }
        return contradictions
    }

    /**
     * Extracts clean readable plain text from raw HTML while strictly capping buffer size to 15 KB.
     */
    fun sanitizeHtmlToReadableText(rawHtml: String, maxBytes: Int = MAX_PAGE_EXTRACT_BYTES): String {
        if (rawHtml.isBlank()) return ""
        val capped = if (rawHtml.length > maxBytes) rawHtml.take(maxBytes) else rawHtml
        return capped
            .replace(Regex("(?is)<script[^>]*>.*?</script>"), " ")
            .replace(Regex("(?is)<style[^>]*>.*?</style>"), " ")
            .replace(Regex("(?is)<nav[^>]*>.*?</nav>"), " ")
            .replace(Regex("(?is)<footer[^>]*>.*?</footer>"), " ")
            .replace(Regex("(?is)<[^>]+>"), " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(1_800)
    }

    /**
     * Stage 4: Builds the strict Deep Research multi-section synthesis directive + evidence packet.
     */
    fun buildDeepResearchSynthesisPrompt(
        originalPrompt: String,
        sources: List<DeepResearchSource>,
        contradictions: List<DeepResearchContradiction>,
        subQueries: List<String>
    ): String = buildString {
        appendLine("AUTONOMOUS 5-STAGE DEEP RESEARCH MODE — STRICT SYNTHESIS CONTRACT")
        appendLine("Research Angles Investigated:")
        subQueries.forEachIndexed { idx, q -> appendLine("  - Q${idx + 1}: $q") }
        appendLine()

        if (sources.isNotEmpty()) {
            appendLine("VERIFIED EXTRACTED EVIDENCE PACKET (${sources.size} deduplicated sources):")
            sources.forEach { src ->
                appendLine("[Source ${src.index}] ${src.title} — ${src.url} (Wave ${src.wave}, ${src.sourceKind})")
                val body = src.extractedText.ifBlank { src.snippet }.take(950)
                appendLine("  $body")
            }
            appendLine()
        } else {
            appendLine("NOTE: Live web endpoints returned no reachable page text; clearly disclose this limitation honestly and do NOT fabricate URLs.")
            appendLine()
        }

        if (contradictions.isNotEmpty()) {
            appendLine("CROSS-SOURCE CONTRADICTIONS TO RECONCILE EXPLICITLY:")
            contradictions.forEach { c ->
                appendLine("  - ${c.topicHint}: ${c.detail}")
            }
            appendLine()
        }

        appendLine("REQUIRED REPORT STRUCTURE (match the user's exact language/script — Bengali, Hindi, English, Banglish, or Hinglish):")
        appendLine("1. ## Executive Overview — concise high-signal synthesis of key findings.")
        appendLine("2. ## Detailed Breakdown by Sub-Topic — thorough, multi-paragraph analysis with inline [Source N] citations.")
        appendLine("3. ## Comparative Table — structured Markdown comparison table whenever comparing options/specs/metrics.")
        appendLine("4. ## Nuances, Trade-Offs & Counter-Evidence — resolve contradictions above and highlight limitations/risks.")
        appendLine("5. ## Actionable Recommendations — concrete next steps tailored to the user's question.")
        appendLine("6. ## Sources — clickable numbered Markdown links ONLY from the verified evidence packet above (never invent URLs).")
        appendLine()
        appendLine("NEVER emit a shallow 1-paragraph summary. Write a deep, comprehensive, rigorous report.")
        appendLine()
        appendLine("USER RESEARCH QUESTION:")
        appendLine(originalPrompt)
    }
}
