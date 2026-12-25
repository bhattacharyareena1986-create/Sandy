package com.example

import com.example.data.models.GeneratedArtifactFile
import com.example.models.FreeTierEligibility
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.models.ModelCapabilityProfile
import com.example.models.ModelMetadata
import com.example.models.ModelModality
import com.example.models.OriginCompany
import com.example.orchestration.ArtifactExtractor
import com.example.orchestration.FreeTierGuard
import com.example.orchestration.GuardDecision
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.providers.AIProviderAdapter
import com.example.providers.ConnectionTestResult
import com.example.providers.GatewayRoutingAdapter
import com.example.providers.ProviderCompletionResult
import com.example.providers.ProviderException
import com.example.providers.ProviderManager
import com.example.providers.ProviderRequest
import com.example.providers.ProviderStreamEvent
import com.example.providers.RemoteModelDescriptor
import com.example.providers.SmartGatewayAdapter
import com.example.repositories.AppPreferences
import com.example.repositories.ConnectionMode
import com.example.thinking.RequestParameterSanitizer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SmartGatewayAndStudioUpgradesTest {

    private fun sampleFreeModel(
        id: String = "groq_test",
        provider: HostingProvider = HostingProvider.GROQ,
        modelId: String = "openai/gpt-oss-120b",
        modalities: Set<ModelModality> = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE)
    ) = ModelMetadata(
        internalId = id,
        modelName = "Test Free Model",
        originCompany = OriginCompany.OPENAI,
        hostingProvider = provider,
        officialModelId = modelId,
        apiEndpoint = "https://api.groq.com/openai/v1/chat/completions",
        inputPricePer1M = 0.0,
        outputPricePer1M = 0.0,
        freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
        rateLimits = "Free",
        contextWindow = 131_072,
        supportedModalities = modalities,
        availabilityStatus = ModelAvailabilityStatus.FREE_API_AVAILABLE,
        lastVerifiedTimestamp = "2026-12-21T00:00:00Z",
        officialDocsUrl = "https://example.com",
        version = "1.0",
        capabilityProfile = ModelCapabilityProfile(90, 90, 90, 90, 90, 90)
    )

    @Test
    fun gatewayTelemetryHeadersParseAccurately() {
        val headers = mapOf(
            "X-Gateway-Provider" to "gemini",
            "X-Gateway-Model" to "gemini-2.5-flash",
            "X-Gateway-Fallback-Count" to "2",
            "X-Gateway-Cache-Status" to "HIT",
            "X-Gateway-Latency-Ms" to "148"
        )
        val parsed = SmartGatewayAdapter.parseTelemetryHeaders({ headers[it] }, fallbackLatencyMs = 999L)
        assertEquals("gemini", parsed.provider)
        assertEquals("gemini-2.5-flash", parsed.model)
        assertEquals(2, parsed.fallbackCount)
        assertEquals("HIT", parsed.cacheStatus)
        assertEquals(148L, parsed.latencyMs)
    }

    @Test
    fun gatewayUrlValidationRequiresHttps() {
        assertTrue(AppPreferences.isValidGatewayUrl("https://super-mixed-smart-gateway.example.workers.dev"))
        assertTrue(AppPreferences.isValidGatewayUrl("https://my-gw.workers.dev/"))
        assertFalse(AppPreferences.isValidGatewayUrl("http://my-gw.workers.dev"))
        assertFalse(AppPreferences.isValidGatewayUrl(""))
        assertFalse(AppPreferences.isValidGatewayUrl("https://not a valid host"))
    }

    @Test
    fun gatewayRoutingFallsBackToDirectOnError1027() = runBlocking {
        var noticeReceived: String? = null
        val fakeDirect = object : AIProviderAdapter {
            override val hostingProvider = HostingProvider.GROQ
            override fun isConfigured() = true
            override suspend fun testConnection() = ConnectionTestResult(true, "ok", 10L)
            override fun streamChat(request: ProviderRequest): Flow<ProviderStreamEvent> = flow {
                emit(ProviderStreamEvent.TextDelta("direct-stream-ok"))
                emit(ProviderStreamEvent.Completed(ProviderCompletionResult(text = "direct-stream-ok", latencyMs = 22L)))
            }
            override suspend fun generateChat(request: ProviderRequest) =
                ProviderCompletionResult(text = "direct-unary-ok", latencyMs = 15L)
            override suspend fun fetchModelCatalog(): Result<List<RemoteModelDescriptor>> = Result.success(emptyList())
        }

        var sawStrictProvider = false
        val failingGateway = object : SmartGatewayAdapter(
            baseUrlProvider = { "https://gw.example.workers.dev" },
            clientTokenProvider = { "tok-123" }
        ) {
            override suspend fun generateChat(request: ProviderRequest): ProviderCompletionResult {
                sawStrictProvider = request.strictProvider
                throw ProviderException(
                    httpCode = 503,
                    isTransient = true,
                    isGatewayFallbackEligible = true,
                    message = "Cloudflare Worker free request limit reached (Error 1027)."
                )
            }

            override fun streamChat(request: ProviderRequest): Flow<ProviderStreamEvent> = flow {
                sawStrictProvider = request.strictProvider
                throw ProviderException(
                    httpCode = 503,
                    isTransient = true,
                    isGatewayFallbackEligible = true,
                    message = "Error 1027"
                )
            }
        }.apply {
            val field = SmartGatewayAdapter::class.java.getDeclaredField("verifiedGatewayProviders")
            field.isAccessible = true
            field.set(this, mapOf("groq" to true))
        }

        val registry = ModelRegistry()
        val manager = ProviderManager(
            adapters = mapOf(HostingProvider.GROQ to fakeDirect),
            modelRegistry = registry,
            quotaManager = QuotaManager(),
            modelUpdateManager = ModelUpdateManager(registry),
            smartGatewayAdapter = failingGateway,
            connectionModeProvider = { ConnectionMode.SMART_GATEWAY },
            autoFallbackToDirectProvider = { true },
            onGatewayFallbackNotice = { noticeReceived = it }
        )

        val adapter = manager.getAdapter(HostingProvider.GROQ)!!
        assertTrue(adapter is GatewayRoutingAdapter)

        val req = ProviderRequest(model = sampleFreeModel(), prompt = "hi")
        val unary = adapter.generateChat(req)
        assertTrue(sawStrictProvider)
        assertEquals("direct-unary-ok", unary.text)
        assertEquals(SmartGatewayAdapter.GATEWAY_BUSY_FALLBACK_NOTICE, noticeReceived)

        val streamed = adapter.streamChat(req).toList()
        assertTrue(streamed.any { it is ProviderStreamEvent.TextDelta && it.delta == "direct-stream-ok" })
    }

    @Test
    fun artifactExtractorAppliesSurgicalSearchReplacePatchesSafely() {
        val existing = listOf(
            GeneratedArtifactFile(
                path = "app.js",
                language = "js",
                content = "const speed = 4;\nfunction update() {\n  return speed * 2;\n}\n"
            ),
            GeneratedArtifactFile(
                path = "styles.css",
                language = "css",
                content = "body { background: #111; color: #fff; }\n"
            )
        )
        val patchMarkdown = """
            // app.js
            <<<<<<< SEARCH
            const speed = 4;
            =======
            const speed = 8;
            >>>>>>> REPLACE

            // styles.css
            <<<<<<< SEARCH
            background: #111;
            =======
            background: #000;
            >>>>>>> REPLACE
        """.trimIndent()

        val result = ArtifactExtractor.applySurgicalPatches(existing, patchMarkdown)
        assertEquals(2, result.appliedCount)
        assertEquals(0, result.failedCount)
        assertTrue(result.updatedFiles[0].content.contains("const speed = 8;"))
        assertTrue(result.updatedFiles[0].content.contains("return speed * 2;"))
        assertTrue(result.updatedFiles[1].content.contains("background: #000;"))

        // Missing search snippet should report failedCount without corrupting file
        val missingPatch = """
            // app.js
            <<<<<<< SEARCH
            DOES_NOT_EXIST
            =======
            REPLACED
            >>>>>>> REPLACE
        """.trimIndent()
        val missingRes = ArtifactExtractor.applySurgicalPatches(existing, missingPatch)
        assertEquals(0, missingRes.appliedCount)
        assertEquals(1, missingRes.failedCount)
        assertEquals(existing[0].content, missingRes.updatedFiles[0].content)
    }

    @Test
    fun requestParameterSanitizerClampsStudioControlsAndGatesJsonMode() {
        assertEquals(0.0, RequestParameterSanitizer.clampTemperature(-5.0), 0.001)
        assertEquals(1.5, RequestParameterSanitizer.clampTemperature(9.0), 0.001)
        assertEquals(0.7, RequestParameterSanitizer.clampTemperature(0.7), 0.001)

        val sanitized = RequestParameterSanitizer.sanitize(
            provider = HostingProvider.GROQ,
            officialModelId = "openai/gpt-oss-120b",
            requestedEffort = "high",
            isBuildMode = true,
            jsonModeOrToolsEnabled = true,
            requestedMaxTokens = 99_999
        )
        assertEquals(RequestParameterSanitizer.MAX_ALLOWED_OUTPUT_TOKENS, sanitized.maxOutputTokens)
        assertTrue(sanitized.maxOutputTokens <= RequestParameterSanitizer.MAX_STUDIO_FREE_TOKENS)

        val supportedPayload = JSONObject()
        RequestParameterSanitizer.applyStudioOverrides(
            payload = supportedPayload,
            temperature = 1.9,
            supportsJsonMode = true,
            jsonOutputMode = true
        )
        assertEquals(1.5, supportedPayload.getDouble("temperature"), 0.001)
        assertEquals("json_object", supportedPayload.getJSONObject("response_format").getString("type"))

        val unsupportedPayload = JSONObject()
        RequestParameterSanitizer.applyStudioOverrides(
            payload = unsupportedPayload,
            temperature = 0.2,
            supportsJsonMode = false,
            jsonOutputMode = true
        )
        assertFalse(unsupportedPayload.has("response_format"))
    }

    @Test
    fun modelRegistryAndFreeTierGuardBlockPaidModelsDuringRemoteSync() {
        val registry = ModelRegistry()
        val result = registry.syncFromRemoteGateway(
            listOf(
                ModelRegistry.RemoteGatewayModel(
                    id = "openrouter/openai/gpt-4o",
                    provider = "openrouter",
                    modelId = "openai/gpt-4o",
                    displayName = "GPT-4o (Paid)",
                    isFree = true
                ),
                ModelRegistry.RemoteGatewayModel(
                    id = "groq/openai/gpt-oss-120b",
                    provider = "groq",
                    modelId = "openai/gpt-oss-120b",
                    displayName = "GPT-OSS 120B",
                    isFree = true
                )
            )
        )
        assertEquals(1, result.rejectedPaidCount)
        assertEquals(1, result.updatedCount)

        val paidOpenRouter = sampleFreeModel(
            id = "bad_or",
            provider = HostingProvider.OPENROUTER_FREE,
            modelId = "openai/gpt-4o"
        )
        assertTrue(FreeTierGuard.validate(paidOpenRouter, isProviderConfigured = true) is GuardDecision.Rejected)
        assertTrue(FreeTierGuard.validate(sampleFreeModel(), isProviderConfigured = true) is GuardDecision.Allowed)
    }
}
