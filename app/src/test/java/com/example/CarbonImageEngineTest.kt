package com.example

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.database.SuperMixedDatabase
import com.example.fusion.CarbonThinkingTier
import com.example.multimodal.image.CarbonImageBillingGuardException
import com.example.multimodal.image.CarbonImageProjectStore
import com.example.multimodal.image.CarbonImageRepository
import com.example.multimodal.image.CarbonImageRoutingMode
import com.example.multimodal.image.CarbonImageVersion
import com.example.multimodal.image.CarbonSubjectSheet
import com.example.multimodal.image.VisualThinkingMode
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.providers.ProviderManager
import com.example.repositories.AppPreferencesRepository
import com.example.repositories.ConnectionMode
import com.example.repositories.ConversationRepository
import com.example.security.AuthMode
import com.example.security.KeyCipher
import com.example.security.OwnerAuthManager
import com.example.security.SecureCredentialStore
import com.example.ui.screens.ImageStudioScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.state.SettingsViewModel
import com.example.ui.theme.SuperMixedTheme
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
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
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CarbonImageEngineTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: SuperMixedDatabase

    companion object {
        private const val SAMPLE_PNG_B64 =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "carbon_image_projects").deleteRecursively()
        db = Room.inMemoryDatabaseBuilder(context, SuperMixedDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
        File(context.filesDir, "carbon_image_projects").deleteRecursively()
    }

    private fun repoAgainst(server: MockWebServer): CarbonImageRepository {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val orig = chain.request()
                val pathWithQuery = orig.url.encodedPath + (orig.url.encodedQuery?.let { "?$it" } ?: "")
                chain.proceed(orig.newBuilder().url(server.url(pathWithQuery)).build())
            }
            .build()
        return CarbonImageRepository(
            context = context,
            gatewayBaseUrlProvider = { "https://sandy.bhattacharyareena1986.workers.dev" },
            authCredentialProvider = { _ -> "firebase-jwt-image-test" },
            projectStore = CarbonImageProjectStore(context),
            httpClient = client
        )
    }

    @Test
    fun `six visual thinking modes and fifteen routing modes are strictly defined and Room version remains 7`() {
        assertEquals(6, VisualThinkingMode.entries.size)
        assertEquals(15, CarbonImageRoutingMode.entries.size)
        assertEquals(7, db.openHelper.readableDatabase.version)
    }

    @Test
    fun `carbon fusion capability registry and omni route readiness states parse honestly`() {
        val rawRegistry = """{
            "engine": "CARBON_FUSION_AI_4_LAYER_ORCHESTRATOR",
            "orchestration_truth": "Virtual 4-layer orchestration router — neural weights are never merged.",
            "summary": { "total_models": 22, "free_zero_cost_active": 5, "configured_live": 1, "byok_requires_key": 16 },
            "models": [
                {
                    "id": "seedream-5-5-261101",
                    "provider": "seedream",
                    "display_name": "ByteDance Seedream 5.5",
                    "modality": "image",
                    "capabilities": ["T2I", "I2I"],
                    "supported_aspect_ratios": ["1:1", "16:9"],
                    "cost_tier": "STANDARD",
                    "auth_env_key": "SEEDREAM_API_KEY",
                    "deprecation_status": "ACTIVE",
                    "readiness_state": "CONFIGURED_LIVE",
                    "notes": "Seedream 5.5 adapter"
                },
                {
                    "id": "gen4.5",
                    "provider": "runway",
                    "display_name": "Runway Gen-4.5",
                    "modality": "video",
                    "capabilities": ["T2V", "I2V"],
                    "supported_aspect_ratios": ["16:9", "9:16"],
                    "max_duration_sec": 10,
                    "cost_tier": "PREMIUM",
                    "auth_env_key": "RUNWAY_API_KEY",
                    "deprecation_status": "ACTIVE",
                    "readiness_state": "BYOK_REQUIRES_KEY",
                    "notes": "Runway Gen-4.5"
                }
            ]
        }"""
        val snapshot = com.example.fusion.CapabilityRegistrySnapshot.fromJson(org.json.JSONObject(rawRegistry))
        assertEquals(22, snapshot.totalModels)
        assertEquals(5, snapshot.freeZeroCostActive)
        assertEquals(com.example.fusion.CarbonReadinessState.CONFIGURED_LIVE, snapshot.models[0].readinessState)
        assertEquals(com.example.fusion.CarbonReadinessState.BYOK_REQUIRES_KEY, snapshot.models[1].readinessState)

        val route = com.example.fusion.OmniRouteDecision.fromJson(
            org.json.JSONObject(
                """{"target":"IMAGE_LUMINA","thinking_tier":"L3_CRITICAL_THINK","confidence":0.9,"rationale":"ok","readiness_state":"FREE_ZERO_COST_ACTIVE","fallback_chain":["@cf/black-forest-labs/flux-1-schnell"]}"""
            )
        )
        assertEquals(com.example.fusion.CarbonReadinessState.FREE_ZERO_COST_ACTIVE, route.readinessState)
        assertEquals(listOf("@cf/black-forest-labs/flux-1-schnell"), route.fallbackChain)
    }

    @Test
    fun `fetchProviders planImage generateImage Tier 0 and 402 Zero-Spend Guard work end-to-end`() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/v1/image/providers") -> MockResponse().setResponseCode(200).setBody(
                        """{
                            "engine": "CARBON_FUSION_IMAGE_INTELLIGENCE",
                            "tier_0_free_active": true,
                            "configured_paid_provider_count": 0,
                            "providers": [
                              {
                                "provider": "cloudflare_flux",
                                "display_name": "Cloudflare Workers AI Free FLUX (Tier 0)",
                                "default_model_id": "@cf/black-forest-labs/flux-1-schnell",
                                "tier": "tier_0_free",
                                "secret_env_name": "env.AI",
                                "configured": true,
                                "resolutions": ["1K"],
                                "max_resolution": "1K",
                                "max_reference_images": 4,
                                "supports_transparent_png": false,
                                "supports_svg_vector": false,
                                "supports_mask_edit": false,
                                "supports_layer_decompose": false,
                                "notes": "Tier 0 free active"
                              }
                            ]
                        }""".trimIndent()
                    )
                    path.startsWith("/v1/image/plan") -> MockResponse().setResponseCode(200).setBody(
                        """{
                            "engine": "CARBON_FUSION_IMAGE_INTELLIGENCE",
                            "tier_0_free_available": true,
                            "recommended_provider": "cloudflare_flux",
                            "zero_spend_notice": "Tier 0 FLUX Free active ($0.00)",
                            "blueprint": {
                              "thinking_mode": "ULTIMATE_MAXIMUM_VISUAL",
                              "detected_language": "Bengali",
                              "intent": "poster_thumbnail",
                              "creative_brief": {
                                "title": "Festive Poster",
                                "style_direction": "Editorial warmth",
                                "camera_framing": "Balanced portrait canvas"
                              },
                              "director_plan": "Hero centered under top typography safe area",
                              "scene_graph": {"negative_space_zones": ["top_band"]},
                              "material_lighting": {"lighting_rig": "Golden key light", "materials": ["matte gold", "silk"]},
                              "typography": {
                                "blocks": [{"exact_text": "শুভ বিজয়া", "is_non_latin": true}]
                              },
                              "master_prompt_en": "Festive Durga Puja poster with glowing brass diyas",
                              "negative_prompt": "blurry",
                              "quality_rubric": ["Crisp typography", "Balanced warmth"],
                              "think_engine_used": "Free LLM + Visual Director"
                            },
                            "ranked_providers": [
                              {"provider": "cloudflare_flux", "requirement_warnings": []}
                            ],
                            "cost_matrix": [
                              {"provider": "cloudflare_flux", "model_id": "@cf/black-forest-labs/flux-1-schnell", "tier": "tier_0_free", "resolution": "1K", "image_count": 1, "unit_cost_usd": 0.0, "estimated_cost_usd": 0.0, "billing_notes": "Free"}
                            ]
                        }""".trimIndent()
                    )
                    path.startsWith("/v1/image/generate") -> {
                        val req = request.body.readUtf8()
                        if (req.contains("gpt_image_2_6") && !req.contains("confirmPaidRender")) {
                            MockResponse().setResponseCode(402).setBody(
                                """{"error":{"type":"billing_guard_required","estimated_cost_usd":0.12,"message":"Confirm paid render before spend."}}"""
                            )
                        } else {
                            MockResponse().setResponseCode(200).setBody(
                                """{
                                    "engine": "CARBON_FUSION_IMAGE_INTELLIGENCE",
                                    "provider": "cloudflare_flux",
                                    "model_id": "@cf/black-forest-labs/flux-1-schnell",
                                    "tier": "tier_0_free",
                                    "estimated_cost_usd": 0.0,
                                    "requirement_warnings": [],
                                    "artifacts": [
                                      {"index": 0, "mime_type": "image/png", "b64_json": "$SAMPLE_PNG_B64"}
                                    ]
                                }""".trimIndent()
                            )
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val repo = repoAgainst(server)

            val provSnap = repo.fetchProviders().getOrThrow()
            assertTrue(provSnap.tier0FreeActive)
            assertEquals(0, provSnap.configuredPaidProviderCount)

            val plan = repo.planImage(
                prompt = "Festive poster \"শুভ বিজয়া\"",
                thinkingMode = VisualThinkingMode.ULTIMATE_MAXIMUM_VISUAL,
                routingMode = CarbonImageRoutingMode.AUTO,
                aspectRatio = "9:16",
                resolution = "1K",
                outputFormat = "png",
                background = "opaque",
                numberOfImages = 1,
                exactText = "শুভ বিজয়া"
            ).getOrThrow()
            assertEquals("Bengali", plan.blueprint.detectedLanguage)
            assertTrue(plan.blueprint.nonLatinTypographyDetected)
            assertEquals("cloudflare_flux", plan.recommendedProvider)

            val gen = repo.generateImage(
                prompt = "Wolf in snow",
                thinkingMode = VisualThinkingMode.CRITICAL_VISUAL,
                routingMode = CarbonImageRoutingMode.CF_FLUX_SCHNELL,
                aspectRatio = "1:1",
                resolution = "1K",
                outputFormat = "png",
                background = "opaque",
                numberOfImages = 1
            ).getOrThrow()
            assertEquals(0.0, gen.estimatedCostUsd, 0.0001)
            assertTrue(File(gen.savedArtifacts.first().localPath).exists())

            val blockedPaid = repo.generateImage(
                prompt = "Studio watch",
                thinkingMode = VisualThinkingMode.HIGH_VISUAL,
                routingMode = CarbonImageRoutingMode.GPT_IMAGE_2_6,
                aspectRatio = "1:1",
                resolution = "2K",
                outputFormat = "png",
                background = "opaque",
                numberOfImages = 1,
                confirmPaidRender = false
            )
            assertTrue(blockedPaid.isFailure)
            assertTrue(blockedPaid.exceptionOrNull() is CarbonImageBillingGuardException)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `project store persists versions and subject sheets across restarts and canvas overlay writes valid file`() {
        val store1 = CarbonImageProjectStore(context)
        val tmpImg = File(store1.assetsDir(), "src_sample.png")
        val bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        FileOutputStream(tmpImg).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()

        val p1 = store1.createOrAppendVersion(
            projectId = null,
            title = "Forest Wolf",
            aspectRatio = "16:9",
            version = CarbonImageVersion(
                versionId = "ver_1",
                label = "v1",
                prompt = "Timber wolf in mist",
                provider = "cloudflare_flux",
                modelId = "@cf/black-forest-labs/flux-1-schnell",
                localImagePath = tmpImg.absolutePath,
                estimatedCostUsd = 0.0
            )
        )
        store1.saveSubjectSheet(
            CarbonSubjectSheet(
                subjectId = "subj_wolf",
                name = "Silver Wolf",
                primaryImagePath = tmpImg.absolutePath,
                description = "Silver winter timber wolf"
            )
        )

        val store2 = CarbonImageProjectStore(context)
        assertEquals(1, store2.projects.value.size)
        assertEquals(p1.projectId, store2.projects.value.first().projectId)
        assertEquals("v1", store2.projects.value.first().versions.first().label)
        assertEquals(1, store2.subjects.value.size)
        assertTrue(store2.subjects.value.first().compatibleWithChronosVideo)

        val repo = CarbonImageRepository(
            context = context,
            gatewayBaseUrlProvider = { "" },
            authCredentialProvider = { null },
            projectStore = store2
        )
        val overlaid = repo.renderCrispTextOverlayBitmap(tmpImg, "শুভ নববর্ষ")
        assertNotNull(overlaid)
        assertTrue(overlaid!!.exists() && overlaid.length() > 0L)
    }

    @Test
    fun `ImageStudioScreen renders decluttered clean canvas, consolidates settings into sheet, and hides Key Off clutter`() {
        composeRule.setContent {
            SuperMixedTheme {
                ImageStudioScreen(
                    mediaJobDao = db.mediaJobDao(),
                    hasGatewayCredential = false,
                    hasByokImageKey = false,
                    isFirebaseReady = true
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("image_studio_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("image_active_status_pill").assertIsDisplayed()
        composeRule.onNodeWithTag("carbon_image_projects_button").assertIsDisplayed()
        composeRule.onNodeWithTag("image_settings_button").assertIsDisplayed()
        composeRule.onNodeWithTag("image_signin_cta_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("image_signin_cta_button").performScrollTo().assertIsDisplayed()

        // Removed overlapping bars must stay absent
        composeRule.onNodeWithTag("image_thinking_dropdown").assertDoesNotExist()
        composeRule.onNodeWithTag("carbon_image_thinking_dropdown").assertDoesNotExist()
        composeRule.onNodeWithTag("carbon_image_routing_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("carbon_image_options_toggle").assertDoesNotExist()
        assertEquals(0, composeRule.onAllNodesWithText("(Key Off)", substring = true).fetchSemanticsNodes().size)

        // Open consolidated Image Settings bottom sheet from top header tune button
        composeRule.onNodeWithTag("image_settings_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("image_settings_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("image_aspect_auto").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("image_res_2k").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("image_fmt_webp").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("image_visual_mode_critical_visual").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("image_tier_auto").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("image_tier_l7").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("image_six_slot_selector").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("image_slot_1_lumina_supermix").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("image_free_only_toggle").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("image_engine_gemini_byok").assertDoesNotExist()
        composeRule.onNodeWithTag("image_batch_1").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("image_exact_text_input").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("image_transparent_switch").performScrollTo().assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("(Key Off)", substring = true).fetchSemanticsNodes().size)
    }

    @Test
    fun `CarbonThinkingTier resolveAutoTier scales image depth automatically without UI toggles`() {
        assertEquals(
            CarbonThinkingTier.L1_HIGH_BASELINE,
            CarbonThinkingTier.resolveAutoTier(prompt = "Red apple", hasReferences = false)
        )
        assertEquals(
            CarbonThinkingTier.L5_MAXIMUM_THINK,
            CarbonThinkingTier.resolveAutoTier(prompt = "Poster banner", hasReferences = false, exactText = "OPEN 2026")
        )
        assertEquals(
            CarbonThinkingTier.L7_OMNI_FUSION,
            CarbonThinkingTier.resolveAutoTier(
                prompt = "Cinematic anime ultra detailed dragon portrait in golden hour lighting with exact text layout",
                hasReferences = true
            )
        )
    }

    @Test
    @Config(sdk = [36], qualifiers = "w411dp-h891dp")
    fun `SettingsScreen shows read-only Carbon Image Providers card while preserving blue banner and Video card`() {
        val prefs = context.getSharedPreferences("test_img_settings_prefs_${System.nanoTime()}", Context.MODE_PRIVATE)
        val cipher = object : KeyCipher {
            override fun encrypt(plaintext: String): String = plaintext
            override fun decrypt(ciphertext: String): String? = ciphertext
        }
        val credStore = SecureCredentialStore(prefs, cipher)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/v1/image/providers") -> MockResponse().setResponseCode(200).setBody(
                        """{
                            "engine": "CARBON_FUSION_IMAGE_INTELLIGENCE",
                            "tier_0_free_active": true,
                            "configured_paid_provider_count": 0,
                            "providers": [
                              {
                                "provider": "cloudflare_flux",
                                "display_name": "CF FLUX Free",
                                "default_model_id": "@cf/black-forest-labs/flux-1-schnell",
                                "tier": "tier_0_free",
                                "secret_env_name": "env.AI",
                                "configured": true
                              }
                            ]
                        }""".trimIndent()
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val registry = ModelRegistry()
            val quota = QuotaManager()
            val pm = ProviderManager(
                adapters = emptyMap(),
                modelRegistry = registry,
                quotaManager = quota,
                modelUpdateManager = ModelUpdateManager(registry),
                connectionModeProvider = { ConnectionMode.SMART_GATEWAY }
            )
            val repo = repoAgainst(server)
            val vm = SettingsViewModel(
                credentialStore = credStore,
                ownerAuthManager = OwnerAuthManager(credStore),
                providerManager = pm,
                modelRegistry = registry,
                quotaManager = quota,
                preferencesRepository = AppPreferencesRepository(context),
                conversationRepository = ConversationRepository(db.conversationDao()),
                usageDao = db.usageDao(),
                carbonImageRepository = repo
            )

            composeRule.setContent {
                SuperMixedTheme(darkTheme = false) {
                    SettingsScreen(
                        viewModel = vm,
                        onNavigateBack = {},
                        authMode = AuthMode.GOOGLE_FIREBASE,
                        isFirebaseReady = true
                    )
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("settings_list")
                .performScrollToNode(hasTestTag("gateway_activation_banner"))
            composeRule.onNodeWithTag("gateway_activation_banner").assertIsDisplayed()
            composeRule.onNodeWithTag("carbon_video_providers_status_card").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("carbon_image_providers_status_card").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("carbon_image_providers_refresh").performScrollTo().assertIsDisplayed().performClick()

            composeRule.waitUntil(timeoutMillis = 10_000L) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                vm.uiState.value.carbonImageProviders != null && !vm.uiState.value.isLoadingCarbonImageProviders
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("carbon_image_providers_status_card").assertIsDisplayed()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `planImageParallelFusion merges fast typography with deep lighting and falls back cleanly on timeout or error`() = runBlocking {
        // Case 1: Deep branch succeeds -> merged blueprint combines fast typography & deep lighting
        val okServer = MockWebServer()
        okServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path.orEmpty().startsWith("/v1/image/plan")) {
                    return MockResponse().setResponseCode(200).setBody(
                        """{
                            "tier_0_free_available": true,
                            "recommended_provider": "cloudflare_flux",
                            "blueprint": {
                                "thinking_mode": "omni_fusion",
                                "creative_brief": {
                                    "title": "Deep Neon Poster"
                                },
                                "material_lighting": {
                                    "lighting_rig": "Volumetric cyan key + magenta rim backlight",
                                    "materials": ["brushed chrome", "rain-slick concrete"]
                                },
                                "master_prompt_en": "Cyberpunk street scene with wet asphalt reflections"
                            },
                            "cost_matrix": [{
                                "provider": "cloudflare_flux",
                                "model_id": "@cf/black-forest-labs/flux-2-dev",
                                "tier": "tier_0_free",
                                "resolution": "1K",
                                "image_count": 1,
                                "unit_cost_usd": 0.0,
                                "estimated_cost_usd": 0.0,
                                "billing_notes": "Free"
                            }],
                            "ranked_providers": []
                        }""".trimIndent()
                    )
                }
                return MockResponse().setResponseCode(404)
            }
        }
        okServer.start()
        try {
            val repo = repoAgainst(okServer)
            val dual = repo.planImageParallelFusion(
                prompt = "Cyberpunk poster",
                routingMode = CarbonImageRoutingMode.AUTO,
                aspectRatio = "4:5",
                resolution = "1K",
                outputFormat = "png",
                background = "opaque",
                numberOfImages = 1,
                exactText = "SANDY 2026"
            )
            assertFalse(dual.usedDeepFallback)
            assertTrue(dual.mergedPlan.blueprint.lightingRig.contains("Volumetric cyan"))
            assertTrue(dual.mergedPlan.blueprint.exactTypographyTexts.contains("SANDY 2026"))
            assertTrue(dual.mergedPlan.blueprint.masterPromptEn.contains("SANDY 2026"))
        } finally {
            okServer.shutdown()
        }

        // Case 2: Deep branch fails (500) -> graceful fallback to fast L1-L2 branch with $0.00 cost
        val errServer = MockWebServer()
        errServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(500).setBody("""{"error":"upstream_down"}""")
        }
        errServer.start()
        try {
            val repo = repoAgainst(errServer)
            val fallback = repo.planImageParallelFusion(
                prompt = "Mountain sunrise",
                routingMode = CarbonImageRoutingMode.AUTO,
                aspectRatio = "16:9",
                resolution = "1K",
                outputFormat = "png",
                background = "opaque",
                numberOfImages = 1
            )
            assertTrue(fallback.usedDeepFallback)
            assertEquals(0.0, fallback.mergedPlan.costMatrix.first().estimatedCostUsd, 0.0001)
            assertTrue(fallback.fusedBrainLabel.contains("Fallback"))
        } finally {
            errServer.shutdown()
        }
    }

    @Test
    fun `generateFreeSuperMixParallel scores multi-engine candidates, promotes winner, and preserves secondary render`() = runBlocking {
        val baos1 = java.io.ByteArrayOutputStream()
        Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply {
            compress(Bitmap.CompressFormat.PNG, 100, baos1)
            recycle()
        }
        val baos2 = java.io.ByteArrayOutputStream()
        Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888).apply {
            compress(Bitmap.CompressFormat.PNG, 100, baos2)
            recycle()
        }
        val b64Small = android.util.Base64.encodeToString(baos1.toByteArray(), android.util.Base64.NO_WRAP)
        val b64Large = android.util.Base64.encodeToString(baos2.toByteArray(), android.util.Base64.NO_WRAP)

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path.orEmpty().startsWith("/v1/images/multi")) {
                    return MockResponse().setResponseCode(200).setBody(
                        """{
                            "results": [
                                {"ok": true, "model": "@cf/black-forest-labs/flux-1-schnell", "latency_ms": 900, "b64_json": "$b64Small"},
                                {"ok": true, "model": "@cf/black-forest-labs/flux-2-dev", "latency_ms": 1800, "b64_json": "$b64Large"}
                            ]
                        }""".trimIndent()
                    )
                }
                return MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val repo = repoAgainst(server)
            val res = repo.generateFreeSuperMixParallel(
                prompt = "Golden eagle in snow",
                blueprint = null,
                aspectRatio = "1:1",
                resolution = "1K",
                outputFormat = "png",
                background = "opaque"
            )
            assertTrue("Expected success, got ${res.exceptionOrNull()}", res.isSuccess)
            val out = res.getOrThrow()
            assertEquals(2, out.parallelCandidates.size)
            assertEquals(0.0, out.estimatedCostUsd, 0.0001)
            val winner = out.parallelCandidates.first { it.isWinner }
            assertEquals("@cf/black-forest-labs/flux-2-dev", winner.modelId)
            assertEquals(winner.localFilePath, out.savedArtifacts.first().localPath)
        } finally {
            server.shutdown()
        }
    }
}
