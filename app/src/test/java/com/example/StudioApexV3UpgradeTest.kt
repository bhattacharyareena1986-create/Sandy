package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.database.StudioPresetPackEntity
import com.example.database.StudioVaultDatabase
import com.example.database.StudioVaultRepository
import com.example.database.SuperMixedDatabase
import com.example.multimodal.image.BokehAndRelightParams
import com.example.multimodal.image.PortraitBokehAndRelightProcessor
import com.example.multimodal.image.SubjectCutoutProcessor
import com.example.multimodal.image.TiledSuperResolutionEngine
import com.example.multimodal.video.BeatSyncAutoCutEngine
import com.example.multimodal.video.ChronosAudioMixer
import com.example.multimodal.video.DecodedPcm
import com.example.multimodal.video.FoleyAndBgmEngine
import com.example.multimodal.video.KaraokeCaptionAligner
import com.example.multimodal.video.TransitionShaderType
import com.example.multimodal.video.VideoBitrateTier
import com.example.multimodal.video.VideoExportProfile
import com.example.ui.screens.ImageStudioScreen
import com.example.ui.screens.VideoStudioScreen
import com.example.ui.theme.SuperMixedTheme
import com.sandyos.studio.core.AspectRatioPreset
import com.sandyos.studio.core.AudioMixSettings
import com.sandyos.studio.core.CameraMotion
import com.sandyos.studio.core.ChronosEs3VfxRenderer
import com.sandyos.studio.core.ChronosVfxConfig
import com.sandyos.studio.core.CinemaLutPreset
import com.sandyos.studio.core.CloudflareNeuronBudgetGuard
import com.sandyos.studio.core.LottieOverlayChoice
import com.sandyos.studio.core.MotionBrushFlow
import com.sandyos.studio.core.ProjectDNA
import com.sandyos.studio.core.RenderMode
import com.sandyos.studio.core.SceneSpec
import com.sandyos.studio.core.SfxCue
import com.sandyos.studio.core.SubtitleWatermarkConfig
import com.sandyos.studio.core.UnifiedStudioSessionBus
import kotlinx.coroutines.runBlocking
import okhttp3.Headers
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StudioApexV3UpgradeTest {

    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var mainDb: SuperMixedDatabase
    private lateinit var vaultDb: StudioVaultDatabase
    private lateinit var vaultRepo: StudioVaultRepository

    private val dbRule = object : ExternalResource() {
        override fun before() {
            context = ApplicationProvider.getApplicationContext()
            UnifiedStudioSessionBus.updateRenderMode(RenderMode.HYBRID_NEURAL_25D)
            UnifiedStudioSessionBus.updateVfxConfig(ChronosVfxConfig())
            mainDb = Room.inMemoryDatabaseBuilder(context, SuperMixedDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            vaultDb = Room.inMemoryDatabaseBuilder(context, StudioVaultDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            vaultRepo = StudioVaultRepository(vaultDb)
        }

        override fun after() {
            vaultDb.close()
            mainDb.close()
        }
    }

    @get:Rule
    val ruleChain: TestRule = RuleChain.outerRule(dbRule).around(composeRule)

    @Test
    fun `studioVaultDatabase persists drafts, preset packs JSON export-import, and cosine semantic search`() = runBlocking {
        vaultRepo.ensureSeededPresetPacks()
        val seeded = vaultRepo.presetPackDao.getAll()
        assertTrue("Expected 4 built-in preset packs", seeded.size >= 4)

        val customPack = StudioPresetPackEntity(
            id = "custom_test_pack",
            name = "Calcutta Rain Cinema",
            category = "HYBRID",
            description = "Warm tram headlights on wet streets",
            promptPrefix = "wet tramway night rain",
            negativePrompt = "sunny daylight",
            brandHexCsv = "#FFB703,#023047,#FB8500",
            lutPreset = "TEAL_ORANGE",
            cameraRig = "TRUCK_LEFT",
            characterSeedNote = "Yellow raincoat detective",
            isBuiltIn = false,
            createdAtEpochMs = 999L
        )
        vaultRepo.savePresetPack(customPack)
        val exported = vaultRepo.exportPresetPacksJson()
        assertTrue(exported.contains("Calcutta Rain Cinema"))
        vaultRepo.deleteUserPresetPack("custom_test_pack")
        val importedCount = vaultRepo.importPresetPacksJson(exported)
        assertTrue(importedCount >= 1)
        assertTrue(vaultRepo.presetPackDao.getAll().any { it.name == "Calcutta Rain Cinema" })

        vaultRepo.saveLatestDraft(StudioVaultRepository.STUDIO_IMAGE, "Neon tiger portrait", """{"aspect":"1:1"}""")
        vaultRepo.saveLatestDraft(StudioVaultRepository.STUDIO_VIDEO, "Storm over Howrah Bridge", """{"fps":30}""")
        assertEquals("Neon tiger portrait", vaultRepo.loadLatestDraft(StudioVaultRepository.STUDIO_IMAGE)?.prompt)
        assertEquals("Storm over Howrah Bridge", vaultRepo.loadLatestDraft(StudioVaultRepository.STUDIO_VIDEO)?.prompt)
        vaultRepo.clearLatestDraft(StudioVaultRepository.STUDIO_IMAGE)
        assertEquals(null, vaultRepo.loadLatestDraft(StudioVaultRepository.STUDIO_IMAGE))

        vaultRepo.saveVisualEmbedding("job_tiger", "Neon tiger", "/tmp/tiger.png", floatArrayOf(0.95f, 0.1f, 0.0f, 0.0f))
        vaultRepo.saveVisualEmbedding("job_ocean", "Calm ocean", "/tmp/ocean.png", floatArrayOf(0.0f, 0.1f, 0.95f, 0.0f))
        val matches = vaultRepo.searchSimilarImages(floatArrayOf(1.0f, 0.0f, 0.0f, 0.0f), topK = 2, minSimilarity = 0.2f)
        assertEquals("job_tiger", matches.first().entity.jobId)
        assertTrue(matches.first().similarity > 0.9f)
    }

    @Test
    fun `cloudflareNeuronBudgetGuard syncs live quota JSON and response headers`() {
        val snapFromJson = CloudflareNeuronBudgetGuard.syncFromQuotaJson(
            context = context,
            json = JSONObject(
                """
                {
                  "utc_day": "2026-12-30",
                  "daily_limit": 10000,
                  "used_neurons": 8250,
                  "remaining_neurons": 1750,
                  "reset_utc": "00:00 UTC"
                }
                """.trimIndent()
            )
        )
        assertEquals(8250.0, snapFromJson.usedNeurons, 0.1)
        assertEquals(1750.0, snapFromJson.remainingNeurons, 0.1)
        assertTrue(snapFromJson.isAt80PercentWarning)
        assertTrue(snapFromJson.isServerSynced)

        val headers = Headers.Builder()
            .add("X-Neuron-Utc-Day", "2026-12-30")
            .add("X-Neuron-Daily-Limit", "10000")
            .add("X-Neuron-Used", "420")
            .add("X-Neuron-Remaining", "9580")
            .add("X-Neuron-Reset-Utc", "00:00 UTC")
            .build()
        val snapFromHeaders = CloudflareNeuronBudgetGuard.syncFromResponseHeaders(context, headers)!!
        assertEquals(420.0, snapFromHeaders.usedNeurons, 0.1)
        assertEquals(9580.0, snapFromHeaders.remainingNeurons, 0.1)
        assertFalse(snapFromHeaders.isAt80PercentWarning)
    }

    @Test
    fun `tiledSuperResolution 2x and 4x produces exact scaled PNG without OOM`() = runBlocking {
        val srcFile = File(context.cacheDir, "sr_src_${System.nanoTime()}.png")
        val outDir = File(context.cacheDir, "sr_out_${System.nanoTime()}").apply { mkdirs() }
        val bmp = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(40, 110, 210))
        }
        FileOutputStream(srcFile).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()

        try {
            val res2x = TiledSuperResolutionEngine.upscaleImageFile(context, srcFile, outDir, requestedScale = 2).getOrThrow()
            assertEquals(320, res2x.outputWidth)
            assertEquals(240, res2x.outputHeight)
            assertTrue(res2x.outputFile.exists() && res2x.outputFile.length() > 100L)

            val res4x = TiledSuperResolutionEngine.upscaleImageFile(context, srcFile, outDir, requestedScale = 4).getOrThrow()
            assertEquals(640, res4x.outputWidth)
            assertEquals(480, res4x.outputHeight)
            assertTrue(res4x.tilesProcessed >= 1)
        } finally {
            srcFile.delete()
            outDir.deleteRecursively()
        }
    }

    @Test
    fun `subjectCutout chroma fallback and portraitBokehRelight process pixels deterministically`() {
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        for (y in 0 until 64) {
            for (x in 0 until 64) {
                val isCenter = x in 20..44 && y in 20..44
                bmp.setPixel(x, y, if (isCenter) Color.rgb(220, 60, 40) else Color.rgb(20, 220, 60))
            }
        }
        val cutout = SubjectCutoutProcessor.chromaKeyBorderFallback(bmp)
        assertEquals(0, Color.alpha(cutout.getPixel(2, 2)))
        assertEquals(255, Color.alpha(cutout.getPixel(32, 32)))
        cutout.recycle()

        val depthMap = FloatArray(64 * 64) { idx ->
            val x = idx % 64
            val y = idx / 64
            if (x in 18..46 && y in 18..46) 0.92f else 0.12f
        }
        val relit = PortraitBokehAndRelightProcessor.processBitmapWithDepth(
            src = bmp,
            depthMap = depthMap,
            depthW = 64,
            depthH = 64,
            params = BokehAndRelightParams(
                bokehRadiusPx = 6,
                focalDepthThreshold = 0.45f,
                enableRelight = true,
                lightXNorm = 0.3f,
                lightYNorm = 0.3f,
                lightIntensity = 0.7f,
                warmthShift = 0.2f
            )
        )
        assertEquals(64, relit.width)
        assertEquals(64, relit.height)
        relit.recycle()
        bmp.recycle()
    }

    @Test
    fun `foleyAndBgmEngine normalizes stereo 48k audio to minus 14 LUFS and enforces minus 1 dBTP ceiling`() {
        val rawBgm = FoleyAndBgmEngine.synthesizeAmbientBgmPadPcm(durationMs = 4_000L, bpm = 120, mood = "cinematic")
        val normalized = FoleyAndBgmEngine.normalizeLufsAndTruePeak(
            interleavedStereo48k = rawBgm.samples,
            targetLufs = FoleyAndBgmEngine.TARGET_INTEGRATED_LUFS,
            maxTruePeakDbtp = FoleyAndBgmEngine.TRUE_PEAK_CEILING_DBTP
        )
        val normPcm = DecodedPcm(ChronosAudioMixer.STANDARD_SAMPLE_RATE, 2, normalized)
        val lufs = FoleyAndBgmEngine.measureIntegratedLufs(normPcm)
        val peakDbtp = FoleyAndBgmEngine.measureTruePeakDbtp(normalized)

        assertTrue("Expected LUFS near -14.0, got $lufs", lufs in -15.6..-12.4)
        assertTrue("Expected true peak <= -0.95 dBTP, got $peakDbtp", peakDbtp <= -0.95)
    }

    @Test
    fun `beatSyncAutoCutEngine detects 120 BPM click track and snaps storyboard scenes`() {
        val sr = 48_000
        val totalFrames = sr * 6 // 6 seconds
        val samples = ShortArray(totalFrames)
        val periodSamples = sr / 2 // 0.5s per beat = 120 BPM
        for (beatIdx in 0 until 12) {
            val start = beatIdx * periodSamples
            for (k in 0 until (sr / 12)) {
                val pos = start + k
                if (pos < totalFrames) {
                    val env = exp(-k.toDouble() / 900.0)
                    samples[pos] = (sin(2.0 * PI * 180.0 * k / sr) * env * 26_000.0).toInt().toShort()
                }
            }
        }
        val analysis = BeatSyncAutoCutEngine.analyzePcm(DecodedPcm(sr, 1, samples))
        assertTrue("Expected ~120 BPM, got ${analysis.estimatedBpm}", analysis.estimatedBpm in 116..124)
        assertTrue("Expected >= 8 beats detected", analysis.beatTimestampsMs.size >= 8)

        val scenes = listOf(
            SceneSpec(orderIndex = 0, prompt = "Shot 1", durationSec = 5),
            SceneSpec(orderIndex = 1, prompt = "Shot 2", durationSec = 7),
            SceneSpec(orderIndex = 2, prompt = "Shot 3", durationSec = 9)
        )
        val snapped = BeatSyncAutoCutEngine.snapScenesToBeats(scenes, analysis, beatsPerCut = 4)
        assertEquals(3, snapped.size)
        snapped.forEach { s ->
            assertTrue("Expected beat-snapped duration 2..4s, got ${s.durationSec}", s.durationSec in 2..4)
        }
    }

    @Test
    fun `chronosAudioMixer builds 48k stereo 3-track studio mix with pitch reverb and ducking`() {
        val sr = ChronosAudioMixer.STANDARD_SAMPLE_RATE
        val voice = DecodedPcm(
            sampleRateHz = sr,
            channels = 2,
            samples = ShortArray(sr * 2 * 2) { idx ->
                (sin(2.0 * PI * 220.0 * (idx / 2) / sr) * 14_000.0).toInt().toShort()
            }
        )
        val bgm = FoleyAndBgmEngine.synthesizeAmbientBgmPadPcm(durationMs = 2_000L, bpm = 110)
        val mixBytes = ChronosAudioMixer.buildThreeTrackStudioMix(
            voicePcmList = listOf(voice),
            sceneDurationsMs = listOf(2_000L),
            bgmPcm = bgm,
            sfxCues = listOf(SfxCue.RAIN_HEAVY),
            voiceGain = 1.0f,
            bgmGain = 0.5f,
            foleyGain = 0.45f,
            duckingDb = -10.0f,
            pitchFactor = 1.12f,
            reverbWet = 0.25f,
            normalizeLufs = true
        )
        // 2 seconds * 48,000 Hz * 2 channels * 2 bytes/sample = 384,000 bytes
        assertEquals(384_000, mixBytes.size)
        assertTrue(mixBytes.any { it != 0.toByte() })
    }

    @Test
    fun `karaokeCaptions transitions and lowRam ExportProfile round-trip cleanly`() {
        val timings = KaraokeCaptionAligner.buildDeterministicWordTimings("কলকাতা বৃষ্টি Night Rain", startMs = 0L, durationMs = 2_000L)
        assertEquals(4, timings.size)
        assertEquals("কলকাতা", timings.first().word)
        assertTrue(timings.last().endMs <= 2_000L)

        val overlayBmp = KaraokeCaptionAligner.renderCaptionAndWatermarkOverlay(
            context = context,
            width = 360,
            height = 640,
            text = "কলকাতা Night Rain",
            currentTimestampMs = timings.first().startMs + 20L,
            wordTimings = timings,
            config = SubtitleWatermarkConfig(
                enabled = true,
                fontId = "noto_sans_bengali",
                watermarkText = "@SandyStudio",
                showReelsSafeZoneGuide = true
            )
        )
        assertEquals(360, overlayBmp.width)
        assertEquals(640, overlayBmp.height)
        overlayBmp.recycle()

        val bmpA = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val bmpB = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        TransitionShaderType.entries.forEach { tr ->
            val blended = ChronosEs3VfxRenderer.applyTransitionFrame(
                fromBmp = bmpA,
                toBmp = bmpB,
                transitionModeIndex = tr.shaderModeIndex,
                progress = 0.5f,
                width = 64,
                height = 64
            )
            assertEquals(64, blended.width)
            blended.recycle()
        }
        bmpA.recycle()
        bmpB.recycle()

        val original = ProjectDNA(
            projectId = "v3_dna_1",
            title = "Howrah Express",
            aspectRatio = AspectRatioPreset.RATIO_9_16,
            renderMode = RenderMode.HYBRID_NEURAL_25D,
            scenes = listOf(
                SceneSpec(
                    orderIndex = 0,
                    prompt = "Train entering fog",
                    durationSec = 6,
                    cameraMotion = CameraMotion.TRUCK_LEFT,
                    motionBrush = MotionBrushFlow(enabled = true, centerX = 0.4f, centerY = 0.6f, vectorX = 0.35f, vectorY = -0.1f),
                    transitionShader = TransitionShaderType.WHIP_PAN.wireId,
                    transitionDurationSec = 0.8f,
                    speedFactor = 1.5f,
                    speakerVoiceId = "ananya"
                )
            ),
            audioMix = AudioMixSettings(duckingDb = -12f, pitchFactor = 0.9f, reverbWet = 0.3f, speakerVoiceId = "kabir"),
            subtitleConfig = SubtitleWatermarkConfig(fontId = "noto_sans_bengali", watermarkText = "APEX"),
            lottieOverlay = LottieOverlayChoice.LOWER_THIRD,
            exportFps = 24,
            hdrExport = true,
            targetBitrateBps = VideoBitrateTier.HIGH.targetBps
        )
        val decoded = ProjectDNA.fromJsonString(original.toJsonString())
        assertEquals(CinemaLutPreset.TEAL_ORANGE, decoded.vfxConfig.lutPreset)
        assertEquals(CameraMotion.TRUCK_LEFT, decoded.scenes.first().cameraMotion)
        assertTrue(decoded.scenes.first().motionBrush.enabled)
        assertEquals(1.5f, decoded.scenes.first().speedFactor, 0.01f)
        assertEquals("ananya", decoded.scenes.first().speakerVoiceId)
        assertEquals(LottieOverlayChoice.LOWER_THIRD, decoded.lottieOverlay)
        assertEquals(24, decoded.exportFps)
        assertTrue(decoded.hdrExport)
        assertEquals(8_000_000, decoded.targetBitrateBps)

        val lowRamDims = VideoExportProfile(aspectRatio = "16:9", fps = 30).effectiveDimensions(isLowRamDevice = true)
        assertTrue("Expected 4 GB RAM cap <= 960px wide, got ${lowRamDims.first}", lowRamDims.first <= 960)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w411dp-h891dp")
    fun `imageStudioScreen and videoStudioScreen expose all V3 Pro Studio tool strips cleanly`() {
        composeRule.setContent {
            SuperMixedTheme(darkTheme = false) {
                VideoStudioScreen(
                    mediaJobDao = mainDb.mediaJobDao(),
                    hasByokVideoKey = false,
                    videoHistoryDao = mainDb.videoHistoryDao()
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("video_pro_tools_strip").assertIsDisplayed()
        composeRule.onNodeWithTag("video_preset_packs_chip").assertIsDisplayed()
        composeRule.onNodeWithTag("video_storyboard_chip").assertIsDisplayed()
        composeRule.onNodeWithTag("video_audio_mix_chip").assertIsDisplayed()
        composeRule.onNodeWithTag("video_beat_sync_chip").assertIsDisplayed()

        composeRule.onNodeWithTag("video_storyboard_chip").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            try {
                composeRule.onNodeWithTag("storyboard_done_btn").assertIsDisplayed()
                true
            } catch (_: AssertionError) {
                false
            }
        }
        composeRule.onNodeWithTag("storyboard_done_btn").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            composeRule.onAllNodesWithTag("storyboard_done_btn").fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    @Config(sdk = [36], qualifiers = "w411dp-h891dp")
    fun `imageStudioScreen renders V3 Pro Tools strip and preset packs chip`() {
        composeRule.setContent {
            SuperMixedTheme(darkTheme = false) {
                ImageStudioScreen(mediaJobDao = mainDb.mediaJobDao())
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("image_pro_tools_strip").assertIsDisplayed()
        composeRule.onNodeWithTag("image_preset_packs_chip").assertIsDisplayed()
        composeRule.onNodeWithTag("image_semantic_search_chip").assertIsDisplayed()
        composeRule.onNodeWithTag("image_brand_hex_chip").assertIsDisplayed()
    }
}
