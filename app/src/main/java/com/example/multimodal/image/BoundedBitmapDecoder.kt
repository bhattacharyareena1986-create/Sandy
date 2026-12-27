package com.example.multimodal.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.InputStream

/**
 * Shared memory-safe Bitmap decoding helper for Sandy OS image pipelines.
 * Performs an `inJustDecodeBounds = true` pass first, computes a power-of-two `inSampleSize`
 * capping the longest edge at [maxEdgePx] (default 2048px), decodes using ARGB_8888, and
 * provides deterministic recycling helpers for intermediate bitmaps on 4–6 GB devices.
 */
object BoundedBitmapDecoder {
    const val DEFAULT_MAX_EDGE_PX = 2048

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
