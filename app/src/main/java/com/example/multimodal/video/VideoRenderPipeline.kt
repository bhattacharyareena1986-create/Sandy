package com.example.multimodal.video

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.coroutines.resume

/**
 * Coordinates hardware MediaCodec & AudioFocus exclusivity between ExoPlayer previews / Read Aloud
 * and background Media3 Transformer / MediaCodec video renders.
 *
 * Implements the permanent Android 11-16 Media3 crash guards:
 * - Single-session serialized Mutex (zero concurrent hardware encoder sessions).
 * - `experimentalSetMaxFramesInEncoder(2)` clamped to 2..4 (prevents frame-buffer OOMs).
 * - `DefaultEncoderFactory.Builder(context).setEnableFallback(true).build()` (H.264/AAC fallback).
 * - Strict multiple-of-16 dimensions (`1280x720`, `720x1280`, `1024x1024`).
 */
object VideoRenderPipeline {

    const val MAX_FRAMES_IN_ENCODER: Int = 2
    const val MIN_FRAMES_IN_ENCODER: Int = 2
    const val MAX_FRAMES_IN_ENCODER_CAP: Int = 4

    private val renderMutex = Mutex()
    private val preRenderReleaseHooks = CopyOnWriteArraySet<() -> Unit>()

    fun registerPlayerReleaseHook(hook: () -> Unit) {
        preRenderReleaseHooks.add(hook)
    }

    fun unregisterPlayerReleaseHook(hook: () -> Unit) {
        preRenderReleaseHooks.remove(hook)
    }

    /**
     * Releases any active preview/Read-Aloud ExoPlayer instances before starting a hardware encode.
     */
    fun releaseActivePlayersBeforeEncode() {
        preRenderReleaseHooks.forEach { hook ->
            runCatching { hook() }
        }
    }

    /**
     * Serializes video rendering so only ONE hardware MediaCodec/Transformer session runs at once.
     */
    suspend fun <T> withExclusiveRenderSession(block: suspend () -> T): T =
        renderMutex.withLock {
            releaseActivePlayersBeforeEncode()
            block()
        }

    /**
     * Returns strict multiple-of-16 `(width, height)` pairs safe across MediaTek/Exynos/Qualcomm encoders.
     */
    fun resolveAlignedDimensions(aspectRatio: String): Pair<Int, Int> = when (aspectRatio.trim()) {
        "9:16" -> 720 to 1280
        "1:1" -> 1024 to 1024
        "4:5" -> 864 to 1088
        "4:3" -> 1152 to 864
        else -> 1280 to 720
    }

    fun alignMultipleOf16(dimension: Int): Int {
        val clamped = dimension.coerceIn(256, 1920)
        return (((clamped + 8) / 16) * 16).coerceIn(256, 1920)
    }

    fun clampMaxFramesInEncoder(requested: Int = MAX_FRAMES_IN_ENCODER): Int =
        requested.coerceIn(MIN_FRAMES_IN_ENCODER, MAX_FRAMES_IN_ENCODER_CAP)

    /**
     * Builds a hardened Media3 [Transformer] configured for H.264/AAC output with encoder
     * fallback enabled and encoder frame-buffer capped at [MAX_FRAMES_IN_ENCODER] (2).
     */
    @OptIn(UnstableApi::class)
    fun buildHardenedTransformer(
        context: Context,
        maxFramesInEncoder: Int = MAX_FRAMES_IN_ENCODER,
        looper: Looper = Looper.getMainLooper()
    ): Transformer {
        val safeFrames = clampMaxFramesInEncoder(maxFramesInEncoder)
        val encoderFactory = DefaultEncoderFactory.Builder(context)
            .setEnableFallback(true)
            .build()
        return Transformer.Builder(context)
            .setLooper(looper)
            .setEncoderFactory(encoderFactory)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .experimentalSetMaxFramesInEncoder(safeFrames)
            .build()
    }

