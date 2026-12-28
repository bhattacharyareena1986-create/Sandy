package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.data.models.PipelineEvent
import com.example.data.models.PowerStop
import com.example.data.models.ThinkingMode
import com.example.fusion.ApiKeyVaultRouter
import com.example.fusion.Astra63Engine
import com.example.fusion.Carbon4Blueprints
import com.example.fusion.Fable52Engine
import com.example.fusion.FrontierEngineId
import com.example.fusion.Neon4Engine
import com.example.fusion.Opus55Engine
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.orchestration.ActiveModelHealthManager
import com.example.orchestration.EnsembleCoordinator
import com.example.orchestration.IntelligentRouter
import com.example.orchestration.ModelHealthState
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.orchestration.SuperMixedEngine
import com.example.orchestration.TaskClassifier
import com.example.quota.ModelCooldownRegistry
import com.example.providers.AIProviderAdapter
import com.example.providers.GeminiPlatformAdapter
import com.example.providers.OpenAiCompatibleAdapter
import com.example.providers.ProviderRequest
import com.example.providers.ProviderManager
import com.example.providers.SmartGatewayAdapter
import com.example.thinking.RequestParameterSanitizer
import com.example.ui.components.ModelSelectorDropdownPill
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
import org.junit.Assert.assertNull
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
@Config(sdk = [36])
class Top10RosterAndParallelFusionTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `1_dropdown_renders_strictly_top_10_models_4_direct_first_6_owner_last_no_tricore_by_default`() {
        val registry = ModelRegistry()
        val allProviders = setOf(
            HostingProvider.FIREBASE_AI_LOGIC,
            HostingProvider.GROQ,
            HostingProvider.OPENROUTER_FREE,
            HostingProvider.CEREBRAS
        )
        val top4All = registry.getTop4DirectFreeModels(allProviders)
        assertEquals(
            listOf(
                "firebase_gemini_3_8_flash",
                "groq_openai_gpt_oss_120b",
                "openrouter_nemotron_3_5_super_vl_free",
                "cerebras_gpt_oss_120b"
            ),
            top4All.map { it.internalId }
        )

        // Verify dynamic slot #4 swap when Cerebras is unconfigured but NVIDIA NIM is configured
        val swapTop4 = registry.getTop4DirectFreeModels(
            setOf(
                HostingProvider.FIREBASE_AI_LOGIC,
                HostingProvider.GROQ,
                HostingProvider.OPENROUTER_FREE,
                HostingProvider.NVIDIA_NIM
            )
        )
        assertEquals("nvidia_nim_llama_3_1_nemotron_70b", swapTop4[3].internalId)

