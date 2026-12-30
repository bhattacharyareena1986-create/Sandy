package com.example.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.Base64
import com.example.multimodal.image.BoundedBitmapDecoder
import com.example.multimodal.video.CarbonProvidersSnapshot
import com.example.providers.GatewayAuthCredential
import com.example.providers.SmartGatewayAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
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

data class GatewayVideoClipResult(
    val file: File,
    val provider: String,
    val modelId: String,
    val interactionId: String? = null
)

class GatewayFallbackRecommendedException(
    message: String,
    val fallbackMode: String,
    val httpCode: Int = 0
) : IllegalStateException(message)

/**
 * Neural AI Video Clip client supporting:
 *  - Smart Gateway `/v1/video/jobs` multi-provider routing (Hugging Face `Lightricks/LTX-2.5` /
 *    `Wan-AI/Wan2.2`, Google `veo-3.1-generate-001`, `gemini-omni-1.2-flash`, etc.).
 *  - Native Google `gemini-omni-1.2-flash` Interactions API (`/v1beta/interactions`, `background: true`,
 *    multimodal image input up to 6 frames, optional `previous_interaction_id` for multi-clip chaining
 *    up to 60s, and parsing both `uri` and inline base64 `data`).
 *  - Generic BYOK Neural Video Clip endpoints (Replicate / fal.ai / Runway / Kling / custom OpenAI-compatible).
 */
