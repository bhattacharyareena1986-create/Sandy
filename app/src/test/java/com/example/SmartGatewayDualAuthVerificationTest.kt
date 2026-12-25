package com.example

import com.example.data.models.PowerStop
import com.example.data.models.ThinkingMode
import com.example.models.FreeTierEligibility
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.models.ModelCapabilityProfile
import com.example.models.ModelMetadata
import com.example.models.ModelModality
import com.example.models.OriginCompany
import com.example.orchestration.FreeTierGuard
import com.example.orchestration.GuardDecision
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.providers.AIProviderAdapter
import com.example.providers.ConnectionTestResult
import com.example.providers.GatewayAuthCredential
import com.example.providers.ProviderCompletionResult
import com.example.providers.ProviderManager
import com.example.providers.ProviderRequest
import com.example.providers.ProviderStreamEvent
import com.example.providers.RemoteModelDescriptor
import com.example.providers.SmartGatewayAdapter
import com.example.repositories.AppPreferences
import com.example.repositories.ConnectionMode
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SmartGatewayDualAuthVerificationTest {

    private fun testModel(
        id: String = "groq_gpt_oss_120b",
        provider: HostingProvider = HostingProvider.GROQ,
        officialId: String = "openai/gpt-oss-120b",
        inputPrice: Double = 0.0,
        outputPrice: Double = 0.0
    ) = ModelMetadata(
        internalId = id,
        modelName = "Test Model",
        originCompany = OriginCompany.OPENAI,
        hostingProvider = provider,
        officialModelId = officialId,
        apiEndpoint = "https://example.com",
        inputPricePer1M = inputPrice,
        outputPricePer1M = outputPrice,
        freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
        rateLimits = "Free",
        contextWindow = 131_072,
        supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
        availabilityStatus = ModelAvailabilityStatus.FREE_API_AVAILABLE,
        lastVerifiedTimestamp = "2026-12-22T00:00:00Z",
        officialDocsUrl = "https://example.com",
        version = "1.0",
        capabilityProfile = ModelCapabilityProfile(90, 90, 90, 90, 90, 90)
    )

    private fun localProxyAdapter(
        server: MockWebServer,
        forceRefreshCalls: MutableList<Boolean> = mutableListOf(),
        clientToken: String? = null
    ): SmartGatewayAdapter = object : SmartGatewayAdapter(
        baseUrlProvider = { "https://test.gateway.workers.dev" },
        clientTokenProvider = { clientToken },
        hasFirebaseSessionProvider = { true },
        authCredentialProvider = { forceRefresh ->
            forceRefreshCalls.add(forceRefresh)
            if (clientToken != null) {
                GatewayAuthCredential(clientToken, SmartGatewayAdapter.AUTH_MODE_MASTER_TOKEN)
            } else {
                GatewayAuthCredential(
                    token = if (forceRefresh) "fresh-jwt-2" else "stale-jwt-1",
                    authMode = SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT
                )
            }
        },
        client = SmartGatewayAdapter.defaultGatewayClient().newBuilder()
            .addInterceptor { chain ->
                val orig = chain.request()
                val pathWithQuery = orig.url.encodedPath + (orig.url.encodedQuery?.let { "?$it" } ?: "")
                val rewritten = orig.newBuilder()
                    .url(server.url(pathWithQuery))
                    .build()
                chain.proceed(rewritten)
            }
            .build()
    ) {}

    @Test
    fun `effectiveGatewayBaseUrl and defaultConnectionMode fall back cleanly to build config`() {
        val prefs = AppPreferences(gatewayBaseUrl = "", connectionMode = ConnectionMode.DIRECT_LOCAL)
        assertEquals(
            "https://my-default.workers.dev",
            AppPreferences.effectiveGatewayBaseUrl(prefs, buildConfigGatewayUrl = "https://my-default.workers.dev/")
        )
        assertEquals(
            ConnectionMode.SMART_GATEWAY,
            AppPreferences.defaultConnectionMode("https://my-default.workers.dev")
        )
        assertEquals(
            ConnectionMode.DIRECT_LOCAL,
            AppPreferences.defaultConnectionMode("")
        )
    }

    @Test
    fun `parseRemoteModelsJson reads display_name capabilities and skips unavailable entries`() {
        val raw = """
            {
              "object": "list",
              "data": [
                {
                  "id": "gemini-2.5-flash",
                  "provider": "gemini",
                  "display_name": "Gemini 2.5 Flash (Free)",
                  "capabilities": ["vision", "coding", "json_mode"],
                  "context_window": 1048576,
                  "free_tier": true,
                  "available": true
                },
                {
                  "id": "mistral-small-latest",
                  "provider": "mistral",
                  "display_name": "Mistral Small",
                  "capabilities": ["coding", "json"],
                  "free_tier": true,
                  "available": false
                }
              ]
            }
        """.trimIndent()

        val parsed = SmartGatewayAdapter.parseRemoteModelsJson(raw)
        assertEquals(1, parsed.size)
        assertEquals("Gemini 2.5 Flash (Free)", parsed[0].displayName)
        assertTrue(parsed[0].supportsVision)
        assertTrue(parsed[0].supportsJson)
        assertEquals(1_048_576, parsed[0].contextWindow)
    }

    @Test
    fun `resolveGatewayModelSlug preserves concrete model ids and buildGatewayPayload forwards full reasoning`() {
        val groqReq = ProviderRequest(
            model = testModel(provider = HostingProvider.GROQ, officialId = "openai/gpt-oss-120b"),
            prompt = "solve",
            thinkingMode = ThinkingMode.SUPER_EXTREME,
            powerStop = PowerStop.ULTIMATE_MAX_POWER,
            maxOutputTokens = 32_768
        )
        assertEquals("groq/openai/gpt-oss-120b", SmartGatewayAdapter.resolveGatewayModelSlug(groqReq))

        val adapter = SmartGatewayAdapter(
            baseUrlProvider = { "https://gw.example.workers.dev" },
            clientTokenProvider = { "tok" }
        )
        val payload = adapter.buildGatewayPayload(groqReq, stream = true)
        assertEquals("groq/openai/gpt-oss-120b", payload.getString("model"))
        assertEquals(32_768, payload.getInt("max_tokens"))
        assertEquals("high", payload.getString("reasoning_effort"))
        assertEquals("parsed", payload.getString("reasoning_format"))
        assertTrue(payload.getJSONObject("reasoning").getBoolean("enabled"))
        assertEquals("high", payload.getJSONObject("reasoning").getString("effort"))
        assertFalse(payload.has("include_reasoning"))

        val geminiReq = ProviderRequest(
            model = testModel(provider = HostingProvider.FIREBASE_AI_LOGIC, officialId = "gemini-4-neon"),
            prompt = "deep",
            thinkingMode = ThinkingMode.SUPER_EXTREME,
            maxOutputTokens = 24_000
        )
        val gemPayload = adapter.buildGatewayPayload(geminiReq, stream = true)
        assertEquals("gemini/gemini-4-neon", gemPayload.getString("model"))
        assertEquals("xhigh", gemPayload.getString("reasoning_effort"))
        assertEquals("xhigh", gemPayload.getString("thinking_level"))
        assertEquals(24_000, gemPayload.getInt("max_tokens"))

        val streamClient = adapter.buildStreamingClientFor(geminiReq)
        assertTrue("Expected readTimeout >= 120s", streamClient.readTimeoutMillis >= 120_000)
        assertTrue("Expected callTimeout >= 300s", streamClient.callTimeoutMillis >= 300_000)
    }

    @Test
    fun `dual auth retries once with forceRefresh=true on HTTP 401 and echoes nonce plus live probe`() = runBlocking {
        val server = MockWebServer()
        val seenRequests = mutableListOf<RecordedRequest>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seenRequests.add(request)
                val nonce = request.getHeader("X-Verify-Nonce").orEmpty()
                return if (seenRequests.size == 1) {
                    MockResponse()
                        .setResponseCode(401)
                        .setBody("""{"error":{"message":"expired","failed_stage":3,"stage_name":"JWT_CLAIMS_VALIDATION"}}""")
                } else {
                    MockResponse()
                        .setResponseCode(200)
                        .addHeader("X-Gateway-Auth-Stage", "5/5-VERIFIED")
                        .addHeader("X-Gateway-Auth-Mode", "firebase_jwt")
                        .addHeader("X-Verify-Nonce-Echo", nonce)
                        .setBody(
                            """{
                                "verified":true,
                                "stages_passed":5,
                                "auth_mode":"firebase_jwt",
                                "uid":"uid-abc",
                                "uid_hash":"deadbeef",
                                "server_nonce_echo":"$nonce",
                                "server_timestamp_utc":"2026-12-22T00:00:00Z",
                                "unlimited_free_access":true,
                                "active_providers":["groq","cerebras"],
                                "active_provider_count":2,
                                "live_probe":[{"provider":"groq","ok":true,"http_status":200,"latency_ms":91,"working_keys":2,"total_keys":2}]
                            }""".trimIndent()
                        )
                }
            }
        }
        server.start()
        try {
            val forceRefreshCalls = mutableListOf<Boolean>()
            val adapter = localProxyAdapter(server, forceRefreshCalls)
            assertTrue(adapter.isConfigured())

            val res = adapter.verifyFiveStageGatewayAccess(liveProbe = true)
            assertTrue(res.ok)
            assertTrue(res.verified)
            assertEquals(5, res.stagesPassed)
            assertEquals("firebase_jwt", res.authMode)
            assertTrue(res.unlimitedFreeAccess)
            assertEquals(1, res.liveProbeResults.size)
            assertEquals("groq", res.liveProbeResults[0].provider)
            assertEquals(2, res.liveProbeResults[0].workingKeys)
            assertEquals(listOf(false, true), forceRefreshCalls)

            assertEquals("Bearer stale-jwt-1", seenRequests[0].getHeader("Authorization"))
            assertEquals("POST", seenRequests[1].method)
            assertTrue(seenRequests[1].path!!.contains("live_probe=true"))
            assertEquals("Bearer fresh-jwt-2", seenRequests[1].getHeader("Authorization"))
            assertEquals(SmartGatewayAdapter.DEFAULT_APP_PACKAGE, seenRequests[1].getHeader("X-App-Package"))
            assertTrue(!seenRequests[1].getHeader("X-Verify-Nonce").isNullOrBlank())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `verifyFiveStageGatewayAccess rejects mismatched server_nonce_echo and incomplete stages`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"verified":true,"stages_passed":5,"server_nonce_echo":"spoofed-wrong-nonce","unlimited_free_access":true}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"verified":true,"stages_passed":3,"unlimited_free_access":true}""")
        )
        server.start()
        try {
            val adapter = localProxyAdapter(server, clientToken = "master-tok")
            val spoofed = adapter.verifyFiveStageGatewayAccess()
            assertFalse(spoofed.ok)
            assertFalse(spoofed.verified)
            assertEquals("NONCE_ECHO_MISMATCH", spoofed.stageName)

            val incomplete = adapter.verifyFiveStageGatewayAccess()
            assertFalse(incomplete.ok)
            assertEquals(0, incomplete.stagesPassed)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `streamChat parses reasoning_content reasoning reasoning_details inline think tags and telemetry headers`() = runBlocking {
        val server = MockWebServer()
        val sseBody = listOf(
            """data: {"model":"openai/gpt-oss-120b","choices":[{"delta":{"reasoning_content":"Step 1. "}}]}""",
            """data: {"choices":[{"delta":{"reasoning":"Step 2. "}}]}""",
            """data: {"choices":[{"delta":{"reasoning_details":[{"summary":"Step 3. "}]}}]}""",
            """data: {"choices":[{"delta":{"content":"<thi"}}]}""",
            """data: {"choices":[{"delta":{"content":"nk>Step 4.</think>Final answer!"}}]}""",
            """data: [DONE]"""
        ).joinToString("\n\n") + "\n\n"

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream; charset=utf-8")
                .addHeader("X-Gateway-Provider", "groq")
                .addHeader("X-Gateway-Model", "openai/gpt-oss-120b")
                .addHeader("X-Gateway-Auth-Stage", "5/5-VERIFIED")
                .addHeader("X-Gateway-Auth-Mode", "master_token")
                .addHeader("X-Gateway-Reasoning-Applied", "high")
                .addHeader("X-Gateway-Max-Tokens", "16384")
                .setBody(sseBody)
        )
        server.start()
        try {
            val adapter = localProxyAdapter(server, clientToken = "master-tok")
            val events = adapter.streamChat(
                ProviderRequest(
                    model = testModel(),
                    prompt = "go",
                    thinkingMode = ThinkingMode.HIGH
                )
            ).toList()

            val thinking = events.filterIsInstance<ProviderStreamEvent.ThinkingDelta>().joinToString("") { it.delta }
            val text = events.filterIsInstance<ProviderStreamEvent.TextDelta>().joinToString("") { it.delta }
            val completed = events.filterIsInstance<ProviderStreamEvent.Completed>().single().result

            assertEquals("Step 1. Step 2. Step 3. Step 4.", thinking)
            assertEquals("Final answer!", text)
            assertEquals("5/5-VERIFIED", completed.gatewayAuthStage)
            assertEquals("master_token", completed.gatewayAuthMode)
            assertEquals("high", completed.gatewayReasoningApplied)
            assertEquals(16_384, completed.gatewayMaxTokens)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `ProviderManager includes CEREBRAS in Smart Gateway mode and FreeTierGuard allows configured zero-cost Gemini direct`() {
        val registry = ModelRegistry()
        val unconfiguredCerebras = object : AIProviderAdapter {
            override val hostingProvider = HostingProvider.CEREBRAS
            override fun isConfigured() = false
            override suspend fun testConnection() = ConnectionTestResult(false, "no key", 0L)
            override suspend fun fetchModelCatalog(): Result<List<RemoteModelDescriptor>> = Result.success(emptyList())
            override suspend fun generateChat(request: ProviderRequest) = ProviderCompletionResult("unused")
            override fun streamChat(request: ProviderRequest) = emptyFlow<ProviderStreamEvent>()
        }
        val gw = SmartGatewayAdapter(
            baseUrlProvider = { "https://gw.example.workers.dev" },
            clientTokenProvider = { null },
            hasFirebaseSessionProvider = { true }
        ).apply {
            val field = SmartGatewayAdapter::class.java.getDeclaredField("verifiedGatewayProviders")
            field.isAccessible = true
            field.set(this, mapOf("cerebras" to true))
        }
        val pm = ProviderManager(
            adapters = mapOf(HostingProvider.CEREBRAS to unconfiguredCerebras),
            modelRegistry = registry,
            quotaManager = QuotaManager(),
            modelUpdateManager = ModelUpdateManager(registry),
            smartGatewayAdapter = gw,
            connectionModeProvider = { ConnectionMode.SMART_GATEWAY }
        )
        pm.refreshConfigurationStates()
        assertTrue(HostingProvider.CEREBRAS in pm.getConfiguredProviders())
        assertFalse(pm.isProviderConfirmedOnGateway(HostingProvider.GROQ))

        val zeroCostGemini = testModel(
            id = "gemini_direct_free",
            provider = HostingProvider.GEMINI_PLATFORM_DIRECT,
            officialId = "gemini-2.5-flash",
            inputPrice = 0.0,
            outputPrice = 0.0
        )
        assertTrue(FreeTierGuard.validate(zeroCostGemini, isProviderConfigured = true, allowDirectGeminiFallback = true) is GuardDecision.Allowed)
        assertFalse(FreeTierGuard.validate(zeroCostGemini.copy(inputPricePer1M = 1.0), isProviderConfigured = true, allowDirectGeminiFallback = true) is GuardDecision.Allowed)
        assertFalse(FreeTierGuard.validate(zeroCostGemini.copy(hostingProvider = HostingProvider.OPENAI_DIRECT), isProviderConfigured = true, allowDirectGeminiFallback = true) is GuardDecision.Allowed)
        assertFalse(FreeTierGuard.validate(zeroCostGemini.copy(hostingProvider = HostingProvider.ANTHROPIC_DIRECT), isProviderConfigured = true, allowDirectGeminiFallback = true) is GuardDecision.Allowed)
    }
}
