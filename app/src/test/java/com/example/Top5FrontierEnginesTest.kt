package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.models.PipelineEvent
import com.example.data.models.PowerStop
import com.example.data.models.TargetFramework
import com.example.data.models.ThinkingMode
import com.example.database.SuperMixedDatabase
import com.example.fusion.AdaptiveAnthropicRequestPayload
import com.example.fusion.ApiKeyVaultRouter
import com.example.fusion.Astra63Blueprints
import com.example.fusion.Astra63Engine
import com.example.fusion.AstraRequestPayload
import com.example.fusion.Carbon4Blueprints
import com.example.fusion.EngineControlOverrides
import com.example.fusion.EngineTierMode
import com.example.fusion.FrontierEngineCatalog
import com.example.fusion.FrontierEngineId
import com.example.fusion.MultiEngineGuard
import com.example.fusion.Neon4Engine
import com.example.fusion.NeonRequestPayload
import com.example.fusion.Opus55Engine
import com.example.fusion.OpusRequestPayload
import com.example.fusion.ThinkingBlockEntry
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
import com.example.quota.ModelCooldownRegistry
import com.example.repositories.AppPreferencesRepository
import com.example.repositories.ConversationRepository
import com.example.security.KeyCipher
import com.example.security.OwnerAuthManager
import com.example.security.SecureCredentialStore
import com.example.ui.screens.ChatScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.state.ChatViewModel
import com.example.ui.state.SettingsViewModel
import com.example.ui.theme.SuperMixedTheme
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
class Top5FrontierEnginesTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: SuperMixedDatabase
    private lateinit var server: MockWebServer

    private class PlainCipher : KeyCipher {
        override fun encrypt(plaintext: String): String = "enc:$plaintext"
        override fun decrypt(ciphertext: String): String? =
            if (ciphertext.startsWith("enc:")) ciphertext.removePrefix("enc:") else null
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, SuperMixedDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        database.close()
        server.shutdown()
    }

    @Test
    fun `top frontier ranking order and model dropdown cleanliness`() {
        val topFrontier = FrontierEngineCatalog.topFrontierEngines
        assertEquals(5, topFrontier.size)
        assertEquals(
            listOf(
                FrontierEngineId.CARBON_4,
                FrontierEngineId.NEON_4,
                FrontierEngineId.ASTRA_6_3,
                FrontierEngineId.OPUS_5_5,
                FrontierEngineId.FABLE_5_2
            ),
            topFrontier.map { it.id }
        )
        assertEquals(listOf(1, 2, 3, 4, 5), topFrontier.map { it.rank })
        assertTrue(topFrontier.first().isDefault)
        assertEquals("gemini-4-carbon", topFrontier[0].canonicalModelId)
        assertEquals("gemini-4-neon", topFrontier[1].canonicalModelId)
        assertEquals("gpt-6.3-astra", topFrontier[2].canonicalModelId)
        assertEquals("claude-opus-5-5", topFrontier[3].canonicalModelId)
        assertEquals("fable-5.2-owner", topFrontier[4].canonicalModelId)

        val registry = ModelRegistry()
        val quota = QuotaManager()
        val providerManager = ProviderManager(emptyMap(), registry, quota, ModelUpdateManager(registry))
        val router = IntelligentRouter(registry)
        val engine = SuperMixedEngine(
            modelRegistry = registry,
            router = router,
            coordinator = EnsembleCoordinator(providerManager, registry, quota),
            providerManager = providerManager,
            quotaManager = quota
        )
        val viewModel = ChatViewModel(
            engine = engine,
            conversationRepository = ConversationRepository(database.conversationDao()),
            preferencesRepository = AppPreferencesRepository(context),
            providerManager = providerManager
        )

        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                ChatScreen(viewModel = viewModel, onOpenSettings = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("model_selector_pill").performClick()
        composeRule.waitForIdle()

        // All 6 MADE BY THE OWNER models (including Fable 5.2) remain visible & usable in $0.00 Free Pool mode
        composeRule.onNodeWithTag("owner_section_header").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_carbon_4_compound").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_neon_4_compound").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_astra_6_3_compound").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_opus_5_5_compound").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_fable_5_2_compound").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("model_option_super_mixed").performScrollTo().assertIsDisplayed()
        composeRule.onNode(
            hasText("SUPER MIXED MULTI MODEL") and hasAnyAncestor(hasTestTag("model_option_super_mixed")),
            useUnmergedTree = true
        ).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("carbon_fusion_status_badge", useUnmergedTree = true).performScrollTo().assertIsDisplayed()

        // Strictly zero paid clutter tags
        composeRule.onNodeWithText("Paid API Only", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("· Paid", substring = true).assertDoesNotExist()

        // When a commercial/frontier API is authorized via Keystore, ApiKeyVaultRouter surfaces live access
        val astraSecrets = context.getSharedPreferences("top5_authorized_astra_secrets", Context.MODE_PRIVATE)
        astraSecrets.edit().clear().commit()
        val credStore = SecureCredentialStore(astraSecrets, PlainCipher()).apply {
            saveApiKey(HostingProvider.OPENAI_DIRECT, "sk-authorized-astra-test")
        }
        val authorizedEngine = SuperMixedEngine(
            modelRegistry = registry,
            router = router,
            coordinator = EnsembleCoordinator(providerManager, registry, quota),
            providerManager = providerManager,
            quotaManager = quota,
            apiKeyVaultRouter = ApiKeyVaultRouter(registry, credStore, quota)
        )
        val authorizedVm = ChatViewModel(
            engine = authorizedEngine,
            conversationRepository = ConversationRepository(database.conversationDao()),
            preferencesRepository = AppPreferencesRepository(context),
            providerManager = providerManager,
            credentialStore = credStore
        )
        assertTrue(authorizedVm.uiState.value.engineRuntimeStatus.engines.astra63LiveApi)
    }

    @Test
    fun `authorized frontier engine renders in model selector dropdown when configured`() {
        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                com.example.ui.components.TopIntelligenceControlBar(
                    selectedModelId = FrontierEngineId.SUPER_MIXED,
                    thinkingMode = ThinkingMode.NORMAL,
                    topRankedModels = emptyList(),
                    isUnifiedEngineAvailable = true,
                    activeFreeProviderCount = 1,
                    onSelectModel = {},
                    onSelectThinkingMode = {},
                    engineRuntimeStatus = com.example.fusion.EngineRuntimeStatus(
                        engines = com.example.fusion.EngineLiveApiFlags(astra63LiveApi = true)
                    )
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("model_selector_pill").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("model_option_astra_6_3_compound").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("#3 GPT-6.3 Astra").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_carbon_4_compound").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_fable_5_2_compound").performScrollTo().assertIsDisplayed()
        composeRule.onNode(
            hasText("HYBRID") and hasAnyAncestor(hasTestTag("model_option_astra_6_3_compound")),
            useUnmergedTree = true
        ).performScrollTo().assertIsDisplayed()
        composeRule.onNode(
            hasText("FREE POOL ACTIVE") and hasAnyAncestor(hasTestTag("model_option_carbon_4_compound")),
            useUnmergedTree = true
        ).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `astra payload sanitizer blocks pro ultrafast and omits reasoning effort when persistent mode active`() {
        val unsafeStandard = AstraRequestPayload(
            input = "Design an adaptive physics loop",
            reasoningEffort = "xhigh",
            reasoningMode = "pro",
            serviceTier = "ultrafast",
            persistentMode = false
        )
        val safeStandard = MultiEngineGuard.sanitizeAstraPayload(unsafeStandard)
        assertNull(safeStandard.reasoningMode)
        assertEquals("fast", safeStandard.serviceTier)
        assertEquals("xhigh", safeStandard.reasoningEffort)
        assertFalse(safeStandard.background)

        val unsafePersistent = AstraRequestPayload(
            input = "Refactor full multi-module Gradle build",
            reasoningEffort = "high",
            reasoningMode = "pro",
            serviceTier = "ultrafast",
            persistentMode = true
        )
        val safePersistent = MultiEngineGuard.sanitizeAstraPayload(unsafePersistent)
        assertNull(safePersistent.reasoningEffort)
        assertNull(safePersistent.reasoningMode)
        assertEquals("fast", safePersistent.serviceTier)
        assertTrue(safePersistent.background)
        assertEquals("24h", safePersistent.experimentalPersistentDeadline)
        assertTrue(safePersistent.includeClockTool)

        val json = Astra63Engine.toResponsesApiJson(unsafePersistent)
        assertEquals("gpt-6.3-astra", json.getString("model"))
        assertEquals("fast", json.getString("service_tier"))
        assertTrue(json.getBoolean("background"))
        val reasoningObj = json.getJSONObject("reasoning")
        assertFalse(reasoningObj.has("effort"))
        assertFalse(reasoningObj.has("mode"))
        assertEquals("24h", reasoningObj.getJSONObject("experimental").getJSONObject("persistent").getString("deadline"))
        assertEquals("clock", json.getJSONArray("tools").getJSONObject(0).getString("type"))
    }

    @Test
    fun `neon payload sanitizer upgrades minimal level omits sampling and cache fields and preserves continuation`() {
        val unsafeNeon = NeonRequestPayload(
            input = "Analyze 500k token codebase",
            thinkingLevel = "minimal",
            temperature = 0.7,
            topP = 0.95,
            topK = 40,
            cachedContent = "cachedContents/explicit_forbidden",
            previousInteractionId = "int_prev_987",
            thoughtSignatures = listOf("sig_a", "sig_b", "sig_a"),
            expectedOutputTokens = 70_000,
            timeoutMs = 30_000L
        )
        val safeNeon = MultiEngineGuard.sanitizeNeonPayload(unsafeNeon)
        assertEquals("medium", safeNeon.thinkingLevel)
        assertNull(safeNeon.temperature)
        assertNull(safeNeon.topP)
        assertNull(safeNeon.topK)
        assertNull(safeNeon.cachedContent)
        assertEquals("int_prev_987", safeNeon.previousInteractionId)
        assertEquals(listOf("sig_a", "sig_b"), safeNeon.thoughtSignatures)
        assertTrue(safeNeon.background)
        assertTrue(safeNeon.timeoutMs >= Neon4Engine.MIN_CLIENT_TIMEOUT_MS)

        val json = Neon4Engine.toInteractionsApiJson(unsafeNeon)
        assertEquals("gemini-4-neon", json.getString("model"))
        assertEquals("medium", json.getJSONObject("generation_config").getString("thinking_level"))
        assertFalse(json.has("temperature"))
        assertFalse(json.has("top_p"))
        assertFalse(json.has("top_k"))
        assertFalse(json.has("cachedContent"))
        assertEquals("int_prev_987", json.getString("previous_interaction_id"))
        assertTrue(json.getBoolean("background"))
        assertEquals(2, json.getJSONArray("thought_signatures").length())
    }

    @Test
    fun `opus 55 payload sanitizer enforces adaptive thinking auto tool choice strips foreign blocks and adaptive guard omits sampling`() {
        val unsafeOpus = OpusRequestPayload(
            prompt = "Refactor orchestration pipeline",
            effort = "max",
            thinkingType = "disabled",
            toolChoiceType = "any",
            maxTokens = 4_096,
            carriedThinkingBlocks = listOf(
                ThinkingBlockEntry("gemini-4-neon", "sig_foreign", "foreign thought"),
                ThinkingBlockEntry("claude-opus-5-5", "sig_native", "native opus thought"),
                ThinkingBlockEntry("gpt-6.3-astra", "sig_astra", "foreign astra thought")
            )
        )
        val safeOpus = MultiEngineGuard.sanitizeOpusPayload(unsafeOpus)
        assertEquals("claude-opus-5-5", safeOpus.model)
        assertEquals("adaptive", safeOpus.thinkingType)
        assertEquals("auto", safeOpus.toolChoiceType)
        assertEquals(64_000, safeOpus.maxTokens)
        assertEquals(1, safeOpus.carriedThinkingBlocks.size)
        assertEquals("claude-opus-5-5", safeOpus.carriedThinkingBlocks.first().sourceModelId)

        val opusJson = Opus55Engine.toMessagesApiJson(unsafeOpus)
        assertEquals("adaptive", opusJson.getJSONObject("thinking").getString("type"))
        assertEquals("auto", opusJson.getJSONObject("tool_choice").getString("type"))
        assertEquals("max", opusJson.getJSONObject("output_config").getString("effort"))

        val unsafeAdaptive = AdaptiveAnthropicRequestPayload(
            prompt = "Solve graph problem",
            effort = "xhigh",
            temperature = 0.5,
            topP = 0.9,
            topK = 20,
            toolChoiceType = "tool"
        )
        val safeAdaptive = MultiEngineGuard.sanitizeAdaptiveAnthropicPayload(unsafeAdaptive)
        assertNull(safeAdaptive.temperature)
        assertNull(safeAdaptive.topP)
        assertNull(safeAdaptive.topK)
        assertEquals("adaptive", safeAdaptive.thinkingType)
        assertEquals("auto", safeAdaptive.toolChoiceType)
        val adaptiveJson = MultiEngineGuard.toAdaptiveMessagesJson(unsafeAdaptive)
        assertFalse(adaptiveJson.has("temperature"))
        assertFalse(adaptiveJson.has("top_p"))
        assertFalse(adaptiveJson.has("top_k"))
    }

    @Test
    fun `rate limit 429 self healing cooldown isolates failed model selects healthy failover and auto recovers`() {
        val registry = ModelRegistry()
        val cooldowns = ModelCooldownRegistry()
        registry.updateProviderAvailability(HostingProvider.GROQ, ModelAvailabilityStatus.FREE_API_AVAILABLE)
        registry.updateProviderAvailability(HostingProvider.OPENROUTER_FREE, ModelAvailabilityStatus.FREE_API_AVAILABLE)
        val router = ApiKeyVaultRouter(registry, cooldownRegistry = cooldowns)

        val configured = setOf(
            HostingProvider.FIREBASE_AI_LOGIC,
            HostingProvider.GROQ,
            HostingProvider.OPENROUTER_FREE
        )
        val failedModel = registry.getModelById("groq_openai_gpt_oss_120b")!!
        val startMs = 10_000_000L

        router.recordRateLimitCooldown(
            failedModel = failedModel,
            retryAfterSeconds = 45L,
            errorMessage = "HTTP 429 Too Many Requests",
            nowEpochMs = startMs
        )

        assertFalse(router.isModelHealthy(failedModel, configured, startMs + 5_000L))
        val failover = router.selectNextHealthyFailover(
            excludedModelId = failedModel.internalId,
            configuredProviders = configured,
            nowEpochMs = startMs + 5_000L
        )
        assertNotNull(failover)
        assertTrue(failover!!.internalId != failedModel.internalId)

        // Automatically recovers cleanly after cooldown window expires
        assertTrue(router.isModelHealthy(failedModel, configured, startMs + 46_000L))
    }

    @Test
    fun `free to paid auto upgrade computes honest tier status and settings portal notice renders cleanly`() {
        val prefs = context.getSharedPreferences("top5_frontier_secrets", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val credentialStore = SecureCredentialStore(prefs, PlainCipher())
        val registry = ModelRegistry()
        val quota = QuotaManager()
        val cooldowns = ModelCooldownRegistry()
        val vaultRouter = ApiKeyVaultRouter(registry, credentialStore, quota, cooldowns)
        val configuredFree = setOf(HostingProvider.FIREBASE_AI_LOGIC, HostingProvider.GROQ)

        // Initial default: strictly Free Pool
        val initialStatus = vaultRouter.computeRuntimeStatus(configuredFree)
        assertEquals(EngineTierMode.FREE_POOL, initialStatus.activeTier)
        assertFalse(initialStatus.engines.astra63LiveApi)
        assertFalse(initialStatus.engines.neon4LiveApi)
        assertFalse(initialStatus.engines.carbon4LiveApi)
        assertFalse(initialStatus.engines.opus55LiveApi)
        assertTrue(initialStatus.carbon4Ready)

        // Save user-supplied official keys via Android Keystore abstraction (never hardcoded secrets)
        credentialStore.saveApiKey(HostingProvider.OPENAI_DIRECT, "test-openai-placeholder-value")
        credentialStore.savePaidGeminiKey("test-gemini-billing-placeholder")

        val hybridStatus = vaultRouter.computeRuntimeStatus(configuredFree)
        assertEquals(EngineTierMode.HYBRID, hybridStatus.activeTier)
        assertTrue(hybridStatus.engines.astra63LiveApi)
        assertTrue(hybridStatus.engines.neon4LiveApi)
        assertTrue(hybridStatus.engines.carbon4LiveApi)
        assertFalse(hybridStatus.engines.opus55LiveApi)

        val paidOnlyStatus = vaultRouter.computeRuntimeStatus(emptySet())
        assertEquals(EngineTierMode.PAID_FRONTIER, paidOnlyStatus.activeTier)

        // Render SettingsScreen and verify official-portal security notice & zero Paid clutter tags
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
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("refresh_active_free_models_button"))
        composeRule.onNodeWithText("Refresh Free Models").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_list").performScrollToKey("section_providers_compact")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("AI Providers & API Keys (", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("smart_paste_any_key_card").assertIsDisplayed()
        composeRule.onNodeWithText("1. AI Provider Connections ($0.00 Free-Only)").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("optional_paid_byok_toggle"))
        composeRule.onNodeWithTag("optional_paid_byok_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("optional_paid_byok_content").assertDoesNotExist()
        composeRule.onNodeWithTag("official_portal_security_notice").assertDoesNotExist()
        composeRule.onNodeWithText("Paid API Only", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("· Paid", substring = true).assertDoesNotExist()
    }

    @Test
    fun `blueprint popover toggles modules executes astra route and scales directives across power stops`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"Astra architectural response complete.\"}}]}\n\ndata: [DONE]\n\n")
        )

        val registry = ModelRegistry()
        val quota = QuotaManager()
        val cooldowns = ModelCooldownRegistry()
        val adapters: Map<HostingProvider, AIProviderAdapter> = mapOf(
            HostingProvider.GROQ to OpenAiCompatibleAdapter(
                HostingProvider.GROQ, { "test_free_key" }, server.url("/").toString()
            )
        )
        val providerManager = ProviderManager(adapters, registry, quota, ModelUpdateManager(registry))
        providerManager.refreshConfigurationStates()
        val router = IntelligentRouter(registry, cooldowns)
        val vaultRouter = ApiKeyVaultRouter(registry, null, quota, cooldowns)
        val engine = SuperMixedEngine(
            modelRegistry = registry,
            router = router,
            coordinator = EnsembleCoordinator(providerManager, registry, quota),
            providerManager = providerManager,
            quotaManager = quota,
            apiKeyVaultRouter = vaultRouter
        )

        // All Frontier engine IDs are recognized as compound engines by IntelligentRouter
        FrontierEngineCatalog.topFrontierEngines.forEach { desc ->
            assertTrue(router.isCompoundEngine(desc.id))
        }

        // Directives respect module toggles and PowerStop scaling
        val directive = Astra63Engine.buildCognitiveDirective(
            powerStop = PowerStop.MAXIMUM_POWER,
            tier = EngineTierMode.FREE_POOL,
            overrides = EngineControlOverrides(
                astraPersistentMode = true,
                useMaxEffortCeiling = true,
                disabledModuleIds = setOf(Astra63Blueprints.MODULE_PROGRESS_COMMENTARY)
            )
        )
        assertTrue(directive.contains("effort=max"))
        assertTrue(directive.contains("persistent=true"))
        assertFalse(directive.contains("60s-Style Progress Commentary"))
        assertTrue(Carbon4Blueprints.stageSummaryForPowerStop(PowerStop.MAXIMUM_POWER).contains("Stage 1 Web Ground"))

        // Execute GPT-6.3 Astra end-to-end against MockWebServer
        val events = engine.processPrompt(
            prompt = "Architect a resilient telemetry ring buffer",
            history = emptyList(),
            collaborationEnabled = false,
            thinkingMode = ThinkingMode.NORMAL,
            powerStop = PowerStop.DEFAULT,
            targetFramework = TargetFramework.WEB_APP_GAME,
            selectedModelId = FrontierEngineId.ASTRA_6_3,
            engineOverrides = EngineControlOverrides(astraPersistentMode = true)
        ).toList()

        val stageClassifier = events.filterIsInstance<PipelineEvent.StageStarted>().first { it.stage == "CLASSIFIER" }
        assertTrue(stageClassifier.message.contains("GPT-6.3 Astra"))
        val completed = events.filterIsInstance<PipelineEvent.Completed>().single()
        assertTrue(completed.finalAnswerMarkdown.contains("Astra architectural response complete"))

        // Verify Blueprints Popover renders cleanly in Compose UI and toggles Astra Persistent Mode
        val viewModel = ChatViewModel(
            engine = engine,
            conversationRepository = ConversationRepository(database.conversationDao()),
            preferencesRepository = AppPreferencesRepository(context),
            providerManager = providerManager
        )
        viewModel.selectModelOrUnifiedEngine(FrontierEngineId.ASTRA_6_3)

        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                ChatScreen(viewModel = viewModel, onOpenSettings = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("engine_blueprints_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("engine_blueprints_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("#3 GPT-6.3 Astra Blueprints").assertIsDisplayed()
        composeRule.onNodeWithTag("astra_persistent_mode_switch").performClick()
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.engineOverrides.astraPersistentMode)
        composeRule.onNodeWithTag("engine_blueprints_close_button").performClick()
        composeRule.waitForIdle()
    }
}
