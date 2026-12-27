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
            listOf("gemini-nano-banana-3", "gemini-3-pro-image", "gemini-3.1-flash-image", "gemini-3.1-flash-lite-image", "gemini-2.5-flash-image"),
            ImageProviderRouter.geminiModelChainFor(ThinkingLevelOption.HIGH)
        )
        assertEquals(
            listOf("gemini-nano-banana-3", "gemini-3.1-flash-image", "gemini-3.1-flash-lite-image", "gemini-2.5-flash-image"),
            ImageProviderRouter.geminiModelChainFor(ThinkingLevelOption.NORMAL)
        )
        assertFalse(
            com.example.media.ImageModelOption.entries.any { it.id.contains("imagen-3", ignoreCase = true) }
        )
        assertEquals("png", ImageProviderRouter.detectImageExtension(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D)))
        assertEquals("jpg", ImageProviderRouter.detectImageExtension(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())))
        assertEquals("webp", ImageProviderRouter.detectImageExtension("RIFF\u0000\u0000\u0000\u0000WEBP".toByteArray(Charsets.ISO_8859_1)))
        val seededA = ImageProviderRouter.buildPollinationsUrl("golden lake", LuminaAspectSpec.LANDSCAPE, seed = 101)
        val seededB = ImageProviderRouter.buildPollinationsUrl("golden lake", LuminaAspectSpec.LANDSCAPE, seed = 202)
        assertTrue(seededA.contains("&seed=101"))
        assertTrue(seededB.contains("&seed=202"))
        assertTrue(seededA != seededB)
        assertEquals(
            "Free zero-key fallback used (rate-limited & watermarked). Sign in to Smart Gateway or add a free Cloudflare Workers AI token (or paid Gemini key) in Settings for HD watermark-free FLUX.",
            ImageProviderRouter.FREE_FALLBACK_WARNING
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

        val attempts = java.util.concurrent.atomic.AtomicInteger(0)
        val renderer = StoryboardMp4Renderer(
            context = context,
            imageRouter = router,
            credentialStore = store,
            gatewayBaseUrlProvider = { "" },
            keyframeGenerator = { _, _, _ ->
                attempts.incrementAndGet()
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
        assertEquals(6, attempts.get())
    }

    @Test
    fun `chronos fusion director produces 12 distinct 60s visuals, zero filler narration, and silences scenic prompts`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val brain = com.example.multimodal.video.CinemaDirectorBrain(context)
        val durations60 = com.example.multimodal.video.ChronosSuperMixedFusionDirector.computeExactSceneDurationsMs(60_000L)
        assertEquals(12, durations60.size)
        assertEquals(60_000L, durations60.sum())

        val basePlan = brain.buildDeterministicPlan(
            cleanPrompt = "A brave lighthouse keeper lights the beacon. Waves smash the coastal cliffs. A distant ship turns safely home.",
            aspectRatio = "16:9",
            sceneCount = 12,
            secPerScene = 5
        )
        assertEquals(12, basePlan.scenes.map { it.visualPromptEn }.distinct().size)

        val chapters = com.example.multimodal.video.ChronosSuperMixedFusionDirector.buildChapters(durations60)
        val fused = com.example.multimodal.video.ChronosSuperMixedFusionDirector.buildFusedScenes(
            baseScenes = basePlan.scenes,
            exactSceneDurationsMs = durations60,
            chapters = chapters,
            genre = ChronosGenre.CINEMATIC_MOVIE,
            storyTitle = "Beacon of Hope",
            rawPrompt = "Tell a story about a brave lighthouse keeper. Waves smash the cliffs. A ship turns safely home.",
            voiceoverMuted = false
        )
        val bannedFillers = listOf(
            "At peak intensity",
            "A decisive surge",
            "As the storm settles",
            "Finally, the frame holds"
        )
        assertEquals(12, fused.map { it.visualPromptEn }.distinct().size)
        for (i in fused.indices) {
            val n = fused[i].narrationText
            bannedFillers.forEach { filler ->
                assertFalse("Banned filler '$filler' found in scene ${i + 1}: $n", n.contains(filler, ignoreCase = true))
            }
            if (i > 0 && n.isNotBlank()) {
                assertFalse("Consecutive identical narration at scene ${i + 1}", n.equals(fused[i - 1].narrationText, ignoreCase = true))
            }
            assertTrue("Subtitle exceeded 90 chars: ${fused[i].subtitleText.length}", fused[i].subtitleText.length <= 90)
        }

        // Purely scenic prompt without story request must stay silent with empty subtitles
        val scenicPrompt = "Golden sunset over calm ocean beach, slow pan drone shot, 4k cinematic lighting"
        assertTrue(com.example.multimodal.video.ChronosSuperMixedFusionDirector.isVisualScenicPromptWithoutStory(scenicPrompt))
        val scenicFused = com.example.multimodal.video.ChronosSuperMixedFusionDirector.buildFusedScenes(
            baseScenes = basePlan.scenes,
            exactSceneDurationsMs = durations60,
            chapters = chapters,
            genre = ChronosGenre.CINEMATIC_MOVIE,
            storyTitle = "Golden Sunset",
            rawPrompt = scenicPrompt,
            voiceoverMuted = false
        )
        assertTrue(scenicFused.all {
            it.narrationText.isEmpty() &&
                it.subtitleText.isEmpty() &&
                it.audioMode == com.example.multimodal.video.ChronosAudioMode.SCENIC_AMBIENT
        })
        assertFalse(com.example.media.NeuralVideoClient.OMNI_VIDEO_MODEL.contains("veo-3.1", ignoreCase = true))

        // Muted voiceover must produce empty narration & empty subtitles
        val mutedFused = com.example.multimodal.video.ChronosSuperMixedFusionDirector.buildFusedScenes(
            baseScenes = basePlan.scenes,
            exactSceneDurationsMs = durations60,
            chapters = chapters,
            genre = ChronosGenre.CINEMATIC_MOVIE,
            storyTitle = "Muted Story",
            rawPrompt = "Tell a story about a brave lighthouse keeper.",
            voiceoverMuted = true
        )
        assertTrue(mutedFused.all { it.narrationText.isEmpty() && it.subtitleText.isEmpty() })
    }

    @Test
    fun `media job dao updateProgress is strictly monotonic and never regresses from 58 to 6`() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val db = androidx.room.Room.inMemoryDatabaseBuilder(
            context,
            com.example.database.SuperMixedDatabase::class.java
        ).allowMainThreadQueries().build()
        try {
            val dao = db.mediaJobDao()
            val id = "monotonic_test_job"
            dao.upsertJob(
                com.example.database.MediaJobEntity(
                    id = id,
                    mediaType = "VIDEO",
                    engineMode = "chronos_apex_v",
                    prompt = "ocean waves",
                    stylePreset = "AUTO",
                    aspectRatio = "16:9",
                    durationSeconds = 60,
                    status = "GENERATING_FRAMES",
                    statusMessage = "Generating...",
                    progressPercent = 58
                )
            )
            dao.updateProgress(id, "DEEP_THINKING", "Restarted...", 6)
            assertEquals(58, dao.getJobById(id)?.progressPercent)
            dao.updateProgress(id, "RENDERING_MP4", "Encoding...", 74)
            assertEquals(74, dao.getJobById(id)?.progressPercent)
        } finally {
            db.close()
        }
    }

    @Test
    fun `chronos studio prefs persist duration aspect ratio genre and audioModePreference across tab recreation`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val prefs = context.getSharedPreferences("chronos_studio_prefs", Context.MODE_PRIVATE)
        prefs.edit()
            .putInt("duration_sec", 60)
            .putString("aspect_ratio", "16:9")
            .putString("selected_genre", ChronosGenre.CINEMATIC_MOVIE.name)
            .putString("audio_mode_preference", "SCENIC_AMBIENT")
            .commit()

        val reloaded = context.getSharedPreferences("chronos_studio_prefs", Context.MODE_PRIVATE)
        assertEquals(60, reloaded.getInt("duration_sec", 30))
        assertEquals("16:9", reloaded.getString("aspect_ratio", null))
        assertEquals(ChronosGenre.CINEMATIC_MOVIE.name, reloaded.getString("selected_genre", null))
        assertEquals("SCENIC_AMBIENT", reloaded.getString("audio_mode_preference", null))
    }

    @Test
    fun `neural video client parses both uri and inline base64 data from gemini omni interactions api`() {
        assertEquals("gemini-omni-1.2-flash", com.example.media.NeuralVideoClient.OMNI_VIDEO_MODEL)

        val reqJson = com.example.media.NeuralVideoClient.buildOmniInteractionRequest(
            prompt = "Ocean sunrise aerial drift",
            aspectRatio = "16:9",
            durationSeconds = 8,
            resolution = "1080p",
            previousInteractionId = "int_prev_123"
        )
        assertEquals("gemini-omni-1.2-flash", reqJson.getString("model"))
        assertTrue(reqJson.getBoolean("background"))
        assertEquals("int_prev_123", reqJson.getString("previous_interaction_id"))
        assertEquals("8s", reqJson.getJSONObject("response_format").getString("duration"))
        assertEquals("1080p", reqJson.getJSONObject("response_format").getString("resolution"))

        val uriResponse = org.json.JSONObject(
            """
            {
              "id": "int_1",
              "status": "completed",
              "steps": [
                {"type": "thinking", "content": [{"type": "text", "text": "planning"}]},
                {"type": "model_output", "content": [{"type": "video", "mime_type": "video/mp4", "uri": "https://generativelanguage.googleapis.com/v1beta/files/abc123"}]}
              ]
            }
            """.trimIndent()
        )
        val uriPayload = com.example.media.NeuralVideoClient.extractOmniVideoPayload(uriResponse)
        assertTrue(uriPayload is com.example.media.OmniVideoPayload.RemoteUri)
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/files/abc123",
            (uriPayload as com.example.media.OmniVideoPayload.RemoteUri).uri
        )

        val inlineResponse = org.json.JSONObject(
            """
            {
              "id": "int_2",
              "status": "completed",
              "steps": [
                {"type": "model_output", "content": [{"type": "video", "mime_type": "video/mp4", "data": "AAAAIGZ0eXBpc29t"}]}
              ]
            }
            """.trimIndent()
        )
        val inlinePayload = com.example.media.NeuralVideoClient.extractOmniVideoPayload(inlineResponse)
        assertTrue(inlinePayload is com.example.media.OmniVideoPayload.InlineBase64)
        assertEquals(
            "AAAAIGZ0eXBpc29t",
            (inlinePayload as com.example.media.OmniVideoPayload.InlineBase64).data
        )
    }

    @Test
    fun `director json repair strips fences and fixes trailing commas and media export detects magic bytes`() {
        val messy = """
            ```json
            {
              "title": "Sunset Sea",
              "items": [1, 2,],
            }
            ```
        """.trimIndent()
        val parsed = com.example.multimodal.DirectorJsonRepair.extractJsonObject(messy)
        assertEquals("Sunset Sea", parsed?.optString("title"))

        val (jpgMime, jpgExt) = com.example.media.MediaExportHelper.detectImageMimeAndExtension(
            byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        )
        assertEquals("image/jpeg", jpgMime)
        assertEquals("jpg", jpgExt)

        val (pngMime, pngExt) = com.example.media.MediaExportHelper.detectImageMimeAndExtension(
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D)
        )
        assertEquals("image/png", pngMime)
        assertEquals("png", pngExt)

        val (webpMime, webpExt) = com.example.media.MediaExportHelper.detectImageMimeAndExtension(
            "RIFF\u0000\u0000\u0000\u0000WEBP".toByteArray(Charsets.ISO_8859_1)
        )
        assertEquals("image/webp", webpMime)
        assertEquals("webp", webpExt)
    }

    @Test
    fun `chronos audio mixer measures exact wav duration and camera motion parses all 7 cinema modes`() {
        val tmp = java.io.File.createTempFile("wav_dur_", ".wav")
        try {
            StoryboardMp4Renderer.writeSilentWav(tmp, durationSec = 6, sampleRateHz = 22_050)
            val measuredMs = ChronosAudioMixer.measureWavDurationMs(tmp.readBytes())
            assertEquals(6_000L, measuredMs)
        } finally {
            tmp.delete()
        }

        val canonical = listOf("PUSH_IN", "PULL_OUT", "PAN_LEFT", "PAN_RIGHT", "TILT_UP", "ORBIT_DRIFT", "LOCKED_CINEMA")
        canonical.forEachIndexed { idx, name ->
            assertEquals(name, CameraMotion.parse(name, idx).wireName)
        }
    }
}
