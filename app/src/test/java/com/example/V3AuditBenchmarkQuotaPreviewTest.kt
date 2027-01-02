package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.audit.APIRequestInspector
import com.example.audit.AuditCapability
import com.example.audit.CapabilityExecutionVerifier
import com.example.audit.ModelCapabilityManager
import com.example.benchmark.ModelBenchmarkEngine
import com.example.benchmark.ModelPerformanceEvaluator
import com.example.data.models.CapabilityStatus
import com.example.data.models.GeneratedArtifactFile
import com.example.data.models.PowerStop
import com.example.data.models.QuotaExhaustionType
import com.example.data.models.ThinkingMode
import com.example.database.SuperMixedDatabase
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.providers.AIProviderAdapter
import com.example.providers.OpenAiCompatibleAdapter
import com.example.providers.ProviderManager
import com.example.quota.DeferredModelExecutionQueue
import com.example.quota.ProviderRateLimitMonitor
import com.example.quota.QuotaRecoveryManager
import com.example.quota.QuotaRecoveryRuntimeBridge
import com.example.quota.QuotaRecoveryWorker
import com.example.quota.WorkManagerQuotaResetScheduler
import com.example.research.GitHubImportService
import com.example.research.SuperMixedResearchEngine
import com.example.thinking.NativeThinkingAdapter
import com.example.workspace.GeneratedCodeValidator
import com.example.workspace.ProjectVersionManager
import com.example.workspace.ProjectWorkspaceManager
import com.google.firebase.ai.type.ThinkingLevel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class V3AuditBenchmarkQuotaPreviewTest {

    private lateinit var context: Context
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `native thinking adapter enforces model-specific thinkingLevel reasoning_effort groq parsed and power compounding`() {
        val registry = ModelRegistry()

        // Gemini 2.5 Pro supports LOW/MEDIUM/HIGH (never MINIMAL even in NORMAL + DEFAULT)
        val geminiPro = registry.getModelById("firebase_gemini_2_5_pro")!!
        val proNormal = NativeThinkingAdapter.resolveForModel(geminiPro, ThinkingMode.NORMAL, PowerStop.DEFAULT)
        assertEquals(ThinkingLevel.LOW, proNormal.firebaseThinkingLevel)

        val proExtreme = NativeThinkingAdapter.resolveForModel(geminiPro, ThinkingMode.SUPER_EXTREME, PowerStop.ULTIMATE_MAX_POWER)
        assertEquals(ThinkingLevel.HIGH, proExtreme.firebaseThinkingLevel)

        // Gemini 2.5 Flash-Lite supports MINIMAL on NORMAL + DEFAULT
        val flashLite = registry.getModelById("firebase_gemini_2_5_flash_lite")!!
        val liteNormal = NativeThinkingAdapter.resolveForModel(flashLite, ThinkingMode.NORMAL, PowerStop.DEFAULT)
        assertEquals(ThinkingLevel.MINIMAL, liteNormal.firebaseThinkingLevel)

        // Non-reasoning Cerebras Llama 3.3 70B does NOT accept OpenAI reasoning_effort or Groq reasoning_format
        val llama = registry.getModelById("cerebras_llama_3_3_70b")!!
        val llamaCritical = NativeThinkingAdapter.resolveForModel(llama, ThinkingMode.CRITICAL)
        assertNull(llamaCritical.openAiReasoningEffort)
        assertNull(llamaCritical.groqReasoningFormat)
        assertTrue(llamaCritical.usesStructuredPromptVerification)

        // OpenAI GPT-OSS-120B accepts reasoning_effort strictly ("low" | "medium" | "high") + Groq parsed format
        val gptOss = registry.getModelById("groq_openai_gpt_oss_120b")!!
        val gptExtreme = NativeThinkingAdapter.resolveForModel(gptOss, ThinkingMode.SUPER_EXTREME, PowerStop.DEFAULT)
        assertEquals("high", gptExtreme.openAiReasoningEffort)
        assertEquals("parsed", gptExtreme.groqReasoningFormat)
        val gptUltimatePower = NativeThinkingAdapter.resolveForModel(gptOss, ThinkingMode.NORMAL, PowerStop.ULTIMATE_MAX_POWER)
        assertEquals("high", gptUltimatePower.openAiReasoningEffort)
        val gptMaxPower = NativeThinkingAdapter.resolveForModel(gptOss, ThinkingMode.NORMAL, PowerStop.MAXIMUM_POWER)
        assertEquals("high", gptMaxPower.openAiReasoningEffort)
        assertEquals("low", NativeThinkingAdapter.resolveForModel(gptOss, ThinkingMode.NORMAL, PowerStop.DEFAULT).openAiReasoningEffort)

        // DeepSeek R1 Free uses OpenRouter reasoning={"enabled":true}
        val deepSeekR1 = registry.getModelById("openrouter_deepseek_r1_free")!!
        val r1High = NativeThinkingAdapter.resolveForModel(deepSeekR1, ThinkingMode.HIGH)
        assertTrue(r1High.openRouterReasoningEnabled)
        assertNull(r1High.openAiReasoningEffort)
    }

    @Test
    fun `top 5 model ranking uses weighted criteria excludes paid or retired and updates on retirement`() {
        val registry = ModelRegistry()
        val capabilityManager = ModelCapabilityManager(registry)
        val evaluator = ModelPerformanceEvaluator(registry, capabilityManager)
        val quotaManager = QuotaManager()
        val configured = setOf(
            HostingProvider.FIREBASE_AI_LOGIC,
            HostingProvider.GROQ,
            HostingProvider.OPENROUTER_FREE
        )
        registry.updateProviderAvailability(HostingProvider.GROQ, ModelAvailabilityStatus.FREE_API_AVAILABLE)
        registry.updateProviderAvailability(HostingProvider.OPENROUTER_FREE, ModelAvailabilityStatus.FREE_API_AVAILABLE)

        val top5 = evaluator.getTopRankedIndividualModels(
            configuredProviders = configured,
            healthMap = quotaManager.healthSnapshots.value,
            limit = 5
        )
        assertEquals(5, top5.size)
        assertTrue(top5.all { it.model.isStrictlyZeroCost && !it.model.isRetired })
        assertTrue(top5.zipWithNext().all { (a, b) -> a.weightedScore >= b.weightedScore })

        // Verify retiring #1 removes it from top 5 and promotes next best
        val firstId = top5.first().model.internalId
        registry.markModelRetired(firstId)
        val updatedTop5 = evaluator.getTopRankedIndividualModels(configured, quotaManager.healthSnapshots.value, limit = 5)
        assertFalse(updatedTop5.any { it.model.internalId == firstId })
    }

    @Test
    fun `power audit and request inspector scrub secrets and verify real mock calls`() = runBlocking {
        // Level 1 testConnection (/models) + Level 3 mini-probe (/chat/completions)
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"id":"openai/gpt-oss-120b"}]}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[{"message":{"content":"{\"ok\":true,\"sum\":17}"}}]}"""))

        val registry = ModelRegistry()
        val quotaManager = QuotaManager()
        val capabilityManager = ModelCapabilityManager(registry)
        val inspector = APIRequestInspector()
        val adapters: Map<HostingProvider, AIProviderAdapter> = mapOf(
            HostingProvider.GROQ to OpenAiCompatibleAdapter(
                hostingProvider = HostingProvider.GROQ,
                apiKeyProvider = { "gsk_super_secret_key_999" },
                baseUrl = server.url("/").toString()
            )
        )
        val providerManager = ProviderManager(adapters, registry, quotaManager, ModelUpdateManager(registry))
        providerManager.refreshConfigurationStates()

        val verifier = CapabilityExecutionVerifier(providerManager, capabilityManager, inspector)
        val groqPrimary = registry.getModelById("groq_openai_gpt_oss_120b")!!
        val report = verifier.auditSingleModel(groqPrimary, runLiveMiniTest = true)

        assertTrue(report.level1ConnectivityNote.startsWith("CONNECTED"))
        assertTrue(report.verifiedCount >= 2)
        assertEquals(
            CapabilityStatus.VERIFIED,
            report.capabilityResults.first { it.capability == AuditCapability.REASONING }.status
        )
        assertTrue(inspector.records.value.isNotEmpty())

        // Verify secret scrubber strips tokens cleanly
        val scrubbed = APIRequestInspector.scrubSecrets("Error with Bearer gsk_super_secret_key_999 and AIzaSyDummyKey123456")
        assertFalse(scrubbed.contains("gsk_super_secret_key_999"))
        assertFalse(scrubbed.contains("AIzaSyDummyKey123456"))
    }

    @Test
    fun `controlled benchmark engine records honest measured score and tracks unconfigured models`() = runBlocking {
        val registry = ModelRegistry()
        val activeGroqCount = registry.getAllModels().count {
            it.hostingProvider == HostingProvider.GROQ && it.isStrictlyZeroCost && it.isPromotedStable
        }.coerceAtLeast(1)
        // Each active Groq model runs 3 benchmark tasks
        repeat(activeGroqCount) {
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[{"message":{"content":"x = 7"}}]}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[{"message":{"content":"{\"language\":\"Kotlin\",\"cost\":0}"}}]}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[{"message":{"content":"fun isEven(n: Int): Boolean = n % 2 == 0"}}]}"""))
        }
        val quotaManager = QuotaManager()
        val capabilityManager = ModelCapabilityManager(registry)
        val evaluator = ModelPerformanceEvaluator(registry, capabilityManager)
        val inspector = APIRequestInspector()
        val adapters: Map<HostingProvider, AIProviderAdapter> = mapOf(
            HostingProvider.GROQ to OpenAiCompatibleAdapter(
                HostingProvider.GROQ, { "groq_test" }, server.url("/").toString()
            )
        )
        val providerManager = ProviderManager(adapters, registry, quotaManager, ModelUpdateManager(registry))
        providerManager.refreshConfigurationStates()

        val benchmarkEngine = ModelBenchmarkEngine(registry, providerManager, evaluator, capabilityManager, inspector)
        val summaries = benchmarkEngine.runBenchmarkSuite(runLiveCalls = true)

        val groqSummary = summaries.first { it.modelInternalId == "groq_openai_gpt_oss_120b" }
        assertTrue(groqSummary.isLiveTested)
        assertEquals(100, groqSummary.measuredAccuracyPct)
        assertNotNull(evaluator.getLiveBenchmark("groq_openai_gpt_oss_120b"))

        val unconfiguredSummary = summaries.first { it.modelInternalId == "openrouter_deepseek_r1_free" }
        assertFalse(unconfiguredSummary.isLiveTested)
    }

    @Test
    fun `research engine and github importer parse valid inputs and handle errors honestly`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"Heading":"Kotlin","AbstractText":"Kotlin is a cross-platform programming language.","AbstractURL":"https://kotlinlang.org"}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"title":"Kotlin (programming language)","extract":"Kotlin is designed to interoperate fully with Java.","content_urls":{"desktop":{"page":"https://en.wikipedia.org/wiki/Kotlin"}}}"""
            )
        )

        val engine = SuperMixedResearchEngine(
            client = OkHttpClient(),
            duckDuckGoBaseUrl = server.url("/ddg").toString(),
            wikipediaSummaryBaseUrl = server.url("/wiki/").toString()
        )
        val bundle = engine.gatherResearch("What is Kotlin coroutines?")
        assertTrue(bundle.performedLiveSearch)
        assertEquals(2, bundle.citations.size)
        assertTrue(engine.formatContextForModels(bundle).contains("https://kotlinlang.org"))

        // Offline / server error returns honest empty research state
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(500))
        val failed = engine.gatherResearch("Explain anything technical")
        assertFalse(failed.performedLiveSearch)
        assertTrue(failed.citations.isEmpty())

        // GitHub URL & slug parsing
        val github = GitHubImportService()
        assertEquals("kotlin" to "kotlinx.coroutines", github.parseOwnerRepo("https://github.com/kotlin/kotlinx.coroutines"))
        assertEquals("openai" to "gpt-oss", github.parseOwnerRepo("openai/gpt-oss"))
        assertNull(github.parseOwnerRepo("invalid"))
    }

    @Test
    fun `quota recovery manager classifies 429 enqueues deferred tasks and recovers via WorkManager worker`() = runBlocking {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        )

        val db = Room.inMemoryDatabaseBuilder(context, SuperMixedDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val registry = ModelRegistry()
            val quotaManager = QuotaManager()
            val adapters: Map<HostingProvider, AIProviderAdapter> = mapOf(
                HostingProvider.GROQ to OpenAiCompatibleAdapter(
                    HostingProvider.GROQ, { "test_key" }, server.url("/").toString()
                )
            )
            val providerManager = ProviderManager(adapters, registry, quotaManager, ModelUpdateManager(registry))
            providerManager.refreshConfigurationStates()

            val deferredQueue = DeferredModelExecutionQueue(db.deferredTaskDao())
            val scheduler = WorkManagerQuotaResetScheduler(context)
            val recoveryManager = QuotaRecoveryManager(registry, quotaManager, deferredQueue, scheduler)

            assertEquals(
                QuotaExhaustionType.RPM_EXHAUSTED,
                ProviderRateLimitMonitor.classifyFailure(429, true, "Requests per minute limit reached")
            )
            assertEquals(
                QuotaExhaustionType.AUTH_ERROR,
                ProviderRateLimitMonitor.classifyFailure(401, false, "Unauthorized API key")
            )

            val configured = setOf(HostingProvider.GROQ)
            val cooldown = recoveryManager.handleRateLimitOrFailure(
                provider = HostingProvider.GROQ,
                httpStatus = 429,
                isRateLimit = true,
                retryAfterSeconds = 5L,
                errorMessage = "RPM quota exhausted",
                headersSummary = null,
                configuredProviders = configured
            )
            assertFalse(recoveryManager.isUnifiedEngineAvailable.value)
            assertTrue(recoveryManager.cooldowns.value.containsKey(HostingProvider.GROQ))

            val deferred = recoveryManager.deferPromptIfBlocked(
                conversationId = "conv_1",
                prompt = "Explain WorkManager retry",
                selectedEngineId = "super_mixed",
                thinkingMode = ThinkingMode.CRITICAL.name,
                blockedProvider = HostingProvider.GROQ,
                cooldown = cooldown
            )
            assertEquals(1, recoveryManager.deferredTasks.first().size)
            assertTrue(WorkManager.getInstance(context).getWorkInfosForUniqueWork("quota_recovery_groq").get().isNotEmpty())

            // WorkManager QuotaRecoveryWorker probes provider (200 OK) and restores availability
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"id":"openai/gpt-oss-120b"}]}"""))
            QuotaRecoveryRuntimeBridge.providerManager = providerManager
            QuotaRecoveryRuntimeBridge.quotaRecoveryManager = recoveryManager
            val worker = TestListenableWorkerBuilder<QuotaRecoveryWorker>(context)
                .setInputData(androidx.work.workDataOf(QuotaRecoveryWorker.KEY_PROVIDER_ID to HostingProvider.GROQ.id))
                .build()
            val result = worker.doWork()
            assertTrue(result is ListenableWorker.Result.Success)
            assertTrue(recoveryManager.isUnifiedEngineAvailable.value)
            assertNull(recoveryManager.cooldowns.value[HostingProvider.GROQ])
            assertTrue(deferred.id.isNotBlank())
        } finally {
            QuotaRecoveryRuntimeBridge.providerManager = null
            QuotaRecoveryRuntimeBridge.quotaRecoveryManager = null
            db.close()
        }
    }

    @Test
    fun `room database MIGRATION_1_2 preserves existing conversations and creates v2 tables`() {
        val dbName = "migration_test_v1_to_v2.db"
        context.deleteDatabase(dbName)

        // Authentic Version 1 schema matching entities before V3
        val openHelper = FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE IF NOT EXISTS conversations (id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, lastMessagePreview TEXT NOT NULL, messageCount INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS messages (id TEXT NOT NULL PRIMARY KEY, conversationId TEXT NOT NULL, role TEXT NOT NULL, content TEXT NOT NULL, timestamp INTEGER NOT NULL, taskCategory TEXT, routingSummary TEXT, latencyMs INTEGER, isError INTEGER NOT NULL, attachmentUri TEXT, FOREIGN KEY(conversationId) REFERENCES conversations(id) ON DELETE CASCADE)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS index_messages_conversationId ON messages(conversationId)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS usage_records (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, providerId TEXT NOT NULL, modelId TEXT NOT NULL, taskCategory TEXT NOT NULL, success INTEGER NOT NULL, httpStatus INTEGER, latencyMs INTEGER NOT NULL, promptTokens INTEGER, completionTokens INTEGER, timestamp INTEGER NOT NULL)")
                        db.execSQL("INSERT INTO conversations VALUES ('c1', 'Saved V1 Thread', 1000, 2000, 'Hello', 1)")
                        db.execSQL("INSERT INTO messages VALUES ('m1', 'c1', 'user', 'Hello', 1000, NULL, NULL, NULL, 0, NULL)")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )
        openHelper.writableDatabase.close()
        openHelper.close()

        val migratedDb = Room.databaseBuilder(context, SuperMixedDatabase::class.java, dbName)
            .addMigrations(
                SuperMixedDatabase.MIGRATION_1_2,
                SuperMixedDatabase.MIGRATION_2_3,
                SuperMixedDatabase.MIGRATION_3_4,
                SuperMixedDatabase.MIGRATION_4_5,
                SuperMixedDatabase.MIGRATION_5_6,
                SuperMixedDatabase.MIGRATION_6_7
            )
            .allowMainThreadQueries()
            .build()
        try {
            runBlocking {
                val conv = migratedDb.conversationDao().getConversationById("c1")
                assertNotNull(conv)
                assertEquals("Saved V1 Thread", conv!!.title)
                val msgs = migratedDb.conversationDao().observeMessagesForConversation("c1").first()
                assertEquals(1, msgs.size)
                assertEquals("Hello", msgs.first().content)
                assertNull(msgs.first().thinkingMode)
                assertTrue(migratedDb.deferredTaskDao().observeAllTasks().first().isEmpty())
                assertTrue(migratedDb.projectVersionDao().observeVersionsForConversation("c1").first().isEmpty())
            }
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `room database MIGRATION_2_3 preserves v2 messages and adds orchestration persistence columns`() {
        val dbName = "migration_test_v2_to_v3.db"
        context.deleteDatabase(dbName)

        val openHelper = FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(2) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE IF NOT EXISTS conversations (id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, lastMessagePreview TEXT NOT NULL, messageCount INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS messages (id TEXT NOT NULL PRIMARY KEY, conversationId TEXT NOT NULL, role TEXT NOT NULL, content TEXT NOT NULL, timestamp INTEGER NOT NULL, taskCategory TEXT, routingSummary TEXT, latencyMs INTEGER, isError INTEGER NOT NULL, attachmentUri TEXT, thinkingMode TEXT, ensembleMode TEXT, tracesJson TEXT, artifactsJson TEXT, previewHtml TEXT, FOREIGN KEY(conversationId) REFERENCES conversations(id) ON DELETE CASCADE)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS index_messages_conversationId ON messages(conversationId)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS usage_records (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, providerId TEXT NOT NULL, modelId TEXT NOT NULL, taskCategory TEXT NOT NULL, success INTEGER NOT NULL, httpStatus INTEGER, latencyMs INTEGER NOT NULL, promptTokens INTEGER, completionTokens INTEGER, timestamp INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS deferred_tasks (id TEXT NOT NULL PRIMARY KEY, conversationId TEXT NOT NULL, prompt TEXT NOT NULL, selectedEngineId TEXT NOT NULL, thinkingMode TEXT NOT NULL, blockedProviderId TEXT NOT NULL, exhaustionType TEXT NOT NULL, nextRetryAtEpochMs INTEGER NOT NULL, attemptCount INTEGER NOT NULL, maxAttempts INTEGER NOT NULL, status TEXT NOT NULL, lastError TEXT, createdAtEpochMs INTEGER NOT NULL, updatedAtEpochMs INTEGER NOT NULL)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS index_deferred_tasks_status_nextRetryAtEpochMs ON deferred_tasks(status, nextRetryAtEpochMs)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS project_versions (id TEXT NOT NULL PRIMARY KEY, conversationId TEXT NOT NULL, versionNumber INTEGER NOT NULL, summary TEXT NOT NULL, filesJson TEXT NOT NULL, previewHtml TEXT, createdAtEpochMs INTEGER NOT NULL)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS index_project_versions_conversationId_versionNumber ON project_versions(conversationId, versionNumber)")
                        db.execSQL("INSERT INTO conversations VALUES ('c2', 'V2 Thread', 1000, 2000, 'V2 Msg', 1)")
                        db.execSQL("INSERT INTO messages VALUES ('m2', 'c2', 'assistant', 'V2 Reply', 1500, 'Coding', 'Normal', 250, 0, NULL, 'Normal', 'SINGLE_FAST_ROUTE', NULL, NULL, NULL)")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )
        openHelper.writableDatabase.close()
        openHelper.close()

        val migratedDb = Room.databaseBuilder(context, SuperMixedDatabase::class.java, dbName)
            .addMigrations(
                SuperMixedDatabase.MIGRATION_1_2,
                SuperMixedDatabase.MIGRATION_2_3,
                SuperMixedDatabase.MIGRATION_3_4,
                SuperMixedDatabase.MIGRATION_4_5,
                SuperMixedDatabase.MIGRATION_5_6,
                SuperMixedDatabase.MIGRATION_6_7
            )
            .allowMainThreadQueries()
            .build()
        try {
            runBlocking {
                val msgs = migratedDb.conversationDao().observeMessagesForConversation("c2").first()
                assertEquals(1, msgs.size)
                assertEquals("V2 Reply", msgs.first().content)
                assertNull(msgs.first().modelDisplayName)
                assertNull(msgs.first().terminalState)
                assertNull(msgs.first().stepsJson)
                assertNull(msgs.first().activityEventsJson)
                assertTrue(migratedDb.geminiTestReportDao().observeAllReports().first().isEmpty())
            }
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `room database MIGRATION_3_4 preserves v3 messages and creates gemini_test_reports table`() {
        val dbName = "migration_test_v3_to_v4.db"
        context.deleteDatabase(dbName)

        val openHelper = FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(3) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE IF NOT EXISTS conversations (id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, lastMessagePreview TEXT NOT NULL, messageCount INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS messages (id TEXT NOT NULL PRIMARY KEY, conversationId TEXT NOT NULL, role TEXT NOT NULL, content TEXT NOT NULL, timestamp INTEGER NOT NULL, taskCategory TEXT, routingSummary TEXT, latencyMs INTEGER, isError INTEGER NOT NULL, attachmentUri TEXT, thinkingMode TEXT, ensembleMode TEXT, tracesJson TEXT, artifactsJson TEXT, previewHtml TEXT, modelDisplayName TEXT, terminalState TEXT, stepsJson TEXT, activityEventsJson TEXT, FOREIGN KEY(conversationId) REFERENCES conversations(id) ON DELETE CASCADE)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS index_messages_conversationId ON messages(conversationId)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS usage_records (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, providerId TEXT NOT NULL, modelId TEXT NOT NULL, taskCategory TEXT NOT NULL, success INTEGER NOT NULL, httpStatus INTEGER, latencyMs INTEGER NOT NULL, promptTokens INTEGER, completionTokens INTEGER, timestamp INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS deferred_tasks (id TEXT NOT NULL PRIMARY KEY, conversationId TEXT NOT NULL, prompt TEXT NOT NULL, selectedEngineId TEXT NOT NULL, thinkingMode TEXT NOT NULL, blockedProviderId TEXT NOT NULL, exhaustionType TEXT NOT NULL, nextRetryAtEpochMs INTEGER NOT NULL, attemptCount INTEGER NOT NULL, maxAttempts INTEGER NOT NULL, status TEXT NOT NULL, lastError TEXT, createdAtEpochMs INTEGER NOT NULL, updatedAtEpochMs INTEGER NOT NULL)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS index_deferred_tasks_status_nextRetryAtEpochMs ON deferred_tasks(status, nextRetryAtEpochMs)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS project_versions (id TEXT NOT NULL PRIMARY KEY, conversationId TEXT NOT NULL, versionNumber INTEGER NOT NULL, summary TEXT NOT NULL, filesJson TEXT NOT NULL, previewHtml TEXT, createdAtEpochMs INTEGER NOT NULL)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS index_project_versions_conversationId_versionNumber ON project_versions(conversationId, versionNumber)")
                        db.execSQL("INSERT INTO conversations VALUES ('c3', 'V3 Thread', 1000, 2000, 'V3 Msg', 1)")
                        db.execSQL("INSERT INTO messages VALUES ('m3', 'c3', 'assistant', 'V3 Reply', 1500, 'Coding', 'Normal', 250, 0, NULL, 'Normal', 'SINGLE_FAST_ROUTE', NULL, NULL, NULL, 'GPT-OSS 120B', 'COMPLETED', NULL, NULL)")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )
        openHelper.writableDatabase.close()
        openHelper.close()

        val migratedDb = Room.databaseBuilder(context, SuperMixedDatabase::class.java, dbName)
            .addMigrations(
                SuperMixedDatabase.MIGRATION_1_2,
                SuperMixedDatabase.MIGRATION_2_3,
                SuperMixedDatabase.MIGRATION_3_4,
                SuperMixedDatabase.MIGRATION_4_5,
                SuperMixedDatabase.MIGRATION_5_6,
                SuperMixedDatabase.MIGRATION_6_7
            )
            .allowMainThreadQueries()
            .build()
        try {
            runBlocking {
                val msgs = migratedDb.conversationDao().observeMessagesForConversation("c3").first()
                assertEquals(1, msgs.size)
                assertEquals("V3 Reply", msgs.first().content)
                assertEquals("COMPLETED", msgs.first().terminalState)
                assertTrue(migratedDb.geminiTestReportDao().observeAllReports().first().isEmpty())
            }
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `code validator and workspace manager parse bundles detect errors and support version rollback`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, SuperMixedDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val versionManager = ProjectVersionManager(db.projectVersionDao())
            val workspaceManager = ProjectWorkspaceManager(versionManager)

            val brokenHtml = """
                <html><body><script>function broken() { console.log("unclosed"); </script></body></html>
            """.trimIndent()
            val badResult = GeneratedCodeValidator.validate(emptyList(), brokenHtml)
            assertFalse(badResult.isValid)
            assertTrue(badResult.errors.any { it.contains("brace", ignoreCase = true) })

            val v1Html = "<!DOCTYPE html><html><head><title>Demo</title></head><body><h1>V1</h1><script>const x = 1;</script></body></html>"
            val v1Files = listOf(GeneratedArtifactFile("index.html", "html", v1Html))
            workspaceManager.updateFromTurnOutput(
                conversationId = "conv1",
                markdownResponse = "Built V1",
                files = v1Files,
                previewHtml = v1Html,
                validation = GeneratedCodeValidator.validate(v1Files, v1Html),
                summaryNote = "Build V1"
            )
            assertEquals(1, workspaceManager.state.value.activeVersionNumber)
            assertTrue(workspaceManager.state.value.previewHtml!!.contains("<h1>V1</h1>"))

            val v2Html = "<!DOCTYPE html><html><head><title>Demo</title></head><body><h1>V2</h1><script>const x = 2;</script></body></html>"
            val v2Files = listOf(GeneratedArtifactFile("index.html", "html", v2Html))
            workspaceManager.updateFromTurnOutput(
                conversationId = "conv1",
                markdownResponse = "Built V2",
                files = v2Files,
                previewHtml = v2Html,
                validation = GeneratedCodeValidator.validate(v2Files, v2Html),
                summaryNote = "Build V2"
            )
            assertEquals(2, workspaceManager.state.value.activeVersionNumber)

            val v1Id = workspaceManager.state.value.versions.last().id
            workspaceManager.rollbackToVersion(v1Id)
            assertEquals(1, workspaceManager.state.value.activeVersionNumber)
            assertTrue(workspaceManager.state.value.previewHtml!!.contains("<h1>V1</h1>"))
        } finally {
            db.close()
        }
    }
}
