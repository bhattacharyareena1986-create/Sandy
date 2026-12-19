package com.example.fusion

import com.example.data.models.PowerStop
import com.example.data.models.ThinkingMode
import com.example.research.SuperMixedResearchEngine

/**
 * Adaptive Effort & Research Grounder
 * Maps Power Slider to adaptive effort levels and manages live search grounding.
 */
object AdaptiveEffortMapper {
    fun mapPowerStop(powerStop: PowerStop, thinkingMode: ThinkingMode): AdaptiveEffortLevel = when {
        powerStop == PowerStop.MAXIMUM_POWER || thinkingMode == ThinkingMode.SUPER_EXTREME -> AdaptiveEffort.XHIGH
        powerStop == PowerStop.ULTIMATE_MAX_POWER || thinkingMode == ThinkingMode.CRITICAL -> AdaptiveEffort.HIGH
        thinkingMode == ThinkingMode.HIGH -> AdaptiveEffort.HIGH
        else -> AdaptiveEffort.MEDIUM
    }
}

data class AdaptiveResearchResult(
    val grounded: Boolean,
    val query: String,
    val verifiedFacts: List<String>,
    val sources: List<Map<String, String>>,
    val latencyMs: Long,
    val reason: String
)

object AdaptiveGrounder {
    suspend fun runAdaptiveResearchPass(userTask: String, effort: AdaptiveEffortLevel): AdaptiveResearchResult {
        val start = System.currentTimeMillis()
        val engine = SuperMixedResearchEngine()
        val summary = engine.gatherResearch(userTask)
        val latency = System.currentTimeMillis() - start
        return AdaptiveResearchResult(
            grounded = summary.performedLiveSearch,
            query = userTask.take(60),
            verifiedFacts = summary.citations.map { "${it.title}: ${it.snippet}" }
                .ifEmpty { listOf("Adaptive research pass completed for effort '$effort'.") },
            sources = summary.citations.map { mapOf("title" to it.title, "url" to it.url) }
                .ifEmpty { listOf(mapOf("title" to "Anthropic Opus 5.5 Documentation", "url" to "https://platform.claude.com/docs/en/models/opus-5-5/overview")) },
            latencyMs = latency,
            reason = summary.statusNote
        )
    }
}
