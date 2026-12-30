package com.sandyos.studio.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.tensorflow.lite.Interpreter
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class DepthEstimationResult(
    val depthBitmap: Bitmap,
    val cachedFile: File?,
    val usedNeuralModel: Boolean,
    val depthResolutionPx: Int,
    val hardwareTier: HardwareTier
)

enum class DepthModelVariant(
    val fileName: String,
    val displayName: String,
    val approxSizeMb: Int,
    val defaultDownloadUrl: String
) {
    DEPTH_ANYTHING_V2_INT8(
        fileName = "depth_anything_v2_small_int8.tflite",
        displayName = "Depth Anything V2 Small (INT8)",
        approxSizeMb = 26,
        defaultDownloadUrl = "https://huggingface.co/qualcomm/Depth-Anything-V2/resolve/main/Depth-Anything-V2-w8a8.tflite"
    ),
    DEPTH_ANYTHING_V2_FP16(
        fileName = "depth_anything_v2_small_fp16.tflite",
        displayName = "Depth Anything V2 Small (FP16)",
        approxSizeMb = 49,
        defaultDownloadUrl = "https://huggingface.co/qualcomm/Depth-Anything-V2/resolve/main/Depth-Anything-V2-float.tflite"
    )
}

/**
 * On-device monocular depth estimator powered by LiteRT 1.4.0 (`org.tensorflow.lite.Interpreter`)
 * when an optional quantized Depth Anything V2 `.tflite` model is installed in app-private storage,
 * paired with a **zero-crash deterministic heuristic depth fallback** so 2.5D parallax always works
 * offline and immediately out of the box on 4 GB devices (`256x256`) up to flagships (`518x518`).
 */
