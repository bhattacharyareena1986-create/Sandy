package com.example.multimodal.testing

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 4 GB RAM-safe QA Key-Frame Extractor.
 *
 * Extracts up to 12–16 downscaled JPEGs (`<= 720px` max side, quality 75) from a recorded MP4
 * or video attachment URI, prioritizing error timestamps, touch timestamps, and uniform intervals,
 * and calling `bitmap.recycle()` immediately inside `finally` after every single frame.
 */
object QaKeyFrameExtractor {

    const val MAX_FRAMES_DEFAULT = 14
    const val MAX_FRAME_EDGE_PX = 720
    const val JPEG_QUALITY = 75

    suspend fun extractKeyFrames(
        context: Context,
        videoPathOrUri: String,
        timelineEvents: List<QaTimelineEvent> = emptyList(),
        maxFrames: Int = MAX_FRAMES_DEFAULT
    ): List<QaKeyFrame> = withContext(Dispatchers.IO) {
        val targetCount = maxFrames.coerceIn(1, 16)
        val retriever = MediaMetadataRetriever()
        try {
            if (videoPathOrUri.startsWith("content://") || videoPathOrUri.startsWith("file://")) {
                retriever.setDataSource(context, Uri.parse(videoPathOrUri))
            } else {
                val f = File(videoPathOrUri)
                if (!f.exists() || f.length() == 0L) return@withContext emptyList()
                retriever.setDataSource(f.absolutePath)
            }

            val durationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(100L) ?: 0L
            if (durationMs <= 0L) return@withContext emptyList()

            val candidatePlan = buildSamplingSchedule(durationMs, timelineEvents, targetCount)
            val frames = mutableListOf<QaKeyFrame>()

            for ((tsMs, reason) in candidatePlan) {
                var rawBitmap: Bitmap? = null
                var scaledBitmap: Bitmap? = null
                try {
                    rawBitmap = retriever.getFrameAtTime(
                        tsMs * 1_000L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                    ) ?: retriever.getFrameAtTime(
                        tsMs * 1_000L,
                        MediaMetadataRetriever.OPTION_CLOSEST
                    ) ?: continue

                    val maxDim = max(rawBitmap.width, rawBitmap.height).coerceAtLeast(1)
                    val encodeTarget = if (maxDim > MAX_FRAME_EDGE_PX) {
                        val scale = MAX_FRAME_EDGE_PX.toFloat() / maxDim.toFloat()
                        val w = (rawBitmap.width * scale).roundToInt().coerceAtLeast(64)
                        val h = (rawBitmap.height * scale).roundToInt().coerceAtLeast(64)
                        Bitmap.createScaledBitmap(rawBitmap, w, h, true).also { scaledBitmap = it }
                    } else {
                        rawBitmap
                    }

                    val baos = ByteArrayOutputStream(24 * 1024)
                    encodeTarget.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, baos)
                    val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                    frames.add(
                        QaKeyFrame(
                            timestampMs = tsMs,
                            reason = reason,
                            mimeType = "image/jpeg",
                            dataBase64 = b64
                        )
                    )
                } catch (_: Throwable) {
                    // Skip unreadable frame without aborting session
                } finally {
                    if (scaledBitmap != null && scaledBitmap !== rawBitmap) {
                        runCatching { scaledBitmap?.recycle() }
                    }
                    if (rawBitmap != null && !rawBitmap.isRecycled) {
                        runCatching { rawBitmap.recycle() }
                    }
                }
            }
            frames
        } catch (_: Throwable) {
            emptyList()
        } finally {
            runCatching { retriever.release() }
        }
    }

    internal fun buildSamplingSchedule(
        durationMs: Long,
        events: List<QaTimelineEvent>,
        maxFrames: Int
    ): List<Pair<Long, String>> {
        val chosen = linkedMapOf<Long, String>()

        fun addNear(tsMs: Long, reason: String) {
            if (chosen.size >= maxFrames) return
            val clamped = tsMs.coerceIn(0L, durationMs)
            // Deduplicate frames closer than 650ms so error frames do not duplicate adjacent timestamps
            val duplicate = chosen.keys.any { kotlin.math.abs(it - clamped) < 650L }
            if (!duplicate) {
                chosen[clamped] = reason
            }
        }

        // Priority 1: HTTP errors, exceptions, memory pressure, thermal spikes
        events.filter {
            it.type == QaTimelineEventType.HTTP_ERROR ||
                it.type == QaTimelineEventType.EXCEPTION ||
                it.type == QaTimelineEventType.MEMORY_PRESSURE ||
                it.type == QaTimelineEventType.THERMAL_SPIKE
        }.forEach { ev ->
            addNear(ev.timestampMs, ev.type.name)
        }

        // Priority 2: User interactions (up to half remaining budget)
        val touchBudget = maxFrames / 2
        var touchAdded = 0
        for (ev in events) {
            if (chosen.size >= maxFrames || touchAdded >= touchBudget) break
            if (ev.type == QaTimelineEventType.TOUCH_TAP || ev.type == QaTimelineEventType.VIEW_CLICKED) {
                val beforeSize = chosen.size
                addNear(ev.timestampMs, ev.type.name)
                if (chosen.size > beforeSize) touchAdded++
            }
        }

        // Priority 3: Uniform interval sweep across the session
        val slots = maxFrames.coerceAtLeast(2)
        for (i in 0 until slots) {
            if (chosen.size >= maxFrames) break
            val frac = i.toDouble() / (slots - 1).toDouble()
            val ts = (durationMs * frac).toLong()
            addNear(ts, "interval_${i + 1}")
        }

        return chosen.entries
            .sortedBy { it.key }
            .map { it.key to it.value }
            .take(maxFrames)
    }
}
