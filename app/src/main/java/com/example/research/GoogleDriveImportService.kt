package com.example.research

import com.example.audit.APIRequestInspector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class DriveFileEntry(
    val id: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long
)

data class DriveImportResult(
    val fileId: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val content: String,
    val contextPromptText: String
)

/**
 * Genuine Google Drive API v3 REST client using user-authorized OAuth Bearer access tokens
 * with read-only Drive scopes (`drive.readonly` / `drive.file`).
 * Never spoofs Google Drive using local Android document pickers.
 */
class GoogleDriveImportService(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12_000L, TimeUnit.MILLISECONDS)
        .readTimeout(15_000L, TimeUnit.MILLISECONDS)
        .build(),
    private val filesBaseUrl: String = "https://www.googleapis.com/drive/v3/"
) {
    suspend fun listRecentFiles(accessToken: String): Result<List<DriveFileEntry>> =
        withContext(Dispatchers.IO) {
            val token = accessToken.trim()
            if (token.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException("Google Drive is not authorized. Provide an OAuth access token with drive.readonly scope.")
                )
            }
            try {
                val base = filesBaseUrl.trimEnd('/')
                val url = "$base/files?pageSize=25&fields=files(id,name,mimeType,size)&orderBy=modifiedTime%20desc&q=trashed%3Dfalse"
                val req = Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $token")
                    .header("Accept", "application/json")
                    .build()

                client.newCall(req).execute().use { resp ->
                    val bodyStr = resp.body?.string()
                    if (!resp.isSuccessful || bodyStr == null) {
                        return@withContext Result.failure(
                            IllegalStateException(formatDriveHttpError(resp.code, "list Google Drive files"))
                        )
                    }
                    val root = JSONObject(bodyStr)
                    val arr = root.optJSONArray("files") ?: return@withContext Result.success(emptyList())
                    val entries = buildList {
                        for (i in 0 until arr.length()) {
                            val item = arr.optJSONObject(i) ?: continue
                            val id = item.optString("id", "").trim()
                            val name = item.optString("name", "").trim()
                            val mime = item.optString("mimeType", "application/octet-stream").trim()
                            val size = item.optString("size", "0").toLongOrNull() ?: 0L
                            if (id.isNotEmpty() && name.isNotEmpty() && mime != FOLDER_MIME) {
                                add(DriveFileEntry(id = id, name = name, mimeType = mime, sizeBytes = size))
                            }
                        }
                    }
                    Result.success(entries)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(
                    IllegalStateException(APIRequestInspector.scrubSecrets(e.localizedMessage ?: "Google Drive request failed."))
                )
            }
        }

    suspend fun importFile(accessToken: String, entry: DriveFileEntry): Result<DriveImportResult> =
        withContext(Dispatchers.IO) {
            val token = accessToken.trim()
            if (token.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException("Google Drive authorization token missing.")
                )
            }
            val safeName = sanitizeDriveFileName(entry.name)
            val ext = safeName.substringAfterLast('.', "").lowercase()
            if (ext in BLOCKED_EXTENSIONS) {
                return@withContext Result.failure(
                    IllegalArgumentException("Blocked unsafe executable/binary Drive file '$safeName'.")
                )
            }
            if (entry.sizeBytes > MAX_DRIVE_FILE_BYTES) {
                return@withContext Result.failure(
                    IllegalArgumentException("Drive file '$safeName' exceeds the 256 KB text import limit.")
                )
            }

            try {
                val base = filesBaseUrl.trimEnd('/')
                val exportMime = when (entry.mimeType) {
                    GOOGLE_DOC_MIME, GOOGLE_SLIDES_MIME -> "text/plain"
                    GOOGLE_SHEET_MIME -> "text/csv"
                    else -> null
                }
                val url = if (exportMime != null) {
                    "$base/files/${entry.id}/export?mimeType=$exportMime"
                } else {
                    "$base/files/${entry.id}?alt=media"
                }

                val req = Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $token")
                    .build()

                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        return@withContext Result.failure(
                            IllegalStateException(formatDriveHttpError(resp.code, "import '$safeName'"))
                        )
                    }
                    val bytes = resp.body?.bytes() ?: ByteArray(0)
                    if (bytes.isEmpty()) {
                        return@withContext Result.failure(IllegalStateException("Drive file '$safeName' is empty."))
                    }
                    if (bytes.size > MAX_DRIVE_FILE_BYTES) {
                        return@withContext Result.failure(
                            IllegalArgumentException("Drive file '$safeName' exceeds 256 KB import limit.")
                        )
                    }
                    if (bytes.any { it == 0.toByte() }) {
                        return@withContext Result.failure(
                            IllegalArgumentException("Drive file '$safeName' appears to be a binary or corrupted payload.")
                        )
                    }
                    val content = String(bytes, Charsets.UTF_8).take(MAX_TEXT_CHARS)
                    val contextBlock = "[GOOGLE DRIVE FILE: $safeName (${entry.mimeType})]\n```\n$content\n```"
                    Result.success(
                        DriveImportResult(
                            fileId = entry.id,
                            fileName = safeName,
                            mimeType = exportMime ?: entry.mimeType,
                            sizeBytes = bytes.size.toLong(),
                            content = content,
                            contextPromptText = contextBlock
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(
                    IllegalStateException(APIRequestInspector.scrubSecrets(e.localizedMessage ?: "Failed to import Drive file."))
                )
            }
        }

    private fun sanitizeDriveFileName(raw: String): String =
        raw.replace('\\', '_').replace('/', '_').replace("..", "_").trim().ifEmpty { "drive_file.txt" }

    private fun formatDriveHttpError(code: Int, action: String): String = when (code) {
        401 -> "Google Drive authorization expired or invalid (HTTP 401). Please reconnect with a valid OAuth token."
        403 -> "Google Drive permission denied or drive.readonly scope missing while trying to $action (HTTP 403)."
        404 -> "Selected Google Drive file was not found (HTTP 404)."
        429 -> "Google Drive API rate limit reached (HTTP 429). Retry shortly."
        else -> "Google Drive API failed to $action (HTTP $code)."
    }

    companion object {
        const val DRIVE_READONLY_SCOPE = "https://www.googleapis.com/auth/drive.readonly"
        private const val FOLDER_MIME = "application/vnd.google-apps.folder"
        private const val GOOGLE_DOC_MIME = "application/vnd.google-apps.document"
        private const val GOOGLE_SHEET_MIME = "application/vnd.google-apps.spreadsheet"
        private const val GOOGLE_SLIDES_MIME = "application/vnd.google-apps.presentation"
        const val MAX_DRIVE_FILE_BYTES = 256 * 1024
        const val MAX_TEXT_CHARS = 24_000
        private val BLOCKED_EXTENSIONS = setOf("exe", "apk", "dex", "jar", "so", "bin", "class", "dll")
    }
}
