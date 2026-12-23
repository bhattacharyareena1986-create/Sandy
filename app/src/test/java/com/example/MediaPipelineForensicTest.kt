package com.example

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.example.data.models.ThinkingLevelOption
import com.example.multimodal.image.ImageProviderRouter
import com.example.multimodal.image.LuminaAestheticGenre
import com.example.multimodal.image.LuminaAspectSpec
import com.example.multimodal.image.LuminaSuperMixedFusionDirector
import com.example.multimodal.video.CameraMotion
import com.example.multimodal.video.ChronosAudioMixer
import com.example.multimodal.video.ChronosGenre
import com.example.multimodal.video.CinemaProductionPlan
import com.example.multimodal.video.CinemaScene
import com.example.multimodal.video.NarrationSanitizer
import com.example.multimodal.video.StoryboardMp4Renderer
import com.example.security.SecureCredentialStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.URLDecoder

@RunWith(RobolectricTestRunner::class)
class MediaPipelineForensicTest {

    @Test
    fun `image prompt fidelity keeps realistic 3D fur tiger as PHOTOREALISTIC_CINEMA without Pixar`() {
        val rawPrompt = "realistic Royal Bengal Tiger with detailed 3D fur texture in Sundarbans"
        val genre = LuminaSuperMixedFusionDirector.detectGenre(rawPrompt, styleHint = "Auto (Exact Prompt)")
        assertEquals(LuminaAestheticGenre.PHOTOREALISTIC_CINEMA, genre)

        val enriched = LuminaSuperMixedFusionDirector.buildEnrichedPrompt(
            baseMasterPrompt = rawPrompt,
            rawPrompt = rawPrompt,
            styleHint = "Auto (Exact Prompt)",
            genre = genre
        )
        assertFalse("Must never inject Pixar into realistic wildlife prompt!", enriched.contains("Pixar", ignoreCase = true))
        assertTrue(enriched.startsWith(rawPrompt))
        assertEquals(LuminaAestheticGenre.AUTO, LuminaAestheticGenre.entries.first())

        // Genuine 3D animation requests must still route to THREE_D_ANIMATION
        val genuine3d = LuminaSuperMixedFusionDirector.detectGenre("Cute fox 3D animation Pixar style", null)
        assertEquals(LuminaAestheticGenre.THREE_D_ANIMATION, genuine3d)

        // Negated 3D requests must NOT route to THREE_D_ANIMATION
        val negated3d = LuminaSuperMixedFusionDirector.detectGenre("portrait photo with no 3D effect", null)
        assertEquals(LuminaAestheticGenre.ULTRA_PORTRAIT, negated3d)
    }

    @Test
    fun `pollinations guard uses enhance false, preserves over 700 chars up to 1800, and routes keyed endpoint`() {
        val prompt = "Sundarbans tiger " + "mangrove_mist ".repeat(70) + "UNIQUE_TAIL_TOKEN"
        assertTrue(prompt.length > 700)

        val unkeyedUrl = ImageProviderRouter.buildPollinationsUrl(prompt, LuminaAspectSpec.LANDSCAPE, apiKey = null)
        assertTrue(unkeyedUrl.startsWith("https://image.pollinations.ai/prompt/"))
        assertTrue(unkeyedUrl.contains("enhance=false"))
        assertFalse(unkeyedUrl.contains("enhance=true"))
        val decodedUnkeyed = URLDecoder.decode(unkeyedUrl.substringAfter("/prompt/").substringBefore("?"), "UTF-8")
        assertTrue("Expected tail token preserved without 700-char truncation", decodedUnkeyed.contains("UNIQUE_TAIL_TOKEN"))

        val keyedUrl = ImageProviderRouter.buildPollinationsUrl(prompt, LuminaAspectSpec.PORTRAIT, apiKey = "pl_test_key")
        assertTrue(keyedUrl.startsWith("https://gen.pollinations.ai/image/"))
        assertTrue(keyedUrl.contains("model=flux"))
        assertTrue(keyedUrl.contains("nologo=true"))
        assertTrue(keyedUrl.contains("enhance=false"))
    }

    @Test
    fun `gemini generateContent parser extracts inlineData and inline_data image bytes and selects Nano Banana chains`() {
        val original = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x42)
        val b64 = Base64.encodeToString(original, Base64.NO_WRAP)

