package com.example.orchestration

import com.example.models.HostingProvider
import com.example.models.ModelMetadata

enum class ExecutionTopology(val label: String) {
    FAST_CASCADE("Fast Cascade"),
    SEQUENTIAL_RELAY_REPAIR("Relay + Critic + Repair"),
    SPARSE_HETEROGENEOUS_RMOA("Sparse Heterogeneous RMoA"),
    INLINE_OMNI_MEDIA("Omni Inline Media")
}

data class TopologyPlan(
    val topology: ExecutionTopology,
    val selectedProposers: List<ModelMetadata>,
    val fallbackReserve: List<ModelMetadata>,
    val criticModel: ModelMetadata?,
    val judgeModel: ModelMetadata?,
    val indexedPoolCount: Int,
    val topologySummary: String
)

/**
 * AdaptOrch Dynamic Execution Topology Planner (HAO-SRMoA):
 * Replaces naive 20-30 model fan-out with 4 disciplined topologies over the entire
 * indexed healthy model pool:
 * 1. FAST_CASCADE: 1 ultra-fast specialist + full failover reserve.
 * 2. SEQUENTIAL_RELAY_REPAIR: Pass 1 Proposer -> Pass 2 Adversarial Critic (different provider) -> Pass 3 Repair Judge.
 * 3. SPARSE_HETEROGENEOUS_RMOA: Strictly 3-4 heterogeneous providers under Semaphore(4), with remaining models in instant reserve.
 * 4. INLINE_OMNI_MEDIA: Inline image/video/hybrid execution inside active chat/Playground.
 */
object TopologyPlanner {

    const val MAX_SPARSE_SPOKES = 4
    const val MIN_SPARSE_SPOKES = 3

    fun selectTopology(
        executionMode: ExecutionMode,
        hasManualDeepOverride: Boolean,
        collaborationEnabled: Boolean,
        requiresVision: Boolean,
        priorityPool: List<ModelMetadata>,
        preferredJudge: ModelMetadata?
    ): TopologyPlan {
        val uniquePool = priorityPool.distinctBy { it.internalId }
        val indexedCount = uniquePool.size
        if (uniquePool.isEmpty()) {
            return TopologyPlan(
                topology = ExecutionTopology.FAST_CASCADE,
                selectedProposers = emptyList(),
                fallbackReserve = emptyList(),
                criticModel = null,
                judgeModel = null,
                indexedPoolCount = 0,
                topologySummary = "0 healthy models indexed"
            )
        }

        if (!hasManualDeepOverride && (
                executionMode == ExecutionMode.INLINE_IMAGE_GEN ||
                    executionMode == ExecutionMode.INLINE_VIDEO_GEN ||
                    executionMode == ExecutionMode.HYBRID_TEXT_PLUS_MEDIA
                )
        ) {
            val primary = uniquePool.first()
            val reserve = uniquePool.drop(1)
            return TopologyPlan(
                topology = ExecutionTopology.INLINE_OMNI_MEDIA,
                selectedProposers = listOf(primary),
                fallbackReserve = reserve,
                criticModel = null,
                judgeModel = null,
                indexedPoolCount = indexedCount,
                topologySummary = "Inline Omni Media (${primary.modelName})"
            )
        }

        if (!collaborationEnabled || requiresVision || (executionMode == ExecutionMode.FAST_CHAT && !hasManualDeepOverride)) {
            val primary = uniquePool.first()
            val reserve = uniquePool.drop(1)
            return TopologyPlan(
                topology = ExecutionTopology.FAST_CASCADE,
                selectedProposers = listOf(primary),
                fallbackReserve = reserve,
                criticModel = null,
                judgeModel = null,
                indexedPoolCount = indexedCount,
                topologySummary = "Fast Cascade (1/${indexedCount} active)"
            )
        }

        if (executionMode == ExecutionMode.BUILD_MODE && uniquePool.size >= 2) {
            val proposer = uniquePool.first()
            val critic = uniquePool.firstOrNull {
                it.internalId != proposer.internalId && it.hostingProvider != proposer.hostingProvider
            } ?: uniquePool.firstOrNull { it.internalId != proposer.internalId }
            val judge = selectDiverseJudge(
                pool = uniquePool,
                excludedIds = setOfNotNull(critic?.internalId),
                preferredJudge = preferredJudge,
                fallback = proposer
            )
            val activeIds = setOfNotNull(proposer.internalId, critic?.internalId, judge.internalId)
            val reserve = uniquePool.filterNot { it.internalId in activeIds }
            return TopologyPlan(
                topology = ExecutionTopology.SEQUENTIAL_RELAY_REPAIR,
                selectedProposers = listOfNotNull(proposer, critic).distinctBy { it.internalId },
                fallbackReserve = reserve,
                criticModel = critic,
                judgeModel = judge,
                indexedPoolCount = indexedCount,
                topologySummary = "Relay + Critic + Repair (${activeIds.size}/$indexedCount indexed)"
            )
        }

        // SPARSE_HETEROGENEOUS_RMOA: strictly max 4 heterogeneous providers first, then top-up to min 3 if pool permits
        val chosen = mutableListOf<ModelMetadata>()
        val usedProviders = mutableSetOf<HostingProvider>()
        for (model in uniquePool) {
            if (chosen.size >= MAX_SPARSE_SPOKES) break
            if (model.hostingProvider !in usedProviders) {
                chosen.add(model)
                usedProviders.add(model.hostingProvider)
            }
        }
        val targetMin = minOf(MIN_SPARSE_SPOKES, uniquePool.size)
        if (chosen.size < targetMin) {
            val chosenIds = chosen.map { it.internalId }.toHashSet()
            for (model in uniquePool) {
                if (chosen.size >= targetMin) break
                if (chosenIds.add(model.internalId)) {
                    chosen.add(model)
                }
            }
        }
        val chosenIds = chosen.map { it.internalId }.toHashSet()
        val reserve = uniquePool.filterNot { it.internalId in chosenIds }
        val judge = selectDiverseJudge(
            pool = uniquePool,
            excludedIds = emptySet(),
            preferredJudge = preferredJudge,
            fallback = chosen.first()
        )
        return TopologyPlan(
            topology = ExecutionTopology.SPARSE_HETEROGENEOUS_RMOA,
            selectedProposers = chosen,
            fallbackReserve = reserve,
            criticModel = null,
            judgeModel = judge,
            indexedPoolCount = indexedCount,
            topologySummary = "Sparse RMoA (${chosen.size}/$indexedCount active across ${usedProviders.size} provider(s))"
        )
    }

    private fun selectDiverseJudge(
        pool: List<ModelMetadata>,
        excludedIds: Set<String>,
        preferredJudge: ModelMetadata?,
        fallback: ModelMetadata
    ): ModelMetadata {
        if (preferredJudge != null && preferredJudge.internalId !in excludedIds) {
            return preferredJudge
        }
        return pool.firstOrNull { it.internalId !in excludedIds } ?: fallback
    }
}
