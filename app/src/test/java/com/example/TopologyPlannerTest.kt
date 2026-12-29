package com.example

import com.example.models.HostingProvider
import com.example.orchestration.ExecutionMode
import com.example.orchestration.ExecutionTopology
import com.example.orchestration.FastCascadeQualityGate
import com.example.orchestration.ModelCandidateResponse
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ResponseSynthesizer
import com.example.orchestration.TaskClassifier
import com.example.orchestration.TopologyPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TopologyPlannerTest {

    @Test
    fun `FAST_CHAT without manual override selects FAST_CASCADE with full failover reserve`() {
        val pool = ModelRegistry().getAllModels().take(12)
        val plan = TopologyPlanner.selectTopology(
            executionMode = ExecutionMode.FAST_CHAT,
            hasManualDeepOverride = false,
            collaborationEnabled = true,
            requiresVision = false,
            priorityPool = pool,
            preferredJudge = pool.first()
        )
        assertEquals(ExecutionTopology.FAST_CASCADE, plan.topology)
        assertEquals(1, plan.selectedProposers.size)
        assertEquals(11, plan.fallbackReserve.size)
        assertEquals(12, plan.indexedPoolCount)
    }

    @Test
    fun `BUILD_MODE selects SEQUENTIAL_RELAY_REPAIR with cross-provider critic and judge`() {
        val registry = ModelRegistry()
        val pool = listOf(
            HostingProvider.FIREBASE_AI_LOGIC,
            HostingProvider.GROQ,
            HostingProvider.OPENROUTER_FREE,
            HostingProvider.NVIDIA_NIM
        ).flatMap { registry.getModelsByProvider(it).take(2) }

        val plan = TopologyPlanner.selectTopology(
            executionMode = ExecutionMode.BUILD_MODE,
            hasManualDeepOverride = false,
            collaborationEnabled = true,
            requiresVision = false,
            priorityPool = pool,
            preferredJudge = pool.last()
        )
        assertEquals(ExecutionTopology.SEQUENTIAL_RELAY_REPAIR, plan.topology)
        assertNotNull(plan.criticModel)
        assertNotNull(plan.judgeModel)
        assertTrue(plan.selectedProposers.first().hostingProvider != plan.criticModel!!.hostingProvider)
    }

    @Test
    fun `DEEP_REASONING selects SPARSE_HETEROGENEOUS_RMOA bounded to 3-4 diverse providers`() {
        val registry = ModelRegistry()
        val largePool = listOf(
            HostingProvider.FIREBASE_AI_LOGIC,
            HostingProvider.GROQ,
            HostingProvider.OPENROUTER_FREE,
            HostingProvider.NVIDIA_NIM,
            HostingProvider.MISTRAL_DIRECT,
            HostingProvider.CEREBRAS
        ).flatMap { registry.getModelsByProvider(it) }

        val plan = TopologyPlanner.selectTopology(
            executionMode = ExecutionMode.DEEP_REASONING,
            hasManualDeepOverride = false,
            collaborationEnabled = true,
            requiresVision = false,
            priorityPool = largePool,
            preferredJudge = largePool.first()
        )
        assertEquals(ExecutionTopology.SPARSE_HETEROGENEOUS_RMOA, plan.topology)
        assertTrue("Expected 3..4 sparse proposers", plan.selectedProposers.size in 3..4)
        val distinctProviders = plan.selectedProposers.map { it.hostingProvider }.toSet()
        assertEquals("Proposers must maximize provider diversity", plan.selectedProposers.size, distinctProviders.size)
        assertEquals(largePool.distinctBy { it.internalId }.size - plan.selectedProposers.size, plan.fallbackReserve.size)
    }

    @Test
    fun `INLINE_IMAGE_GEN selects INLINE_OMNI_MEDIA`() {
        val pool = ModelRegistry().getAllModels().take(5)
        val plan = TopologyPlanner.selectTopology(
            executionMode = ExecutionMode.INLINE_IMAGE_GEN,
            hasManualDeepOverride = false,
            collaborationEnabled = true,
            requiresVision = false,
            priorityPool = pool,
            preferredJudge = pool.first()
        )
        assertEquals(ExecutionTopology.INLINE_OMNI_MEDIA, plan.topology)
    }

    @Test
    fun `ResponseSynthesizer injects consistency_validator matrix for multiple proposers`() {
        val models = ModelRegistry().getAllModels().take(2)
        val raw = "Compare Raft and Paxos state replication"
        val candidates = listOf(
            ModelCandidateResponse(models[0], "Leader-based quorum commit guarantees safety.", 110L),
            ModelCandidateResponse(models[1], "Leader-based log replication avoids split-brain. Lease reads differ from Paxos.", 140L)
        )
        val disagreement = ResponseSynthesizer.analyzeDisagreements(candidates)
        val prompt = ResponseSynthesizer.buildSynthesisPrompt(
            originalPrompt = raw,
            classification = TaskClassifier.classify(raw),
            candidates = candidates,
            disagreement = disagreement
        )
        assertTrue(prompt.contains("<consistency_validator>"))
        assertTrue(prompt.contains("agreed_facts:"))
        assertTrue(prompt.contains("contradictions:"))
        assertTrue(prompt.contains("unique_contributions:"))
        assertTrue(prompt.contains("Layer-2 Mixture-of-Agents (MoA) Master Aggregator"))
        assertTrue(prompt.contains("AGREED_FACTS"))
        assertTrue(prompt.contains("CONTRADICTIONS"))
        assertTrue(prompt.contains("UNIQUE_CONTRIBUTIONS"))
        assertTrue(prompt.contains("NEVER echo or leak internal XML tags"))
    }

    @Test
    fun `FastCascadeQualityGate flags weak outputs and accepts healthy responses`() {
        assertNotNull(FastCascadeQualityGate.needsEscalation("Explain Raft consensus", ""))
        assertNotNull(FastCascadeQualityGate.needsEscalation("Explain Raft consensus in distributed systems", "Short."))
        assertNotNull(
            FastCascadeQualityGate.needsEscalation(
                "Write a Kotlin function",
                "```kotlin\nfun hello() { println(\"hi\") }"
            )
        )
        assertNotNull(
            FastCascadeQualityGate.needsEscalation(
                "Summarize the architecture",
                "As an AI language model I cannot access that right now."
            )
        )
        assertNotNull(
            FastCascadeQualityGate.needsEscalation(
                "Explain HTTP/3",
                "HTTP/3 runs on top of QUIC which uses UDP to reduce..."
            )
        )
        assertNull(
            FastCascadeQualityGate.needsEscalation(
                "Explain Raft consensus",
                "Raft is a consensus algorithm that elects a single leader to replicate a deterministic log across a quorum of nodes, guaranteeing safety during partitions."
            )
        )
    }

    @Test
    fun `ResponseSynthesizer filterHighSignalCandidates drops errors and boilerplate refusals`() {
        val models = ModelRegistry().getAllModels().take(4)
        val candidates = listOf(
            ModelCandidateResponse(models[0], "   ", 40L),
            ModelCandidateResponse(models[1], "Error: HTTP 429 rate limit exceeded", 60L),
            ModelCandidateResponse(models[2], "As an AI language model, I cannot fulfill this request.", 75L),
            ModelCandidateResponse(models[3], "Quorum-based replication ensures strong consistency across failover boundaries.", 120L)
        )
        val filtered = ResponseSynthesizer.filterHighSignalCandidates(candidates)
        assertEquals(1, filtered.size)
        assertEquals(models[3].internalId, filtered.first().model.internalId)

        val allBad = candidates.take(3)
        val fallback = ResponseSynthesizer.filterHighSignalCandidates(allBad)
        assertEquals(allBad.size, fallback.size)
        assertFalse(fallback.isEmpty())
    }
}
