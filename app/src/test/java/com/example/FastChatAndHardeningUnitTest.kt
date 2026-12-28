package com.example

import com.example.data.models.PowerStop
import com.example.data.models.TaskCategory
import com.example.data.models.ThinkingMode
import com.example.fusion.CarbonFusionResearchRegistry
import com.example.fusion.Neon4Engine
import com.example.fusion.NeonRequestPayload
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.orchestration.ExecutionMode
import com.example.orchestration.FastPathIntentClassifier
import com.example.orchestration.IntelligentRouter
import com.example.orchestration.ModelRegistry
import com.example.orchestration.TaskClassifier
import com.example.providers.GeminiPlatformAdapter
import com.example.providers.OpenAiCompatibleAdapter
import com.example.providers.ProviderException
import com.example.providers.ProviderRequest
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FastChatAndHardeningUnitTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    @Test
    fun `conversational prompts route to SINGLE_FAST_ROUTE even under CRITICAL and MAXIMUM_POWER`() {
        val registry = ModelRegistry()
        listOf(
            HostingProvider.FIREBASE_AI_LOGIC,
            HostingProvider.GROQ,
            HostingProvider.OPENROUTER_FREE,
            HostingProvider.NVIDIA_NIM
        ).forEach { registry.updateProviderAvailability(it, ModelAvailabilityStatus.FREE_API_AVAILABLE) }

        val classifier = TaskClassifier
        val router = IntelligentRouter(registry)
        val configured = setOf(
            HostingProvider.FIREBASE_AI_LOGIC,
            HostingProvider.GROQ,
            HostingProvider.OPENROUTER_FREE,
            HostingProvider.NVIDIA_NIM
        )

        val fastPrompts = listOf(
            "My name is Sandeep Bhattacharya",
            "amar nam sandeep",
            "What is the capital of India?",
            "আমার নাম সন্দীপ"
        )

        for (prompt in fastPrompts) {
            val classification = classifier.classify(prompt)
            val execMode = FastPathIntentClassifier.classify(prompt, classification)
            assertTrue("Expected isCasualGreeting=true for '$prompt'", classification.isCasualGreeting)
            assertEquals("Expected FAST_CHAT for '$prompt'", ExecutionMode.FAST_CHAT, execMode)

            val plan = router.buildRoutingPlan(
                classification = classification,
                configuredProviders = configured,
                healthMap = emptyMap(),
                collaborationEnabled = true,
                thinkingMode = ThinkingMode.SUPER_EXTREME,
                powerStop = PowerStop.MAXIMUM_POWER,
                selectedModelId = IntelligentRouter.SUPER_MIXED_ENGINE_ID,
                rawPrompt = prompt
            )
            assertEquals("Expected SINGLE_FAST_ROUTE for '$prompt'", "SINGLE_FAST_ROUTE", plan.ensembleMode)
            assertTrue("Expected no collaborators for '$prompt'", plan.collaborators.isEmpty())
            assertNull("Expected no synthesizer for '$prompt'", plan.synthesizerModel)
        }

        // Preserve Bengali multilingual categorization for Banglish intro
        assertEquals(TaskCategory.BENGALI_MULTILINGUAL, classifier.classify("amar nam sandeep").category)

        // Creative poetry / build prompts must NOT be hijacked into FAST_CHAT
        assertFalse(TaskClassifier.isConversationalFastChat("একটি কবিতা লেখো"))
        assertFalse(TaskClassifier.isConversationalFastChat("Write a poem about rain"))

        val buildPrompt = "Build a 3D space shooter HTML5 game"
        val buildClass = classifier.classify(buildPrompt)
        assertFalse(buildClass.isCasualGreeting)
        assertEquals(ExecutionMode.BUILD_MODE, FastPathIntentClassifier.classify(buildPrompt, buildClass))
        val buildPlan = router.buildRoutingPlan(
            classification = buildClass,
            configuredProviders = configured,
            healthMap = emptyMap(),
            collaborationEnabled = true,
            thinkingMode = ThinkingMode.CRITICAL,
            powerStop = PowerStop.DEFAULT,
            selectedModelId = IntelligentRouter.SUPER_MIXED_ENGINE_ID,
            rawPrompt = buildPrompt
        )
        assertEquals("SEQUENTIAL_RELAY_REPAIR", buildPlan.ensembleMode)
        assertTrue(buildPlan.collaborators.size >= 2)
    }

    @Test
    fun `openai and gemini adapters resolve tiered timeouts accurately`() {
        val registry = ModelRegistry()
        val groqModel = registry.getModelById("groq_openai_gpt_oss_120b")!!
        val geminiModel = CarbonFusionResearchRegistry.buildCommercialFrontierDescriptors()
            .first { it.internalId == CarbonFusionResearchRegistry.GEMINI_4_NEON_INTERNAL_ID }

        val openAiAdapter = OpenAiCompatibleAdapter(
            hostingProvider = HostingProvider.GROQ,
            apiKeyProvider = { "test-key" }
        )
        val geminiAdapter = GeminiPlatformAdapter(apiKeyProvider = { "test-gemini-key" })

        val fastReq = ProviderRequest(
            model = groqModel,
            prompt = "Hello",
            thinkingMode = ThinkingMode.NORMAL,
            powerStop = PowerStop.DEFAULT,
            isBuildMode = false,
            timeoutMs = 120_000L
        )
        val openAiFast = openAiAdapter.resolveTimeouts(fastReq)
        assertEquals(8_000L, openAiFast.connectMs)
        assertEquals(15_000L, openAiFast.readMs)
        assertEquals(30_000L, openAiFast.callMs)

        val deepReq = fastReq.copy(
            model = geminiModel,
            thinkingMode = ThinkingMode.CRITICAL,
            isBuildMode = true,
            timeoutMs = 120_000L
        )
        val geminiDeep = geminiAdapter.resolveTimeouts(deepReq)
        assertEquals(10_000L, geminiDeep.connectMs)
        assertEquals(35_000L, geminiDeep.readMs)
        assertEquals(90_000L, geminiDeep.callMs)

        val customShort = openAiAdapter.resolveTimeouts(fastReq.copy(timeoutMs = 250L))
        assertEquals(250L, customShort.callMs)
    }

    @Test
    fun `openai adapter 12s ttft watchdog cancels keepalive-only stall and throws transient 504`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .throttleBody(16, 1500, TimeUnit.MILLISECONDS)
                .setBody(": OPENROUTER PROCESSING KEEP ALIVE STREAM DATA BUFFER EXTRA BYTES\n\n: keepalive padding extra bytes\n\n")
        )

        val registry = ModelRegistry()
        val model = registry.getModelById("groq_openai_gpt_oss_120b")!!
        val adapter = OpenAiCompatibleAdapter(
            hostingProvider = HostingProvider.OPENROUTER_FREE,
            apiKeyProvider = { "test-key" },
            baseUrl = server.url("/api/v1/").toString(),
            ttftWatchdogMs = 300L
        )

        val startMs = System.currentTimeMillis()
        try {
            adapter.streamChat(
                ProviderRequest(
                    model = model,
                    prompt = "Hi there",
                    thinkingMode = ThinkingMode.NORMAL,
                    powerStop = PowerStop.DEFAULT,
                    timeoutMs = 20_000L
                )
            ).toList()
            fail("Expected ProviderException 504 from TTFT watchdog")
        } catch (e: ProviderException) {
            val elapsed = System.currentTimeMillis() - startMs
            assertEquals(504, e.httpCode)
            assertTrue(e.isTransient)
            assertTrue("Expected watchdog abort < 4000ms, took ${elapsed}ms", elapsed < 4000L)
        }
    }

    @Test
    fun `gemini adapter 12s ttft watchdog and call timeout map to transient 504`() = runBlocking {
        // Test 1: SSE comment keepalive stall triggers TTFT watchdog 504
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .throttleBody(16, 1500, TimeUnit.MILLISECONDS)
                .setBody(": keepalive stream stall padding bytes extra data keep waiting\n\n")
        )
        // Test 2: Complete headerless hang triggers OkHttp callTimeout InterruptedIOException -> 504
        server.enqueue(
            MockResponse()
                .setBodyDelay(5, TimeUnit.SECONDS)
                .setResponseCode(200)
                .setBody("""{"candidates":[{"content":{"parts":[{"text":"too late"}]}}]}""")
        )

        val geminiModel = CarbonFusionResearchRegistry.buildCommercialFrontierDescriptors()
            .first { it.internalId == CarbonFusionResearchRegistry.GEMINI_4_NEON_INTERNAL_ID }
        val adapter = GeminiPlatformAdapter(
            apiKeyProvider = { "test-gemini-key" },
            baseUrl = server.url("/v1beta/").toString(),
            ttftWatchdogMs = 250L
        )

        try {
            adapter.streamChat(
                ProviderRequest(
                    model = geminiModel,
                    prompt = "Hello",
                    thinkingMode = ThinkingMode.NORMAL,
                    powerStop = PowerStop.DEFAULT,
                    timeoutMs = 20_000L
                )
            ).toList()
            fail("Expected Gemini TTFT watchdog ProviderException 504")
        } catch (e: ProviderException) {
            assertEquals(504, e.httpCode)
            assertTrue(e.isTransient)
        }

        try {
            adapter.streamChat(
                ProviderRequest(
                    model = geminiModel,
                    prompt = "Hello",
                    timeoutMs = 200L
                )
            ).toList()
            fail("Expected Gemini callTimeout ProviderException 504")
        } catch (e: ProviderException) {
            assertEquals(504, e.httpCode)
            assertTrue(e.isTransient)
        }
    }

    @Test
    fun `neon4engine caps interactive timeout at 90s and reserves 900s strictly for background`() {
        val interactive = Neon4Engine.sanitizeNeonPayload(
            NeonRequestPayload(
                input = "Hello",
                expectedOutputTokens = 8_192,
                background = false,
                timeoutMs = 900_000L
            )
        )
        assertFalse(interactive.background)
        assertEquals(Neon4Engine.MAX_INTERACTIVE_TIMEOUT_MS, interactive.timeoutMs)

        val explicitBg = Neon4Engine.sanitizeNeonPayload(
            NeonRequestPayload(
                input = "Generate huge app",
                expectedOutputTokens = 8_192,
                background = true,
                timeoutMs = 60_000L
            )
        )
        assertTrue(explicitBg.background)
        assertEquals(Neon4Engine.MIN_CLIENT_TIMEOUT_MS, explicitBg.timeoutMs)

        val largeOutputBg = Neon4Engine.sanitizeNeonPayload(
            NeonRequestPayload(
                input = "Long decode",
                expectedOutputTokens = 70_000,
                background = false,
                timeoutMs = 60_000L
            )
        )
        assertTrue(largeOutputBg.background)
        assertEquals(Neon4Engine.MIN_CLIENT_TIMEOUT_MS, largeOutputBg.timeoutMs)
    }
}
