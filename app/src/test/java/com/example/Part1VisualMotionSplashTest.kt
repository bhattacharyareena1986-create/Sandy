package com.example

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audit.ModelCapabilityManager
import com.example.benchmark.ModelPerformanceEvaluator
import com.example.data.models.ActivityEventItem
import com.example.data.models.ActivityEventKind
import com.example.data.models.ExecutionStepItem
import com.example.data.models.ProviderCallTrace
import com.example.data.models.ProviderId
import com.example.data.models.StepStatus
import com.example.data.models.TaskState
import com.example.data.models.ThinkingMode
import com.example.database.MessageEntity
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
import com.example.providers.OpenAiCompatibleAdapter
import com.example.providers.ProviderManager
import com.example.repositories.AppPreferencesRepository
import com.example.repositories.ConversationRepository
import com.example.security.KeyCipher
import com.example.security.OwnerAuthManager
import com.example.security.SecureCredentialStore
import com.example.ui.components.BrandedStartupOverlay
import com.example.ui.components.MessageBubble
import com.example.ui.components.ThinkingDrawer
import com.example.ui.components.TopIntelligenceControlBar
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.example.ui.screens.ChatScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.state.ChatViewModel
import com.example.ui.state.SettingsViewModel
import com.example.ui.theme.SuperMixedTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
class Part1VisualMotionSplashTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: SuperMixedDatabase
    private lateinit var server: MockWebServer
    private lateinit var viewModelStore: ViewModelStore
    private lateinit var testAppScope: CoroutineScope

    private class PlainCipher : KeyCipher {
        override fun encrypt(plaintext: String): String = plaintext
        override fun decrypt(ciphertext: String): String? = ciphertext
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, SuperMixedDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        server = MockWebServer().apply { start() }
        viewModelStore = ViewModelStore()
        testAppScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun tearDown() {
        testAppScope.cancel()
        viewModelStore.clear()
        runCatching { server.shutdown() }
        database.close()
    }

    @Test
    fun `branded startup overlay advances through phases and honors non blocking init and reduced motion`() {
        composeRule.mainClock.autoAdvance = false
        val initialized = mutableStateOf(false)
        var revealCount = 0

        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                BrandedStartupOverlay(
                    isAppInitialized = initialized.value,
                    onRevealComplete = { revealCount += 1 },
                    forceReducedMotion = false
                )
            }
        }

        // t = 0 ms: BRAND_ENTRY
        composeRule.onNodeWithTag("startup_splash_overlay")
            .assertIsDisplayed()
            .assertContentDescriptionContains("BRAND_ENTRY", substring = true)
        assertEquals(0, revealCount)

        // t = 4,000 ms: CIRCULAR_ROTATION
        composeRule.mainClock.advanceTimeBy(4_000L)
        composeRule.onNodeWithTag("startup_splash_overlay")
            .assertContentDescriptionContains("CIRCULAR_ROTATION", substring = true)
        assertEquals(0, revealCount)

        // t = 8,000 ms: FINAL_SETTLEMENT
        composeRule.mainClock.advanceTimeBy(4_000L)
        composeRule.onNodeWithTag("startup_splash_overlay")
            .assertContentDescriptionContains("FINAL_SETTLEMENT", substring = true)
        assertEquals(0, revealCount)

        // t = 12,000 ms: BRAND_RECOGNITION (title & creator visible, still waiting on init/hold)
        composeRule.mainClock.advanceTimeBy(4_000L)
        composeRule.onNodeWithTag("startup_splash_overlay")
            .assertContentDescriptionContains("BRAND_RECOGNITION", substring = true)
        composeRule.onNodeWithTag("startup_splash_title").assertIsDisplayed()
        composeRule.onNodeWithTag("startup_splash_creator").assertIsDisplayed()
        assertEquals(0, revealCount)

        // Complete local initialization and advance past 15,000 ms total to verify single reveal callback
        initialized.value = true
        composeRule.mainClock.advanceTimeBy(4_000L)
        composeRule.waitForIdle()
        assertEquals(1, revealCount)
    }

    @Test
    fun `branded startup overlay skip button completes reveal once app initialized`() {
        composeRule.mainClock.autoAdvance = false
        val initialized = mutableStateOf(false)
        var revealCount = 0

        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                BrandedStartupOverlay(
                    isAppInitialized = initialized.value,
                    onRevealComplete = { revealCount += 1 },
                    forceReducedMotion = false
                )
            }
        }

        // Advance past 1,500 ms so the Skip pill fades in
        composeRule.mainClock.advanceTimeBy(2_000L)
        composeRule.onNodeWithTag("startup_splash_skip_button")
            .assertIsDisplayed()
            .performClick()

        // Must wait while initialization is still false
        composeRule.mainClock.advanceTimeBy(600L)
        assertEquals(0, revealCount)

        // Once initialized, portal exit finishes cleanly once
        initialized.value = true
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()
        assertEquals(1, revealCount)
    }

    @Test
    fun `branded startup overlay reduced motion completes quickly without circular spin delay`() {
        composeRule.mainClock.autoAdvance = false
        var revealCount = 0

        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                BrandedStartupOverlay(
                    isAppInitialized = true,
                    onRevealComplete = { revealCount += 1 },
                    forceReducedMotion = true
                )
            }
        }

        composeRule.onNodeWithTag("startup_splash_overlay").assertExists()
        composeRule.mainClock.advanceTimeBy(2_000L)
        composeRule.waitForIdle()
        assertEquals(1, revealCount)
    }

    @Test
    fun `active streaming response displays verified model header status dot live timer and thinking drawer`() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBodyDelay(6_000L, TimeUnit.MILLISECONDS)
                .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"Done\"}}]}\n\ndata: [DONE]\n\n")
        )

        val registry = ModelRegistry()
        val quota = QuotaManager()
        val adapters: Map<HostingProvider, AIProviderAdapter> = mapOf(
            HostingProvider.GROQ to OpenAiCompatibleAdapter(
                HostingProvider.GROQ, { "test_key" }, server.url("/").toString()
            )
        )
        val providerManager = ProviderManager(adapters, registry, quota, ModelUpdateManager(registry))
        providerManager.refreshConfigurationStates()

        val engine = SuperMixedEngine(
            modelRegistry = registry,
            router = IntelligentRouter(registry),
            coordinator = EnsembleCoordinator(providerManager, registry, quota),
            providerManager = providerManager,
            quotaManager = quota
        )
        val viewModel = ViewModelProvider(
            viewModelStore,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return ChatViewModel(
                        engine = engine,
                        conversationRepository = ConversationRepository(database.conversationDao()),
                        preferencesRepository = AppPreferencesRepository(context),
                        providerManager = providerManager,
                        appScope = testAppScope
                    ) as T
                }
            }
        )[ChatViewModel::class.java]

        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                ChatScreen(
                    viewModel = viewModel,
                    onOpenSettings = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("prompt_input").performTextInput("Build a responsive timer widget")
        composeRule.onNodeWithTag("send_button").performClick()

        // Allow coroutine dispatching into active streaming state while MockWebServer holds the response body
        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("streaming_model_header").assertIsDisplayed()
        composeRule.onNodeWithTag("streaming_status_dot").assertIsDisplayed()
        composeRule.onNodeWithTag("streaming_elapsed_timer").assertIsDisplayed()
        composeRule.onNodeWithTag("thinking_drawer").assertIsDisplayed()
        composeRule.onNodeWithText("Thinking...", substring = true).assertExists()
    }

    @Test
    fun `completed message header status indicator rate limited label and thinking drawer work accurately`() {
        val startedAt = SystemClock.elapsedRealtime() - 4_000L
        val completedMsg = MessageEntity(
            id = "m_completed_1",
            conversationId = "c_1",
            role = "assistant",
            content = "Verified output complete.",
            timestamp = System.currentTimeMillis(),
            modelDisplayName = "GPT-OSS 120B (Groq)",
            terminalState = TaskState.COMPLETED.name,
            tracesJson = ConversationRepository.encodeTracesJson(
                listOf(
                    ProviderCallTrace(
                        stage = "SPECIALIST",
                        roleLabel = "Primary",
                        providerId = ProviderId.GROQ,
                        originCompany = "OpenAI",
                        modelId = "openai/gpt-oss-120b",
                        status = "SUCCESS",
                        latencyMs = 310L,
                        estimatedTokens = 128,
                        appliedReasoningConfig = "Standard"
                    )
                )
            ),
            stepsJson = ConversationRepository.encodeStepsJson(
                listOf(
                    ExecutionStepItem("s1", "Validate prompt constraints", StepStatus.DONE, "All checks passed"),
                    ExecutionStepItem("s2", "Synthesize verified answer", StepStatus.DONE)
                )
            ),
            activityEventsJson = ConversationRepository.encodeActivityEventsJson(
                listOf(
                    ActivityEventItem(
                        id = "ev1",
                        timestampMs = startedAt,
                        kind = ActivityEventKind.PLANNING,
                        title = "Executed Llama 3.3 70B Versatile (Meta)",
                        detail = "310ms"
                    )
                )
            )
        )

        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                androidx.compose.foundation.layout.Column {
                    TopIntelligenceControlBar(
                        selectedModelId = IntelligentRouter.SUPER_MIXED_ENGINE_ID,
                        thinkingMode = ThinkingMode.CRITICAL,
                        topRankedModels = emptyList(),
                        isUnifiedEngineAvailable = false,
                        activeFreeProviderCount = 0,
                        onSelectModel = {},
                        onSelectThinkingMode = {},
                        isGenerating = true,
                        thinkingStartedAtMs = startedAt,
                        thinkingCompletedDurationMs = 4_000L,
                        taskState = TaskState.WAITING_FOR_QUOTA_RESET
                    )
                    ThinkingDrawer(
                        isGenerating = false,
                        startedAtMs = startedAt,
                        completedDurationMs = 4_000L,
                        lookedThroughFiles = 2,
                        editedFiles = 1,
                        steps = listOf(
                            ExecutionStepItem("s1", "Analyze files", StepStatus.DONE),
                            ExecutionStepItem("s2", "Wait for reset", StepStatus.BLOCKED)
                        ),
                        taskState = TaskState.COMPLETED
                    )
                    MessageBubble(
                        message = completedMsg,
                        isLastAssistantMessage = true,
                        showRoutingBadge = false,
                        onRegenerate = {}
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Top bar rate-limited indicator stops active running wording cleanly
        composeRule.onNodeWithTag("active_running_timer_pill").assertIsDisplayed()
        composeRule.onNodeWithText("Rate Limited", substring = true).assertIsDisplayed()

        // Completed drawer displays "Thought for 0m 4s" and expandable proof
        composeRule.onNodeWithText("Thought for 0m 4s").assertIsDisplayed()
        composeRule.onNodeWithTag("message_model_header_m_completed_1").assertIsDisplayed()
        composeRule.onNodeWithText("GPT-OSS 120B (Groq)").assertIsDisplayed()
        composeRule.onNodeWithTag("message_status_dot_m_completed_1").assertIsDisplayed()

        // Proof panel expands on click cleanly
        composeRule.onNodeWithTag("proof_toggle_m_completed_1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Steps (2):", substring = true).assertIsDisplayed()
    }

    @Test
    fun `settings places strongest available verified models first and opens 9-field detail inspector without paid labels`() {
        val prefs = context.getSharedPreferences("part1_settings_test_secrets", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val credentialStore = SecureCredentialStore(prefs, PlainCipher())
        credentialStore.saveApiKey(HostingProvider.GROQ, "gsk_test_available_123456")

        val ownerAuth = OwnerAuthManager(credentialStore)
        val registry = ModelRegistry()
        val quota = QuotaManager()
        val capabilityManager = ModelCapabilityManager(registry)
        val evaluator = ModelPerformanceEvaluator(registry, capabilityManager)
        val adapters: Map<HostingProvider, AIProviderAdapter> = mapOf(
            HostingProvider.GROQ to OpenAiCompatibleAdapter(
                HostingProvider.GROQ, { "gsk_test_available_123456" }, server.url("/").toString()
            )
        )
        val providerManager = ProviderManager(adapters, registry, quota, ModelUpdateManager(registry))
        providerManager.refreshConfigurationStates()

        val settingsViewModel = SettingsViewModel(
            credentialStore = credentialStore,
            ownerAuthManager = ownerAuth,
            providerManager = providerManager,
            modelRegistry = registry,
            quotaManager = quota,
            preferencesRepository = AppPreferencesRepository(context),
            conversationRepository = ConversationRepository(database.conversationDao()),
            usageDao = database.usageDao(),
            performanceEvaluator = evaluator
        )

        val ranked = settingsViewModel.uiState.value.topRankedModels
        assertTrue(ranked.isNotEmpty())
        val firstUnavailableIdx = ranked.indexOfFirst { !it.isSelectable }
        if (firstUnavailableIdx >= 0) {
            // Every selectable available model strictly precedes unconfigured/unavailable models
            assertFalse(ranked.drop(firstUnavailableIdx).any { it.isSelectable })
        }
        val firstModel = ranked.first().model

        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                SettingsScreen(
                    viewModel = settingsViewModel,
                    onNavigateBack = {}
                )
            }
        }
        composeRule.waitForIdle()

        // Expand Advanced & Diagnostics, then switch to Power Audit & Ranking tab
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_advanced_toggle"))
        composeRule.onNodeWithTag("settings_advanced_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_tab_audit").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_list").performScrollToNode(
            hasTestTag("ranked_model_card_${firstModel.internalId}")
        )
        composeRule.onNodeWithTag("ranked_model_card_${firstModel.internalId}")
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        // Verify all 9 required metadata fields appear inside the clean Model Detail Inspector
        composeRule.onNodeWithTag("model_detail_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Model Developer").assertIsDisplayed()
        composeRule.onNodeWithText("API Host").assertIsDisplayed()
        composeRule.onNodeWithTag("model_detail_dialog").performScrollToNode(hasText("Official Model ID"))
        composeRule.onNodeWithText(firstModel.officialModelId).assertIsDisplayed()
        composeRule.onNodeWithTag("model_detail_dialog").performScrollToNode(hasText("Display Name"))
        composeRule.onNodeWithText("Display Name").assertIsDisplayed()
        composeRule.onNodeWithTag("model_detail_dialog").performScrollToNode(hasText("Connection State"))
        composeRule.onNodeWithText("Connection State").assertIsDisplayed()
        composeRule.onNodeWithTag("model_detail_dialog").performScrollToNode(hasText("Supported Capabilities"))
        composeRule.onNodeWithText("Supported Capabilities").assertIsDisplayed()
        composeRule.onNodeWithTag("model_detail_dialog").performScrollToNode(hasText("Availability"))
        composeRule.onNodeWithText("Availability").assertIsDisplayed()
        composeRule.onNodeWithTag("model_detail_dialog").performScrollToNode(hasText("Quota State"))
        composeRule.onNodeWithText("Quota State").assertIsDisplayed()
        composeRule.onNodeWithTag("model_detail_dialog").performScrollToNode(hasText("Last Verification"))
        composeRule.onNodeWithText("Last Verification").assertIsDisplayed()

        // Zero "Paid" labels in inspector or settings
        composeRule.onNodeWithText("Paid API Only", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("· Paid", substring = true).assertDoesNotExist()

        composeRule.onNodeWithTag("model_detail_close_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("model_detail_dialog").assertDoesNotExist()
    }
}
