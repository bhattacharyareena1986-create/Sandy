package com.example.media

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * BYOK Neural AI Video Clip client (5-10s MP4 via user-configured OpenAI-compatible/fal/Replicate endpoint).
 */
class NeuralVideoClient(
    private val context: Context,
    private val endpointProvider: () -> String?,
    private val apiKeyProvider: () -> String?,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    suspend fun generateClip(
        prompt: String,
        aspectRatio: String,
        durationSeconds: Int,
        onProgress: suspend (Int, String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val baseEndpoint = endpointProvider()?.trim()?.trimEnd('/')
                ?: error("BYOK Video Endpoint is not configured in Settings.")
            val apiKey = apiKeyProvider()?.trim()
                ?: error("BYOK Video API Key is not configured in Settings.")
            require(baseEndpoint.startsWith("https://", ignoreCase = true)) {
                "BYOK Video Endpoint must start with https://"
            }

            onProgress(15, "Submitting neural video job...")
            val safeDuration = durationSeconds.coerceIn(5, 10)
            val body = JSONObject()
                .put("prompt", prompt)
                .put("aspect_ratio", aspectRatio)
                .put("duration", safeDuration)
                .toString()
                .toRequestBody(jsonMedia)

            val submitReq = Request.Builder()
                .url(baseEndpoint)
                .header("Authorization", "Bearer $apiKey")
                .header("Content-Type", "application/json")
                .post(body)
                .build()

            var directOutFile: File? = null
            val videoUrlOrPoll = httpClient.newCall(submitReq).execute().use { resp ->
                val ctype = resp.header("Content-Type").orEmpty().lowercase()
                if (!resp.isSuccessful) {
                    val raw = resp.body?.string().orEmpty()
                    error("Video API HTTP ${resp.code}: ${raw.take(240)}")
                }
                if (ctype.startsWith("video/") || ctype.contains("octet-stream")) {
                    val outFile = File(MediaExportHelper.videosDir(context), "vid_byok_${UUID.randomUUID()}.mp4")
                    resp.body?.byteStream()?.use { input ->
                        FileOutputStream(outFile).use { output -> input.copyTo(output) }
                    } ?: error("Empty MP4 stream.")
                    if (!outFile.exists() || outFile.length() < 1024L) {
                        outFile.delete()
                        error("Downloaded video stream was invalid or too small.")
                    }
                    directOutFile = outFile
                    "" to ""
                } else {
                    val raw = resp.body?.string().orEmpty()
                    val json = JSONObject(raw)
                    val directUrl = json.optString("video_url").ifBlank {
                        json.optJSONObject("video")?.optString("url").orEmpty()
                    }
                    val pollUrl = json.optString("status_url").ifBlank {
                        val id = json.optString("id")
                        if (id.isNotBlank()) "$baseEndpoint/$id" else ""
                    }
                    directUrl to pollUrl
                }
            }
            if (directOutFile != null) return@runCatching directOutFile!!

            var finalVideoUrl = videoUrlOrPoll.first
            val pollUrl = videoUrlOrPoll.second
            var attempts = 0
            while (finalVideoUrl.isBlank() && pollUrl.isNotBlank() && attempts < 45) {
                attempts++
                onProgress((20 + attempts * 1.5).toInt().coerceAtMost(88), "Generating neural clip (${attempts * 3}s)...")
                delay(3_000L)
                val pollReq = Request.Builder()
                    .url(pollUrl)
                    .header("Authorization", "Bearer $apiKey")
                    .get()
                    .build()
                httpClient.newCall(pollReq).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        val json = JSONObject(raw)
                        val status = json.optString("status").lowercase()
                        if (status == "failed" || status == "error") {
                            error(json.optString("error").ifBlank { "Neural video job failed." })
                        }
                        finalVideoUrl = json.optString("video_url").ifBlank {
                            json.optJSONObject("video")?.optString("url").orEmpty()
                        }.ifBlank {
                            json.optJSONObject("output")?.optString("video_url").orEmpty()
                        }
                    }
                }
            }

            if (finalVideoUrl.isBlank()) error("Video API did not return a downloadable MP4 URL.")
            onProgress(92, "Downloading generated MP4...")
            val dlReq = Request.Builder().url(finalVideoUrl).get().build()
            val outFile = File(MediaExportHelper.videosDir(context), "vid_byok_${UUID.randomUUID()}.mp4")
            try {
                httpClient.newCall(dlReq).execute().use { resp ->
                    if (!resp.isSuccessful) error("MP4 download failed (HTTP ${resp.code}).")
                    resp.body?.byteStream()?.use { input ->
                        FileOutputStream(outFile).use { output -> input.copyTo(output) }
                    } ?: error("Empty MP4 response.")
                }
                if (!outFile.exists() || outFile.length() < 1024L) {
                    error("Downloaded MP4 file was empty or corrupt.")
                }
                outFile
            } catch (t: Throwable) {
                outFile.delete()
                throw t
            }
        }
    }
}
