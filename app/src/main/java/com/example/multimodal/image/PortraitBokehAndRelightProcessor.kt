package com.example.multimodal.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import com.sandyos.studio.core.DepthEstimator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class BokehAndRelightParams(
    val bokehRadiusPx: Int = 10,
    val focalDepthThreshold: Float = 0.45f,
    val enableRelight: Boolean = false,
    val lightXNorm: Float = 0.35f,
    val lightYNorm: Float = 0.25f,
    val lightIntensity: Float = 0.65f,
    val warmthShift: Float = 0.15f
)

data class BokehAndRelightResult(
    val outputFile: File,
    val width: Int,
    val height: Int,
    val depthBackend: String
)

/**
 * On-Device Depth-Driven Bokeh Portrait Blur + Interactive 2.5D Directional Relighting Engine (`IMG-08`).
 * Estimates depth via `DepthEstimator`, softens background pixels beyond focal threshold with variable
 * aperture blur radius, and computes 2.5D surface normals for interactive light-source relighting.
 */
object PortraitBokehAndRelightProcessor {

    suspend fun applyBokehAndRelight(
        context: Context,
        sourceFile: File,
        outputDir: File,
        params: BokehAndRelightParams
    ): Result<BokehAndRelightResult> = withContext(Dispatchers.Default) {
        runCatching {
            require(sourceFile.exists() && sourceFile.length() > 0L) { "Source image not found." }
            val src = BoundedBitmapDecoder.decodeBoundedFile(sourceFile, maxEdgePx = 1280)
                ?: throw IllegalStateException("Unable to decode image.")
            val estimator = DepthEstimator(context)
            val depthRes = try {
                estimator.estimateDepth(sourceBitmap = src, cacheKeyHint = sourceFile.name)
            } finally {
                runCatching { estimator.close() }
            }
            val depthBmp = depthRes.depthBitmap
            val dw = depthBmp.width
            val dh = depthBmp.height
            val dPixels = IntArray(dw * dh)
            depthBmp.getPixels(dPixels, 0, dw, 0, 0, dw, dh)
            if (!depthBmp.isRecycled) depthBmp.recycle()
            val depthFloats = FloatArray(dw * dh) { i ->
                Color.red(dPixels[i]).toFloat() / 255f
            }
            val backendLabel = if (depthRes.usedNeuralModel) {
                "Depth Anything V2 (${dw}px)"
            } else {
                "Heuristic 2.5D Depth (${dw}px)"
            }
            try {
                val processed = processBitmapWithDepth(src, depthFloats, dw, dh, params)
                outputDir.mkdirs()
                val outFile = File(outputDir, "bokeh_relight_${System.currentTimeMillis()}.png")
                try {
                    FileOutputStream(outFile).use { fos ->
                        processed.compress(Bitmap.CompressFormat.PNG, 100, fos)
                    }
                    BokehAndRelightResult(
                        outputFile = outFile,
                        width = processed.width,
                        height = processed.height,
                        depthBackend = backendLabel
                    )
                } finally {
                    if (processed !== src && !processed.isRecycled) processed.recycle()
                }
            } finally {
                if (!src.isRecycled) src.recycle()
            }
        }
    }

