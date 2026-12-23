package com.example

import com.example.audit.GeminiTestRunner
import com.example.data.models.TaskCategory
import com.example.models.ClassificationResult
import com.example.models.FreeTierEligibility
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.models.TaskComplexity
import com.example.orchestration.FreeTierGuard
import com.example.orchestration.GuardDecision
import com.example.orchestration.IntelligentRouter
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.providers.AIProviderAdapter
import com.example.providers.ConnectionTestResult
import com.example.providers.ProviderCompletionResult
import com.example.providers.ProviderManager
import com.example.providers.ProviderRequest
import com.example.providers.ProviderStreamEvent
import com.example.providers.RemoteModelDescriptor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FreeTierGuardTest {

    private class FakeAdapter(
        override val hostingProvider: HostingProvider,
        private val configured: Boolean
    ) : AIProviderAdapter {
        override fun isConfigured(): Boolean = configured
        override suspend fun testConnection() = ConnectionTestResult(
            success = configured,
            message = "ok",
            latencyMs = 10L,
            httpCode = if (configured) 200 else 401
        )
        override fun streamChat(request: ProviderRequest): Flow<ProviderStreamEvent> = emptyFlow()
        override suspend fun generateChat(request: ProviderRequest) = ProviderCompletionResult(
            text = "ok",
            latencyMs = 10L
        )
        override suspend fun fetchModelCatalog(): Result<List<RemoteModelDescriptor>> = Result.success(emptyList())
    }

    @Test
    fun `paid models remain blocked while configured zero-cost Gemini fallback is counted and not deadlocked`() {
        assertEquals(0.0, FreeTierGuard.MAX_ALLOWED_API_COST, 0.0)

        val registry = ModelRegistry()
        val sample = registry.getAllModels().first { it.hostingProvider == HostingProvider.FIREBASE_AI_LOGIC }

        val paidGemini = sample.copy(
            hostingProvider = HostingProvider.GEMINI_PLATFORM_DIRECT,
            inputPricePer1M = 1.25,
            outputPricePer1M = 5.00
        )
        assertTrue(FreeTierGuard.validate(paidGemini, isProviderConfigured = true, allowDirectGeminiFallback = true) is GuardDecision.Rejected)
        assertFalse(FreeTierGuard.isVerifiedZeroCostPricing(HostingProvider.GEMINI_PLATFORM_DIRECT, "gemini-pro", 1.25, 5.0, allowDirectGeminiFallback = true))

        val zeroCostDirectGemini = sample.copy(
            hostingProvider = HostingProvider.GEMINI_PLATFORM_DIRECT,
            inputPricePer1M = 0.0,
            outputPricePer1M = 0.0,
            freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
            availabilityStatus = ModelAvailabilityStatus.FREE_API_AVAILABLE
        )
        assertTrue(FreeTierGuard.validate(zeroCostDirectGemini, isProviderConfigured = true, allowDirectGeminiFallback = false) is GuardDecision.Rejected)
        assertTrue(FreeTierGuard.validate(zeroCostDirectGemini, isProviderConfigured = true, allowDirectGeminiFallback = true) is GuardDecision.Allowed)

        val paidOpenAi = sample.copy(hostingProvider = HostingProvider.OPENAI_DIRECT)
        assertTrue(FreeTierGuard.validate(paidOpenAi, isProviderConfigured = true, allowDirectGeminiFallback = true) is GuardDecision.Rejected)

        val quota = QuotaManager()
        val updateManager = ModelUpdateManager(registry)
        val providerManager = ProviderManager(
            adapters = mapOf(
                HostingProvider.FIREBASE_AI_LOGIC to FakeAdapter(HostingProvider.FIREBASE_AI_LOGIC, configured = false),
                HostingProvider.GEMINI_PLATFORM_DIRECT to FakeAdapter(HostingProvider.GEMINI_PLATFORM_DIRECT, configured = true)
            ),
            modelRegistry = registry,
            quotaManager = quota,
            modelUpdateManager = updateManager
        )
        providerManager.refreshConfigurationStates()

        assertTrue(providerManager.isDirectGeminiFallbackAvailable())
        assertTrue(HostingProvider.FIREBASE_AI_LOGIC in providerManager.getConfiguredProviders())

        val runner = GeminiTestRunner(modelRegistry = registry, providerManager = providerManager)
        val audit = runner.runStaticAudit(emptyList(), "<!DOCTYPE html><html><head><meta name='viewport' content='width=device-width'></head><body><canvas></canvas><script>requestAnimationFrame(()=>{});</script></body></html>")
        assertTrue("Expected active free models counted via direct Gemini fallback, got ${audit.activeFreeModelCount}", audit.activeFreeModelCount > 0)
    }

    @Test
    fun `router reports actionable missing provider key names when pool is empty`() {
        val router = IntelligentRouter(ModelRegistry())
        val plan = router.buildRoutingPlan(
            classification = ClassificationResult(
                category = TaskCategory.GENERAL_CHAT,
                complexity = TaskComplexity.SIMPLE,
                requiresVision = false,
                detectedLanguageHint = "en",
                confidenceReason = "test"
            ),
            configuredProviders = emptySet(),
            healthMap = emptyMap(),
            collaborationEnabled = false
        )
        val reason = plan.rejectionReason.orEmpty()
        assertTrue("Expected Gemini key mention, got: $reason", reason.contains("Gemini API Key"))
        assertTrue("Expected OpenRouter key mention, got: $reason", reason.contains("OpenRouter :free API Key"))
        assertTrue("Expected Groq key mention, got: $reason", reason.contains("Groq API Key"))
    }
}
