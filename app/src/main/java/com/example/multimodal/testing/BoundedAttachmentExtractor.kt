package com.example.multimodal.testing

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * Memory-safe streaming attachment extractor designed strictly for 4 GB RAM devices (vivo Y21 5G).
 *
 * - Never loads large `.mp4`, `.zip`, or `.apk` files into JVM heap.
 * - Uses fixed 8 KB streaming buffers via `ContentResolver.openInputStream` / `FileInputStream`.
 * - For `.zip` and `.apk`, reads entry headers and extracts ONLY bounded text/manifest/code snippets
 *   capped at `MAX_SNIPPET_BYTES_PER_ENTRY` (256 KB) and `MAX_TOTAL_PAYLOAD_CHARS` (300 KB).
 */
object BoundedAttachmentExtractor {

    const val STREAM_BUFFER_BYTES = 8 * 1024
    const val MAX_SNIPPET_BYTES_PER_ENTRY = 256 * 1024
    const val MAX_ARCHIVE_ENTRIES_SCANNED = 500
    const val MAX_ARCHIVE_CODE_SNIPPETS = 10
    const val MAX_TOTAL_PAYLOAD_CHARS = 1_500_000
    const val MAX_DIRECT_CODE_UPLOAD_BYTES = 25L * 1024L * 1024L

    private val textExtensions = setOf(
        "kt", "java", "ts", "tsx", "js", "mjs", "jsx", "xml", "json", "gradle", "kts",
        "txt", "md", "yml", "yaml", "properties", "pro", "toml", "css", "html"
    )

    private val videoExtensions = setOf("mp4", "mkv", "webm", "mov", "3gp")
    private val audioExtensions = setOf("mp3", "wav", "m4a", "aac", "ogg", "flac")
    private val imageExtensions = setOf("png", "jpg", "jpeg", "webp", "bmp")

    fun categorize(fileName: String, mimeType: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val mime = mimeType.lowercase()
        return when {
            ext == "apk" || mime == "application/vnd.android.package-archive" -> "APK"
            ext == "zip" || mime.contains("zip") -> "ARCHIVE"
            ext in videoExtensions || mime.startsWith("video/") -> "VIDEO"
            ext in audioExtensions || mime.startsWith("audio/") -> "AUDIO"
            ext in imageExtensions || mime.startsWith("image/") -> "IMAGE"
            else -> "CODE"
        }
    }

    fun formatByteSize(bytes: Long): String {
        if (bytes < 0L) return "Unknown"
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format("%.1f KB", kb)
        val mb = kb / 1024.0
        return String.format("%.2f MB", mb)
    }

    fun extractFromUri(context: Context, uri: Uri): QaAttachment? {
        val resolver = context.contentResolver
        val (displayName, queriedSize) = queryDisplayNameAndSize(resolver, uri)
        val mimeType = resolver.getType(uri) ?: inferMimeType(displayName)
        val category = categorize(displayName, mimeType)

        var measuredSize = queriedSize
        val snippet = when (category) {
            "ZIP", "ARCHIVE", "APK" -> {
                resolver.openInputStream(uri)?.use { stream ->
                    extractArchiveSummary(displayName, stream, isApk = (category == "APK"))
                } ?: "[Unable to open archive stream]"
            }
            "VIDEO", "AUDIO", "IMAGE" -> {
                if (measuredSize <= 0L) {
                    measuredSize = resolver.openInputStream(uri)?.use { measureStreamLength(it) } ?: 0L
                }
                "Binary media attachment ($category, ${formatByteSize(measuredSize)}, mime=$mimeType). Key frames / metadata extracted separately without loading raw file into RAM."
            }
            else -> {
                if (measuredSize > MAX_DIRECT_CODE_UPLOAD_BYTES) {
                    val head = resolver.openInputStream(uri)?.use { stream ->
                        readBoundedUtf8(stream, MAX_SNIPPET_BYTES_PER_ENTRY).first
                    }.orEmpty()
                    "File exceeded 25 MB direct code upload limit (${formatByteSize(measuredSize)}); safely stream-truncated first ${MAX_SNIPPET_BYTES_PER_ENTRY / 1024} KB:\n$head"
                } else {
                    resolver.openInputStream(uri)?.use { stream ->
                        val (txt, count) = readBoundedUtf8(stream, MAX_SNIPPET_BYTES_PER_ENTRY)
                        if (measuredSize <= 0L) measuredSize = count
                        if (count > MAX_DIRECT_CODE_UPLOAD_BYTES) {
                            "File exceeded 25 MB direct code upload limit (${formatByteSize(count)}); safely stream-truncated:\n$txt"
                        } else {
                            txt
                        }
                    } ?: "[Unable to open file stream]"
                }
            }
        }

        return QaAttachment(
            id = UUID.randomUUID().toString(),
            uriString = uri.toString(),
            fileName = displayName,
            mimeType = mimeType,
            sizeBytes = measuredSize.coerceAtLeast(0L),
            extractedSnippet = snippet,
            category = category
        )
    }

