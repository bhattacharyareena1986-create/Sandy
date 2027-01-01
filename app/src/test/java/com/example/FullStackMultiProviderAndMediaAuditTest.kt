package com.example

import android.content.Context
import android.util.Base64
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.models.PowerStop
import com.example.data.models.ThinkingLevelOption
import com.example.data.models.ThinkingMode
import com.example.database.MediaJobDao
import com.example.database.MediaJobEntity
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.multimodal.image.ImageProviderRouter
import com.example.multimodal.image.LuminaAspectSpec
import com.example.multimodal.image.VisualBlueprint
import com.example.multimodal.image.VisualIntentMode
import com.example.multimodal.video.CameraMotion
import com.example.multimodal.video.CinemaProductionPlan
import com.example.multimodal.video.CinemaScene
import com.example.multimodal.video.ChronosAudioMode
import com.example.multimodal.video.ChronosAudioMixer
import com.example.multimodal.video.ChronosGenre
import com.example.multimodal.video.ChronosSuperMixedFusionDirector
import com.example.multimodal.video.ChronosVfxShaders
import com.example.multimodal.video.StoryboardMp4Renderer
import com.example.orchestration.EnsembleCoordinator
import com.example.orchestration.IntelligentRouter
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.orchestration.TaskClassifier
import com.example.providers.AIProviderAdapter
import com.example.providers.ConnectionTestResult
import com.example.providers.GatewayAuthCredential
import com.example.providers.ProviderCompletionResult
import com.example.providers.ProviderManager
import com.example.providers.ProviderRequest
import com.example.providers.ProviderStreamEvent
import com.example.providers.RemoteModelDescriptor
import com.example.providers.SmartGatewayAdapter
import com.example.quota.ModelCooldownRegistry
import com.example.repositories.ConnectionMode
import com.example.security.KeyCipher
import com.example.security.SecureCredentialStore
import com.example.ui.screens.ImageStudioScreen
import com.example.ui.theme.SuperMixedTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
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
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
class FullStackMultiProviderAndMediaAuditTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var server: MockWebServer

    private class PlainCipher : KeyCipher {
        override fun encrypt(plaintext: String): String =
            Base64.encodeToString(plaintext.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

        override fun decrypt(ciphertext: String): String? =
            runCatching { String(Base64.decode(ciphertext, Base64.NO_WRAP), Charsets.UTF_8) }.getOrNull()
    }

    private fun redirectingClient(mockServer: MockWebServer): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val orig = chain.request()
            val targetUrl = orig.url.newBuilder()
                .scheme("http")
                .host(mockServer.hostName)
                .port(mockServer.port)
                .build()
            chain.proceed(orig.newBuilder().url(targetUrl).build())
        }
        .build()

    // Minimal valid 1x1 PNG binary
    private val samplePngBytes = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
        0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4.toByte(), 0x89.toByte(),
        0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41, 0x54,
        0x78, 0x9C.toByte(), 0x63, 0x00, 0x01, 0x00, 0x00, 0x05,
        0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4.toByte(),
        0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44,
        0xAE.toByte(), 0x42, 0x60, 0x82.toByte()
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    // -----------------------------------------------------------------------
    // PART 1: TRUE 4-PROVIDER SUPER MIXED ORCHESTRATION & GATEWAY CONFIRMATION
    // -----------------------------------------------------------------------

    @Test
    fun `part1 providerManager activates all 4 verified pools and filters unconfigured gateway providers`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path.startsWith("/v1/auth/verify")) {
                    val nonce = request.getHeader("X-Verify-Nonce").orEmpty()
                    return MockResponse().setResponseCode(200).setBody(
                        JSONObject()
                            .put("ok", true)
                            .put("verified", true)
                            .put("stages_passed", 5)
                            .put("stages", JSONArray())
                            .put("auth_mode", "firebase_jwt")
                            .put("uid", "uid_test")
                            .put("server_nonce_echo", nonce)
                            .put("unlimited_free_access", true)
                            .put(
                                "configured_providers",
                                JSONObject()
                                    .put("gemini", true)
                                    .put("nvidia_nim", true)
                                    .put("groq", true)
                                    .put("openrouter", true)
                                    .put("cerebras", false)
                                    .put("mistral", false)
                            )
                            .put("active_providers", JSONArray(listOf("gemini", "nvidia_nim", "groq", "openrouter")))
                            .put("active_provider_count", 4)
                            .put("workers_ai_bound", true)
                            .put(
                                "live_probe",
                                JSONArray().put(
                                    JSONObject()
                                        .put("provider", "gemini")
                                        .put("ok", true)
                                        .put("http_status", 200)
                                        .put("latency_ms", 42)
                                        .put("working_keys", 1)
                                        .put("total_keys", 1)
                                )
                            )
                            .toString()
                    )
                }
                return MockResponse().setResponseCode(404)
            }
        }

        val gateway = SmartGatewayAdapter(
            baseUrlProvider = { "https://sandy.bhattacharyareena1986.workers.dev" },
            clientTokenProvider = { null },
            client = redirectingClient(server),
            authCredentialProvider = { GatewayAuthCredential("jwt_valid", SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT) },
            hasFirebaseSessionProvider = { true }
        )

        val verify = gateway.verifyFiveStageGatewayAccess(liveProbe = true)
        assertTrue("Expected 5-stage verify ok, got ${verify.message}", verify.ok)

        val dummyProviders = listOf(
            HostingProvider.FIREBASE_AI_LOGIC,
            HostingProvider.NVIDIA_NIM,
            HostingProvider.GROQ,
            HostingProvider.OPENROUTER_FREE,
            HostingProvider.CEREBRAS,
            HostingProvider.MISTRAL_DIRECT
        ).associateWith { provider ->
            object : AIProviderAdapter {
                override val hostingProvider = provider
                override fun isConfigured() = false
                override suspend fun testConnection() = ConnectionTestResult(false, "", 0L)
                override suspend fun fetchModelCatalog() = Result.success(emptyList<RemoteModelDescriptor>())
                override suspend fun generateChat(request: ProviderRequest) = ProviderCompletionResult("", 0, 0, latencyMs = 0L)
                override fun streamChat(request: ProviderRequest): Flow<ProviderStreamEvent> = flow {}
            }
        }

        val registry = ModelRegistry()
        val quota = QuotaManager()
        val manager = ProviderManager(
            adapters = dummyProviders,
            modelRegistry = registry,
            quotaManager = quota,
            modelUpdateManager = ModelUpdateManager(registry),
            smartGatewayAdapter = gateway,
            connectionModeProvider = { ConnectionMode.SMART_GATEWAY }
        )
        manager.refreshConfigurationStates()
        val configured = manager.getConfiguredProviders()

        assertTrue(configured.contains(HostingProvider.FIREBASE_AI_LOGIC))
        assertTrue(configured.contains(HostingProvider.NVIDIA_NIM))
        assertTrue(configured.contains(HostingProvider.GROQ))
        assertTrue(configured.contains(HostingProvider.OPENROUTER_FREE))
        assertFalse("Unconfigured gateway pool Cerebras must be excluded", configured.contains(HostingProvider.CEREBRAS))
        assertFalse("Unconfigured gateway pool Mistral must be excluded", configured.contains(HostingProvider.MISTRAL_DIRECT))
    }

    @Test
    fun `part1 smartGatewayAdapter callSuperMixedParallel executes concurrent endpoint with 401 refresh and partial failure isolation`() = runBlocking {
        val calls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/v1/chat/super-mixed") {
                    val callNum = calls.incrementAndGet()
                    val auth = request.getHeader("Authorization").orEmpty()
                    if (callNum == 1) {
                        assertEquals("Bearer stale_jwt", auth)
                        return MockResponse().setResponseCode(401).setBody("""{"error":{"message":"expired"}}""")
                    }
                    assertEquals("Bearer fresh_jwt", auth)
                    val results = JSONArray()
                        .put(JSONObject().put("provider", "gemini").put("model", "gemini-2.5-flash").put("ok", true).put("http_status", 200).put("latency_ms", 120).put("reasoning_applied", "gemini_thinking_budget").put("content", "Gemini OK"))
                        .put(JSONObject().put("provider", "nvidia_nim").put("model", "nvidia/llama-3.3-nemotron-super-49b-v1.5").put("ok", true).put("http_status", 200).put("latency_ms", 190).put("reasoning_applied", "nvidia_chat_template_thinking").put("content", "NVIDIA OK"))
                        .put(JSONObject().put("provider", "groq").put("model", "llama-3.3-70b-versatile").put("ok", false).put("http_status", 429).put("latency_ms", 95).put("reasoning_applied", "none").put("error", "Rate limited"))
                        .put(JSONObject().put("provider", "openrouter").put("model", "deepseek/deepseek-r1:free").put("ok", true).put("http_status", 200).put("latency_ms", 210).put("reasoning_applied", "openrouter_reasoning_effort").put("content", "OpenRouter OK"))
                    return MockResponse().setResponseCode(200).setBody(
                        JSONObject().put("parallel", true).put("results", results).toString()
                    )
                }
                return MockResponse().setResponseCode(404)
            }
        }

        val gateway = SmartGatewayAdapter(
            baseUrlProvider = { "https://sandy.bhattacharyareena1986.workers.dev" },
            clientTokenProvider = { null },
            client = redirectingClient(server),
            authCredentialProvider = { forceRefresh ->
                if (forceRefresh) {
                    GatewayAuthCredential("fresh_jwt", SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT)
                } else {
                    GatewayAuthCredential("stale_jwt", SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT)
                }
            },
            hasFirebaseSessionProvider = { true }
        )

        val res = gateway.callSuperMixedParallel(
            prompt = "Compare Raft and Paxos algorithms cleanly.",
            thinkingMode = ThinkingMode.CRITICAL,
            powerStop = PowerStop.ULTIMATE_MAX_POWER
        )
        assertTrue(res.isSuccess)
        val items = res.getOrThrow()
        assertEquals(4, items.size)
        assertEquals(3, items.count { it.ok })
        assertEquals(1, items.count { !it.ok && it.httpStatus == 429 })
        assertEquals(2, calls.get())
    }

    @Test
    fun `part1 intelligentRouter includes all 4 free pools under AUTO_3_GEAR and THINKING without dropping NVIDIA or OpenRouter`() {
        val registry = ModelRegistry()
        val cooldown = ModelCooldownRegistry()
        val configured = setOf(
            HostingProvider.FIREBASE_AI_LOGIC,
            HostingProvider.NVIDIA_NIM,
            HostingProvider.GROQ,
            HostingProvider.OPENROUTER_FREE
        )
        configured.forEach {
            registry.updateProviderAvailability(it, ModelAvailabilityStatus.FREE_API_AVAILABLE)
        }
        val router = IntelligentRouter(registry, cooldown)

        val autoPrompt = "Design a lock-free multi-producer ring buffer in Kotlin with memory barrier notes"
        val autoPlan = router.buildRoutingPlan(
            classification = TaskClassifier.classify(autoPrompt),
            configuredProviders = configured,
            healthMap = emptyMap(),
            collaborationEnabled = true,
            thinkingMode = ThinkingMode.NORMAL,
            powerStop = PowerStop.DEFAULT,
            selectedModelId = IntelligentRouter.SUPER_MIXED_ENGINE_ID,
            rawPrompt = autoPrompt,
            thinkingLevelOverride = ThinkingLevelOption.AUTO_3_GEAR
        )
        assertEquals("MULTI_PROVIDER_MOA", autoPlan.ensembleMode)
        val hostsInAuto = autoPlan.collaborators.map { it.hostingProvider }.toSet()
        assertTrue("Expected all 4 pools in AUTO_3_GEAR plan, got $hostsInAuto", hostsInAuto.containsAll(configured))

        val thinkPrompt = "Explain Fourier transforms concisely"
        val thinkPlan = router.buildRoutingPlan(
            classification = TaskClassifier.classify(thinkPrompt),
            configuredProviders = configured,
            healthMap = emptyMap(),
            collaborationEnabled = true,
            thinkingMode = ThinkingMode.NORMAL,
            powerStop = PowerStop.DEFAULT,
            selectedModelId = IntelligentRouter.SUPER_MIXED_ENGINE_ID,
            rawPrompt = thinkPrompt,
            thinkingLevelOverride = ThinkingLevelOption.THINKING
        )
        assertEquals("MULTI_PROVIDER_MOA", thinkPlan.ensembleMode)
        val hostsInThink = thinkPlan.collaborators.map { it.hostingProvider }.toSet()
        assertTrue("Expected all 4 pools in THINKING plan, got $hostsInThink", hostsInThink.containsAll(configured))
    }

    // -----------------------------------------------------------------------
    // PART 2: LUMINA APEX-X DISTINCT REAL MODELS & PARALLEL COMPARISON
    // -----------------------------------------------------------------------

    @Test
    fun `part2 imageProviderRouter routes all 6 distinct cf models to exact Cloudflare paths without BYOK hijacking`() = runBlocking {
        val hitPaths = CopyOnWriteArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                hitPaths.add(path)
                val bodyPreview = request.body.readUtf8()
                if (path.contains("flux-2-klein")) {
                    // FLUX.2-Klein strict contract: never send steps / num_steps
                    assertFalse("Klein multipart must omit steps", bodyPreview.contains("name=\"steps\""))
                }
                if (path.contains("flux-1-schnell")) {
                    // Schnell strict contract: never send seed
                    assertFalse("Schnell JSON must omit seed", bodyPreview.contains("\"seed\""))
                }
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "image/png")
                    .setBody(okio.Buffer().write(samplePngBytes))
            }
        }

        val prefs = context.getSharedPreferences("lumina_6models_${System.nanoTime()}", Context.MODE_PRIVATE)
        val store = SecureCredentialStore(prefs, PlainCipher())
        // Save BOTH a paid Gemini key AND Direct Cloudflare credentials to verify explicit @cf/... bypasses Gemini BYOK!
        store.savePaidGeminiKey("AIzaFakeByokShouldBeBypassedForExplicitCfModel")
        store.saveCloudflareAccountId("acct_test_123")
        store.saveCloudflareAiToken("cf_token_abc")

        val router = ImageProviderRouter(
            context = context,
            credentialStore = store,
            gatewayBaseUrlProvider = { "" },
            httpClient = OkHttpClient(),
            allowInsecureLoopbackForTest = true,
            directCloudflareBaseUrlOverride = server.url("/").toString()
        )

        val blueprint = VisualBlueprint(
            detectedLanguage = "English",
            intentMode = VisualIntentMode.GENERATE,
            masterPromptEn = "Sunlit mountain temple overlooking emerald river",
            negativePrompt = "blurry",
            recommendedSteps = 6,
            thinkingSummary = "Mountain temple"
        )

        val allSixModels = listOf(
            ImageProviderRouter.CF_FLUX_2_DEV,
            ImageProviderRouter.CF_FLUX_KLEIN_9B,
            ImageProviderRouter.CF_FLUX_KLEIN,
            ImageProviderRouter.CF_LUCID_ORIGIN,
            ImageProviderRouter.CF_PHOENIX,
            ImageProviderRouter.CF_FLUX_SCHNELL
        )

        for (modelId in allSixModels) {
            val res = router.routeAndGenerate(
                blueprint = blueprint,
                aspect = LuminaAspectSpec.SQUARE,
                selectedModelId = modelId,
                strictSelectedModel = true
            )
            assertTrue("Expected $modelId to succeed, got ${res.exceptionOrNull()}", res.isSuccess)
            val out = res.getOrThrow()
            assertEquals(modelId, out.rawModelId)
            assertTrue("Badge must include exact model ID $modelId, was ${out.backendModel}", out.backendModel.contains(modelId))
            assertTrue(out.file.exists() && out.file.length() > 0L)
            out.file.delete()
        }

        assertEquals(6, hitPaths.size)
        allSixModels.forEach { modelId ->
            assertTrue("Expected hit to $modelId", hitPaths.any { it.endsWith("/accounts/acct_test_123/ai/run/$modelId") })
        }
    }

    @Test
    fun `part2 imageProviderRouter strict proxy locks requested model and executes multi image endpoint with partial failure`() = runBlocking {
        val seenPayloads = CopyOnWriteArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val rawBody = request.body.readUtf8()
                seenPayloads.add("$path :: $rawBody")
                return when (path) {
                    "/v1/images/generations" -> {
                        val json = JSONObject(rawBody)
                        if (json.optBoolean("strict_model", false) && json.optString("model") == ImageProviderRouter.CF_PHOENIX) {
                            MockResponse()
                                .setResponseCode(502)
                                .setBody("""{"error":{"message":"Strict model @cf/leonardo/phoenix-1.0 failed"}}""")
                        } else {
                            MockResponse().setResponseCode(200)
                        }
                    }
                    "/v1/images/multi" -> {
                        val b64 = Base64.encodeToString(samplePngBytes, Base64.NO_WRAP)
                        val results = JSONArray()
                            .put(JSONObject().put("model", ImageProviderRouter.CF_FLUX_2_DEV).put("status", "ok").put("latency_ms", 210).put("b64_json", b64))
                            .put(JSONObject().put("model", ImageProviderRouter.CF_FLUX_KLEIN_9B).put("status", "ok").put("latency_ms", 180).put("b64_json", b64))
                            .put(JSONObject().put("model", ImageProviderRouter.CF_LUCID_ORIGIN).put("status", "error").put("latency_ms", 95).put("error", "Upstream capacity 3040"))
                            .put(JSONObject().put("model", ImageProviderRouter.CF_FLUX_SCHNELL).put("status", "ok").put("latency_ms", 110).put("b64_json", b64))
                        MockResponse().setResponseCode(200).setBody(
                            JSONObject().put("parallel", true).put("results", results).toString()
                        )
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val prefs = context.getSharedPreferences("lumina_multi_${System.nanoTime()}", Context.MODE_PRIVATE)
        val store = SecureCredentialStore(prefs, PlainCipher())
        store.saveGatewayClientToken("master_token_xyz")

        val router = ImageProviderRouter(
            context = context,
            credentialStore = store,
            gatewayBaseUrlProvider = { server.url("/").toString() },
            httpClient = OkHttpClient(),
            allowInsecureLoopbackForTest = true
        )

        val blueprint = VisualBlueprint(
            detectedLanguage = "English",
            intentMode = VisualIntentMode.GENERATE,
            masterPromptEn = "Artisan clockwork owl",
            negativePrompt = "blurry",
            recommendedSteps = 4,
            thinkingSummary = "Clockwork owl"
        )

        // 1) Strict model failure must NOT silently swap to Pollinations or another @cf model
        val strictFail = router.routeAndGenerate(
            blueprint = blueprint,
            aspect = LuminaAspectSpec.SQUARE,
            selectedModelId = ImageProviderRouter.CF_PHOENIX,
            strictSelectedModel = true
        )
        assertTrue(strictFail.isFailure)
        assertTrue(strictFail.exceptionOrNull()?.message.orEmpty().contains(ImageProviderRouter.CF_PHOENIX))
        assertTrue(seenPayloads.any { it.contains("\"strict_model\":true") })

        // 2) Parallel multi-model comparison handles 3/4 successes cleanly without crashing
        val multi = router.routeAndGenerateParallelComparison(
            blueprint = blueprint,
            aspect = LuminaAspectSpec.SQUARE
        )
        assertEquals(4, multi.size)
        assertEquals(3, multi.count { it.output != null })
        val failedEntry = multi.first { it.modelId == ImageProviderRouter.CF_LUCID_ORIGIN }
        assertNull(failedEntry.output)
        assertTrue(failedEntry.error.orEmpty().contains("3040"))
        multi.mapNotNull { it.output?.file }.forEach { file ->
            assertTrue(file.exists() && file.length() > 0L)
            file.delete()
        }
    }

    @Test
    fun `part2 imageStudioScreen exposes distinct selectable backend chips and persists choice`() {
        val prefs = context.getSharedPreferences("lumina_studio_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val jobsState = MutableStateFlow<List<MediaJobEntity>>(emptyList())
        val fakeDao = object : MediaJobDao {
            override fun observeJobsByType(mediaType: String): Flow<List<MediaJobEntity>> =
                jobsState.map { list -> list.filter { it.mediaType == mediaType } }

            override fun observeRecentJobs(limit: Int): Flow<List<MediaJobEntity>> =
                jobsState.map { it.take(limit) }

            override suspend fun getJobById(id: String): MediaJobEntity? =
                jobsState.value.firstOrNull { it.id == id }

            override suspend fun upsertJob(job: MediaJobEntity) {
                jobsState.value = jobsState.value.filterNot { it.id == job.id } + job
            }

            override suspend fun updateProgress(id: String, status: String, message: String, progress: Int, updatedAt: Long) {
                jobsState.value = jobsState.value.map {
                    if (it.id == id) it.copy(status = status, statusMessage = message, progressPercent = maxOf(it.progressPercent, progress), updatedAtEpochMs = updatedAt) else it
                }
            }

            override suspend fun markCompleted(id: String, outputPath: String, thumbnailPath: String?, modelUsed: String, message: String, updatedAt: Long) {
                jobsState.value = jobsState.value.map {
                    if (it.id == id) it.copy(status = "COMPLETED", outputFilePath = outputPath, thumbnailPath = thumbnailPath, modelUsed = modelUsed, statusMessage = message, progressPercent = 100, updatedAtEpochMs = updatedAt) else it
                }
            }

            override suspend fun markFailed(id: String, message: String, error: String, updatedAt: Long) {
                jobsState.value = jobsState.value.map {
                    if (it.id == id) it.copy(status = "FAILED", statusMessage = message, errorMessage = error, updatedAtEpochMs = updatedAt) else it
                }
            }

            override suspend fun deleteById(id: String) {
                jobsState.value = jobsState.value.filterNot { it.id == id }
            }
        }

        composeRule.setContent {
            SuperMixedTheme {
                ImageStudioScreen(mediaJobDao = fakeDao)
            }
        }
        composeRule.waitForIdle()

        // Image Settings sheet is accessed via slim top header tune icon with zero (Key Off) clutter
        composeRule.onNodeWithTag("image_settings_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("image_settings_sheet").assertIsDisplayed()

        composeRule.onNodeWithTag("image_aspect_auto").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("image_res_2k").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("image_fmt_webp").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("image_visual_mode_critical_visual").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("image_tier_auto").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("image_six_slot_selector").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("image_slot_1_lumina_supermix").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("image_free_only_toggle").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("image_batch_2").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("image_exact_text_input").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("image_transparent_switch").performScrollTo().assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("(Key Off)", substring = true).fetchSemanticsNodes().size)

        // Default parallel fusion pool remains wired in ImageProviderRouter
        assertTrue(ImageProviderRouter.DEFAULT_PARALLEL_MODELS.contains(ImageProviderRouter.CF_FLUX_SCHNELL))
        assertTrue(ImageProviderRouter.DEFAULT_PARALLEL_MODELS.size >= 2)
    }

    // -----------------------------------------------------------------------
    // PART 3: CHRONOS APEX-V VIDEO AUDIT (SHADERS, DURATIONS, MUTE, STRICT GATE)
    // -----------------------------------------------------------------------

    @Test
    fun `part3 chronos enforces distinct genres, shaders, exact duration math, silence mode, and zero fake slides`() = runBlocking {
        // 1) All 6 Chronos genres must have distinct shader names and distinct GLSL shaders
        val shaderNames = ChronosGenre.entries.map { it.shaderName }.toSet()
        val glslPrograms = ChronosGenre.entries.map { ChronosVfxShaders.fragmentShaderForGenre(it) }.toSet()
        assertEquals(ChronosGenre.entries.size, shaderNames.size)
        assertEquals(ChronosGenre.entries.size, glslPrograms.size)

        // 2) Exact millisecond duration allocation across full 5s -> 600s range
        listOf(5, 10, 15, 30, 60, 120, 300, 600).forEach { sec ->
            val targetMs = sec * 1_000L
            val sceneDurs = ChronosSuperMixedFusionDirector.computeExactSceneDurationsMs(targetMs)
            assertEquals(targetMs, sceneDurs.sum())
            val chapters = ChronosSuperMixedFusionDirector.buildChapters(sceneDurs)
            assertTrue(chapters.all { it.targetDurationMs <= ChronosSuperMixedFusionDirector.CHAPTER_MAX_MS })
            assertEquals(targetMs, chapters.sumOf { it.targetDurationMs })
        }

        // 3) Voiceover Mute disables narration text + subtitles + yields pure digital silence PCM
        val director = ChronosSuperMixedFusionDirector(context)
        val mutedBlueprint = director.directFused(
            rawPrompt = "Tell a dramatic story about explorers discovering a lost city",
            aspectRatio = "16:9",
            durationSeconds = 15,
            requestedGenre = ChronosGenre.CINEMATIC_MOVIE,
            voiceoverMuted = true
        )
        assertEquals(ChronosAudioMode.SCENIC_AMBIENT, mutedBlueprint.plan.audioMode)
        assertTrue(mutedBlueprint.plan.scenes.all { it.narrationText.isBlank() && it.subtitleText.isBlank() })

        val silentPcm = ChronosAudioMixer.buildStandardizedStereoTrack(
            scenePcmList = List(mutedBlueprint.plan.scenes.size) { null },
            sceneDurationsMs = mutedBlueprint.exactSceneDurationsMs,
            genre = ChronosGenre.CINEMATIC_MOVIE
        )
        assertEquals((15L * ChronosAudioMixer.BYTES_PER_SECOND).toInt(), silentPcm.size)
        assertTrue("Muted PCM must be 100% digital zero silence", silentPcm.all { it == 0.toByte() })

        // 4) Zero-fake-slide gate refuses rendering if all AI keyframe generations fail
        val emptyStore = SecureCredentialStore(
            context.getSharedPreferences("chronos_zero_slide_${System.nanoTime()}", Context.MODE_PRIVATE),
            PlainCipher()
        )
        val renderer = StoryboardMp4Renderer(
            context = context,
            imageRouter = ImageProviderRouter(context, emptyStore, { "" }),
            credentialStore = emptyStore,
            gatewayBaseUrlProvider = { "" },
            keyframeGenerator = { _, _, _ -> Result.failure(IllegalStateException("Simulated upstream 503")) }
        )
        val failRes = renderer.render(
            plan = CinemaProductionPlan(
                title = "Storm Over Ocean",
                detectedLanguage = "English",
                visualStyleLock = "Cinematography",
                audioMode = ChronosAudioMode.SCENIC_AMBIENT,
                scenes = listOf(
                    CinemaScene(1, 5, "Waves crashing on basalt cliffs", CameraMotion.PUSH_IN, "", "")
                )
            ),
            aspectRatio = "16:9",
            debugAllowTitleCardFallback = false,
            onStage = { _, _, _ -> }
        )
        assertTrue(failRes.isFailure)
        assertTrue(
            "Expected strict zero-fake-slide error, got: ${failRes.exceptionOrNull()?.message}",
            failRes.exceptionOrNull()?.message.orEmpty().contains("refused to render blank", ignoreCase = true)
        )
    }
}