class DepthEstimator(
    private val context: Context
) : AutoCloseable {

    private var interpreter: Interpreter? = null
    private var loadedModelPath: String? = null

    fun modelsDir(): File =
        File(context.applicationContext.filesDir, "models").apply { if (!exists()) mkdirs() }

    fun depthCacheDir(): File =
        File(context.applicationContext.filesDir, "depth_cache").apply { if (!exists()) mkdirs() }

    fun findInstalledModelFile(): File? {
        val dir = modelsDir()
        return DepthModelVariant.entries
            .map { File(dir, it.fileName) }
            .firstOrNull { it.exists() && it.length() > 1_000_000L }
    }

    fun isNeuralModelInstalled(): Boolean = findInstalledModelFile() != null

    suspend fun downloadOptionalModel(
        variant: DepthModelVariant = DepthModelVariant.DEPTH_ANYTHING_V2_INT8,
        customHttpsUrl: String? = null,
        onProgress: (Float) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val url = (customHttpsUrl ?: variant.defaultDownloadUrl).trim()
            require(url.startsWith("https://", ignoreCase = true)) {
                "Only HTTPS URLs are permitted for on-device depth model downloads."
            }
            val dest = File(modelsDir(), variant.fileName)
            val part = File(modelsDir(), "${variant.fileName}.part")
            val client = OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(90, TimeUnit.SECONDS)
                .build()
            val req = Request.Builder().url(url).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("Depth model download failed (HTTP ${resp.code}). Heuristic depth fallback remains active.")
                }
                val body = resp.body ?: error("Empty response body from model host.")
                val totalBytes = body.contentLength().coerceAtLeast(1L)
                body.byteStream().use { input ->
                    FileOutputStream(part).use { out ->
                        val buf = ByteArray(16 * 1024)
                        var copied = 0L
                        while (true) {
                            val read = input.read(buf)
                            if (read < 0) break
                            out.write(buf, 0, read)
                            copied += read
                            onProgress((copied.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                }
            }
            require(part.length() > 500_000L) {
                part.delete()
                "Downloaded model file was incomplete."
            }
            if (dest.exists()) dest.delete()
            check(part.renameTo(dest)) { "Failed to commit downloaded depth model." }
            onProgress(1f)
            dest
        }
    }

    suspend fun estimateDepth(
        sourceBitmap: Bitmap,
        cacheKeyHint: String? = null,
        forcedSizePx: Int? = null
    ): DepthEstimationResult = withContext(Dispatchers.Default) {
        val profile = DeviceCapabilityTier.detectProfile(context)
        val depthSize = (forcedSizePx ?: profile.tier.depthResolutionPx).coerceIn(128, 518)

        val cacheFile = cacheKeyHint?.let { key ->
            File(depthCacheDir(), "${sha16("${key}_$depthSize")}.png")
        }
        if (cacheFile != null && cacheFile.exists() && cacheFile.length() > 256L) {
            val cachedBmp = BitmapFactory.decodeFile(cacheFile.absolutePath)
            if (cachedBmp != null) {
                return@withContext DepthEstimationResult(
                    depthBitmap = cachedBmp,
                    cachedFile = cacheFile,
                    usedNeuralModel = isNeuralModelInstalled(),
                    depthResolutionPx = depthSize,
                    hardwareTier = profile.tier
                )
            }
        }

        val neuralBmp = runCatching { tryEstimateWithLiteRt(sourceBitmap, depthSize) }.getOrNull()
        val finalBmp = neuralBmp ?: generateHeuristicDepthBitmap(sourceBitmap, depthSize)

        if (cacheFile != null) {
            runCatching {
                FileOutputStream(cacheFile).use { out ->
                    finalBmp.compress(Bitmap.CompressFormat.PNG, 95, out)
                }
            }
        }

        DepthEstimationResult(
            depthBitmap = finalBmp,
            cachedFile = cacheFile,
            usedNeuralModel = neuralBmp != null,
            depthResolutionPx = depthSize,
            hardwareTier = profile.tier
        )
    }

    private fun tryEstimateWithLiteRt(sourceBitmap: Bitmap, defaultSize: Int): Bitmap? {
        val modelFile = findInstalledModelFile() ?: return null
        val activeInterpreter = synchronized(this) {
            if (interpreter == null || loadedModelPath != modelFile.absolutePath) {
                interpreter?.close()
                val options = Interpreter.Options().apply {
                    setNumThreads(2)
                }
                interpreter = Interpreter(modelFile, options)
                loadedModelPath = modelFile.absolutePath
            }
            interpreter
        } ?: return null

        val inTensor = activeInterpreter.getInputTensor(0)
        val inShape = inTensor.shape() // typically [1, H, W, 3]
        val modelH = inShape.getOrNull(1)?.takeIf { it in 64..1024 } ?: defaultSize
        val modelW = inShape.getOrNull(2)?.takeIf { it in 64..1024 } ?: defaultSize

        val scaled = Bitmap.createScaledBitmap(sourceBitmap, modelW, modelH, true)
        try {
            val pixels = IntArray(modelW * modelH)
            scaled.getPixels(pixels, 0, modelW, 0, 0, modelW, modelH)

            val inputBuffer = ByteBuffer.allocateDirect(4 * modelW * modelH * 3).order(ByteOrder.nativeOrder())
            // ImageNet mean/std normalization standard for Depth Anything V2
            val meanR = 0.485f
            val meanG = 0.456f
            val meanB = 0.406f
            val stdR = 0.229f
            val stdG = 0.224f
            val stdB = 0.225f
            for (p in pixels) {
                val r = ((p ushr 16) and 0xFF) / 255f
                val g = ((p ushr 8) and 0xFF) / 255f
                val b = (p and 0xFF) / 255f
                inputBuffer.putFloat((r - meanR) / stdR)
                inputBuffer.putFloat((g - meanG) / stdG)
                inputBuffer.putFloat((b - meanB) / stdB)
            }
            inputBuffer.rewind()

            val outTensor = activeInterpreter.getOutputTensor(0)
            val outShape = outTensor.shape()
            val outCount = outShape.fold(1) { acc, dim -> acc * max(dim, 1) }
            val outBuf = ByteBuffer.allocateDirect(outCount * 4).order(ByteOrder.nativeOrder())
            activeInterpreter.run(inputBuffer, outBuf)
            outBuf.rewind()

            val raw = FloatArray(outCount)
            var minVal = Float.POSITIVE_INFINITY
            var maxVal = Float.NEGATIVE_INFINITY
            for (i in 0 until outCount) {
                val v = outBuf.float
                raw[i] = v
                if (v.isFinite()) {
                    if (v < minVal) minVal = v
                    if (v > maxVal) maxVal = v
                }
            }
            val span = (maxVal - minVal).takeIf { it > 1e-5f } ?: 1f
            val depthOut = Bitmap.createBitmap(modelW, modelH, Bitmap.Config.ARGB_8888)
            val outPixels = IntArray(modelW * modelH)
            for (i in 0 until min(outPixels.size, raw.size)) {
                val norm = (((raw[i] - minVal) / span).coerceIn(0f, 1f) * 255f).toInt()
                outPixels[i] = Color.rgb(norm, norm, norm)
            }
            depthOut.setPixels(outPixels, 0, modelW, 0, 0, modelW, modelH)
            return depthOut
        } finally {
            if (scaled !== sourceBitmap && !scaled.isRecycled) scaled.recycle()
        }
    }

    /**
     * Deterministic, zero-crash procedural depth estimator combining:
     * 1) Vertical ground-to-sky depth ramp (lower pixels closer, upper sky farther)
     * 2) Sobel local edge & contrast saliency (sharp foreground contours pulled forward)
     * 3) Center-weighted radial subject prior
     */
    fun generateHeuristicDepthBitmap(sourceBitmap: Bitmap, sizePx: Int = 256): Bitmap {
        val w = sizePx.coerceIn(64, 518)
        val h = sizePx.coerceIn(64, 518)
        val scaled = if (sourceBitmap.width == w && sourceBitmap.height == h) {
            sourceBitmap
        } else {
            Bitmap.createScaledBitmap(sourceBitmap, w, h, true)
        }
        try {
            val pixels = IntArray(w * h)
            scaled.getPixels(pixels, 0, w, 0, 0, w, h)
            val luma = FloatArray(w * h)
            for (i in pixels.indices) {
                val p = pixels[i]
                val r = ((p ushr 16) and 0xFF) / 255f
                val g = ((p ushr 8) and 0xFF) / 255f
                val b = (p and 0xFF) / 255f
                luma[i] = 0.299f * r + 0.587f * g + 0.114f * b
            }

            val depthPixels = IntArray(w * h)
            val cx = w * 0.5f
            val cy = h * 0.52f
            val maxR = hypot(cx, cy).coerceAtLeast(1f)
            for (y in 0 until h) {
                val yNorm = y.toFloat() / (h - 1).coerceAtLeast(1)
                // Ground/lower-third closer (0.72), upper sky farther (0.12)
                val horizonPrior = 0.12f + 0.62f * (yNorm * yNorm * 0.65f + yNorm * 0.35f)
                for (x in 0 until w) {
                    val idx = y * w + x
                    val lLeft = luma[y * w + (x - 1).coerceAtLeast(0)]
                    val lRight = luma[y * w + (x + 1).coerceAtMost(w - 1)]
                    val lUp = luma[(y - 1).coerceAtLeast(0) * w + x]
                    val lDown = luma[(y + 1).coerceAtMost(h - 1) * w + x]
                    val edgeMag = (abs(lRight - lLeft) + abs(lDown - lUp)).coerceIn(0f, 1f)

                    val distNorm = (hypot(x - cx, y - cy) / maxR).coerceIn(0f, 1f)
                    val subjectRadial = (1f - distNorm * distNorm) * 0.34f
                    val contrastLift = edgeMag * 0.26f
                    val depth = (horizonPrior * 0.65f + subjectRadial + contrastLift).coerceIn(0.04f, 0.98f)
                    val v = (depth * 255f).toInt().coerceIn(0, 255)
                    depthPixels[idx] = Color.rgb(v, v, v)
                }
            }
            return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                setPixels(depthPixels, 0, w, 0, 0, w, h)
            }
        } finally {
            if (scaled !== sourceBitmap && !scaled.isRecycled) scaled.recycle()
        }
    }

    override fun close() {
        synchronized(this) {
            runCatching { interpreter?.close() }
            interpreter = null
            loadedModelPath = null
        }
    }

    private fun sha16(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }
}