    fun extractFromFile(file: File): QaAttachment {
        val mime = inferMimeType(file.name)
        val category = categorize(file.name, mime)
        val snippet = when (category) {
            "ARCHIVE", "APK" -> {
                FileInputStream(file).use { stream ->
                    extractArchiveSummary(file.name, stream, isApk = (category == "APK"))
                }
            }
            "VIDEO", "AUDIO", "IMAGE" -> {
                "Binary media file ($category, ${formatByteSize(file.length())}, mime=$mime)."
            }
            else -> {
                FileInputStream(file).use { stream ->
                    readBoundedUtf8(stream, MAX_SNIPPET_BYTES_PER_ENTRY).first
                }
            }
        }
        return QaAttachment(
            id = UUID.randomUUID().toString(),
            uriString = Uri.fromFile(file).toString(),
            fileName = file.name,
            mimeType = mime,
            sizeBytes = file.length(),
            extractedSnippet = snippet,
            category = category
        )
    }

    /**
     * Streams a ZIP or APK sequentially via [ZipInputStream] using a fixed 8 KB buffer so even
     * a 200+ MB APK never spikes JVM heap. Extracts manifest/inventory metadata + up to
     * [MAX_ARCHIVE_CODE_SNIPPETS] bounded source/config snippets.
     */
    internal fun extractArchiveSummary(
        archiveName: String,
        inputStream: InputStream,
        isApk: Boolean
    ): String {
        val sb = StringBuilder()
        sb.appendLine("Archive: $archiveName (${if (isApk) "Android APK" else "ZIP Archive"})")
        val inventory = mutableListOf<String>()
        val snippets = mutableListOf<String>()
        var totalSnippetChars = 0
        var entryCount = 0

        val zis = ZipInputStream(BufferedInputStream(inputStream, STREAM_BUFFER_BYTES))
        while (entryCount < MAX_ARCHIVE_ENTRIES_SCANNED) {
            val entry: ZipEntry = runCatching { zis.nextEntry }.getOrNull() ?: break
            entryCount++
            val cleanName = sanitizeZipEntryName(entry.name)
            if (cleanName.isNotEmpty() && !entry.isDirectory) {
                val reportedSize = if (entry.size >= 0L) "${entry.size} B" else "stream"
                if (inventory.size < 120) {
                    inventory.add("- $cleanName ($reportedSize)")
                }
                val isPriorityFile = shouldExtractArchiveEntry(cleanName, isApk)
                if (isPriorityFile &&
                    snippets.size < MAX_ARCHIVE_CODE_SNIPPETS &&
                    totalSnippetChars < MAX_TOTAL_PAYLOAD_CHARS / 2
                ) {
                    val budget = minOf(MAX_SNIPPET_BYTES_PER_ENTRY, (MAX_TOTAL_PAYLOAD_CHARS / 2) - totalSnippetChars)
                    if (budget > 256) {
                        val content = if (isApk && cleanName.equals("AndroidManifest.xml", ignoreCase = true)) {
                            extractPrintableStringsFromBinaryXml(zis, budget)
                        } else {
                            readBoundedUtf8NoClose(zis, budget)
                        }
                        if (content.isNotBlank()) {
                            val block = "=== $cleanName ===\n$content"
                            snippets.add(block)
                            totalSnippetChars += block.length
                        }
                    }
                }
            }
            runCatching { zis.closeEntry() }
        }

        sb.appendLine("Scanned entries: $entryCount")
        if (inventory.isNotEmpty()) {
            sb.appendLine("Inventory (first ${inventory.size}):")
            inventory.forEach { sb.appendLine(it) }
        }
        if (snippets.isNotEmpty()) {
            sb.appendLine("Extracted Snippets:")
            snippets.forEach { sb.appendLine(it) }
        }
        return sb.toString().take(MAX_TOTAL_PAYLOAD_CHARS)
    }