    internal fun processBitmapWithDepth(
        src: Bitmap,
        depthMap: FloatArray,
        depthW: Int,
        depthH: Int,
        params: BokehAndRelightParams
    ): Bitmap {
        val w = src.width
        val h = src.height
        val srcPixels = IntArray(w * h)
        src.getPixels(srcPixels, 0, w, 0, 0, w, h)

        val blurRadius = params.bokehRadiusPx.coerceIn(0, 20)
        val blurredPixels = if (blurRadius > 0) {
            separableBoxBlur(srcPixels, w, h, blurRadius)
        } else {
            srcPixels
        }

        val outPixels = IntArray(w * h)
        val thresh = params.focalDepthThreshold.coerceIn(0.05f, 0.95f)
        val lx = params.lightXNorm.coerceIn(0f, 1f)
        val ly = params.lightYNorm.coerceIn(0f, 1f)
        val intensity = params.lightIntensity.coerceIn(0f, 1.5f)
        val warmth = params.warmthShift.coerceIn(-0.5f, 0.5f)

        for (y in 0 until h) {
            val ny = y.toFloat() / max(1, h - 1).toFloat()
            val dy = (ny * (depthH - 1)).roundToInt().coerceIn(0, depthH - 1)
            val dyPrev = (dy - 1).coerceAtLeast(0)
            val dyNext = (dy + 1).coerceAtMost(depthH - 1)

            for (x in 0 until w) {
                val nx = x.toFloat() / max(1, w - 1).toFloat()
                val dx = (nx * (depthW - 1)).roundToInt().coerceIn(0, depthW - 1)
                val dxPrev = (dx - 1).coerceAtLeast(0)
                val dxNext = (dx + 1).coerceAtMost(depthW - 1)

                val idx = y * w + x
                val depth = depthMap.getOrElse(dy * depthW + dx) { 0.5f }.coerceIn(0f, 1f)
                // Higher depth == closer foreground in DepthEstimator; background has lower depth
                val blurBlend = if (blurRadius == 0 || depth >= thresh) {
                    0f
                } else {
                    ((thresh - depth) / thresh).coerceIn(0f, 1f)
                }

                val sharpC = srcPixels[idx]
                val blurC = blurredPixels[idx]
                var r = Color.red(sharpC) * (1f - blurBlend) + Color.red(blurC) * blurBlend
                var g = Color.green(sharpC) * (1f - blurBlend) + Color.green(blurC) * blurBlend
                var b = Color.blue(sharpC) * (1f - blurBlend) + Color.blue(blurC) * blurBlend

                if (params.enableRelight && intensity > 0.01f) {
                    val dzdx = (depthMap.getOrElse(dy * depthW + dxNext) { depth } -
                        depthMap.getOrElse(dy * depthW + dxPrev) { depth }) * 3.5f
                    val dzdy = (depthMap.getOrElse(dyNext * depthW + dx) { depth } -
                        depthMap.getOrElse(dyPrev * depthW + dx) { depth }) * 3.5f
                    val normalLen = sqrt(dzdx * dzdx + dzdy * dzdy + 1f)
                    val normX = -dzdx / normalLen
                    val normY = -dzdy / normalLen
                    val normZ = 1f / normalLen

                    val vx = lx - nx
                    val vy = ly - ny
                    val vz = 0.55f
                    val vLen = sqrt(vx * vx + vy * vy + vz * vz).coerceAtLeast(1e-4f)
                    val ndotl = max(0f, normX * (vx / vLen) + normY * (vy / vLen) + normZ * (vz / vLen))
                    val dist = sqrt(vx * vx + vy * vy)
                    val attenuation = (1f / (1f + dist * dist * 2.4f))
                    val boost = 1f + intensity * attenuation * (ndotl * 0.85f + 0.15f) - 0.18f * intensity * (1f - attenuation)

                    val warmR = 1f + warmth * 0.25f
                    val warmB = 1f - warmth * 0.25f
                    r = (r * boost * warmR).coerceIn(0f, 255f)
                    g = (g * boost).coerceIn(0f, 255f)
                    b = (b * boost * warmB).coerceIn(0f, 255f)
                }

                val alpha = Color.alpha(sharpC)
                outPixels[idx] = (alpha shl 24) or
                    (r.roundToInt().coerceIn(0, 255) shl 16) or
                    (g.roundToInt().coerceIn(0, 255) shl 8) or
                    b.roundToInt().coerceIn(0, 255)
            }
        }

        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(outPixels, 0, w, 0, 0, w, h)
        }
    }

    private fun separableBoxBlur(src: IntArray, w: Int, h: Int, radius: Int): IntArray {
        val r = radius.coerceIn(1, 18)
        val tmp = IntArray(w * h)
        val out = IntArray(w * h)
        val diam = r * 2 + 1

        // Horizontal pass
        for (y in 0 until h) {
            val rowOff = y * w
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (k in -r..r) {
                val c = src[rowOff + k.coerceIn(0, w - 1)]
                sumR += Color.red(c)
                sumG += Color.green(c)
                sumB += Color.blue(c)
            }
            for (x in 0 until w) {
                tmp[rowOff + x] = (0xFF shl 24) or
                    ((sumR / diam) shl 16) or
                    ((sumG / diam) shl 8) or
                    (sumB / diam)
                val addIdx = rowOff + (x + r + 1).coerceAtMost(w - 1)
                val remIdx = rowOff + (x - r).coerceAtLeast(0)
                val addC = src[addIdx]
                val remC = src[remIdx]
                sumR += Color.red(addC) - Color.red(remC)
                sumG += Color.green(addC) - Color.green(remC)
                sumB += Color.blue(addC) - Color.blue(remC)
            }
        }

        // Vertical pass
        for (x in 0 until w) {
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (k in -r..r) {
                val c = tmp[k.coerceIn(0, h - 1) * w + x]
                sumR += Color.red(c)
                sumG += Color.green(c)
                sumB += Color.blue(c)
            }
            for (y in 0 until h) {
                out[y * w + x] = (0xFF shl 24) or
                    ((sumR / diam) shl 16) or
                    ((sumG / diam) shl 8) or
                    (sumB / diam)
                val addC = tmp[(y + r + 1).coerceAtMost(h - 1) * w + x]
                val remC = tmp[(y - r).coerceAtLeast(0) * w + x]
                sumR += Color.red(addC) - Color.red(remC)
                sumG += Color.green(addC) - Color.green(remC)
                sumB += Color.blue(addC) - Color.blue(remC)
            }
        }
        return out
    }
}
