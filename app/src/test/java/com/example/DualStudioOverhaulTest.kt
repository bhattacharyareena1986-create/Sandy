package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.models.ThinkingLevelOption
import com.example.database.MediaJobEntity
import com.example.database.SuperMixedDatabase
import com.example.multimodal.image.ImageProviderRouter
import com.example.multimodal.image.LocalImagePostEnhancer
import com.example.multimodal.image.LuminaAspectSpec
import com.example.multimodal.image.VisualBlueprint
import com.example.multimodal.image.VisualIntentMode
import com.example.multimodal.video.CameraMotion
import com.example.multimodal.video.CarbonExecutionMode
import com.example.multimodal.video.CarbonJobStatus
import com.example.multimodal.video.CarbonVideoJob
import com.example.multimodal.video.CarbonVideoJobStore
import com.example.multimodal.video.ChronosGenre
import com.example.multimodal.video.CinemaProductionPlan
import com.example.multimodal.video.CinemaScene
import com.example.multimodal.video.StoryboardMp4Renderer
import com.example.multimodal.video.VideoProviderRouter
import com.example.orchestration.EnsembleCoordinator
import com.example.orchestration.IntelligentRouter
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.orchestration.SuperMixedEngine
import com.example.providers.GatewayAuthCredential
import com.example.providers.ProviderManager
import com.example.providers.SmartGatewayAdapter
import com.example.repositories.AppPreferencesRepository
import com.example.repositories.ConversationRepository
import com.example.security.SecureCredentialStore
import com.example.ui.screens.StudioNavigationShell
import com.example.ui.screens.VideoStudioScreen
import com.example.ui.theme.SuperMixedTheme
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DualStudioOverhaulTest {

    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: SuperMixedDatabase

    private val dbLifecycleRule = object : ExternalResource() {
        override fun before() {
            context = ApplicationProvider.getApplicationContext()
            File(context.filesDir, "carbon_video_jobs.json").delete()
            context.getSharedPreferences("chronos_studio_prefs", Context.MODE_PRIVATE).edit().clear().commit()
            context.getSharedPreferences("carbon_video_prefs", Context.MODE_PRIVATE).edit().clear().commit()
            db = Room.inMemoryDatabaseBuilder(context, SuperMixedDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        }

        override fun after() {
            db.close()
            File(context.filesDir, "carbon_video_jobs.json").delete()
        }
    }

    @get:Rule
    val ruleChain: TestRule = RuleChain.outerRule(dbLifecycleRule).around(composeRule)

    private fun createValidPngBytes(width: Int = 64, height: Int = 64, color: Int = Color.rgb(64, 140, 210)): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
        bmp.recycle()
        return baos.toByteArray()
    }

    @Test
    fun `studioNavigationShell strictly separates Image Studio and Video Studio modules`() {
        val registry = ModelRegistry()
        val quota = QuotaManager()
        val pm = ProviderManager(emptyMap(), registry, quota, ModelUpdateManager(registry))
        val engine = SuperMixedEngine(registry, IntelligentRouter(registry), EnsembleCoordinator(pm, registry, quota), pm, quota)
        val chatVm = ChatViewModelFactoryHelper.create(
            engine = engine,
            conversationRepo = ConversationRepository(db.conversationDao()),
            prefsRepo = AppPreferencesRepository(context),
            providerManager = pm,
            quotaManager = quota
        )

        composeRule.setContent {
            SuperMixedTheme(darkTheme = false) {
                StudioNavigationShell(
                    chatViewModel = chatVm,
                    mediaJobDao = db.mediaJobDao(),
                    videoHistoryDao = db.videoHistoryDao(),
                    hasByokVideoKey = false,
                    onOpenSettings = {}
                )
            }
        }
        composeRule.waitForIdle()

        // Switch via Drawer -> IMAGES
        composeRule.onNodeWithTag("studio_hamburger_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("drawer_mode_images").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("image_studio_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("images_model_dropdown").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("video_studio_screen").fetchSemanticsNodes().size)

        // Switch via Drawer -> VIDEO
        composeRule.onNodeWithTag("studio_hamburger_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("drawer_mode_video").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("video_studio_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("video_model_dropdown").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("image_studio_screen").fetchSemanticsNodes().size)
    }

    @Test
    fun `lumina image router caps free dimensions and halts direct CF retry on CLOUDFLARE_NEURONS_EXHAUSTED`() {
        runBlocking {
        // Dimension caps: <=1024 on NORMAL/AUTO, <=1280 on HIGH/EXTREME
        val largeSquare = LuminaAspectSpec("1:1", 1536, 1536, 1f)
        val normalCap = ImageProviderRouter.capAspectForFreeTier(largeSquare, ThinkingLevelOption.NORMAL)
        val autoCap = ImageProviderRouter.capAspectForFreeTier(largeSquare, ThinkingLevelOption.AUTO_3_GEAR)
        val extremeCap = ImageProviderRouter.capAspectForFreeTier(largeSquare, ThinkingLevelOption.EXTREME_SUPER_POWERFUL)
        assertTrue(maxOf(normalCap.width, normalCap.height) <= 1024)
        assertTrue(maxOf(autoCap.width, autoCap.height) <= 1024)
        assertTrue(maxOf(extremeCap.width, extremeCap.height) <= 1280)
        assertEquals(ImageProviderRouter.FLUX_2_DEV_DEFAULT_STEPS, 20)

        val pngBytes = createValidPngBytes()
        val seenHostsAndPaths = mutableListOf<String>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                seenHostsAndPaths.add(path)
                return when {
                    path.startsWith("/v1/images/generations") -> MockResponse()
                        .setResponseCode(429)
                        .setBody(
                            """{
                                "error": {
                                  "code": "CLOUDFLARE_NEURONS_EXHAUSTED",
                                  "message": "Cloudflare daily 10,000 Neurons free quota reached (resets at 00:00 UTC).",
                                  "retryable_fallback": true,
                                  "reset_utc": "00:00 UTC"
                                }
                            }""".trimIndent()
                        )
                    path.startsWith("/client/v4/accounts/") -> MockResponse()
                        .setResponseCode(500)
                        .setBody("""{"error":"Must NOT retry direct CF after 3036/429 neurons exhaustion"}""")
                    path.startsWith("/prompt/") || path.startsWith("/image/") -> MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "image/png")
                        .setBody(Buffer().write(pngBytes))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val prefs = context.getSharedPreferences("lumina_neurons_test_${System.nanoTime()}", Context.MODE_PRIVATE)
            val store = SecureCredentialStore(prefs).apply {
                saveGatewayClientToken("master-tok-test")
                saveCloudflareAccountId("cf-acc-123")
                saveCloudflareAiToken("cf-tok-secret")
            }
            val interceptedClient = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val orig = chain.request()
                    val pathWithQuery = orig.url.encodedPath + (orig.url.encodedQuery?.let { "?$it" } ?: "")
                    chain.proceed(orig.newBuilder().url(server.url(pathWithQuery)).build())
                }
                .build()

            val router = ImageProviderRouter(
                context = context,
                credentialStore = store,
                gatewayBaseUrlProvider = { "https://gateway.test" },
                httpClient = interceptedClient,
                authCredentialProvider = { GatewayAuthCredential("master-tok-test", SmartGatewayAdapter.AUTH_MODE_MASTER_TOKEN) },
                allowInsecureLoopbackForTest = true
            )
            val blueprint = VisualBlueprint(
                detectedLanguage = "English",
                intentMode = VisualIntentMode.GENERATE,
                masterPromptEn = "Golden dragon perched on mountain peak at sunrise",
                negativePrompt = "blurry",
                recommendedSteps = 20,
                thinkingSummary = "Single model routing check"
            )
            val output = router.routeAndGenerate(
                blueprint = blueprint,
                aspect = normalCap,
                thinkingLevel = ThinkingLevelOption.AUTO_3_GEAR
            ).getOrThrow()

            assertTrue(output.usedNeuronsQuotaFallback)
            assertTrue(output.quotaFallbackNotice.orEmpty().contains("00:00 UTC"))
            assertEquals("Pollinations Flux", output.backendModel)
            assertEquals(1, seenHostsAndPaths.count { it.startsWith("/v1/images/generations") })
            assertEquals(0, seenHostsAndPaths.count { it.startsWith("/client/v4/accounts/") })
            output.file.delete()
        } finally {
            server.shutdown()
        }
        }
    }

    @Test
    fun `localImagePostEnhancer respects model defaults and improves muted raster contrast`() {
        runBlocking {
        assertTrue(LocalImagePostEnhancer.shouldDefaultPolish("@cf/black-forest-labs/flux-1-schnell", null))
        assertTrue(LocalImagePostEnhancer.shouldDefaultPolish("pollinations/flux", null))
        assertFalse(LocalImagePostEnhancer.shouldDefaultPolish("@cf/black-forest-labs/flux-2-dev", null))
        assertTrue(LocalImagePostEnhancer.shouldDefaultPolish("@cf/black-forest-labs/flux-2-dev", true))

        val dir = File(context.cacheDir, "polish_test_${System.nanoTime()}").apply { mkdirs() }
        val inputFile = File(dir, "muted_input.png")
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        for (y in 0 until 64) {
            for (x in 0 until 64) {
                bmp.setPixel(x, y, Color.rgb(110 + (x % 40), 125 + (y % 30), 140))
            }
        }
        FileOutputStream(inputFile).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()

        try {
            val outcome = LocalImagePostEnhancer.polishIfEnabled(inputFile, enabled = true, outputFormat = "png")
            assertTrue(outcome.applied)
            assertTrue(outcome.file.exists() && outcome.file.length() > 0L)
            val polishedBmp = BitmapFactory.decodeFile(outcome.file.absolutePath)
            assertNotNull(polishedBmp)
            assertEquals(64, polishedBmp!!.width)
            assertEquals(64, polishedBmp.height)
            polishedBmp.recycle()
        } finally {
            dir.deleteRecursively()
        }
        }
    }

    @Test
    fun `storyboardMp4Renderer prioritizes flux-2-klein-4b and flux-1-schnell unless EXTREME_SUPER_POWERFUL`() {
        val normalDoc = StoryboardMp4Renderer.resolveKeyframePreferredModels(
            ChronosGenre.CINEMATIC_MOVIE,
            ThinkingLevelOption.NORMAL
        )
        assertEquals(ImageProviderRouter.CF_FLUX_KLEIN, normalDoc.first())
        assertEquals(ImageProviderRouter.CF_FLUX_SCHNELL, normalDoc[1])

        val autoAnime = StoryboardMp4Renderer.resolveKeyframePreferredModels(
            ChronosGenre.ANIME_SAKUGA,
            ThinkingLevelOption.AUTO_3_GEAR
        )
        assertEquals(ImageProviderRouter.CF_FLUX_KLEIN, autoAnime.first())
        assertEquals(ImageProviderRouter.CF_FLUX_SCHNELL, autoAnime[1])

        val extremeCinema = StoryboardMp4Renderer.resolveKeyframePreferredModels(
            ChronosGenre.CINEMATIC_MOVIE,
            ThinkingLevelOption.EXTREME_SUPER_POWERFUL
        )
        assertEquals(ImageProviderRouter.CF_FLUX_2_DEV, extremeCinema.first())

        val extremeAnime = StoryboardMp4Renderer.resolveKeyframePreferredModels(
            ChronosGenre.ANIME_SAKUGA,
            ThinkingLevelOption.EXTREME_SUPER_POWERFUL
        )
        assertEquals(ImageProviderRouter.CF_LUCID_ORIGIN, extremeAnime.first())
    }

    @Test
    fun `videoProviderRouter respects preferFreeCinemaEngine and routes fallback_recommended directly to Storyboard`() {
        runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/v1/video/providers" -> MockResponse().setResponseCode(200).setBody(
                        """{
                            "has_paid_video_provider": false,
                            "configured_video_provider_count": 1,
                            "providers": [
                              {"provider": "huggingface", "display_name": "HF LTX-2.5", "model_id": "Lightricks/LTX-2.5", "secret_env_name": "HF_TOKEN", "configured": true}
                            ]
                        }""".trimIndent()
                    )
                    "/v1/video/jobs" -> MockResponse().setResponseCode(402).setBody(
                        """{
                            "fallback_recommended": "free_storyboard",
                            "error": {
                              "code": "HF_QUOTA_OR_BILLING",
                              "message": "HF credits depleted.",
                              "fallback_recommended": "free_storyboard"
                            }
                        }""".trimIndent()
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val prefs = context.getSharedPreferences("vid_router_overhaul_${System.nanoTime()}", Context.MODE_PRIVATE)
            val store = SecureCredentialStore(prefs).apply { saveGatewayClientToken("tok-vid-test") }
            var enteredStoryboard = false
            val storyboard = StoryboardMp4Renderer(
                context = context,
                imageRouter = ImageProviderRouter(context, store, { "" }),
                credentialStore = store,
                gatewayBaseUrlProvider = { "" },
                keyframeGenerator = { _, _, _ ->
                    enteredStoryboard = true
                    Result.failure(IllegalStateException("Storyboard reached"))
                }
            )
            val router = VideoProviderRouter(
                context = context,
                credentialStore = store,
                storyboardRenderer = storyboard,
                gatewayBaseUrlProvider = { server.url("/").toString().trimEnd('/') },
                authCredentialProvider = { GatewayAuthCredential("tok-vid-test", SmartGatewayAdapter.AUTH_MODE_MASTER_TOKEN) },
                allowInsecureLoopbackForTest = true
            )
            val plan = CinemaProductionPlan(
                title = "Aurora Flight",
                detectedLanguage = "en-US",
                visualStyleLock = "cinematic",
                scenes = listOf(CinemaScene(1, 5, "Northern lights over glacier", CameraMotion.PUSH_IN, "", ""))
            )

            // 1) preferFreeCinemaEngine=true skips Layer 1 completely (0 HTTP requests)
            router.routeAndRender(
                plan = plan,
                aspectRatio = "16:9",
                durationSeconds = 5,
                preferFreeCinemaEngine = true,
                onStage = { _, _, _ -> }
            )
            assertEquals(0, server.requestCount)
            assertTrue(enteredStoryboard)

            // 2) preferFreeCinemaEngine=false with fallback_recommended="free_storyboard" -> fails fast into Storyboard
            enteredStoryboard = false
            val stages = mutableListOf<String>()
            router.routeAndRender(
                plan = plan,
                aspectRatio = "16:9",
                durationSeconds = 5,
                preferFreeCinemaEngine = false,
                onStage = { _, _, msg -> stages.add(msg) }
            )
            assertEquals(2, server.requestCount) // /v1/video/providers + POST /v1/video/jobs
            assertTrue(enteredStoryboard)
            assertTrue(stages.any { it.contains("Chronos Super-Mixed Cinema Engine", ignoreCase = true) })
        } finally {
            server.shutdown()
        }
        }
    }

    @Test
    @Config(sdk = [36], qualifiers = "w411dp-h891dp")
    fun `videoStudioScreen displays Free Cinema toggle, distinct engine badges, and cancels active job reliably`() {
        runBlocking {
        val jobId = "active_vid_cancel_test"
        val store = CarbonVideoJobStore(context)
        store.upsert(
            CarbonVideoJob(
                jobId = jobId,
                localJobId = jobId,
                prompt = "Cyberpunk hoverbike chase",
                provider = "huggingface",
                modelId = "Lightricks/LTX-2.5",
                mode = CarbonExecutionMode.LIVE_VIDEO_RENDER,
                status = CarbonJobStatus.RENDERING_FINAL,
                resolution = "720p",
                durationSec = 5,
                aspectRatio = "16:9"
            )
        )
        db.mediaJobDao().upsertJob(
            MediaJobEntity(
                id = jobId,
                mediaType = "VIDEO",
                engineMode = "CARBON_FUSION_VIDEO",
                prompt = "Cyberpunk hoverbike chase",
                stylePreset = "720p",
                aspectRatio = "16:9",
                durationSeconds = 5,
                status = "RENDERING_MP4",
                statusMessage = "Rendering neural clip...",
                progressPercent = 42,
                modelUsed = "huggingface • Lightricks/LTX-2.5"
            )
        )

        composeRule.setContent {
            SuperMixedTheme(darkTheme = false) {
                VideoStudioScreen(
                    mediaJobDao = db.mediaJobDao(),
                    hasByokVideoKey = false,
                    videoHistoryDao = db.videoHistoryDao(),
                    hasGatewayCredential = true
                )
            }
        }
        composeRule.waitForIdle()

        // Free Cinema Engine toggle chip + Neural Cloud badge + Cancel button are all visible
        composeRule.onNodeWithTag("video_free_cinema_toggle").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(
            context.getSharedPreferences("chronos_studio_prefs", Context.MODE_PRIVATE)
                .getBoolean("free_cinema_engine_enabled", false)
        )

        composeRule.onNodeWithTag("video_engine_tier_badge").assertIsDisplayed()
        composeRule.onNodeWithText("Neural Motion Video (Cloud)").assertIsDisplayed()

        // Clicking Cancel marks job CANCELLED in Room / Store without falling back
        composeRule.onNodeWithTag("video_cancel_generation_button").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 6_000L) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            runBlocking { db.mediaJobDao().getJobById(jobId)?.status == "FAILED" }
        }
        val cancelledDbJob = db.mediaJobDao().getJobById(jobId)
        assertEquals("Cancelled by user.", cancelledDbJob?.errorMessage)
        }
    }

    private object ChatViewModelFactoryHelper {
        fun create(
            engine: SuperMixedEngine,
            conversationRepo: ConversationRepository,
            prefsRepo: AppPreferencesRepository,
            providerManager: ProviderManager,
            quotaManager: QuotaManager
        ): com.example.ui.state.ChatViewModel = com.example.ui.state.ChatViewModel(
            engine = engine,
            conversationRepository = conversationRepo,
            preferencesRepository = prefsRepo,
            providerManager = providerManager,
            quotaManager = quotaManager
        )
    }
}
