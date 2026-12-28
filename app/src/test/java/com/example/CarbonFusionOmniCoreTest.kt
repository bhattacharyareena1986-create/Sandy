package com.example

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.models.ThinkingLevelOption
import com.example.database.SuperMixedDatabase
import com.example.fusion.CarbonEngineType
import com.example.fusion.CarbonFusionRepository
import com.example.fusion.CarbonOmniVaultStore
import com.example.fusion.CarbonThinkingTier
import com.example.fusion.CarbonThinkingTrace
import com.example.fusion.FrontierEngineId
import com.example.fusion.SubjectContinuityRecord
import com.example.multimodal.image.ImageProviderRouter
import com.example.multimodal.image.LuminaAspectSpec
import com.example.multimodal.image.VisualBlueprint
import com.example.multimodal.image.VisualIntentMode
import com.example.multimodal.image.VisualThinkingMode
import com.example.multimodal.video.CarbonBillingGuardException
import com.example.multimodal.video.CarbonJobStatus
import com.example.multimodal.video.CarbonVideoJob
import com.example.multimodal.video.CarbonVideoJobStore
import com.example.multimodal.video.CarbonVideoRepository
import com.example.providers.GatewayAuthCredential
import com.example.providers.SmartGatewayAdapter
import com.example.security.SecureCredentialStore
import com.example.ui.components.CarbonInspectableTraceCard
import com.example.ui.components.CarbonThinkingTierSelectorStrip
import com.example.ui.components.ModelSelectorDropdownPill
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CarbonFusionOmniCoreTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "carbon_omni_vault.json").delete()
        File(context.filesDir, "carbon_video_jobs.json").delete()
    }

    @After
    fun tearDown() {
        File(context.filesDir, "carbon_omni_vault.json").delete()
        File(context.filesDir, "carbon_video_jobs.json").delete()
    }

    private fun testCredential(): GatewayAuthCredential = GatewayAuthCredential(
        token = "test-firebase-jwt",
        authMode = SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT
    )

    private fun redirectedClient(server: MockWebServer): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val orig = chain.request()
            val pathWithQuery = orig.url.encodedPath + (orig.url.encodedQuery?.let { "?$it" } ?: "")
            chain.proceed(orig.newBuilder().url(server.url(pathWithQuery)).build())
        }
        .build()

    @Test
    fun `Room SuperMixedDatabase strictly stays at version 7`() {
        val db = Room.inMemoryDatabaseBuilder(context, SuperMixedDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            assertEquals(7, db.openHelper.readableDatabase.version)
        } finally {
            db.close()
        }
    }

    @Test
    fun `Tri-Core engines expose official non-placeholder names and round-trip wire IDs`() {
        assertEquals(4, CarbonEngineType.entries.size)
        assertEquals("CARBON FUSION OMNI-AUTO", CarbonEngineType.OMNI_AUTO.displayName)
        assertEquals("CARBON FUSION CORE", CarbonEngineType.CORE_SUPER_MIXED.displayName)
        assertEquals("CARBON FUSION IMAGE", CarbonEngineType.IMAGE_LUMINA_APEX_X.displayName)
        assertEquals("CARBON FUSION VIDEO", CarbonEngineType.VIDEO_CHRONOS_APEX_V.displayName)

        CarbonEngineType.entries.forEach { engine ->
            assertEquals(engine, CarbonEngineType.fromWire(engine.wireId))
            assertEquals(engine, CarbonEngineType.fromWire(engine.displayName))
        }
    }

    @Test
    fun `Symmetric 7-Tier CarbonThinkingTier maps cleanly and builds deterministic L4-L7 traces`() {
        assertEquals(7, CarbonThinkingTier.entries.size)
        assertEquals(CarbonThinkingTier.L1_HIGH_BASELINE, CarbonThinkingTier.fromLegacyVisualMode(VisualThinkingMode.NORMAL_VISUAL))
        assertEquals(CarbonThinkingTier.L6_ULTIMATE_MAXIMUM_THINK, CarbonThinkingTier.fromLegacyVisualMode(VisualThinkingMode.ULTIMATE_MAXIMUM_VISUAL))
        assertEquals(ThinkingLevelOption.EXTREME_SUPER_POWERFUL, CarbonThinkingTier.L7_OMNI_FUSION.toThinkingLevelOption())

        val l4Trace = CarbonThinkingTrace.buildLocalDeterministic(
            tier = CarbonThinkingTier.L4_SUPER_CRITICAL_THINK,
            domain = "image",
            promptSummary = "Golden Bengal tiger poster",
            hasReferences = true
        )
        assertEquals(2, l4Trace.competingPlans.size)
        assertTrue(l4Trace.redTeamChecks.isNotEmpty())
        assertEquals(0, l4Trace.maxRefinementLoops)

        val l7Trace = CarbonThinkingTrace.buildLocalDeterministic(
            tier = CarbonThinkingTier.L7_OMNI_FUSION,
            domain = "video",
            promptSummary = "Royal tiger walking through monsoon mist",
            hasReferences = false
        )
        assertEquals(2, l7Trace.maxRefinementLoops)
        assertNotNull(l7Trace.qaRubricScore)
        assertNotNull(l7Trace.crossModalBible)

        val roundTripped = CarbonThinkingTrace.fromJson(l7Trace.toJson())
        assertEquals(CarbonThinkingTier.L7_OMNI_FUSION, roundTripped.tier)
        assertEquals(l7Trace.executedStages, roundTripped.executedStages)
        assertEquals(l7Trace.crossModalBible?.lightingRig, roundTripped.crossModalBible?.lightingRig)
    }

    @Test
    fun `CarbonFusionRepository fetches live registry, routes intents, creates L7 handoff, and persists vault`() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/v1/fusion/models") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "engines": [
                            {
                              "engine_id": "omni_auto",
                              "official_name": "CARBON FUSION OMNI-AUTO",
                              "subtitle": "Core + Image + Video Fusion",
                              "capability_summary": "Tri-core router",
                              "health_state": "READY",
                              "active_free_backend": true,
                              "active_paid_provider_count": 0,
                              "detail": "Active"
                            },
                            {
                              "engine_id": "chronos_apex_v",
                              "official_name": "CARBON FUSION VIDEO",
                              "subtitle": "CHRONOS APEX-V",
                              "capability_summary": "Free 4D Director + Sora 2 / Veo 3.1",
                              "health_state": "READY",
                              "active_free_backend": true,
                              "active_paid_provider_count": 1,
                              "detail": "Sora 2 + Free Director"
                            }
                          ]
                        }
                        """.trimIndent()
                    )
                    path.startsWith("/v1/fusion/route") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "target_engine": "chronos_apex_v",
                          "suggested_thinking_tier": "L4_SUPER_CRITICAL_THINK",
                          "confidence": 0.93,
                          "reason": "Motion storytelling intent matched CHRONOS APEX-V",
                          "handoff_plan_summary": "Route to Video Studio"
                        }
                        """.trimIndent()
                    )
                    path.startsWith("/v1/fusion/handoff") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "handoff_id": "h_l7_900",
                          "target_engine": "chronos_apex_v",
                          "keyframe_prompt": "Animate hero tiger cleanly in 4D",
                          "subject_id": "subj_tiger_01",
                          "palette_hex": "#FF9800,#0F172A",
                          "lighting_rig": "Golden monsoon rim light",
                          "warnings": []
                        }
                        """.trimIndent()
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val vault = CarbonOmniVaultStore(context)
            val repo = CarbonFusionRepository(
                context = context,
                gatewayBaseUrlProvider = { "https://sandy.bhattacharyareena1986.workers.dev" },
                authCredentialProvider = { _ -> testCredential() },
                vaultStore = vault,
                client = redirectedClient(server)
            )

            val models = repo.fetchUnifiedModels().getOrThrow()
            assertEquals(2, models.size)
            assertEquals(CarbonEngineType.VIDEO_CHRONOS_APEX_V, models[1].engineId)
            assertEquals(1, models[1].activePaidProviderCount)

            val decision = repo.routePrompt(
                prompt = "Generate a cinematic video of a futuristic train",
                preferredEngine = CarbonEngineType.OMNI_AUTO,
                thinkingTier = CarbonThinkingTier.L4_SUPER_CRITICAL_THINK
            ).getOrThrow()
            assertEquals(CarbonEngineType.VIDEO_CHRONOS_APEX_V, decision.targetEngine)
            assertTrue(decision.isRemoteWorkerClassification)

            val handoff = repo.createFusionHandoff(
                prompt = "Hero tiger",
                subjectId = "subj_tiger_01"
            ).getOrThrow()
            assertEquals("h_l7_900", handoff.handoffId)
            assertEquals("Animate hero tiger cleanly in 4D", handoff.keyframePrompt)

            repo.syncSubjectFromImage(
                subjectId = "subj_tiger_01",
                name = "Bengal Tiger",
                localImagePath = "/tmp/tiger.png",
                paletteHex = "#FF9800,#0F172A",
                lightingRig = "Golden rim light",
                description = "Striped tiger"
            )
            val reloadedVault = CarbonOmniVaultStore(context)
            val persisted: SubjectContinuityRecord? = reloadedVault.findSubject("subj_tiger_01")
            assertNotNull(persisted)
            assertEquals("Bengal Tiger", persisted?.name)

            val offlineImg = repo.classifyOffline(
                prompt = "Create a vibrant illustration poster for festival",
                preferredEngine = CarbonEngineType.OMNI_AUTO,
                thinkingTier = CarbonThinkingTier.L3_CRITICAL_THINK
            )
            assertEquals(CarbonEngineType.IMAGE_LUMINA_APEX_X, offlineImg.targetEngine)
            assertFalse(offlineImg.isRemoteWorkerClassification)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `CarbonVideoRepository cancels active video jobs, parses Sora 2 prompt, and enforces Zero-Spend Guard`() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/v1/video/jobs/vid_123/cancel" && request.method == "POST" -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "job_id": "vid_123",
                          "status": "CANCELLED",
                          "mode": "LIVE_VIDEO_RENDER",
                          "provider": "openai_sora",
                          "model_id": "sora-2",
                          "progress_percent": 40,
                          "status_message": "Cancelled by user",
                          "prompt": "Orbital elevator sunrise"
                        }
                        """.trimIndent()
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val jobStore = CarbonVideoJobStore(context)
            val repo = CarbonVideoRepository(
                context = context,
                gatewayBaseUrlProvider = { "https://sandy.bhattacharyareena1986.workers.dev" },
                authCredentialProvider = { _ -> testCredential() },
                jobStore = jobStore,
                client = redirectedClient(server),
                validateDownloadedMp4 = false
            )

            // 1. Sora 2 compiled prompt present in offline free director plan
            val offlineRepo = CarbonVideoRepository(
                context = context,
                gatewayBaseUrlProvider = { "" },
                authCredentialProvider = { null },
                jobStore = jobStore,
                validateDownloadedMp4 = false
            )
            val freePlan = offlineRepo.planVideo(
                prompt = "Orbital space elevator rising at sunrise",
                durationSec = 10,
                aspectRatio = "16:9",
                resolution = "720p",
                includeAudio = true,
                thinkingTier = CarbonThinkingTier.L5_MAXIMUM_THINK
            ).getOrThrow()
            assertTrue(freePlan.blueprint.compiledPrompts.sora.isNotBlank())
            assertTrue(freePlan.blueprint.compiledPrompts.asDisplayPairs().any { it.first == "OpenAI Sora 2" })
            assertEquals(CarbonThinkingTier.L5_MAXIMUM_THINK, freePlan.blueprint.thinkingTier)
            assertNotNull(freePlan.blueprint.thinkingTrace?.qaRubricScore)

            // 2. Zero-Spend Billing Guard blocks unconfirmed paid job
            var caughtGuard = false
            val createRes = repo.createVideoJob(
                prompt = "Paid test",
                provider = "openai_sora",
                durationSec = 8,
                aspectRatio = "16:9",
                resolution = "720p",
                includeAudio = true,
                freePlanMode = false,
                renderStage = "DRAFT",
                references = emptyList(),
                confirmPaidRender = false,
                maxApprovedCostUsd = 0.0
            )
            if (createRes.exceptionOrNull() is CarbonBillingGuardException) {
                caughtGuard = true
            }
            assertTrue(caughtGuard)

            // 3. Job cancellation transitions active job to terminal CANCELLED status
            jobStore.upsert(
                CarbonVideoJob(
                    jobId = "vid_123",
                    localJobId = "local_vid_123",
                    provider = "openai_sora",
                    modelId = "sora-2",
                    mode = com.example.multimodal.video.CarbonExecutionMode.LIVE_VIDEO_RENDER,
                    status = CarbonJobStatus.RENDERING_DRAFT,
                    prompt = "Orbital elevator sunrise"
                )
            )
            val cancelled = repo.cancelVideoJob("vid_123").getOrThrow()
            assertEquals(CarbonJobStatus.CANCELLED, cancelled.status)
            assertTrue(cancelled.status.isTerminal)
        } finally {
            server.shutdown()
        }
    }

    @Test
    @Config(sdk = [36], qualifiers = "w411dp-h891dp")
    fun `CarbonThinkingTierSelectorStrip, CarbonInspectableTraceCard, and Tri-Core selector compose cleanly`() {
        var activeTier by mutableStateOf(CarbonThinkingTier.L3_CRITICAL_THINK)
        val l7Trace = CarbonThinkingTrace.buildLocalDeterministic(
            tier = CarbonThinkingTier.L7_OMNI_FUSION,
            domain = "image",
            promptSummary = "Monsoon temple neon reflection",
            hasReferences = true
        )
        var pickedTriCore by mutableStateOf<CarbonEngineType?>(null)

        composeRule.setContent {
            SuperMixedTheme {
                androidx.compose.foundation.layout.Column {
                    ModelSelectorDropdownPill(
                        selectedModelId = FrontierEngineId.SUPER_MIXED,
                        topRankedModels = emptyList(),
                        isUnifiedEngineAvailable = true,
                        activeFreeProviderCount = 2,
                        onSelectModel = {},
                        isOmniAutoSelected = true,
                        onSelectTriCoreEngine = { pickedTriCore = it },
                        showTriCoreEngines = true
                    )
                    CarbonThinkingTierSelectorStrip(
                        selectedTier = activeTier,
                        domain = "image",
                        onSelectTier = { activeTier = it }
                    )
                    CarbonInspectableTraceCard(trace = l7Trace)
                }
            }
        }
        composeRule.waitForIdle()

        // 1. Symmetric 7-tier selector strip renders L1..L7 chips and updates selected tier
        composeRule.onNodeWithTag("carbon_thinking_tier_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("carbon_tier_chip_l7").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(CarbonThinkingTier.L7_OMNI_FUSION, activeTier)

        // 2. Inspectable Trace Card expands to display executed stages & L7 Story Bible
        composeRule.onNodeWithTag("carbon_inspectable_trace_card").assertIsDisplayed()
        composeRule.onNodeWithTag("carbon_trace_toggle_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("carbon_l7_cross_modal_bible").assertIsDisplayed()

        // 3. Top selector dropdown displays all 4 Tri-Core engines alongside preserved Super Mixed entry and zero forbidden strings
        composeRule.onNodeWithTag("model_selector_pill").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tricore_option_omni_auto").assertIsDisplayed()
        composeRule.onNodeWithTag("tricore_option_core_super_mixed").assertIsDisplayed()
        composeRule.onNodeWithTag("tricore_option_image_lumina").assertIsDisplayed()
        composeRule.onNodeWithTag("tricore_option_video_chronos").assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_super_mixed").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Paid API Only", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("· Paid", substring = true).assertDoesNotExist()

        composeRule.onNodeWithTag("tricore_option_video_chronos").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(CarbonEngineType.VIDEO_CHRONOS_APEX_V, pickedTriCore)
    }

    @Test
    fun `Live Worker fusion schema and parallel multi-image ok-boolean schema parse losslessly`() = runBlocking {
        val samplePngB64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="
        val server = MockWebServer()
        var videoPollRequests = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/v1/fusion/models") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "engines": [
                            {
                              "engine_id": "carbon_fusion_omni_auto",
                              "display_name": "CARBON FUSION OMNI-AUTO",
                              "subtitle": "Core + Image + Video Fusion",
                              "status_badge": "Tri-Core Live (2 Chat · 1 Img · 1 Vid)",
                              "active": true,
                              "free_tier_available": true,
                              "configured_provider_count": 4
                            },
                            {
                              "engine_id": "carbon_fusion_video",
                              "display_name": "CARBON FUSION VIDEO",
                              "subtitle": "CHRONOS APEX-V",
                              "status_badge": "1 Paid API Ready + Free 4D Director",
                              "active": true,
                              "free_tier_available": true,
                              "configured_provider_count": 1
                            }
                          ]
                        }
                        """.trimIndent()
                    )
                    path.startsWith("/v1/fusion/route") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "selected_engine": "carbon_fusion_omni_auto",
                          "target": "OMNI_IMAGE_TO_VIDEO",
                          "thinking_tier": "L7_OMNI_FUSION",
                          "confidence": 0.94,
                          "rationale": "Detected joint visual design + motion intent",
                          "recommended_image_routing": "@cf/black-forest-labs/flux-1-schnell",
                          "recommended_video_mode": "FREE_DIRECTOR_STORYBOARD_MODE"
                        }
                        """.trimIndent()
                    )
                    path.startsWith("/v1/fusion/handoff") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "handoff_id": "omni_hf_live_1",
                          "target_core": "carbon_fusion_video",
                          "subject_id": "subj_live_01",
                          "palette_hex": ["#0F172A", "#FF0055"],
                          "lighting_rig": "Cyan rim + warm key",
                          "prefilled_video_plan_request": {
                            "prompt": "Animate samurai seamlessly from locked keyframe"
                          },
                          "thinking_trace": {
                            "tier": "L7_OMNI_FUSION",
                            "domain": "omni",
                            "executed_stages": ["INTENT_AND_LANGUAGE_PARSE", "CROSS_MODAL_STORY_BIBLE"],
                            "competing_plans": [
                              { "plan_id": "A", "concept": "Tight silhouette lock", "strengths": ["No flicker"], "selected": true }
                            ],
                            "qa_rubric": ["Color consistency verified"],
                            "max_refinement_loops": 2,
                            "cross_modal_bible": {
                              "subject_id": "subj_live_01",
                              "master_theme": "Cyberpunk samurai in rain",
                              "locked_palette_hex": ["#0F172A", "#FF0055"],
                              "lighting_signature": "Cyan rim + warm key",
                              "wardrobe_and_anatomy_lock": "Preserve armor crest and visor glow"
                            }
                          },
                          "zero_spend_notice": "Free 4D Director ready ($0.00)."
                        }
                        """.trimIndent()
                    )
                    path.startsWith("/v1/images/multi") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "results": [
                            {
                              "model": "@cf/black-forest-labs/flux-1-schnell",
                              "ok": true,
                              "latency_ms": 145,
                              "b64_json": "$samplePngB64"
                            }
                          ]
                        }
                        """.trimIndent()
                    )
                    path.startsWith("/v1/video/jobs/") -> {
                        videoPollRequests += 1
                        MockResponse().setResponseCode(200).setBody("""{"job_id":"vid_done_cancel","status":"COMPLETED"}""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val fusionRepo = CarbonFusionRepository(
                context = context,
                gatewayBaseUrlProvider = { "https://sandy.bhattacharyareena1986.workers.dev" },
                authCredentialProvider = { _ -> testCredential() },
                vaultStore = CarbonOmniVaultStore(context),
                client = redirectedClient(server)
            )

            val models = fusionRepo.fetchUnifiedModels().getOrThrow()
            assertEquals(2, models.size)
            assertEquals(CarbonEngineType.OMNI_AUTO, models[0].engineId)
            assertEquals("CARBON FUSION OMNI-AUTO", models[0].officialName)
            assertEquals(CarbonEngineType.VIDEO_CHRONOS_APEX_V, models[1].engineId)
            assertEquals(1, models[1].activePaidProviderCount)

            val route = fusionRepo.routePrompt(
                prompt = "First create an image character sheet then animate video",
                preferredEngine = CarbonEngineType.OMNI_AUTO
            ).getOrThrow()
            assertEquals(CarbonEngineType.IMAGE_LUMINA_APEX_X, route.targetEngine)
            assertEquals(CarbonThinkingTier.L7_OMNI_FUSION, route.suggestedThinkingTier)
            assertTrue(route.reason.contains("joint visual design"))

            val handoff = fusionRepo.createFusionHandoff(prompt = "Cyberpunk samurai").getOrThrow()
            assertEquals("omni_hf_live_1", handoff.handoffId)
            assertEquals(CarbonEngineType.VIDEO_CHRONOS_APEX_V, handoff.targetEngine)
            assertEquals("#0F172A,#FF0055", handoff.paletteHex)
            assertEquals("Animate samurai seamlessly from locked keyframe", handoff.keyframePrompt)
            assertEquals("subj_live_01", handoff.crossModalBible?.storylineId)
            assertEquals("#0F172A,#FF0055", handoff.crossModalBible?.paletteHex)

            // Verify ImageProviderRouter accepts ok: true from /v1/images/multi
            val router = ImageProviderRouter(
                context = context,
                credentialStore = SecureCredentialStore(context),
                gatewayBaseUrlProvider = { "https://sandy.bhattacharyareena1986.workers.dev" },
                httpClient = redirectedClient(server),
                authCredentialProvider = { _ -> testCredential() }
            )
            val multi = router.routeAndGenerateParallelComparison(
                blueprint = VisualBlueprint(
                    detectedLanguage = "en",
                    intentMode = VisualIntentMode.GENERATE,
                    masterPromptEn = "Cyberpunk lotus",
                    negativePrompt = "blur",
                    recommendedSteps = 8,
                    thinkingSummary = "Clean composition"
                ),
                aspect = LuminaAspectSpec.SQUARE,
                models = listOf(ImageProviderRouter.CF_FLUX_SCHNELL)
            )
            assertEquals(1, multi.size)
            assertNotNull("Expected decoded image output for ok:true Worker result", multi[0].output)
            assertTrue(multi[0].output!!.file.exists() && multi[0].output!!.file.length() > 0L)

            // Verify CarbonVideoRepository.pollJob never hits remote poll if job is already CANCELLED locally
            val videoStore = CarbonVideoJobStore(context)
            videoStore.upsert(
                CarbonVideoJob(
                    jobId = "vid_done_cancel",
                    localJobId = "local_done_cancel",
                    provider = "sora",
                    modelId = "sora-2",
                    mode = com.example.multimodal.video.CarbonExecutionMode.LIVE_VIDEO_RENDER,
                    status = CarbonJobStatus.CANCELLED
                )
            )
            val videoRepo = CarbonVideoRepository(
                context = context,
                gatewayBaseUrlProvider = { "https://sandy.bhattacharyareena1986.workers.dev" },
                authCredentialProvider = { _ -> testCredential() },
                jobStore = videoStore,
                client = redirectedClient(server),
                validateDownloadedMp4 = false
            )
            val polled = videoRepo.pollJob("vid_done_cancel").getOrThrow()
            assertEquals(CarbonJobStatus.CANCELLED, polled.status)
            assertEquals(0, videoPollRequests)
        } finally {
            server.shutdown()
        }
    }
}
