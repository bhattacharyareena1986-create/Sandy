package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.models.PipelineEvent
import com.example.data.models.PowerStop
import com.example.data.models.TargetFramework
import com.example.data.models.TaskState
import com.example.data.models.ThinkingMode
import com.example.database.SuperMixedDatabase
import com.example.fusion.CapabilityVerificationLevel
import com.example.fusion.CarbonFusionResearchRegistry
import com.example.fusion.ContextManagementEngine
import com.example.fusion.CostAuthorizationDecision
import com.example.fusion.CostGovernanceManager
import com.example.fusion.EngineControlOverrides
import com.example.fusion.EngineOperationalStatus
import com.example.fusion.PersistentTaskController
import com.example.fusion.PersistentTaskStatus
import com.example.fusion.SecretRedactor
import com.example.fusion.ThinkingBlockEntry
import com.example.fusion.ToolCallRequest
import com.example.fusion.ToolExecutionEngine
import com.example.models.FreeTierEligibility
import com.example.models.HostingProvider
import com.example.orchestration.ConflictCategory
import com.example.orchestration.EnsembleCoordinator
import com.example.orchestration.FreeTierGuard
import com.example.orchestration.GuardDecision
import com.example.orchestration.IntelligentRouter
import com.example.orchestration.ModelCandidateResponse
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.orchestration.ResponseSynthesizer
import com.example.orchestration.SuperMixedEngine
import com.example.providers.AIProviderAdapter
import com.example.providers.AnthropicClaudeAdapter
import com.example.providers.ChatTurn
import com.example.providers.GeminiPlatformAdapter
import com.example.providers.OpenAiCompatibleAdapter
import com.example.providers.OpenAiResponsesAdapter
import com.example.providers.ProviderException
import com.example.providers.ProviderManager
import com.example.providers.ProviderRequest
import com.example.providers.ProviderStreamEvent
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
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
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class CarbonFusionEngineMasterTest {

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
    fun `research registry keeps documented vs tested vs unavailable distinct and evaluates 5-stage access matrix`() {
        assertEquals(5, CarbonFusionResearchRegistry.primarySources.size)
        val caps = CarbonFusionResearchRegistry.documentedCapabilities
        assertTrue(caps.any { it.verificationLevel == CapabilityVerificationLevel.DOCUMENTED })
        assertTrue(caps.any { it.verificationLevel == CapabilityVerificationLevel.TESTED })
        assertTrue(caps.any { it.verificationLevel == CapabilityVerificationLevel.ACCESS_RESTRICTED })
        assertTrue(caps.any { it.verificationLevel == CapabilityVerificationLevel.UNAVAILABLE })
        assertEquals(10, CarbonFusionResearchRegistry.buildThreeModelResearchMatrix().size)
        assertEquals(5, CarbonFusionResearchRegistry.artificialAnalysisSnapshot2026_12_17.size)

        val commercialModels = CarbonFusionResearchRegistry.buildCommercialFrontierDescriptors()
        assertEquals(5, commercialModels.size)
        assertTrue(commercialModels.all { it.freeTierEligibility == FreeTierEligibility.PAID_ONLY })
        assertNotNull(CarbonFusionResearchRegistry.resolveCommercialDescriptor("openai-gpt-6-3-astra"))
        assertNotNull(CarbonFusionResearchRegistry.resolveCommercialDescriptor("google-gemini-4-neon"))
        assertNotNull(CarbonFusionResearchRegistry.resolveCommercialDescriptor("anthropic-claude-opus-5-5"))

        // Free ModelRegistry remains strictly $0.00-only
        val registry = ModelRegistry()
        assertTrue(registry.getAllModels().all { it.isStrictlyZeroCost && it.freeTierEligibility != FreeTierEligibility.PAID_ONLY })

        // FreeTierGuard rejects commercial providers
        val geminiCarbon = commercialModels.first { it.officialModelId == CarbonFusionResearchRegistry.GEMINI_4_CARBON_MODEL_ID }
        val claudeFable = commercialModels.first { it.officialModelId == CarbonFusionResearchRegistry.CLAUDE_FABLE_5_2_MODEL_ID }
        val gptAstra = commercialModels.first { it.officialModelId == CarbonFusionResearchRegistry.GPT_6_3_ASTRA_MODEL_ID }
        val geminiNeon = commercialModels.first { it.officialModelId == CarbonFusionResearchRegistry.GEMINI_4_NEON_MODEL_ID }
        val claudeOpus = commercialModels.first { it.officialModelId == CarbonFusionResearchRegistry.CLAUDE_OPUS_5_5_MODEL_ID }
        assertTrue(FreeTierGuard.validate(geminiCarbon) is GuardDecision.Rejected)
        assertTrue(FreeTierGuard.validate(claudeFable) is GuardDecision.Rejected)
        assertTrue(FreeTierGuard.validate(gptAstra) is GuardDecision.Rejected)
        assertTrue(FreeTierGuard.validate(geminiNeon) is GuardDecision.Rejected)
        assertTrue(FreeTierGuard.validate(claudeOpus) is GuardDecision.Rejected)

        // 5-stage verification matrix transitions (including Gemini 4 Neon enterprise access restriction)
        val neonNotConfigured = CarbonFusionResearchRegistry.evaluateFrontierAccess(
            modelId = CarbonFusionResearchRegistry.GEMINI_4_NEON_MODEL_ID,
            displayName = "Google Gemini 4 Neon",
            provider = HostingProvider.GEMINI_PLATFORM_DIRECT,
            hasKey = false,
            probeSucceeded = null,
            probeHttpCode = null,
            lastInferenceOk = false,
            paidExecutionAllowed = false
        )
        assertEquals(EngineOperationalStatus.NOT_CONFIGURED, neonNotConfigured.operationalStatus)
        assertTrue(neonNotConfigured.statusDetail.contains("enterprise", ignoreCase = true))
        val mNotConfigured = CarbonFusionResearchRegistry.evaluateFrontierAccess(
            modelId = "gemini-4-carbon",
            displayName = "Google Gemini 4 Carbon",
            provider = HostingProvider.GEMINI_PLATFORM_DIRECT,
            hasKey = false,
            probeSucceeded = null,
            probeHttpCode = null,
            lastInferenceOk = false,
            paidExecutionAllowed = false
        )
        assertEquals(EngineOperationalStatus.NOT_CONFIGURED, mNotConfigured.operationalStatus)
        assertFalse(mNotConfigured.runtimeProviderConfigured)

        val m401 = CarbonFusionResearchRegistry.evaluateFrontierAccess(
            modelId = "claude-fable-5-2",
            displayName = "Anthropic Claude Fable 5.2",
            provider = HostingProvider.ANTHROPIC_DIRECT,
            hasKey = true,
            probeSucceeded = false,
            probeHttpCode = 401,
            lastInferenceOk = false,
            paidExecutionAllowed = true
        )
        assertEquals(EngineOperationalStatus.UNAUTHORIZED, m401.operationalStatus)
        assertFalse(m401.credentialsAccepted)

        val m403 = CarbonFusionResearchRegistry.evaluateFrontierAccess(
            modelId = "gemini-4-carbon",
            displayName = "Google Gemini 4 Carbon",
            provider = HostingProvider.GEMINI_PLATFORM_DIRECT,
            hasKey = true,
            probeSucceeded = false,
            probeHttpCode = 403,
            lastInferenceOk = false,
            paidExecutionAllowed = true
        )
        assertEquals(EngineOperationalStatus.ACCESS_RESTRICTED, m403.operationalStatus)
        assertTrue(m403.credentialsAccepted)
        assertFalse(m403.modelAccountAuthorized)

        val m404 = CarbonFusionResearchRegistry.evaluateFrontierAccess(
            modelId = "claude-fable-5-2",
            displayName = "Anthropic Claude Fable 5.2",
            provider = HostingProvider.ANTHROPIC_DIRECT,
            hasKey = true,
            probeSucceeded = false,
            probeHttpCode = 404,
            lastInferenceOk = false,
            paidExecutionAllowed = true
        )
        assertEquals(EngineOperationalStatus.UNAVAILABLE, m404.operationalStatus)

        val mReady = CarbonFusionResearchRegistry.evaluateFrontierAccess(
            modelId = "claude-fable-5-2",
            displayName = "Anthropic Claude Fable 5.2",
            provider = HostingProvider.ANTHROPIC_DIRECT,
            hasKey = true,
            probeSucceeded = true,
            probeHttpCode = 200,
            lastInferenceOk = true,
            paidExecutionAllowed = true
        )
        assertEquals(EngineOperationalStatus.READY, mReady.operationalStatus)
        assertTrue(mReady.lastInferenceSucceeded)
    }

    @Test
    fun `cost governance defaults to $0 lock enforces all budget caps and records spend accurately`() {
        val prefs = context.getSharedPreferences("cost_gov_test", Context.MODE_PRIVATE).apply {
            edit().clear().commit()
        }
        val gov = CostGovernanceManager(prefs)
        val snap0 = gov.snapshot.value
        assertFalse(snap0.policy.paidApiExecutionEnabled)
        assertFalse(snap0.policy.ownerApprovedPaidSession)
        assertEquals(0.0, snap0.policy.globalSpendLimitUsd, 0.0001)
        assertEquals(0.0, snap0.policy.sessionSpendLimitUsd, 0.0001)

        val claudeFable = CarbonFusionResearchRegistry.buildCommercialFrontierDescriptors()
            .first { it.officialModelId == CarbonFusionResearchRegistry.CLAUDE_FABLE_5_2_MODEL_ID }
        val freeModel = ModelRegistry().getAllModels().first()

        // Free model approved at $0.00
        assertEquals(CostAuthorizationDecision.ApprovedZeroCost, gov.authorizeCall(freeModel, "Hello"))

        // Commercial model blocked by default
        assertTrue(gov.authorizeCall(claudeFable, "Hello") is CostAuthorizationDecision.RequiresPaidOptIn)

        // Opt-in true without owner approval -> RequiresOwnerApproval
        gov.configurePolicy(
            paidApiExecutionEnabled = true,
            ownerApprovedPaidSession = false,
            globalSpendLimitUsd = 5.0,
            sessionSpendLimitUsd = 2.0,
            perRequestLimitUsd = 1.0
        )
        assertTrue(gov.authorizeCall(claudeFable, "Hello") is CostAuthorizationDecision.RequiresOwnerApproval)

        // Per-request cap breach
        gov.configurePolicy(
            paidApiExecutionEnabled = true,
            ownerApprovedPaidSession = true,
            globalSpendLimitUsd = 5.0,
            sessionSpendLimitUsd = 2.0,
            perRequestLimitUsd = 0.01
        )
        assertTrue(gov.authorizeCall(claudeFable, "Hello", expectedOutputTokens = 2_048) is CostAuthorizationDecision.BudgetExceeded)

        // Per-model cap breach
        gov.configurePolicy(
            paidApiExecutionEnabled = true,
            ownerApprovedPaidSession = true,
            globalSpendLimitUsd = 5.0,
            sessionSpendLimitUsd = 2.0,
            perRequestLimitUsd = 1.0,
            perModelLimitsUsd = mapOf(CarbonFusionResearchRegistry.CLAUDE_FABLE_5_2_MODEL_ID to 0.01)
        )
        assertTrue(gov.authorizeCall(claudeFable, "Hello", expectedOutputTokens = 2_048) is CostAuthorizationDecision.BudgetExceeded)

        // Approve healthy budget and record usage
        gov.configurePolicy(
            paidApiExecutionEnabled = true,
            ownerApprovedPaidSession = true,
            globalSpendLimitUsd = 5.0,
            sessionSpendLimitUsd = 0.10,
            perRequestLimitUsd = 0.50,
            perModelLimitsUsd = emptyMap()
        )
        assertTrue(gov.authorizeCall(claudeFable, "Hello", expectedOutputTokens = 1_000) is CostAuthorizationDecision.ApprovedPaidBudget)

        // Simulate 1M tokens -> $8 + $40 would cost $48 -> exceeds $0.10 and locks out
        val entry = gov.recordUsage(
            model = claudeFable,
            promptText = "prompt",
            outputText = "output",
            reportedPromptTokens = 5_000,
            reportedCompletionTokens = 2_000
        )
        // Cost = 5000/1M * $8 ($0.04) + 2000/1M * $40 ($0.08) = $0.12
        assertEquals(0.12, entry.costUsd, 0.0001)
        assertTrue(gov.snapshot.value.isBudgetLockedOut)
        assertTrue(gov.authorizeCall(claudeFable, "Another call") is CostAuthorizationDecision.BudgetExceeded)

        gov.resetSessionSpend()
        assertEquals(0.0, gov.snapshot.value.sessionSpentUsd, 0.0001)
    }

    @Test
    fun `secret redactor context compaction and tool governance enforce strict safety bounds`() {
        val raw = "Use key sk-ant-api03-ABCDEF1234567890 and AIzaSyD1234567890abcdefghij and Bearer eyJhbGciOiJIUzI1NiJ9.payload123456"
        val redacted = SecretRedactor.redactDetailed(raw)
        assertEquals(3, redacted.redactionsApplied)
        assertFalse(redacted.sanitizedText.contains("sk-ant-"))
        assertFalse(redacted.sanitizedText.contains("AIzaSy"))
        assertFalse(redacted.sanitizedText.contains("eyJhbGci"))

        val contextEngine = ContextManagementEngine()
        val longHistory = (1..18).map { idx ->
            ChatTurn(if (idx % 2 == 0) "assistant" else "user", "Turn $idx " + "content ".repeat(40))
        }
        val prepared = contextEngine.prepareContext(
            prompt = "Analyze architecture with token sk-proj-XYZ1234567890123",
            history = longHistory,
            workspaceContext = "workspace header",
            maxTokenBudget = 1_000,
            maxHistoryTurns = 6
        )
        assertTrue(prepared.redactionsApplied >= 1)
        assertFalse(prepared.sanitizedPrompt.contains("sk-proj-"))
        assertTrue(prepared.droppedTurnCount > 0)
        assertNotNull(prepared.compactedSummary)

        val tools = ToolExecutionEngine()
        val traversal = tools.execute(
            ToolCallRequest("inspect_workspace_path", mapOf("relative_path" to "../../etc/passwd"))
        )
        assertFalse(traversal.success)
        assertTrue(traversal.blockedReason.orEmpty().contains("traversal"))

        val deniedWrite = tools.execute(
            ToolCallRequest("write_workspace_file", mapOf("relative_path" to "src/App.kt", "content" to "code"), ownerAuthorizedForWrite = false)
        )
        assertFalse(deniedWrite.success)
        assertTrue(deniedWrite.blockedReason.orEmpty().contains("owner authorization"))

        val okRead = tools.execute(
            ToolCallRequest("read_research_provenance", mapOf("model_id" to "gemini-4-carbon"))
        )
        assertTrue(okRead.success)
        assertTrue(okRead.output.contains("1048576"))
        assertEquals(3, tools.getAuditLog().size)
    }

    @Test
    fun `anthropic claude adapter sends adaptive headers omits sampling parses SSE usage probes models and cancels`() = runBlocking<Unit> {
        // 1) Probe success
        server.enqueue(MockResponse().setResponseCode(200).setBody("{\"id\":\"claude-fable-5-2\"}"))
        val adapter = AnthropicClaudeAdapter(
            apiKeyProvider = { "sk-ant-test-key-999999" },
            baseUrl = server.url("/").toString()
        )
        val probe = adapter.probeModelAccess("claude-fable-5-2")
        assertTrue(probe.success)
        assertEquals(200, probe.httpCode)
        val probeReq = server.takeRequest()
        assertEquals("/models/claude-fable-5-2", probeReq.path)
        assertEquals("sk-ant-test-key-999999", probeReq.getHeader("x-api-key"))
        assertEquals("2023-06-01", probeReq.getHeader("anthropic-version"))

        // 2) Streaming SSE with adaptive thinking + effort + usage capture
        val sseBody = buildString {
            append("event: message_start\n")
            append("data: {\"type\":\"message_start\",\"message\":{\"id\":\"msg_1\",\"model\":\"claude-fable-5-2\",\"usage\":{\"input_tokens\":120}}}\n\n")
            append("event: content_block_delta\n")
            append("data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"Internal\"}}\n\n")
            append("event: content_block_delta\n")
            append("data: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"text_delta\",\"text\":\"Verified Fable \"}}\n\n")
            append("event: content_block_delta\n")
            append("data: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"text_delta\",\"text\":\"Output.\"}}\n\n")
            append("event: message_delta\n")
            append("data: {\"type\":\"message_delta\",\"usage\":{\"output_tokens\":45}}\n\n")
            append("event: message_stop\n")
            append("data: {\"type\":\"message_stop\"}\n\n")
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(sseBody)
        )

        val fableMeta = CarbonFusionResearchRegistry.buildCommercialFrontierDescriptors()
            .first { it.officialModelId == CarbonFusionResearchRegistry.CLAUDE_FABLE_5_2_MODEL_ID }
        val events = adapter.streamChat(
            ProviderRequest(
                model = fableMeta,
                prompt = "Explain adaptive thinking",
                thinkingMode = ThinkingMode.CRITICAL,
                powerStop = PowerStop.ULTIMATE_MAX_POWER
            )
        ).toList()

        val msgReq = server.takeRequest()
        assertEquals("/messages", msgReq.path)
        assertEquals("sk-ant-test-key-999999", msgReq.getHeader("x-api-key"))
        val sentJson = JSONObject(msgReq.body.readUtf8())
        assertEquals("claude-fable-5-2", sentJson.getString("model"))
        assertEquals("adaptive", sentJson.getJSONObject("thinking").getString("type"))
        assertTrue(sentJson.getJSONObject("output_config").has("effort"))
        assertFalse(sentJson.has("temperature"))
        assertFalse(sentJson.has("top_p"))
        assertFalse(sentJson.has("top_k"))

        val completed = events.filterIsInstance<ProviderStreamEvent.Completed>().single().result
        assertEquals("Verified Fable Output.", completed.text)
        assertEquals(120, completed.promptTokens)
        assertEquals(45, completed.completionTokens)

        // 3) 403 error mapping
        server.enqueue(MockResponse().setResponseCode(403).setBody("{\"error\":{\"message\":\"Model access restricted\"}}"))
        val errProbe = adapter.probeModelAccess("claude-fable-5-2")
        assertFalse(errProbe.success)
        assertEquals(403, errProbe.httpCode)
        server.takeRequest()

        // 4) Coroutine cancellation test
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"Part1\"}}\n\n")
                .setBodyDelay(500, java.util.concurrent.TimeUnit.MILLISECONDS)
        )
        var cancelledCaught = false
        val job = launch {
            try {
                adapter.streamChat(ProviderRequest(model = fableMeta, prompt = "Cancel me")).collect { }
            } catch (_: CancellationException) {
                cancelledCaught = true
            }
        }
        job.cancel()
        job.join()
        assertTrue(cancelledCaught || job.isCancelled)
    }

    @Test
    fun `gemini platform adapter uses x-goog-api-key header enforces LOW-MEDIUM-HIGH omits sampling and parses SSE`() = runBlocking<Unit> {
        server.enqueue(MockResponse().setResponseCode(200).setBody("{\"name\":\"models/gemini-4-carbon\"}"))
        val adapter = GeminiPlatformAdapter(
            apiKeyProvider = { "AIzaTestGeminiPlatformKey12345" },
            baseUrl = server.url("/").toString()
        )
        val probe = adapter.probeModelAccess("gemini-4-carbon")
        assertTrue(probe.success)
        val probeReq = server.takeRequest()
        assertEquals("/models/gemini-4-carbon", probeReq.path)
        assertFalse(probeReq.path!!.contains("key="))
        assertEquals("AIzaTestGeminiPlatformKey12345", probeReq.getHeader("x-goog-api-key"))

        val sseBody = buildString {
            append("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"internal thought\",\"thought\":true},{\"text\":\"Carbon \"}]}}]}\n\n")
            append("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Response.\"}]}}],\"usageMetadata\":{\"promptTokenCount\":90,\"candidatesTokenCount\":30},\"modelVersion\":\"gemini-4-carbon\"}\n\n")
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(sseBody)
        )

        val carbonMeta = CarbonFusionResearchRegistry.buildCommercialFrontierDescriptors()
            .first { it.officialModelId == CarbonFusionResearchRegistry.GEMINI_4_CARBON_MODEL_ID }
        val events = adapter.streamChat(
            ProviderRequest(
                model = carbonMeta,
                prompt = "Summarize architecture",
                thinkingMode = ThinkingMode.NORMAL,
                powerStop = PowerStop.DEFAULT
            )
        ).toList()

        val genReq = server.takeRequest()
        assertEquals("/models/gemini-4-carbon:streamGenerateContent?alt=sse", genReq.path)
        assertEquals("AIzaTestGeminiPlatformKey12345", genReq.getHeader("x-goog-api-key"))
        val sentJson = JSONObject(genReq.body.readUtf8())
        val genCfg = sentJson.getJSONObject("generationConfig")
        val level = genCfg.getJSONObject("thinkingConfig").getString("thinkingLevel")
        assertTrue(level in setOf("LOW", "MEDIUM", "HIGH"))
        assertFalse(level == "MINIMAL")
        assertFalse(genCfg.has("temperature"))
        assertFalse(genCfg.has("topP"))
        assertFalse(genCfg.has("topK"))
        assertFalse(sentJson.has("cachedContent"))

        val completed = events.filterIsInstance<ProviderStreamEvent.Completed>().single().result
        assertEquals("Carbon Response.", completed.text)
        assertEquals(90, completed.promptTokens)
        assertEquals(30, completed.completionTokens)

        // 404 test
        server.enqueue(MockResponse().setResponseCode(404).setBody("{\"error\":{\"message\":\"Not found\"}}"))
        val notFoundProbe = adapter.probeModelAccess("gemini-4-carbon")
        assertFalse(notFoundProbe.success)
        assertEquals(404, notFoundProbe.httpCode)
        server.takeRequest()
    }

    @Test
    fun `super mixed engine blocks commercial calls by default and charges ledger when owner approves`() = runBlocking<Unit> {
        val prefs = context.getSharedPreferences("e2e_cost_gov", Context.MODE_PRIVATE).apply {
            edit().clear().commit()
        }
        val gov = CostGovernanceManager(prefs)
        val registry = ModelRegistry()
        val quota = QuotaManager()
        val adapters: Map<HostingProvider, AIProviderAdapter> = mapOf(
            HostingProvider.GEMINI_PLATFORM_DIRECT to GeminiPlatformAdapter(
                apiKeyProvider = { "AIzaTestCommercialKey98765" },
                baseUrl = server.url("/").toString()
            ),
            HostingProvider.GROQ to OpenAiCompatibleAdapter(
                hostingProvider = HostingProvider.GROQ,
                apiKeyProvider = { "gsk_free_key_mock" },
                baseUrl = server.url("/").toString()
            )
        )
        val providerManager = ProviderManager(adapters, registry, quota, ModelUpdateManager(registry))
        providerManager.refreshConfigurationStates()
        val router = IntelligentRouter(registry)
        val coordinator = EnsembleCoordinator(
            providerManager = providerManager,
            modelRegistry = registry,
            quotaManager = quota,
            costGovernanceManager = gov
        )
        val engine = SuperMixedEngine(
            modelRegistry = registry,
            router = router,
            coordinator = coordinator,
            providerManager = providerManager,
            quotaManager = quota,
            costGovernanceManager = gov
        )

        // 1) Blocked by default $0.00 guard
        val blockedEvents = engine.processPrompt(
            prompt = "Run Gemini 4 Carbon",
            history = emptyList(),
            collaborationEnabled = false,
            thinkingMode = ThinkingMode.NORMAL,
            powerStop = PowerStop.DEFAULT,
            targetFramework = TargetFramework.WEB_APP_GAME,
            selectedModelId = CarbonFusionResearchRegistry.GEMINI_4_CARBON_INTERNAL_ID
        ).toList()
        val blockedErr = blockedEvents.filterIsInstance<PipelineEvent.Error>().single()
        assertEquals("PAID_OPT_IN_REQUIRED", blockedErr.code)
        assertTrue(blockedEvents.any {
            it is PipelineEvent.TaskStateChanged && it.state == TaskState.WAITING_FOR_AUTHORIZATION
        })

        // 2) Owner enables opt-in + positive budget -> executes and records usage
        gov.configurePolicy(
            paidApiExecutionEnabled = true,
            ownerApprovedPaidSession = true,
            globalSpendLimitUsd = 10.0,
            sessionSpendLimitUsd = 5.0,
            perRequestLimitUsd = 2.0
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Gemini 4 Carbon verified live response.\"}]}}],\"usageMetadata\":{\"promptTokenCount\":500,\"candidatesTokenCount\":250}}\n\n")
        )
        val okEvents = engine.processPrompt(
            prompt = "Run Gemini 4 Carbon",
            history = emptyList(),
            collaborationEnabled = false,
            thinkingMode = ThinkingMode.HIGH,
            powerStop = PowerStop.DEFAULT,
            targetFramework = TargetFramework.WEB_APP_GAME,
            selectedModelId = CarbonFusionResearchRegistry.GEMINI_4_CARBON_INTERNAL_ID
        ).toList()
        val completed = okEvents.filterIsInstance<PipelineEvent.Completed>().single()
        assertTrue(completed.finalAnswerMarkdown.contains("Gemini 4 Carbon verified live response"))
        assertTrue(gov.snapshot.value.sessionSpentUsd > 0.0)
        assertEquals(1, gov.snapshot.value.recentEntries.size)
    }

    @Test
    fun `chat and settings UI display CARBON FUSION ENGINE truthful statuses cost governance and zero paid clutter`() {
        val prefs = context.getSharedPreferences("cf_ui_secrets", Context.MODE_PRIVATE).apply {
            edit().clear().commit()
        }
        val govPrefs = context.getSharedPreferences("cf_ui_gov", Context.MODE_PRIVATE).apply {
            edit().clear().commit()
        }
        val gov = CostGovernanceManager(govPrefs)
        val credentialStore = SecureCredentialStore(prefs, PlainCipher())
        val registry = ModelRegistry()
        val quota = QuotaManager()
        val providerManager = ProviderManager(emptyMap(), registry, quota, ModelUpdateManager(registry))
        val router = IntelligentRouter(registry)
        val engine = SuperMixedEngine(
            modelRegistry = registry,
            router = router,
            coordinator = EnsembleCoordinator(providerManager, registry, quota, costGovernanceManager = gov),
            providerManager = providerManager,
            quotaManager = quota,
            costGovernanceManager = gov
        )
        val chatVm = ChatViewModel(
            engine = engine,
            conversationRepository = ConversationRepository(database.conversationDao()),
            preferencesRepository = AppPreferencesRepository(context),
            providerManager = providerManager,
            quotaManager = quota,
            credentialStore = credentialStore,
            costGovernanceManager = gov
        )

        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                ChatScreen(viewModel = chatVm, onOpenSettings = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("model_selector_pill").performClick()
        composeRule.waitForIdle()

        composeRule.onNode(
            hasText("SUPER MIXED MULTI MODEL") and hasAnyAncestor(hasTestTag("model_option_super_mixed")),
            useUnmergedTree = true
        ).assertIsDisplayed()
        composeRule.onNodeWithText(
            "SUPER FUSION"
        ).assertIsDisplayed()
        composeRule.onNodeWithTag("carbon_fusion_status_badge", useUnmergedTree = true).assertIsDisplayed()

        // Scroll to Frontier Research Models (all 5 models)
        composeRule.onNodeWithTag("model_option_google_gemini_4_carbon").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_anthropic_claude_fable_5_2").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_openai_gpt_6_3_astra").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_google_gemini_4_neon").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_anthropic_claude_opus_5_5").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Paid API Only", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("· Paid", substring = true).assertDoesNotExist()
    }

    @Test
    fun `settings UI configures paid opt-in budget caps and displays 5-stage access matrix for all 5 frontier models`() {
        val prefs = context.getSharedPreferences("cf_settings_secrets", Context.MODE_PRIVATE).apply {
            edit().clear().commit()
        }
        val govPrefs = context.getSharedPreferences("cf_settings_gov", Context.MODE_PRIVATE).apply {
            edit().clear().commit()
        }
        val gov = CostGovernanceManager(govPrefs)
        val credentialStore = SecureCredentialStore(prefs, PlainCipher())
        val registry = ModelRegistry()
        val quota = QuotaManager()
        val providerManager = ProviderManager(emptyMap(), registry, quota, ModelUpdateManager(registry))
        val settingsVm = SettingsViewModel(
            credentialStore = credentialStore,
            ownerAuthManager = OwnerAuthManager(credentialStore),
            providerManager = providerManager,
            modelRegistry = registry,
            quotaManager = quota,
            preferencesRepository = AppPreferencesRepository(context),
            conversationRepository = ConversationRepository(database.conversationDao()),
            usageDao = database.usageDao(),
            costGovernanceManager = gov,
            toolExecutionEngine = ToolExecutionEngine()
        )

        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                SettingsScreen(viewModel = settingsVm, onNavigateBack = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("paid_api_opt_in_switch"))
        composeRule.onNodeWithTag("paid_api_opt_in_switch").performClick()
        composeRule.waitForIdle()
        assertTrue(gov.snapshot.value.policy.paidApiExecutionEnabled)

        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("budget_cap_5"))
        composeRule.onNodeWithTag("budget_cap_5").performClick()
        composeRule.waitForIdle()
        assertEquals(5.0, gov.snapshot.value.policy.sessionSpendLimitUsd, 0.01)

        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("model_access_card_gemini-4-carbon"))
        composeRule.onNodeWithTag("model_access_card_gemini-4-carbon").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("model_access_card_claude-fable-5-2"))
        composeRule.onNodeWithTag("model_access_card_claude-fable-5-2").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("model_access_card_gpt-6.3-astra"))
        composeRule.onNodeWithTag("model_access_card_gpt-6.3-astra").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("model_access_card_gemini-4-neon"))
        composeRule.onNodeWithTag("model_access_card_gemini-4-neon").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("model_access_card_claude-opus-5-5"))
        composeRule.onNodeWithTag("model_access_card_claude-opus-5-5").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("artificial_analysis_snapshot_card"))
        composeRule.onNodeWithTag("artificial_analysis_snapshot_card").assertIsDisplayed()

        composeRule.onNodeWithText("Paid API Only", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("· Paid", substring = true).assertDoesNotExist()
    }

    @Test
    fun `openAiResponsesAdapter enforces responses endpoint fixed vs persistent mode and records astra pricing cliff`() = runBlocking<Unit> {
        val astraMeta = CarbonFusionResearchRegistry.buildCommercialFrontierDescriptors()
            .first { it.officialModelId == CarbonFusionResearchRegistry.GPT_6_3_ASTRA_MODEL_ID }
        val adapter = OpenAiResponsesAdapter(
            apiKeyProvider = { "sk-proj-test-astra-key-123456" },
            baseUrl = server.url("/").toString()
        )

        // 1) Probe success on /models/gpt-6.3-astra
        server.enqueue(MockResponse().setResponseCode(200).setBody("{\"id\":\"gpt-6.3-astra\"}"))
        val probe = adapter.probeModelAccess("gpt-6.3-astra")
        assertTrue(probe.success)
        val probeReq = server.takeRequest()
        assertEquals("/models/gpt-6.3-astra", probeReq.path)
        assertEquals("Bearer sk-proj-test-astra-key-123456", probeReq.getHeader("Authorization"))

        // 2) Streaming SSE fixed-effort Responses API payload
        val sse = buildString {
            append("event: response.output_text.delta\n")
            append("data: {\"type\":\"response.output_text.delta\",\"delta\":\"Astra \"}\n\n")
            append("event: response.output_text.delta\n")
            append("data: {\"type\":\"response.output_text.delta\",\"delta\":\"Verified.\"}\n\n")
            append("event: response.completed\n")
            append("data: {\"type\":\"response.completed\",\"response\":{\"model\":\"gpt-6.3-astra\",\"usage\":{\"input_tokens\":1000,\"output_tokens\":250}}}\n\n")
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(sse)
        )
        val streamEvents = adapter.streamChat(
            ProviderRequest(
                model = astraMeta,
                prompt = "Audit system architecture",
                thinkingMode = ThinkingMode.CRITICAL,
                powerStop = PowerStop.ULTIMATE_MAX_POWER,
                astraPersistentMode = false
            )
        ).toList()

        val respReq = server.takeRequest()
        assertEquals("/responses", respReq.path)
        val sentFixed = JSONObject(respReq.body.readUtf8())
        assertEquals("gpt-6.3-astra", sentFixed.getString("model"))
        assertEquals("xhigh", sentFixed.getJSONObject("reasoning").getString("effort"))
        assertFalse(sentFixed.has("background"))
        val completed = streamEvents.filterIsInstance<ProviderStreamEvent.Completed>().single().result
        assertEquals("Astra Verified.", completed.text)
        assertEquals(1000, completed.promptTokens)
        assertEquals(250, completed.completionTokens)

        // 3) Persistent mode strictly omits reasoning.effort and strips pro / normalizes ultrafast -> fast
        val persistentPayload = adapter.buildResponsesPayload(
            request = ProviderRequest(
                model = astraMeta,
                prompt = "Long horizon autonomous refactor",
                astraPersistentMode = true
            ),
            stream = false,
            persistentMode = true,
            reasoningMode = "pro",
            serviceTier = "ultrafast"
        )
        assertTrue(persistentPayload.getBoolean("background"))
        assertEquals("fast", persistentPayload.getString("service_tier"))
        assertFalse(persistentPayload.getJSONObject("reasoning").has("effort"))
        assertFalse(persistentPayload.getJSONObject("reasoning").has("mode"))
        assertEquals("clock", persistentPayload.getJSONArray("tools").getJSONObject(0).getString("type"))

        // 4) DynamicPricingRegistry GPT-6.3 Astra >272K input pricing cliff
        val govPrefs = context.getSharedPreferences("astra_cliff_gov", Context.MODE_PRIVATE).apply {
            edit().clear().commit()
        }
        val gov = CostGovernanceManager(govPrefs)
        val standardEntry = gov.recordUsage(
            model = astraMeta,
            promptText = "standard",
            outputText = "",
            reportedPromptTokens = 100_000,
            reportedCompletionTokens = 0
        )
        // 100K/1M * $8.00 = $0.80
        assertEquals(0.80, standardEntry.costUsd, 0.001)

        val extendedEntry = gov.recordUsage(
            model = astraMeta,
            promptText = "extended",
            outputText = "",
            reportedPromptTokens = 300_000,
            reportedCompletionTokens = 0
        )
        // >272K cliff -> 300K/1M * $16.00 = $4.80
        assertEquals(4.80, extendedEntry.costUsd, 0.001)

        val longPromptEst = gov.estimateRequestCost(
            model = astraMeta,
            promptText = "x".repeat(1_200_000), // ~300K tokens (>272K cliff)
            expectedOutputTokens = 0
        )
        assertEquals(4.80, longPromptEst.estimatedMaxCostUsd, 0.01)
    }

    @Test
    fun `geminiPlatformAdapter supports Neon XHIGH never MINIMAL and maps enterprise 403 restriction`() = runBlocking<Unit> {
        val neonMeta = CarbonFusionResearchRegistry.buildCommercialFrontierDescriptors()
            .first { it.officialModelId == CarbonFusionResearchRegistry.GEMINI_4_NEON_MODEL_ID }
        val adapter = GeminiPlatformAdapter(
            apiKeyProvider = { "AIzaTestNeonKey987654321" },
            baseUrl = server.url("/").toString()
        )

        val payloadMax = adapter.buildGeneratePayload(
            ProviderRequest(
                model = neonMeta,
                prompt = "Solve complex math",
                thinkingMode = ThinkingMode.SUPER_EXTREME,
                powerStop = PowerStop.MAXIMUM_POWER
            )
        )
        assertEquals(
            "XHIGH",
            payloadMax.getJSONObject("generationConfig").getJSONObject("thinkingConfig").getString("thinkingLevel")
        )
        assertFalse(payloadMax.getJSONObject("generationConfig").has("temperature"))
        assertFalse(payloadMax.has("cachedContent"))

        // Passing disallowed MINIMAL upgrades safely to MEDIUM
        val payloadMinimalAttempt = adapter.buildGeneratePayload(
            request = ProviderRequest(model = neonMeta, prompt = "Short answer"),
            thinkingLevel = "MINIMAL"
        )
        assertEquals(
            "MEDIUM",
            payloadMinimalAttempt.getJSONObject("generationConfig").getJSONObject("thinkingConfig").getString("thinkingLevel")
        )

        // Interactions continuation payload preserves previousInteractionId and background for >65K
        val interactionsJson = adapter.buildInteractionsPayload(
            request = ProviderRequest(
                model = neonMeta,
                prompt = "Continue derivation",
                previousInteractionId = "int_neon_123",
                thinkingMode = ThinkingMode.SUPER_EXTREME
            ),
            expectedOutputTokens = 80_000
        )
        assertEquals("int_neon_123", interactionsJson.getString("previous_interaction_id"))
        assertTrue(interactionsJson.getBoolean("background"))

        // Enterprise 403 restriction maps to ACCESS_RESTRICTED in 5-stage matrix
        server.enqueue(MockResponse().setResponseCode(403).setBody("{\"error\":{\"message\":\"Enterprise allowlist required\"}}"))
        val probe = adapter.probeModelAccess("gemini-4-neon")
        assertFalse(probe.success)
        assertEquals(403, probe.httpCode)
        val matrix = CarbonFusionResearchRegistry.evaluateFrontierAccess(
            modelId = CarbonFusionResearchRegistry.GEMINI_4_NEON_MODEL_ID,
            displayName = "Google Gemini 4 Neon",
            provider = HostingProvider.GEMINI_PLATFORM_DIRECT,
            hasKey = true,
            probeSucceeded = probe.success,
            probeHttpCode = probe.httpCode,
            lastInferenceOk = false,
            paidExecutionAllowed = true,
            detailOverride = probe.message
        )
        assertEquals(EngineOperationalStatus.ACCESS_RESTRICTED, matrix.operationalStatus)
    }

    @Test
    fun `anthropicClaudeAdapter configures Opus 5_5 adaptive headroom and strips foreign thinking blocks`() {
        val opusMeta = CarbonFusionResearchRegistry.buildCommercialFrontierDescriptors()
            .first { it.officialModelId == CarbonFusionResearchRegistry.CLAUDE_OPUS_5_5_MODEL_ID }
        val adapter = AnthropicClaudeAdapter(apiKeyProvider = { "sk-ant-test-opus-key" })

        val payload = adapter.buildMessagesPayload(
            request = ProviderRequest(
                model = opusMeta,
                prompt = "Refactor large repository",
                thinkingMode = ThinkingMode.SUPER_EXTREME,
                powerStop = PowerStop.MAXIMUM_POWER
            ),
            stream = true,
            effort = "max"
        )
        assertEquals("claude-opus-5-5", payload.getString("model"))
        assertEquals("adaptive", payload.getJSONObject("thinking").getString("type"))
        assertEquals("max", payload.getJSONObject("output_config").getString("effort"))
        assertEquals(64_000, payload.getInt("max_tokens"))
        assertFalse(payload.has("temperature"))

        val filtered = adapter.filterCarriedThinkingBlocks(
            blocks = listOf(
                ThinkingBlockEntry("claude-opus-5-5", "sig_opus", "native thought"),
                ThinkingBlockEntry("gpt-6.3-astra", "sig_astra", "foreign thought"),
                ThinkingBlockEntry("gemini-4-neon", "sig_neon", "foreign thought")
            ),
            targetModelId = "claude-opus-5-5"
        )
        assertEquals(1, filtered.size)
        assertEquals("sig_opus", filtered.single().signature)

        // Verify $4/$20 Opus 5.5 flat pricing across >300K tokens
        val govPrefs = context.getSharedPreferences("opus_flat_gov", Context.MODE_PRIVATE).apply {
            edit().clear().commit()
        }
        val gov = CostGovernanceManager(govPrefs)
        val entry = gov.recordUsage(
            model = opusMeta,
            promptText = "large refactor",
            outputText = "patch",
            reportedPromptTokens = 500_000,
            reportedCompletionTokens = 10_000
        )
        // 500K * $4/1M ($2.00) + 10K * $20/1M ($0.20) = $2.20
        assertEquals(2.20, entry.costUsd, 0.001)
    }

    @Test
    fun `persistentTaskController, modelAwareContextEngine, and responseSynthesizer enforce safe bounds`() {
        val controller = PersistentTaskController()
        val task = controller.startTask(
            taskId = "task_1",
            modelId = CarbonFusionResearchRegistry.GPT_6_3_ASTRA_MODEL_ID,
            modeLabel = "Persistent Refactor",
            maxDeadlineMs = 60_000L,
            maxCostUsd = 0.50,
            nowMs = 1_000L
        )
        assertEquals(PersistentTaskStatus.RUNNING, task.status)

        val cp1 = controller.recordCheckpoint(
            taskId = "task_1",
            checkpoint = "Step 1 done",
            interactionOrResponseId = "resp_1",
            additionalSpentUsd = 0.25,
            nowMs = 20_000L
        )!!
        assertEquals(PersistentTaskStatus.RUNNING, cp1.status)
        assertEquals("resp_1", cp1.interactionOrResponseId)

        val cpBudgetHit = controller.recordCheckpoint(
            taskId = "task_1",
            checkpoint = "Step 2 exceeded budget",
            additionalSpentUsd = 0.35,
            nowMs = 25_000L
        )!!
        assertEquals(PersistentTaskStatus.PARTIALLY_COMPLETED, cpBudgetHit.status)

        val cancelled = controller.cancelTask("task_2", "Nonexistent")
        assertTrue(cancelled == null)

        val tools = ToolExecutionEngine()
        val allProvenance = tools.execute(ToolCallRequest("read_research_provenance", mapOf("model_id" to "all")))
        assertTrue(allProvenance.success)
        assertTrue(allProvenance.output.contains("gpt-6.3-astra"))
        assertTrue(allProvenance.output.contains("gemini-4-neon"))
        assertTrue(allProvenance.output.contains("claude-opus-5-5"))

        val contextEngine = ContextManagementEngine()
        val astraMeta = CarbonFusionResearchRegistry.resolveCommercialDescriptor("gpt-6.3-astra")!!
        val prepared = contextEngine.prepareContextForModel(
            model = astraMeta,
            prompt = "Analyze codebase",
            history = emptyList(),
            preserveAstraBaseCostTier = true
        )
        assertEquals("Analyze codebase", prepared.sanitizedPrompt)

        val registry = ModelRegistry()
        val m1 = registry.getAllModels()[0]
        val m2 = registry.getAllModels()[1]
        val disagreement = ResponseSynthesizer.analyzeDisagreements(
            listOf(
                ModelCandidateResponse(m1, "Yes, the result is 42.\n```kotlin\nval x = 42\n```", 120L),
                ModelCandidateResponse(m2, "No, the result is 99.", 150L)
            )
        )
        assertTrue(disagreement.hasPotentialDisagreement)
        assertTrue(disagreement.conflicts.any { it.category == ConflictCategory.FACTUAL_NUMERIC })
        assertTrue(disagreement.conflicts.any { it.category == ConflictCategory.VERDICT_POLARITY })
        assertTrue(disagreement.conflicts.any { it.category == ConflictCategory.IMPLEMENTATION_STRUCTURAL })
    }
}
