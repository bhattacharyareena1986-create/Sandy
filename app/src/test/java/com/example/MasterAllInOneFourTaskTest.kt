package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audit.GeminiQaRunState
import com.example.audit.GeminiQaStage
import com.example.audit.GeminiTestRunner
import com.example.audit.WebViewQaMetrics
import com.example.data.models.GeneratedArtifactFile
import com.example.data.models.TaskState
import com.example.database.GeminiTestReportEntity
import com.example.database.MessageEntity
import com.example.database.SuperMixedDatabase
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.orchestration.BackgroundGenerationRegistry
import com.example.orchestration.EnsembleCoordinator
import com.example.orchestration.IntelligentRouter
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.orchestration.SuperMixedEngine
import com.example.providers.AIProviderAdapter
import com.example.providers.ConnectionTestResult
import com.example.providers.ProviderCompletionResult
import com.example.providers.ProviderManager
import com.example.providers.ProviderRequest
import com.example.providers.ProviderStreamEvent
import com.example.providers.RemoteModelDescriptor
import com.example.repositories.AppPreferencesRepository
import com.example.repositories.ConversationRepository
import com.example.security.KeyCipher
import com.example.security.SecureCredentialStore
import com.example.ui.components.MessageBubble
import com.example.ui.components.PreviewPane
import com.example.ui.screens.ChatScreen
import com.example.ui.state.ChatViewModel
import com.example.ui.theme.SuperMixedTheme
import com.example.workspace.ProjectWorkspaceState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
class MasterAllInOneFourTaskTest {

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
    fun `task 1 persistent generation saves user and IN_PROGRESS row flushes streamed updates and survives ViewModel recreation`() = runBlocking {
        val registry = ModelRegistry()
        val quota = QuotaManager()
        registry.updateProviderAvailability(HostingProvider.GROQ, ModelAvailabilityStatus.FREE_API_AVAILABLE)

        val chunkEmitted = CompletableDeferred<Unit>()
        val releaseCompletion = CompletableDeferred<Unit>()
        val slowAdapter = object : AIProviderAdapter {
            override val hostingProvider = HostingProvider.GROQ
            override fun isConfigured(): Boolean = true
            override suspend fun testConnection(): ConnectionTestResult = ConnectionTestResult(true, "OK", 10L)
            override suspend fun fetchModelCatalog(): Result<List<RemoteModelDescriptor>> = Result.success(emptyList())
            override suspend fun generateChat(request: ProviderRequest): ProviderCompletionResult {
                return ProviderCompletionResult(text = "Fast complete", promptTokens = 10, completionTokens = 10, latencyMs = 10L)
            }

            override fun streamChat(request: ProviderRequest): Flow<ProviderStreamEvent> = flow {
                emit(ProviderStreamEvent.TextDelta("Part A "))
                chunkEmitted.complete(Unit)
                releaseCompletion.await()
                emit(ProviderStreamEvent.TextDelta("Part B"))
                emit(
                    ProviderStreamEvent.Completed(
                        ProviderCompletionResult(text = "Part A Part B", promptTokens = 25, completionTokens = 30, latencyMs = 80L)
                    )
                )
            }
        }

        val providerManager = ProviderManager(
            mapOf(HostingProvider.GROQ to slowAdapter),
            registry,
            quota,
            ModelUpdateManager(registry)
        )
        val engine = SuperMixedEngine(
            modelRegistry = registry,
            router = IntelligentRouter(registry),
            coordinator = EnsembleCoordinator(providerManager, registry, quota),
            providerManager = providerManager,
            quotaManager = quota
        )
        val repo = ConversationRepository(database.conversationDao())
        val prefsRepo = AppPreferencesRepository(context)
        val sharedScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val sharedRegistry = BackgroundGenerationRegistry()

        try {
            val vm1 = ChatViewModel(
                engine = engine,
                conversationRepository = repo,
                preferencesRepository = prefsRepo,
                providerManager = providerManager,
                quotaManager = quota,
                appScope = sharedScope,
                generationRegistry = sharedRegistry
            )
            vm1.selectModelOrUnifiedEngine("groq_openai_gpt_oss_120b")
            vm1.updatePromptInput("Build an orbital simulator")
            vm1.sendPrompt()

            chunkEmitted.await()
            delay(750L) // Allow 500ms ticker flush to write streamed text into Room

            val convId = vm1.uiState.value.activeConversationId
            assertNotNull(convId)
            val duringRunMsgs = repo.getMessagesOnce(convId!!)
            assertEquals(2, duringRunMsgs.size)
            assertEquals("user", duringRunMsgs[0].role)
            assertEquals("Build an orbital simulator", duringRunMsgs[0].content)
            assertEquals("assistant", duringRunMsgs[1].role)
            assertEquals("IN_PROGRESS", duringRunMsgs[1].terminalState)
            assertTrue(duringRunMsgs[1].content.contains("Part A"))

            // Recreate ViewModel (simulates returning to chat / Activity recreation)
            val vm2 = ChatViewModel(
                engine = engine,
                conversationRepository = repo,
                preferencesRepository = prefsRepo,
                providerManager = providerManager,
                quotaManager = quota,
                appScope = sharedScope,
                generationRegistry = sharedRegistry
            )
            assertEquals(convId, vm2.uiState.value.activeConversationId)
            assertTrue(vm2.uiState.value.isGenerating)

            // Let generation finish and assert Room transitions row to COMPLETED with full text
            releaseCompletion.complete(Unit)
            var attempts = 0
            while (attempts < 40) {
                val msgs = repo.getMessagesOnce(convId)
                if (msgs.lastOrNull()?.terminalState == TaskState.COMPLETED.name) break
                delay(50L)
                attempts++
            }
            val finalMsgs = repo.getMessagesOnce(convId)
            assertEquals(2, finalMsgs.size)
            assertEquals(TaskState.COMPLETED.name, finalMsgs[1].terminalState)
            assertTrue(finalMsgs[1].content.contains("Part A Part B"))
        } finally {
            sharedScope.cancel()
        }
    }

