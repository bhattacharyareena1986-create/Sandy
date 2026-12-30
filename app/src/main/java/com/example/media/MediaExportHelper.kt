package com.example.media

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

object MediaExportHelper {

    fun imagesDir(context: Context): File =
        File(context.filesDir, "generated_images").apply { if (!exists()) mkdirs() }

    fun videosDir(context: Context): File =
        File(context.filesDir, "generated_videos").apply { if (!exists()) mkdirs() }

    fun detectImageMimeAndExtension(headerBytes: ByteArray): Pair<String, String> {
        if (headerBytes.size >= 3 &&
            headerBytes[0] == 0xFF.toByte() &&
            headerBytes[1] == 0xD8.toByte() &&
            headerBytes[2] == 0xFF.toByte()
        ) {
            return "image/jpeg" to "jpg"
        }
        if (headerBytes.size >= 4 &&
            headerBytes[0] == 0x89.toByte() &&
            headerBytes[1] == 0x50.toByte() &&
            headerBytes[2] == 0x4E.toByte() &&
            headerBytes[3] == 0x47.toByte()
        ) {
            return "image/png" to "png"
        }
        if (headerBytes.size >= 12 &&
            headerBytes[0] == 'R'.code.toByte() &&
            headerBytes[1] == 'I'.code.toByte() &&
            headerBytes[2] == 'F'.code.toByte() &&
            headerBytes[3] == 'F'.code.toByte() &&
            headerBytes[8] == 'W'.code.toByte() &&
            headerBytes[9] == 'E'.code.toByte() &&
            headerBytes[10] == 'B'.code.toByte() &&
            headerBytes[11] == 'P'.code.toByte()
        ) {
            return "image/webp" to "webp"
        }
        return "image/png" to "png"
    }

    fun detectImageMimeAndExtension(file: File): Pair<String, String> {
        val header = ByteArray(12)
        val read = runCatching {
            FileInputStream(file).use { it.read(header) }
        }.getOrDefault(0)
        return if (read >= 3) {
            detectImageMimeAndExtension(header.copyOf(read))
        } else {
            when (file.extension.lowercase()) {
                "jpg", "jpeg" -> "image/jpeg" to "jpg"
                "webp" -> "image/webp" to "webp"
                else -> "image/png" to "png"
            }
        }
    }

    fun saveImageFileToGallery(context: Context, sourceFile: File, displayName: String? = null): Result<Uri> =
        runCatching {
            require(sourceFile.exists() && sourceFile.length() > 0L) { "Image file not found." }
            val (mime, ext) = detectImageMimeAndExtension(sourceFile)
            val name = displayName?.let { raw ->
                val base = raw.substringBeforeLast('.')
                "$base.$ext"
            } ?: "SuperMixed_${System.currentTimeMillis()}.$ext"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Sandy")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Could not create Gallery entry.")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(sourceFile).use { input -> input.copyTo(out) }
                } ?: error("Could not open Gallery output stream.")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                }
            } catch (t: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw t
            }
            uri
        }

    fun saveBitmapToGallery(context: Context, bitmap: Bitmap, prefix: String = "SuperMixed_Edit"): Result<Uri> =
        runCatching {
            val name = "${prefix}_${System.currentTimeMillis()}.png"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Sandy")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Could not create Gallery entry.")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                } ?: error("Could not write bitmap to Gallery.")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                }
            } catch (t: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw t
            }
            uri
        }

    fun saveBitmapToPrivateStorage(context: Context, bitmap: Bitmap, fileName: String): File {
        val outFile = File(imagesDir(context), fileName)
        FileOutputStream(outFile).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        return outFile
    }

    fun saveVideoFileToGallery(context: Context, sourceFile: File, displayName: String? = null): Result<Uri> =
        runCatching {
            require(sourceFile.exists() && sourceFile.length() > 0L) { "Video file not found." }
            val name = displayName ?: "SuperMixed_Video_${System.currentTimeMillis()}.mp4"
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Sandy")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Could not create Movies Gallery entry.")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(sourceFile).use { input -> input.copyTo(out) }
                } ?: error("Could not open Video output stream.")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    values.clear()
                    values.put(MediaStore.Video.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                }
            } catch (t: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw t
            }
            uri
        }

    fun shareFile(context: Context, file: File, mimeType: String, chooserTitle: String) {
        if (!file.exists()) return
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, chooserTitle))
    }

    fun copyUriToPrivateFile(context: Context, uri: Uri, destDir: File, prefix: String): File? =
        runCatching {
            if (!destDir.exists()) destDir.mkdirs()
            val resolver = context.contentResolver
            val mimeExt = resolver.getType(uri)
                ?.let { mime -> MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) }
                ?.trim()
                ?.lowercase()
                ?.takeIf { it.isNotBlank() }
            val displayExt = if (mimeExt == null) {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) {
                            cursor.getString(idx)?.substringAfterLast('.', "")
                                ?.trim()
                                ?.lowercase()
                                ?.takeIf { it.isNotBlank() && it.length <= 5 && it.all { ch -> ch.isLetterOrDigit() } }
                        } else null
                    } else null
                }
            } else null
            val rawExt = (mimeExt ?: displayExt ?: "jpg").let { ext ->
                if (ext == "jpeg") "jpg" else ext
            }
            val safeExt = rawExt.filter { it.isLetterOrDigit() }.ifBlank { "jpg" }
            val out = File(destDir, "${prefix}_${System.currentTimeMillis()}.$safeExt")
            resolver.openInputStream(uri)?.use { input ->
                FileOutputStream(out).use { output -> input.copyTo(output) }
            } ?: return null
            out
        }.getOrNull()
}