        // Verify only the 3 non-Gemini top flags are marked showInPrimaryDropdown (+ Gemini 3.8)
        val primaryDirect = registry.getAllModels().filter { it.showInPrimaryDropdown }
        assertEquals(4, primaryDirect.size)

        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                ModelSelectorDropdownPill(
                    selectedModelId = FrontierEngineId.SUPER_MIXED,
                    topRankedModels = emptyList(),
                    isUnifiedEngineAvailable = true,
                    activeFreeProviderCount = 4,
                    onSelectModel = {},
                    onSelectTriCoreEngine = { },
                    showTriCoreEngines = false
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("model_selector_pill").performClick()
        composeRule.waitForIdle()

        // Section 1: 4 Direct Best Free API Models FIRST
        composeRule.onNodeWithTag("direct_free_section_header").assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_firebase_gemini_3_8_flash").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_groq_openai_gpt_oss_120b").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_openrouter_nemotron_3_5_super_vl_free").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_cerebras_gpt_oss_120b").performScrollTo().assertIsDisplayed()

        // Section 2: 6 MADE BY THE OWNER • CREATOR Models LAST
        composeRule.onNodeWithTag("owner_section_header").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_carbon_4_compound").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_neon_4_compound").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_astra_6_3_compound").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_opus_5_5_compound").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_fable_5_2_compound").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_super_mixed").performScrollTo().assertIsDisplayed()

        // Secondary failover pool models + Tri-Core engines are strictly excluded from the 10-model dropdown
        composeRule.onNodeWithTag("model_option_firebase_gemini_2_5_pro").assertDoesNotExist()
        composeRule.onNodeWithTag("model_option_openrouter_deepseek_r1_free").assertDoesNotExist()
        composeRule.onNodeWithTag("model_option_groq_llama_3_1_8b_instant").assertDoesNotExist()
        composeRule.onNodeWithTag("tricore_option_omni_auto").assertDoesNotExist()
        composeRule.onNodeWithTag("tricore_option_image_lumina").assertDoesNotExist()
        composeRule.onNodeWithText("CARBON FUSION TRI-CORE ENGINES").assertDoesNotExist()
    }

    @Test
    fun `2_super_mixed_injects_all_5_owner_formulas_and_fast_route_preserves_compact_identity_micro_directive`() = runBlocking {
        val capturedSystems = CopyOnWriteArrayList<String>()
        val capturedPrompts = CopyOnWriteArrayList<String>()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                capturedSystems.add(body)
                capturedPrompts.add(body)
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody("{\"choices\":[{\"message\":{\"content\":\"Verified fused answer.\"}}]}")
            }
        }

        val registry = ModelRegistry().apply {
            updateProviderAvailability(HostingProvider.GROQ, ModelAvailabilityStatus.FREE_API_AVAILABLE)
            updateProviderAvailability(HostingProvider.OPENROUTER_FREE, ModelAvailabilityStatus.FREE_API_AVAILABLE)
        }
        val quota = QuotaManager()
        val adapters: Map<HostingProvider, AIProviderAdapter> = mapOf(
            HostingProvider.GROQ to OpenAiCompatibleAdapter(
                HostingProvider.GROQ, { "gsk_test" }, server.url("/groq/").toString()
            ),
            HostingProvider.OPENROUTER_FREE to OpenAiCompatibleAdapter(
                HostingProvider.OPENROUTER_FREE, { "sk_or_test" }, server.url("/or/").toString()
            )
        )
        val pm = ProviderManager(adapters, registry, quota, ModelUpdateManager(registry))
        pm.refreshConfigurationStates()

        val engine = SuperMixedEngine(
            modelRegistry = registry,
            router = IntelligentRouter(registry),
            coordinator = EnsembleCoordinator(pm, registry, quota),
            providerManager = pm,
            quotaManager = quota,
            apiKeyVaultRouter = ApiKeyVaultRouter(registry, null, quota)
        )

        // (A) Complex SUPER_MIXED prompt: must inject ALL 5 Owner formulas + compile adaptive XML prompt
        engine.processPrompt(
            prompt = "Architect a resilient Kotlin Coroutine rate-limiter with atomic sliding window telemetry and unit tests",
            history = emptyList(),
            collaborationEnabled = true,
            thinkingMode = ThinkingMode.CRITICAL,
            powerStop = PowerStop.DEFAULT,
            selectedModelId = FrontierEngineId.SUPER_MIXED
        ).toList()

        val combinedPayload = capturedSystems.joinToString("\n")
        assertTrue(combinedPayload.contains("Carbon 4"))
        assertTrue(combinedPayload.contains("Gemini 4 Neon"))
        assertTrue(combinedPayload.contains("GPT-6.3 Astra"))
        assertTrue(combinedPayload.contains("Claude Opus 5.5"))
        assertTrue(combinedPayload.contains("Fable 5.2"))
        assertTrue(combinedPayload.contains("fable_structural_architect") || combinedPayload.contains("Fable Structural Architect"))
        assertTrue(combinedPayload.contains("<role>") && combinedPayload.contains("<task>") && combinedPayload.contains("<honesty_contract>"))
        assertEquals(2, Astra63Engine.maxRefinementPasses(com.example.fusion.EngineTierMode.FREE_POOL))
        assertEquals(3, Astra63Engine.maxRefinementPasses(com.example.fusion.EngineTierMode.PAID_FRONTIER))
        assertEquals("1 Fused Specialist + Mandatory Self-Audit", Carbon4Blueprints.stageSummaryForPowerStop(PowerStop.DEFAULT))
        assertEquals("medium", Neon4Engine.mapThinkingLevel(PowerStop.DEFAULT))
        assertEquals("high", Neon4Engine.mapThinkingLevel(PowerStop.ULTIMATE_MAX_POWER))
        assertEquals("xhigh", Neon4Engine.mapThinkingLevel(PowerStop.MAXIMUM_POWER))
        assertEquals(64_000, Opus55Engine.recommendedMaxTokens("max"))
        assertEquals(2, Fable52Engine.maxRefinementPasses(com.example.fusion.EngineTierMode.FREE_POOL))

        // (B) Casual Fast-Route chat on an Owner engine: must preserve compact Core Identity Micro-Directive (non-null)
        capturedSystems.clear()
        engine.processPrompt(
            prompt = "hi",
            history = emptyList(),
            collaborationEnabled = true,
            thinkingMode = ThinkingMode.NORMAL,
            powerStop = PowerStop.DEFAULT,
            selectedModelId = FrontierEngineId.FABLE_5_2
        ).toList()

        val fastPayload = capturedSystems.joinToString("\n")
        assertTrue(fastPayload.contains("Core Identity Micro-Directive"))
        assertTrue(fastPayload.contains("Fable 5.2"))
    }

    @Test
    fun `3_thinking_parameter_sanitization_strictly_excludes_mixing_level_and_budget`() {
        val registry = ModelRegistry()
        val gemini38 = registry.getModelById("firebase_gemini_3_8_flash")!!
        val gemini25Pro = registry.getModelById("firebase_gemini_2_5_pro")!!

        // Sanitizer unit contract
        val sanitized38 = RequestParameterSanitizer.sanitize(
            provider = HostingProvider.FIREBASE_AI_LOGIC,
            officialModelId = "gemini-3.8-flash",
            requestedEffort = "high",
            isBuildMode = true
        )
        val cfg38 = RequestParameterSanitizer.buildExclusiveGeminiThinkingConfig(sanitized38)
        assertTrue(cfg38.has("thinkingLevel"))
        assertFalse(cfg38.has("thinkingBudget"))

        val sanitized25 = RequestParameterSanitizer.sanitize(
            provider = HostingProvider.FIREBASE_AI_LOGIC,
            officialModelId = "gemini-2.5-pro",
            requestedEffort = "high",
            isBuildMode = true
        )
        val cfg25 = RequestParameterSanitizer.buildExclusiveGeminiThinkingConfig(sanitized25, overrideLegacyBudget = 8192)
        assertTrue(cfg25.has("thinkingBudget"))
        assertFalse(cfg25.has("thinkingLevel"))

        // GeminiPlatformAdapter payload verification
        val platformAdapter = GeminiPlatformAdapter(apiKeyProvider = { "AIza_test" })
        val payload38 = platformAdapter.buildGeneratePayload(
            ProviderRequest(
                model = gemini38,
                prompt = "Explain Coroutines",
                thinkingMode = ThinkingMode.HIGH,
                powerStop = PowerStop.DEFAULT
            )
        ).getJSONObject("generationConfig").getJSONObject("thinkingConfig")
        assertTrue(payload38.has("thinkingLevel"))
        assertFalse(payload38.has("thinkingBudget"))

        val payload25 = platformAdapter.buildGeneratePayload(
            ProviderRequest(
                model = gemini25Pro,
                prompt = "Explain Coroutines",
                thinkingMode = ThinkingMode.HIGH,
                powerStop = PowerStop.DEFAULT
            )
        ).getJSONObject("generationConfig").getJSONObject("thinkingConfig")
        assertTrue(payload25.has("thinkingBudget"))
        assertFalse(payload25.has("thinkingLevel"))

        // SmartGatewayAdapter payload verification
        val gatewayAdapter = SmartGatewayAdapter(
            baseUrlProvider = { "https://gw.example" },
            clientTokenProvider = { "tok_test" }
        )
        val gw38 = gatewayAdapter.buildGatewayPayload(
            ProviderRequest(
                model = gemini38,
                prompt = "Analyze architecture",
                thinkingMode = ThinkingMode.CRITICAL,
                powerStop = PowerStop.MAXIMUM_POWER
            ),
            stream = false
        )
        assertTrue(gw38.has("thinking_level"))
        assertFalse(gw38.has("thinking_budget"))

        val gw25 = gatewayAdapter.buildGatewayPayload(
            ProviderRequest(
                model = gemini25Pro,
                prompt = "Analyze architecture",
                thinkingMode = ThinkingMode.CRITICAL,
                powerStop = PowerStop.MAXIMUM_POWER
            ),
            stream = false
        )
        assertTrue(gw25.has("thinking_budget"))
        assertFalse(gw25.has("thinking_level"))
        assertNull(sanitized38.thinkingBudget)
        assertNotNull(sanitized25.thinkingBudget)
    }

    @Test
    fun `4_parallel_super_mixed_caps_24k_drafts_assigns_owner_roles_prefers_3_8_judge_and_survives_429`() = runBlocking {
        val longContent = "A".repeat(30_000)
        val hitUrls = CopyOnWriteArrayList<String>()
        val judgeCalls = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val body = request.body.readUtf8()
                hitUrls.add(path)
                return when {
                    // Fail Groq with 429 to confirm resilient partial-failure tolerance
                    path.contains("/groq/") -> MockResponse()
                        .setResponseCode(429)
                        .setBody("{\"error\":{\"message\":\"rate limited\"}}")
                    body.contains("Layer-2 Mixture-of-Agents") -> {
                        judgeCalls.incrementAndGet()
                        MockResponse()
                            .setResponseCode(200)
                            .setHeader("Content-Type", "application/json")
                            .setBody("{\"choices\":[{\"message\":{\"content\":\"Master Judge synthesized 30k-safe drafts cleanly.\"}}]}")
                    }
                    else -> MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setBody("{\"choices\":[{\"message\":{\"content\":\"$longContent\"}}]}")
                }
            }
        }

        val registry = ModelRegistry().apply {
            listOf(
                HostingProvider.GROQ,
                HostingProvider.OPENROUTER_FREE,
                HostingProvider.CEREBRAS,
                HostingProvider.NVIDIA_NIM
            ).forEach { updateProviderAvailability(it, ModelAvailabilityStatus.FREE_API_AVAILABLE) }
        }
        val quota = QuotaManager()
        val configured = setOf(
            HostingProvider.GROQ,
            HostingProvider.OPENROUTER_FREE,
            HostingProvider.CEREBRAS,
            HostingProvider.NVIDIA_NIM
        )
        val router = IntelligentRouter(registry)
        val task = TaskClassifier.classify("Design a lock-free concurrent queue in Kotlin with benchmarks")
        val plan = router.buildRoutingPlan(
            classification = task,
            configuredProviders = configured,
            healthMap = quota.healthSnapshots.value,
            collaborationEnabled = true,
            thinkingMode = ThinkingMode.SUPER_EXTREME,
            powerStop = PowerStop.MAXIMUM_POWER,
            selectedModelId = FrontierEngineId.SUPER_MIXED
        )

        assertEquals("MULTI_PROVIDER_MOA", plan.ensembleMode)
        assertTrue(plan.collaborators.map { it.hostingProvider }.toSet().containsAll(configured))
        // Without Firebase active, Judge picks GPT-OSS 120B (Groq or Cerebras)
        assertTrue(
            plan.synthesizerModel?.internalId == ModelRegistry.TOP_DIRECT_GROQ_GPT_OSS_120B_ID ||
                plan.synthesizerModel?.internalId == ModelRegistry.TOP_DIRECT_CEREBRAS_GPT_OSS_120B_ID
        )
        assertEquals(24_000, EnsembleCoordinator.MAX_INTERMEDIATE_DRAFT_CHARS)
        assertEquals(4, EnsembleCoordinator.MAX_CONCURRENT_MOA_PROPOSERS)
        assertEquals(35_000L, EnsembleCoordinator.FREE_POOL_PROPOSER_TIMEOUT_MS)

        val adapters: Map<HostingProvider, AIProviderAdapter> = mapOf(
            HostingProvider.GROQ to OpenAiCompatibleAdapter(HostingProvider.GROQ, { "gsk_1" }, server.url("/groq/").toString()),
            HostingProvider.OPENROUTER_FREE to OpenAiCompatibleAdapter(HostingProvider.OPENROUTER_FREE, { "sk_or_1" }, server.url("/or/").toString()),
            HostingProvider.CEREBRAS to OpenAiCompatibleAdapter(HostingProvider.CEREBRAS, { "cb_1" }, server.url("/cerebras/").toString()),
            HostingProvider.NVIDIA_NIM to OpenAiCompatibleAdapter(HostingProvider.NVIDIA_NIM, { "nv_1" }, server.url("/nvidia/").toString())
        )
        val pm = ProviderManager(adapters, registry, quota, ModelUpdateManager(registry))
        pm.refreshConfigurationStates()

        val coordinator = EnsembleCoordinator(pm, registry, quota)
        val events = coordinator.execute(
            prompt = "Design a lock-free concurrent queue in Kotlin with benchmarks",
            history = emptyList(),
            imageBitmap = null,
            plan = plan,
            languageInstruction = null,
            thinkingMode = ThinkingMode.CRITICAL,
            powerStop = PowerStop.DEFAULT,
            selectedEngineLabel = "SUPER MIXED MULTI MODEL",
            selectedModelId = FrontierEngineId.SUPER_MIXED
        ).toList()

        val completed = events.filterIsInstance<PipelineEvent.Completed>().single()
        assertTrue(completed.finalAnswerMarkdown.contains("Master Judge synthesized"))
        assertTrue(judgeCalls.get() >= 1)

        val roleLabels = completed.traces.map { it.roleLabel }.toSet()
        assertTrue(roleLabels.any { it.contains("Carbon 4") })
        assertTrue(roleLabels.any { it.contains("Gemini 4 Neon") })
        assertTrue(roleLabels.any { it.contains("GPT-6.3 Astra") })
        assertTrue(completed.traces.any { it.status == "SUCCESS" })

        coordinator.releaseTransientBuffers()
        assertFalse(coordinator.executionState.value.isRunning)
        assertTrue(coordinator.executionState.value.participants.isEmpty())
    }

    @Test
    fun `5_cooldown_clear_reactivates_stopped_models_and_owner_models_remain_selectable`() {
        val registry = ModelRegistry().apply {
            updateProviderAvailability(HostingProvider.GROQ, ModelAvailabilityStatus.FREE_API_AVAILABLE)
            updateProviderAvailability(HostingProvider.CEREBRAS, ModelAvailabilityStatus.FREE_API_AVAILABLE)
        }
        val healthManager = ActiveModelHealthManager(registry)
        val cooldowns = ModelCooldownRegistry()
        val groqOss = registry.getModelById(ModelRegistry.TOP_DIRECT_GROQ_GPT_OSS_120B_ID)!!
        val cerebrasOss = registry.getModelById(ModelRegistry.TOP_DIRECT_CEREBRAS_GPT_OSS_120B_ID)!!

        healthManager.markVerified(cerebrasOss, latencyMs = 95L)
        healthManager.markDegraded(groqOss, error = "HTTP 404 stale alias", httpCode = 404)
        cooldowns.recordModelCooldown(groqOss.internalId, retryAfterSeconds = 120L)

        assertFalse(healthManager.isHealthyForParallel(groqOss, setOf(HostingProvider.GROQ, HostingProvider.CEREBRAS)))
        assertTrue(cooldowns.isCoolingDown(groqOss.internalId))

        healthManager.clearDegradedAndDead()
        cooldowns.clearAll()

        assertTrue(healthManager.isHealthyForParallel(groqOss, setOf(HostingProvider.GROQ, HostingProvider.CEREBRAS)))
        assertEquals(ModelHealthState.ACTIVE_VERIFIED, healthManager.getStatus(cerebrasOss.internalId)?.state)
        assertFalse(cooldowns.isCoolingDown(groqOss.internalId))

        var selectedId = FrontierEngineId.SUPER_MIXED
        composeRule.setContent {
            SuperMixedTheme {
                ModelSelectorDropdownPill(
                    selectedModelId = selectedId,
                    topRankedModels = emptyList(),
                    isUnifiedEngineAvailable = false,
                    activeFreeProviderCount = 0,
                    onSelectModel = { selectedId = it }
                )
            }
        }
        composeRule.onNodeWithTag("model_selector_pill").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("model_option_fable_5_2_compound").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(FrontierEngineId.FABLE_5_2, selectedId)
    }
}
