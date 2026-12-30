package com.sandyos.studio.core

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import kotlin.math.min

data class ImportedClipMetadata(
    val sourceUri: Uri,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val hasAudio: Boolean
)

data class ExtractedStillResult(
    val imageFile: File,
    val depthFile: File?,
    val timestampUs: Long
)

/**
 * **Path 3 — Free Cloud GPU Climax Importer & Symmetric Frame Scrubber ($0.00)**
 *
 * Bridges zero-cost Cloud GPU clips (e.g., Google Colab / HuggingFace Spaces Wan2.1, CogVideoX,
 * HunyuanVideo) symmetrically with BOTH studios:
 * 1) **Video Studio:** Re-encodes/normalizes imported MP4 clips via OpenGL ES 3.0 [ChronosEs3VfxRenderer]
 *    LUT + grain pass to exact chapter resolution & H.264/AAC specs for seamless splicing.
 * 2) **Image Studio:** Precision Frame Scrubber & Master Still Extractor via [MediaMetadataRetriever]
 *    -> [DepthEstimator] -> [ChronosEs3VfxRenderer] -> HD PNG + cached depth map / [CharacterDNA].
 */
object CloudHighlightImporter {

    fun inspectClip(context: Context, uri: Uri): ImportedClipMetadata? = runCatching {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(context, uri)
            val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val hasAudio = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
                ?.equals("yes", ignoreCase = true) == true
            ImportedClipMetadata(
                sourceUri = uri,
                durationMs = durMs.coerceAtLeast(1_000L),
                width = w.coerceAtLeast(16),
                height = h.coerceAtLeast(16),
                hasAudio = hasAudio
            )
        } finally {
            mmr.release()
        }
    }.getOrNull()

    suspend fun extractFrameThumbnail(
        context: Context,
        uri: Uri,
        timestampUs: Long
    ): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(context, uri)
                mmr.getFrameAtTime(timestampUs.coerceAtLeast(0L), MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } finally {
                mmr.release()
            }
        }.getOrNull()
    }

    suspend fun extractScrubbedMasterStill(
        context: Context,
        sourceUri: Uri,
        timestampUs: Long,
        vfxConfig: ChronosVfxConfig,
        outputImageFile: File,
        outputDepthFile: File?,
        depthEstimator: DepthEstimator = DepthEstimator(context),
        vfxRenderer: ChronosEs3VfxRenderer = ChronosEs3VfxRenderer()
    ): Result<ExtractedStillResult> = withContext(Dispatchers.IO) {
        runCatching {
            val rawFrame = extractFrameThumbnail(context, sourceUri, timestampUs)
                ?: error("Could not decode frame at ${timestampUs / 1_000L}ms from selected video.")
            val depthRes = try {
                depthEstimator.estimateDepth(rawFrame, cacheKeyHint = "${sourceUri}_${timestampUs}")
            } catch (_: Throwable) {
                null
            }
            val graded = try {
                vfxRenderer.renderStillBitmap(
                    colorBitmap = rawFrame,
                    depthBitmap = depthRes?.depthBitmap,
                    vfxConfig = vfxConfig,
                    cameraState = CameraUniformState(),
                    timeSec = (timestampUs / 1_000_000f),
                    subtitleText = null,
                    outWidth = rawFrame.width,
                    outHeight = rawFrame.height
                )
            } finally {
                rawFrame.recycle()
            }
            try {
                outputImageFile.parentFile?.mkdirs()
                FileOutputStream(outputImageFile).use { out ->
                    graded.compress(Bitmap.CompressFormat.PNG, 96, out)
                }
                if (outputDepthFile != null && depthRes != null) {
                    outputDepthFile.parentFile?.mkdirs()
                    FileOutputStream(outputDepthFile).use { out ->
                        depthRes.depthBitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
                    }
                }
                ExtractedStillResult(
                    imageFile = outputImageFile,
                    depthFile = if (depthRes != null) outputDepthFile else null,
                    timestampUs = timestampUs
                )
            } finally {
                graded.recycle()
                depthRes?.depthBitmap?.recycle()
            }
        }
    }

    /**
     * Normalizes a user-imported Cloud GPU highlight clip to exact multiple-of-16 dimensions, target FPS,
     * and matches the project's [ChronosVfxConfig] LUT + film grain via [ChronosEs3VfxRenderer] so it
     * splices seamlessly into [ChapteredVideoPipeline].
     */
    suspend fun normalizeHighlightClipToChapter(
        context: Context,
        sourceUri: Uri,
        outputMp4: File,
        targetWidth: Int,
        targetHeight: Int,
        targetFps: Int,
        maxDurationSec: Int,
        vfxConfig: ChronosVfxConfig,
        subtitleText: String?,
        vfxRenderer: ChronosEs3VfxRenderer = ChronosEs3VfxRenderer(),
        onProgress: (Float) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val meta = inspectClip(context, sourceUri)
                ?: error("Unable to inspect selected MP4 highlight clip.")
            val clipDurationMs = min(meta.durationMs, maxDurationSec.coerceIn(1, 600) * 1_000L)
            val totalFrames = ((clipDurationMs / 1_000.0) * targetFps).toInt().coerceAtLeast(1)

            val safeW = ((targetWidth + 8) / 16 * 16).coerceIn(256, 1920)
            val safeH = ((targetHeight + 8) / 16 * 16).coerceIn(256, 1920)
            val videoOnlyTmp = File(outputMp4.parentFile ?: context.cacheDir, "${outputMp4.nameWithoutExtension}_v.mp4")

            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, safeW, safeH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, if (safeW >= 1920) 6_000_000 else 3_200_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, targetFps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }

            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            val muxer = MediaMuxer(videoOnlyTmp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var muxerStarted = false
            var videoTrackIndex = -1
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(context, sourceUri)
                encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val inputSurface = encoder.createInputSurface()
                check(vfxRenderer.attachCodecWindowSurface(inputSurface, safeW, safeH)) {
                    "Failed to bind OpenGL ES 3.0 window surface to MediaCodec encoder."
                }
                encoder.start()

                val bufferInfo = MediaCodec.BufferInfo()
                for (frameIdx in 0 until totalFrames) {
                    val ptsUs = (frameIdx.toLong() * 1_000_000L) / targetFps
                    val sourceFrame = mmr.getFrameAtTime(ptsUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: continue
                    try {
                        vfxRenderer.renderFrameToAttachedSurface(
                            colorBitmap = sourceFrame,
                            depthBitmap = null,
                            vfxConfig = vfxConfig,
                            cameraState = CameraUniformState(zoom = 1.0f),
                            timeSec = ptsUs / 1_000_000f,
                            presentationTimeNs = ptsUs * 1_000L,
                            subtitleText = subtitleText
                        )
                    } finally {
                        sourceFrame.recycle()
                    }
                    val drained = drainEncoder(encoder, bufferInfo, muxer, videoTrackIndex, muxerStarted, endOfStream = false)
                    videoTrackIndex = drained.first
                    muxerStarted = drained.second
                    onProgress((frameIdx + 1).toFloat() / totalFrames.toFloat())
                }
                encoder.signalEndOfInputStream()
                val finalState = drainEncoder(encoder, bufferInfo, muxer, videoTrackIndex, muxerStarted, endOfStream = true)
                muxerStarted = finalState.second
            } finally {
                runCatching { mmr.release() }
                runCatching { vfxRenderer.release() }
                runCatching { encoder.stop() }
                runCatching { encoder.release() }
                if (muxerStarted) runCatching { muxer.stop() }
                runCatching { muxer.release() }
            }

            if (meta.hasAudio) {
                muxSourceAudioWithNormalizedVideo(context, sourceUri, videoOnlyTmp, outputMp4, clipDurationMs * 1_000L)
                runCatching { videoOnlyTmp.delete() }
            } else {
                videoOnlyTmp.copyTo(outputMp4, overwrite = true)
                runCatching { videoOnlyTmp.delete() }
            }
            outputMp4
        }
    }

    private fun muxSourceAudioWithNormalizedVideo(
        context: Context,
        sourceAudioUri: Uri,
        videoOnlyFile: File,
        outputMp4: File,
        maxPtsUs: Long
    ) {
        val vExtractor = MediaExtractor()
        val aExtractor = MediaExtractor()
        val muxer = MediaMuxer(outputMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        try {
            vExtractor.setDataSource(videoOnlyFile.absolutePath)
            val vTrackSrc = (0 until vExtractor.trackCount).firstOrNull {
                vExtractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/")
            } ?: error("Missing normalized video track")
            val outVTrack = muxer.addTrack(vExtractor.getTrackFormat(vTrackSrc))

            aExtractor.setDataSource(context, sourceAudioUri, null)
            val aTrackSrc = (0 until aExtractor.trackCount).firstOrNull {
                aExtractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/mp4a")
            }
            val outATrack = aTrackSrc?.let { muxer.addTrack(aExtractor.getTrackFormat(it)) } ?: -1

            muxer.start()
            muxerStarted = true

            val buf = ByteBuffer.allocateDirect(512 * 1024)
            val info = MediaCodec.BufferInfo()
            vExtractor.selectTrack(vTrackSrc)
            while (true) {
                buf.clear()
                val size = vExtractor.readSampleData(buf, 0)
                if (size < 0) break
                info.set(0, size, vExtractor.sampleTime.coerceAtLeast(0L), mapExtractorFlags(vExtractor.sampleFlags))
                muxer.writeSampleData(outVTrack, buf, info)
                vExtractor.advance()
            }
            if (aTrackSrc != null && outATrack >= 0) {
                aExtractor.selectTrack(aTrackSrc)
                while (true) {
                    buf.clear()
                    val size = aExtractor.readSampleData(buf, 0)
                    if (size < 0) break
                    val pts = aExtractor.sampleTime.coerceAtLeast(0L)
                    if (pts > maxPtsUs) break
                    info.set(0, size, pts, mapExtractorFlags(aExtractor.sampleFlags))
                    muxer.writeSampleData(outATrack, buf, info)
                    aExtractor.advance()
                }
            }
        } finally {
            runCatching { vExtractor.release() }
            runCatching { aExtractor.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    private fun mapExtractorFlags(sampleFlags: Int): Int {
        var flags = 0
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
        }
        return flags
    }

    private fun drainEncoder(
        encoder: MediaCodec,
        bufferInfo: MediaCodec.BufferInfo,
        muxer: MediaMuxer,
        initialTrackIdx: Int,
        initialMuxerStarted: Boolean,
        endOfStream: Boolean
    ): Pair<Int, Boolean> {
        var trackIdx = initialTrackIdx
        var muxerStarted = initialMuxerStarted
        while (true) {
            val outIdx = encoder.dequeueOutputBuffer(bufferInfo, if (endOfStream) 10_000L else 0L)
            if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream) break
            } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (!muxerStarted) {
                    trackIdx = muxer.addTrack(encoder.outputFormat)
                    muxer.start()
                    muxerStarted = true
                }
            } else if (outIdx >= 0) {
                val encodedData = encoder.getOutputBuffer(outIdx)
                if (encodedData != null && bufferInfo.size > 0 &&
                    (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && muxerStarted
                ) {
                    encodedData.position(bufferInfo.offset)
                    encodedData.limit(bufferInfo.offset + bufferInfo.size)
                    muxer.writeSampleData(trackIdx, encodedData, bufferInfo)
                }
                encoder.releaseOutputBuffer(outIdx, false)
                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
            }
        }
        return trackIdx to muxerStarted
    }
}
