package com.example

import com.example.media.ImageGenerationRepository
import com.example.multimodal.image.ImageProviderRouter
import com.example.multimodal.video.CameraMotion
import com.example.multimodal.video.ChronosAudioMode
import com.example.multimodal.video.ChronosGenre
import com.example.multimodal.video.ChronosSuperMixedFusionDirector
import com.example.multimodal.video.CinemaScene
import com.example.multimodal.video.StoryboardMp4Renderer
import com.example.security.SecureCredentialStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MediaPrecisionUpgradeTest {

    @Test
    fun align16_rounds1080AndAllCommonSizesToMultiplesOf16() {
        assertEquals(1088, StoryboardMp4Renderer.align16(1080))
        assertEquals(720, StoryboardMp4Renderer.align16(720))
        assertEquals(1280, StoryboardMp4Renderer.align16(1280))
        assertEquals(1920, StoryboardMp4Renderer.align16(1920))
        assertEquals(1024, StoryboardMp4Renderer.align16(1024))
        assertEquals(16, StoryboardMp4Renderer.align16(1))
        val samples = listOf(1, 319, 480, 720, 864, 1080, 1081, 1152, 1280, 1920)
        for (s in samples) {
            val aligned = StoryboardMp4Renderer.align16(s)
            assertTrue("Expected $aligned >= 16", aligned >= 16)
            assertEquals("Expected $aligned divisible by 16", 0, aligned % 16)
        }
    }

    @Test
    fun defaultImageAndVideoHttpTimeoutsMeetReliabilityFloor() {
        val ctx = RuntimeEnvironment.getApplication()
        val store = SecureCredentialStore(ctx)

        val imageRepo = ImageGenerationRepository(
            context = ctx,
            credentialStore = store,
            gatewayBaseUrlProvider = { "" }
        )
        assertEquals(20_000, imageRepo.configuredHttpClient.connectTimeoutMillis)
        assertEquals(30_000, imageRepo.configuredHttpClient.writeTimeoutMillis)
        assertEquals(120_000, imageRepo.configuredHttpClient.readTimeoutMillis)
        assertEquals(150_000, imageRepo.configuredHttpClient.callTimeoutMillis)

        val imageRouter = ImageProviderRouter(
            context = ctx,
            credentialStore = store,
            gatewayBaseUrlProvider = { "" }
        )
        assertEquals(15_000, imageRouter.configuredHttpClient.connectTimeoutMillis)
        assertEquals(30_000, imageRouter.configuredHttpClient.writeTimeoutMillis)
        assertEquals(90_000, imageRouter.configuredHttpClient.readTimeoutMillis)
        assertEquals(95_000, imageRouter.configuredHttpClient.callTimeoutMillis)

        val renderer = StoryboardMp4Renderer(
            context = ctx,
            imageRouter = imageRouter,
            credentialStore = store,
            gatewayBaseUrlProvider = { "" }
        )
        assertEquals(15_000, renderer.configuredHttpClient.connectTimeoutMillis)
        assertEquals(30_000, renderer.configuredHttpClient.writeTimeoutMillis)
        assertEquals(90_000, renderer.configuredHttpClient.readTimeoutMillis)
        assertEquals(110_000, renderer.configuredHttpClient.callTimeoutMillis)
    }

    @Test
    fun voiceoverMutedForcesScenicAmbientAndBlankNarrationSubtitles() {
        val durations = ChronosSuperMixedFusionDirector.computeExactSceneDurationsMs(12_000L)
        val chapters = ChronosSuperMixedFusionDirector.buildChapters(durations)
        val baseScenes = listOf(
            CinemaScene(
                sceneIndex = 1,
                durationSec = 6,
                visualPromptEn = "Golden sunrise drifting over misty mountain valleys",
                cameraMotion = CameraMotion.ZOOM_IN_SLOW,
                narrationText = "This spoken line must be muted completely.",
                subtitleText = "This subtitle must be cleared.",
                audioMode = ChronosAudioMode.NARRATED
            )
        )
        val fused = ChronosSuperMixedFusionDirector.buildFusedScenes(
            baseScenes = baseScenes,
            exactSceneDurationsMs = durations,
            chapters = chapters,
            genre = ChronosGenre.CINEMATIC_MOVIE,
            storyTitle = "Mountain Sunrise",
            rawPrompt = "Tell a dramatic story about a golden sunrise over mountains",
            voiceoverMuted = true
        )
        assertTrue(fused.isNotEmpty())
        assertTrue(fused.all { it.audioMode == ChronosAudioMode.SCENIC_AMBIENT })
        assertTrue(fused.all { it.narrationText.isBlank() })
        assertTrue(fused.all { it.subtitleText.isBlank() })
    }
}
