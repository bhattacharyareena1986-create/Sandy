package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.database.MediaJobEntity
import com.example.database.SuperMixedDatabase
import com.example.fusion.CarbonThinkingTier
import com.example.multimodal.video.CarbonBillingGuardException
import com.example.multimodal.video.CarbonExecutionMode
import com.example.multimodal.video.CarbonJobStatus
import com.example.multimodal.video.CarbonVideoJobStore
import com.example.multimodal.video.CarbonVideoRepository
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.providers.GatewayAuthCredential
import com.example.providers.ProviderManager
import com.example.providers.SmartGatewayAdapter
import com.example.repositories.AppPreferencesRepository
import com.example.repositories.ConnectionMode
import com.example.repositories.ConversationRepository
import com.example.security.AuthMode
import com.example.security.KeyCipher
import com.example.security.OwnerAuthManager
import com.example.security.SecureCredentialStore
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.VideoStudioScreen
import com.example.ui.state.SettingsViewModel
import com.example.ui.theme.SuperMixedTheme
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CarbonVideoEngineTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: SuperMixedDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "carbon_video_jobs.json").delete()
        db = Room.inMemoryDatabaseBuilder(context, SuperMixedDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
        File(context.filesDir, "carbon_video_jobs.json").delete()
    }

    private fun repoAgainst(
        server: MockWebServer,
        hasAuth: Boolean = true,
        validateDownloadedMp4: Boolean = false
    ): CarbonVideoRepository {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val orig = chain.request()
                val pathWithQuery = orig.url.encodedPath + (orig.url.encodedQuery?.let { "?$it" } ?: "")
                chain.proceed(orig.newBuilder().url(server.url(pathWithQuery)).build())
            }
            .build()
        return CarbonVideoRepository(
            context = context,
            gatewayBaseUrlProvider = { "https://sandy.bhattacharyareena1986.workers.dev" },
            authCredentialProvider = { _ ->
                if (!hasAuth) null else GatewayAuthCredential(
                    token = "firebase-jwt-carbon-test",
                    authMode = SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT
                )
            },
            jobStore = CarbonVideoJobStore(context),
            client = client,
            validateDownloadedMp4 = validateDownloadedMp4
        )
    }

    @Test
    fun `fetchProviders and free director plan return honest free mode when zero paid keys are set`() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/v1/video/providers") -> MockResponse().setResponseCode(200).setBody(
                        """{
                            "engine": "CARBON_FUSION_VIDEO_INTELLIGENCE",
                            "free_director_mode_available": true,
                            "has_paid_video_provider": false,
                            "configured_video_provider_count": 0,
                            "providers": [
                              {
                                "provider": "kling",
                                "display_name": "Kling 4.5 Preview",
                                "model_id": "kling-v2-1",
                                "secret_env_name": "KLING_API_KEY",
                                "configured": false,
                                "min_duration_sec": 3,
                                "max_duration_sec": 15,
                                "resolutions": ["480p", "720p", "1080p", "4k"],
                                "aspect_ratios": ["16:9", "9:16", "1:1"],
                                "max_reference_images": 4,
                                "max_reference_videos": 1,
                                "max_reference_audios": 1,
                                "supports_draft_first": true,
                                "supports_conversational_edit": false,
                                "supports_native_audio": true,
                                "supports_first_last_frame": true,
                                "first_last_frame_max_sec": 8,
                                "retention_hours": 48,
                                "notes": "Set KLING_API_KEY"
                              }
                            ]
                        }""".trimIndent()
                    )
                    path.startsWith("/v1/video/plan") -> MockResponse().setResponseCode(200).setBody(
                        """{
                            "mode": "FREE_DIRECTOR_STORYBOARD_MODE",
                            "free_director_mode_available": true,
                            "has_paid_video_provider": false,
                            "recommended_provider": null,
                            "ranked_providers": [],
                            "cost_matrix": [],
                            "zero_spend_notice": "No paid video keys set on Cloudflare ($0.00 Free Storyboard Mode).",
                            "blueprint": {
                              "title": "Neon Samurai Rain",
                              "intent": "FREE_STORYBOARD_PLAN",
                              "aspect_ratio": "16:9",
                              "target_duration_sec": 8,
                              "resolution_tier": "720p",
                              "include_audio": true,
                              "continuity_bible": {
                                "character_sheets": ["Ronin coat, cracked visor"],
                                "creature_or_object_anatomy": ["Katana rain droplets"],
                                "environment_lighting": "Neon cyan and magenta reflections",
                                "color_palette": "Deep obsidian with neon cyan accents",
                                "lens_and_film_look": "35mm anamorphic 24fps"
                              },
                              "shots": [
                                {
                                  "shot_id": 1,
                                  "duration_sec": 4,
                                  "camera_movement": "24mm slow push-in",
                                  "subject_action": "Samurai stands in neon rain",
                                  "physics_constraints": "Coherent rain bounce on armor",
                                  "dialogue_with_speaker": "",
                                  "sfx_and_ambience": "Heavy rain and distant thunder",
                                  "transition_to_next": "Match cut"
                                }
                              ],
                              "compiled_prompts": {
                                "gemini_omni": "Gemini Omni prompt",
                                "kling": "Kling Shot 1 prompt",
                                "meta_muse": "Meta Muse prompt",
                                "seedance": "Seedance prompt",
                                "wan": "Wan prompt",
                                "veo": "Veo prompt"
                              },
                              "planner_provider": "carbon-deterministic",
                              "planner_model": "4d-director-blueprint-v1",
                              "planner_mode": "DETERMINISTIC_BLUEPRINT"
                            }
                        }""".trimIndent()
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val repo = repoAgainst(server)
            val snap = repo.fetchProviders().getOrThrow()
            assertFalse(snap.hasPaidVideoProvider)
            assertEquals(0, snap.configuredVideoProviderCount)
            assertEquals("kling", snap.providers.first().provider)

            val plan = repo.planVideo(prompt = "Neon samurai in rain", freePlanMode = true).getOrThrow()
            assertEquals(CarbonExecutionMode.FREE_DIRECTOR_STORYBOARD_MODE, plan.mode)
            assertEquals("Neon Samurai Rain", plan.blueprint.title)
            assertEquals(6, plan.blueprint.compiledPrompts.asDisplayPairs().size)

            // Unauthenticated offline fallback also yields FREE_DIRECTOR_STORYBOARD_MODE without network failure
            val offlineRepo = repoAgainst(server, hasAuth = false)
            val offlinePlan = offlineRepo.planVideo(prompt = "Cyberpunk alley cat").getOrThrow()
            assertEquals(CarbonExecutionMode.FREE_DIRECTOR_STORYBOARD_MODE, offlinePlan.mode)
            assertTrue(offlinePlan.blueprint.shots.isNotEmpty())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `zero spend billing guard blocks unconfirmed paid renders locally and on HTTP 402`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(402).setBody(
                """{
                    "error": {
                      "code": "ZERO_SPEND_BILLING_GUARD",
                      "message": "Server blocked paid video dispatch above cap.",
                      "estimated_cost_usd": 1.60
                    }
                }""".trimIndent()
            )
        )
        server.start()
        try {
            val repo = repoAgainst(server)

            // Client-side guard blocks confirmPaidRender=false BEFORE hitting network
            val localDenied = repo.createVideoJob(
                prompt = "Test clip",
                provider = "kling",
                freePlanMode = false,
                confirmPaidRender = false,
                maxApprovedCostUsd = 1.0,
                estimatedExpectedCostUsd = 0.40
            )
            assertTrue(localDenied.isFailure)
            assertTrue(localDenied.exceptionOrNull() is CarbonBillingGuardException)
            assertEquals(0, server.requestCount)

            // Client-side guard blocks cost exceeding maxApprovedCostUsd
            val capExceeded = repo.createVideoJob(
                prompt = "Test clip",
                provider = "kling",
                freePlanMode = false,
                confirmPaidRender = true,
                maxApprovedCostUsd = 0.25,
                estimatedExpectedCostUsd = 1.20
            )
            assertTrue(capExceeded.isFailure)
            assertTrue(capExceeded.exceptionOrNull() is CarbonBillingGuardException)
            assertEquals(0, server.requestCount)

            // Server HTTP 402 maps to CarbonBillingGuardException when client cap was bypassed
            val server402 = repo.createVideoJob(
                prompt = "Test clip",
                provider = "kling",
                freePlanMode = false,
                confirmPaidRender = true,
                maxApprovedCostUsd = 5.0,
                estimatedExpectedCostUsd = 0.50
            )
            assertTrue(server402.isFailure)
            val ex = server402.exceptionOrNull() as CarbonBillingGuardException
            assertEquals(1.60, ex.estimatedCostUsd, 0.001)
            assertEquals(1, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `draft-first creation, polling, 1080p promote, content proxy download, edit, block_reasons, and QA audit persist across store reload`() = runBlocking {
        val seenPaths = mutableListOf<String>()
        var seenProxyAuthHeader: String? = null
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                seenPaths.add("${request.method} $path")
                return when {
                    request.method == "POST" && path == "/v1/video/jobs" -> {
                        val reqJson = JSONObject(request.body.readUtf8())
                        assertTrue(reqJson.getBoolean("confirmPaidRender"))
                        MockResponse().setResponseCode(202).setBody(
                            """{
                                "job_id": "cfjob-1",
                                "provider": "kling",
                                "model_id": "kling-v2-1",
                                "mode": "LIVE_VIDEO_RENDER",
                                "status": "RENDERING_DRAFT",
                                "upstream_id": "kling-task-1",
                                "estimated_cost_usd": 0.24,
                                "resolution": "480p",
                                "duration_sec": 6,
                                "aspect_ratio": "16:9",
                                "created_at": "2026-12-23T00:00:00Z",
                                "updated_at": "2026-12-23T00:00:00Z"
                            }""".trimIndent()
                        )
                    }
                    request.method == "GET" && path == "/v1/video/jobs/cfjob-1" -> MockResponse().setResponseCode(200).setBody(
                        """{
                            "job_id": "cfjob-1",
                            "provider": "kling",
                            "model_id": "kling-v2-1",
                            "mode": "LIVE_VIDEO_RENDER",
                            "status": "AWAITING_UPSCALE_APPROVAL",
                            "upstream_id": "kling-task-1",
                            "draft_id": "kling-draft-99",
                            "estimated_cost_usd": 0.24,
                            "resolution": "480p",
                            "duration_sec": 6,
                            "aspect_ratio": "16:9"
                        }""".trimIndent()
                    )
                    request.method == "POST" && path == "/v1/video/jobs/cfjob-1/promote-draft" -> MockResponse().setResponseCode(202).setBody(
                        """{
                            "job_id": "cfjob-1-final",
                            "provider": "kling",
                            "model_id": "kling-v2-1",
                            "mode": "LIVE_VIDEO_RENDER",
                            "status": "COMPLETED",
                            "upstream_id": "kling-task-final",
                            "draft_id": "kling-draft-99",
                            "download_proxy_path": "/v1/video/jobs/cfjob-1-final/content",
                            "estimated_cost_usd": 0.84,
                            "resolution": "1080p",
                            "duration_sec": 6,
                            "aspect_ratio": "16:9"
                        }""".trimIndent()
                    )
                    request.method == "GET" && path == "/v1/video/jobs/cfjob-1-final/content" -> {
                        seenProxyAuthHeader = request.getHeader("Authorization")
                        MockResponse()
                            .setResponseCode(200)
                            .setHeader("Content-Type", "video/mp4")
                            .setBody("FAKE_MP4_PAYLOAD_FOR_UNIT_TEST")
                    }
                    request.method == "POST" && path == "/v1/video/jobs/cfjob-1-final/edit" -> MockResponse().setResponseCode(202).setBody(
                        """{
                            "job_id": "cfjob-edit-2",
                            "provider": "gemini_omni",
                            "model_id": "gemini-3.1-omni-preview",
                            "mode": "LIVE_VIDEO_RENDER",
                            "status": "CONTENT_BLOCKED",
                            "interaction_id": "inter-prev-1",
                            "block_reasons": ["REAL_PERSON_LIKENESS_POLICY"],
                            "resolution": "720p",
                            "duration_sec": 6,
                            "aspect_ratio": "16:9"
                        }""".trimIndent()
                    )
                    request.method == "POST" && path == "/v1/video/jobs/cfjob-1-final/audit" -> MockResponse().setResponseCode(200).setBody(
                        """{
                            "overall_score": 93,
                            "passed": true,
                            "motion_physics_score": 94,
                            "prompt_adherence_score": 92,
                            "character_consistency_score": 93,
                            "flicker_risk": "LOW",
                            "findings": ["Stable camera pan", "Consistent character attire"],
                            "recommended_fix": null,
                            "auditor_mode": "GEMINI_MULTIMODAL_QA"
                        }""".trimIndent()
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val repo = repoAgainst(server, validateDownloadedMp4 = false)
            val created = repo.createVideoJob(
                prompt = "Drone shot over misty waterfall",
                provider = "kling",
                durationSec = 6,
                resolution = "480p",
                renderStage = "DRAFT",
                confirmPaidRender = true,
                maxApprovedCostUsd = 0.50,
                estimatedExpectedCostUsd = 0.24,
                localJobId = "local-1"
            ).getOrThrow()
            assertEquals(CarbonJobStatus.RENDERING_DRAFT, created.status)

            val polled = repo.pollJob("cfjob-1").getOrThrow()
            assertEquals(CarbonJobStatus.AWAITING_UPSCALE_APPROVAL, polled.status)
            assertEquals("kling-draft-99", polled.draftId)

            val promoted = repo.promoteDraft(
                jobId = "cfjob-1",
                targetResolution = "1080p",
                confirmPaidRender = true,
                maxApprovedCostUsd = 1.00,
                expectedCostUsd = 0.84
            ).getOrThrow()
            assertEquals(CarbonJobStatus.COMPLETED, promoted.status)
            assertEquals("/v1/video/jobs/cfjob-1-final/content", promoted.downloadProxyPath)

            val mp4File = repo.downloadVideoToLocal(promoted).getOrThrow()
            assertTrue(mp4File.exists() && mp4File.length() > 0L)
            assertEquals("Bearer firebase-jwt-carbon-test", seenProxyAuthHeader)
            mp4File.delete()

            val editedBlocked = repo.editVideo(
                jobId = "cfjob-1-final",
                editInstruction = "Replace sky with aurora",
                confirmPaidRender = true,
                maxApprovedCostUsd = 0.60,
                expectedCostUsd = 0.48
            ).getOrThrow()
            assertEquals(CarbonJobStatus.CONTENT_BLOCKED, editedBlocked.status)
            assertEquals(listOf("REAL_PERSON_LIKENESS_POLICY"), editedBlocked.blockReasons)

            val qa = repo.auditVideo("cfjob-1-final", "Drone shot", 6).getOrThrow()
            assertEquals(93, qa.overallScore)
            assertTrue(qa.passed)

            // Reload from disk into a fresh CarbonVideoJobStore to verify atomic persistence
            val reloadedStore = CarbonVideoJobStore(context)
            val savedFinal = reloadedStore.findByAnyId("cfjob-1-final")
            assertNotNull(savedFinal)
            assertEquals(93, savedFinal?.qaReport?.overallScore)
            assertEquals(listOf("REAL_PERSON_LIKENESS_POLICY"), reloadedStore.findByAnyId("cfjob-edit-2")?.blockReasons)
            assertTrue(seenPaths.contains("POST /v1/video/jobs/cfjob-1/promote-draft"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `Room schema stays at version 7 and MediaJobDao updateProgress never regresses`() = runBlocking {
        assertEquals(7, db.openHelper.readableDatabase.version)
        val dao = db.mediaJobDao()
        dao.upsertJob(
            MediaJobEntity(
                id = "job-mono-1",
                mediaType = "VIDEO",
                engineMode = "CHRONOS_APEX_V",
                prompt = "Test monotonic",
                status = "RENDERING_MP4",
                progressPercent = 65
            )
        )
        dao.updateProgress("job-mono-1", "RENDERING_MP4", "Older step", 20)
        assertEquals(65, dao.getJobById("job-mono-1")?.progressPercent)

        dao.updateProgress("job-mono-1", "RENDERING_MP4", "Newer step", 88)
        assertEquals(88, dao.getJobById("job-mono-1")?.progressPercent)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w411dp-h891dp")
    fun `VideoStudioScreen renders Carbon bar, runs free 4D Director Plan, and shows Cost Approval Dialog for paid render`() {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/v1/video/providers") -> MockResponse().setResponseCode(200).setBody(
                        """{
                            "engine": "CARBON_FUSION_VIDEO_INTELLIGENCE",
                            "free_director_mode_available": true,
                            "has_paid_video_provider": true,
                            "configured_video_provider_count": 1,
                            "providers": [
                              {
                                "provider": "kling",
                                "display_name": "Kling 4.5 Preview",
                                "model_id": "kling-v2-1",
                                "secret_env_name": "KLING_API_KEY",
                                "configured": true,
                                "min_duration_sec": 3,
                                "max_duration_sec": 15,
                                "resolutions": ["480p", "720p", "1080p", "4k"],
                                "aspect_ratios": ["16:9", "9:16", "1:1"],
                                "max_reference_images": 4,
                                "max_reference_videos": 1,
                                "max_reference_audios": 1,
                                "supports_draft_first": true,
                                "supports_conversational_edit": false,
                                "supports_native_audio": true,
                                "supports_first_last_frame": true,
                                "first_last_frame_max_sec": 8,
                                "retention_hours": 48,
                                "notes": "Draft-first ready"
                              }
                            ]
                        }""".trimIndent()
                    )
                    path.startsWith("/v1/video/plan") -> MockResponse().setResponseCode(200).setBody(
                        """{
                            "mode": "LIVE_VIDEO_RENDER",
                            "free_director_mode_available": true,
                            "has_paid_video_provider": true,
                            "recommended_provider": "kling",
                            "ranked_providers": [
                              {"provider": "kling", "model_id": "kling-v2-1", "configured": true, "eligible": true, "total_score": 96, "rationale": "Draft-first physics"}
                            ],
                            "cost_matrix": [
                              {
                                "provider": "kling",
                                "model_id": "kling-v2-1",
                                "draft_resolution": "480p",
                                "final_resolution": "1080p",
                                "draft_rate_per_sec_usd": 0.04,
                                "final_rate_per_sec_usd": 0.14,
                                "draft_cost_usd": 0.32,
                                "final_cost_usd": 1.12,
                                "supports_draft_first": true,
                                "notes": "Generate 480p draft first before 1080p commit.",
                                "billing_warnings": ["480p draft promote billed separately."]
                              }
                            ],
                            "zero_spend_notice": "Paid render requires confirmation.",
                            "blueprint": {
                              "title": "Mountain Dawn Flight",
                              "intent": "TEXT_TO_VIDEO",
                              "aspect_ratio": "16:9",
                              "target_duration_sec": 8,
                              "resolution_tier": "1080p",
                              "include_audio": true,
                              "continuity_bible": {
                                "character_sheets": ["Golden eagle"],
                                "creature_or_object_anatomy": ["Feather silhouette"],
                                "environment_lighting": "Golden hour rim light",
                                "color_palette": "Warm amber and slate blue",
                                "lens_and_film_look": "24mm aerial cinema"
                              },
                              "shots": [
                                {
                                  "shot_id": 1,
                                  "duration_sec": 8,
                                  "camera_movement": "Sweeping orbital aerial",
                                  "subject_action": "Eagle glides over peaks",
                                  "physics_constraints": "Smooth wingtip vortices",
                                  "dialogue_with_speaker": "",
                                  "sfx_and_ambience": "Wind rush",
                                  "transition_to_next": "Fade"
                                }
                              ],
                              "compiled_prompts": {
                                "gemini_omni": "Eagle over peaks Gemini prompt",
                                "kling": "Eagle over peaks Kling prompt",
                                "meta_muse": "",
                                "seedance": "",
                                "wan": "",
                                "veo": ""
                              },
                              "planner_provider": "carbon-deterministic",
                              "planner_model": "4d-director-blueprint-v1",
                              "planner_mode": "DETERMINISTIC_BLUEPRINT"
                            }
                        }""".trimIndent()
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val repo = repoAgainst(server)
            composeRule.setContent {
                SuperMixedTheme(darkTheme = false) {
                    VideoStudioScreen(
                        mediaJobDao = db.mediaJobDao(),
                        hasByokVideoKey = false,
                        videoHistoryDao = db.videoHistoryDao(),
                        carbonVideoRepository = repo
                    )
                }
            }
            composeRule.waitUntil(timeoutMillis = 10_000L) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                repo.providersFlow.value?.hasPaidVideoProvider == true
            }
            composeRule.waitForIdle()

            // Cluttered header dropdown & multi-strip bars are removed; status pill + Saved Library chip present
            composeRule.onNodeWithTag("video_thinking_dropdown").assertDoesNotExist()
            composeRule.onNodeWithTag("carbon_mode_provider_bar").assertDoesNotExist()
            composeRule.onNodeWithTag("video_active_status_pill").assertIsDisplayed()
            composeRule.onNodeWithText("Saved Library (0)").assertIsDisplayed()
            assertEquals(0, composeRule.onAllNodesWithText("(Key Off)", substring = true).fetchSemanticsNodes().size)

            // Video Settings sheet is opened via slim top header tune button with Engine Mode + L1-L7 consolidated inside
            composeRule.onNodeWithTag("video_settings_button").assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("video_settings_sheet").assertIsDisplayed()
            composeRule.onNodeWithTag("video_six_slot_selector").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("video_slot_1_chronos_supermix").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("video_free_only_toggle").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("video_tier_l7").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("video_res_1080p").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("video_aspect_16_9").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("video_voiceover_mute_switch").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("video_settings_done").performScrollTo().performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("video_prompt_input").performTextInput("Eagle flying over snowy peaks")
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("video_plan_director_button").performClick()
            composeRule.waitUntil(timeoutMillis = 10_000L) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                try {
                    composeRule.onNodeWithTag("carbon_thinking_glass_card").assertIsDisplayed()
                    true
                } catch (_: AssertionError) {
                    false
                }
            }
            composeRule.onNodeWithTag("carbon_thinking_glass_card").assertIsDisplayed()

            // Clicking Generate in unified Auto mode with configured Kling opens Zero-Spend Cost Approval Dialog BEFORE any paid API call
            composeRule.onNodeWithTag("video_generate_button").performClick()
            composeRule.waitUntil(timeoutMillis = 10_000L) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                try {
                    composeRule.onNodeWithTag("carbon_approve_draft_btn").assertIsDisplayed()
                    true
                } catch (_: AssertionError) {
                    false
                }
            }
            composeRule.onNodeWithTag("carbon_approve_draft_btn").assertIsDisplayed()
            composeRule.onNodeWithTag("carbon_approve_final_btn").assertIsDisplayed()
            composeRule.onNodeWithTag("carbon_stay_free_btn").assertIsDisplayed()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `VideoStudioScreen displays inline Sign-In CTA when unauthenticated and scales video tier automatically`() {
        composeRule.setContent {
            SuperMixedTheme(darkTheme = false) {
                VideoStudioScreen(
                    mediaJobDao = db.mediaJobDao(),
                    hasByokVideoKey = false,
                    hasGatewayCredential = false,
                    isFirebaseReady = true
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("video_studio_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("video_signin_cta_card").assertIsDisplayed()
        composeRule.onNodeWithTag("video_signin_cta_button").assertIsDisplayed()

        assertEquals(
            CarbonThinkingTier.L1_HIGH_BASELINE,
            CarbonThinkingTier.resolveAutoTier(prompt = "Ocean waves", hasReferences = false, durationSec = 5, isVideo = true)
        )
        assertEquals(
            CarbonThinkingTier.L6_ULTIMATE_MAXIMUM_THINK,
            CarbonThinkingTier.resolveAutoTier(prompt = "Cyberpunk city chase", hasReferences = false, durationSec = 120, isVideo = true)
        )
        assertEquals(
            CarbonThinkingTier.L7_OMNI_FUSION,
            CarbonThinkingTier.resolveAutoTier(prompt = "Epic anime boss fight cinematic shot", hasReferences = true, durationSec = 180, isVideo = true)
        )
    }

    @Test
    @Config(sdk = [36], qualifiers = "w411dp-h891dp")
    fun `SettingsScreen displays read-only Carbon Video Provider card while preserving gateway activation banner`() {
        val prefs = context.getSharedPreferences("carbon_settings_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val cipher = object : KeyCipher {
            override fun encrypt(plaintext: String): String = plaintext
            override fun decrypt(ciphertext: String): String? = ciphertext
        }
        val credentialStore = SecureCredentialStore(prefs, cipher)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/v1/video/providers") -> MockResponse().setResponseCode(200).setBody(
                        """{
                            "engine": "CARBON_FUSION_VIDEO_INTELLIGENCE",
                            "free_director_mode_available": true,
                            "has_paid_video_provider": false,
                            "configured_video_provider_count": 0,
                            "providers": [
                              {
                                "provider": "veo",
                                "display_name": "Google Veo 3.1",
                                "model_id": "veo-3.1-generate-preview",
                                "secret_env_name": "VEO_API_KEY",
                                "configured": false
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
                credentialStore = credentialStore,
                ownerAuthManager = OwnerAuthManager(credentialStore),
                providerManager = pm,
                modelRegistry = registry,
                quotaManager = quota,
                preferencesRepository = AppPreferencesRepository(context),
                conversationRepository = ConversationRepository(db.conversationDao()),
                usageDao = db.usageDao(),
                carbonVideoRepository = repo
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

            composeRule.onNodeWithTag("carbon_video_providers_status_card").performScrollTo()
            composeRule.onNodeWithTag("carbon_video_providers_status_card").assertIsDisplayed()
            composeRule.onNodeWithTag("carbon_video_providers_refresh").performScrollTo().assertIsDisplayed().performClick()

            composeRule.waitUntil(timeoutMillis = 10_000L) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                vm.uiState.value.carbonVideoProviders != null && !vm.uiState.value.isLoadingCarbonVideoProviders
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Google Veo 3.1: Not Set").performScrollTo().assertIsDisplayed()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `planVideoDualFusion fuses Track A timing with Track B 4D continuity bible and falls back cleanly on error`() = runBlocking {
        // Case 1: Deep Track B succeeds -> dual-track fusion preserves mute flag + merges 4D continuity bible
        val okServer = MockWebServer()
        okServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path.orEmpty().startsWith("/v1/video/plan")) {
                    return MockResponse().setResponseCode(200).setBody(
                        """{
                            "mode": "FREE_DIRECTOR_STORYBOARD_MODE",
                            "free_director_mode_available": true,
                            "has_paid_video_provider": false,
                            "zero_spend_notice": "$0.00 Free",
                            "blueprint": {
                                "title": "Himalayan Dawn",
                                "intent": "TEXT_TO_VIDEO",
                                "aspect_ratio": "16:9",
                                "target_duration_sec": 10,
                                "resolution_tier": "720p",
                                "include_audio": true,
                                "continuity_bible": {
                                    "character_sheets": ["Solo mountaineer in red jacket"],
                                    "creature_or_object_anatomy": ["Aluminum ice axe"],
                                    "environment_lighting": "Crisp golden alpine dawn rim light",
                                    "color_palette": "Cobalt shadow & warm gold",
                                    "lens_and_film_look": "35mm anamorphic T2.0"
                                },
                                "shots": [
                                    {"shot_id": 1, "duration_sec": 5, "camera_movement": "Aerial drone push", "subject_action": "Crossing ridge", "physics_constraints": "Wind-swept snow", "dialogue_with_speaker": "Narration", "sfx_and_ambience": "Howling wind", "transition_to_next": "Match cut"}
                                ],
                                "compiled_prompts": {},
                                "planner_provider": "gemini",
                                "planner_model": "gemini-2.5-flash",
                                "planner_mode": "LLM"
                            },
                            "ranked_providers": [],
                            "cost_matrix": []
                        }""".trimIndent()
                    )
                }
                return MockResponse().setResponseCode(404)
            }
        }
        okServer.start()
        try {
            val repo = repoAgainst(okServer)
            val dual = repo.planVideoDualFusion(
                prompt = "Mountaineer crossing snowy ridge",
                durationSec = 10,
                aspectRatio = "16:9",
                resolution = "720p",
                includeAudio = false // Muted / ambient only!
            )
            assertFalse(dual.usedDeepFallback)
            assertEquals("DUAL_TRACK_FUSION", dual.mergedPlan.blueprint.plannerMode)
            assertTrue(dual.mergedPlan.blueprint.continuityBible.environmentLighting.contains("golden alpine dawn"))
            // Mute flag from Track A overrides Track B dialogue/SFX cleanly
            assertFalse(dual.mergedPlan.blueprint.includeAudio)
            assertEquals("", dual.mergedPlan.blueprint.shots.first().dialogueWithSpeaker)
            assertEquals("Silent", dual.mergedPlan.blueprint.shots.first().sfxAndAmbience)
        } finally {
            okServer.shutdown()
        }

        // Case 2: Deep Track B returns 500 -> graceful fallback to Track A $0.00 Free Director
        val errServer = MockWebServer()
        errServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(500).setBody("""{"error":"timeout"}""")
        }
        errServer.start()
        try {
            val repo = repoAgainst(errServer)
            val fallback = repo.planVideoDualFusion(
                prompt = "Ocean waves at dusk",
                durationSec = 8,
                aspectRatio = "16:9",
                resolution = "720p",
                includeAudio = true
            )
            assertTrue(fallback.usedDeepFallback)
            assertEquals(CarbonExecutionMode.FREE_DIRECTOR_STORYBOARD_MODE, fallback.mergedPlan.mode)
            assertTrue(fallback.mergedPlan.blueprint.shots.isNotEmpty())
        } finally {
            errServer.shutdown()
        }
    }
}
