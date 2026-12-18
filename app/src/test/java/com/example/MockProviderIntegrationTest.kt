package com.example

import com.example.data.models.PipelineEvent
import com.example.data.models.PowerStop
import com.example.data.models.StepStatus
import com.example.data.models.ThinkingMode
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.orchestration.EnsembleCoordinator
import com.example.orchestration.IntelligentRouter
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.orchestration.SuperMixedEngine
import com.example.providers.AIProviderAdapter
import com.example.providers.OpenAiCompatibleAdapter
import com.example.providers.ProviderException
import com.example.providers.ProviderManager
import com.example.providers.ProviderRequest
import com.example.quota.ModelCooldownRegistry
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MockProviderIntegrationTest {

    private lateinit var primaryServer: MockWebServer
    private lateinit var secondaryServer: MockWebServer

    @Before
    fun setUp() {
        primaryServer = MockWebServer().apply { start() }
        secondaryServer = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        primaryServer.shutdown()
        secondaryServer.shutdown()
    }

    @Test
    fun `sse streaming chat parses chunks tokens and injects model-safe reasoning params`() = runBlocking {
        val sseBody = """
            data: {"choices":[{"delta":{"content":"Hello "}}]}

            data: {"choices":[{"delta":{"content":"World!"}}],"usage":{"prompt_tokens":10,"completion_tokens":4}}

            data: [DONE]

        """.trimIndent()

        primaryServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setHeader("x-ratelimit-remaining-requests", "29")
                .setHeader("x-ratelimit-limit-requests", "30")
                .setBody(sseBody)
        )

        val registry = ModelRegistry()
        val gptOss = registry.getModelById("groq_openai_gpt_oss_120b")!!
        val adapter = OpenAiCompatibleAdapter(
            hostingProvider = HostingProvider.GROQ,
            apiKeyProvider = { "test_groq_key" },
            baseUrl = primaryServer.url("/openai/v1/").toString()
        )

        val events = adapter.streamChat(
            ProviderRequest(
                model = gptOss,
                prompt = "Say hello",
                thinkingMode = ThinkingMode.CRITICAL,
                powerStop = PowerStop.ULTIMATE_MAX_POWER
            )
        ).toList()
        val completed = events.filterIsInstance<com.example.providers.ProviderStreamEvent.Completed>().single()
        assertEquals("Hello World!", completed.result.text)
        assertEquals(10, completed.result.promptTokens)
        assertEquals(4, completed.result.completionTokens)
        assertTrue(completed.result.quotaNote.contains("Requests left: 29/30"))

        val recorded = primaryServer.takeRequest()
        val sentJson = JSONObject(recorded.body.readUtf8())
        assertEquals("xhigh", sentJson.optString("reasoning_effort"))
        assertEquals("parsed", sentJson.optString("reasoning_format"))
        // Verify messages never attach an invalid name field
        val messagesArr = sentJson.getJSONArray("messages")
        for (i in 0 until messagesArr.length()) {
            assertFalse(messagesArr.getJSONObject(i).has("name"))
        }
    }

    @Test
    fun `http 401 including mistral detail json 429 500 and timeout are classified accurately`() = runBlocking {
        val registry = ModelRegistry()
        val model = registry.getModelById("mistral_large_latest")!!
        val adapter = OpenAiCompatibleAdapter(
            hostingProvider = HostingProvider.MISTRAL_DIRECT,
            apiKeyProvider = { "bad_key" },
            baseUrl = primaryServer.url("/v1/").toString()
        )

        // HTTP 401 with Mistral top-level detail JSON
        primaryServer.enqueue(MockResponse().setResponseCode(401).setBody("""{"detail":"Invalid Mistral API key"}"""))
        val ex401 = runCatching { adapter.generateChat(ProviderRequest(model, "hi")) }.exceptionOrNull() as ProviderException
        assertEquals(401, ex401.httpCode)
        assertTrue(ex401.isAuthFailure)
        assertFalse(ex401.isTransient)
        assertTrue(ex401.message.contains("Invalid Mistral API key"))

        // HTTP 429
        primaryServer.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "45").setBody("{}"))
        val ex429 = runCatching { adapter.generateChat(ProviderRequest(model, "hi")) }.exceptionOrNull() as ProviderException
        assertEquals(429, ex429.httpCode)
        assertTrue(ex429.isRateLimit)
        assertTrue(ex429.isTransient)
        assertEquals(45L, ex429.retryAfterSeconds)

        // HTTP 500
        primaryServer.enqueue(MockResponse().setResponseCode(500).setBody("{}"))
        val ex500 = runCatching { adapter.generateChat(ProviderRequest(model, "hi")) }.exceptionOrNull() as ProviderException
        assertEquals(500, ex500.httpCode)
        assertTrue(ex500.isTransient)

        // Socket timeout
        primaryServer.enqueue(MockResponse().setHeadersDelay(600, TimeUnit.MILLISECONDS).setResponseCode(200).setBody("{}"))
        val exTimeout = runCatching {
            adapter.generateChat(ProviderRequest(model, "hi", timeoutMs = 150L))
        }.exceptionOrNull() as ProviderException
        assertEquals(504, exTimeout.httpCode)
        assertTrue(exTimeout.isTransient)
    }

    @Test
    fun `engine silently sidelines single 429 model and completes with sibling healthy model`() = runBlocking {
        // Primary (Groq) returns 429 rate limit
        primaryServer.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "20").setBody("""{"error":{"message":"Rate limit"}}"""))
        // Secondary (OpenRouter :free) returns valid streaming reply
        secondaryServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"Fallback succeeded!\"}}]}\n\ndata: [DONE]\n\n")
        )

        val registry = ModelRegistry()
        val quotaManager = QuotaManager()
        val cooldownRegistry = ModelCooldownRegistry()
        val updateManager = ModelUpdateManager(registry)

        val groqAdapter = OpenAiCompatibleAdapter(
            hostingProvider = HostingProvider.GROQ,
            apiKeyProvider = { "groq_test" },
            baseUrl = primaryServer.url("/").toString()
        )
        val openRouterAdapter = OpenAiCompatibleAdapter(
            hostingProvider = HostingProvider.OPENROUTER_FREE,
            apiKeyProvider = { "or_test" },
            baseUrl = secondaryServer.url("/").toString()
        )
        val adapters: Map<HostingProvider, AIProviderAdapter> = mapOf(
            HostingProvider.GROQ to groqAdapter,
            HostingProvider.OPENROUTER_FREE to openRouterAdapter
        )
        val providerManager = ProviderManager(adapters, registry, quotaManager, updateManager)
        providerManager.refreshConfigurationStates()

        val router = IntelligentRouter(registry, cooldownRegistry)
        val coordinator = EnsembleCoordinator(providerManager, registry, quotaManager, modelCooldownRegistry = cooldownRegistry)
        val engine = SuperMixedEngine(registry, router, coordinator, providerManager, quotaManager)

        val events = engine.processPrompt(
            prompt = "Hello",
            history = emptyList(),
            collaborationEnabled = false
        ).toList()

        assertTrue(events.any { it is PipelineEvent.SilentModelCooldown })
        assertFalse(events.any { it is PipelineEvent.AllModelsExhausted })
        val completed = events.filterIsInstance<PipelineEvent.Completed>().single()
        assertEquals("Fallback succeeded!", completed.finalAnswerMarkdown)
        assertEquals(1, quotaManager.healthSnapshots.value[HostingProvider.GROQ]?.consecutiveFailures)
        assertEquals(ModelAvailabilityStatus.FREE_API_AVAILABLE, quotaManager.healthSnapshots.value[HostingProvider.OPENROUTER_FREE]?.status)
    }

    @Test
    fun `engine emits steps file stats and runs multi-model collaboration on complex prompt`() = runBlocking {
        // Enqueue multiple 200 OKs on both mock servers for parallel MoA + judge stream
        repeat(6) {
            primaryServer.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"choices":[{"message":{"content":"```html\n<!DOCTYPE html><html><body><h1>Demo</h1></body></html>\n```"}}]}"""
                )
            )
            secondaryServer.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"choices":[{"message":{"content":"Method B: Quadratic formula confirms roots x = 3 and x = 4."}}]}"""
                )
            )
        }

        val registry = ModelRegistry()
        val quotaManager = QuotaManager()
        val providerManager = ProviderManager(
            adapters = mapOf(
                HostingProvider.GROQ to OpenAiCompatibleAdapter(
                    HostingProvider.GROQ, { "groq_key" }, primaryServer.url("/").toString()
                ),
                HostingProvider.OPENROUTER_FREE to OpenAiCompatibleAdapter(
                    HostingProvider.OPENROUTER_FREE, { "or_key" }, secondaryServer.url("/").toString()
                )
            ),
            modelRegistry = registry,
            quotaManager = quotaManager,
            modelUpdateManager = ModelUpdateManager(registry)
        )
        providerManager.refreshConfigurationStates()

        val engine = SuperMixedEngine(
            modelRegistry = registry,
            router = IntelligentRouter(registry),
            coordinator = EnsembleCoordinator(providerManager, registry, quotaManager),
            providerManager = providerManager,
            quotaManager = quotaManager
        )

        val events = engine.processPrompt(
            prompt = "Solve the equation x^2 - 7x + 12 = 0 step by step and prove both roots are valid",
            history = emptyList(),
            collaborationEnabled = true,
            workspaceFileCount = 2
        ).toList()

        assertTrue(events.any { it is PipelineEvent.StageStarted })
        assertTrue(events.any { it is PipelineEvent.StepUpdate && it.stepId == "parallel_dispatch" && it.status == StepStatus.DONE })
        assertTrue(events.any { it is PipelineEvent.WorkspaceFileStats && it.lookedThroughFiles == 2 })
        val completed = events.filterIsInstance<PipelineEvent.Completed>().single()
        assertEquals(2, completed.lookedThroughFiles)
        assertTrue(completed.traces.size >= 2)
    }

    @Test
    fun `model update manager flags newly paid models and disables them`() = runBlocking {
        primaryServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "data": [
                    {
                      "id": "nvidia/nemotron-3-ultra-550b-a55b:free",
                      "pricing": {"prompt": "0.50", "completion": "1.50"},
                      "context_length": 131072
                    },
                    {
                      "id": "recursive/flint-v1.1:free",
                      "pricing": {"prompt": "0", "completion": "0"},
                      "context_length": 131072
                    }
                  ]
                }
                """.trimIndent()
            )
        )

        val registry = ModelRegistry()
        val updateManager = ModelUpdateManager(registry)
        val adapter = OpenAiCompatibleAdapter(
            hostingProvider = HostingProvider.OPENROUTER_FREE,
            apiKeyProvider = { "or_key" },
            baseUrl = primaryServer.url("/").toString()
        )

        val report = updateManager.checkProviderCatalog(adapter)
        assertEquals(1, report.flaggedPaidModelsCount)
        assertEquals(1, report.verifiedFreeModelsCount)
        assertEquals(
            ModelAvailabilityStatus.PAID_API_ONLY,
            registry.getModelById("openrouter_nemotron_3_ultra_free")?.availabilityStatus
        )
        assertEquals(
            ModelAvailabilityStatus.FREE_API_AVAILABLE,
            registry.getModelById("openrouter_flint_v1_1_free")?.availabilityStatus
        )
    }
}
