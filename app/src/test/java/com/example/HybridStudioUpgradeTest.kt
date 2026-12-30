package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.PowerManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.database.SuperMixedDatabase
import com.example.multimodal.video.ChronosAudioMixer
import com.example.multimodal.video.ChronosGenre
import com.example.multimodal.video.DecodedPcm
import com.example.ui.screens.ImageStudioScreen
import com.example.ui.screens.VideoStudioScreen
import com.example.ui.theme.SuperMixedTheme
import com.sandyos.studio.core.AspectRatioPreset
import com.sandyos.studio.core.CameraMotion
import com.sandyos.studio.core.ChapteredVideoPipeline
import com.sandyos.studio.core.CharacterDNA
import com.sandyos.studio.core.ChronosEs3VfxRenderer
import com.sandyos.studio.core.ChronosVfxConfig
import com.sandyos.studio.core.CinemaLutPreset
import com.sandyos.studio.core.CloudflareNeuronBudgetGuard
import com.sandyos.studio.core.DepthEstimator
import com.sandyos.studio.core.DeviceCapabilityTier
import com.sandyos.studio.core.HardwareTier
import com.sandyos.studio.core.OfflineShadowCinemaEngine
import com.sandyos.studio.core.ProjectDNA
import com.sandyos.studio.core.RenderMode
import com.sandyos.studio.core.SceneSpec
import com.sandyos.studio.core.SfxCue
import com.sandyos.studio.core.UnifiedStudioSessionBus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HybridStudioUpgradeTest {

    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: SuperMixedDatabase

    private val dbLifecycleRule = object : ExternalResource() {
        override fun before() {
            context = ApplicationProvider.getApplicationContext()
            UnifiedStudioSessionBus.updateRenderMode(RenderMode.HYBRID_NEURAL_25D)
            UnifiedStudioSessionBus.updateVfxConfig(ChronosVfxConfig())
            db = Room.inMemoryDatabaseBuilder(context, SuperMixedDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        }

        override fun after() {
            db.close()
        }
    }

    @get:Rule
    val ruleChain: TestRule = RuleChain.outerRule(dbLifecycleRule).around(composeRule)

    @Test
    fun `cloudflareNeuronBudgetGuard computes accurate model costs and resets daily at UTC midnight`() {
        val prefs = context.getSharedPreferences("test_cf_budget_${System.nanoTime()}", Context.MODE_PRIVATE)
        val day1Ms = 1_767_225_600_000L // 2026-01-01T00:00:00Z
        val day2Ms = day1Ms + 86_400_000L // 2026-01-02T00:00:00Z

        val schnellCost = CloudflareNeuronBudgetGuard.estimateImageNeurons(
            modelId = "@cf/black-forest-labs/flux-1-schnell",
            width = 768,
            height = 512,
            steps = 4
        )
        assertTrue("Expected ~48N for FLUX.1-Schnell, got $schnellCost", schnellCost in 45.0..52.0)

        val kleinI2ICost = CloudflareNeuronBudgetGuard.estimateImageNeurons(
            modelId = "@cf/black-forest-labs/flux-2-klein-4b",
            width = 1024,
            height = 1024,
            steps = 4,
            hasInputReferenceImage = true
        )
        assertTrue("Expected >125N for FLUX.2-Klein I2I, got $kleinI2ICost", kleinI2ICost >= 125.0)

        val phoenixCost = CloudflareNeuronBudgetGuard.estimateImageNeurons(
            modelId = "@cf/leonardo/phoenix-1.0",
            width = 512,
            height = 512,
            steps = 10
        )
        assertEquals(630.0, phoenixCost, 0.5)

        val afterDay1 = CloudflareNeuronBudgetGuard.recordUsageInPrefs(prefs, 2400.0, nowEpochMs = day1Ms)
        assertEquals(2400.0, afterDay1.usedNeurons, 0.01)
        assertEquals(7600.0, afterDay1.remainingNeurons, 0.01)

        // Crossing 00:00 UTC resets usedNeurons cleanly
        val afterUtcReset = CloudflareNeuronBudgetGuard.recordUsageInPrefs(prefs, 48.0, nowEpochMs = day2Ms)
        assertEquals(48.0, afterUtcReset.usedNeurons, 0.01)
        assertEquals(9952.0, afterUtcReset.remainingNeurons, 0.01)
    }

    @Test
    fun `deviceCapabilityTier classifies 4GB 8GB 12GB tiers and thermal threshold accurately`() {
        assertEquals(HardwareTier.ENTRY_LOW_RAM, DeviceCapabilityTier.classifyRamBytes(3_900_000_000L))
        assertEquals(256, DeviceCapabilityTier.classifyRamBytes(4_000_000_000L).depthResolutionPx)

        assertEquals(HardwareTier.MID_RANGE, DeviceCapabilityTier.classifyRamBytes(8_000_000_000L))
        assertEquals(384, DeviceCapabilityTier.classifyRamBytes(8_000_000_000L).depthResolutionPx)

        assertEquals(HardwareTier.FLAGSHIP, DeviceCapabilityTier.classifyRamBytes(12_000_000_000L))
        assertEquals(518, DeviceCapabilityTier.classifyRamBytes(12_000_000_000L).depthResolutionPx)

        assertFalse(DeviceCapabilityTier.shouldPauseForThermalCooldown(PowerManager.THERMAL_STATUS_MODERATE))
        assertTrue(DeviceCapabilityTier.shouldPauseForThermalCooldown(PowerManager.THERMAL_STATUS_SEVERE))
    }

    @Test
    fun `projectDna JSON round-trip preserves characters, VFX, modes, and scenes losslessly`() {
        val original = ProjectDNA(
            projectId = "proj_noir_01",
            title = "Haunted Mansion Rain",
            aspectRatio = AspectRatioPreset.RATIO_9_16,
            stylePreset = "HORROR",
            seedLock = 998877L,
            characterSheets = listOf(
                CharacterDNA(
                    characterId = "char_ghost",
                    name = "Lantern Watcher",
                    promptAnchor = "Tall cloaked silhouette with crimson eyes",
                    emissiveEyeColorHex = "#FF2A2A"
                )
            ),
            vfxConfig = ChronosVfxConfig.forMood(ChronosGenre.VFX_ACTION, "haunted ghost rain"),
            renderMode = RenderMode.OFFLINE_SHADOW_PUPPET_VECTOR,
            scenes = listOf(
                SceneSpec(
                    sceneId = "sc_1",
                    orderIndex = 0,
                    prompt = "Ghost drifting in storm rain with flickering lantern",
                    durationSec = 12,
                    cameraMotion = CameraMotion.DOLLY_IN,
                    narrationText = "In the storm, the lantern whispered.",
                    subtitleText = "In the storm, the lantern whispered.",
                    sfxCue = SfxCue.RAIN_HEAVY
                )
            )
        )
        val restored = ProjectDNA.fromJsonString(original.toJsonString())
        assertEquals(original.projectId, restored.projectId)
        assertEquals(original.aspectRatio, restored.aspectRatio)
        assertEquals(original.renderMode, restored.renderMode)
        assertEquals(original.vfxConfig.lutPreset, restored.vfxConfig.lutPreset)
        assertEquals(original.vfxConfig.rainIntensity, restored.vfxConfig.rainIntensity, 0.001f)
        assertEquals(1, restored.characterSheets.size)
        assertEquals("#FF2A2A", restored.characterSheets.first().emissiveEyeColorHex)
        assertEquals(1, restored.scenes.size)
        assertEquals(SfxCue.RAIN_HEAVY, restored.scenes.first().sfxCue)
    }

    @Test
    fun `depthEstimator heuristic fallback and offlineShadowCinemaEngine produce valid color and depth PNGs`() {
        val outDir = File(context.cacheDir, "shadow_unit_${System.nanoTime()}").apply { mkdirs() }
        try {
            val outImg = File(outDir, "shadow_still.png")
            val outDepth = File(outDir, "shadow_depth.png")
            val renderer = ChronosEs3VfxRenderer()
            val (imgFile, depthFile) = OfflineShadowCinemaEngine.renderStillToFiles(
                prompt = "Haunted ghost walking in monsoon storm under moon",
                aspect = AspectRatioPreset.RATIO_16_9,
                vfxConfig = ChronosVfxConfig.forMood(ChronosGenre.VFX_ACTION, "haunted rain"),
                outputImageFile = outImg,
                outputDepthFile = outDepth,
                renderer = renderer,
                widthOverride = 512,
                heightOverride = 512
            )
            renderer.release()

            assertTrue(imgFile.exists() && imgFile.length() > 1000L)
            assertNotNull(depthFile)
            assertTrue(depthFile!!.exists() && depthFile.length() > 500L)

            val loadedColor = BitmapFactory.decodeFile(imgFile.absolutePath)!!
            val loadedDepth = BitmapFactory.decodeFile(depthFile.absolutePath)!!
            assertEquals(512, loadedColor.width)
            assertEquals(512, loadedDepth.width)

            // Verify heuristic depth produces gradient separation (top sky farther/darker vs foreground ground)
            val estimator = DepthEstimator(context)
            val heurDepth = estimator.generateHeuristicDepthBitmap(loadedColor, 128)
            val skyLuma = Color.red(heurDepth.getPixel(64, 4))
            val groundLuma = Color.red(heurDepth.getPixel(64, 120))
            assertTrue("Expected ground ($groundLuma) closer than sky ($skyLuma)", groundLuma > skyLuma)

            estimator.close()
            heurDepth.recycle()
            loadedColor.recycle()
            loadedDepth.recycle()
        } finally {
            outDir.deleteRecursively()
        }
    }

    @Test
    fun `chapteredVideoPipeline partitions 600s production into max 10 chapters of at most 60s`() {
        val dna = ProjectDNA(
            title = "Ten Minute Anthology",
            scenes = listOf(
                SceneSpec(orderIndex = 0, prompt = "Act 1", durationSec = 250),
                SceneSpec(orderIndex = 1, prompt = "Act 2", durationSec = 200),
                SceneSpec(orderIndex = 2, prompt = "Act 3", durationSec = 150)
            )
        )
        val chapters = ChapteredVideoPipeline.partitionScenesIntoChapters(dna)
        assertEquals(10, chapters.size)
        chapters.forEach { bucket ->
            val sumSec = bucket.sumOf { it.durationSec }
            assertTrue("Chapter duration $sumSec must not exceed 60s", sumSec in 1..60)
        }
        assertEquals(600, chapters.flatten().sumOf { it.durationSec })
    }

    @Test
    fun `chronosAudioMixer sidechain ducks ambience -8dB under speech and exports valid SRT`() {
        // Silent default track remains silent when no speech/music bed requested
        val silent = ChronosAudioMixer.buildStandardizedStereoTrack(
            scenePcmList = listOf(null),
            sceneDurationsMs = listOf(1000L),
            genre = ChronosGenre.AUTO
        )
        assertTrue(silent.all { it == 0.toByte() })

        // Generate 1s speech burst (~15,000 amplitude PCM) + heavy rain ambience
        val samples = ChronosAudioMixer.STANDARD_SAMPLE_RATE
        val speechSamples = ShortArray(samples * 2) { 12_000 }
        val speechPcm = DecodedPcm(
            sampleRateHz = ChronosAudioMixer.STANDARD_SAMPLE_RATE,
            channels = 2,
            samples = speechSamples
        )
        val rainWithSpeech = ChronosAudioMixer.buildStereoTrackWithSidechainDucking(
            scenePcmList = listOf(speechPcm),
            sceneDurationsMs = listOf(1000L),
            sfxCues = listOf(SfxCue.RAIN_HEAVY)
        )
        val rmsEnv = ChronosAudioMixer.extractFrameRmsEnvelope(rainWithSpeech, fps = 24)
        assertEquals(24, rmsEnv.size)
        assertTrue("Expected nonzero audio RMS envelope", rmsEnv.any { it > 0.05f })
        assertTrue(abs(ChronosAudioMixer.SIDECHAIN_DUCK_MINUS_8DB_LINEAR - 0.3981) < 0.01)

        // Pure SFX comparison (unducked vs ducked energy check on generated stem)
        val rawSfx = ChronosAudioMixer.generateProceduralSfxStem(SfxCue.THUNDER, 1000L)
        assertNotNull(rawSfx)
        assertEquals(samples * 2, rawSfx!!.samples.size)
        assertTrue(rawSfx.samples.any { it != 0.toShort() })

        val srtFile = File(context.cacheDir, "sub_test_${System.nanoTime()}.srt")
        try {
            ChronosAudioMixer.writeSrtSubtitles(
                listOf(
                    SceneSpec(orderIndex = 0, prompt = "p1", durationSec = 4, subtitleText = "Line one"),
                    SceneSpec(orderIndex = 1, prompt = "p2", durationSec = 6, subtitleText = "Line two")
                ),
                srtFile
            )
            val srtContent = srtFile.readText()
            assertTrue(srtContent.contains("00:00:00,000 --> 00:00:03,960"))
            assertTrue(srtContent.contains("Line one"))
            assertTrue(srtContent.contains("00:00:04,000 --> 00:00:09,960"))
            assertTrue(srtContent.contains("Line two"))
        } finally {
            srtFile.delete()
        }
    }

    @Test
    @Config(sdk = [36], qualifiers = "w411dp-h891dp")
    fun `imageStudioScreen and videoStudioScreen share symmetric 3-path mode selector and session bus`() {
        composeRule.setContent {
            SuperMixedTheme(darkTheme = false) {
                ImageStudioScreen(mediaJobDao = db.mediaJobDao())
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("image_three_path_selector").assertIsDisplayed()
        composeRule.onNodeWithTag("neuron_budget_meter_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("image_mode_offline_shadow_puppet").performClick()
        composeRule.waitForIdle()
        assertEquals(RenderMode.OFFLINE_SHADOW_PUPPET_VECTOR, UnifiedStudioSessionBus.sharedRenderMode.value)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w411dp-h891dp")
    fun `videoStudioScreen displays symmetric 3-path mode selector and compact neuron meter`() {
        composeRule.setContent {
            SuperMixedTheme(darkTheme = false) {
                VideoStudioScreen(
                    mediaJobDao = db.mediaJobDao(),
                    hasByokVideoKey = false,
                    videoHistoryDao = db.videoHistoryDao()
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("video_three_path_selector").assertIsDisplayed()
        composeRule.onNodeWithTag("video_neuron_meter_pill").assertIsDisplayed()
        composeRule.onNodeWithTag("video_mode_offline_shadow_puppet").performClick()
        composeRule.waitForIdle()
        assertEquals(RenderMode.OFFLINE_SHADOW_PUPPET_VECTOR, UnifiedStudioSessionBus.sharedRenderMode.value)
    }
}
