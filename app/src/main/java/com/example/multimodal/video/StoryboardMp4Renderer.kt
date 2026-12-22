package com.example.multimodal.video

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Base64
import com.example.media.MediaExportHelper
import com.example.multimodal.image.ImageProviderRouter
import com.example.multimodal.image.LuminaAspectSpec
import com.example.multimodal.image.VisualBlueprint
import com.example.multimodal.image.VisualIntentMode
import com.example.multimodal.image.VisualPromptArchitect
import com.example.security.SecureCredentialStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Path B: $0.00 Free AI Storyboard-to-Cinema MP4 Renderer for CHRONOS APEX-V.
 *
 *  Step 1) Generates cohesive HD keyframes per distinct visual beat via LUMINA APEX-X ImageProviderRouter.
 *  Step 2) Synthesizes natural EN/BN/HI voiceover audio + standardizes via [ChronosAudioMixer]
 *          to 44,100 Hz stereo PCM mixed with a soft genre-matched ducking ambient bed.
 *  Step 3) Renders chunked <=60s chapters using a streaming 2-bitmap sliding window and exact
 *          millisecond constant-frame-rate PTS timestamps (`KEY_MAX_B_FRAMES = 0`).
 *  Step 4) Stitches chapters and applies [ChronosGlVfxEffect] via Media3 [VideoRenderPipeline.stitchChaptersWithMedia3]
 *          into permanent private `filesDir/generated_videos`.
 */
