package com.example.multimodal.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class SubjectCutoutResult(
    val outputFile: File,
    val width: Int,
    val height: Int,
    val foregroundPixelRatio: Float,
    val usedMlKitSegmentation: Boolean
)

/**
 * On-Device ML Kit Subject Segmentation Cutout Engine (`IMG-06`).
 * Checks & installs the optional ML Kit subject-segmentation module when needed, decodes bitmaps
 * strictly through `BoundedBitmapDecoder`, and outputs a crisp transparent RGBA PNG.
 */
object SubjectCutoutProcessor {

    suspend fun extractTransparentCutout(
        context: Context,
        sourceFile: File,
        outputDir: File,
        maxEdgePx: Int = BoundedBitmapDecoder.DEFAULT_MAX_EDGE_PX
    ): Result<SubjectCutoutResult> = withContext(Dispatchers.Default) {
        runCatching {
            require(sourceFile.exists() && sourceFile.length() > 0L) {
                "Source image file not found for subject cutout."
            }
            val srcBitmap = BoundedBitmapDecoder.decodeBoundedFile(sourceFile, maxEdgePx = maxEdgePx)
                ?: throw IllegalStateException("Unable to decode image safely.")
            outputDir.mkdirs()
            val outFile = File(outputDir, "cutout_rgba_${System.currentTimeMillis()}.png")

            try {
                val options = SubjectSegmenterOptions.Builder()
                    .enableForegroundBitmap()
                    .enableForegroundConfidenceMask()
                    .build()
                val client = SubjectSegmentation.getClient(options)

                runCatching {
                    val installClient = ModuleInstall.getClient(context)
                    val avail = awaitTask(installClient.areModulesAvailable(client))
                    if (!avail.areModulesAvailable()) {
                        awaitTask(
                            installClient.installModules(
                                ModuleInstallRequest.newBuilder().addApi(client).build()
                            )
                        )
                    }
                }

                val inputImage = InputImage.fromBitmap(srcBitmap, 0)
                val segResult = awaitTask(client.process(inputImage))
                val fgBitmap = segResult.foregroundBitmap
                val maskBuffer = segResult.foregroundConfidenceMask

                val rgbaBitmap: Bitmap = when {
                    fgBitmap != null -> {
                        val copy = fgBitmap.copy(Bitmap.Config.ARGB_8888, false) ?: fgBitmap
                        if (copy !== fgBitmap) fgBitmap.recycle()
                        copy
                    }
                    maskBuffer != null -> {
                        val w = srcBitmap.width
                        val h = srcBitmap.height
                        val pixels = IntArray(w * h)
                        srcBitmap.getPixels(pixels, 0, w, 0, 0, w, h)
                        maskBuffer.rewind()
                        val total = minOf(pixels.size, maskBuffer.remaining())
                        for (i in 0 until total) {
                            val conf = maskBuffer.get().coerceIn(0f, 1f)
                            val alpha = if (conf < 0.2f) 0 else ((conf - 0.2f) / 0.8f * 255f).toInt().coerceIn(0, 255)
                            val rgb = pixels[i] and 0x00FFFFFF
                            pixels[i] = (alpha shl 24) or rgb
                        }
                        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                            setPixels(pixels, 0, w, 0, 0, w, h)
                        }
                    }
                    else -> {
                        chromaKeyBorderFallback(srcBitmap)
                    }
                }

                val ratio = computeForegroundRatio(rgbaBitmap)
                try {
                    FileOutputStream(outFile).use { fos ->
                        rgbaBitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
                    }
                } finally {
                    if (rgbaBitmap !== srcBitmap && !rgbaBitmap.isRecycled) {
                        rgbaBitmap.recycle()
                    }
                    client.close()
                }
                SubjectCutoutResult(
                    outputFile = outFile,
                    width = rgbaBitmap.width,
                    height = rgbaBitmap.height,
                    foregroundPixelRatio = ratio,
                    usedMlKitSegmentation = fgBitmap != null || maskBuffer != null
                )
            } catch (_: Throwable) {
                // Deterministic luminance/corner-border fallback if Play Services ML Kit module is unavailable offline
                val fallback = chromaKeyBorderFallback(srcBitmap)
                val ratio = computeForegroundRatio(fallback)
                try {
                    FileOutputStream(outFile).use { fos ->
                        fallback.compress(Bitmap.CompressFormat.PNG, 100, fos)
                    }
                    SubjectCutoutResult(
                        outputFile = outFile,
                        width = fallback.width,
                        height = fallback.height,
                        foregroundPixelRatio = ratio,
                        usedMlKitSegmentation = false
                    )
                } finally {
                    if (fallback !== srcBitmap && !fallback.isRecycled) {
                        fallback.recycle()
                    }
                }
            } finally {
                if (!srcBitmap.isRecycled) srcBitmap.recycle()
            }
        }
    }

    internal fun chromaKeyBorderFallback(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        val corners = listOf(
            pixels[0],
            pixels[(w - 1).coerceAtLeast(0)],
            pixels[((h - 1) * w).coerceAtLeast(0)],
            pixels[(h * w - 1).coerceAtLeast(0)]
        )
        val bgR = corners.map { Color.red(it) }.average().toInt()
        val bgG = corners.map { Color.green(it) }.average().toInt()
        val bgB = corners.map { Color.blue(it) }.average().toInt()

        for (i in pixels.indices) {
            val c = pixels[i]
            val dr = Color.red(c) - bgR
            val dg = Color.green(c) - bgG
            val db = Color.blue(c) - bgB
            val distSq = dr * dr + dg * dg + db * db
            val alpha = when {
                distSq < 900 -> 0
                distSq < 2500 -> ((distSq - 900) / 1600f * 255f).toInt().coerceIn(0, 255)
                else -> 255
            }
            pixels[i] = (alpha shl 24) or (c and 0x00FFFFFF)
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, w, 0, 0, w, h)
        }
    }

    private fun computeForegroundRatio(bmp: Bitmap): Float {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return 0f
        val stepX = (w / 48).coerceAtLeast(1)
        val stepY = (h / 48).coerceAtLeast(1)
        var fg = 0
        var total = 0
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                if (Color.alpha(bmp.getPixel(x, y)) > 32) fg++
                total++
                x += stepX
            }
            y += stepY
        }
        return if (total == 0) 0f else fg.toFloat() / total.toFloat()
    }

    private suspend fun <T> awaitTask(task: com.google.android.gms.tasks.Task<T>): T =
        suspendCancellableCoroutine { cont ->
            task.addOnSuccessListener { result ->
                if (cont.isActive) cont.resume(result)
            }.addOnFailureListener { exc ->
                if (cont.isActive) cont.resumeWithException(exc)
            }.addOnCanceledListener {
                if (cont.isActive) cont.cancel()
            }
        }
}
