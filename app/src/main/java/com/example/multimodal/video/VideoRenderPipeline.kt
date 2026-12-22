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
import androidx.media3.transformer.TransformationRequest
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
        val request = TransformationRequest.Builder()
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .build()
        return Transformer.Builder(context)
            .setLooper(looper)
            .setEncoderFactory(encoderFactory)
            .setTransformationRequest(request)
            .experimentalSetMaxFramesInEncoder(safeFrames)
            .build()
    }

    /**
     * Concatenates multiple rendered chapter MP4s (for 1-10 min videos) and applies the GPU GLSL VFX
     * effect via Media3 [Transformer] + [Composition], with clean [MediaExtractor]/[MediaMuxer]
     * lossless sequential append fallback if Transformer is unavailable.
     */
    @OptIn(UnstableApi::class)
    suspend fun stitchChaptersWithMedia3(
        context: Context,
        chapterFiles: List<File>,
        outputFile: File,
        genre: ChronosGenre = ChronosGenre.AUTO,
        applyGlEffect: Boolean = true
    ): File {
        require(chapterFiles.isNotEmpty()) { "No chapter MP4 files to stitch." }
        outputFile.parentFile?.mkdirs()
        if (chapterFiles.size == 1 && !applyGlEffect) {
            chapterFiles.first().copyTo(outputFile, overwrite = true)
            return outputFile
        }

        val transformerSucceeded = withTimeoutOrNull(180_000L) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<Boolean> { cont ->
                    runCatching {
                        val transformer = buildHardenedTransformer(context, MAX_FRAMES_IN_ENCODER, Looper.getMainLooper())
                        val videoEffects: List<Effect> = if (applyGlEffect && genre != ChronosGenre.DOCUMENTARY) {
                            listOf(ChronosGlVfxEffect(genre))
                        } else {
                            emptyList()
                        }
                        val editedItems = chapterFiles.map { file ->
                            val itemBuilder = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(file)))
                            if (videoEffects.isNotEmpty()) {
                                itemBuilder.setEffects(Effects(emptyList(), videoEffects))
                            }
                            itemBuilder.build()
                        }
                        val sequence = EditedMediaItemSequence(editedItems)
                        val composition = Composition.Builder(sequence)
                            .setTransmuxAudio(true)
                            .setTransmuxVideo(videoEffects.isEmpty())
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
                                if (cont.isActive) cont.resume(false)
                            }
                        })
                        cont.invokeOnCancellation { runCatching { transformer.cancel() } }
                        transformer.start(composition, outputFile.absolutePath)
                    }.onFailure {
                        if (cont.isActive) cont.resume(false)
                    }
                }
            }
        } ?: false

        if (transformerSucceeded && outputFile.exists() && outputFile.length() > 0L) {
            return outputFile
        }

        // Clean fallback: lossless sequential MediaExtractor + MediaMuxer stitch (zero re-encode OOM)
        if (outputFile.exists()) outputFile.delete()
        return withContext(Dispatchers.IO) {
            if (chapterFiles.size == 1) {
                chapterFiles.first().copyTo(outputFile, overwrite = true)
            } else {
                appendMp4FilesSequential(chapterFiles, outputFile)
            }
            outputFile
        }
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

                    if (srcVideo != null && outVideoTrack >= 0) {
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
                            bufferInfo.flags = extractor.sampleFlags
                            muxer.writeSampleData(outVideoTrack, buffer, bufferInfo)
                            extractor.advance()
                        }
                        extractor.unselectTrack(srcVideo)
                        videoOffsetUs += maxVideoPtsChapter + 66_667L
                    }

                    if (srcAudio != null && outAudioTrack >= 0) {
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
                            bufferInfo.flags = extractor.sampleFlags
                            muxer.writeSampleData(outAudioTrack, buffer, bufferInfo)
                            extractor.advance()
                        }
                        extractor.unselectTrack(srcAudio)
                        audioOffsetUs += maxAudioPtsChapter + 23_220L
                    }
                } finally {
                    runCatching { extractor.release() }
                }
            }
        } finally {
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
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
