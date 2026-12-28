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
    private val modelCooldownRegistry: ModelCooldownRegistry? = null,
    private val ownerModelLookup: ((String) -> com.example.fusion.OwnerModelDefinition?)? = null
) {

    fun isCompoundEngine(selectedModelId: String): Boolean =
        FrontierEngineCatalog.isCompoundEngineId(selectedModelId) ||
            ownerModelLookup?.invoke(selectedModelId) != null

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
        rawPrompt: String = "",
        thinkingLevelOverride: com.example.data.models.ThinkingLevelOption = com.example.data.models.ThinkingLevelOption.AUTO_3_GEAR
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
            val allowGeminiFallback = chosen.hostingProvider == HostingProvider.GEMINI_PLATFORM_DIRECT &&
                configured &&
                chosen.inputPricePer1M == 0.0 &&
                chosen.outputPricePer1M == 0.0
            val guardDecision = FreeTierGuard.validate(chosen, configured, allowGeminiFallback)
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
            val allowGeminiFallback = model.hostingProvider == HostingProvider.GEMINI_PLATFORM_DIRECT &&
                configured &&
                model.inputPricePer1M == 0.0 &&
                model.outputPricePer1M == 0.0
            val guardOk = FreeTierGuard.validate(
                model = model,
                isProviderConfigured = configured,
                allowDirectGeminiFallback = allowGeminiFallback
            ) is GuardDecision.Allowed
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

            val missingKeyHints = buildList {
                if (HostingProvider.FIREBASE_AI_LOGIC !in configuredProviders &&
                    HostingProvider.GEMINI_PLATFORM_DIRECT !in configuredProviders
                ) {
                    add("Gemini API Key")
                }
                if (HostingProvider.OPENROUTER_FREE !in configuredProviders) {
                    add("OpenRouter :free API Key")
                }
                if (HostingProvider.GROQ !in configuredProviders) {
                    add("Groq API Key")
                }
            }
            val missingSuffix = if (missingKeyHints.isNotEmpty()) {
                " Add at least one free key in Settings: ${missingKeyHints.joinToString(", ")}."
            } else {
                " Verify your configured API key or wait for provider availability."
            }

            val reason = when {
                earliestMs != null && earliestMs > 0L -> {
                    val secs = ((earliestMs + 999L) / 1000L).coerceAtLeast(1L)
                    "All configured free models are temporarily cooling down from rate limits. Earliest auto-recovery in ${secs}s."
                }
                classification.requiresVision ->
                    "No free vision-capable model is currently available or configured.$missingSuffix"
                else ->
                    "No eligible $0.00 free-tier model is currently available or configured.$missingSuffix"
            }
            return emptyRejectedPlan(classification, depth, reason, earliestRecoveryMs = earliestMs)
        }

        val resolvedGear = FastPathIntentClassifier.resolveGear(
            prompt = rawPrompt,
            classification = classification,
            thinkingLevelOverride = thinkingLevelOverride
        )

        val effectiveDepth = when {
            thinkingLevelOverride == com.example.data.models.ThinkingLevelOption.EXTREME_SUPER_POWERFUL ||
                powerStop == PowerStop.MAXIMUM_POWER || thinkingMode == ThinkingMode.SUPER_EXTREME -> MoADepth.MAX
            thinkingLevelOverride == com.example.data.models.ThinkingLevelOption.HIGH ||
                powerStop == PowerStop.ULTIMATE_MAX_POWER || thinkingMode == ThinkingMode.CRITICAL || thinkingMode == ThinkingMode.HIGH -> MoADepth.DEEP
            thinkingLevelOverride == com.example.data.models.ThinkingLevelOption.NORMAL -> MoADepth.FAST
            else -> MoADepth.FAST
        }

        val isCasualGreeting = classification.isCasualGreeting
        val executionMode = FastPathIntentClassifier.classify(
            prompt = rawPrompt,
            classification = classification
        )
        val isSuperMixedEngine = FrontierEngineCatalog.normalizeEngineId(selectedModelId) == FrontierEngineId.SUPER_MIXED
        val hasManualDeepOverride = thinkingLevelOverride == com.example.data.models.ThinkingLevelOption.THINKING ||
            thinkingLevelOverride == com.example.data.models.ThinkingLevelOption.HIGH ||
            thinkingLevelOverride == com.example.data.models.ThinkingLevelOption.EXTREME_SUPER_POWERFUL

        val isFastChat = !hasManualDeepOverride && (
            thinkingLevelOverride == com.example.data.models.ThinkingLevelOption.NORMAL ||
                isCasualGreeting ||
                (executionMode == ExecutionMode.FAST_CHAT &&
                    powerStop == PowerStop.DEFAULT &&
                    thinkingMode != ThinkingMode.CRITICAL &&
                    thinkingMode != ThinkingMode.SUPER_EXTREME) ||
                (!isSuperMixedEngine && resolvedGear == SmartGear.GEAR_1_TURBO)
            )

        val wantsDeepReasoning = when {
            isFastChat -> false
            hasManualDeepOverride -> true
            executionMode == ExecutionMode.BUILD_MODE -> true
            executionMode == ExecutionMode.DEEP_REASONING -> true
            executionMode == ExecutionMode.HYBRID_TEXT_PLUS_MEDIA -> false
            executionMode == ExecutionMode.INLINE_IMAGE_GEN || executionMode == ExecutionMode.INLINE_VIDEO_GEN -> false
            powerStop != PowerStop.DEFAULT ||
                thinkingMode == ThinkingMode.CRITICAL ||
                thinkingMode == ThinkingMode.SUPER_EXTREME -> true
            isSuperMixedEngine && !isCasualGreeting -> true
            thinkingMode == ThinkingMode.NORMAL -> false
            thinkingMode == ThinkingMode.HIGH -> classification.complexity != TaskComplexity.SIMPLE ||
                classification.category != TaskCategory.GENERAL_CHAT
            else -> true
        }

        val fusionPlan = FormulaFusionRegistry.resolveForLivePool(
            engineId = selectedModelId,
            allRegistryModels = modelRegistry.getAllModels(),
            healthyCandidates = candidates,
            customOwnerModel = ownerModelLookup?.invoke(selectedModelId)
        )

        val scored = candidates.sortedByDescending { model ->
            scoreModel(model, classification, healthMap[model.hostingProvider]) +
                formulaAffinityBonus(model, fusionPlan.profile, classification.requiresVision)
        }

        val prioritizedPool = (
            if (!collaborationEnabled || !wantsDeepReasoning || isFastChat) {
                scored.sortedByDescending { model ->
                    model.capabilityProfile.speedScore +
                        (if (classification.requiresVision && model.hostingProvider == HostingProvider.FIREBASE_AI_LOGIC) 500 else 0) +
                        (if (model.hostingProvider == HostingProvider.GROQ || model.hostingProvider == HostingProvider.CEREBRAS) 25 else 0)
                }
            } else {
                spreadAcrossProviders(fusionPlan.activeSubModels + scored)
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

        // Place 1 highest-scored model from EVERY configured hosting provider first so distinct-provider
        // sparse RMoA always draws from heterogeneous ecosystems without 20-30 model fan-out storms.
        val distinctHostModels = scored.distinctBy { it.hostingProvider }
        val allHealthyPool = (
            distinctHostModels + spreadAcrossProviders(fusionPlan.activeSubModels + prioritizedPool)
            ).distinctBy { it.internalId }

        val primary = prioritizedPool.first()
        val preferredJudge = selectMasterJudge(allHealthyPool, prioritizedPool, primary)
        val topologyPool = if (isFastChat || !wantsDeepReasoning) {
            prioritizedPool
        } else {
            (fusionPlan.activeSubModels + distinctHostModels + prioritizedPool).distinctBy { it.internalId }
        }
        val topologyPlan = TopologyPlanner.selectTopology(
            executionMode = executionMode,
            hasManualDeepOverride = hasManualDeepOverride,
            collaborationEnabled = collaborationEnabled && wantsDeepReasoning && !isFastChat,
            requiresVision = classification.requiresVision,
            priorityPool = topologyPool,
            preferredJudge = preferredJudge
        )

        val (ensembleMode, collaborators, synthesizer, fallbacks) = when {
            topologyPlan.topology == ExecutionTopology.INLINE_OMNI_MEDIA ||
                topologyPlan.topology == ExecutionTopology.FAST_CASCADE -> {
                val reserve = (topologyPlan.fallbackReserve + prioritizedPool)
                    .filter { it.internalId != primary.internalId }
                    .distinctBy { it.internalId }
                Quad("SINGLE_FAST_ROUTE", emptyList(), null, reserve)
            }
            topologyPlan.topology == ExecutionTopology.SEQUENTIAL_RELAY_REPAIR -> {
                if (topologyPool.size >= 2 && topologyPlan.criticModel != null) {
                    val relayReserve = (topologyPlan.fallbackReserve + fusionPlan.activeFailoverChain + prioritizedPool)
                        .filter { it.internalId != primary.internalId }
                        .distinctBy { it.internalId }
                    Quad(
                        "SEQUENTIAL_RELAY_REPAIR",
                        topologyPlan.selectedProposers,
                        topologyPlan.judgeModel ?: preferredJudge,
                        relayReserve
                    )
                } else {
                    val reserve = (fusionPlan.activeFailoverChain + prioritizedPool)
                        .filter { it.internalId != primary.internalId }
                        .distinctBy { it.internalId }
                    Quad("INTERNAL_3PASS_MOA", listOf(primary), primary, reserve)
                }
            }
            topologyPlan.selectedProposers.size >= 2 -> {
                val reserve = (topologyPlan.fallbackReserve + fusionPlan.activeFailoverChain + prioritizedPool)
                    .filter { it.internalId != primary.internalId }
                    .distinctBy { it.internalId }
                Quad(
                    "MULTI_PROVIDER_MOA",
                    topologyPlan.selectedProposers.take(TopologyPlanner.MAX_SPARSE_SPOKES),
                    topologyPlan.judgeModel ?: preferredJudge,
                    reserve
                )
            }
            else -> {
                val reserve = (fusionPlan.activeFailoverChain + prioritizedPool)
                    .filter { it.internalId != primary.internalId }
                    .distinctBy { it.internalId }
                Quad("INTERNAL_3PASS_MOA", listOf(primary), primary, reserve)
            }
        }

        return RoutingPlan(
            classification = classification,
            depth = effectiveDepth,
            primaryModel = primary,
            collaborators = collaborators,
            synthesizerModel = synthesizer,
            fallbackChain = fallbacks,
            ensembleMode = ensembleMode,
            topology = topologyPlan.topology,
            indexedPoolSize = candidates.size
        )
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    private fun selectMasterJudge(
        allHealthyPool: List<ModelMetadata>,
        prioritizedPool: List<ModelMetadata>,
        primary: ModelMetadata
    ): ModelMetadata {
        val preferredJudgeIds = listOf(
            ModelRegistry.TOP_DIRECT_GEMINI_3_8_FLASH_ID,
            ModelRegistry.TOP_DIRECT_GROQ_GPT_OSS_120B_ID,
            ModelRegistry.TOP_DIRECT_CEREBRAS_GPT_OSS_120B_ID
        )
        for (preferredId in preferredJudgeIds) {
            allHealthyPool.firstOrNull { it.internalId == preferredId }?.let { return it }
        }
        return prioritizedPool.maxByOrNull { it.capabilityProfile.weightedRankingScore } ?: primary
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

    /**
     * Interleaves models round-robin across hosting providers and caps OpenRouter burstiness
     * in the leading slots so parallel fan-out stays resilient against 429 rate limits.
     */
    private fun spreadAcrossProviders(models: List<ModelMetadata>): List<ModelMetadata> {
        val unique = models.distinctBy { it.internalId }
        if (unique.size <= 2) return unique
        val queues = unique.groupBy { it.hostingProvider }
            .mapValues { ArrayDeque(it.value) }
            .toMutableMap()
        val result = mutableListOf<ModelMetadata>()
        val openRouterCapEarly = 3
        var openRouterCount = 0
        while (queues.values.any { it.isNotEmpty() }) {
            val keys = queues.keys.toList()
            var progressed = false
            for (provider in keys) {
                val q = queues[provider] ?: continue
                if (q.isEmpty()) continue
                if (provider == HostingProvider.OPENROUTER_FREE && openRouterCount >= openRouterCapEarly &&
                    queues.any { (p, otherQ) -> p != HostingProvider.OPENROUTER_FREE && otherQ.isNotEmpty() }
                ) {
                    continue
                }
                val next = q.removeFirst()
                result.add(next)
                if (provider == HostingProvider.OPENROUTER_FREE) openRouterCount++
                progressed = true
            }
            if (!progressed) {
                queues.values.forEach { q ->
                    while (q.isNotEmpty()) result.add(q.removeFirst())
                }
            }
        }
        return result
    }

    companion object {
        const val SUPER_MIXED_ENGINE_ID = "super_mixed"
    }
}