    internal fun shouldExtractArchiveEntry(entryName: String, isApk: Boolean): Boolean {
        val lower = entryName.lowercase()
        if (lower == "androidmanifest.xml" || lower.endsWith("/androidmanifest.xml")) return true
        val ext = lower.substringAfterLast('.', "")
        if (ext !in textExtensions) return false
        if (isApk && lower.startsWith("kotlin/") && !lower.endsWith(".kotlin_builtins")) return false
        return true
    }

    internal fun isAssetTreeEntry(entryName: String): Boolean {
        val lower = entryName.lowercase()
        return lower.startsWith("assets/") || lower.contains("/assets/")
    }

    private fun sanitizeZipEntryName(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val clean = raw.replace('\\', '/').trimStart('/')
        if (clean.contains("..") || clean.contains('\u0000')) return ""
        return clean.take(180)
    }

    private fun readBoundedUtf8(stream: InputStream, maxBytes: Int): Pair<String, Long> {
        val buf = ByteArray(STREAM_BUFFER_BYTES)
        val out = java.io.ByteArrayOutputStream(minOf(maxBytes, 16 * 1024))
        var totalRead = 0L
        while (true) {
            val n = stream.read(buf)
            if (n <= 0) break
            totalRead += n
            val remaining = maxBytes - out.size()
            if (remaining > 0) {
                out.write(buf, 0, minOf(n, remaining))
            } else {
                // Keep counting remaining stream bytes without allocating more memory? Wait — cap drain at 64 MB for safety
                if (totalRead >= 64L * 1024L * 1024L) break
            }
        }
        val text = out.toString(Charsets.UTF_8.name())
        val suffix = if (totalRead > maxBytes) "\n...[truncated cleanly at $maxBytes bytes; total=$totalRead bytes]" else ""
        return (text + suffix) to totalRead
    }

    private fun readBoundedUtf8NoClose(stream: InputStream, maxBytes: Int): String {
        val buf = ByteArray(STREAM_BUFFER_BYTES)
        val out = java.io.ByteArrayOutputStream(minOf(maxBytes, 16 * 1024))
        var truncated = false
        while (out.size() < maxBytes) {
            val toRead = minOf(buf.size, maxBytes - out.size())
            val n = stream.read(buf, 0, toRead)
            if (n <= 0) break
            out.write(buf, 0, n)
        }
        if (stream.read(buf, 0, 1) > 0) truncated = true
        val text = out.toString(Charsets.UTF_8.name())
        return if (truncated) "$text\n...[entry snippet capped at $maxBytes bytes]" else text
    }

    private fun extractPrintableStringsFromBinaryXml(stream: InputStream, maxBytes: Int): String {
        val buf = ByteArray(STREAM_BUFFER_BYTES)
        val collected = StringBuilder()
        var consumed = 0
        val currentRun = StringBuilder()
        while (consumed < maxBytes) {
            val n = stream.read(buf, 0, minOf(buf.size, maxBytes - consumed))
            if (n <= 0) break
            consumed += n
            for (i in 0 until n) {
                val c = buf[i].toInt() and 0xFF
                if (c in 32..126) {
                    currentRun.append(c.toChar())
                } else if (c == 0) {
                    // UTF-16LE padding byte in Android binary AXML string pool
                    continue
                } else {
                    if (currentRun.length >= 4) {
                        collected.append(currentRun).append('\n')
                        if (collected.length >= 8_192) break
                    }
                    currentRun.clear()
                }
            }
            if (collected.length >= 8_192) break
        }
        if (currentRun.length >= 4 && collected.length < 8_192) {
            collected.append(currentRun)
        }
        return collected.toString().trim()
    }

    private fun measureStreamLength(stream: InputStream): Long {
        val buf = ByteArray(STREAM_BUFFER_BYTES)
        var total = 0L
        while (true) {
            val n = stream.read(buf)
            if (n <= 0) break
            total += n
            if (total >= 512L * 1024L * 1024L) break
        }
        return total
    }

    private fun queryDisplayNameAndSize(resolver: ContentResolver, uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "attachment"
        var size = -1L
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0) cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { name = it }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                }
            }
        }
        return name to size
    }

    private fun inferMimeType(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
        "mp4" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"
        "m4a" -> "audio/mp4"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "zip" -> "application/zip"
        "apk" -> "application/vnd.android.package-archive"
        "json" -> "application/json"
        "xml" -> "application/xml"
        else -> "text/plain"
    }
}
