package com.example

import com.example.audit.ModelVerificationEntry
import com.example.audit.ModelVerificationRunner
import com.example.audit.ModelVerificationSummary
import com.example.data.models.PowerStop
import com.example.data.models.ThinkingMode
import com.example.models.HostingProvider
import com.example.orchestration.FreeTierGuard
import com.example.orchestration.GuardDecision
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.providers.OpenAiCompatibleAdapter
import com.example.providers.ProviderManager
import com.example.thinking.NativeThinkingAdapter
import com.example.thinking.RequestParameterSanitizer
import com.google.firebase.ai.type.ThinkingLevel
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ModelVerificationAuditTest {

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
    fun `model registry contains exact 28 zero-cost models and zero github models`() {
        val registry = ModelRegistry()
        val all = registry.getAllModels()
        assertEquals(28, all.size)
        assertTrue(all.all { it.isStrictlyZeroCost })
        assertFalse(all.any { it.hostingProvider == HostingProvider.GITHUB_MODELS })

        val firebaseModels = registry.getModelsByProvider(HostingProvider.FIREBASE_AI_LOGIC)
        assertEquals(6, firebaseModels.size)
        assertTrue(firebaseModels.all { it.apiEndpoint == "firebase-ai-logic://app-check-sdk" })
    }

    @Test
    fun `free tier guard enforces strict zero cost and blocks commercial or non-free slugs`() {
        val registry = ModelRegistry()
        val openRouterFree = registry.getModelById("openrouter_deepseek_r1_free")!!
        assertTrue(FreeTierGuard.validate(openRouterFree, isProviderConfigured = true) is GuardDecision.Allowed)

        val nonFreeSlug = openRouterFree.copy(officialModelId = "deepseek/deepseek-r1")
        assertTrue(FreeTierGuard.validate(nonFreeSlug, isProviderConfigured = true) is GuardDecision.Rejected)

        val paidModel = openRouterFree.copy(inputPricePer1M = 0.50)
        assertTrue(FreeTierGuard.validate(paidModel, isProviderConfigured = true) is GuardDecision.Rejected)

        val commercialProvider = openRouterFree.copy(hostingProvider = HostingProvider.OPENAI_DIRECT)
        assertTrue(FreeTierGuard.validate(commercialProvider, isProviderConfigured = true) is GuardDecision.Rejected)
    }

    @Test
    fun `parameter sanitization enforces gemma 3 high-minimal and groq gpt-oss cerebras qwen3 rules`() {
        val registry = ModelRegistry()
        val gemma = registry.getModelById("firebase_gemma_3_27b_it")!!
        val gemmaHigh = NativeThinkingAdapter.resolveForModel(gemma, ThinkingMode.SUPER_EXTREME, PowerStop.MAXIMUM_POWER)
        assertEquals(ThinkingLevel.HIGH, gemmaHigh.firebaseThinkingLevel)
        assertNull(gemmaHigh.openAiReasoningEffort)
        val gemmaOff = NativeThinkingAdapter.resolveForModel(gemma, ThinkingMode.NORMAL, PowerStop.DEFAULT)
        assertEquals(ThinkingLevel.MINIMAL, gemmaOff.firebaseThinkingLevel)

        val cerebrasQwen = registry.getModelById("cerebras_qwen_3_32b")!!
        val qwenCfg = RequestParameterSanitizer.sanitize(cerebrasQwen.hostingProvider, cerebrasQwen.officialModelId, "xhigh")
        assertEquals("high", qwenCfg.reasoningEffort)
        assertFalse(qwenCfg.groqReasoningFormat == "raw")

        val groqOss = registry.getModelById("groq_openai_gpt_oss_120b")!!
        val ossCfg = NativeThinkingAdapter.resolveForModel(groqOss, ThinkingMode.SUPER_EXTREME, PowerStop.MAXIMUM_POWER)
        assertEquals("high", ossCfg.openAiReasoningEffort)
        assertEquals("parsed", ossCfg.groqReasoningFormat)
    }

    @Test
    fun `verification runner detects json model mismatch and leaves missing model field null`() = runBlocking {
        val registry = ModelRegistry()
        val quotaManager = QuotaManager()
        val updateManager = ModelUpdateManager(registry)

        val openRouterAdapter = OpenAiCompatibleAdapter(
            hostingProvider = HostingProvider.OPENROUTER_FREE,
            apiKeyProvider = { "test-key" },
            baseUrl = server.url("/").toString()
        )
        val providerManager = ProviderManager(
            adapters = mapOf(HostingProvider.OPENROUTER_FREE to openRouterAdapter),
            modelRegistry = registry,
            quotaManager = quotaManager,
            modelUpdateManager = updateManager
        )
        val runner = ModelVerificationRunner(
            modelRegistry = registry,
            providerManager = providerManager,
            prefs = null
        )

        // 1. Server spoofs a different model ID
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"model":"some/other-spoofed-model","choices":[{"message":{"content":"OK"}}]}""")
        )
        val r1 = registry.getModelById("openrouter_deepseek_r1_free")!!
        val mismatchEntry = runner.verifySingleModel(r1)
        assertTrue("Expected responseReceived=true, got: $mismatchEntry", mismatchEntry.responseReceived)
        assertEquals("200", mismatchEntry.httpStatus)
        assertEquals("some/other-spoofed-model", mismatchEntry.actualModelReturned)
        assertTrue(mismatchEntry.modelMismatchDetected)
        assertTrue(mismatchEntry.errorReason!!.contains("mismatch", ignoreCase = true))

        // 2. Server omits `model` field completely — must NOT fabricate requested modelId
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"choices":[{"message":{"content":"OK"}}]}""")
        )
        val omittedEntry = runner.verifySingleModel(r1)
        assertTrue("Expected responseReceived=true, got: $omittedEntry", omittedEntry.responseReceived)
        assertNull(omittedEntry.actualModelReturned)
        assertFalse(omittedEntry.modelMismatchDetected)

        // 3. Server returns HTTP 200 with blank content -> EMPTY_OUTPUT
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"model":"deepseek/deepseek-r1:free","choices":[{"message":{"content":""}}]}""")
        )
        val emptyEntry = runner.verifySingleModel(r1)
        assertFalse(emptyEntry.responseReceived)
        assertEquals(ModelVerificationSummary.STATUS_EMPTY_OUTPUT, emptyEntry.httpStatus)

        // 3b. Server returns HTTP 200 with blank content AND non-blank reasoning_content -> REASONING_TRUNCATED (never HTTP_500)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"model":"deepseek/deepseek-r1:free","choices":[{"message":{"content":"","reasoning_content":"Thinking deeply..."}}]}""")
        )
        val truncatedEntry = runner.verifySingleModel(r1)
        assertFalse(truncatedEntry.responseReceived)
        assertEquals(ModelVerificationSummary.STATUS_REASONING_TRUNCATED, truncatedEntry.httpStatus)
        assertEquals(ModelVerificationSummary.STATUS_REASONING_TRUNCATED, ModelVerificationSummary.diagnosticLabelFor(truncatedEntry))

        // 3c. OpenRouter GET /api/v1/key quota check parses free_model_daily_requests
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"data":{"free_model_daily_requests":{"remaining":42,"limit":50}}}""")
        )
        val quota = openRouterAdapter.fetchOpenRouterKeyQuota()
        assertEquals(42, quota?.freeDailyRemaining)
        assertEquals(50, quota?.freeDailyLimit)

        // 4. Unconfigured provider -> NO_API_KEY
        val groqModel = registry.getModelById("groq_openai_gpt_oss_120b")!!
        val noKeyAdapter = OpenAiCompatibleAdapter(
            hostingProvider = HostingProvider.GROQ,
            apiKeyProvider = { null },
            baseUrl = server.url("/").toString()
        )
        val noKeyRunner = ModelVerificationRunner(
            modelRegistry = registry,
            providerManager = ProviderManager(
                adapters = mapOf(HostingProvider.GROQ to noKeyAdapter),
                modelRegistry = registry,
                quotaManager = quotaManager,
                modelUpdateManager = updateManager
            ),
            prefs = null
        )
        val noKeyEntry = noKeyRunner.verifySingleModel(groqModel)
        assertFalse(noKeyEntry.responseReceived)
        assertEquals(ModelVerificationSummary.STATUS_NO_API_KEY, noKeyEntry.httpStatus)
    }

    @Test
    fun `detectModelMismatch exempts openrouter free auto-router and ignores models prefix`() {
        assertFalse(
            ModelVerificationRunner.detectModelMismatch(
                requestedModelId = "openrouter/free",
                actualModelReturned = "meta-llama/some-free-model",
                hostingProvider = HostingProvider.OPENROUTER_FREE
            )
        )
        assertFalse(
            ModelVerificationRunner.detectModelMismatch(
                requestedModelId = "gemini-2.5-pro",
                actualModelReturned = "models/gemini-2.5-pro",
                hostingProvider = HostingProvider.FIREBASE_AI_LOGIC
            )
        )
        assertTrue(
            ModelVerificationRunner.detectModelMismatch(
                requestedModelId = "deepseek/deepseek-r1:free",
                actualModelReturned = "openai/gpt-oss-20b",
                hostingProvider = HostingProvider.OPENROUTER_FREE
            )
        )
    }

    @Test
    fun `verification summary counter math partitions total cleanly`() {
        val entries = listOf(
            ModelVerificationEntry("a", "a", "A", "P", "p", true, "200", 120, true, "a", false, null, 1L),
            ModelVerificationEntry("b", "b", "B", "P", "p", true, "200", 150, true, "spoof", true, "mismatch", 1L),
            ModelVerificationEntry("c", "c", "C", "P", "p", true, "NO_API_KEY", 0, false, null, false, "no key", 1L),
            ModelVerificationEntry("d", "d", "D", "P", "p", true, "404", 90, false, null, false, "not found", 1L)
        )
        val sum = ModelVerificationSummary.fromEntries(entries, 1L)
        assertEquals(4, sum.total)
        assertEquals(2, sum.responded)
        assertEquals(1, sum.noApiKey)
        assertEquals(1, sum.failedOrSkipped)
        assertEquals(1, sum.mismatches)
        assertEquals(sum.total, sum.responded + sum.noApiKey + sum.failedOrSkipped)

        assertEquals(ModelVerificationSummary.STATUS_RATE_LIMITED_429, ModelVerificationSummary.diagnosticLabelFor(entries[3].copy(httpStatus = "429")))
        assertEquals(ModelVerificationSummary.STATUS_AUTH_ERROR, ModelVerificationSummary.diagnosticLabelFor(entries[3].copy(httpStatus = "401")))
        assertEquals(ModelVerificationSummary.STATUS_RETIRED_404, ModelVerificationSummary.diagnosticLabelFor(entries[3].copy(httpStatus = "404")))
        assertEquals(ModelVerificationSummary.STATUS_PARAM_ERROR, ModelVerificationSummary.diagnosticLabelFor(entries[3].copy(httpStatus = "400")))
        assertEquals(ModelVerificationSummary.STATUS_PASS, ModelVerificationSummary.diagnosticLabelFor(entries[0]))
    }
}
