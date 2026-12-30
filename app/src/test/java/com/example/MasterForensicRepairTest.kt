package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.example.data.models.ThinkingLevelOption
import com.example.diagnostics.ForensicErrorStore
import com.example.media.NeuralVideoClient
import com.example.multimodal.image.ImageProviderRouter
import com.example.multimodal.image.LuminaAestheticGenre
import com.example.multimodal.image.LuminaApexXEngine
import com.example.multimodal.image.LuminaAspectSpec
import com.example.multimodal.image.LuminaSuperMixedFusionDirector
import com.example.multimodal.image.VisionQualityRefiner
import com.example.multimodal.image.VisualBlueprint
import com.example.multimodal.video.CameraMotion
import com.example.multimodal.video.ChronosAudioMixer
import com.example.multimodal.video.ChronosGenre
import com.example.multimodal.video.ChronosSuperMixedFusionDirector
import com.example.multimodal.video.CinemaProductionPlan
import com.example.multimodal.video.CinemaScene
import com.example.multimodal.video.DecodedPcm
import com.example.multimodal.video.StoryboardMp4Renderer
import com.example.multimodal.video.VideoProviderRouter
import com.example.providers.SmartGatewayAdapter
import com.example.security.SecureCredentialStore
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MasterForensicRepairTest {

    @Test
    fun smartGateway_treats404And410AsFallbackEligibleAndSurfacesUpstreamReason() {
        assertTrue(SmartGatewayAdapter.isFallbackEligibleStatus(404, """{"error":{"message":"Model retired"}}"""))
        assertTrue(SmartGatewayAdapter.isFallbackEligibleStatus(410, """{"error":{"message":"Gone"}}"""))

        val raw = """{"error":{"message":"No endpoints found for llama-old using key gsk-secret12345678901234567890"}}"""
        val extracted = SmartGatewayAdapter.extractGatewayErrorMessage(raw)
        assertNotNull(extracted)
        assertTrue(extracted!!.contains("No endpoints found"))
        assertFalse(extracted.contains("gsk-secret12345678901234567890"))

        val described = SmartGatewayAdapter.describeGatewayFailure(404, raw)
        assertTrue(described.contains("404"))
        assertTrue(described.contains("No endpoints found"))
    }

    @Test
    fun forensicErrorStore_reportsNonZeroActiveModelsWhenUpdated() {
        ForensicErrorStore.updateRuntimeContext(
            authMode = "CLOUD_SYNC",
            activeModelCount = 14
        )
        val report = ForensicErrorStore.formatFullDiagnosticBundle(null)
        assertTrue(
            "Expected report to reflect non-zero active model count (got: $report)",
            report.contains("**Active Models:** `14`")
        )
    }

    @Test
    fun onboardingGateState_preventsStep2FlashForUncachedUid() {
        assertEquals(OnboardingGateState.LOADING, resolveOnboardingGateState(null))
        assertEquals(OnboardingGateState.NEEDS_ONBOARDING, resolveOnboardingGateState(""))
        assertEquals(OnboardingGateState.NEEDS_ONBOARDING, resolveOnboardingGateState("   "))
        assertEquals(OnboardingGateState.READY, resolveOnboardingGateState("Sandeep"))
    }

    @Test
    fun storyboardCropRects_trimsOuterBorderAndNeverExposesStripedEdges() {
        val motions = listOf(
            CameraMotion.PUSH_IN,
            CameraMotion.PULL_OUT,
            CameraMotion.PAN_LEFT,
            CameraMotion.PAN_RIGHT,
            CameraMotion.TILT_UP,
            CameraMotion.ORBIT_DRIFT,
            CameraMotion.LOCKED_CINEMA
        )
        val progressValues = listOf(0f, 0.25f, 0.5f, 0.75f, 1f)
        for (motion in motions) {
            for (t in progressValues) {
                val rect = StoryboardMp4Renderer.computeBorderSafeCropRects(
                    srcWidth = 1024,
                    srcHeight = 1024,
                    dstWidth = 1280,
                    dstHeight = 720,
                    motion = motion,
                    rawT = t,
                    cropVariant = 1
                )
                assertTrue("Expected left margin trim > 0", rect.srcLeft > 0)
                assertTrue("Expected top margin trim > 0", rect.srcTop > 0)
                assertTrue("Expected right margin trim < srcWidth", rect.srcRight < 1024)
                assertTrue("Expected bottom margin trim < srcHeight", rect.srcBottom < 1024)
                assertTrue("dstLeft must cover 0 (was ${rect.dstLeft})", rect.dstLeft <= 0f)
                assertTrue("dstTop must cover 0 (was ${rect.dstTop})", rect.dstTop <= 0f)
                assertTrue("dstRight must cover 1280 (was ${rect.dstRight})", rect.dstRight >= 1280f)
                assertTrue("dstBottom must cover 720 (was ${rect.dstBottom})", rect.dstBottom >= 720f)
            }
        }
    }

    @Test
    fun chronosRawPromptEchoAndExactShotParityWork() {
        val prompt = "Create a 60s anime video of a samurai walking under misty cherry blossoms"
        assertTrue(ChronosSuperMixedFusionDirector.looksLikeRawPromptEcho(prompt, prompt))
        assertTrue(
            ChronosSuperMixedFusionDirector.looksLikeRawPromptEcho(
                "Generate an anime video of samurai under cherry blossoms",
                prompt
            )
        )
        assertFalse(
            ChronosSuperMixedFusionDirector.looksLikeRawPromptEcho(
                "Petals drift softly as morning mist parts above the silent temple steps.",
                prompt
            )
        )

        val durations60 = ChronosSuperMixedFusionDirector.computeExactSceneDurationsMs(60_000L)
        assertEquals(12, durations60.size)
        assertEquals(60_000L, durations60.sum())
    }

    @Test
    fun luminaEnhanceDuplicateGuardDetectsSha256IdenticalFiles() {
        val tmpA = File.createTempFile("lumina_ref_", ".png")
        val tmpB = File.createTempFile("lumina_same_", ".png")
        val tmpC = File.createTempFile("lumina_diff_", ".png")
        try {
            tmpA.writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8))
            tmpB.writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8))
            tmpC.writeBytes(byteArrayOf(9, 8, 7, 6, 5, 4, 3, 2))
            assertTrue(LuminaApexXEngine.isByteIdenticalEnhance(tmpA.absolutePath, tmpB))
            assertFalse(LuminaApexXEngine.isByteIdenticalEnhance(tmpA.absolutePath, tmpC))
            assertFalse(LuminaApexXEngine.isByteIdenticalEnhance(null, tmpC))
        } finally {
            tmpA.delete()
            tmpB.delete()
            tmpC.delete()
        }
    }

    @Test
    fun chronosNeuralVideo_preserves12000CharPrompt_avoidsRetiredVeo_andChains60sSegments() {
        assertEquals(12_000, NeuralVideoClient.MAX_NEURAL_PROMPT_CHARS)
        assertEquals("gemini-omni-1.2-flash", NeuralVideoClient.OMNI_VIDEO_MODEL)
        assertFalse(NeuralVideoClient.OMNI_VIDEO_MODEL.contains("veo-3.1-generate-preview", ignoreCase = true))
        assertEquals(60, VideoProviderRouter.MAX_NEURAL_CHAIN_DURATION_SEC)

        val longPrompt = "Cinematic golden hour aerial glide over misty mountain ridges. ".repeat(60) + "FINAL_TOKEN_3500"
        assertTrue(longPrompt.length > 2_000)

        val omniReq = NeuralVideoClient.buildOmniInteractionRequest(
            prompt = longPrompt,
            aspectRatio = "16:9",
            durationSeconds = 12
        )
        assertTrue(omniReq.getString("input").contains("FINAL_TOKEN_3500"))
        assertFalse(omniReq.toString().contains("veo-3.1-generate-preview"))

        val gwReq = NeuralVideoClient.buildGatewayVideoJobRequest(
            prompt = longPrompt,
            aspectRatio = "16:9",
            durationSeconds = 15
        )
        assertTrue(gwReq.getString("prompt").contains("FINAL_TOKEN_3500"))

        val plan = CinemaProductionPlan(
            title = "Mountain Dawn",
            detectedLanguage = "en-US",
            visualStyleLock = "35mm anamorphic nature cinema",
            scenes = listOf(
                CinemaScene(1, 5, "Misty ridge sunrise", CameraMotion.PUSH_IN, "", ""),
                CinemaScene(2, 5, "Eagle glides above pine valley", CameraMotion.ORBIT_DRIFT, "", ""),
                CinemaScene(3, 5, "Sunlit glacial river", CameraMotion.PAN_RIGHT, "", ""),
                CinemaScene(4, 5, "Evening alpenglow summit", CameraMotion.PULL_OUT, "", "")
            )
        )
        val segs45 = VideoProviderRouter.buildNeuralSegmentPlan(plan, totalDurationSec = 45)
        assertEquals(3, segs45.size)
        assertEquals(45, segs45.sumOf { it.durationSec })
        assertTrue(segs45.all { it.durationSec <= 15 })

        val segs60 = VideoProviderRouter.buildNeuralSegmentPlan(plan, totalDurationSec = 60)
        assertEquals(4, segs60.size)
        assertEquals(60, segs60.sumOf { it.durationSec })
        assertTrue(segs60.all { it.durationSec <= 15 })
        assertTrue(segs60[1].prompt.contains("Seamless motion continuation"))
    }

    @Test
    fun chronosAudioMixer_uses48kStereo_ducksExplicitSfxAtMinus16Dbfs_andOutputsZeroOnSilence() {
        assertEquals(48_000, ChronosAudioMixer.STANDARD_SAMPLE_RATE)
        assertEquals(192_000, ChronosAudioMixer.BYTES_PER_SECOND)
        assertEquals(0.158489, ChronosAudioMixer.SFX_DUCK_UNDER_SPEECH_LINEAR, 0.0001)

        // 1) Pure silence even when ambientGain != 0
        val silent = ChronosAudioMixer.buildStandardizedStereoTrack(
            scenePcmList = listOf(null),
            sceneDurationsMs = listOf(1_000L),
            genre = ChronosGenre.CINEMATIC_MOVIE,
            ambientGain = 0.5f
        )
        assertEquals(192_000, silent.size)
        assertTrue(silent.all { it == 0.toByte() })

        // 2) Active speech + explicit SFX stem -> SFX is ducked underneath speech (~-16 dBFS)
        val speechSamples = ShortArray(48_000 * 2) { 4_000.toShort() }
        val sfxSamples = ShortArray(48_000 * 2) { 10_000.toShort() }
        val speechOnlyBytes = ChronosAudioMixer.buildStandardizedStereoTrack(
            scenePcmList = listOf(DecodedPcm(48_000, 2, speechSamples)),
            sceneDurationsMs = listOf(1_000L),
            genre = ChronosGenre.CINEMATIC_MOVIE
        )
        val sfxNoSpeechBytes = ChronosAudioMixer.buildStandardizedStereoTrack(
            scenePcmList = listOf(null),
            sceneDurationsMs = listOf(1_000L),
            genre = ChronosGenre.CINEMATIC_MOVIE,
            sfxPcmList = listOf(DecodedPcm(48_000, 2, sfxSamples))
        )
        val mixedBytes = ChronosAudioMixer.buildStandardizedStereoTrack(
            scenePcmList = listOf(DecodedPcm(48_000, 2, speechSamples)),
            sceneDurationsMs = listOf(1_000L),
            genre = ChronosGenre.CINEMATIC_MOVIE,
            sfxPcmList = listOf(DecodedPcm(48_000, 2, sfxSamples))
        )

        val midIndex = 24_000 * 2 // middle of 1s clip, well past 25ms fade-in & before 120ms tail fade
        val sSpeech = ByteBuffer.wrap(speechOnlyBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(midIndex).toInt()
        val sSfxUnducked = ByteBuffer.wrap(sfxNoSpeechBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(midIndex).toInt()
        val sMixed = ByteBuffer.wrap(mixedBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(midIndex).toInt()
        val addedDuckedSfx = abs(sMixed - sSpeech)
        assertTrue("Expected unducked SFX > 3500, got $sSfxUnducked", sSfxUnducked > 3_500)
        assertTrue(
            "Expected ducked SFX (~1585) strictly lower than unducked SFX ($sSfxUnducked), got $addedDuckedSfx",
            addedDuckedSfx in 1_000 until sSfxUnducked
        )
    }

    @Test
    fun storyboardRenderer_detectsActiveBoundsTrimsLetterbox_andUsesRecommendedSteps24() = runBlocking {
        val bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until 128) {
                for (x in 0 until 128) {
                    val color = if (y < 10 || y >= 118) {
                        Color.BLACK
                    } else {
                        Color.rgb((x * 3) and 0xFF, (y * 5) and 0xFF, ((x + y) * 7) and 0xFF)
                    }
                    bmp.setPixel(x, y, color)
                }
            }
            val bounds = StoryboardMp4Renderer.detectActiveContentBounds(bmp)
            assertTrue("Expected top letterbox trimmed >= 10, got ${bounds.top}", bounds.top >= 10)
            assertTrue("Expected bottom letterbox trimmed <= 118, got ${bounds.bottom}", bounds.bottom <= 118)

            val safeCrop = StoryboardMp4Renderer.computeBorderSafeCropRects(
                srcWidth = 128,
                srcHeight = 128,
                dstWidth = 1280,
                dstHeight = 720,
                motion = CameraMotion.PUSH_IN,
                rawT = 0.5f,
                activeContentBounds = bounds
            )
            assertTrue(safeCrop.srcTop >= bounds.top)
            assertTrue(safeCrop.srcBottom <= bounds.bottom)
        } finally {
            bmp.recycle()
        }

        val context: Context = ApplicationProvider.getApplicationContext()
        val prefs = context.getSharedPreferences("chronos_steps_${System.nanoTime()}", Context.MODE_PRIVATE)
        val store = SecureCredentialStore(prefs)
        val router = ImageProviderRouter(context, store, gatewayBaseUrlProvider = { "" })
        var capturedSteps = -1
        val renderer = StoryboardMp4Renderer(
            context = context,
            imageRouter = router,
            credentialStore = store,
            gatewayBaseUrlProvider = { "" },
            keyframeGenerator = { bp: VisualBlueprint, _, _ ->
                capturedSteps = bp.recommendedSteps
                Result.failure(RuntimeException("Stop after capturing blueprint steps"))
            }
        )
        renderer.render(
            plan = CinemaProductionPlan(
                title = "Steps Check",
                detectedLanguage = "en-US",
                visualStyleLock = "cinematic",
                scenes = listOf(CinemaScene(1, 5, "Ocean cliffs at sunrise", CameraMotion.PUSH_IN, "", ""))
            ),
            aspectRatio = "16:9",
            onStage = { _, _, _ -> }
        )
        assertEquals(24, capturedSteps)
    }

    @Test
    fun luminaApexX_prioritizesNanoBananaAndFlux2Dev_scoresEntropy_andEnrichesPbrMaterials() {
        val allLevels = listOf(
            ThinkingLevelOption.NORMAL,
            ThinkingLevelOption.THINKING,
            ThinkingLevelOption.AUTO_3_GEAR,
            ThinkingLevelOption.HIGH,
            ThinkingLevelOption.EXTREME_SUPER_POWERFUL
        )
        for (level in allLevels) {
            val chain = ImageProviderRouter.geminiModelChainFor(level)
            assertFalse("Must exclude unverified gemini-nano-banana-3 for $level", chain.contains(ImageProviderRouter.GEMINI_NANO_BANANA_3_MODEL))
            val expectedFirst = if (level == ThinkingLevelOption.HIGH || level == ThinkingLevelOption.EXTREME_SUPER_POWERFUL) {
                ImageProviderRouter.GEMINI_PRO_IMAGE_MODEL
            } else {
                ImageProviderRouter.GEMINI_FLASH_IMAGE_MODEL
            }
            assertEquals("Expected $expectedFirst first for $level", expectedFirst, chain.first())
        }

        assertEquals(20, ImageProviderRouter.FLUX_2_DEV_DEFAULT_STEPS)
        val fluxReq = ImageProviderRouter.buildFlux2DevMultipartRequest(
            url = "https://api.cloudflare.com/client/v4/accounts/acc/ai/run/@cf/black-forest-labs/flux-2-dev",
            apiToken = "tok",
            prompt = "Ultra Marine Blue Paper macro studio shot",
            width = 1024,
            height = 1024
        )
        val bodyBuf = Buffer()
        fluxReq.body!!.writeTo(bodyBuf)
        val bodyText = bodyBuf.readUtf8()
        assertTrue(bodyText.contains("name=\"steps\""))
        assertTrue(bodyText.contains("20"))

        val autoOrder = LuminaSuperMixedFusionDirector.selectModelOrder(
            genre = LuminaAestheticGenre.PHOTOREALISTIC_CINEMA,
            thinkingLevel = ThinkingLevelOption.AUTO_3_GEAR,
            hasReferenceImage = false
        )
        assertEquals(ImageProviderRouter.CF_FLUX_KLEIN, autoOrder.first())

        val highOrder = LuminaSuperMixedFusionDirector.selectModelOrder(
            genre = LuminaAestheticGenre.PHOTOREALISTIC_CINEMA,
            thinkingLevel = ThinkingLevelOption.HIGH,
            hasReferenceImage = false
        )
        assertEquals(ImageProviderRouter.CF_FLUX_2_DEV, highOrder.first())

        val context: Context = ApplicationProvider.getApplicationContext()
        val prefs = context.getSharedPreferences("lumina_score_${System.nanoTime()}", Context.MODE_PRIVATE)
        val router = ImageProviderRouter(context, SecureCredentialStore(prefs), gatewayBaseUrlProvider = { "" })
        val lowEntropySchnell = File.createTempFile("schnell_low_", ".jpg")
        val highEntropyFlux2Dev = File.createTempFile("flux2_hi_", ".jpg")
        try {
            lowEntropySchnell.writeBytes(ByteArray(32_000) { 0x11 })
            highEntropyFlux2Dev.writeBytes(ByteArray(260_000) { 0x22 })
            val schnellScore = router.scoreImageCandidate(
                file = lowEntropySchnell,
                requestedAspect = LuminaAspectSpec.SQUARE,
                latencyMs = 1_200L,
                modelId = ImageProviderRouter.CF_FLUX_SCHNELL,
                skipBoundsCheckForUnitTest = true
            )
            val flux2Score = router.scoreImageCandidate(
                file = highEntropyFlux2Dev,
                requestedAspect = LuminaAspectSpec.SQUARE,
                latencyMs = 4_500L,
                modelId = ImageProviderRouter.CF_FLUX_2_DEV,
                skipBoundsCheckForUnitTest = true
            )
            assertTrue(
                "Expected FLUX.2-dev high-entropy score (${flux2Score.score}) > low-entropy Schnell (${schnellScore.score})",
                flux2Score.score > schnellScore.score + 20
            )
        } finally {
            lowEntropySchnell.delete()
            highEntropyFlux2Dev.delete()
        }

        // Physical material prompt gets studio 3D/PBR enrichment even in Auto (Exact Prompt)
        val materialPrompt = "Ultra Marine Blue Paper"
        val enrichedMaterial = LuminaSuperMixedFusionDirector.buildEnrichedPrompt(
            baseMasterPrompt = materialPrompt,
            rawPrompt = materialPrompt,
            styleHint = "Auto (Exact Prompt)",
            genre = LuminaAestheticGenre.PHOTOREALISTIC_CINEMA
        )
        assertTrue(enrichedMaterial.contains("cotton-rag cellulose fiber", ignoreCase = true))
        assertTrue(enrichedMaterial.contains("35-degree softbox", ignoreCase = true))
        assertTrue(enrichedMaterial.contains("#120A8F"))

        // Non-material scene prompt remains unchanged under Auto (Exact Prompt)
        val nonMaterial = "A quiet rain-soaked 3d streetlamp in old Kolkata with reflections on wet cobblestones"
        val unchanged = LuminaSuperMixedFusionDirector.buildEnrichedPrompt(
            baseMasterPrompt = nonMaterial,
            rawPrompt = nonMaterial,
            styleHint = "Auto (Exact Prompt)",
            genre = LuminaAestheticGenre.PHOTOREALISTIC_CINEMA
        )
        assertEquals(nonMaterial, unchanged)

        // VisionQualityRefiner 5-point rubric + offline PBR upgrade + high-entropy export quality
        assertTrue(VisionQualityRefiner.FIVE_POINT_CRITIQUE_RUBRIC.contains("PBR material"))
        assertTrue(VisionQualityRefiner.FIVE_POINT_CRITIQUE_RUBRIC.contains("text spelling"))
        assertEquals(95, LuminaApexXEngine.HIGH_ENTROPY_EXPORT_QUALITY)

        runBlocking {
            val missingRefFile = File(context.cacheDir, "nonexistent_${System.nanoTime()}.png")
            val critique = VisionQualityRefiner(context).critiqueAndUpgrade(
                imageFile = missingRefFile,
                originalPrompt = materialPrompt,
                qualityRubric = VisionQualityRefiner.FIVE_POINT_CRITIQUE_RUBRIC
            )
            assertEquals("Local Refiner", critique.auditorUsed)
            assertTrue(critique.upgradedPrompt.contains("cellulose fiber", ignoreCase = true))
        }
    }
}