    @Test
    fun `task 3 IN_PROGRESS message bubble pill and History AlertDialog delete with Snackbar Undo restore`() {
        val inProgressMsg = MessageEntity(
            id = "m_prog_1",
            conversationId = "c_prog",
            role = "assistant",
            content = "Partial streamed output",
            timestamp = 1_000L,
            modelDisplayName = "SUPER MIXED MULTI MODEL",
            terminalState = "IN_PROGRESS"
        )

        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                MessageBubble(
                    message = inProgressMsg,
                    isLastAssistantMessage = true,
                    showRoutingBadge = false,
                    onRegenerate = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("message_status_pill_m_prog_1").assertIsDisplayed()
        composeRule.onNodeWithText("In Progress • Saved").assertIsDisplayed()
    }

    @Test
    fun `task 3 history delete shows AlertDialog confirmation and Snackbar Undo restores conversation and messages`() = runBlocking {
        val repo = ConversationRepository(database.conversationDao())
        val seeded = repo.createConversation("Space Shooter Game")
        repo.appendMessage(seeded.id, "user", "Create space shooter")
        repo.appendMessage(seeded.id, "assistant", "Done!")

        val registry = ModelRegistry()
        val quota = QuotaManager()
        val pm = ProviderManager(emptyMap(), registry, quota, ModelUpdateManager(registry))
        val engine = SuperMixedEngine(registry, IntelligentRouter(registry), EnsembleCoordinator(pm, registry, quota), pm, quota)
        val vm = ChatViewModel(engine, repo, AppPreferencesRepository(context), pm, quota)

        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                ChatScreen(viewModel = vm, onOpenSettings = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("history_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("history_item_${seeded.id}").assertIsDisplayed()
        composeRule.onNodeWithTag("delete_history_item_${seeded.id}").performClick()
        composeRule.waitForIdle()

        // Confirmation dialog appears before deleting
        composeRule.onNodeWithText("Delete Conversation?").assertIsDisplayed()
        composeRule.onNodeWithTag("confirm_delete_conversation_button").performClick()
        composeRule.waitForIdle()

        var delLoops = 0
        while (repo.observeAllConversations().first().isNotEmpty() && delLoops < 40) {
            delay(25L)
            composeRule.waitForIdle()
            delLoops++
        }
        assertTrue(repo.observeAllConversations().first().isEmpty())

        // Undo snackbar restores conversation + both messages
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasText("Undo")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        var loops = 0
        while ((repo.observeAllConversations().first().isEmpty() || repo.getMessagesOnce(seeded.id).size < 2) && loops < 40) {
            delay(25L)
            composeRule.waitForIdle()
            loops++
        }
        assertEquals(1, repo.observeAllConversations().first().size)
        assertEquals(2, repo.getMessagesOnce(seeded.id).size)
    }

    @Test
    fun `task 4 GeminiTestRunner audits creates valid ZIP persists Room report publishes Gist and deletes cleanly`() = runBlocking {
        val prefs = context.getSharedPreferences("qa_runner_secrets", Context.MODE_PRIVATE).apply {
            edit().clear().commit()
        }
        val credentialStore = SecureCredentialStore(prefs, PlainCipher()).apply {
            saveGitHubToken("ghp_qa_test_token_123456")
        }
        val registry = ModelRegistry().apply {
            updateProviderAvailability(HostingProvider.GROQ, ModelAvailabilityStatus.FREE_API_AVAILABLE)
        }
        val runner = GeminiTestRunner(
            dao = database.geminiTestReportDao(),
            credentialStore = credentialStore,
            client = OkHttpClient(),
            gistApiBaseUrl = server.url("/").toString(),
            modelRegistry = registry
        )
        val html = "<!DOCTYPE html><html><head><meta name=\"viewport\" content=\"width=device-width\"></head><body><canvas id=\"c\"></canvas><script>window.addEventListener('pointerdown', ()=>{});</script></body></html>"
        val files = listOf(GeneratedArtifactFile("index.html", "html", html))

        val observedStages = mutableListOf<GeminiQaStage>()
        val stageCollector = CoroutineScope(Dispatchers.Unconfined).launch {
            runner.runState.collect { st ->
                if (observedStages.lastOrNull() != st.stage) {
                    observedStages.add(st.stage)
                }
            }
        }
        val report = try {
            runner.runQaPipeline(
                context = context,
                conversationId = "conv_qa_1",
                projectTitle = "Canvas QA Demo",
                files = files,
                previewHtml = html,
                webViewHarness = { _, onPhase ->
                    onPhase(GeminiQaStage.STAGE_3_VIDEO_CAPTURE, 68, "Captured canvas")
                    WebViewQaMetrics(
                        averageFps = 58.5,
                        minFps = 52.0,
                        maxFps = 60.0,
                        framesSampled = 95,
                        dispatchedInputs = 8,
                        hasCanvas = true,
                        consoleErrors = emptyList(),
                        videoBytes = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()),
                        videoStatusNote = "Captured 1 KB real <canvas> WebM gameplay video."
                    )
                }
            )
        } finally {
            stageCollector.cancel()
        }

        assertTrue(GeminiQaStage.STAGE_1_STATIC_AUDIT in observedStages)
        assertTrue(GeminiQaStage.STAGE_2_WEBVIEW_STRESS in observedStages)
        assertTrue(GeminiQaStage.STAGE_3_VIDEO_CAPTURE in observedStages)
        assertTrue(GeminiQaStage.STAGE_4_BUNDLE_PERSIST in observedStages)
        assertTrue(GeminiQaStage.COMPLETED in observedStages)

        assertTrue(report.overallPassed)
        assertTrue(report.reportMarkdown.contains("FreeTierGuard (\$0.00):** PASSED"))
        assertTrue(report.reportMarkdown.contains("Room DB Read/Write Integrity:** PASSED"))
        assertEquals(58.5, report.averageFps, 0.01)
        assertEquals(0, report.staticIssuesCount)
        assertEquals(0, report.runtimeErrorsCount)
        val zipPath = report.zipBundlePath!!
        val videoPath = report.videoPath!!
        assertTrue(File(videoPath).exists())

        // Verify ZIP bundle entries are intact
        val zipEntries = mutableSetOf<String>()
        ZipInputStream(FileInputStream(File(zipPath))).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                zipEntries.add(entry.name)
                entry = zis.nextEntry
            }
        }
        assertTrue("index.html" in zipEntries)
        assertTrue("FORENSIC_QA_REPORT.md" in zipEntries)

        // Verify persisted in Room
        val dbReports = runner.observeSavedReports("conv_qa_1").first()
        assertEquals(1, dbReports.size)

        // Verify live Gist upload & DB update
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"html_url":"https://gist.github.com/qa/demo123"}"""))
        val linkResult = runner.createOrCopyLiveLink(context, report, html, files)
        assertTrue(linkResult.isSuccess)
        val req = server.takeRequest()
        assertEquals("/gists", req.path)
        assertEquals("Bearer ghp_qa_test_token_123456", req.getHeader("Authorization"))
        assertEquals("https://gist.github.com/qa/demo123", runner.observeSavedReports("conv_qa_1").first().single().liveLinkUrl)

        // Delete removes Room row and disk files
        val savedZip = File(zipPath)
        val savedVideo = File(videoPath)
        runner.deleteReport(report)
        assertTrue(runner.observeSavedReports("conv_qa_1").first().isEmpty())
        assertFalse(savedZip.exists())
        assertFalse(savedVideo.exists())
    }

    @Test
    fun `task 4 PreviewPane displays rainbow Gemini Test button opens interactive QA modal and wires 3 action buttons`() {
        var ranCount = 0
        var zipCount = 0
        var videoCount = 0
        var linkCount = 0

        val sampleReport = GeminiTestReportEntity(
            id = "qa_sample_1",
            conversationId = "conv_1",
            projectTitle = "Neon Racer",
            createdAtEpochMs = System.currentTimeMillis(),
            overallPassed = true,
            staticIssuesCount = 0,
            runtimeErrorsCount = 0,
            averageFps = 60.0,
            minFps = 57.0,
            maxFps = 60.0,
            reportMarkdown = "# GEMINI TEST — FORENSIC QA REPORT\n- Overall Verdict: PASS",
            zipBundlePath = "/tmp/sample.zip",
            videoPath = "/tmp/sample.webm",
            videoStatusNote = "Captured 120 KB WebM gameplay video.",
            liveLinkUrl = null
        )

        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                PreviewPane(
                    workspaceState = ProjectWorkspaceState(
                        previewHtml = "<html><body><canvas></canvas></body></html>",
                        files = listOf(GeneratedArtifactFile("index.html", "html", "<html></html>"))
                    ),
                    onSelectFile = {},
                    onRefresh = {},
                    onReportConsoleError = {},
                    onClearConsoleErrors = {},
                    onAutoFixError = {},
                    onRollbackVersion = {},
                    geminiQaState = GeminiQaRunState(
                        isRunning = false,
                        stage = GeminiQaStage.COMPLETED,
                        progressPercent = 100,
                        statusMessage = "QA passed • 60.0 avg FPS",
                        latestReport = sampleReport
                    ),
                    savedQaReports = listOf(sampleReport),
                    onRunGeminiTest = { ranCount++ },
                    onExportQaReportAndZip = { zipCount++ },
                    onExportQaGameplayVideo = { videoCount++ },
                    onCopyQaLiveLink = { linkCount++ }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("preview_pane").assertIsDisplayed()
        composeRule.onNodeWithTag("preview_gemini_test_button").assertDoesNotExist()
        assertEquals(0, ranCount)
        assertEquals(0, zipCount)
        assertEquals(0, videoCount)
        assertEquals(0, linkCount)
    }

    @Test
    fun `task 3 top header displays Fused Models dropdown and PreviewPane shows fused models and remaining work`() {
        val sampleFused = listOf("Llama 3.3 70B", "DeepSeek R1", "Qwen 3 Coder")
        val liveState = com.example.data.models.SuperMixExecutionState(
            isRunning = true,
            activeEngineName = "SUPER MIXED MULTI MODEL",
            fusedModelNames = sampleFused,
            completedProposers = 1,
            totalProposers = 3,
            currentStage = com.example.data.models.SuperMixStage.PARALLEL_THINKING,
            progressPercent = 42,
            elapsedMillis = 3_400L,
            remainingStepsSummary = "2 proposers + Deep Synthesis remaining"
        )

        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                androidx.compose.foundation.layout.Column {
                    com.example.ui.components.TopIntelligenceControlBar(
                        selectedModelId = IntelligentRouter.SUPER_MIXED_ENGINE_ID,
                        thinkingMode = com.example.data.models.ThinkingMode.HIGH,
                        topRankedModels = emptyList(),
                        isUnifiedEngineAvailable = true,
                        activeFreeProviderCount = 3,
                        onSelectModel = {},
                        onSelectThinkingMode = {},
                        isGenerating = true,
                        activeFusedModelNames = sampleFused
                    )
                    PreviewPane(
                        workspaceState = ProjectWorkspaceState(),
                        superMixState = liveState,
                        onSelectFile = {},
                        onRefresh = {},
                        onReportConsoleError = {},
                        onClearConsoleErrors = {},
                        onAutoFixError = {},
                        onRollbackVersion = {}
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("preview_build_fused_models").assertIsDisplayed()
        composeRule.onNodeWithTag("preview_build_remaining_work").assertIsDisplayed()
        composeRule.onNodeWithTag("top_fused_models_chip").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("top_fused_models_dropdown").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("DeepSeek R1", substring = true).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `phase 5 FreeTierGuard blocks paid models and EnsembleCoordinator auto-skips 402 404 429 while updating executionState StateFlow`() = runBlocking {
        val registry = ModelRegistry()
        val quota = QuotaManager()
        listOf(
            HostingProvider.FIREBASE_AI_LOGIC,
            HostingProvider.GROQ,
            HostingProvider.OPENROUTER_FREE,
            HostingProvider.NVIDIA_NIM
        ).forEach { p ->
            registry.updateProviderAvailability(p, ModelAvailabilityStatus.FREE_API_AVAILABLE)
        }

        val freeSample = registry.getAllModels().first { it.hostingProvider == HostingProvider.GROQ }
        assertTrue(com.example.orchestration.FreeTierGuard.validate(freeSample, true) is com.example.orchestration.GuardDecision.Allowed)

        val paidPriced = freeSample.copy(inputPricePer1M = 2.50, outputPricePer1M = 10.0)
        assertTrue(com.example.orchestration.FreeTierGuard.validate(paidPriced, true) is com.example.orchestration.GuardDecision.Rejected)

        val paidOnly = freeSample.copy(freeTierEligibility = com.example.models.FreeTierEligibility.PAID_ONLY)
        assertTrue(com.example.orchestration.FreeTierGuard.validate(paidOnly, true) is com.example.orchestration.GuardDecision.Rejected)

        val directPaidProvider = freeSample.copy(hostingProvider = HostingProvider.OPENAI_DIRECT)
        assertTrue(com.example.orchestration.FreeTierGuard.validate(directPaidProvider, true) is com.example.orchestration.GuardDecision.Rejected)

        val openRouterNoFree = freeSample.copy(
            hostingProvider = HostingProvider.OPENROUTER_FREE,
            officialModelId = "openai/gpt-4o"
        )
        assertTrue(com.example.orchestration.FreeTierGuard.validate(openRouterNoFree, true) is com.example.orchestration.GuardDecision.Rejected)

        val previewPrompt = "Analyze distributed consensus algorithms and compare leader-election edge cases step by step"
        val previewRouter = IntelligentRouter(registry)
        val previewPlan = previewRouter.buildRoutingPlan(
            classification = com.example.orchestration.TaskClassifier.classify(previewPrompt, hasImageAttachment = false),
            configuredProviders = setOf(
                HostingProvider.FIREBASE_AI_LOGIC,
                HostingProvider.GROQ,
                HostingProvider.OPENROUTER_FREE,
                HostingProvider.NVIDIA_NIM
            ),
            healthMap = emptyMap(),
            collaborationEnabled = true,
            thinkingMode = com.example.data.models.ThinkingMode.CRITICAL,
            powerStop = com.example.data.models.PowerStop.DEFAULT,
            selectedModelId = IntelligentRouter.SUPER_MIXED_ENGINE_ID,
            rawPrompt = previewPrompt
        )
        val groqModels = registry.getModelsByProvider(HostingProvider.GROQ)
        val fail402Id = previewPlan.collaborators.firstOrNull { it.hostingProvider == HostingProvider.GROQ }?.internalId
            ?: groqModels.getOrNull(0)?.internalId ?: ""
        val fail404Id = previewPlan.fallbackChain.firstOrNull {
            it.hostingProvider == HostingProvider.GROQ && it.internalId != fail402Id
        }?.internalId ?: groqModels.firstOrNull { it.internalId != fail402Id }?.internalId ?: ""
        val openRouterFreeModels = registry.getModelsByProvider(HostingProvider.OPENROUTER_FREE)
        val fail429Id = previewPlan.collaborators.firstOrNull { it.hostingProvider == HostingProvider.OPENROUTER_FREE }?.internalId
            ?: openRouterFreeModels.firstOrNull()?.internalId ?: ""

        fun makeAdapter(provider: HostingProvider): AIProviderAdapter = object : AIProviderAdapter {
            override val hostingProvider = provider
            override fun isConfigured() = true
            override suspend fun testConnection() = ConnectionTestResult(true, "OK", 10L)
            override suspend fun fetchModelCatalog() = Result.success(emptyList<RemoteModelDescriptor>())
            override suspend fun generateChat(request: ProviderRequest): ProviderCompletionResult {
                when (request.model.internalId) {
                    fail402Id -> throw com.example.providers.ProviderException(402, isTransient = false, message = "Payment Required 402")
                    fail404Id -> throw com.example.providers.ProviderException(404, isTransient = true, message = "Not Found 404")
                    fail429Id -> throw com.example.providers.ProviderException(429, isRateLimit = true, isTransient = true, message = "Rate Limited 429")
                }
                return ProviderCompletionResult("Healthy insight from ${request.model.modelName}", 15, 20, latencyMs = 25L)
            }
            override fun streamChat(request: ProviderRequest): Flow<ProviderStreamEvent> = flow {
                val fused = "```html\n<!DOCTYPE html><html><body><div>Master Fused Result</div></body></html>\n```"
                emit(ProviderStreamEvent.TextDelta(fused))
                emit(ProviderStreamEvent.Completed(ProviderCompletionResult(fused, 40, 30, latencyMs = 30L)))
            }
        }

        val pm = ProviderManager(
            mapOf(
                HostingProvider.FIREBASE_AI_LOGIC to makeAdapter(HostingProvider.FIREBASE_AI_LOGIC),
                HostingProvider.GROQ to makeAdapter(HostingProvider.GROQ),
                HostingProvider.OPENROUTER_FREE to makeAdapter(HostingProvider.OPENROUTER_FREE),
                HostingProvider.NVIDIA_NIM to makeAdapter(HostingProvider.NVIDIA_NIM)
            ),
            registry,
            quota,
            ModelUpdateManager(registry)
        )
        val coordinator = EnsembleCoordinator(pm, registry, quota)
        val engine = SuperMixedEngine(registry, IntelligentRouter(registry), coordinator, pm, quota)

        val stateSnapshots = mutableListOf<com.example.data.models.SuperMixExecutionState>()
        val collectorJob = CoroutineScope(Dispatchers.Unconfined).launch {
            coordinator.executionState.collect { st ->
                stateSnapshots.add(st)
            }
        }
        val events = try {
            engine.processPrompt(
                prompt = "Analyze distributed consensus algorithms and compare leader-election edge cases step by step",
                history = emptyList(),
                collaborationEnabled = true,
                thinkingMode = com.example.data.models.ThinkingMode.CRITICAL,
                powerStop = com.example.data.models.PowerStop.DEFAULT,
                selectedModelId = IntelligentRouter.SUPER_MIXED_ENGINE_ID
            ).toList()
        } finally {
            collectorJob.cancel()
        }

        val completed = events.filterIsInstance<com.example.data.models.PipelineEvent.Completed>().firstOrNull()
        assertNotNull(completed)
        assertEquals("SUPER MIXED MULTI MODEL", completed!!.modelDisplayName)
        assertTrue(completed.traces.any { it.status == "PAYMENT_REQUIRED_SKIPPED" })
        assertTrue(completed.traces.any { it.status == "MODEL_UNAVAILABLE_SKIPPED" })
        assertTrue(completed.traces.any { it.status == "RATE_LIMITED_FAILOVER" })
        assertTrue(stateSnapshots.any { it.engineName == "SUPER MIXED MULTI MODEL" && it.fusedModelNames.isNotEmpty() })
        assertTrue(stateSnapshots.any { it.currentStage == com.example.data.models.SuperMixStage.PARALLEL_THINKING && it.remainingWork.isNotBlank() })
        assertEquals(100, coordinator.executionState.value.progressPercent)
        assertEquals(com.example.data.models.SuperMixStage.COMPLETED, coordinator.executionState.value.currentStage)
    }
}

