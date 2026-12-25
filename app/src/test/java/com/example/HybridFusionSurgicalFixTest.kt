package com.example

import com.example.data.models.GeneratedArtifactFile
import com.example.data.models.PowerStop
import com.example.data.models.ThinkingMode
import com.example.models.FreeTierEligibility
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.models.ModelCapabilityProfile
import com.example.models.ModelMetadata
import com.example.models.ModelModality
import com.example.models.OriginCompany
import com.example.orchestration.ActiveModelHealthManager
import com.example.orchestration.ArtifactExtractor
import com.example.orchestration.EnsembleCoordinator
import com.example.orchestration.ModelHealthState
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.providers.AIProviderAdapter
import com.example.providers.ConnectionTestResult
import com.example.providers.GatewayAuthCredential
import com.example.providers.GatewayRoutingAdapter
import com.example.providers.ProviderCompletionResult
import com.example.providers.ProviderException
import com.example.providers.ProviderManager
import com.example.providers.ProviderRequest
import com.example.providers.ProviderStreamEvent
import com.example.providers.RemoteModelDescriptor
import com.example.providers.SmartGatewayAdapter
import com.example.repositories.ConnectionMode
import com.example.workspace.GitHubApkBuilderService
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class HybridFusionSurgicalFixTest {

    private class FakeAdapter(
        override val hostingProvider: HostingProvider,
        private val configured: Boolean
    ) : AIProviderAdapter {
        var lastRequest: ProviderRequest? = null
        override fun isConfigured(): Boolean = configured
        override suspend fun testConnection() = ConnectionTestResult(true, "ok", 10L)
        override fun streamChat(request: ProviderRequest): Flow<ProviderStreamEvent> {
            lastRequest = request
            return emptyFlow()
        }
        override suspend fun generateChat(request: ProviderRequest): ProviderCompletionResult {
            lastRequest = request
            return ProviderCompletionResult(text = "ok-from-${hostingProvider.name}")
        }
        override suspend fun fetchModelCatalog(): Result<List<RemoteModelDescriptor>> = Result.success(emptyList())
    }

    private fun testModel(provider: HostingProvider, id: String = "test_m1") = ModelMetadata(
        internalId = id,
        modelName = "Test Model",
        originCompany = OriginCompany.META,
        hostingProvider = provider,
        officialModelId = "meta/test-model",
        apiEndpoint = "https://example.com/v1/chat/completions",
        inputPricePer1M = 0.0,
        outputPricePer1M = 0.0,
        freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
        rateLimits = "free",
        contextWindow = 32_768,
        supportedModalities = setOf(ModelModality.TEXT),
        availabilityStatus = ModelAvailabilityStatus.FREE_API_AVAILABLE,
        lastVerifiedTimestamp = "2026-12-24T00:00:00Z",
        officialDocsUrl = "https://example.com",
        version = "1",
        capabilityProfile = ModelCapabilityProfile(80, 80, 80, 80, 80, 80, 80, 80, 80, 80)
    )

    @Test
    fun providerManager_verifiedMapEmpty_returnsFalse() {
        val registry = ModelRegistry()
        val quota = QuotaManager()
        val pm = ProviderManager(emptyMap(), registry, quota, ModelUpdateManager(registry))
        assertFalse(pm.isProviderConfirmedOnGateway(HostingProvider.GROQ, emptyMap()))
        assertFalse(pm.isProviderConfirmedOnGateway(HostingProvider.OPENROUTER_FREE, emptyMap()))
        assertTrue(pm.isProviderConfirmedOnGateway(HostingProvider.GROQ, mapOf("groq" to true)))
        assertFalse(pm.isProviderConfirmedOnGateway(HostingProvider.GROQ, mapOf("gemini" to true)))
    }

    @Test
    fun providerManager_returnsLocalByokDirectAdapter_whenGatewayUnconfirmed() {
        val registry = ModelRegistry()
        val quota = QuotaManager()
        val localGroq = FakeAdapter(HostingProvider.GROQ, configured = true)
        val gw = SmartGatewayAdapter(
            baseUrlProvider = { "https://sandy.bhattacharyareena1986.workers.dev" },
            clientTokenProvider = { "tok_test_12345" },
            authCredentialProvider = { GatewayAuthCredential("tok_test_12345", SmartGatewayAdapter.AUTH_MODE_MASTER_TOKEN) }
        )
        val verifiedField = SmartGatewayAdapter::class.java.getDeclaredField("verifiedGatewayProviders").apply {
            isAccessible = true
        }
        verifiedField.set(gw, mapOf("gemini" to true)) // Groq NOT confirmed on Gateway

        val pm = ProviderManager(
            adapters = mapOf(HostingProvider.GROQ to localGroq),
            modelRegistry = registry,
            quotaManager = quota,
            modelUpdateManager = ModelUpdateManager(registry),
            smartGatewayAdapter = gw,
            connectionModeProvider = { ConnectionMode.SMART_GATEWAY }
        )
        val resolved = pm.getAdapter(HostingProvider.GROQ)
        assertSame(localGroq, resolved)

        // When Groq IS confirmed on Gateway alongside local BYOK, it wraps in GatewayRoutingAdapter
        verifiedField.set(gw, mapOf("groq" to true))
        val wrapped = pm.getAdapter(HostingProvider.GROQ)
        assertTrue(wrapped is GatewayRoutingAdapter)
    }

    @Test
    fun gatewayRoutingAdapter_marksHttp424EligibleForByokFallback() {
        val err424 = ProviderException(httpCode = 424, message = "provider_unavailable_on_gateway")
        assertTrue(GatewayRoutingAdapter.isEligibleGatewayFallbackError(err424))
    }

    @Test
    fun ensembleCoordinator_dynamicMoaHardDeadlinesExceed25sForMaxAndUltimate() {
        assertEquals(45_000L, EnsembleCoordinator.moaHardDeadlineFor(PowerStop.DEFAULT, ThinkingMode.NORMAL))
        assertEquals(75_000L, EnsembleCoordinator.moaHardDeadlineFor(PowerStop.MAXIMUM_POWER, ThinkingMode.NORMAL))
        assertEquals(75_000L, EnsembleCoordinator.moaHardDeadlineFor(PowerStop.DEFAULT, ThinkingMode.CRITICAL))
        assertEquals(105_000L, EnsembleCoordinator.moaHardDeadlineFor(PowerStop.ULTIMATE_MAX_POWER, ThinkingMode.NORMAL))
        assertEquals(105_000L, EnsembleCoordinator.moaHardDeadlineFor(PowerStop.DEFAULT, ThinkingMode.SUPER_EXTREME))
    }

    @Test
    fun activeModelHealthManager_deadDisabledExpiresAfter30MinutesAndResetsPerProvider() {
        val registry = ModelRegistry()
        val health = ActiveModelHealthManager(registry)
        val groqModel = testModel(HostingProvider.GROQ, "groq_m1")
        val now = 1_000_000L

        health.markDegraded(groqModel, "HTTP 404", httpCode = 404, nowMs = now)
        assertEquals(ModelHealthState.DEAD_DISABLED, health.getStatus(groqModel.internalId, nowMs = now)?.state)
        assertFalse(health.isHealthyForParallel(groqModel, setOf(HostingProvider.GROQ), nowMs = now + 60_000L))
        // Expires after 30 minutes
        val after30m = now + ActiveModelHealthManager.DEAD_MODEL_TTL_MS
        assertNull(health.getStatus(groqModel.internalId, nowMs = after30m))
        assertTrue(health.isHealthyForParallel(groqModel, setOf(HostingProvider.GROQ), nowMs = after30m))

        // Immediate reset on provider key save
        health.markDegraded(groqModel, "HTTP 402", httpCode = 402, nowMs = after30m)
        health.resetProviderHealth(HostingProvider.GROQ)
        assertNull(health.getStatus(groqModel.internalId, nowMs = after30m))
    }

    @Test
    fun artifactExtractor_preservesModuleTypeWrapsJsxAndNormalizesCrlfPatches() {
        val md = """
            ```html
            // index.html
            <!DOCTYPE html><html><head></head><body><script type="module" defer src="./main.js"></script></body></html>
            ```
            ```js
            // main.js
            import { greet } from './util.js';
            console.log(greet());
            ```
        """.trimIndent()
        val extracted = ArtifactExtractor.extract(md)
        val preview = extracted.previewHtml.orEmpty()
        assertTrue("Expected type='module' preserved in $preview", preview.contains("type='module'"))
        assertTrue("Expected defer preserved in $preview", preview.contains("defer"))

        val jsxMd = """
            ```tsx
            import React from 'react';
            export default function App() { return <div>Hello</div>; }
            ```
        """.trimIndent()
        val jsxPreview = ArtifactExtractor.extract(jsxMd).previewHtml.orEmpty()
        assertTrue("Expected Babel script wrapper", jsxPreview.contains("text/babel"))
        assertTrue("Expected offline fallback banner", jsxPreview.contains("__offline_fallback"))

        val crlfFile = GeneratedArtifactFile(path = "app.js", language = "js", content = "const a = 1;\r\nconst b = 2;\r\n")
        val patchMd = """
            // app.js
            <<<<<<< SEARCH
            const a = 1;
            const b = 2;
            =======
            const a = 10;
            const b = 20;
            >>>>>>> REPLACE
        """.trimIndent()
        val patchRes = ArtifactExtractor.applySurgicalPatches(listOf(crlfFile), patchMd)
        assertEquals(1, patchRes.appliedCount)
        assertEquals(0, patchRes.failedCount)
        assertEquals("const a = 10;\nconst b = 20;\n", patchRes.updatedFiles.first().content)
    }

    @Test
    fun gitHubApkBuilder_selectMatchingWorkflowRunFiltersByDispatchTimestampAndEvent() = runBlocking {
        val svc = GitHubApkBuilderService()
        val dispatchMs = svc.parseIsoTimestampMs("2026-12-24T12:00:00Z")
        val json = """
            {
              "workflow_runs": [
                {"id": 101, "event": "push", "status": "completed", "conclusion": "success", "created_at": "2026-12-24T12:01:00Z", "html_url": "https://github.com/a/b/actions/runs/101"},
                {"id": 102, "event": "workflow_dispatch", "status": "completed", "conclusion": "success", "created_at": "2026-12-24T11:55:00Z", "html_url": "https://github.com/a/b/actions/runs/102"},
                {"id": 103, "event": "workflow_dispatch", "status": "in_progress", "conclusion": null, "created_at": "2026-12-24T12:00:10Z", "html_url": "https://github.com/a/b/actions/runs/103"}
              ]
            }
        """.trimIndent()
        val selected = svc.selectMatchingWorkflowRun(json, dispatchMs)
        assertNotNull(selected)
        assertEquals(103L, selected?.id)
        assertEquals("workflow_dispatch", selected?.event)
    }
}