class NeuralVideoClient(
    private val context: Context,
    private val endpointProvider: () -> String?,
    private val apiKeyProvider: () -> String?,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build(),
    private val allowInsecureLoopbackForTest: Boolean = false
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private fun isAllowedGatewayUrl(base: String): Boolean =
        base.startsWith("https://", ignoreCase = true) ||
            (allowInsecureLoopbackForTest &&
                (base.startsWith("http://127.0.0.1") || base.startsWith("http://localhost")))

    suspend fun generateClip(
        prompt: String,
        aspectRatio: String,
        durationSeconds: Int,
        referenceImagePath: String? = null,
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
            val safeDuration = durationSeconds.coerceIn(4, 15)
            val payloadJson = JSONObject()
                .put("prompt", prompt.take(MAX_NEURAL_PROMPT_CHARS))
                .put("aspect_ratio", aspectRatio)
                .put("duration", safeDuration)

            if (!referenceImagePath.isNullOrBlank()) {
                val refFile = File(referenceImagePath)
                if (refFile.exists() && refFile.length() > 0L) {
                    val b64 = BoundedBitmapDecoder.encodeBoundedReferenceJpegBase64(
                        file = refFile,
                        maxEdgePx = BoundedBitmapDecoder.DEFAULT_REF_MAX_EDGE_PX,
                        quality = BoundedBitmapDecoder.DEFAULT_REF_JPEG_QUALITY,
                        maxBytes = 4 * 1024 * 1024
                    )
                    if (!b64.isNullOrBlank()) {
                        payloadJson.put("image", "data:image/jpeg;base64,$b64")
                        payloadJson.put("first_frame_base64", b64)
                    }
                }
            }
            val body = payloadJson.toString().toRequestBody(jsonMedia)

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
                        BufferedOutputStream(FileOutputStream(outFile), 65_536).use { output -> input.copyTo(output) }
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
                        BufferedOutputStream(FileOutputStream(outFile), 65_536).use { output -> input.copyTo(output) }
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
     * Submits, polls, and downloads a live neural video clip through the Cloudflare Smart Gateway
     * `/v1/video/jobs` endpoint (supporting Hugging Face `Lightricks/LTX-2.5` / `Wan2.2`,
     * Google `veo-3.1-generate-001`, `gemini-omni-1.2-flash`, etc.).
     *
     * Refuses silent fallback if the gateway returns `FREE_DIRECTOR_STORYBOARD_MODE` or
     * HTTP 402 billing guard so [VideoProviderRouter] can decide between fallback providers or Storyboard.
     */
    suspend fun fetchGatewayVideoProviders(
        gatewayBaseUrl: String,
        credentialProvider: suspend (forceRefresh: Boolean) -> GatewayAuthCredential?
    ): Result<CarbonProvidersSnapshot> = withContext(Dispatchers.IO) {
        runCatching {
            val base = gatewayBaseUrl.trim().trimEnd('/')
            require(isAllowedGatewayUrl(base)) {
                "Smart Gateway URL must start with https://"
            }
            var cred = credentialProvider(false)
                ?: error("Smart Gateway authentication is required for gateway video discovery.")
            var retried = false
            while (true) {
                val req = Request.Builder()
                    .url("$base/v1/video/providers")
                    .header("Authorization", "Bearer ${cred.token}")
                    .header("Accept", "application/json")
                    .header("X-App-Package", context.packageName)
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (resp.code == 401 && !retried &&
                        cred.authMode == SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT
                    ) {
                        val refreshed = credentialProvider(true)
                        if (refreshed != null && refreshed.token != cred.token) {
                            cred = refreshed
                            retried = true
                            return@use
                        }
                    }
                    if (!resp.isSuccessful) {
                        error("Gateway video providers HTTP ${resp.code}: ${raw.take(200)}")
                    }
                    return@runCatching CarbonProvidersSnapshot.fromJson(JSONObject(raw))
                }
                if (!retried) break
            }
            error("Gateway video providers authentication failed.")
        }
    }

    suspend fun generateGatewayVideoClip(
        gatewayBaseUrl: String,
        credentialProvider: suspend (forceRefresh: Boolean) -> GatewayAuthCredential?,
        prompt: String,
        aspectRatio: String,
        durationSeconds: Int,
        preferredProvider: String? = null,
        resolution: String = "720p",
        includeAudio: Boolean = false,
        freePlanMode: Boolean = false,
        confirmPaidRender: Boolean = false,
        maxApprovedCostUsd: Double? = null,
        referenceImagePaths: List<String> = emptyList(),
        previousInteractionId: String? = null,
        onProgress: suspend (Int, String) -> Unit
    ): Result<GatewayVideoClipResult> = withContext(Dispatchers.IO) {
        runCatching {
            val base = gatewayBaseUrl.trim().trimEnd('/')
            require(isAllowedGatewayUrl(base)) {
                "Smart Gateway URL must start with https://"
            }
            var cred = credentialProvider(false)
                ?: error("Smart Gateway authentication is required for gateway video rendering.")

            val payload = buildGatewayVideoJobRequest(
                prompt = prompt,
                aspectRatio = aspectRatio,
                durationSeconds = durationSeconds,
                preferredProvider = preferredProvider,
                resolution = resolution,
                includeAudio = includeAudio,
                freePlanMode = freePlanMode,
                confirmPaidRender = confirmPaidRender,
                maxApprovedCostUsd = maxApprovedCostUsd,
                referenceImagePaths = referenceImagePaths,
                previousInteractionId = previousInteractionId
            )

            suspend fun callWithAuth(
                method: String,
                url: String,
                jsonBody: String?,
                jobToken: String? = null
            ): Pair<Int, String> {
                var retried = false
                while (true) {
                    val builder = Request.Builder()
                        .url(url)
                        .header("Authorization", "Bearer ${cred.token}")
                        .header("Accept", "application/json")
                        .header("X-App-Package", context.packageName)
                    if (!jobToken.isNullOrBlank()) {
                        builder.header("X-Video-Job-Token", jobToken)
                    }
                    val req = if (method == "POST") {
                        builder.header("Content-Type", "application/json")
                            .post((jsonBody ?: "{}").toRequestBody(jsonMedia))
                            .build()
                    } else {
                        builder.get().build()
                    }
                    httpClient.newCall(req).execute().use { resp ->
                        val bodyStr = resp.body?.string().orEmpty()
                        if (resp.code == 401 && !retried &&
                            cred.authMode == SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT
                        ) {
                            val refreshed = credentialProvider(true)
                            if (refreshed != null && refreshed.token != cred.token) {
                                cred = refreshed
                                retried = true
                                return@use
                            }
                        }
                        return resp.code to bodyStr
                    }
                    if (!retried) break
                }
                error("Gateway authentication failed.")
            }

            onProgress(16, "Submitting neural video job to Smart Gateway...")
            val (submitCode, submitRaw) = callWithAuth("POST", "$base/v1/video/jobs", payload.toString())
            if (submitCode !in 200..299) {
                val parsedErrJson = runCatching { JSONObject(submitRaw) }.getOrNull()
                val errObj = parsedErrJson?.optJSONObject("error")
                val errMsg = errObj?.optString("message")?.ifBlank { null }
                    ?: "Smart Gateway video HTTP $submitCode"
                val fallbackMode = parsedErrJson?.optString("fallback_recommended")?.trim().orEmpty()
                    .ifBlank { errObj?.optString("fallback_recommended")?.trim().orEmpty() }
                if (fallbackMode.equals("free_storyboard", ignoreCase = true)) {
                    throw GatewayFallbackRecommendedException(errMsg, fallbackMode, submitCode)
                }
                error(errMsg)
            }

            var jobJson = JSONObject(submitRaw)
            val submitFallback = jobJson.optString("fallback_recommended").trim()
            val mode = jobJson.optString("mode").uppercase()
            if (submitFallback.equals("free_storyboard", ignoreCase = true)) {
                throw GatewayFallbackRecommendedException(
                    "Smart Gateway recommended free_storyboard fallback.",
                    submitFallback,
                    submitCode
                )
            }
            if (mode == "FREE_DIRECTOR_STORYBOARD_MODE") {
                throw GatewayFallbackRecommendedException(
                    "Smart Gateway returned blueprint-only mode without an active live neural video provider.",
                    "free_storyboard",
                    submitCode
                )
            }
            val jobId = jobJson.optString("job_id").trim()
            var jobToken = jobJson.optString("job_token").trim().ifBlank { null }
            var status = jobJson.optString("status").uppercase()
            var providerUsed = jobJson.optString("provider").ifBlank { preferredProvider ?: "gateway" }
            var modelUsed = jobJson.optString("model_id").ifBlank { HF_DEFAULT_MODEL }
            var interactionId = jobJson.optString("interaction_id").ifBlank { null }

            var pollAttempts = 0
            while (status !in setOf("COMPLETED", "FAILED", "CANCELLED", "CONTENT_BLOCKED") &&
                jobId.isNotBlank() && pollAttempts < 45
            ) {
                pollAttempts++
                val pct = (20 + pollAttempts * 1.4).toInt().coerceAtMost(86)
                onProgress(pct, "Rendering neural segment via $providerUsed (${pollAttempts * 3}s)...")
                delay(3_000L)
                val encodedId = URLEncoder.encode(jobId, "UTF-8")
                val (pCode, pRaw) = callWithAuth("GET", "$base/v1/video/jobs/$encodedId", null, jobToken)
                if (pCode == 410) {
                    val errMsg = runCatching { JSONObject(pRaw).optJSONObject("error")?.optString("message") }
                        .getOrNull()?.ifBlank { null }
                        ?: "Gateway video job state unavailable (HTTP 410)."
                    error(errMsg)
                }
                if (pCode !in 200..299 && pRaw.isNotBlank()) {
                    val pErrJson = runCatching { JSONObject(pRaw) }.getOrNull()
                    val fallbackMode = pErrJson?.optString("fallback_recommended")?.trim().orEmpty()
                        .ifBlank { pErrJson?.optJSONObject("error")?.optString("fallback_recommended")?.trim().orEmpty() }
                    if (fallbackMode.equals("free_storyboard", ignoreCase = true)) {
                        val msg = pErrJson?.optJSONObject("error")?.optString("message")?.ifBlank { null }
                            ?: "Gateway video HTTP $pCode"
                        throw GatewayFallbackRecommendedException(msg, fallbackMode, pCode)
                    }
                }
                if (pCode in 200..299 && pRaw.isNotBlank()) {
                    jobJson = JSONObject(pRaw)
                    jobToken = jobJson.optString("job_token").trim().ifBlank { jobToken }
                    status = jobJson.optString("status").uppercase()
                    providerUsed = jobJson.optString("provider").ifBlank { providerUsed }
                    modelUsed = jobJson.optString("model_id").ifBlank { modelUsed }
                    interactionId = jobJson.optString("interaction_id").ifBlank { interactionId }
                }
            }

            if (status != "COMPLETED") {
                val errMsg = jobJson.optString("error_message").ifBlank {
                    "Gateway neural video job ended with status '$status'."
                }
                val fallbackMode = jobJson.optString("fallback_recommended").trim()
                if (fallbackMode.equals("free_storyboard", ignoreCase = true)) {
                    throw GatewayFallbackRecommendedException(errMsg, fallbackMode)
                }
                error(errMsg)
            }

            val proxyPath = jobJson.optString("download_proxy_path").ifBlank { null }
            val directVideoUrl = jobJson.optString("video_url").ifBlank { null }
            val dlUrl = when {
                !proxyPath.isNullOrBlank() -> "$base$proxyPath"
                !directVideoUrl.isNullOrBlank() -> directVideoUrl
                jobId.isNotBlank() -> "$base/v1/video/jobs/${URLEncoder.encode(jobId, "UTF-8")}/content"
                else -> error("Completed Gateway video job has no downloadable content URL.")
            }

            onProgress(90, "Downloading neural MP4 from $providerUsed...")
            val outFile = File(MediaExportHelper.videosDir(context), "vid_gw_${providerUsed}_${UUID.randomUUID()}.mp4")
            try {
                val reqBuilder = Request.Builder().url(dlUrl).get()
                if (dlUrl.startsWith(base)) {
                    reqBuilder.header("Authorization", "Bearer ${cred.token}")
                        .header("X-App-Package", context.packageName)
                    if (!jobToken.isNullOrBlank()) {
                        reqBuilder.header("X-Video-Job-Token", jobToken)
                    }
                }
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) error("Gateway MP4 download failed (HTTP ${resp.code}).")
                    resp.body?.byteStream()?.use { input ->
                        BufferedOutputStream(FileOutputStream(outFile), 65_536).use { output -> input.copyTo(output) }
                    } ?: error("Empty Gateway MP4 stream.")
                }
                val valid = com.example.multimodal.video.StoryboardMp4Renderer.validateMp4Integrity(outFile)
                if (!valid.isValid) {
                    error(valid.reason ?: "Downloaded Gateway MP4 failed integrity verification.")
                }
                GatewayVideoClipResult(
                    file = outFile,
                    provider = providerUsed,
                    modelId = modelUsed,
                    interactionId = interactionId
                )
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
                                BufferedOutputStream(FileOutputStream(outFile), 65_536).use { output -> input.copyTo(output) }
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
        const val VEO_GA_MODEL = "veo-3.1-generate-001"
        const val HF_DEFAULT_MODEL = "Lightricks/LTX-2.5"
        const val MAX_NEURAL_PROMPT_CHARS = 12_000
        const val BILLING_FALLBACK_BADGE =
            "Neural video unavailable — rendering with 24fps Chronos Super-Mixed Cinema Engine"

        fun isBillingOrAccessRejection(message: String?): Boolean {
            val m = message.orEmpty().lowercase()
            return m.contains("http 400") ||
                m.contains("http 401") ||
                m.contains("http 402") ||
                m.contains("http 403") ||
                m.contains("http 404") ||
                m.contains("http 429") ||
                m.contains("billing") ||
                m.contains("quota") ||
                m.contains("free tier") ||
                m.contains("permission") ||
                m.contains("resource_exhausted") ||
                m.contains("fallback_recommended") ||
                m.contains("free_storyboard") ||
                m.contains("hf_token")
        }

        /**
         * Extracts the near-final video frame from a generated MP4 as a PNG file so the next
         * neural video clip segment in a 60s chained sequence preserves continuous motion & identity.
         */
        fun extractLastFramePngFile(mp4File: File, outputFile: File): File? = runCatching {
            if (!mp4File.exists() || mp4File.length() <= 0L) return null
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(mp4File.absolutePath)
                val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
                val targetUs = maxOf(0L, (durationMs - 120L) * 1_000L)
                val frame = retriever.getFrameAtTime(targetUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(-1L)
                    ?: return null
                try {
                    outputFile.parentFile?.mkdirs()
                    FileOutputStream(outputFile).use { out ->
                        frame.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
                    outputFile.takeIf { it.exists() && it.length() > 0L }
                } finally {
                    if (!frame.isRecycled) frame.recycle()
                }
            } finally {
                runCatching { retriever.release() }
            }
        }.getOrNull()

        internal fun buildGatewayVideoJobRequest(
            prompt: String,
            aspectRatio: String,
            durationSeconds: Int,
            preferredProvider: String? = null,
            resolution: String = "720p",
            includeAudio: Boolean = false,
            freePlanMode: Boolean = true,
            confirmPaidRender: Boolean = false,
            maxApprovedCostUsd: Double? = null,
            referenceImagePaths: List<String> = emptyList(),
            previousInteractionId: String? = null
        ): JSONObject {
            val safeAspect = if (aspectRatio.trim() in setOf("16:9", "9:16", "1:1")) aspectRatio.trim() else "16:9"
            val safeRes = if (resolution.trim().equals("1080p", ignoreCase = true)) "1080p" else "720p"
            val validRefs = referenceImagePaths
                .map { File(it) }
                .filter { it.exists() && it.length() in 1..(6 * 1024 * 1024) }
                .take(6)

            return JSONObject().apply {
                put("prompt", prompt.trim().take(MAX_NEURAL_PROMPT_CHARS))
                if (!preferredProvider.isNullOrBlank()) put("provider", preferredProvider.trim())
                put("duration_sec", durationSeconds.coerceIn(3, 60))
                put("aspect_ratio", safeAspect)
                put("resolution", safeRes)
                put("include_audio", includeAudio)
                put("free_plan_mode", freePlanMode)
                if (!freePlanMode && confirmPaidRender && maxApprovedCostUsd != null && maxApprovedCostUsd > 0.0) {
                    put("confirmPaidRender", true)
                    put("maxApprovedCostUsd", maxApprovedCostUsd)
                }
                if (!previousInteractionId.isNullOrBlank()) {
                    put("previous_interaction_id", previousInteractionId.trim())
                }
                if (validRefs.isNotEmpty()) {
                    val refsArray = JSONArray()
                    validRefs.forEachIndexed { idx, file ->
                        val b64 = BoundedBitmapDecoder.encodeBoundedReferenceJpegBase64(
                            file = file,
                            maxEdgePx = BoundedBitmapDecoder.DEFAULT_REF_MAX_EDGE_PX,
                            quality = BoundedBitmapDecoder.DEFAULT_REF_JPEG_QUALITY,
                            maxBytes = 4 * 1024 * 1024
                        ) ?: return@forEachIndexed
                        refsArray.put(
                            JSONObject()
                                .put("type", "image")
                                .put("role", if (idx == 0) "FIRST_FRAME" else "CHARACTER")
                                .put("mime_type", "image/jpeg")
                                .put("data_base64", b64)
                        )
                    }
                    if (refsArray.length() > 0) {
                        put("references", refsArray)
                    }
                }
            }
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
            val cleanPrompt = prompt.take(MAX_NEURAL_PROMPT_CHARS)
            val validRefs = referenceImagePaths
                .map { File(it) }
                .filter { it.exists() && it.length() > 0L }
                .take(6)

            val encodedRefParts = validRefs.mapNotNull { file ->
                BoundedBitmapDecoder.encodeBoundedReferenceJpegBase64(
                    file = file,
                    maxEdgePx = BoundedBitmapDecoder.DEFAULT_REF_MAX_EDGE_PX,
                    quality = BoundedBitmapDecoder.DEFAULT_REF_JPEG_QUALITY,
                    maxBytes = 4 * 1024 * 1024
                )?.let { b64 ->
                    JSONObject()
                        .put("type", "image")
                        .put("mime_type", "image/jpeg")
                        .put("data", b64)
                }
            }

            val inputValue: Any = if (encodedRefParts.isEmpty()) {
                cleanPrompt
            } else {
                JSONArray().apply {
                    put(JSONObject().put("type", "text").put("text", cleanPrompt))
                    encodedRefParts.forEach { put(it) }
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

