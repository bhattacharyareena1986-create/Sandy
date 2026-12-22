package com.example.media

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
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.example.di.AppContainer
import com.example.models.HostingProvider
import com.example.providers.ProviderRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.math.min

data class StoryboardScene(
    val sceneNumber: Int,
    val visualPrompt: String,
    val narration: String,
    val durationSec: Int
)

/**
 * $0.00 Free AI Storyboard-to-MP4 Engine:
 *  1) Uses configured free LLM (Cloudflare Smart Proxy / Groq / Gemini / etc.) to write timed visual scenes.
 *  2) Generates 16:9 (1280x720) or 9:16 (720x1280) scene frames via ImageGenerationRepository (FLUX).
 *  3) Synthesizes narration voiceover WAV per scene via Android TextToSpeech.synthesizeToFile().
 *  4) Renders smooth Ken Burns slow zoom/pan + crossfade + subtitle burn-in into a standard H.264/AAC MP4.
 */
class StoryboardVideoRenderer(
    private val context: Context,
    private val imageRepository: ImageGenerationRepository
) {

    fun sceneCountForDuration(durationSeconds: Int): Int = when {
        durationSeconds <= 15 -> 2
        durationSeconds <= 45 -> 4
        durationSeconds <= 90 -> 6
        durationSeconds <= 150 -> 8
        durationSeconds <= 240 -> 12
        durationSeconds <= 360 -> 16
        durationSeconds <= 480 -> 22
        else -> 26
    }

    suspend fun renderStoryboardVideo(
        prompt: String,
        aspectRatio: String,
        durationSeconds: Int,
        onStage: suspend (status: String, progress: Int, message: String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val isPortrait = aspectRatio == "9:16"
            val videoW = if (isPortrait) 720 else 1280
            val videoH = if (isPortrait) 1280 else 720
            val imgRatio = if (isPortrait) ImageAspectRatio.PORTRAIT else ImageAspectRatio.LANDSCAPE
            val sceneCount = sceneCountForDuration(durationSeconds)
            val secPerScene = (durationSeconds / sceneCount).coerceAtLeast(3)

            onStage("SCRIPTING", 8, "Writing $sceneCount-scene script...")
            val scenes = scriptScenesWithFreeLlm(prompt, sceneCount, secPerScene)

            val tempDir = File(context.cacheDir, "video_scenes/storyboard_${UUID.randomUUID()}").apply { mkdirs() }
            try {
                // Step 2: Generate visual frames via FLUX (with stylish gradient card fallback if image backend isn't configured)
                val sceneFiles = mutableListOf<File>()
                var frameFailNotice: String? = null
                for ((idx, scene) in scenes.withIndex()) {
                    val pct = 14 + (((idx + 1).toFloat() / scenes.size) * 42f).toInt()
                    onStage("GENERATING_FRAMES", pct, "Generating frame ${idx + 1}/${scenes.size}...")
                    val res = imageRepository.generateImage(
                        prompt = "${scene.visualPrompt}, clean cinematic lighting, no text watermark",
                        aspectRatio = imgRatio,
                        stylePreset = ImageStylePreset.CINEMATIC,
                        modelOption = ImageModelOption.FLUX_SCHNELL
                    )
                    if (res.isSuccess) {
                        sceneFiles.add(res.getOrThrow().file)
                    } else {
                        frameFailNotice = res.exceptionOrNull()?.localizedMessage
                        val fallbackFrame = File(tempDir, "scene_card_${idx + 1}.png")
                        createCinematicSlideBitmap(videoW, videoH, scene, idx + 1, scenes.size).let { bmp ->
                            fallbackFrame.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
                            bmp.recycle()
                        }
                        sceneFiles.add(fallbackFrame)
                    }
                }

                // Step 3: Synthesize TTS voiceover WAV per scene (on-device, $0.00, supports installed EN/BN/HI voices)
                onStage("SYNTHESIZING_AUDIO", 60, "Synthesizing voiceover narration...")
                val audioFiles = mutableListOf<File?>()
                val ttsResult = withTimeoutOrNull(60_000L) {
                    synthesizeScenesAudio(scenes, tempDir)
                }
                if (ttsResult != null) {
                    audioFiles.addAll(ttsResult)
                } else {
                    repeat(scenes.size) { audioFiles.add(null) }
                }

                // Step 4: Native H.264/AAC MP4 encoding with Ken Burns zoom/pan + crossfade + subtitle burn-in
                val note = if (frameFailNotice != null) "Rendering MP4 (styled slides)..." else "Rendering H.264 MP4..."
                onStage("RENDERING_MP4", 72, note)
                val outputFile = File(MediaExportHelper.videosDir(context), "vid_sb_${UUID.randomUUID()}.mp4")
                encodeStoryboardToMp4(
                    outputFile = outputFile,
                    width = videoW,
                    height = videoH,
                    scenes = scenes,
                    sceneImages = sceneFiles,
                    sceneAudios = audioFiles,
                    onRenderProgress = { frac ->
                        val p = 72 + (frac * 26f).toInt()
                        onStage("RENDERING_MP4", p.coerceIn(72, 98), "Encoding video (${(frac * 100).toInt()}%)...")
                    }
                )
                require(outputFile.exists() && outputFile.length() > 1_000L) { "Rendered MP4 was empty." }
                outputFile
            } finally {
                runCatching { tempDir.deleteRecursively() }
            }
        }
    }

    private suspend fun scriptScenesWithFreeLlm(
        userPrompt: String,
        sceneCount: Int,
        secPerScene: Int
    ): List<StoryboardScene> {
        val fallbackScenes = {
            val parts = userPrompt.split(Regex("[.!?\\n]+")).map { it.trim() }.filter { it.length > 6 }
            (0 until sceneCount).map { idx ->
                val narration = if (parts.isNotEmpty()) {
                    parts[idx % parts.size]
                } else {
                    "${userPrompt.take(120)} — Scene ${idx + 1}"
                }
                StoryboardScene(
                    sceneNumber = idx + 1,
                    visualPrompt = "$userPrompt, cinematic shot ${idx + 1} of $sceneCount",
                    narration = narration.take(220),
                    durationSec = secPerScene
                )
            }
        }

        val llmJson = runCatching {
            val container = AppContainer.getInstance(context)
            val configured = container.providerManager.getConfiguredProviders()
            val candidateProvider = configured.firstOrNull {
                it in setOf(
                    HostingProvider.GROQ,
                    HostingProvider.GEMINI_PLATFORM_DIRECT,
                    HostingProvider.FIREBASE_AI_LOGIC,
                    HostingProvider.CEREBRAS,
                    HostingProvider.OPENROUTER_FREE,
                    HostingProvider.MISTRAL_DIRECT
                )
            } ?: configured.firstOrNull() ?: return fallbackScenes()

            val adapter = container.providerManager.getAdapter(candidateProvider) ?: return fallbackScenes()
            val model = container.modelRegistry
                .getModelsByProvider(candidateProvider)
                .firstOrNull { it.isStrictlyZeroCost }
                ?: return fallbackScenes()

            val instruction = """
                Break the following video idea into EXACTLY $sceneCount sequential scenes for a storyboard video.
                Return ONLY a valid JSON array of objects, each with keys:
                "visual_prompt" (concise image generation prompt in English),
                "narration" (1 crisp spoken sentence, matching the user's language).
                Idea: $userPrompt
            """.trimIndent()

            val resp = adapter.generateChat(
                ProviderRequest(
                    model = model,
                    prompt = instruction,
                    systemInstruction = "Return ONLY a raw JSON array. No markdown code fences or prose."
                )
            )
            resp.text
        }.getOrNull() ?: return fallbackScenes()

        return runCatching {
            val cleaned = llmJson
                .substringAfter("[", "")
                .let { if (it.isNotEmpty()) "[$it" else llmJson }
                .substringBeforeLast("]", "")
                .let { if (it.isNotEmpty()) "$it]" else llmJson }
            val arr = JSONArray(cleaned)
            if (arr.length() == 0) return fallbackScenes()
            (0 until sceneCount).map { idx ->
                val obj = arr.optJSONObject(idx % arr.length()) ?: JSONObject()
                StoryboardScene(
                    sceneNumber = idx + 1,
                    visualPrompt = obj.optString("visual_prompt").ifBlank { "$userPrompt, scene ${idx + 1}" },
                    narration = obj.optString("narration").ifBlank { userPrompt.take(180) },
                    durationSec = secPerScene
                )
            }
        }.getOrElse { fallbackScenes() }
    }

    private suspend fun synthesizeScenesAudio(scenes: List<StoryboardScene>, tempDir: File): List<File?> {
        var ttsRef: TextToSpeech? = null
        return try {
            val initialized = withTimeoutOrNull(10_000L) {
                suspendCancellableCoroutine<Boolean> { cont ->
                    val engine = TextToSpeech(context) { status ->
                        if (cont.isActive) cont.resume(status == TextToSpeech.SUCCESS)
                    }
                    ttsRef = engine
                    cont.invokeOnCancellation { runCatching { engine.shutdown() } }
                }
            } ?: false
            if (!initialized || ttsRef == null) return scenes.map { null }
            val tts = ttsRef!!
            val defaultLocale = Locale.getDefault()
            val defAvail = runCatching { tts.isLanguageAvailable(defaultLocale) }
                .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            if (defAvail >= TextToSpeech.LANG_AVAILABLE) {
                tts.setLanguage(defaultLocale)
            } else {
                val usAvail = runCatching { tts.isLanguageAvailable(Locale.US) }
                    .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
                if (usAvail >= TextToSpeech.LANG_AVAILABLE) {
                    tts.setLanguage(Locale.US)
                } else {
                    return scenes.map { null }
                }
            }

            val outputs = mutableListOf<File?>()
            for ((idx, scene) in scenes.withIndex()) {
                val wavFile = File(tempDir, "narration_${idx + 1}.wav")
                val ok = withTimeoutOrNull(10_000L) {
                    suspendCancellableCoroutine<Boolean> { cont ->
                        val uttId = "sb_scene_${idx + 1}_${System.nanoTime()}"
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
                        val params = Bundle()
                        val res = tts.synthesizeToFile(scene.narration.take(280), params, wavFile, uttId)
                        if (res != TextToSpeech.SUCCESS && cont.isActive) cont.resume(false)
                    }
                } ?: false
                outputs.add(if (ok && wavFile.exists() && wavFile.length() > 44L) wavFile else null)
            }
            outputs
        } finally {
            runCatching { ttsRef?.stop() }
            runCatching { ttsRef?.shutdown() }
        }
    }

    private fun createCinematicSlideBitmap(
        width: Int,
        height: Int,
        scene: StoryboardScene,
        index: Int,
        total: Int
    ): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val palettes = listOf(
            intArrayOf(Color.parseColor("#1A73E8"), Color.parseColor("#0D47A1")),
            intArrayOf(Color.parseColor("#651FFF"), Color.parseColor("#311B92")),
            intArrayOf(Color.parseColor("#00897B"), Color.parseColor("#004D40")),
            intArrayOf(Color.parseColor("#D81B60"), Color.parseColor("#880E4F"))
        )
        val pair = palettes[(index - 1) % palettes.size]
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), pair[0], pair[1], Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(40, 255, 255, 255)
        }
        canvas.drawCircle(width * 0.82f, height * 0.2f, min(width, height) * 0.28f, circlePaint)
        canvas.drawCircle(width * 0.16f, height * 0.82f, min(width, height) * 0.2f, circlePaint)

        val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(215, 255, 255, 255)
            textSize = (min(width, height) * 0.045f)
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("SCENE $index / $total", width / 2f, height * 0.36f, badgePaint)

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = (min(width, height) * 0.052f)
            typeface = Typeface.DEFAULT_BOLD
        }
        val textW = (width * 0.78f).toInt().coerceAtLeast(100)
        val layout = StaticLayout.Builder.obtain(scene.narration, 0, scene.narration.length, titlePaint, textW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(4)
            .build()
        canvas.save()
        canvas.translate((width - textW) / 2f, height * 0.44f)
        layout.draw(canvas)
        canvas.restore()
        return bmp
    }

    private suspend fun encodeStoryboardToMp4(
        outputFile: File,
        width: Int,
        height: Int,
        scenes: List<StoryboardScene>,
        sceneImages: List<File>,
        sceneAudios: List<File?>,
        onRenderProgress: suspend (Float) -> Unit
    ) {
        val fps = 12
        val bitRate = if (width >= 1280) 3_000_000 else 2_200_000
        val videoFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }

        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        encoder.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val inputSurface = encoder.createInputSurface()
        encoder.start()

        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var videoTrackIndex = -1
        var muxerStarted = false
        val bufferInfo = MediaCodec.BufferInfo()

        // Optional AAC audio track if at least one scene WAV exists
        val pcmChunk = sceneAudios.firstOrNull { it != null }?.let { readPcmFromWav(it) }
        val audioEncoder: MediaCodec?
        var audioTrackIndex = -1
        if (pcmChunk != null && pcmChunk.pcm.isNotEmpty()) {
            val aEnc = runCatching {
                val aFmt = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC,
                    pcmChunk.sampleRate,
                    pcmChunk.channels
                ).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
                }
                MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also {
                    it.configure(aFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    it.start()
                }
            }.getOrNull()
            audioEncoder = aEnc
        } else {
            audioEncoder = null
        }

        val totalFrames = scenes.sumOf { (it.durationSec * fps).coerceAtLeast(fps * 2) }
        var writtenFrames = 0

        val subtitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = (min(width, height) * 0.036f)
            typeface = Typeface.DEFAULT_BOLD
        }
        val subtitleBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(155, 16, 20, 28)
        }
        val imgPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

        try {
            fun drainVideoEncoder(endOfStream: Boolean) {
                if (endOfStream) encoder.signalEndOfInputStream()
                var guard = 0
                while (guard < 2000) {
                    guard++
                    val outIdx = encoder.dequeueOutputBuffer(bufferInfo, 10_000L)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!endOfStream) break
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            videoTrackIndex = muxer.addTrack(encoder.outputFormat)
                            if (audioEncoder == null) {
                                muxer.start()
                                muxerStarted = true
                            }
                        }
                        outIdx >= 0 -> {
                            val encodedData = encoder.getOutputBuffer(outIdx)
                            if (encodedData != null && bufferInfo.size > 0 && muxerStarted) {
                                encodedData.position(bufferInfo.offset)
                                encodedData.limit(bufferInfo.offset + bufferInfo.size)
                                muxer.writeSampleData(videoTrackIndex, encodedData, bufferInfo)
                            }
                            encoder.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                        }
                    }
                }
            }

            // If audio track exists, prime audio format before writing samples
            val audioSamples = mutableListOf<Pair<ByteArray, MediaCodec.BufferInfo>>()
            if (audioEncoder != null && pcmChunk != null) {
                encodeAllSceneAudio(audioEncoder, sceneAudios, pcmChunk.sampleRate, pcmChunk.channels) { fmt ->
                    if (!muxerStarted) {
                        audioTrackIndex = muxer.addTrack(fmt)
                    }
                }.also { audioSamples.addAll(it) }
            }

            for ((sceneIdx, scene) in scenes.withIndex()) {
                val frameFile = sceneImages.getOrNull(sceneIdx) ?: continue
                val bmp = decodeScaledBitmap(frameFile, width, height)
                    ?: createCinematicSlideBitmap(width, height, scene, sceneIdx + 1, scenes.size)
                val framesInScene = (scene.durationSec * fps).coerceAtLeast(fps * 2)

                for (f in 0 until framesInScene) {
                    val t = f.toFloat() / framesInScene.coerceAtLeast(1)
                    val zoom = 1.0f + (0.08f * t) // Smooth Ken Burns slow zoom
                    val panX = (if (sceneIdx % 2 == 0) -1f else 1f) * (width * 0.025f * t)
                    val fadeAlpha = when {
                        f < 6 -> (f / 6f * 255f).toInt().coerceIn(0, 255)
                        f > framesInScene - 6 -> ((framesInScene - f) / 6f * 255f).toInt().coerceIn(0, 255)
                        else -> 255
                    }

                    val canvas = inputSurface.lockCanvas(null)
                    try {
                        canvas.drawColor(Color.BLACK)
                        val drawW = width * zoom
                        val drawH = height * zoom
                        val left = (width - drawW) / 2f + panX
                        val top = (height - drawH) / 2f
                        imgPaint.alpha = fadeAlpha
                        canvas.drawBitmap(bmp, null, RectF(left, top, left + drawW, top + drawH), imgPaint)

                        // Crisp subtitle bar at bottom
                        val maxTextW = (width * 0.86f).toInt().coerceAtLeast(100)
                        val layout = StaticLayout.Builder.obtain(
                            scene.narration,
                            0,
                            scene.narration.length,
                            subtitlePaint,
                            maxTextW
                        )
                            .setAlignment(Layout.Alignment.ALIGN_CENTER)
                            .setMaxLines(2)
                            .build()
                        val boxTop = height - layout.height - (height * 0.09f)
                        val padH = 22f
                        val padV = 12f
                        canvas.drawRoundRect(
                            RectF(
                                (width - maxTextW) / 2f - padH,
                                boxTop - padV,
                                (width + maxTextW) / 2f + padH,
                                boxTop + layout.height + padV
                            ),
                            16f,
                            16f,
                            subtitleBgPaint
                        )
                        canvas.save()
                        canvas.translate((width - maxTextW) / 2f, boxTop)
                        layout.draw(canvas)
                        canvas.restore()
                    } finally {
                        inputSurface.unlockCanvasAndPost(canvas)
                    }

                    // Ensure muxer starts once both video and optional audio tracks are registered
                    if (!muxerStarted && videoTrackIndex >= 0 && (audioEncoder == null || audioTrackIndex >= 0)) {
                        muxer.start()
                        muxerStarted = true
                    }
                    drainVideoEncoder(endOfStream = false)
                    writtenFrames++
                    if (writtenFrames % 12 == 0) {
                        onRenderProgress(writtenFrames.toFloat() / totalFrames.coerceAtLeast(1))
                    }
                }
                bmp.recycle()
            }

            if (!muxerStarted && videoTrackIndex >= 0 && (audioEncoder == null || audioTrackIndex >= 0)) {
                muxer.start()
                muxerStarted = true
            }
            drainVideoEncoder(endOfStream = true)

            if (muxerStarted && audioTrackIndex >= 0) {
                for ((data, info) in audioSamples) {
                    muxer.writeSampleData(audioTrackIndex, ByteBuffer.wrap(data), info)
                }
            }
        } finally {
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            runCatching { audioEncoder?.stop() }
            runCatching { audioEncoder?.release() }
            runCatching { inputSurface.release() }
            runCatching { if (muxerStarted) muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    private fun decodeScaledBitmap(file: File, targetW: Int, targetH: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetW && bounds.outHeight / (sample * 2) >= targetH) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val src = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null
        return try {
            val out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.RGB_565)
            val canvas = Canvas(out)
            val scale = maxOf(targetW.toFloat() / src.width, targetH.toFloat() / src.height)
            val sw = src.width * scale
            val sh = src.height * scale
            val dx = (targetW - sw) / 2f
            val dy = (targetH - sh) / 2f
            canvas.drawBitmap(src, Rect(0, 0, src.width, src.height), RectF(dx, dy, dx + sw, dy + sh), Paint(Paint.FILTER_BITMAP_FLAG))
            out
        } finally {
            if (!src.isRecycled) src.recycle()
        }
    }

    private data class WavPcm(val sampleRate: Int, val channels: Int, val pcm: ByteArray)

    private fun readPcmFromWav(file: File): WavPcm? = runCatching {
        val bytes = file.readBytes()
        if (bytes.size <= 44) return null
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val channels = bb.getShort(22).toInt().coerceIn(1, 2)
        val sampleRate = bb.getInt(24).coerceIn(8_000, 48_000)
        WavPcm(sampleRate, channels, bytes.copyOfRange(44, bytes.size))
    }.getOrNull()

    private fun encodeAllSceneAudio(
        audioEncoder: MediaCodec,
        sceneAudios: List<File?>,
        sampleRate: Int,
        channels: Int,
        onFormatReady: (MediaFormat) -> Unit
    ): List<Pair<ByteArray, MediaCodec.BufferInfo>> {
        val out = mutableListOf<Pair<ByteArray, MediaCodec.BufferInfo>>()
        val bufInfo = MediaCodec.BufferInfo()
        var ptsUs = 0L
        val bytesPerSec = sampleRate * channels * 2

        val combinedPcm = java.io.ByteArrayOutputStream()
        for (file in sceneAudios) {
            val wav = file?.let { readPcmFromWav(it) }
            if (wav != null && wav.sampleRate == sampleRate && wav.channels == channels) {
                combinedPcm.write(wav.pcm)
            }
            // Add tiny 250ms silence pad between scenes
            combinedPcm.write(ByteArray(bytesPerSec / 4))
        }
        val allBytes = combinedPcm.toByteArray()
        var offset = 0
        var inputDone = false
        var outputDone = false
        var formatEmitted = false

        var loopGuard = 0
        while (!outputDone && loopGuard < 6000) {
            loopGuard++
            if (!inputDone) {
                val inIdx = audioEncoder.dequeueInputBuffer(10_000L)
                if (inIdx >= 0) {
                    val inBuf = audioEncoder.getInputBuffer(inIdx)!!
                    inBuf.clear()
                    val remaining = allBytes.size - offset
                    if (remaining <= 0) {
                        audioEncoder.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        val chunk = min(remaining, inBuf.remaining())
                        inBuf.put(allBytes, offset, chunk)
                        audioEncoder.queueInputBuffer(inIdx, 0, chunk, ptsUs, 0)
                        offset += chunk
                        ptsUs += (chunk.toLong() * 1_000_000L) / bytesPerSec.coerceAtLeast(1)
                    }
                }
            }

            val outIdx = audioEncoder.dequeueOutputBuffer(bufInfo, 10_000L)
            when {
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (!formatEmitted) {
                        onFormatReady(audioEncoder.outputFormat)
                        formatEmitted = true
                    }
                }
                outIdx >= 0 -> {
                    val outBuf = audioEncoder.getOutputBuffer(outIdx)
                    if (outBuf != null && bufInfo.size > 0 && (bufInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        val arr = ByteArray(bufInfo.size)
                        outBuf.position(bufInfo.offset)
                        outBuf.get(arr)
                        val infoCopy = MediaCodec.BufferInfo().apply {
                            set(0, arr.size, bufInfo.presentationTimeUs, bufInfo.flags)
                        }
                        out.add(arr to infoCopy)
                    }
                    audioEncoder.releaseOutputBuffer(outIdx, false)
                    if ((bufInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                }
            }
        }
        return out
    }
}
