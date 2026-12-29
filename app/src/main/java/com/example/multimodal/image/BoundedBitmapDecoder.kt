package com.example.multimodal.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

/**
 * Shared memory-safe Bitmap decoding helper for Sandy OS image pipelines.
 * Performs an `inJustDecodeBounds = true` pass first, computes a power-of-two `inSampleSize`
 * capping the longest edge at [maxEdgePx] (default 2048px), decodes using ARGB_8888, maintains
 * a bounded 16 MB in-memory LruCache for UI thumbnails, and provides deterministic recycling helpers
 * for intermediate/reference bitmaps on 4 GB RAM devices.
 */
object BoundedBitmapDecoder {
    const val DEFAULT_MAX_EDGE_PX = 2048
    const val CACHE_MAX_BYTES = 16 * 1024 * 1024
    const val DEFAULT_REF_MAX_EDGE_PX = 1024
    const val DEFAULT_REF_JPEG_QUALITY = 82
    const val DEFAULT_REF_MAX_BYTES = 1_500_000

    private val cacheLock = Any()
    private val bitmapCache = object : LruCache<String, Bitmap>(CACHE_MAX_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return value.allocationByteCount.coerceAtLeast(1)
        }
    }

    fun getCachedBitmap(cacheKey: String): Bitmap? {
        if (cacheKey.isBlank()) return null
        return synchronized(cacheLock) {
            bitmapCache.get(cacheKey)?.takeUnless { it.isRecycled }
        }
    }

    fun putCachedBitmap(cacheKey: String, bitmap: Bitmap) {
        if (cacheKey.isBlank() || bitmap.isRecycled) return
        synchronized(cacheLock) {
            bitmapCache.put(cacheKey, bitmap)
        }
    }

    fun clearCache() {
        synchronized(cacheLock) {
            bitmapCache.evictAll()
        }
    }

    fun cacheSizeBytes(): Int = synchronized(cacheLock) { bitmapCache.size() }

    fun computeInSampleSize(
        width: Int,
        height: Int,
        maxEdgePx: Int = DEFAULT_MAX_EDGE_PX
    ): Int {
        val safeMax = maxEdgePx.coerceAtLeast(1)
        if (width <= 0 || height <= 0) return 1
        var inSampleSize = 1
        while (width / inSampleSize > safeMax || height / inSampleSize > safeMax) {
            inSampleSize *= 2
        }
        return inSampleSize
    }

    fun readBounds(file: File): BitmapFactory.Options {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        if (file.exists()) {
            BitmapFactory.decodeFile(file.absolutePath, opts)
        }
        return opts
    }

    fun readBounds(bytes: ByteArray): BitmapFactory.Options {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        if (bytes.isNotEmpty()) {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }
        return opts
    }

    fun decodeBoundedFile(
        file: File,
        maxEdgePx: Int = DEFAULT_MAX_EDGE_PX,
        config: Bitmap.Config = Bitmap.Config.ARGB_8888
    ): Bitmap? {
        if (!file.exists() || file.length() <= 0L) return null
        val bounds = readBounds(file)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxEdgePx)
            inPreferredConfig = config
        }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }

    /**
     * Decodes [file] bounded to [maxEdgePx] and caches the resulting Bitmap in the shared 16 MB LruCache.
     * Returned cached bitmaps MUST NOT be manually recycled by callers because Compose UI may reuse them.
     */
    fun decodeBoundedFileCached(
        file: File,
        maxEdgePx: Int = DEFAULT_MAX_EDGE_PX,
        config: Bitmap.Config = Bitmap.Config.ARGB_8888
    ): Bitmap? {
        if (!file.exists() || file.length() <= 0L) return null
        val key = "${file.absolutePath}:${file.lastModified()}:$maxEdgePx:${config.name}"
        getCachedBitmap(key)?.let { return it }
        val decoded = decodeBoundedFile(file, maxEdgePx, config) ?: return null
        putCachedBitmap(key, decoded)
        return decoded
    }

    fun decodeBoundedBytes(
        bytes: ByteArray,
        maxEdgePx: Int = DEFAULT_MAX_EDGE_PX,
        config: Bitmap.Config = Bitmap.Config.ARGB_8888
    ): Bitmap? {
        if (bytes.isEmpty()) return null
        val bounds = readBounds(bytes)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxEdgePx)
            inPreferredConfig = config
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    fun decodeBoundedStream(
        openStream: () -> InputStream,
        maxEdgePx: Int = DEFAULT_MAX_EDGE_PX,
        config: Bitmap.Config = Bitmap.Config.ARGB_8888
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openStream().use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxEdgePx)
            inPreferredConfig = config
        }
        return openStream().use { stream ->
            BitmapFactory.decodeStream(stream, null, opts)
        }
    }

    /**
     * Memory-safe helper for encoding an image file into a bounded JPEG Base64 payload
     * (max edge [maxEdgePx] = 1024px, JPEG quality [quality] = 82, <= [maxBytes] = 1.5 MB).
     * Decodes uncached and deterministically recycles intermediate bitmaps immediately.
     */
    fun encodeBoundedReferenceJpegBase64(
        file: File,
        maxEdgePx: Int = DEFAULT_REF_MAX_EDGE_PX,
        quality: Int = DEFAULT_REF_JPEG_QUALITY,
        maxBytes: Int = DEFAULT_REF_MAX_BYTES
    ): String? {
        val decoded = decodeBoundedFile(file, maxEdgePx = maxEdgePx, config = Bitmap.Config.ARGB_8888)
            ?: return null
        return withRecycledBitmap(decoded) { bmp ->
            val bytes = compressBitmapWithinBudget(bmp, maxEdgePx = maxEdgePx, quality = quality, maxBytes = maxBytes)
            if (bytes.isEmpty()) null else Base64.encodeToString(bytes, Base64.NO_WRAP)
        }
    }

    fun encodeBitmapToBoundedJpegBase64(
        bitmap: Bitmap,
        maxEdgePx: Int = DEFAULT_REF_MAX_EDGE_PX,
        quality: Int = DEFAULT_REF_JPEG_QUALITY,
        maxBytes: Int = DEFAULT_REF_MAX_BYTES
    ): String? {
        if (bitmap.isRecycled) return null
        val bytes = compressBitmapWithinBudget(bitmap, maxEdgePx = maxEdgePx, quality = quality, maxBytes = maxBytes)
        return if (bytes.isEmpty()) null else Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    private fun compressBitmapWithinBudget(
        bitmap: Bitmap,
        maxEdgePx: Int,
        quality: Int,
        maxBytes: Int
    ): ByteArray {
        var working: Bitmap = bitmap
        var ownsWorking = false
        val maxDim = maxOf(bitmap.width, bitmap.height)
        if (maxDim > maxEdgePx && maxDim > 0) {
            val scale = maxEdgePx.toFloat() / maxDim.toFloat()
            val targetW = (bitmap.width * scale).toInt().coerceAtLeast(1)
            val targetH = (bitmap.height * scale).toInt().coerceAtLeast(1)
            working = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
            ownsWorking = working !== bitmap
        }
        return try {
            var currentQuality = quality.coerceIn(45, 95)
            val baos = ByteArrayOutputStream()
            working.compress(Bitmap.CompressFormat.JPEG, currentQuality, baos)
            var bytes = baos.toByteArray()
            while (bytes.size > maxBytes && currentQuality > 50) {
                currentQuality = (currentQuality - 12).coerceAtLeast(50)
                baos.reset()
                working.compress(Bitmap.CompressFormat.JPEG, currentQuality, baos)
                bytes = baos.toByteArray()
            }
            bytes
        } finally {
            if (ownsWorking && !working.isRecycled) {
                working.recycle()
            }
        }
    }

    fun recycleIfIntermediate(temp: Bitmap?, result: Bitmap?) {
        if (temp != null && temp !== result && !temp.isRecycled) {
            temp.recycle()
        }
    }

    inline fun <T> withRecycledBitmap(bitmap: Bitmap, block: (Bitmap) -> T): T {
        return try {
            block(bitmap)
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }
}
