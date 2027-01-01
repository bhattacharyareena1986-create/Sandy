package com.example.multimodal.video

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.inspector.frame.FrameExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * **VID-07: Media3 1.11.2 FrameExtractor & Last-Frame Continuity Bridge**
 *
 * Uses `androidx.media3.inspector.frame.FrameExtractor` (`media3-inspector-frame:1.11.2`)
 * for fast decoded frame scrubbing with automatic `MediaMetadataRetriever` fallback when
 * Media3 hardware GL extraction is unavailable.
 */
object MediaFrameExtractorCompat {

    @OptIn(UnstableApi::class)
    suspend fun extractFrameBitmap(
        context: Context,
        videoUri: Uri,
        timestampMs: Long
    ): Bitmap? = withContext(Dispatchers.IO) {
        val safeMs = timestampMs.coerceAtLeast(0L)
        val media3Bmp = withTimeoutOrNull(6_000L) {
            runCatching {
                val extractor = FrameExtractor.Builder(context, MediaItem.fromUri(videoUri)).build()
                try {
                    val future = extractor.getFrame(safeMs)
                    val frame = future.get(5_000L, TimeUnit.MILLISECONDS)
                    frame.bitmap
                } finally {
                    runCatching { extractor.close() }
                }
            }.getOrNull()
        }
        if (media3Bmp != null && !media3Bmp.isRecycled) return@withContext media3Bmp

        extractWithRetriever(context, videoUri, safeMs * 1_000L)
    }

    suspend fun extractLastFrameToFile(
        context: Context,
        videoFile: File,
        outputPng: File
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(videoFile.exists() && videoFile.length() > 0L) { "Source video clip not found." }
            val retriever = MediaMetadataRetriever()
            val durationMs = try {
                retriever.setDataSource(videoFile.absolutePath)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 3_000L
            } finally {
                runCatching { retriever.release() }
            }
            val targetMs = (durationMs - 120L).coerceAtLeast(0L)
            val uri = Uri.fromFile(videoFile)
            val bmp = extractFrameBitmap(context, uri, targetMs)
                ?: extractWithRetriever(context, uri, targetMs * 1_000L)
                ?: error("Could not decode final frame from ${videoFile.name}.")
            try {
                outputPng.parentFile?.mkdirs()
                FileOutputStream(outputPng).use { fos ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 95, fos)
                }
                outputPng
            } finally {
                bmp.recycle()
            }
        }
    }

    private fun extractWithRetriever(context: Context, uri: Uri, timeUs: Long): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.getFrameAtTime(timeUs.coerceAtLeast(0L), MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.frameAtTime
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }
}
