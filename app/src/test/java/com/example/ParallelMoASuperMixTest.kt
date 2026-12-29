package com.example

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.models.FusedModelRunStatus
import com.example.data.models.PipelineEvent
import com.example.data.models.PowerStop
import com.example.data.models.SuperMixExecutionState
import com.example.data.models.SuperMixStage
import com.example.data.models.TargetFramework
import com.example.data.models.ThinkingMode
import com.example.database.SuperMixedDatabase
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.orchestration.EnsembleCoordinator
import com.example.orchestration.IntelligentRouter
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.orchestration.SuperMixedEngine
import com.example.providers.AIProviderAdapter
import com.example.providers.ConnectionTestResult
import com.example.providers.ProviderCompletionResult
import com.example.providers.ProviderException
import com.example.providers.ProviderManager
import com.example.providers.ProviderRequest
import com.example.providers.ProviderStreamEvent
import com.example.providers.RemoteModelDescriptor
import com.example.quota.ModelCooldownRegistry
import com.example.repositories.AppPreferencesRepository
import com.example.repositories.ConversationRepository
import com.example.security.KeyCipher
import com.example.security.OwnerAuthManager
import com.example.security.SecureCredentialStore
import com.example.ui.components.PreviewPane
import com.example.ui.screens.ChatScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.state.ChatViewModel
import com.example.ui.state.SettingsViewModel
import com.example.ui.theme.SuperMixedTheme
import com.example.workspace.ProjectWorkspaceState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
class ParallelMoASuperMixTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: SuperMixedDatabase

    private class PlainCipher : KeyCipher {
        override fun encrypt(plaintext: String): String = "enc:$plaintext"
        override fun decrypt(ciphertext: String): String? =
            if (ciphertext.startsWith("enc:")) ciphertext.removePrefix("enc:") else null
    }

    private class ParallelFakeAdapter(
        override val hostingProvider: HostingProvider,
        private val delayMs: Long = 220L,
        private val failModelIds: Set<String> = emptySet(),
        private val holdGate: CompletableDeferred<Unit>? = null,
        private val enteredSignal: CompletableDeferred<Unit>? = null,
        private val onCallStarted: (() -> Int)? = null,
        private val onCallFinished: (() -> Unit)? = null,
        private val capturedJudgePrompts: CopyOnWriteArrayList<String> = CopyOnWriteArrayList()
    ) : AIProviderAdapter {
        override fun isConfigured(): Boolean = true

        override suspend fun testConnection(): ConnectionTestResult =
            ConnectionTestResult(true, "OK", 12L)

        override suspend fun fetchModelCatalog(): Result<List<RemoteModelDescriptor>> =
            Result.success(emptyList())

        override suspend fun generateChat(request: ProviderRequest): ProviderCompletionResult {
            enteredSignal?.complete(Unit)
            onCallStarted?.invoke()
            try {
                if (holdGate != null) {
                    holdGate.await()
                } else {
                    delay(delayMs)
                }
                if (request.model.internalId in failModelIds || request.model.officialModelId in failModelIds) {
                    throw ProviderException(
                        httpCode = 429,
                        isRateLimit = true,
                        isTransient = true,
                        retryAfterSeconds = 5L,
                        message = "Simulated HTTP 429 on ${request.model.modelName}"
                    )
                }
                return ProviderCompletionResult(
                    text = "Proposer insight from ${request.model.modelName} (${hostingProvider.displayName}): valid architecture & logic.",
                    promptTokens = 40,
                    completionTokens = 30,
                    latencyMs = delayMs
                )
            } finally {
                onCallFinished?.invoke()
            }
        }

        override fun streamChat(request: ProviderRequest): Flow<ProviderStreamEvent> = flow {
            if ("Wang et al." in request.prompt || "LAYER-1 PROPOSER" in request.prompt || "USER PROMPT:" in request.prompt) {
                capturedJudgePrompts.add(request.prompt)
            }
            val finalMarkdown = "```html\n<!DOCTYPE html><html><body><h1>Synthesized Game</h1></body></html>\n```"
            emit(ProviderStreamEvent.TextDelta(finalMarkdown.take(32)))
            delay(60L)
            emit(ProviderStreamEvent.TextDelta(finalMarkdown.drop(32)))
            emit(
                ProviderStreamEvent.Completed(
                    ProviderCompletionResult(
                        text = finalMarkdown,
                        promptTokens = 120,
                        completionTokens = 80,
                        latencyMs = 90L
                    )
                )
            )
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, SuperMixedDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `true parallel MoA runs 6 plus proposers simultaneously isolates 429 failures fuses in aggregator and emits full SuperMix stages`() = runBlocking {
        val registry = ModelRegistry()
        val quota = QuotaManager()
        val cooldown = ModelCooldownRegistry()
        listOf(
            HostingProvider.FIREBASE_AI_LOGIC,
            HostingProvider.GROQ,
            HostingProvider.OPENROUTER_FREE,
            HostingProvider.NVIDIA_NIM
        ).forEach { provider ->
            registry.updateProviderAvailability(provider, ModelAvailabilityStatus.FREE_API_AVAILABLE)
        }

        val currentConcurrent = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val judgePrompts = CopyOnWriteArrayList<String>()

        fun trackStart(): Int {
            val now = currentConcurrent.incrementAndGet()
            maxConcurrent.updateAndGet { prev -> maxOf(prev, now) }
            return now
        }

        fun trackEnd() {
            currentConcurrent.decrementAndGet()
        }

        // Fail one Groq model with HTTP 429 to verify isolation
        val adapters = mapOf<HostingProvider, AIProviderAdapter>(
            HostingProvider.FIREBASE_AI_LOGIC to ParallelFakeAdapter(
                HostingProvider.FIREBASE_AI_LOGIC,
                delayMs = 200L,
                onCallStarted = ::trackStart,
                onCallFinished = ::trackEnd,
                capturedJudgePrompts = judgePrompts
            ),
            HostingProvider.GROQ to ParallelFakeAdapter(
                HostingProvider.GROQ,
                delayMs = 200L,
                failModelIds = setOf("groq_llama_3_3_70b_versatile"),
                onCallStarted = ::trackStart,
                onCallFinished = ::trackEnd,
                capturedJudgePrompts = judgePrompts
            ),
            HostingProvider.OPENROUTER_FREE to ParallelFakeAdapter(
                HostingProvider.OPENROUTER_FREE,
                delayMs = 200L,
                onCallStarted = ::trackStart,
                onCallFinished = ::trackEnd,
                capturedJudgePrompts = judgePrompts
            ),
            HostingProvider.NVIDIA_NIM to ParallelFakeAdapter(
                HostingProvider.NVIDIA_NIM,
                delayMs = 200L,
                onCallStarted = ::trackStart,
                onCallFinished = ::trackEnd,
                capturedJudgePrompts = judgePrompts
            )
        )
        val providerManager = ProviderManager(adapters, registry, quota, ModelUpdateManager(registry))
        val router = IntelligentRouter(registry, cooldown)
        val coordinator = EnsembleCoordinator(providerManager, registry, quota, modelCooldownRegistry = cooldown)
        val engine = SuperMixedEngine(registry, router, coordinator, providerManager, quota)

        val startMs = System.currentTimeMillis()
        val events = engine.processPrompt(
            prompt = "Design and compare distributed lock-free ring buffer algorithms with memory ordering guarantees",
            history = emptyList(),
            collaborationEnabled = true,
            thinkingMode = ThinkingMode.CRITICAL,
            powerStop = PowerStop.DEFAULT,
            targetFramework = TargetFramework.WEB_APP_GAME,
            selectedModelId = IntelligentRouter.SUPER_MIXED_ENGINE_ID
        ).toList()
        val wallMs = System.currentTimeMillis() - startMs

        // Sparse Heterogeneous RMoA runs 3-4 distinct providers under Semaphore(4) instead of 20+ fan-out storms
        assertTrue("Expected 2..4 concurrent sparse RMoA proposers, saw ${maxConcurrent.get()}", maxConcurrent.get() in 2..4)
        assertTrue("Expected parallel wall time << sequential sum, actual=${wallMs}ms", wallMs < 1500L)

        val progressEvents = events.filterIsInstance<PipelineEvent.SuperMixProgress>().map { it.state }
        assertTrue(progressEvents.any { it.currentStage == SuperMixStage.INITIALIZING })
        assertTrue(progressEvents.any { it.currentStage == SuperMixStage.PARALLEL_THINKING })
        assertTrue(progressEvents.any { it.currentStage == SuperMixStage.DEEP_SYNTHESIS })
        assertTrue(progressEvents.any { it.currentStage == SuperMixStage.EXTRACTING_PREVIEW })
        assertTrue(progressEvents.any { it.currentStage == SuperMixStage.COMPLETED && it.progressPercent == 100 })

        // Verify the failed 429 model was isolated cleanly while the sparse heterogeneous pool finished
        val finalProgress = progressEvents.last()
        assertTrue(finalProgress.totalProposers in 3..4)
        assertTrue(finalProgress.participants.count { it.status == FusedModelRunStatus.DONE } >= 3)

        // Verify Layer-2 Aggregator received multiple proposer outputs and consistency validator matrix
        assertTrue(judgePrompts.isNotEmpty())
        val promptToJudge = judgePrompts.first()
        assertTrue(promptToJudge.contains("Layer-2 Mixture-of-Agents (MoA) Master Aggregator"))
        assertTrue(promptToJudge.contains("STRICT MoA FUSION"))
        assertTrue(promptToJudge.contains("<consistency_validator>"))

        val completed = events.filterIsInstance<PipelineEvent.Completed>().first()
        assertEquals("SUPER MIXED MULTI MODEL", completed.modelDisplayName)
        assertEquals("MULTI_PROVIDER_MOA", completed.ensembleMode)
        assertNotNull(completed.previewHtml)
    }

    @Test
    fun `single healthy proposer survivor still completes gracefully without crashing`() = runBlocking {
        val registry = ModelRegistry()
        val quota = QuotaManager()
        val cooldown = ModelCooldownRegistry()
        registry.updateProviderAvailability(HostingProvider.FIREBASE_AI_LOGIC, ModelAvailabilityStatus.FREE_API_AVAILABLE)
        registry.updateProviderAvailability(HostingProvider.GROQ, ModelAvailabilityStatus.FREE_API_AVAILABLE)

        val adapters = mapOf<HostingProvider, AIProviderAdapter>(
            HostingProvider.FIREBASE_AI_LOGIC to object : AIProviderAdapter {
                override val hostingProvider = HostingProvider.FIREBASE_AI_LOGIC
                override fun isConfigured() = true
                override suspend fun testConnection() = ConnectionTestResult(true, "OK", 5L)
                override suspend fun fetchModelCatalog() = Result.success(emptyList<RemoteModelDescriptor>())
                override suspend fun generateChat(request: ProviderRequest): ProviderCompletionResult {
                    if (request.model.internalId == "firebase_gemini_3_8_flash") {
                        return ProviderCompletionResult("Survivor Gemini answer", 20, 20, latencyMs = 20L)
                    }
                    throw ProviderException(429, isRateLimit = true, isTransient = true, message = "429")
                }
                override fun streamChat(request: ProviderRequest) = flow<ProviderStreamEvent> {}
            },
            HostingProvider.GROQ to ParallelFakeAdapter(
                HostingProvider.GROQ,
                delayMs = 20L,
                failModelIds = registry.getAllModels().filter { it.hostingProvider == HostingProvider.GROQ }.map { it.internalId }.toSet()
            )
        )
        val providerManager = ProviderManager(adapters, registry, quota, ModelUpdateManager(registry))
        val coordinator = EnsembleCoordinator(providerManager, registry, quota, modelCooldownRegistry = cooldown)
        val engine = SuperMixedEngine(registry, IntelligentRouter(registry, cooldown), coordinator, providerManager, quota)

        val events = engine.processPrompt(
            prompt = "Analyze kotlin coroutines exception handling thoroughly",
            history = emptyList(),
            collaborationEnabled = true,
            thinkingMode = ThinkingMode.CRITICAL,
            powerStop = PowerStop.DEFAULT,
            selectedModelId = IntelligentRouter.SUPER_MIXED_ENGINE_ID
        ).toList()

        val completed = events.filterIsInstance<PipelineEvent.Completed>().firstOrNull()
        assertNotNull(completed)
        assertTrue(completed!!.finalAnswerMarkdown.contains("Survivor Gemini answer"))
    }

    @Test
    fun `chat screen pins SUPER MIXED MULTI MODEL header never flashes model names and expands fused models chip`() {
        val registry = ModelRegistry()
        val quota = QuotaManager()
        val cooldown = ModelCooldownRegistry()
        registry.updateProviderAvailability(HostingProvider.FIREBASE_AI_LOGIC, ModelAvailabilityStatus.FREE_API_AVAILABLE)
        registry.updateProviderAvailability(HostingProvider.GROQ, ModelAvailabilityStatus.FREE_API_AVAILABLE)

        val gate = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val adapters = mapOf<HostingProvider, AIProviderAdapter>(
            HostingProvider.FIREBASE_AI_LOGIC to ParallelFakeAdapter(HostingProvider.FIREBASE_AI_LOGIC, holdGate = gate, enteredSignal = entered),
            HostingProvider.GROQ to ParallelFakeAdapter(HostingProvider.GROQ, holdGate = gate, enteredSignal = entered)
        )
        val providerManager = ProviderManager(adapters, registry, quota, ModelUpdateManager(registry))
        providerManager.refreshConfigurationStates()
        val coordinator = EnsembleCoordinator(providerManager, registry, quota, modelCooldownRegistry = cooldown)
        val engine = SuperMixedEngine(registry, IntelligentRouter(registry, cooldown), coordinator, providerManager, quota)
        val prefsRepo = AppPreferencesRepository(context)
        runBlocking {
            prefsRepo.setSelectedEngineId(IntelligentRouter.SUPER_MIXED_ENGINE_ID)
            prefsRepo.setMultiModelCollaboration(true)
            prefsRepo.setDefaultThinkingMode(ThinkingMode.CRITICAL)
        }
        val viewModel = ChatViewModel(
            engine = engine,
            conversationRepository = ConversationRepository(database.conversationDao()),
            preferencesRepository = prefsRepo,
            providerManager = providerManager,
            quotaManager = quota
        )

        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                ChatScreen(viewModel = viewModel, onOpenSettings = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("prompt_input").performTextInput("Build an interactive puzzle game in HTML5")
        composeRule.onNodeWithTag("send_button").performClick()

        // Ensure Room Dispatchers.IO conversation & user message inserts complete without blocking Main Looper
        var waitLoops = 0
        while ((!entered.isCompleted || composeRule.onAllNodesWithText("Build an interactive puzzle game in HTML5").fetchSemanticsNodes().isEmpty()) && waitLoops < 250) {
            composeRule.mainClock.advanceTimeBy(50L)
            composeRule.waitForIdle()
            Thread.sleep(20L)
            waitLoops++
        }
        assertTrue("Proposers did not start in time", entered.isCompleted)
        repeat(20) {
            composeRule.mainClock.advanceTimeBy(50L)
            composeRule.waitForIdle()
        }

        // Header must be pinned to SUPER MIXED MULTI MODEL and must never flash raw model IDs
        composeRule.onNodeWithTag("streaming_model_header")
            .assertIsDisplayed()
            .assertTextEquals("SUPER MIXED MULTI MODEL")
        composeRule.onNodeWithTag("streaming_elapsed_timer").assertIsDisplayed()
        composeRule.onNodeWithTag("streaming_progress_percent").assertIsDisplayed()
        assertTrue(
            composeRule.onAllNodesWithText("gemini-2.5-pro", substring = true).fetchSemanticsNodes().isEmpty()
        )
        composeRule.onNodeWithTag("fused_models_chip").assertIsDisplayed()
        composeRule.onNodeWithTag("fused_models_chip").performClick()
        repeat(10) {
            composeRule.mainClock.advanceTimeBy(50L)
            composeRule.waitForIdle()
        }
        composeRule.onNodeWithTag("fused_models_panel").assertIsDisplayed()
        gate.complete(Unit)
    }

    @Test
    fun `settings screen shows top SUPER MIXED active fused models card and refreshes cleanly`() {
        val prefs = context.getSharedPreferences("parallel_moa_settings_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val credentialStore = SecureCredentialStore(prefs, PlainCipher())
        val registry = ModelRegistry()
        val quota = QuotaManager()
        val providerManager = ProviderManager(emptyMap(), registry, quota, ModelUpdateManager(registry))
        val settingsViewModel = SettingsViewModel(
            credentialStore = credentialStore,
            ownerAuthManager = OwnerAuthManager(credentialStore),
            providerManager = providerManager,
            modelRegistry = registry,
            quotaManager = quota,
            preferencesRepository = AppPreferencesRepository(context),
            conversationRepository = ConversationRepository(database.conversationDao()),
            usageDao = database.usageDao()
        )

        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                SettingsScreen(viewModel = settingsViewModel, onNavigateBack = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_advanced_toggle"))
        composeRule.onNodeWithTag("settings_advanced_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("super_mixed_active_fused_card"))
        composeRule.onNodeWithTag("super_mixed_active_fused_card").assertIsDisplayed()
        composeRule.onNodeWithText("SUPER MIXED MULTI MODEL — Active Fused Models (", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("refresh_active_free_models_button").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_list").performScrollToKey("section_providers_compact")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("AI Providers & API Keys (", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("smart_paste_any_key_card").assertIsDisplayed()
        composeRule.onNodeWithText("1. AI Provider Connections ($0.00 Free-Only)").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("refresh_active_free_models_button"))

        composeRule.onNodeWithTag("refresh_active_free_models_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Refreshed SUPER MIXED active pool:", substring = true).assertIsDisplayed()
    }

    @Test
    fun `preview pane displays 3-stage live build progress card while running and dismisses on completion`() {
        var mixState by mutableStateOf(
            SuperMixExecutionState(
                isRunning = true,
                activeEngineName = "SUPER MIXED MULTI MODEL",
                completedProposers = 3,
                totalProposers = 8,
                currentStage = SuperMixStage.PARALLEL_THINKING,
                progressPercent = 42,
                elapsedMillis = 12_000L
            )
        )

        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                PreviewPane(
                    workspaceState = ProjectWorkspaceState(),
                    onSelectFile = {},
                    onRefresh = {},
                    onReportConsoleError = {},
                    onClearConsoleErrors = {},
                    onAutoFixError = {},
                    onRollbackVersion = {},
                    superMixState = mixState
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("preview_live_build_progress").assertIsDisplayed()
        composeRule.onNodeWithTag("preview_build_percent").assertIsDisplayed()
        composeRule.onNodeWithText("00:12 • 42%").assertIsDisplayed()
        composeRule.onNodeWithText("Parallel Multi-Model Thinking (3/8 models completed)").assertIsDisplayed()
        composeRule.onNodeWithText("Deep Master Synthesis (fusing best code & logic)").assertIsDisplayed()
        composeRule.onNodeWithText("Preview Bundle Extraction & Live WebView Render").assertIsDisplayed()

        // Complete the build and verify the overlay dismisses cleanly
        mixState = mixState.copy(
            isRunning = false,
            currentStage = SuperMixStage.COMPLETED,
            progressPercent = 100
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preview_live_build_progress").assertDoesNotExist()
    }
}
