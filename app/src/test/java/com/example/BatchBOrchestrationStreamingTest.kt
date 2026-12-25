package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.audit.ModelVerificationRunner
import com.example.data.models.MoADepth
import com.example.data.models.PipelineEvent
import com.example.data.models.PowerStop
import com.example.data.models.TargetFramework
import com.example.data.models.TaskCategory
import com.example.data.models.TaskState
import com.example.data.models.ThinkingMode
import com.example.models.ClassificationResult
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.models.RoutingPlan
import com.example.models.TaskComplexity
import com.example.orchestration.EnsembleCoordinator
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.providers.AIProviderAdapter
import com.example.providers.ConnectionTestResult
import com.example.providers.GeminiPlatformAdapter
import com.example.providers.OpenAiCompatibleAdapter
import com.example.providers.ProviderCompletionResult
import com.example.providers.ProviderException
import com.example.providers.ProviderManager
import com.example.providers.ProviderRequest
import com.example.providers.ProviderStreamEvent
import com.example.providers.RemoteModelDescriptor
import com.example.quota.DeferredModelExecutionQueue
import com.example.quota.ModelCooldownRegistry
import com.example.quota.QuotaRecoveryManager
import com.example.ui.components.ThinkingDrawer
import com.example.ui.theme.SuperMixedTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
class BatchBOrchestrationStreamingTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `openAi and gemini adapters emit live ThinkingDelta alongside TextDelta`() = runBlocking {
        val registry = ModelRegistry()
        val groqModel = registry.getModelById("groq_openai_gpt_oss_120b")!!
        val openAiAdapter = OpenAiCompatibleAdapter(
            hostingProvider = HostingProvider.GROQ,
            apiKeyProvider = { "test-key" },
            baseUrl = server.url("/").toString()
        )
        val sseBody = listOf(
            """data: {"model":"openai/gpt-oss-120b","choices":[{"delta":{"reasoning_content":"Step 1: factor x. "}}]}""",
            """data: {"model":"openai/gpt-oss-120b","choices":[{"delta":{"reasoning_content":"Step 2: solve."}}]}""",
            """data: {"model":"openai/gpt-oss-120b","choices":[{"delta":{"content":"Answer is 42."}}]}""",
            "data: [DONE]"
        ).joinToString("\n") + "\n"
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(sseBody)
        )

        val openAiEvents = openAiAdapter.streamChat(
            ProviderRequest(
                model = groqModel,
                prompt = "Solve it",
                thinkingMode = ThinkingMode.CRITICAL,
                powerStop = PowerStop.DEFAULT
            )
        ).toList()
        val oaiThinking = openAiEvents.filterIsInstance<ProviderStreamEvent.ThinkingDelta>().joinToString("") { it.delta }
        val oaiText = openAiEvents.filterIsInstance<ProviderStreamEvent.TextDelta>().joinToString("") { it.delta }
        assertEquals("Step 1: factor x. Step 2: solve.", oaiThinking)
        assertEquals("Answer is 42.", oaiText)

        val geminiAdapter = GeminiPlatformAdapter(
            apiKeyProvider = { "gem-key" },
            baseUrl = server.url("/").toString()
        )
        val gemSse = listOf(
            """data: {"candidates":[{"content":{"parts":[{"text":"Evaluating constraints...","thought":true}]}}]}""",
            """data: {"candidates":[{"content":{"parts":[{"text":"Final Gemini answer."}]}}]}"""
        ).joinToString("\n") + "\n"
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(gemSse)
        )
        val gemEvents = geminiAdapter.streamChat(
            ProviderRequest(
                model = registry.getModelById("firebase_gemma_3_27b_it")!!,
                prompt = "Analyze",
                thinkingMode = ThinkingMode.HIGH,
                powerStop = PowerStop.DEFAULT
            )
        ).toList()
        val gemThinking = gemEvents.filterIsInstance<ProviderStreamEvent.ThinkingDelta>().joinToString("") { it.delta }
        val gemText = gemEvents.filterIsInstance<ProviderStreamEvent.TextDelta>().joinToString("") { it.delta }
        assertEquals("Evaluating constraints...", gemThinking)
        assertEquals("Final Gemini answer.", gemText)
    }

    @Test
    fun `reasoning truncated triggers single reduced-effort retry and streams thinking chunks`() = runBlocking {
        val registry = ModelRegistry()
        val quotaManager = QuotaManager()
        val updateManager = ModelUpdateManager(registry)
        val cooldownRegistry = ModelCooldownRegistry()
        val model = registry.getModelById("groq_openai_gpt_oss_120b")!!

        val observedEfforts = CopyOnWriteArrayList<Pair<ThinkingMode, PowerStop>>()
        val adapter = object : AIProviderAdapter {
            override val hostingProvider = HostingProvider.GROQ
            override fun isConfigured() = true
            override suspend fun testConnection() = ConnectionTestResult(true, "OK", 5L)
            override suspend fun fetchModelCatalog(): Result<List<RemoteModelDescriptor>> = Result.success(emptyList())
            override suspend fun generateChat(request: ProviderRequest) = ProviderCompletionResult("OK", 10, 5)
            override fun streamChat(request: ProviderRequest): Flow<ProviderStreamEvent> = flow {
                observedEfforts.add(request.thinkingMode to request.powerStop)
                if (request.thinkingMode != ThinkingMode.NORMAL || request.powerStop != PowerStop.DEFAULT) {
                    emit(ProviderStreamEvent.ThinkingDelta("Internal reasoning..."))
                    throw ProviderException(
                        httpCode = 200,
                        isTransient = true,
                        message = "REASONING_TRUNCATED: Groq returned reasoning tokens without final content."
                    )
                }
                emit(ProviderStreamEvent.ThinkingDelta("Compact trace"))
                emit(ProviderStreamEvent.TextDelta("Recovered concise answer"))
                emit(
                    ProviderStreamEvent.Completed(
                        ProviderCompletionResult("Recovered concise answer", 12, 8)
                    )
                )
            }
        }

        val providerManager = ProviderManager(
            adapters = mapOf(HostingProvider.GROQ to adapter),
            modelRegistry = registry,
            quotaManager = quotaManager,
            modelUpdateManager = updateManager
        )
        val coordinator = EnsembleCoordinator(
            providerManager = providerManager,
            modelRegistry = registry,
            quotaManager = quotaManager,
            modelCooldownRegistry = cooldownRegistry
        )
        val plan = RoutingPlan(
            classification = ClassificationResult(
                category = TaskCategory.DEEP_REASONING,
                complexity = TaskComplexity.MODERATE,
                requiresVision = false,
                detectedLanguageHint = null,
                isCasualGreeting = false,
                confidenceReason = "test"
            ),
            depth = MoADepth.DEEP,
            primaryModel = model,
            collaborators = emptyList(),
            synthesizerModel = null,
            fallbackChain = emptyList(),
            ensembleMode = "SINGLE_FAST_ROUTE"
        )

        val events = coordinator.execute(
            prompt = "Derive eigenvalue formula step by step",
            history = emptyList(),
            imageBitmap = null,
            plan = plan,
            languageInstruction = null,
            thinkingMode = ThinkingMode.CRITICAL,
            powerStop = PowerStop.MAXIMUM_POWER,
            targetFramework = TargetFramework.WEB_APP_GAME,
            selectedModelId = model.internalId
        ).toList()

        assertEquals(
            listOf(
                ThinkingMode.CRITICAL to PowerStop.MAXIMUM_POWER,
                ThinkingMode.NORMAL to PowerStop.DEFAULT
            ),
            observedEfforts
        )
        val thinkingChunks = events.filterIsInstance<PipelineEvent.ThinkingChunk>().joinToString("") { it.text }
        assertTrue(thinkingChunks.contains("Compact trace"))
        val completed = events.filterIsInstance<PipelineEvent.Completed>().single()
        assertEquals("Recovered concise answer", completed.finalAnswerMarkdown)
    }

    @Test
    fun `single model 404 or payment error never blacklists healthy sibling models on same provider`() = runBlocking {
        val registry = ModelRegistry()
        val quotaManager = QuotaManager()
        val updateManager = ModelUpdateManager(registry)
        val cooldownRegistry = ModelCooldownRegistry()
        val orModels = registry.getModelsByProvider(HostingProvider.OPENROUTER_FREE)
        assertTrue(orModels.size >= 2)
        val brokenModel = orModels[0]
        val healthySibling = orModels[1]

        val adapter = object : AIProviderAdapter {
            override val hostingProvider = HostingProvider.OPENROUTER_FREE
            override fun isConfigured() = true
            override suspend fun testConnection() = ConnectionTestResult(true, "OK", 5L)
            override suspend fun fetchModelCatalog(): Result<List<RemoteModelDescriptor>> = Result.success(emptyList())
            override suspend fun generateChat(request: ProviderRequest) = ProviderCompletionResult("OK", 5, 2)
            override fun streamChat(request: ProviderRequest): Flow<ProviderStreamEvent> = flow {
                if (request.model.internalId == brokenModel.internalId) {
                    throw ProviderException(httpCode = 404, isTransient = false, message = "Model retired 404")
                }
                emit(ProviderStreamEvent.TextDelta("Healthy sibling response"))
                emit(ProviderStreamEvent.Completed(ProviderCompletionResult("Healthy sibling response", 10, 6)))
            }
        }
        val providerManager = ProviderManager(
            adapters = mapOf(HostingProvider.OPENROUTER_FREE to adapter),
            modelRegistry = registry,
            quotaManager = quotaManager,
            modelUpdateManager = updateManager
        )
        providerManager.refreshConfigurationStates()
        val coordinator = EnsembleCoordinator(
            providerManager = providerManager,
            modelRegistry = registry,
            quotaManager = quotaManager,
            modelCooldownRegistry = cooldownRegistry
        )
        val plan = RoutingPlan(
            classification = ClassificationResult(
                category = TaskCategory.GENERAL_CHAT,
                complexity = TaskComplexity.SIMPLE,
                requiresVision = false,
                detectedLanguageHint = null,
                isCasualGreeting = true,
                confidenceReason = "test"
            ),
            depth = MoADepth.FAST,
            primaryModel = brokenModel,
            collaborators = emptyList(),
            synthesizerModel = null,
            fallbackChain = listOf(healthySibling),
            ensembleMode = "SINGLE_FAST_ROUTE"
        )

        val events = coordinator.execute(
            prompt = "hi",
            history = emptyList(),
            imageBitmap = null,
            plan = plan,
            languageInstruction = null,
            thinkingMode = ThinkingMode.NORMAL,
            powerStop = PowerStop.DEFAULT,
            targetFramework = TargetFramework.WEB_APP_GAME,
            selectedModelId = "super_mixed"
        ).toList()

        val completed = events.filterIsInstance<PipelineEvent.Completed>().single()
        assertEquals("Healthy sibling response", completed.finalAnswerMarkdown)
        assertEquals(
            ModelAvailabilityStatus.TEMPORARILY_UNAVAILABLE,
            registry.getModelById(brokenModel.internalId)?.availabilityStatus
        )
        assertEquals(
            ModelAvailabilityStatus.FREE_API_AVAILABLE,
            registry.getModelById(healthySibling.internalId)?.availabilityStatus
        )
    }

    @Test
    fun `verification runner enforces per-provider request pacing delay across same provider`() = runBlocking {
        val registry = ModelRegistry()
        val quotaManager = QuotaManager()
        val updateManager = ModelUpdateManager(registry)
        val callTimestamps = CopyOnWriteArrayList<Long>()
        val orModels = registry.getModelsByProvider(HostingProvider.OPENROUTER_FREE).take(2)
        assertEquals(2, orModels.size)

        val adapter = object : AIProviderAdapter {
            override val hostingProvider = HostingProvider.OPENROUTER_FREE
            override fun isConfigured() = true
            override suspend fun testConnection() = ConnectionTestResult(true, "OK", 1L)
            override suspend fun fetchModelCatalog(): Result<List<RemoteModelDescriptor>> = Result.success(emptyList())
            override fun streamChat(request: ProviderRequest) = flow<ProviderStreamEvent> {}
            override suspend fun generateChat(request: ProviderRequest): ProviderCompletionResult {
                callTimestamps.add(System.currentTimeMillis())
                return ProviderCompletionResult("OK", 4, 2)
            }
        }
        val providerManager = ProviderManager(
            adapters = mapOf(HostingProvider.OPENROUTER_FREE to adapter),
            modelRegistry = registry,
            quotaManager = quotaManager,
            modelUpdateManager = updateManager
        )
        val runner = ModelVerificationRunner(
            modelRegistry = registry,
            providerManager = providerManager,
            prefs = null,
            maxConcurrency = 3,
            perModelTimeoutMs = 5_000L,
            perProviderDelayMs = 120L
        )
        runner.verifySingleModel(orModels[0])
        runner.verifySingleModel(orModels[1])

        assertEquals(2, callTimestamps.size)
        val gapMs = callTimestamps[1] - callTimestamps[0]
        assertTrue("Expected pacing gap >= 100ms, was ${gapMs}ms", gapMs >= 100L)
    }

    @Test
    fun `thinking drawer renders collapsible thinking process content cleanly`() {
        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                ThinkingDrawer(
                    isGenerating = true,
                    startedAtMs = 1_000L,
                    completedDurationMs = null,
                    lookedThroughFiles = 1,
                    editedFiles = 0,
                    steps = emptyList(),
                    taskState = TaskState.STREAMING,
                    conversationKey = "conv_1",
                    streamingThinkingText = "Analyzing problem constraints step by step."
                )
            }
        }

        composeRule.onNodeWithTag("thinking_process_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("thinking_process_content").assertIsDisplayed()
        composeRule.onNodeWithText("Analyzing problem constraints step by step.").assertIsDisplayed()

        composeRule.onNodeWithTag("thinking_process_toggle").performClick()
        composeRule.onNodeWithTag("thinking_process_content").assertDoesNotExist()
    }
}