    /**
     * Concatenates multiple rendered chapter MP4s (for 1-10 min videos) and applies the GPU GLSL VFX
     * effect via Media3 [Transformer] + [Composition], with clean [MediaExtractor]/[MediaMuxer]
     * lossless sequential append fallback if Transformer is unavailable.
     *
     * For multi-chapter renders with VFX enabled:
     * 1) Applies [ChronosGlVfxEffect] chapter-by-chapter (each <=60s) and deletes each raw chapter
     *    immediately after success to keep disk usage minimal.
     * 2) Runs the final Media3 [Composition] stitch with `setTransmuxVideo(true)` &
     *    `setTransmuxAudio(true)` so 10-minute exports finish in seconds without timing out.
     */
    @OptIn(UnstableApi::class)
    suspend fun stitchChaptersWithMedia3(
        context: Context,
        chapterFiles: List<File>,
        outputFile: File,
        genre: ChronosGenre = ChronosGenre.AUTO,
        applyGlEffect: Boolean = true,
        expectedTotalDurationMs: Long = chapterFiles.size * 60_000L
    ): File {
        require(chapterFiles.isNotEmpty()) { "No chapter MP4 files to stitch." }
        outputFile.parentFile?.mkdirs()

        val shouldApplyVfx = applyGlEffect && genre != ChronosGenre.DOCUMENTARY
        if (chapterFiles.size == 1 && !shouldApplyVfx) {
            chapterFiles.first().copyTo(outputFile, overwrite = true)
            return outputFile
        }
        if (chapterFiles.size > 1 && !shouldApplyVfx) {
            return withContext(Dispatchers.IO) {
                appendMp4FilesSequential(chapterFiles, outputFile)
                outputFile
            }
        }

        val safeExpectedMs = expectedTotalDurationMs.coerceAtLeast(10_000L)
        val stitchTimeoutMs = maxOf(180_000L, safeExpectedMs * 3L).coerceAtMost(2_400_000L)

        // Single-chapter fast path: apply GLSL VFX directly into outputFile with dynamic timeout
        if (chapterFiles.size == 1) {
            val single = chapterFiles.first()
            val singleOk = runMedia3Transform(
                context = context,
                inputs = listOf(single),
                outputFile = outputFile,
                videoEffects = listOf(ChronosGlVfxEffect(genre)),
                transmuxVideo = false,
                transmuxAudio = true,
                timeoutMs = stitchTimeoutMs,
                tag = "single_chapter_vfx"
            )
            if (singleOk && outputFile.exists() && outputFile.length() > 0L) {
                return outputFile
            }
            if (outputFile.exists()) outputFile.delete()
            return withContext(Dispatchers.IO) {
                single.copyTo(outputFile, overwrite = true)
                outputFile
            }
        }

        // Multi-chapter path: per-chapter VFX pass first, then fast lossless transmux stitch
        val perChapterTimeoutMs = maxOf(120_000L, (safeExpectedMs / chapterFiles.size.coerceAtLeast(1)) * 4L)
            .coerceAtMost(480_000L)
        val preparedChapters = mutableListOf<File>()
        val tempVfxFiles = mutableListOf<File>()
        try {
            if (shouldApplyVfx) {
                val effect = listOf<Effect>(ChronosGlVfxEffect(genre))
                for ((idx, rawChapter) in chapterFiles.withIndex()) {
                    val vfxFile = File(rawChapter.parentFile ?: outputFile.parentFile, "chapter_${idx + 1}_vfx.mp4")
                    val vfxOk = runMedia3Transform(
                        context = context,
                        inputs = listOf(rawChapter),
                        outputFile = vfxFile,
                        videoEffects = effect,
                        transmuxVideo = false,
                        transmuxAudio = true,
                        timeoutMs = perChapterTimeoutMs,
                        tag = "chapter_${idx + 1}_vfx"
                    )
                    if (vfxOk && vfxFile.exists() && vfxFile.length() > 0L) {
                        preparedChapters.add(vfxFile)
                        tempVfxFiles.add(vfxFile)
                        runCatching { rawChapter.delete() }
                    } else {
                        android.util.Log.w(
                            "VideoRenderPipeline",
                            "VFX pass failed or timed out for chapter ${idx + 1}; keeping raw chapter for safe stitch."
                        )
                        if (vfxFile.exists()) runCatching { vfxFile.delete() }
                        preparedChapters.add(rawChapter)
                    }
                }
            } else {
                preparedChapters.addAll(chapterFiles)
            }

            // Final fast transmux stitch across all prepared chapters
            val transmuxOk = runMedia3Transform(
                context = context,
                inputs = preparedChapters,
                outputFile = outputFile,
                videoEffects = emptyList(),
                transmuxVideo = true,
                transmuxAudio = true,
                timeoutMs = stitchTimeoutMs,
                tag = "final_transmux_stitch"
            )
            if (transmuxOk && outputFile.exists() && outputFile.length() > 0L) {
                return outputFile
            }

            // Safe fallback: lossless sequential MediaExtractor + MediaMuxer append
            android.util.Log.w(
                "VideoRenderPipeline",
                "Media3 transmux stitch failed or timed out (${stitchTimeoutMs}ms); falling back to MediaMuxer sequential append."
            )
            if (outputFile.exists()) outputFile.delete()
            return withContext(Dispatchers.IO) {
                appendMp4FilesSequential(preparedChapters, outputFile)
                outputFile
            }
        } finally {
            tempVfxFiles.forEach { file ->
                if (file.absolutePath != outputFile.absolutePath) {
                    runCatching { file.delete() }
                }
            }
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun runMedia3Transform(
        context: Context,
        inputs: List<File>,
        outputFile: File,
        videoEffects: List<Effect>,
        transmuxVideo: Boolean,
        transmuxAudio: Boolean,
        timeoutMs: Long,
        tag: String,
        frameRateCap: Int? = 30
    ): Boolean {
        val result = withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<Boolean> { cont ->
                    runCatching {
                        val transformer = buildHardenedTransformer(context, MAX_FRAMES_IN_ENCODER, Looper.getMainLooper())
                        val editedItems = inputs.map { file ->
                            val itemBuilder = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(file)))
                            if (!transmuxVideo && frameRateCap != null && frameRateCap > 0) {
                                itemBuilder.setFrameRate(frameRateCap)
                            }
                            if (videoEffects.isNotEmpty()) {
                                itemBuilder.setEffects(Effects(emptyList(), videoEffects))
                            }
                            itemBuilder.build()
                        }
                        val sequence = EditedMediaItemSequence.Builder(editedItems).build()
                        val composition = Composition.Builder(sequence)
                            .setTransmuxAudio(transmuxAudio)
                            .setTransmuxVideo(transmuxVideo)
                            .build()

                        transformer.addListener(object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                if (cont.isActive) cont.resume(outputFile.exists() && outputFile.length() > 0L)
                            }

                            override fun onError(
                                composition: Composition,
                                exportResult: ExportResult,
                                exportException: ExportException
                            ) {
                                android.util.Log.w(
                                    "VideoRenderPipeline",
                                    "Media3 [$tag] export error (${exportException.errorCodeName}): ${exportException.message}",
                                    exportException
                                )
                                if (cont.isActive) cont.resume(false)
                            }
                        })
                        cont.invokeOnCancellation { runCatching { transformer.cancel() } }
                        transformer.start(composition, outputFile.absolutePath)
                    }.onFailure { err ->
                        android.util.Log.w("VideoRenderPipeline", "Media3 [$tag] launch failed: ${err.message}", err)
                        if (cont.isActive) cont.resume(false)
                    }
                }
            }
        }
        if (result == null) {
            android.util.Log.w("VideoRenderPipeline", "Media3 [$tag] timed out after ${timeoutMs}ms.")
        }
        return result == true
    }

    /**
     * Losslessly appends multiple H.264/AAC MP4 chapters with continuous monotonic PTS offsets.
     */
    fun appendMp4FilesSequential(chapterFiles: List<File>, outputFile: File) {
        outputFile.parentFile?.mkdirs()
        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        var outVideoTrack = -1
        var outAudioTrack = -1
        val buffer = ByteBuffer.allocateDirect(512 * 1024)
        val bufferInfo = MediaCodec.BufferInfo()

        var videoOffsetUs = 0L
        var audioOffsetUs = 0L

        try {
            // Pass 1: discover track formats from first valid chapter
            val firstExtractor = MediaExtractor()
            try {
                firstExtractor.setDataSource(chapterFiles.first().absolutePath)
                for (i in 0 until firstExtractor.trackCount) {
                    val fmt = firstExtractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith("video/") && outVideoTrack < 0) {
                        outVideoTrack = muxer.addTrack(fmt)
                    } else if (mime.startsWith("audio/") && outAudioTrack < 0) {
                        outAudioTrack = muxer.addTrack(fmt)
                    }
                }
            } finally {
                runCatching { firstExtractor.release() }
            }

            if (outVideoTrack < 0 && outAudioTrack < 0) {
                error("No tracks found in chapter MP4 files.")
            }
            muxer.start()
            muxerStarted = true

            for (chapter in chapterFiles) {
                val extractor = MediaExtractor()
                var maxVideoPtsChapter = 0L
                var maxAudioPtsChapter = 0L
                try {
                    extractor.setDataSource(chapter.absolutePath)
                    val srcVideo = (0 until extractor.trackCount).firstOrNull {
                        extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/")
                    }
                    val srcAudio = (0 until extractor.trackCount).firstOrNull {
                        extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
                    }

                    var chapterHadVideo = false
                    var chapterHadAudio = false
                    if (srcVideo != null && outVideoTrack >= 0) {
                        chapterHadVideo = true
                        extractor.selectTrack(srcVideo)
                        while (true) {
                            buffer.clear()
                            val sampleSize = extractor.readSampleData(buffer, 0)
                            if (sampleSize < 0) break
                            val sampleTime = extractor.sampleTime.coerceAtLeast(0L)
                            maxVideoPtsChapter = maxOf(maxVideoPtsChapter, sampleTime)
                            bufferInfo.offset = 0
                            bufferInfo.size = sampleSize
                            bufferInfo.presentationTimeUs = videoOffsetUs + sampleTime
                            bufferInfo.flags = mapExtractorFlags(extractor.sampleFlags)
                            muxer.writeSampleData(outVideoTrack, buffer, bufferInfo)
                            extractor.advance()
                        }
                        extractor.unselectTrack(srcVideo)
                    }

                    if (srcAudio != null && outAudioTrack >= 0) {
                        chapterHadAudio = true
                        extractor.selectTrack(srcAudio)
                        while (true) {
                            buffer.clear()
                            val sampleSize = extractor.readSampleData(buffer, 0)
                            if (sampleSize < 0) break
                            val sampleTime = extractor.sampleTime.coerceAtLeast(0L)
                            maxAudioPtsChapter = maxOf(maxAudioPtsChapter, sampleTime)
                            bufferInfo.offset = 0
                            bufferInfo.size = sampleSize
                            bufferInfo.presentationTimeUs = audioOffsetUs + sampleTime
                            bufferInfo.flags = mapExtractorFlags(extractor.sampleFlags)
                            muxer.writeSampleData(outAudioTrack, buffer, bufferInfo)
                            extractor.advance()
                        }
                        extractor.unselectTrack(srcAudio)
                    }

                    val (nextVideoOffsetUs, nextAudioOffsetUs) = computeNextChapterTrackOffsetsUs(
                        currentVideoOffsetUs = videoOffsetUs,
                        maxVideoPtsChapterUs = maxVideoPtsChapter,
                        currentAudioOffsetUs = audioOffsetUs,
                        maxAudioPtsChapterUs = maxAudioPtsChapter,
                        hasVideo = chapterHadVideo,
                        hasAudio = chapterHadAudio
                    )
                    videoOffsetUs = nextVideoOffsetUs
                    audioOffsetUs = nextAudioOffsetUs
                } finally {
                    runCatching { extractor.release() }
                }
            }
        } finally {
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    private fun mapExtractorFlags(sampleFlags: Int): Int {
        var flags = 0
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            (sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0
        ) {
            flags = flags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
        }
        return flags
    }

    /**
     * Advances both video and audio chapter base offsets in lockstep so multi-chapter appends
     * maintain strict monotonic timestamps with zero cumulative A/V drift across chapters.
     */
    internal fun computeNextChapterTrackOffsetsUs(
        currentVideoOffsetUs: Long,
        maxVideoPtsChapterUs: Long,
        currentAudioOffsetUs: Long,
        maxAudioPtsChapterUs: Long,
        hasVideo: Boolean = true,
        hasAudio: Boolean = true
    ): Pair<Long, Long> {
        val videoEndUs = if (hasVideo) currentVideoOffsetUs + maxVideoPtsChapterUs.coerceAtLeast(0L) + 41_666L else currentVideoOffsetUs
        val audioEndUs = if (hasAudio) currentAudioOffsetUs + maxAudioPtsChapterUs.coerceAtLeast(0L) + 21_333L else currentAudioOffsetUs
        val nextOffsetUs = maxOf(videoEndUs, audioEndUs)
        return nextOffsetUs to nextOffsetUs
    }

    /**
     * Selects the highest-quality neural/network Android [Voice] matching [targetLocale],
     * strictly avoiding compact/low-quality robotic fallback voices when better ones exist.
     */
    fun selectBestNeuralVoice(tts: TextToSpeech, targetLocale: Locale): Voice? {
        val voices = runCatching { tts.voices }.getOrNull().orEmpty()
        if (voices.isEmpty()) return null
        val targetLang = targetLocale.language.lowercase(Locale.ROOT)
        val targetCountry = targetLocale.country.uppercase(Locale.ROOT)

        val candidates = voices.filter { voice ->
            val vLang = voice.locale?.language?.lowercase(Locale.ROOT).orEmpty()
            vLang == targetLang && !(voice.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) ?: false)
        }
        if (candidates.isEmpty()) return null

        return candidates.sortedWith(
            compareByDescending<Voice> { it.quality >= Voice.QUALITY_VERY_HIGH }
                .thenByDescending { it.quality >= Voice.QUALITY_HIGH }
                .thenByDescending { it.quality }
                .thenByDescending { it.locale?.country?.uppercase(Locale.ROOT) == targetCountry }
                .thenByDescending { it.name.contains("neural", ignoreCase = true) || it.name.contains("network", ignoreCase = true) }
                .thenBy { it.name.contains("compact", ignoreCase = true) }
        ).firstOrNull()
    }

    /**
     * Requests transient/exclusive speech playback audio focus with automatic duck/pause callback.
     */
    fun requestSpeechAudioFocus(
        context: Context,
        onFocusChange: (Int) -> Unit
    ): Pair<AudioManager, AudioFocusRequest?> {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener(onFocusChange)
                .build()
            runCatching { audioManager.requestAudioFocus(req) }
            audioManager to req
        } else {
            @Suppress("DEPRECATION")
            runCatching {
                audioManager.requestAudioFocus(
                    onFocusChange,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
                )
            }
            audioManager to null
        }
    }

    fun abandonSpeechAudioFocus(
        audioManager: AudioManager?,
        request: AudioFocusRequest?,
        listener: AudioManager.OnAudioFocusChangeListener? = null
    ) {
        if (audioManager == null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && request != null) {
            runCatching { audioManager.abandonAudioFocusRequest(request) }
        } else if (listener != null) {
            @Suppress("DEPRECATION")
            runCatching { audioManager.abandonAudioFocus(listener) }
        }
    }
}
