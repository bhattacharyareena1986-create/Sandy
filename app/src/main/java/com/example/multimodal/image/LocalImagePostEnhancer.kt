package com.example.multimodal.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

data class StudioPolishOutcome(
    val file: File,
    val applied: Boolean
)

/**
 * Bounded on-device "Studio Polish" post-processor for LUMINA APEX-X.
 *
 * Uses Skia hardware/native Canvas ColorMatrix transforms (no per-pixel getPixel loops)
 * bounded to 2048px via [BoundedBitmapDecoder] with immediate bitmap recycling so
 * 4 GB RAM devices (vivo Y21 5G) never suffer OOM spikes.
 */
object LocalImagePostEnhancer {
    const val DEFAULT_CONTRAST = 1.06f
    const val DEFAULT_BRIGHTNESS_OFFSET = -5.5f
    const val DEFAULT_SATURATION = 1.08f

    fun shouldDefaultPolish(rawModelId: String, userOverride: Boolean?): Boolean {
        if (userOverride != null) return userOverride
        val norm = rawModelId.trim().lowercase()
        if (norm.contains("flux-2-dev")) return false
        return norm.contains("flux-1-schnell") || norm.contains("pollinations")
    }

    suspend fun polishIfEnabled(
        sourceFile: File,
        enabled: Boolean,
        outputFormat: String = "png"
    ): StudioPolishOutcome = withContext(Dispatchers.Default) {
        if (!enabled || !sourceFile.exists() || sourceFile.length() <= 0L) {
            return@withContext StudioPolishOutcome(sourceFile, applied = false)
        }
        val normFmt = outputFormat.trim().lowercase()
        if (normFmt == "svg" || sourceFile.extension.equals("svg", ignoreCase = true)) {
            return@withContext StudioPolishOutcome(sourceFile, applied = false)
        }

        val src = BoundedBitmapDecoder.decodeBoundedFile(
            file = sourceFile,
            maxEdgePx = BoundedBitmapDecoder.DEFAULT_MAX_EDGE_PX,
            config = Bitmap.Config.ARGB_8888
        ) ?: return@withContext StudioPolishOutcome(sourceFile, applied = false)

        var outBmp: Bitmap? = null
        try {
            outBmp = Bitmap.createBitmap(src.width.coerceAtLeast(1), src.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            val canvas = Canvas(outBmp)

            val satMatrix = ColorMatrix().apply { setSaturation(DEFAULT_SATURATION) }
            val contrastMatrix = ColorMatrix(
                floatArrayOf(
                    DEFAULT_CONTRAST, 0f, 0f, 0f, DEFAULT_BRIGHTNESS_OFFSET,
                    0f, DEFAULT_CONTRAST, 0f, 0f, DEFAULT_BRIGHTNESS_OFFSET,
                    0f, 0f, DEFAULT_CONTRAST, 0f, DEFAULT_BRIGHTNESS_OFFSET,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            satMatrix.postConcat(contrastMatrix)

            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(satMatrix)
            }
            canvas.drawBitmap(src, 0f, 0f, paint)

            val ext = when (sourceFile.extension.lowercase()) {
                "jpg", "jpeg" -> "jpg"
                "webp" -> "webp"
                else -> "png"
            }
            val compressFormat = when (ext) {
                "jpg" -> Bitmap.CompressFormat.JPEG
                "webp" -> if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
                else -> Bitmap.CompressFormat.PNG
            }
            val quality = if (ext == "png") 100 else 95
            val polishedFile = File(sourceFile.parentFile, "lumina_polish_${UUID.randomUUID()}.$ext")
            FileOutputStream(polishedFile).use { fos ->
                if (!outBmp.compress(compressFormat, quality, fos)) {
                    error("Bitmap compress failed during Studio Polish")
                }
            }
            if (polishedFile.exists() && polishedFile.length() > 0L) {
                if (polishedFile.absolutePath != sourceFile.absolutePath) {
                    runCatching { sourceFile.delete() }
                }
                StudioPolishOutcome(polishedFile, applied = true)
            } else {
                StudioPolishOutcome(sourceFile, applied = false)
            }
        } catch (_: Throwable) {
            StudioPolishOutcome(sourceFile, applied = false)
        } finally {
            BoundedBitmapDecoder.recycleIfIntermediate(src, null)
            BoundedBitmapDecoder.recycleIfIntermediate(outBmp, null)
        }
    }
}
