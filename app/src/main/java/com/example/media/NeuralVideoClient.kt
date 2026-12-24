package com.example.media

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit

sealed class OmniVideoPayload {
    data class RemoteUri(val uri: String, val mimeType: String = "video/mp4") : OmniVideoPayload()
    data class InlineBase64(val data: String, val mimeType: String = "video/mp4") : OmniVideoPayload()
}

data class OmniVideoResult(
    val file: File,
    val interactionId: String
)

/**
 * Neural AI Video Clip client supporting:
 *  - Native Google `gemini-omni-1.2-flash` Interactions API (`/v1beta/interactions`, `background: true`,
 *    multimodal image input up to 6 frames, optional `previous_interaction_id` for Extend/Edit up to 30s,
 *    and parsing both `uri` and inline base64 `data` from `steps[type="model_output"].content[type="video"]`).
 *  - Generic BYOK Neural Video Clip endpoints (Replicate / fal.ai / Runway / Kling / custom OpenAI-compatible).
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
            val safeDuration = durationSeconds.coerceIn(5, 15)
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
            directOutFile?.let { return@runCatching it }

            var finalVideoUrl = videoUrlOrPoll.first
            val pollUrl = videoUrlOrPoll.second
            var attempts = 0
            while (finalVideoUrl.isBlank() && pollUrl.isBlank().not() && attempts < 45) {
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

    /**
     * Native Google `gemini-omni-1.2-flash` Interactions API integration (`POST /v1beta/interactions`
     * with `background: true`, poll `GET /v1beta/interactions/{id}`, decode either `uri` or inline
     * base64 `data` from `steps[type="model_output"].content[type="video"]`).
     */
    suspend fun generateGeminiOmniClip(
        prompt: String,
        aspectRatio: String,
        durationSeconds: Int,
        geminiApiKey: String,
        resolution: String = "720p",
        referenceImagePaths: List<String> = emptyList(),
        previousInteractionId: String? = null,
        onProgress: suspend (Int, String) -> Unit
    ): Result<OmniVideoResult> = withContext(Dispatchers.IO) {
        runCatching {
            val apiKey = geminiApiKey.trim()
            require(apiKey.isNotEmpty()) { "Paid Gemini API key is required for Gemini Omni 1.2 Flash." }

            val requestBody = buildOmniInteractionRequest(
                prompt = prompt,
                aspectRatio = aspectRatio,
                durationSeconds = durationSeconds,
                resolution = resolution,
                referenceImagePaths = referenceImagePaths,
                previousInteractionId = previousInteractionId
            )

            var highestPct = 15
            suspend fun reportProgress(pct: Int, msg: String) {
                highestPct = maxOf(highestPct, pct.coerceIn(15, 95))
                onProgress(highestPct, msg)
            }

            reportProgress(16, "Submitting Gemini Omni 1.2 Flash job...")
            val submitReq = Request.Builder()
                .url("$GEMINI_V1BETA_BASE/interactions")
                .header("x-goog-api-key", apiKey)
                .header("Content-Type", "application/json")
                .post(requestBody.toString().toRequestBody(jsonMedia))
                .build()

            val initialJson = httpClient.newCall(submitReq).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("Gemini Omni HTTP ${resp.code}: ${raw.take(260)}")
                }
                JSONObject(raw)
            }

            val interactionId = initialJson.optString("id").ifBlank {
                initialJson.optString("name").substringAfterLast('/')
            }.trim()
            var videoPayload = extractOmniVideoPayload(initialJson)

            if (videoPayload == null) {
                if (interactionId.isBlank()) {
                    error("Gemini Omni did not return an interaction id or video output.")
                }
                val pollUrl = "$GEMINI_V1BETA_BASE/interactions/$interactionId"
                var attempts = 0
                while (videoPayload == null && attempts < 45) {
                    attempts++
                    val pct = (18 + attempts * 1.5).toInt().coerceAtMost(85)
                    reportProgress(pct, "Generating Gemini Omni 1.2 Flash (${attempts * 4}s)...")
                    delay(4_000L)
                    val pollReq = Request.Builder()
                        .url(pollUrl)
                        .header("x-goog-api-key", apiKey)
                        .get()
                        .build()
                    httpClient.newCall(pollReq).execute().use { resp ->
                        val raw = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) {
                            error("Gemini Omni poll HTTP ${resp.code}: ${raw.take(200)}")
                        }
                        val json = JSONObject(raw)
                        val status = json.optString("status").lowercase()
                        when (status) {
                            "failed", "error", "cancelled" -> {
                                val errMsg = json.optJSONObject("error")?.optString("message")
                                    ?.takeIf { it.isNotBlank() }
                                    ?: json.optString("error").takeIf { it.isNotBlank() }
                                    ?: "Gemini Omni interaction ended with status '$status'."
                                error(errMsg)
                            }
                            "completed", "succeeded" -> {
                                videoPayload = extractOmniVideoPayload(json)
                                    ?: error("Gemini Omni completed without a video output payload.")
                            }
                            else -> {
                                videoPayload = extractOmniVideoPayload(json)
                            }
                        }
                    }
                }
            }

            val resolvedPayload = videoPayload ?: error("Gemini Omni 1.2 Flash polling timed out.")
            reportProgress(91, "Finalizing Gemini Omni MP4...")
            val outFile = File(MediaExportHelper.videosDir(context), "vid_omni_${UUID.randomUUID()}.mp4")
            try {
                when (resolvedPayload) {
                    is OmniVideoPayload.InlineBase64 -> {
                        val decoded = Base64.decode(resolvedPayload.data, Base64.DEFAULT)
                        if (decoded.isEmpty()) error("Gemini Omni inline base64 video data was empty.")
                        FileOutputStream(outFile).use { it.write(decoded) }
                    }
                    is OmniVideoPayload.RemoteUri -> {
                        val dlReq = Request.Builder()
                            .url(resolvedPayload.uri)
                            .header("x-goog-api-key", apiKey)
                            .get()
                            .build()
                        httpClient.newCall(dlReq).execute().use { resp ->
                            if (!resp.isSuccessful) error("Gemini Omni MP4 download HTTP ${resp.code}")
                            resp.body?.byteStream()?.use { input ->
                                FileOutputStream(outFile).use { output -> input.copyTo(output) }
                            } ?: error("Empty Gemini Omni MP4 stream.")
                        }
                    }
                }
                val valid = com.example.multimodal.video.StoryboardMp4Renderer.validateMp4Integrity(outFile)
                if (!valid.isValid) {
                    error(valid.reason ?: "Downloaded Gemini Omni MP4 failed integrity check.")
                }
                OmniVideoResult(file = outFile, interactionId = interactionId)
            } catch (t: Throwable) {
                outFile.delete()
                throw t
            }
        }
    }

    companion object {
        const val GEMINI_V1BETA_BASE = "https://generativelanguage.googleapis.com/v1beta"
        const val OMNI_VIDEO_MODEL = "gemini-omni-1.2-flash"
        const val BILLING_FALLBACK_BADGE =
            "Neural Omni requires Paid Gemini API — rendering with 24fps Chronos Super-Mixed Cinema Engine"

        fun isBillingOrAccessRejection(message: String?): Boolean {
            val m = message.orEmpty().lowercase()
            return m.contains("http 400") ||
                m.contains("http 401") ||
                m.contains("http 403") ||
                m.contains("http 404") ||
                m.contains("http 429") ||
                m.contains("billing") ||
                m.contains("quota") ||
                m.contains("free tier") ||
                m.contains("permission") ||
                m.contains("resource_exhausted")
        }

        internal fun buildOmniInteractionRequest(
            prompt: String,
            aspectRatio: String,
            durationSeconds: Int,
            resolution: String = "720p",
            referenceImagePaths: List<String> = emptyList(),
            previousInteractionId: String? = null
        ): JSONObject {
            val safeAspect = if (aspectRatio.trim() == "9:16") "9:16" else "16:9"
            val safeRes = if (resolution.trim().equals("1080p", ignoreCase = true)) "1080p" else "720p"
            val safeDuration = durationSeconds.coerceIn(3, 15)
            val validRefs = referenceImagePaths
                .map { File(it) }
                .filter { it.exists() && it.length() in 1..(6 * 1024 * 1024) }
                .take(6)

            val inputValue: Any = if (validRefs.isEmpty()) {
                prompt.take(2_000)
            } else {
                JSONArray().apply {
                    put(JSONObject().put("type", "text").put("text", prompt.take(2_000)))
                    validRefs.forEach { file ->
                        val (mime, _) = MediaExportHelper.detectImageMimeAndExtension(file)
                        val b64 = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
                        put(
                            JSONObject()
                                .put("type", "image")
                                .put("mime_type", mime)
                                .put("data", b64)
                        )
                    }
                }
            }

            val payload = JSONObject()
                .put("model", OMNI_VIDEO_MODEL)
                .put("input", inputValue)
                .put("background", true)
                .put(
                    "response_format",
                    JSONObject()
                        .put("type", "video")
                        .put("aspect_ratio", safeAspect)
                        .put("resolution", safeRes)
                        .put("duration", "${safeDuration}s")
                        .put("delivery", "uri")
                )
            if (!previousInteractionId.isNullOrBlank()) {
                payload.put("previous_interaction_id", previousInteractionId.trim())
            }
            return payload
        }

        /**
         * Parses `steps[]` -> `step.type == "model_output"` -> `content[type == "video"]`,
         * supporting BOTH remote `uri` AND inline base64 `data`.
         */
        fun extractOmniVideoPayload(json: JSONObject): OmniVideoPayload? {
            val steps = json.optJSONArray("steps")
            if (steps != null) {
                for (i in 0 until steps.length()) {
                    val step = steps.optJSONObject(i) ?: continue
                    val stepType = step.optString("type").lowercase()
                    if (stepType != "model_output") continue
                    val content = step.optJSONArray("content") ?: continue
                    for (j in 0 until content.length()) {
                        val part = content.optJSONObject(j) ?: continue
                        if (!part.optString("type").equals("video", ignoreCase = true)) continue
                        val mime = part.optString("mime_type")
                            .ifBlank { part.optString("mimeType") }
                            .ifBlank { "video/mp4" }
                        val uri = part.optString("uri").trim()
                        if (uri.isNotBlank()) {
                            return OmniVideoPayload.RemoteUri(uri = uri, mimeType = mime)
                        }
                        val data = part.optString("data").trim()
                        if (data.isNotBlank()) {
                            return OmniVideoPayload.InlineBase64(data = data, mimeType = mime)
                        }
                    }
                }
            }
            return null
        }
    }
}
