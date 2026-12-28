package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.models.PipelineEvent
import com.example.data.models.PowerStop
import com.example.data.models.TaskState
import com.example.data.models.ThinkingMode
import com.example.database.SuperMixedDatabase
import com.example.fusion.FormulaFusionRegistry
import com.example.fusion.FrontierEngineCatalog
import com.example.fusion.FrontierEngineId
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.models.ModelModality
import com.example.orchestration.EnsembleCoordinator
import com.example.orchestration.IntelligentRouter
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.orchestration.SuperMixedEngine
import com.example.orchestration.TaskClassifier
import com.example.providers.AIProviderAdapter
import com.example.providers.OpenAiCompatibleAdapter
import com.example.providers.ProviderManager
import com.example.repositories.AppPreferencesRepository
import com.example.repositories.ConversationRepository
import com.example.security.KeyCipher
import com.example.security.OwnerAuthManager
import com.example.security.SecureCredentialStore
import com.example.thinking.NativeThinkingAdapter
import com.example.ui.screens.SettingsScreen
import com.example.ui.state.SettingsViewModel
import com.example.ui.theme.SuperMixedTheme
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
class SuperMixPriorityFusionTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: SuperMixedDatabase
    private lateinit var server: MockWebServer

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
    }

    @After
    fun tearDown() {
        database.close()
        server.shutdown()
    }

    @Test
    fun `dec 2026 free models and openrouter headers are accurately configured at zero cost`() = runBlocking {
        val registry = ModelRegistry()

        val r1 = registry.getModelById("openrouter_deepseek_r1_free")
        assertNotNull(r1)
        assertEquals("deepseek/deepseek-r1:free", r1!!.officialModelId)
        assertEquals(64_000, r1.contextWindow)
        assertTrue(r1.isStrictlyZeroCost)
        assertTrue(NativeThinkingAdapter.resolveForModel(r1, ThinkingMode.CRITICAL).openRouterReasoningEnabled)

        val llamaOr = registry.getModelById("openrouter_llama_3_3_70b_free")
        assertNotNull(llamaOr)
        assertEquals("meta-llama/llama-3.3-70b-instruct:free", llamaOr!!.officialModelId)
        assertEquals(131_072, llamaOr.contextWindow)
        assertTrue(llamaOr.isStrictlyZeroCost)

        val nemotronNim = registry.getModelById("nvidia_nim_llama_3_1_nemotron_70b")
        assertNotNull(nemotronNim)
        assertEquals(131_072, nemotronNim!!.contextWindow)

        val llamaNim = registry.getModelById("nvidia_nim_llama_3_3_70b_instruct")
        assertNotNull(llamaNim)
        assertEquals("meta/llama-3.3-70b-instruct", llamaNim!!.officialModelId)

        val gemmaOr = registry.getModelById("openrouter_gemma_3_27b_free")
        assertNotNull(gemmaOr)
        assertEquals(96_000, gemmaOr!!.contextWindow)
        assertTrue(ModelModality.VISION in gemmaOr.supportedModalities)

        // Verify OpenRouter X-Title exact value and HTTP-Referer header on outbound request
        server.enqueue(MockResponse().setResponseCode(200).setBody("{\"data\":[]}"))
        val adapter = OpenAiCompatibleAdapter(
            hostingProvider = HostingProvider.OPENROUTER_FREE,
            apiKeyProvider = { "sk-or-test" },
            baseUrl = server.url("/").toString()
        )
        val conn = adapter.testConnection()
        assertTrue(conn.success)
        val recorded = server.takeRequest()
        assertEquals("SUPER MIXED MULTI MODEL", recorded.getHeader("X-Title"))
        assertEquals("https://super-mixed-multi-model.app", recorded.getHeader("HTTP-Referer"))
    }

    @Test
    fun `formula fusion registry routes Carbon 4 Opus 5_5 Neon and Super Mixed across all active providers and survives partial failures`() = runBlocking {
        val registry = ModelRegistry()
        listOf(
            HostingProvider.FIREBASE_AI_LOGIC,
            HostingProvider.NVIDIA_NIM,
            HostingProvider.OPENROUTER_FREE,
            HostingProvider.GROQ
        ).forEach { registry.updateProviderAvailability(it, ModelAvailabilityStatus.FREE_API_AVAILABLE) }

        val router = IntelligentRouter(registry)
        val quota = QuotaManager()
        val configured = setOf(
            HostingProvider.FIREBASE_AI_LOGIC,
            HostingProvider.NVIDIA_NIM,
            HostingProvider.OPENROUTER_FREE,
            HostingProvider.GROQ
        )
        val task = TaskClassifier.classify("Design a distributed rate limiter in Kotlin")

        val carbonPlan = router.buildRoutingPlan(
            classification = task,
            configuredProviders = configured,
            healthMap = quota.healthSnapshots.value,
            collaborationEnabled = true,
            thinkingMode = ThinkingMode.CRITICAL,
            selectedModelId = FrontierEngineId.CARBON_4
        )
        assertEquals("MULTI_PROVIDER_MOA", carbonPlan.ensembleMode)
        assertEquals("nvidia_nim_llama_3_1_nemotron_70b", carbonPlan.primaryModel?.internalId)
        assertTrue(carbonPlan.collaborators.any { it.internalId == "openrouter_deepseek_r1_free" })
        assertTrue(carbonPlan.collaborators.any { it.internalId == "groq_openai_gpt_oss_120b" })

        val opusPlan = router.buildRoutingPlan(
            classification = task,
            configuredProviders = configured,
            healthMap = quota.healthSnapshots.value,
            collaborationEnabled = true,
            thinkingMode = ThinkingMode.CRITICAL,
            selectedModelId = FrontierEngineId.OPUS_5_5
        )
        assertEquals("openrouter_deepseek_r1_free", opusPlan.primaryModel?.internalId)

        val neonPlan = router.buildRoutingPlan(
            classification = task,
            configuredProviders = configured,
            healthMap = quota.healthSnapshots.value,
            collaborationEnabled = true,
            thinkingMode = ThinkingMode.CRITICAL,
            selectedModelId = FrontierEngineId.NEON_4
        )
        assertEquals("groq_openai_gpt_oss_120b", neonPlan.primaryModel?.internalId)
        assertTrue(neonPlan.collaborators.any { it.internalId == "openrouter_llama_3_3_70b_free" })

        val superMixedPlan = router.buildRoutingPlan(
            classification = task,
            configuredProviders = configured,
            healthMap = quota.healthSnapshots.value,
            collaborationEnabled = true,
            thinkingMode = ThinkingMode.SUPER_EXTREME,
            powerStop = PowerStop.MAXIMUM_POWER,
            selectedModelId = IntelligentRouter.SUPER_MIXED_ENGINE_ID
        )
        assertEquals("MULTI_PROVIDER_MOA", superMixedPlan.ensembleMode)
        assertTrue(superMixedPlan.collaborators.size in 3..4)
        assertTrue(superMixedPlan.collaborators.map { it.hostingProvider }.toSet().containsAll(configured))
        assertTrue(superMixedPlan.fallbackChain.isNotEmpty())

        // End-to-end resilience test: Groq returns 429, NVIDIA + OpenRouter succeed, final output still delivers
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                return when {
                    body.contains("gpt-oss-120b") || body.contains("llama-3.3-70b-versatile") -> {
                        MockResponse().setResponseCode(429).setBody("{\"error\":{\"message\":\"Groq rate limited\"}}")
                    }
                    else -> {
                        MockResponse()
                            .setResponseCode(200)
                            .setHeader("Content-Type", "application/json")
                            .setBody("{\"choices\":[{\"message\":{\"content\":\"Verified architecture response from surviving provider.\"}}]}")
                    }
                }
            }
        }

        val liveRegistry = ModelRegistry()
        val liveQuota = QuotaManager()
        val adapters: Map<HostingProvider, AIProviderAdapter> = mapOf(
            HostingProvider.NVIDIA_NIM to OpenAiCompatibleAdapter(HostingProvider.NVIDIA_NIM, { "nv_key" }, server.url("/").toString()),
            HostingProvider.OPENROUTER_FREE to OpenAiCompatibleAdapter(HostingProvider.OPENROUTER_FREE, { "or_key" }, server.url("/").toString()),
            HostingProvider.GROQ to OpenAiCompatibleAdapter(HostingProvider.GROQ, { "gq_key" }, server.url("/").toString())
        )
        val pm = ProviderManager(adapters, liveRegistry, liveQuota, ModelUpdateManager(liveRegistry))
        pm.refreshConfigurationStates()

        val engine = SuperMixedEngine(
            modelRegistry = liveRegistry,
            router = IntelligentRouter(liveRegistry),
            coordinator = EnsembleCoordinator(pm, liveRegistry, liveQuota),
            providerManager = pm,
            quotaManager = liveQuota
        )
        val events = engine.processPrompt(
            prompt = "Compare B-tree vs LSM-tree storage engines",
            history = emptyList(),
            collaborationEnabled = true,
            thinkingMode = ThinkingMode.CRITICAL,
            powerStop = PowerStop.ULTIMATE_MAX_POWER,
            selectedModelId = FrontierEngineId.CARBON_4
        ).toList()

        val completed = events.filterIsInstance<PipelineEvent.Completed>().single()
        assertEquals(TaskState.COMPLETED, completed.taskState)
        assertTrue(completed.traces.any { it.status == "SUCCESS" })
        assertTrue(completed.traces.any { it.status != "SUCCESS" })
        assertTrue(completed.finalAnswerMarkdown.contains("surviving provider"))
    }

    @Test
    fun `settings Models and Fusion Report displays live provider health expandable fusion breakdowns directory and executes real active api tests`() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody("{\"data\":[{\"id\":\"test-model\"}]}")
            }
        }

        val prefs = context.getSharedPreferences("fusion_report_secrets", Context.MODE_PRIVATE).apply {
            edit().clear().commit()
        }
        val credentialStore = SecureCredentialStore(prefs, PlainCipher()).apply {
            saveApiKey(HostingProvider.OPENROUTER_FREE, "sk-or-test-key-9999")
            saveApiKey(HostingProvider.NVIDIA_NIM, "nvapi-test-key-8888")
        }
        val registry = ModelRegistry()
        val quota = QuotaManager()
        val adapters: Map<HostingProvider, AIProviderAdapter> = mapOf(
            HostingProvider.OPENROUTER_FREE to OpenAiCompatibleAdapter(HostingProvider.OPENROUTER_FREE, { credentialStore.getApiKey(HostingProvider.OPENROUTER_FREE) }, server.url("/").toString()),
            HostingProvider.NVIDIA_NIM to OpenAiCompatibleAdapter(HostingProvider.NVIDIA_NIM, { credentialStore.getApiKey(HostingProvider.NVIDIA_NIM) }, server.url("/").toString())
        )
        val providerManager = ProviderManager(adapters, registry, quota, ModelUpdateManager(registry))
        providerManager.refreshConfigurationStates()

        val settingsVm = SettingsViewModel(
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
                SettingsScreen(
                    viewModel = settingsVm,
                    onNavigateBack = {},
                    isPreviewSession = true
                )
            }
        }
        composeRule.waitForIdle()

        // Expand Advanced & Diagnostics, then navigate to Models & Fusion Report tab
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_advanced_toggle"))
        composeRule.onNodeWithTag("settings_advanced_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_tab_fusion_report").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasText("2. Models & Fusion Report"))
        composeRule.onNodeWithText("2. Models & Fusion Report").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("fusion_report_provider_health_card"))
        composeRule.onNodeWithTag("fusion_report_provider_health_card").assertIsDisplayed()
        composeRule.onNodeWithTag("fusion_provider_health_firebase_ai_logic").assertIsDisplayed()
        composeRule.onNodeWithTag("fusion_provider_health_openrouter_free").assertIsDisplayed()
        composeRule.onNodeWithTag("fusion_provider_health_nvidia_nim").assertIsDisplayed()
        composeRule.onNodeWithTag("fusion_provider_health_groq").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("Connected (Key Detected)").fetchSemanticsNodes().size >= 2)
        composeRule.onNodeWithTag("fusion_provider_health_firebase_ai_logic").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("Not Configured").fetchSemanticsNodes().isNotEmpty())

        // Verify raw secret keys are never rendered anywhere in UI
        composeRule.onNodeWithText("sk-or-test-key-9999", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("nvapi-test-key-8888", substring = true).assertDoesNotExist()

        // Run real Test Active APIs action
        composeRule.onNodeWithTag("test_active_apis_button").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            settingsVm.uiState.value.activeApiTestSummary != null &&
                !settingsVm.uiState.value.isTestingActiveApis
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("active_api_test_summary").assertIsDisplayed()

        // Verify Formula & Super-Mix Fusion Breakdown Cards
        composeRule.onNodeWithTag("fusion_formula_card_${FrontierEngineId.CARBON_4}")
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.onNodeWithTag("fusion_formula_card_${FrontierEngineId.ASTRA_6_3}")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(
            "formula_${FrontierEngineId.ASTRA_6_3}_sub_openrouter_deepseek_r1_free",
            useUnmergedTree = true
        )
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.onNodeWithTag("fusion_formula_card_${FrontierEngineId.SUPER_MIXED}")
            .performScrollTo()
            .assertIsDisplayed()

        // Verify Complete Individual Free Models Directory includes verified OpenRouter additions
        composeRule.onNodeWithTag("directory_model_openrouter_deepseek_r1_free").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("directory_model_openrouter_llama_3_3_70b_free").performScrollTo().assertIsDisplayed()

        // Confirm FormulaFusionRegistry stays 100% synced with all 6 profiles (including restored Fable 5.2)
        assertEquals(6, FormulaFusionRegistry.profiles.size)
        assertEquals(FrontierEngineId.CARBON_4, FrontierEngineCatalog.topFrontierEngines.first().id)
        assertFalse(FormulaFusionRegistry.getProfile(FrontierEngineId.FABLE_5_2).preferredSubModelIds.isEmpty())
        assertFalse(FormulaFusionRegistry.getProfile(FrontierEngineId.SUPER_MIXED).preferredSubModelIds.isEmpty())
    }
}