        val camelJson = """
            {"candidates":[{"content":{"parts":[{"text":"Here is your image"},{"inlineData":{"mimeType":"image/png","data":"$b64"}}]}}]}
        """.trimIndent()
        assertArrayEquals(original, ImageProviderRouter.extractGeminiGenerateContentImageBytes(camelJson))

        val snakeJson = """
            {"candidates":[{"content":{"parts":[{"inline_data":{"mime_type":"image/png","data":"$b64"}}]}}]}
        """.trimIndent()
        assertArrayEquals(original, ImageProviderRouter.extractGeminiGenerateContentImageBytes(snakeJson))

        assertEquals(
            listOf("gemini-3-pro-image", "gemini-3.1-flash-image", "gemini-3.1-flash-lite-image"),
            ImageProviderRouter.geminiModelChainFor(ThinkingLevelOption.HIGH)
        )
        assertEquals(
            listOf("gemini-3.1-flash-image", "gemini-3.1-flash-lite-image"),
            ImageProviderRouter.geminiModelChainFor(ThinkingLevelOption.NORMAL)
        )
    }

    @Test
    fun `chronos audio mixer produces strictly zero RMS energy when input is silent even with nonzero ambientGain`() {
        val pcmBytes = ChronosAudioMixer.buildStandardizedStereoTrack(
            scenePcmList = listOf(null, null),
            sceneDurationsMs = listOf(1_000L, 1_000L),
            genre = ChronosGenre.CINEMATIC_MOVIE,
            ambientGain = 0.05f // must still remain pure digital silence!
        )
        assertEquals(ChronosAudioMixer.BYTES_PER_SECOND * 2, pcmBytes.size)
        var nonZeroFound = false
        for (b in pcmBytes) {
            if (b.toInt() != 0) {
                nonZeroFound = true
                break
            }
        }
        assertFalse("Expected pure digital silence (zero RMS energy) with no sine-wave drone!", nonZeroFound)
    }

    @Test
    fun `cleanNarrationForSpeech strips scene labels chapter markers markdown and double punctuation`() {
        assertEquals(
            "A tiger walks quietly.",
            NarrationSanitizer.cleanNarrationForSpeech("Scene 1/6 (Ch.2): A tiger walks **quietly**.")
        )
        assertEquals(
            "Morning mist drifts over the river.",
            NarrationSanitizer.cleanNarrationForSpeech("[SCENE 1 — OPENING] Ch.1 • ## Morning mist drifts over the river..")
        )
    }

    @Test
    fun `storyboard renderer fails loudly instead of rendering fake colored slide MP4 when all keyframes fail`() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val prefs = context.getSharedPreferences("forensic_zero_slide_${System.nanoTime()}", Context.MODE_PRIVATE)
        val store = SecureCredentialStore(prefs)
        val router = ImageProviderRouter(context, store, gatewayBaseUrlProvider = { "" })

        var attempts = 0
        val renderer = StoryboardMp4Renderer(
            context = context,
            imageRouter = router,
            credentialStore = store,
            gatewayBaseUrlProvider = { "" },
            keyframeGenerator = { _, _, _ ->
                attempts++
                Result.failure(RuntimeException("Simulated provider outage"))
            }
        )

        val plan = CinemaProductionPlan(
            title = "Sundarbans Dawn",
            detectedLanguage = "en-US",
            visualStyleLock = "photorealistic wildlife documentary",
            scenes = listOf(
                CinemaScene(1, 5, "Royal Bengal Tiger in mist", CameraMotion.ZOOM_IN_SLOW, "Morning arrives.", "Morning arrives."),
                CinemaScene(2, 5, "Mangrove river reflection", CameraMotion.PAN_LEFT_TO_RIGHT, "Water glows softly.", "Water glows softly.")
            )
        )

        val result = renderer.render(
            plan = plan,
            aspectRatio = "16:9",
            onStage = { _, _, _ -> }
        )

        assertTrue("Expected failure Result when all keyframes fail (no fake slide MP4!)", result.isFailure)
        val msg = result.exceptionOrNull()?.message.orEmpty()
        assertTrue("Expected actionable error message, got: $msg", msg.contains("keyframe", ignoreCase = true))
        // 2 scenes * (1 initial + 2 retries) = 6 attempts
        assertEquals(6, attempts)
    }
}
