package com.example

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.database.SuperMixedDatabase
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
    fun `six visual thinking modes and thirteen routing modes are strictly defined and Room version remains 7`() {
        assertEquals(6, VisualThinkingMode.entries.size)
        assertEquals(13, CarbonImageRoutingMode.entries.size)
        assertEquals(7, db.openHelper.readableDatabase.version)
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
    fun `ImageStudioScreen renders carbon visual thinking modes and routing chips cleanly`() {
        composeRule.setContent {
            SuperMixedTheme {
                ImageStudioScreen(mediaJobDao = db.mediaJobDao())
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("image_studio_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("image_thinking_dropdown").assertIsDisplayed()
        composeRule.onNodeWithTag("carbon_image_thinking_dropdown").assertIsDisplayed()
        composeRule.onNodeWithTag("carbon_image_projects_button").assertIsDisplayed()
        composeRule.onNodeWithTag("carbon_image_routing_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("carbon_image_options_toggle").assertIsDisplayed()

        composeRule.onNodeWithTag("carbon_image_thinking_dropdown").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("visual_mode_ultimate_maximum_visual").assertIsDisplayed()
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
}