class StoryboardMp4Renderer(
    private val context: Context,
    private val imageRouter: ImageProviderRouter,
    private val credentialStore: SecureCredentialStore,
    private val gatewayBaseUrlProvider: () -> String,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    suspend fun render(
        plan: CinemaProductionPlan,
        aspectRatio: String,
        referenceImagePath: String? = null,
        exactSceneDurationsMs: List<Long>? = null,
        chapters: List<VideoChapterPlan>? = null,
        genre: ChronosGenre = ChronosGenre.AUTO,
        onStage: suspend (status: String, progress: Int, message: String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        VideoRenderPipeline.withExclusiveRenderSession {
            runCatching {
                val (videoW, videoH) = VideoRenderPipeline.resolveAlignedDimensions(aspectRatio)
                val aspectSpec = when (aspectRatio.trim()) {
                    "9:16" -> LuminaAspectSpec.PORTRAIT
                    "1:1" -> LuminaAspectSpec.SQUARE
                    "4:5" -> LuminaAspectSpec.FOUR_FIVE
                    "4:3" -> LuminaAspectSpec.FOUR_THREE
                    else -> LuminaAspectSpec.LANDSCAPE
                }
                val resolvedGenre = if (genre == ChronosGenre.AUTO) {
                    ChronosVfxShaders.detectGenre("${plan.title} ${plan.visualStyleLock}")
                } else {
                    genre
                }
                val sceneDurationsMs = if (exactSceneDurationsMs != null && exactSceneDurationsMs.size == plan.scenes.size) {
                    exactSceneDurationsMs
                } else {
                    plan.scenes.map { (it.durationSec.coerceAtLeast(1)) * 1_000L }
                }
                val resolvedChapters = chapters?.takeIf { it.isNotEmpty() }
                    ?: ChronosSuperMixedFusionDirector.buildChapters(sceneDurationsMs)

                val tempDir = File(context.cacheDir, "video_scenes/chronos_${UUID.randomUUID()}").apply { mkdirs() }

                try {
                    // Step 1: Generate cohesive HD scene frames (capped at MAX_UNIQUE_KEYFRAMES to protect free daily quota)
                    val totalScenes = plan.scenes.size
                    val generatedByPrompt = linkedMapOf<String, File>()
                    val generatedSlotFiles = ArrayList<File>(MAX_UNIQUE_KEYFRAMES)
                    val frameFiles = ArrayList<File>(totalScenes)
                    for ((idx, scene) in plan.scenes.withIndex()) {
                        val promptKey = if (idx == 0 && !referenceImagePath.isNullOrBlank()) {
                            "REF_0_${scene.visualPromptEn}"
                        } else {
                            scene.visualPromptEn
                        }
                        val cached = generatedByPrompt[promptKey]
                        if (cached != null && cached.exists() && cached.length() > 0L) {
                            frameFiles.add(cached)
                            continue
                        }
                        if (generatedSlotFiles.size >= MAX_UNIQUE_KEYFRAMES) {
                            val reuseFile = generatedSlotFiles[idx % generatedSlotFiles.size]
                            frameFiles.add(reuseFile)
                            continue
                        }

                        val pct = 14 + (((generatedSlotFiles.size + 1).toFloat() / minOf(totalScenes, MAX_UNIQUE_KEYFRAMES).coerceAtLeast(1)) * 44f).toInt()
                        onStage("GENERATING_FRAMES", pct.coerceIn(14, 58), "Generating visuals (${idx + 1}/$totalScenes)...")
                        val blueprint = VisualBlueprint(
                            detectedLanguage = "English",
                            intentMode = if (idx == 0 && !referenceImagePath.isNullOrBlank()) {
                                VisualIntentMode.EDIT_REFERENCE
                            } else {
                                VisualIntentMode.GENERATE
                            },
                            masterPromptEn = scene.visualPromptEn,
                            negativePrompt = VisualPromptArchitect.DEFAULT_NEGATIVE_PROMPT,
                            recommendedSteps = 4,
                            thinkingSummary = plan.title
                        )
                        val res = imageRouter.routeAndGenerate(
                            blueprint = blueprint,
                            aspect = aspectSpec,
                            referenceImagePath = if (idx == 0) referenceImagePath else null
                        )
                        val resolvedFile = if (res.isSuccess) {
                            res.getOrThrow().file
                        } else {
                            com.example.diagnostics.ForensicErrorStore.record(
                                screenTag = "VideoStudio",
                                module = "KEYFRAME",
                                summary = "Keyframe ${idx + 1}/$totalScenes fell back to cinematic slide: ${res.exceptionOrNull()?.localizedMessage ?: "unknown"}",
                                throwable = res.exceptionOrNull(),
                                providerOrModel = "ImageProviderRouter"
                            )
                            File(tempDir, "scene_fallback_${idx + 1}.png").also { fallback ->
                                createCinematicSlide(videoW, videoH, plan.title, scene, totalScenes).let { bmp ->
                                    fallback.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
                                    bmp.recycle()
                                }
                            }
                        }
                        generatedByPrompt[promptKey] = resolvedFile
                        generatedSlotFiles.add(resolvedFile)
                        frameFiles.add(resolvedFile)
                        if (idx < totalScenes - 1 && generatedSlotFiles.size >= 6) {
                            delay(320L)
                        }
                    }

                    // Step 2: Synthesize voiceover audio with per-scene 14s timeout & proportional budget (never discards completed lines)
                    val expectedTotalDurationMs = sceneDurationsMs.sum().coerceAtLeast(5_000L)
                    onStage("SYNTHESIZING_AUDIO", 60, "Synthesizing 44.1kHz stereo narration & ambient mix...")
                    val audioFiles = synthesizeSceneVoiceovers(
                        scenes = plan.scenes,
                        sceneDurationsMs = sceneDurationsMs,
                        totalDurationMs = expectedTotalDurationMs,
                        languageTag = plan.detectedLanguage,
                        tempDir = tempDir,
                        onProgress = { idx, total ->
                            val pct = 60 + (((idx + 1).toFloat() / total.coerceAtLeast(1)) * 7f).toInt()
                            onStage("SYNTHESIZING_AUDIO", pct.coerceIn(60, 67), "Voiceover ${idx + 1}/$total...")
                        }
                    )

                    // Step 3: Chunked <=60s chapter H.264/AAC encoding with streaming 2-bitmap memory safety
                    val chapterMp4Files = ArrayList<File>(resolvedChapters.size)
                    val totalChapters = resolvedChapters.size.coerceAtLeast(1)
                    for ((cIdx, chapter) in resolvedChapters.withIndex()) {
                        val chapterScenes = chapter.sceneIndices.map { plan.scenes[it] }
                        val chapterFrames = chapter.sceneIndices.map { frameFiles[it] }
                        val chapterAudios = chapter.sceneIndices.map { audioFiles.getOrNull(it) }
                        val chapterDurationsMs = chapter.sceneIndices.map { sceneDurationsMs[it] }
                        val chapterOut = File(tempDir, "chapter_${chapter.chapterIndex}.mp4")

                        val basePct = 68 + ((cIdx * 24) / totalChapters)
                        val spanPct = (24 / totalChapters).coerceAtLeast(4)
                        val chapterLabel = if (totalChapters > 1) "Chapter ${chapter.chapterIndex}/$totalChapters" else "H.264 MP4"
                        onStage("RENDERING_MP4", basePct, "Rendering $chapterLabel...")

                        try {
                            encodeChapterMp4(
                                outputFile = chapterOut,
                                scenes = chapterScenes,
                                sceneDurationsMs = chapterDurationsMs,
                                frameFiles = chapterFrames,
                                sceneAudios = chapterAudios,
                                genre = resolvedGenre,
                                width = videoW,
                                height = videoH,
                                onProgress = { ratio ->
                                    val p = (basePct + (ratio * spanPct)).toInt().coerceIn(68, 92)
                                    onStage("RENDERING_MP4", p, "Rendering $chapterLabel (${(ratio * 100).toInt()}%)...")
                                }
                            )
                        } catch (t: Throwable) {
                            com.example.diagnostics.ForensicErrorStore.record(
                                screenTag = "VideoStudio",
                                module = "CHAPTER_ENCODE",
                                summary = "Chapter ${chapter.chapterIndex}/$totalChapters encode failed: ${t.localizedMessage ?: t.javaClass.simpleName}",
                                throwable = t,
                                providerOrModel = "MediaCodec_H264"
                            )
                            throw t
                        }
                        chapterMp4Files.add(chapterOut)
                    }

                    // Step 4: Per-chapter GLSL VFX + fast Media3 Composition transmux stitch into persistent filesDir
                    onStage("RENDERING_MP4", 94, "Applying VFX shaders & stitching MP4...")
                    val outMp4 = File(MediaExportHelper.videosDir(context), "chronos_${UUID.randomUUID()}.mp4")
                    try {
                        VideoRenderPipeline.stitchChaptersWithMedia3(
                            context = context,
                            chapterFiles = chapterMp4Files,
                            outputFile = outMp4,
                            genre = resolvedGenre,
                            applyGlEffect = true,
                            expectedTotalDurationMs = expectedTotalDurationMs
                        )
                    } catch (t: Throwable) {
                        com.example.diagnostics.ForensicErrorStore.record(
                            screenTag = "VideoStudio",
                            module = "MEDIA3_STITCH",
                            summary = "Media3 stitch failed (${chapterMp4Files.size} chapters, target=${expectedTotalDurationMs}ms): ${t.localizedMessage ?: t.javaClass.simpleName}",
                            throwable = t,
                            providerOrModel = "Media3Transformer"
                        )
                        throw t
                    }
                    val validation = validateMp4Integrity(outMp4)
                    if (!validation.isValid) {
                        val reason = validation.reason ?: "Final MP4 integrity verification failed."
                        com.example.diagnostics.ForensicErrorStore.record(
                            screenTag = "VideoStudio",
                            module = "MEDIA3_STITCH",
                            summary = "MP4 integrity check failed: $reason (bytes=${outMp4.length()})",
                            providerOrModel = "MediaMetadataRetriever"
                        )
                        runCatching { outMp4.delete() }
                        error(reason)
                    }
                    onStage("COMPLETED", 100, "Cinema MP4 ready")
                    outMp4
                } finally {
                    tempDir.deleteRecursively()
                }
            }
        }
    }

    private suspend fun synthesizeSceneVoiceovers(
        scenes: List<CinemaScene>,
        sceneDurationsMs: List<Long>,
        totalDurationMs: Long,
        languageTag: String,
        tempDir: File,
        onProgress: suspend (idx: Int, total: Int) -> Unit
    ): List<File?> {
        val gatewayUrl = gatewayBaseUrlProvider().trim().trimEnd('/')
        val gatewayToken = credentialStore.getGatewayClientToken()?.trim().orEmpty()
        val canTryMelo = languageTag.startsWith("en", ignoreCase = true) &&
            gatewayUrl.startsWith("https://", ignoreCase = true) &&
            gatewayToken.isNotEmpty()

        val totalAudioBudgetMs = maxOf(120_000L, totalDurationMs * 2L)
        val startMs = android.os.SystemClock.elapsedRealtime()

        var ttsRef: TextToSpeech? = null
        val locale = when {
            languageTag.startsWith("bn", ignoreCase = true) -> Locale.forLanguageTag("bn-IN")
            languageTag.startsWith("hi", ignoreCase = true) -> Locale.forLanguageTag("hi-IN")
            else -> Locale.US
        }

        // Deduplicate identical narration text so repeated beats reuse already-synthesized audio immediately
        val narrationCache = linkedMapOf<String, File>()
        val results = ArrayList<File?>(scenes.size)

        return try {
            val ttsReady = withTimeoutOrNull(10_000L) {
                suspendCancellableCoroutine<Boolean> { cont ->
                    val engine = TextToSpeech(context) { status ->
                        if (cont.isActive) cont.resume(status == TextToSpeech.SUCCESS)
                    }
                    ttsRef = engine
                    cont.invokeOnCancellation { runCatching { engine.shutdown() } }
                }
            } ?: false
            val tts = if (ttsReady) ttsRef else null
            val usableTts = if (tts != null) {
                val avail = runCatching { tts.isLanguageAvailable(locale) }
                    .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
                if (avail >= TextToSpeech.LANG_AVAILABLE) {
                    tts.setLanguage(locale)
                    VideoRenderPipeline.selectBestNeuralVoice(tts, locale)?.let { voice ->
                        runCatching { tts.voice = voice }
                    }
                    true
                } else {
                    val defLocale = Locale.getDefault()
                    val defAvail = runCatching { tts.isLanguageAvailable(defLocale) }
                        .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
                    if (defAvail >= TextToSpeech.LANG_AVAILABLE) {
                        tts.setLanguage(defLocale)
                        VideoRenderPipeline.selectBestNeuralVoice(tts, defLocale)?.let { voice ->
                            runCatching { tts.voice = voice }
                        }
                        true
                    } else {
                        false
                    }
                }
            } else false

            for ((idx, scene) in scenes.withIndex()) {
                val elapsedMs = android.os.SystemClock.elapsedRealtime() - startMs
                val budgetExceeded = elapsedMs >= totalAudioBudgetMs
                val cleanLine = scene.narrationText.trim().take(260)
                val cached = narrationCache[cleanLine]
                if (cached != null && cached.exists() && cached.length() > 44L) {
                    results.add(cached)
                    onProgress(idx, scenes.size)
                    continue
                }

                val wavFile = File(tempDir, "vo_${idx + 1}.wav")
                if (budgetExceeded) {
                    android.util.Log.w(
                        "StoryboardMp4Renderer",
                        "Proportional audio budget (${totalAudioBudgetMs}ms) reached at scene ${idx + 1}/${scenes.size}; keeping synthesized audio and filling remainder."
                    )
                    val sec = ((sceneDurationsMs.getOrElse(idx) { 5_000L } + 500L) / 1_000L).toInt().coerceIn(1, 30)
                    results.add(runCatching { writeSilentWav(wavFile, sec) }.getOrNull())
                    onProgress(idx, scenes.size)
                    continue
                }

                val wavOk = if (usableTts && tts != null && cleanLine.isNotEmpty()) {
                    withTimeoutOrNull(14_000L) {
                        suspendCancellableCoroutine<Boolean> { cont ->
                            val uttId = "chronos_vo_${idx + 1}_${System.nanoTime()}"
                            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                override fun onStart(utteranceId: String?) {}
                                override fun onDone(utteranceId: String?) {
                                    if (utteranceId == uttId && cont.isActive) cont.resume(true)
                                }
                                @Deprecated("Deprecated in Java")
                                override fun onError(utteranceId: String?) {
                                    if (utteranceId == uttId && cont.isActive) cont.resume(false)
                                }
                                override fun onError(utteranceId: String?, errorCode: Int) {
                                    if (utteranceId == uttId && cont.isActive) cont.resume(false)
                                }
                            })
                            val r = tts.synthesizeToFile(cleanLine, Bundle(), wavFile, uttId)
                            if (r != TextToSpeech.SUCCESS && cont.isActive) cont.resume(false)
                        }
                    } ?: false
                } else false

                if (wavOk && wavFile.exists() && wavFile.length() > 44L) {
                    if (cleanLine.isNotEmpty()) narrationCache[cleanLine] = wavFile
                    results.add(wavFile)
                } else {
                    if (cleanLine.isNotEmpty()) {
                        com.example.diagnostics.ForensicErrorStore.record(
                            screenTag = "VideoStudio",
                            module = "TTS_AUDIO",
                            summary = "Scene ${idx + 1} voiceover synthesis failed or timed out (usableTts=$usableTts, lang=$languageTag)",
                            providerOrModel = "AndroidTTS"
                        )
                    }
                    if (canTryMelo && cleanLine.isNotEmpty()) {
                        withTimeoutOrNull(14_000L) {
                            runCatching {
                                val payload = JSONObject()
                                    .put("input", cleanLine)
                                    .put("lang", "EN")
                                val req = Request.Builder()
                                    .url("$gatewayUrl/v1/audio/speech")
                                    .header("Authorization", "Bearer $gatewayToken")
                                    .header("Content-Type", "application/json")
                                    .post(payload.toString().toRequestBody(jsonMedia))
                                    .build()
                                httpClient.newCall(req).execute().use { resp ->
                                    if (resp.isSuccessful) {
                                        val b64 = JSONObject(resp.body?.string().orEmpty()).optString("audio_b64")
                                        if (b64.isNotBlank()) {
                                            FileOutputStream(File(tempDir, "melo_${idx + 1}.mp3")).use {
                                                it.write(Base64.decode(b64, Base64.DEFAULT))
                                            }
                                        }
                                    } else {
                                        com.example.diagnostics.ForensicErrorStore.record(
                                            screenTag = "VideoStudio",
                                            module = "TTS_AUDIO",
                                            summary = "MeloTTS fallback HTTP ${resp.code} for scene ${idx + 1}",
                                            httpCode = resp.code,
                                            providerOrModel = "MeloTTS_Proxy"
                                        )
                                    }
                                }
                            }.onFailure { err ->
                                com.example.diagnostics.ForensicErrorStore.record(
                                    screenTag = "VideoStudio",
                                    module = "TTS_AUDIO",
                                    summary = "MeloTTS fallback error for scene ${idx + 1}: ${err.localizedMessage ?: err.javaClass.simpleName}",
                                    throwable = err,
                                    providerOrModel = "MeloTTS_Proxy"
                                )
                            }
                        }
                    }
                    val sec = ((sceneDurationsMs.getOrElse(idx) { 5_000L } + 500L) / 1_000L).toInt().coerceIn(1, 30)
                    results.add(runCatching { writeSilentWav(wavFile, sec) }.getOrNull())
                }
                onProgress(idx, scenes.size)
            }
            results
        } finally {
            runCatching { ttsRef?.stop() }
            runCatching { ttsRef?.shutdown() }
        }
    }

    private fun createCinematicSlide(
        width: Int,
        height: Int,
        title: String,
        scene: CinemaScene,
        total: Int
    ): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val palettes = listOf(
            intArrayOf(Color.parseColor("#1A73E8"), Color.parseColor("#0D47A1")),
            intArrayOf(Color.parseColor("#7C4DFF"), Color.parseColor("#311B92")),
            intArrayOf(Color.parseColor("#00897B"), Color.parseColor("#004D40")),
            intArrayOf(Color.parseColor("#D81B60"), Color.parseColor("#880E4F"))
        )
        val pair = palettes[(scene.sceneIndex - 1) % palettes.size]
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), pair[0], pair[1], Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(38, 255, 255, 255) }
        canvas.drawCircle(width * 0.8f, height * 0.22f, min(width, height) * 0.28f, circlePaint)
        canvas.drawCircle(width * 0.18f, height * 0.8f, min(width, height) * 0.2f, circlePaint)

        val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(220, 255, 255, 255)
            textSize = min(width, height) * 0.04f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("$title • SCENE ${scene.sceneIndex}/$total", width / 2f, height * 0.34f, badgePaint)

        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = min(width, height) * 0.052f
            typeface = Typeface.DEFAULT_BOLD
        }
        val boxW = (width * 0.78f).toInt().coerceAtLeast(100)
        val layout = StaticLayout.Builder
            .obtain(scene.subtitleText, 0, scene.subtitleText.length, textPaint, boxW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(4)
            .build()
        canvas.save()
        canvas.translate((width - boxW) / 2f, height * 0.44f)
        layout.draw(canvas)
        canvas.restore()
        return bmp
    }

    private suspend fun encodeChapterMp4(
        outputFile: File,
        scenes: List<CinemaScene>,
        sceneDurationsMs: List<Long>,
        frameFiles: List<File>,
        sceneAudios: List<File?>,
        genre: ChronosGenre,
        width: Int,
        height: Int,
        onProgress: suspend (Float) -> Unit
    ) {
        val parentDir = outputFile.parentFile ?: context.cacheDir
        val rawVideoFile = File(parentDir, "${outputFile.nameWithoutExtension}_v.mp4")
        val rawAudioFile = File(parentDir, "${outputFile.nameWithoutExtension}_a.m4a")
        try {
            val framesWritten = encodeVideoOnlyTrack(
                videoOutFile = rawVideoFile,
                scenes = scenes,
                sceneDurationsMs = sceneDurationsMs,
                frameFiles = frameFiles,
                width = width,
                height = height,
                onProgress = onProgress
            )
            if (framesWritten <= 0 || !rawVideoFile.exists() || rawVideoFile.length() <= 1_000L) {
                error("H.264 encoder wrote $framesWritten valid video frames for chapter ${outputFile.name}.")
            }

            // Standardize narration + subtle genre ambient bed to 44,100 Hz stereo PCM ONLY when valid audio samples exist
            val decodedScenePcms = sceneAudios.map { f ->
                f?.takeIf { it.exists() && it.length() > 44L }
                    ?.let { runCatching { ChronosAudioMixer.decodeWavPcm16(it.readBytes()) }.getOrNull() }
            }
            val standardizedStereoPcm = runCatching {
                ChronosAudioMixer.buildStandardizedStereoTrack(
                    scenePcmList = decodedScenePcms,
                    sceneDurationsMs = sceneDurationsMs,
                    genre = genre
                )
            }.getOrDefault(ByteArray(0))

            val hasAudioTrack = standardizedStereoPcm.isNotEmpty() && runCatching {
                encodeAudioOnlyTrack(rawAudioFile, standardizedStereoPcm)
            }.getOrDefault(false) && rawAudioFile.exists() && rawAudioFile.length() > 256L

            if (hasAudioTrack) {
                val muxOk = runCatching {
                    muxVideoAndAudioLossless(rawVideoFile, rawAudioFile, outputFile)
                }.isSuccess
                if (!muxOk || !outputFile.exists() || outputFile.length() <= 1_000L) {
                    android.util.Log.w("StoryboardMp4Renderer", "Audio+Video mux failed for ${outputFile.name}; keeping valid video-only MP4.")
                    rawVideoFile.copyTo(outputFile, overwrite = true)
                }
            } else {
                rawVideoFile.copyTo(outputFile, overwrite = true)
            }
        } finally {
            runCatching { if (rawVideoFile.exists()) rawVideoFile.delete() }
            runCatching { if (rawAudioFile.exists()) rawAudioFile.delete() }
        }
    }

    /**
     * Encodes ONLY the H.264 video track into [videoOutFile]. Because no audio track delays
     * `muxer.start()`, zero frames are dropped between `INFO_OUTPUT_FORMAT_CHANGED` and EOS.
     */
    private suspend fun encodeVideoOnlyTrack(
        videoOutFile: File,
        scenes: List<CinemaScene>,
        sceneDurationsMs: List<Long>,
        frameFiles: List<File>,
        width: Int,
        height: Int,
        onProgress: suspend (Float) -> Unit
    ): Int {
        val fps = 15
        val bitRate = if (width >= 1280) 3_000_000 else 2_200_000
        val videoFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            }
        }

        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        encoder.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val inputSurface = encoder.createInputSurface()
        encoder.start()

        val muxer = MediaMuxer(videoOutFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var videoTrackIndex = -1
        var muxerStarted = false
        val bufferInfo = MediaCodec.BufferInfo()
        val videoFrameCounter = intArrayOf(0)

        val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = min(width, height) * 0.036f
            typeface = Typeface.DEFAULT_BOLD
            setShadowLayer(4f, 0f, 2f, Color.BLACK)
        }
        val subBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(145, 0, 0, 0) }
        val framePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        val sceneFrameCounts = sceneDurationsMs.map { durMs ->
            ((durMs * fps) / 1_000.0).roundToInt().coerceAtLeast(fps * 2)
        }
        val totalFrames = sceneFrameCounts.sum().coerceAtLeast(1)
        val fadeFrames = (fps * 0.45f).toInt().coerceAtLeast(4)

        var currentBmp: Bitmap? = null
        var nextBmp: Bitmap? = null

        try {
            var globalFrame = 0
            for ((sceneIdx, scene) in scenes.withIndex()) {
                val bmp = nextBmp ?: decodeBitmapScaled(frameFiles[sceneIdx], width, height)
                    ?: createCinematicSlide(width, height, "CHRONOS APEX-V", scene, scenes.size)
                currentBmp = bmp
                nextBmp = if (sceneIdx + 1 < scenes.size) {
                    decodeBitmapScaled(frameFiles[sceneIdx + 1], width, height)
                        ?: createCinematicSlide(width, height, "CHRONOS APEX-V", scenes[sceneIdx + 1], scenes.size)
                } else {
                    null
                }

                val sceneFrames = sceneFrameCounts[sceneIdx]
                for (f in 0 until sceneFrames) {
                    val t = f.toFloat() / (sceneFrames - 1).coerceAtLeast(1)
                    val canvas = inputSurface.lockCanvas(null)
                    try {
                        canvas.drawColor(Color.BLACK)
                        drawKenBurnsFrame(canvas, bmp, width, height, scene.cameraMotion, t, framePaint, 255)
                        val upcoming = nextBmp
                        if (upcoming != null && f >= sceneFrames - fadeFrames) {
                            val alpha = (((f - (sceneFrames - fadeFrames)).toFloat() / fadeFrames) * 255f)
                                .toInt().coerceIn(0, 255)
                            drawKenBurnsFrame(canvas, upcoming, width, height, scenes[sceneIdx + 1].cameraMotion, 0f, framePaint, alpha)
                        }
                        if (scene.subtitleText.isNotBlank()) {
                            drawSubtitleBar(canvas, width, height, scene.subtitleText, subPaint, subBgPaint)
                        }
                    } finally {
                        inputSurface.unlockCanvasAndPost(canvas)
                    }
                    globalFrame++
                    drainVideoEncoder(
                        encoder = encoder,
                        muxer = muxer,
                        bufferInfo = bufferInfo,
                        fps = fps,
                        frameCounter = videoFrameCounter,
                        endOfStream = false,
                        onFormat = { fmt ->
                            if (videoTrackIndex < 0) {
                                videoTrackIndex = muxer.addTrack(fmt)
                                muxer.start()
                                muxerStarted = true
                            }
                        },
                        trackIndex = { videoTrackIndex },
                        isMuxerStarted = { muxerStarted }
                    )
                    if (globalFrame % 12 == 0) onProgress(globalFrame.toFloat() / totalFrames)
                }

                if (!bmp.isRecycled && bmp !== nextBmp) {
                    bmp.recycle()
                }
                currentBmp = null
            }

            encoder.signalEndOfInputStream()
            drainVideoEncoder(
                encoder = encoder,
                muxer = muxer,
                bufferInfo = bufferInfo,
                fps = fps,
                frameCounter = videoFrameCounter,
                endOfStream = true,
                onFormat = { fmt ->
                    if (videoTrackIndex < 0) {
                        videoTrackIndex = muxer.addTrack(fmt)
                        if (!muxerStarted) {
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                },
                trackIndex = { videoTrackIndex },
                isMuxerStarted = { muxerStarted }
            )
            return videoFrameCounter[0]
        } finally {
            currentBmp?.let { if (!it.isRecycled) it.recycle() }
            nextBmp?.let { if (!it.isRecycled) it.recycle() }
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            runCatching { inputSurface.release() }
            if (muxerStarted && videoFrameCounter[0] > 0) {
                runCatching { muxer.stop() }
            }
            runCatching { muxer.release() }
        }
    }

    private fun encodeAudioOnlyTrack(audioOutFile: File, allPcm: ByteArray): Boolean {
        val aFmt = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            ChronosAudioMixer.STANDARD_SAMPLE_RATE,
            ChronosAudioMixer.STANDARD_CHANNELS
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        val audioEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        audioEncoder.configure(aFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        audioEncoder.start()

        val muxer = MediaMuxer(audioOutFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var audioTrackIndex = -1
        var muxerStarted = false
        var samplesWritten = 0
        try {
            encodeStandardizedAudioTrack(
                audioEncoder = audioEncoder,
                muxer = muxer,
                allPcm = allPcm,
                onAudioFormat = { fmt ->
                    if (audioTrackIndex < 0) {
                        audioTrackIndex = muxer.addTrack(fmt)
                        muxer.start()
                        muxerStarted = true
                    }
                },
                audioTrackIndex = { audioTrackIndex },
                isMuxerStarted = { muxerStarted },
                onSampleWritten = { samplesWritten++ }
            )
            return muxerStarted && samplesWritten > 0
        } finally {
            runCatching { audioEncoder.stop() }
            runCatching { audioEncoder.release() }
            if (muxerStarted && samplesWritten > 0) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    private fun muxVideoAndAudioLossless(videoFile: File, audioFile: File, outputFile: File) {
        val vExtractor = MediaExtractor()
        val aExtractor = MediaExtractor()
        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        var videoSamples = 0
        val buf = java.nio.ByteBuffer.allocateDirect(512 * 1024)
        val info = MediaCodec.BufferInfo()
        try {
            vExtractor.setDataSource(videoFile.absolutePath)
            val vSrc = (0 until vExtractor.trackCount).firstOrNull {
                vExtractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/")
            } ?: error("No video track found in chapter video.")
            val vOut = muxer.addTrack(vExtractor.getTrackFormat(vSrc))

            aExtractor.setDataSource(audioFile.absolutePath)
            val aSrc = (0 until aExtractor.trackCount).firstOrNull {
                aExtractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
            }
            val aOut = if (aSrc != null) muxer.addTrack(aExtractor.getTrackFormat(aSrc)) else -1

            muxer.start()
            muxerStarted = true

            vExtractor.selectTrack(vSrc)
            while (true) {
                buf.clear()
                val size = vExtractor.readSampleData(buf, 0)
                if (size < 0) break
                info.offset = 0
                info.size = size
                info.presentationTimeUs = vExtractor.sampleTime.coerceAtLeast(0L)
                info.flags = vExtractor.sampleFlags
                muxer.writeSampleData(vOut, buf, info)
                videoSamples++
                vExtractor.advance()
            }

            if (aSrc != null && aOut >= 0) {
                aExtractor.selectTrack(aSrc)
                while (true) {
                    buf.clear()
                    val size = aExtractor.readSampleData(buf, 0)
                    if (size < 0) break
                    info.offset = 0
                    info.size = size
                    info.presentationTimeUs = aExtractor.sampleTime.coerceAtLeast(0L)
                    info.flags = aExtractor.sampleFlags
                    muxer.writeSampleData(aOut, buf, info)
                    aExtractor.advance()
                }
            }
        } finally {
            runCatching { vExtractor.release() }
            runCatching { aExtractor.release() }
            if (muxerStarted && videoSamples > 0) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    private fun drawKenBurnsFrame(
        canvas: Canvas,
        bmp: Bitmap,
        width: Int,
        height: Int,
        motion: CameraMotion,
        t: Float,
        paint: Paint,
        alpha: Int
    ) {
        val zoom = when (motion) {
            CameraMotion.ZOOM_IN_SLOW -> 1.0f + 0.14f * t
            CameraMotion.ZOOM_OUT_SLOW -> 1.14f - 0.14f * t
            else -> 1.12f
        }
        val baseScale = maxOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
        val drawW = bmp.width * baseScale * zoom
        val drawH = bmp.height * baseScale * zoom
        val extraX = (drawW - width).coerceAtLeast(0f)
        val extraY = (drawH - height).coerceAtLeast(0f)

        val offsetX = when (motion) {
            CameraMotion.PAN_LEFT_TO_RIGHT -> -extraX * t
            CameraMotion.PAN_RIGHT_TO_LEFT -> -extraX * (1f - t)
            else -> -extraX * 0.5f
        }
        val offsetY = when (motion) {
            CameraMotion.DRIFT_UP -> -extraY * (1f - t)
            else -> -extraY * 0.5f
        }

        paint.alpha = alpha
        val src = Rect(0, 0, bmp.width, bmp.height)
        val dst = RectF(offsetX, offsetY, offsetX + drawW, offsetY + drawH)
        canvas.drawBitmap(bmp, src, dst, paint)
    }

    private fun drawSubtitleBar(
        canvas: Canvas,
        width: Int,
        height: Int,
        text: String,
        textPaint: TextPaint,
        bgPaint: Paint
    ) {
        val maxW = (width * 0.84f).toInt().coerceAtLeast(100)
        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, textPaint, maxW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(2)
            .build()
        val padX = 24f
        val padY = 12f
        val top = height - layout.height - height * 0.08f
        val left = (width - maxW) / 2f
        canvas.drawRoundRect(
            RectF(left - padX, top - padY, left + maxW + padX, top + layout.height + padY),
            16f,
            16f,
            bgPaint
        )
        canvas.save()
        canvas.translate(left, top)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun drainVideoEncoder(
        encoder: MediaCodec,
        muxer: MediaMuxer,
        bufferInfo: MediaCodec.BufferInfo,
        fps: Int,
        frameCounter: IntArray,
        endOfStream: Boolean,
        onFormat: (MediaFormat) -> Unit,
        trackIndex: () -> Int,
        isMuxerStarted: () -> Boolean
    ) {
        var guard = 0
        while (guard < 400) {
            guard++
            val outIndex = encoder.dequeueOutputBuffer(bufferInfo, if (endOfStream) 10_000L else 0L)
            when {
                outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!endOfStream) return
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> onFormat(encoder.outputFormat)
                outIndex >= 0 -> {
                    val outBuf = encoder.getOutputBuffer(outIndex)
                    if (outBuf != null && bufferInfo.size > 0 && isMuxerStarted() && trackIndex() >= 0 &&
                        (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                    ) {
                        // Lock deterministic constant-frame-rate PTS so MP4 duration matches requested targetDurationMs
                        bufferInfo.presentationTimeUs = (frameCounter[0].toLong() * 1_000_000L) / fps
                        frameCounter[0]++
                        outBuf.position(bufferInfo.offset)
                        outBuf.limit(bufferInfo.offset + bufferInfo.size)
                        muxer.writeSampleData(trackIndex(), outBuf, bufferInfo)
                    }
                    encoder.releaseOutputBuffer(outIndex, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                }
            }
        }
    }

    private fun encodeStandardizedAudioTrack(
        audioEncoder: MediaCodec,
        muxer: MediaMuxer,
        allPcm: ByteArray,
        onAudioFormat: (MediaFormat) -> Unit,
        audioTrackIndex: () -> Int,
        isMuxerStarted: () -> Boolean,
        onSampleWritten: () -> Unit = {}
    ) {
        val bytesPerSec = ChronosAudioMixer.BYTES_PER_SECOND
        val bufInfo = MediaCodec.BufferInfo()
        var offset = 0
        var ptsUs = 0L
        var inputDone = false
        var outputDone = false
        val frameChunk = 4096

        var loopGuard = 0
        while (!outputDone && loopGuard < 16_000) {
            loopGuard++
            if (!inputDone) {
                val inIdx = audioEncoder.dequeueInputBuffer(5_000L)
                if (inIdx >= 0) {
                    val inBuf = audioEncoder.getInputBuffer(inIdx) ?: continue
                    inBuf.clear()
                    if (offset >= allPcm.size) {
                        audioEncoder.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        val size = min(frameChunk, min(allPcm.size - offset, inBuf.remaining()))
                        inBuf.put(allPcm, offset, size)
                        audioEncoder.queueInputBuffer(inIdx, 0, size, ptsUs, 0)
                        offset += size
                        ptsUs += (size.toLong() * 1_000_000L) / bytesPerSec.coerceAtLeast(1)
                    }
                }
            }
            val outIdx = audioEncoder.dequeueOutputBuffer(bufInfo, 5_000L)
            when {
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> onAudioFormat(audioEncoder.outputFormat)
                outIdx >= 0 -> {
                    val outBuf = audioEncoder.getOutputBuffer(outIdx)
                    if (outBuf != null && bufInfo.size > 0 && isMuxerStarted() && audioTrackIndex() >= 0 &&
                        (bufInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                    ) {
                        outBuf.position(bufInfo.offset)
                        outBuf.limit(bufInfo.offset + bufInfo.size)
                        muxer.writeSampleData(audioTrackIndex(), outBuf, bufInfo)
                        onSampleWritten()
                    }
                    audioEncoder.releaseOutputBuffer(outIdx, false)
                    if ((bufInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                }
            }
        }
    }

    private fun decodeBitmapScaled(file: File, targetW: Int, targetH: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetW && bounds.outHeight / (sample * 2) >= targetH) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        BitmapFactory.decodeFile(file.absolutePath, opts)
    }.getOrNull()

    data class Mp4ValidationResult(
        val isValid: Boolean,
        val durationMs: Long = 0L,
        val hasVideo: Boolean = false,
        val hasAudio: Boolean = false,
        val reason: String? = null
    )

    companion object {
        /** Caps unique AI keyframe generations per long video to protect Cloudflare 10k neurons/day free quota. */
        const val MAX_UNIQUE_KEYFRAMES: Int = 12
        const val MIN_VALID_MP4_BYTES: Long = 10_000L

        /**
         * Strict MP4 integrity gate verifying size > 10 KB, playable video track, and duration > 0ms
         * so corrupted/unplayable files NEVER become "Source error" cards in the UI.
         */
        fun validateMp4Integrity(file: File): Mp4ValidationResult {
            if (!file.exists()) {
                return Mp4ValidationResult(false, reason = "Output MP4 file does not exist.")
            }
            if (file.length() <= MIN_VALID_MP4_BYTES) {
                return Mp4ValidationResult(false, reason = "Output MP4 is too small (${file.length()} bytes) or corrupted.")
            }
            val retriever = MediaMetadataRetriever()
            return try {
                retriever.setDataSource(file.absolutePath)
                val hasVideo = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
                    ?.equals("yes", ignoreCase = true) == true
                val hasAudio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
                    ?.equals("yes", ignoreCase = true) == true
                val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
                when {
                    !hasVideo -> Mp4ValidationResult(false, durationMs, false, hasAudio, "Output MP4 contains no valid video track.")
                    durationMs <= 0L -> Mp4ValidationResult(false, 0L, true, hasAudio, "Output MP4 reports 0ms duration (invalid moov atom).")
                    else -> Mp4ValidationResult(true, durationMs, true, hasAudio, null)
                }
            } catch (e: Exception) {
                Mp4ValidationResult(false, reason = "MP4 metadata read failed: ${e.localizedMessage ?: e.javaClass.simpleName}")
            } finally {
                runCatching { retriever.release() }
            }
        }

        /**
         * Generates a valid RIFF/WAVE 16-bit mono PCM silent audio file matching exact scene duration
         * so AAC muxing never hangs or drifts when on-device TTS is unavailable or times out.
         */
        fun writeSilentWav(target: File, durationSec: Int, sampleRateHz: Int = 22_050): File {
            val safeSec = durationSec.coerceIn(1, 120)
            val numChannels = 1
            val bitsPerSample = 16
            val byteRate = sampleRateHz * numChannels * (bitsPerSample / 8)
            val dataSize = safeSec * byteRate
            val totalChunkSize = 36 + dataSize

            FileOutputStream(target).use { out ->
                fun writeIntLE(v: Int) {
                    out.write(v and 0xFF)
                    out.write((v shr 8) and 0xFF)
                    out.write((v shr 16) and 0xFF)
                    out.write((v shr 24) and 0xFF)
                }
                fun writeShortLE(v: Int) {
                    out.write(v and 0xFF)
                    out.write((v shr 8) and 0xFF)
                }
                out.write("RIFF".toByteArray(Charsets.US_ASCII))
                writeIntLE(totalChunkSize)
                out.write("WAVE".toByteArray(Charsets.US_ASCII))
                out.write("fmt ".toByteArray(Charsets.US_ASCII))
                writeIntLE(16)
                writeShortLE(1)
                writeShortLE(numChannels)
                writeIntLE(sampleRateHz)
                writeIntLE(byteRate)
                writeShortLE(numChannels * (bitsPerSample / 8))
                writeShortLE(bitsPerSample)
                out.write("data".toByteArray(Charsets.US_ASCII))
                writeIntLE(dataSize)
                val zeroBuf = ByteArray(8192)
                var remaining = dataSize
                while (remaining > 0) {
                    val toWrite = minOf(remaining, zeroBuf.size)
                    out.write(zeroBuf, 0, toWrite)
                    remaining -= toWrite
                }
            }
            return target
        }
    }
}
