package com.example.orchestration

import com.example.data.models.MoADepth
import com.example.data.models.PowerStop
import com.example.data.models.TaskCategory
import com.example.data.models.ThinkingMode
import com.example.fusion.FormulaFusionRegistry
import com.example.fusion.FrontierEngineCatalog
import com.example.fusion.FrontierEngineId
import com.example.models.ClassificationResult
import com.example.models.HostingProvider
import com.example.models.ModelMetadata
import com.example.models.ModelModality
import com.example.models.ProviderHealthSnapshot
import com.example.models.RoutingPlan
import com.example.models.TaskComplexity
import com.example.quota.ModelCooldownRegistry

/**
 * Selects eligible $0.00 free model(s) based on user engine selection (Unified vs Individual),
 * ThinkingMode x PowerStop, per-model & provider health cooldowns, and modality.
 */
class IntelligentRouter(
    private val modelRegistry: ModelRegistry,
    private val modelCooldownRegistry: ModelCooldownRegistry? = null
) {

    fun isCompoundEngine(selectedModelId: String): Boolean =
        FrontierEngineCatalog.isCompoundEngineId(selectedModelId)

    fun buildRoutingPlan(
        classification: ClassificationResult,
        configuredProviders: Set<HostingProvider>,
        healthMap: Map<HostingProvider, ProviderHealthSnapshot>,
        collaborationEnabled: Boolean,
        depth: MoADepth = MoADepth.DEEP,
        thinkingMode: ThinkingMode = ThinkingMode.HIGH,
        powerStop: PowerStop = PowerStop.DEFAULT,
        selectedModelId: String = SUPER_MIXED_ENGINE_ID,
        nowEpochMs: Long = System.currentTimeMillis(),
        rawPrompt: String = ""
    ): RoutingPlan {
        // Explicit individual model mode: strictly route to the chosen model only
        if (!isCompoundEngine(selectedModelId)) {
            val chosen = modelRegistry.getModelById(selectedModelId)
            if (chosen == null) {
                return emptyRejectedPlan(
                    classification,
                    depth,
                    "Selected model '$selectedModelId' was not found in the registry."
                )
            }
            val configured = chosen.hostingProvider in configuredProviders
            val guardDecision = FreeTierGuard.validate(chosen, configured)
            if (guardDecision is GuardDecision.Rejected) {
                return emptyRejectedPlan(classification, depth, guardDecision.reason)
            }
            val modelRemainingMs = modelCooldownRegistry?.remainingCooldownMs(chosen.internalId, nowEpochMs) ?: 0L
            val providerHealth = healthMap[chosen.hostingProvider]
            val providerRemainingMs = ((providerHealth?.cooldownUntilEpochMs ?: 0L) - nowEpochMs).coerceAtLeast(0L)
            val maxCooldown = maxOf(modelRemainingMs, providerRemainingMs)
            if (maxCooldown > 0L) {
                val secs = ((maxCooldown + 999L) / 1000L).coerceAtLeast(1L)
                return emptyRejectedPlan(
                    classification = classification,
                    depth = depth,
                    reason = "${chosen.modelName} is cooling down. Ready in ${secs}s or switch to SUPER MIXED MULTI MODEL.",
                    earliestRecoveryMs = maxCooldown
                )
            }
            if (classification.requiresVision && ModelModality.VISION !in chosen.supportedModalities) {
                return emptyRejectedPlan(
                    classification,
                    depth,
                    "${chosen.modelName} does not support image attachments. Switch to SUPER MIXED MULTI MODEL or Gemini."
                )
            }
            return RoutingPlan(
                classification = classification,
                depth = depth,
                primaryModel = chosen,
                collaborators = emptyList(),
                synthesizerModel = null,
                fallbackChain = emptyList(),
                ensembleMode = "SINGLE_MODEL_DIRECT"
            )
        }

        val configuredEligiblePool = modelRegistry.getAllModels().filter { model ->
            val configured = model.hostingProvider in configuredProviders
            val guardOk = FreeTierGuard.validate(model, configured) is GuardDecision.Allowed
            val modalityOk = !classification.requiresVision || ModelModality.VISION in model.supportedModalities
            val stableOk = model.isPromotedStable && !model.isRetired
            guardOk && modalityOk && stableOk
        }

        val candidates = configuredEligiblePool.filter { model ->
            val modelCoolingDown = modelCooldownRegistry?.isCoolingDown(model.internalId, nowEpochMs) == true
            val health = healthMap[model.hostingProvider]
            val providerCoolingDown = health != null && health.cooldownUntilEpochMs > nowEpochMs
            !modelCoolingDown && !providerCoolingDown
        }

        if (candidates.isEmpty()) {
            val recoveryFromModels = modelCooldownRegistry?.earliestRecoveryDelayMs(
                configuredEligiblePool.map { it.internalId },
                nowEpochMs
            ) ?: 0L
            val recoveryFromProviders = configuredEligiblePool.mapNotNull { m ->
                val until = healthMap[m.hostingProvider]?.cooldownUntilEpochMs ?: 0L
                val rem = until - nowEpochMs
                if (rem > 0L) rem else null
            }.minOrNull() ?: 0L

            val earliestMs = listOf(recoveryFromModels, recoveryFromProviders)
                .filter { it > 0L }
                .minOrNull()

            val reason = when {
                earliestMs != null && earliestMs > 0L -> {
                    val secs = ((earliestMs + 999L) / 1000L).coerceAtLeast(1L)
                    "All configured free models are temporarily cooling down from rate limits. Earliest auto-recovery in ${secs}s."
                }
                classification.requiresVision ->
                    "No free vision-capable model is currently available or configured."
                else ->
                    "No eligible $0.00 free-tier model is currently available or configured."
            }
            return emptyRejectedPlan(classification, depth, reason, earliestRecoveryMs = earliestMs)
        }

        val effectiveDepth = when {
            powerStop == PowerStop.MAXIMUM_POWER || thinkingMode == ThinkingMode.SUPER_EXTREME -> MoADepth.MAX
            powerStop == PowerStop.ULTIMATE_MAX_POWER || thinkingMode == ThinkingMode.CRITICAL || thinkingMode == ThinkingMode.HIGH -> MoADepth.DEEP
            else -> MoADepth.FAST
        }

        val isCasualGreeting = classification.isCasualGreeting
        val executionMode = FastPathIntentClassifier.classify(
            prompt = rawPrompt.ifBlank { classification.confidenceReason },
            classification = classification
        )
        val isFastChat = isCasualGreeting ||
            (executionMode == ExecutionMode.FAST_CHAT &&
                powerStop == PowerStop.DEFAULT &&
                thinkingMode != ThinkingMode.CRITICAL &&
                thinkingMode != ThinkingMode.SUPER_EXTREME)

        val wantsDeepReasoning = when {
            isCasualGreeting -> false
            executionMode == ExecutionMode.BUILD_MODE -> true
            executionMode == ExecutionMode.DEEP_REASONING -> true
            powerStop != PowerStop.DEFAULT -> true
            thinkingMode == ThinkingMode.NORMAL -> false
            isFastChat -> false
            thinkingMode == ThinkingMode.HIGH -> classification.complexity != TaskComplexity.SIMPLE ||
                classification.category != TaskCategory.GENERAL_CHAT
            else -> true
        }

        val fusionPlan = FormulaFusionRegistry.resolveForLivePool(
            engineId = selectedModelId,
            allRegistryModels = modelRegistry.getAllModels(),
            healthyCandidates = candidates
        )

        val scored = candidates.sortedByDescending { model ->
            scoreModel(model, classification, healthMap[model.hostingProvider]) +
                formulaAffinityBonus(model, fusionPlan.profile, classification.requiresVision)
        }

        val prioritizedPool = (
            if (!collaborationEnabled || !wantsDeepReasoning || isCasualGreeting) {
                scored.sortedByDescending { model ->
                    model.capabilityProfile.speedScore +
                        (if (classification.requiresVision && model.hostingProvider == HostingProvider.FIREBASE_AI_LOGIC) 500 else 0)
                }
            } else {
                fusionPlan.activeSubModels + scored
            }
            )
            .distinctBy { it.internalId }
            .let { list ->
                if (classification.requiresVision) {
                    val geminiFirst = list.filter { it.hostingProvider == HostingProvider.FIREBASE_AI_LOGIC }
                    val rest = list.filterNot { it.hostingProvider == HostingProvider.FIREBASE_AI_LOGIC }
                    geminiFirst + rest
                } else {
                    list
                }
            }

        val primary = prioritizedPool.first()
        val fallbacks = (fusionPlan.activeFailoverChain + prioritizedPool)
            .filter { it.internalId != primary.internalId }
            .distinctBy { it.internalId }

        val distinctHostModels = prioritizedPool
            .distinctBy { it.hostingProvider }

        val isSuperMixedEngine = FrontierEngineCatalog.normalizeEngineId(selectedModelId) == FrontierEngineId.SUPER_MIXED
        val allHealthyPool = (fusionPlan.activeSubModels + distinctHostModels + prioritizedPool)
            .distinctBy { it.internalId }

        val (ensembleMode, collaborators, synthesizer) = when {
            isCasualGreeting -> {
                Triple("SINGLE_FAST_ROUTE", emptyList(), null)
            }
            !collaborationEnabled || classification.requiresVision || !wantsDeepReasoning -> {
                Triple("SINGLE_FAST_ROUTE", emptyList(), null)
            }
            (isSuperMixedEngine && prioritizedPool.size >= 2) ||
                ((powerStop == PowerStop.MAXIMUM_POWER || thinkingMode == ThinkingMode.SUPER_EXTREME) && prioritizedPool.size >= 2) -> {
                // True Parallel MoA dispatch across ALL healthy configured $0.00 models across all providers
                val judge = prioritizedPool.maxByOrNull { it.capabilityProfile.weightedRankingScore } ?: primary
                Triple("MULTI_PROVIDER_MOA", allHealthyPool, judge)
            }
            (powerStop == PowerStop.ULTIMATE_MAX_POWER || thinkingMode == ThinkingMode.CRITICAL) && prioritizedPool.size >= 2 -> {
                val pool = allHealthyPool.take(5)
                val judge = prioritizedPool.maxByOrNull { it.capabilityProfile.synthesisScore } ?: primary
                Triple("MULTI_PROVIDER_MOA", pool, judge)
            }
            distinctHostModels.size >= 2 || fusionPlan.activeSubModels.size >= 2 -> {
                val maxCollabs = if (effectiveDepth == MoADepth.MAX) 5 else 4
                val selected = (fusionPlan.activeSubModels + distinctHostModels)
                    .distinctBy { it.internalId }
                    .take(maxCollabs)
                val judge = prioritizedPool.maxByOrNull { it.capabilityProfile.synthesisScore } ?: primary
                Triple("MULTI_PROVIDER_MOA", selected, judge)
            }
            else -> {
                // Zero-Config Day-1 Guarantee: Internal 3-Pass MoA on single active free provider
                Triple("INTERNAL_3PASS_MOA", listOf(primary), primary)
            }
        }

        return RoutingPlan(
            classification = classification,
            depth = effectiveDepth,
            primaryModel = primary,
            collaborators = collaborators,
            synthesizerModel = synthesizer,
            fallbackChain = fallbacks,
            ensembleMode = ensembleMode
        )
    }

    private fun formulaAffinityBonus(
        model: ModelMetadata,
        profile: com.example.fusion.FormulaFusionProfile,
        requiresVision: Boolean
    ): Double {
        if (requiresVision && model.hostingProvider == HostingProvider.FIREBASE_AI_LOGIC) {
            return 500.0
        }
        val idx = profile.preferredSubModelIds.indexOf(model.internalId)
        return if (idx >= 0) 200.0 - (idx * 15.0) else 0.0
    }

    private fun emptyRejectedPlan(
        classification: ClassificationResult,
        depth: MoADepth,
        reason: String,
        earliestRecoveryMs: Long? = null
    ) = RoutingPlan(
        classification = classification,
        depth = depth,
        primaryModel = null,
        collaborators = emptyList(),
        synthesizerModel = null,
        fallbackChain = emptyList(),
        ensembleMode = "SINGLE_FAST_ROUTE",
        rejectionReason = reason,
        earliestRecoveryMs = earliestRecoveryMs
    )

    private fun scoreModel(
        model: ModelMetadata,
        classification: ClassificationResult,
        health: ProviderHealthSnapshot?
    ): Double {
        val cap = model.capabilityProfile
        val baseCapabilityScore = when (classification.category) {
            TaskCategory.MATHEMATICS -> cap.mathScore * 1.3 + cap.reasoningScore * 0.9
            TaskCategory.DEEP_REASONING,
            TaskCategory.LOGICAL_ANALYSIS,
            TaskCategory.SCIENCE -> cap.reasoningScore * 1.3 + cap.accuracyScore * 0.6
            TaskCategory.PROGRAMMING,
            TaskCategory.CODE_DEBUGGING,
            TaskCategory.APP_BUILDER -> cap.codingScore * 1.4 + cap.reasoningScore * 0.7
            TaskCategory.BENGALI_MULTILINGUAL,
            TaskCategory.TRANSLATION -> cap.multilingualScore * 1.5 + cap.synthesisScore * 0.5
            TaskCategory.SUMMARISATION,
            TaskCategory.RESEARCH -> cap.researchToolsScore * 1.1 + cap.reasoningScore * 0.9
            TaskCategory.CREATIVE_WRITING -> cap.synthesisScore * 1.2 + cap.multilingualScore * 0.4
            TaskCategory.IMAGE_UNDERSTANDING -> cap.reasoningScore * 1.1 + cap.multilingualScore * 0.4
            TaskCategory.GENERAL_CHAT -> {
                if (classification.complexity == TaskComplexity.SIMPLE) {
                    cap.speedScore * 1.2 + cap.synthesisScore * 0.8
                } else {
                    cap.weightedRankingScore * 1.5
                }
            }
        }

        val latencyPenalty = ((health?.averageLatencyMs ?: 0L).coerceAtMost(8000L) / 250.0)
        val failurePenalty = (health?.consecutiveFailures ?: 0) * 18.0
        val permanentFreeBonus = if (model.freeTierEligibility.name == "PERMANENT_FREE") 4.0 else 0.0

        return baseCapabilityScore + permanentFreeBonus - latencyPenalty - failurePenalty
    }

    companion object {
        const val SUPER_MIXED_ENGINE_ID = "super_mixed"
    }
}
