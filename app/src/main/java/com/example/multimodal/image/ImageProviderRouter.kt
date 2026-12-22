package com.example.multimodal.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.example.media.MediaExportHelper
import com.example.security.SecureCredentialStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit

data class LuminaAspectSpec(
    val label: String,
    val width: Int,
    val height: Int,
    val ratioFloat: Float
) {
    companion object {
        val SQUARE = LuminaAspectSpec("1:1", 1024, 1024, 1f)
        val LANDSCAPE = LuminaAspectSpec("16:9", 1280, 720, 16f / 9f)
        val PORTRAIT = LuminaAspectSpec("9:16", 720, 1280, 9f / 16f)
        val FOUR_THREE = LuminaAspectSpec("4:3", 1152, 864, 4f / 3f)
        val FOUR_FIVE = LuminaAspectSpec("4:5", 864, 1080, 4f / 5f)

        val all = listOf(SQUARE, LANDSCAPE, PORTRAIT, FOUR_FIVE, FOUR_THREE)

        fun fromLabel(label: String): LuminaAspectSpec =
            all.firstOrNull { it.label == label } ?: SQUARE
    }
}

data class RoutedImageOutput(
    val file: File,
    val backendModel: String,
    val tierLabel: String,
    val usedSilentQuotaFallback: Boolean = false
)

/**
 * Stage 2: Unified Multi-Engine Image Router behind LUMINA APEX-X.
 *
 * Automatic routing order:
 *  1) Tier 1 — Flagship BYOK Boost (ONLY when user has a paid Gemini billing key in Settings):
 *     gemini-nano-banana-3 -> gemini-nano-banana-2.1 -> gemini-3-pro-image
 *     via official REST `/v1beta/interactions` (Api-Revision: 2026-05-20).
 *     On HTTP 429 / quota limit:0 / free-tier unavailable -> silently fails over to Tier 2.
 *  2) Tier 2 — $0.00 Free Cloud Cluster (Cloudflare Worker Smart Proxy or Direct Workers AI):
 *     @cf/black-forest-labs/flux-1-schnell -> @cf/black-forest-labs/flux-2-klein-4b -> @cf/leonardo/phoenix-1.0
 */
class ImageProviderRouter(
    private val context: Context,
    private val credentialStore: SecureCredentialStore,
    private val gatewayBaseUrlProvider: () -> String,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    suspend fun routeAndGenerate(
        blueprint: VisualBlueprint,
        aspect: LuminaAspectSpec,
        referenceImagePath: String? = null,
        preferredModelOrder: List<String>? = null,
        onStage: (Int, String) -> Unit = { _, _ -> }
    ): Result<RoutedImageOutput> = withContext(Dispatchers.IO) {
        runCatching {
            val paidGeminiKey = credentialStore.getPaidGeminiKey()?.trim().orEmpty()
            var silentFallbackFromTier1 = false
            var tier1Error: String? = null

            // Tier 1: Flagship BYOK Boost (Gemini Nano Banana 3 -> 2.1 -> Pro Image)
            if (paidGeminiKey.isNotEmpty()) {
                for ((idx, modelId) in BYOK_GEMINI_CHAIN.withIndex()) {
                    onStage(
                        32 + idx * 12,
                        if (idx == 0) "Sketching it out..." else "Making the first draft..."
                    )
                    val res = runCatching {
                        callGeminiInteractions(
                            apiKey = paidGeminiKey,
                            modelId = modelId,
                            prompt = blueprint.masterPromptEn,
                            referenceImagePath = referenceImagePath
                        )
                    }
                    if (res.isSuccess) {
                        val bytes = res.getOrThrow()
                        onStage(92, "Finalizing high-res image...")
                        val file = writeImageBytes(bytes, "png")
                        return@runCatching RoutedImageOutput(
                            file = file,
                            backendModel = friendlyBackendName(modelId),
                            tierLabel = "BYOK Boost",
                            usedSilentQuotaFallback = false
                        )
                    } else {
                        val msg = res.exceptionOrNull()?.localizedMessage.orEmpty()
                        tier1Error = msg
                        if (isQuotaOrFreeTierError(msg)) {
                            silentFallbackFromTier1 = true
                            break
                        }
                    }
                }
            }

            // Tier 2A: $0.00 Free Cloud Cluster via Cloudflare Smart Proxy
            val gatewayUrl = gatewayBaseUrlProvider().trim().trimEnd('/')
            val gatewayToken = credentialStore.getGatewayClientToken()?.trim().orEmpty()
            var proxyError: String? = null

            if (gatewayUrl.startsWith("https://", ignoreCase = true) && gatewayToken.isNotEmpty()) {
                onStage(52, "Making the first draft...")
                val preferredModel = if (!referenceImagePath.isNullOrBlank()) CF_FLUX_KLEIN else CF_FLUX_SCHNELL
                val proxyRes = runCatching {
                    callCloudflareProxy(
                        baseUrl = gatewayUrl,
                        clientToken = gatewayToken,
                        blueprint = blueprint,
                        preferredModel = preferredModel,
                        aspect = aspect,
                        referenceImagePath = referenceImagePath
                    )
                }
                if (proxyRes.isSuccess) {
                    val (bytes, usedModel) = proxyRes.getOrThrow()
                    onStage(94, "Finalizing high-res image...")
                    return@runCatching RoutedImageOutput(
                        file = writeImageBytes(bytes, "png"),
                        backendModel = friendlyBackendName(usedModel),
                        tierLabel = "$0.00 Free Cloud",
                        usedSilentQuotaFallback = silentFallbackFromTier1
                    )
                } else {
                    val ex = proxyRes.exceptionOrNull()
                    proxyError = ex?.localizedMessage
                    com.example.diagnostics.ForensicErrorStore.record(
                        screenTag = "ImageStudio",
                        module = "ImageProviderRouter:Proxy",
                        summary = proxyError ?: "Proxy image route failed",
                        throwable = ex,
                        providerOrModel = preferredModel
                    )
                }
            }

            // Tier 2B: $0.00 Free Cloud Cluster via Direct Cloudflare Workers AI REST
            val accountId = credentialStore.getCloudflareAccountId()?.trim().orEmpty()
            val cfToken = credentialStore.getCloudflareAiToken()?.trim().orEmpty()
            var cfError: String? = null
            if (accountId.isNotEmpty() && cfToken.isNotEmpty()) {
                val chain = preferredModelOrder?.takeIf { it.isNotEmpty() }
                    ?: listOf(
                        CF_FLUX_2_DEV,
                        CF_FLUX_KLEIN_9B,
                        CF_FLUX_KLEIN,
                        CF_LUCID_ORIGIN,
                        CF_PHOENIX,
                        CF_FLUX_SCHNELL
                    )
                val permanentlySkippedModels = mutableSetOf<String>()
                var activePrompt = blueprint.masterPromptEn
                var activeRefPath = referenceImagePath
                var lastErr = "Cloudflare Workers AI request failed."
                var didRephraseFor3030 = false
                var didReencodeFor5004 = false
                var abortCfLoop = false

                for ((idx, modelId) in chain.withIndex()) {
                    if (abortCfLoop) break
                    if (modelId in permanentlySkippedModels) continue
                    onStage(
                        55 + idx * 10,
                        when (idx) {
                            0 -> "Making the first draft..."
                            1 -> "Refining details..."
                            else -> "Switching to backup studio engine..."
                        }
                    )
                    val attemptBlueprint = blueprint.copy(masterPromptEn = activePrompt)
                    val directRes = runCatching {
                        callCloudflareDirect(
                            accountId = accountId,
                            apiToken = cfToken,
                            modelId = modelId,
                            blueprint = attemptBlueprint,
                            aspect = aspect,
                            referenceImagePath = activeRefPath
                        )
                    }
                    if (directRes.isSuccess) {
                        onStage(95, "Finalizing high-res image...")
                        return@runCatching RoutedImageOutput(
                            file = writeImageBytes(directRes.getOrThrow(), "png"),
                            backendModel = friendlyBackendName(modelId),
                            tierLabel = "$0.00 Free Cloud",
                            usedSilentQuotaFallback = silentFallbackFromTier1
                        )
                    }

                    val err = directRes.exceptionOrNull()
                    lastErr = err?.localizedMessage ?: lastErr
                    val healAction = (err as? CloudflareApiException)?.healAction
                        ?: classifyCloudflareError(0, lastErr)

                    when (healAction) {
                        CloudflareHealAction.ABORT_DAILY_NEURONS_3036 -> {
                            lastErr = "Cloudflare daily 10,000 Neurons free quota reached. Resets at 00:00 UTC."
                            abortCfLoop = true
                        }
                        CloudflareHealAction.REPHRASE_MODERATED_3030 -> {
                            if (!didRephraseFor3030) {
                                didRephraseFor3030 = true
                                activePrompt = sanitizeBenignPrompt(activePrompt)
                                val retryRes = runCatching {
                                    callCloudflareDirect(
                                        accountId = accountId,
                                        apiToken = cfToken,
                                        modelId = modelId,
                                        blueprint = blueprint.copy(masterPromptEn = activePrompt),
                                        aspect = aspect,
                                        referenceImagePath = activeRefPath
                                    )
                                }
                                if (retryRes.isSuccess) {
                                    onStage(95, "Finalizing high-res image...")
                                    return@runCatching RoutedImageOutput(
                                        file = writeImageBytes(retryRes.getOrThrow(), "png"),
                                        backendModel = friendlyBackendName(modelId),
                                        tierLabel = "$0.00 Free Cloud",
                                        usedSilentQuotaFallback = true
                                    )
                                }
                            }
                            // Fall through to next backup model (flux-1-schnell / phoenix-1.0)
                        }
                        CloudflareHealAction.BACKOFF_CAPACITY_3040 -> {
                            delay(1_200L)
                        }
                        CloudflareHealAction.REENCODE_INPUT_5004 -> {
                            if (!didReencodeFor5004 && !activeRefPath.isNullOrBlank()) {
                                didReencodeFor5004 = true
                                val cleaned = reencodeReferenceImageCleanly(activeRefPath)
                                if (cleaned != null) {
                                    activeRefPath = cleaned.absolutePath
                                    val retryRes = runCatching {
                                        callCloudflareDirect(
                                            accountId = accountId,
                                            apiToken = cfToken,
                                            modelId = modelId,
                                            blueprint = attemptBlueprint,
                                            aspect = aspect,
                                            referenceImagePath = activeRefPath
                                        )
                                    }
                                    if (retryRes.isSuccess) {
                                        onStage(95, "Finalizing high-res image...")
                                        return@runCatching RoutedImageOutput(
                                            file = writeImageBytes(retryRes.getOrThrow(), "png"),
                                            backendModel = friendlyBackendName(modelId),
                                            tierLabel = "$0.00 Free Cloud",
                                            usedSilentQuotaFallback = silentFallbackFromTier1
                                        )
                                    }
                                }
                            }
                        }
                        CloudflareHealAction.SKIP_PAID_ONLY_5035 -> {
                            permanentlySkippedModels.add(modelId)
                        }
                        CloudflareHealAction.SWITCH_NEXT_MODEL -> Unit
                    }
                }
                cfError = lastErr
            }

            // Tier 3: Zero-Key Out-of-the-Box Free Fallback (works immediately on first install with zero keys)
            onStage(72, "Generating via Free Zero-Key Studio...")
            val freeRes = runCatching {
                callPollinationsZeroKeyFallback(
                    prompt = blueprint.masterPromptEn,
                    aspect = aspect
                )
            }
            if (freeRes.isSuccess) {
                onStage(95, "Finalizing high-res image...")
                return@runCatching RoutedImageOutput(
                    file = writeImageBytes(freeRes.getOrThrow(), "png"),
                    backendModel = "Pollinations Flux (Free)",
                    tierLabel = "Free Zero-Key Fallback",
                    usedSilentQuotaFallback = true
                )
            }

            val reason = buildString {
                append("Image generation failed across configured and zero-key free routes. ")
                val freeErr = freeRes.exceptionOrNull()?.localizedMessage
                if (!freeErr.isNullOrBlank()) append("Free fallback: $freeErr. ")
                if (!cfError.isNullOrBlank()) append("Cloudflare: $cfError. ")
                if (!proxyError.isNullOrBlank()) append("Proxy: $proxyError. ")
                if (!tier1Error.isNullOrBlank() && !silentFallbackFromTier1) append("BYOK: $tier1Error")
            }
            com.example.diagnostics.ForensicErrorStore.record(
                screenTag = "ImageStudio",
                module = "ImageProviderRouter:Exhausted",
                summary = reason,
                throwable = freeRes.exceptionOrNull(),
                providerOrModel = "AllImageTiers"
            )
            error(reason)
        }
    }

    private fun callPollinationsZeroKeyFallback(
        prompt: String,
        aspect: LuminaAspectSpec
    ): ByteArray {
        val cleanPrompt = prompt.trim().take(700)
        val encoded = java.net.URLEncoder.encode(cleanPrompt, "UTF-8").replace("+", "%20")
        val w = alignMultipleOf16(aspect.width.coerceAtMost(1280))
        val h = alignMultipleOf16(aspect.height.coerceAtMost(1280))
        val url = "https://image.pollinations.ai/prompt/$encoded?width=$w&height=$h&nologo=true&enhance=true"
        val zeroKeyClient = httpClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .callTimeout(35, TimeUnit.SECONDS)
            .build()
        val req = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "image/*")
            .header("User-Agent", "SuperMixedMultiModel/1.0")
            .build()
        zeroKeyClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                error("HTTP ${resp.code}")
            }
            val contentType = resp.header("Content-Type").orEmpty().lowercase()
            val bytes = resp.body?.bytes() ?: error("Empty image body.")
            return decodeAndValidateImageResponse(contentType, bytes)
        }
    }

    private fun callGeminiInteractions(
        apiKey: String,
        modelId: String,
        prompt: String,
        referenceImagePath: String?
    ): ByteArray {
        val inputArray = JSONArray().put(
            JSONObject()
                .put("type", "text")
                .put("text", prompt)
        )
        if (!referenceImagePath.isNullOrBlank()) {
            val refFile = File(referenceImagePath)
            if (refFile.exists() && refFile.length() in 1..(4 * 1024 * 1024)) {
                val b64 = Base64.encodeToString(refFile.readBytes(), Base64.NO_WRAP)
                inputArray.put(
                    JSONObject()
                        .put("type", "image")
                        .put("mime_type", "image/png")
                        .put("data", b64)
                )
            }
        }
        val payload = JSONObject()
            .put("model", modelId)
            .put("input", inputArray)

        val req = Request.Builder()
            .url(GEMINI_INTERACTIONS_URL)
            .header("x-goog-api-key", apiKey)
            .header("Content-Type", "application/json")
            .header("Api-Revision", GEMINI_API_REVISION)
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("Gemini HTTP ${resp.code}: ${raw.take(260)}")
            }
            val json = JSONObject(raw)
            val b64 = extractBase64Image(json)
            if (b64.isBlank()) {
                error("Gemini response did not contain output_image.data.")
            }
            return Base64.decode(b64, Base64.DEFAULT)
        }
    }

    private fun extractBase64Image(json: JSONObject): String {
        val direct = json.optJSONObject("output_image")?.optString("data").orEmpty()
        if (direct.isNotBlank()) return direct
        val outputs = json.optJSONArray("outputs")
        if (outputs != null) {
            for (i in 0 until outputs.length()) {
                val item = outputs.optJSONObject(i) ?: continue
                val imgData = item.optJSONObject("output_image")?.optString("data").orEmpty()
                if (imgData.isNotBlank()) return imgData
                if (item.optString("type").equals("image", ignoreCase = true)) {
                    val data = item.optString("data")
                    if (data.isNotBlank()) return data
                }
            }
        }
        return ""
    }

    private fun callCloudflareProxy(
        baseUrl: String,
        clientToken: String,
        blueprint: VisualBlueprint,
        preferredModel: String,
        aspect: LuminaAspectSpec,
        referenceImagePath: String?
    ): Pair<ByteArray, String> {
        val payload = JSONObject()
            .put("prompt", blueprint.masterPromptEn)
            .put("negative_prompt", blueprint.negativePrompt)
            .put("model", preferredModel)
            .put("width", aspect.width)
            .put("height", aspect.height)
            .put("steps", blueprint.recommendedSteps.coerceIn(4, 8))

        if (!referenceImagePath.isNullOrBlank()) {
            val refFile = File(referenceImagePath)
            if (refFile.exists() && refFile.length() in 1..(4 * 1024 * 1024)) {
                payload.put("image", Base64.encodeToString(refFile.readBytes(), Base64.NO_WRAP))
            }
        }

        val req = Request.Builder()
            .url("$baseUrl/v1/images/generations")
            .header("Authorization", "Bearer $clientToken")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val errMsg = runCatching {
                    JSONObject(raw).optJSONObject("error")?.optString("message")
                }.getOrNull()?.takeIf { it.isNotBlank() } ?: "HTTP ${resp.code}"
                error("Proxy image error: $errMsg")
            }
            val json = JSONObject(raw)
            val b64 = json.optJSONArray("data")?.optJSONObject(0)?.optString("b64_json").orEmpty()
            if (b64.isBlank()) error("Proxy returned empty image data.")
            val usedModel = json.optString("backend_model")
                .ifBlank { json.optString("model_used") }
                .ifBlank { preferredModel }
            return Base64.decode(b64, Base64.DEFAULT) to usedModel
        }
    }

    private fun callCloudflareDirect(
        accountId: String,
        apiToken: String,
        modelId: String,
        blueprint: VisualBlueprint,
        aspect: LuminaAspectSpec,
        referenceImagePath: String?
    ): ByteArray {
        val url = "https://api.cloudflare.com/client/v4/accounts/$accountId/ai/run/$modelId"
        val alignedW = alignMultipleOf16(aspect.width)
        val alignedH = alignMultipleOf16(aspect.height)
        val req = when {
            modelId.contains("flux-2-klein") -> buildFlux2KleinMultipartRequest(
                url = url,
                apiToken = apiToken,
                prompt = blueprint.masterPromptEn,
                width = alignedW,
                height = alignedH,
                guidance = 3.5f,
                seed = null,
                referenceImageFile = referenceImagePath?.let { File(it) }?.takeIf { it.exists() && it.length() in 1..(4 * 1024 * 1024) }
            )
            modelId.contains("flux-2-dev") -> buildFlux2DevMultipartRequest(
                url = url,
                apiToken = apiToken,
                prompt = blueprint.masterPromptEn,
                width = alignedW,
                height = alignedH,
                steps = blueprint.recommendedSteps.coerceIn(4, 20),
                guidance = 4.0f,
                referenceImageFile = referenceImagePath?.let { File(it) }?.takeIf { it.exists() && it.length() in 1..(4 * 1024 * 1024) }
            )
            modelId == CF_LUCID_ORIGIN -> buildLucidOriginJsonRequest(
                url = url,
                apiToken = apiToken,
                prompt = blueprint.masterPromptEn,
                width = alignedW,
                height = alignedH,
                guidance = 4.5f,
                numSteps = (blueprint.recommendedSteps * 3).coerceIn(12, 24)
            )
            modelId == CF_FLUX_SCHNELL -> buildFlux1SchnellJsonRequest(
                url = url,
                apiToken = apiToken,
                prompt = blueprint.masterPromptEn,
                steps = blueprint.recommendedSteps.coerceIn(4, 8)
            )
            else -> {
                val payload = JSONObject()
                    .put("prompt", blueprint.masterPromptEn)
                    .put("width", alignedW)
                    .put("height", alignedH)
                    .put("num_steps", (blueprint.recommendedSteps * 3).coerceIn(12, 24))
                if (modelId == CF_PHOENIX && blueprint.negativePrompt.isNotBlank()) {
                    payload.put("negative_prompt", blueprint.negativePrompt)
                }
                Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $apiToken")
                    .header("Content-Type", "application/json")
                    .post(payload.toString().toRequestBody(jsonMedia))
                    .build()
            }
        }

        httpClient.newCall(req).execute().use { resp ->
            val contentType = resp.header("Content-Type").orEmpty().lowercase()
            if (!resp.isSuccessful) {
                val bodyErr = resp.body?.string().orEmpty().take(360)
                val healAction = classifyCloudflareError(resp.code, bodyErr)
                throw CloudflareApiException(
                    httpCode = resp.code,
                    healAction = healAction,
                    message = "Cloudflare AI HTTP ${resp.code}: $bodyErr"
                )
            }
            val rawBytes = resp.body?.bytes() ?: error("Empty image stream.")
            return decodeAndValidateImageResponse(contentType, rawBytes)
        }
    }

    private fun reencodeReferenceImageCleanly(path: String): File? = runCatching {
        val original = File(path)
        if (!original.exists()) return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(original.absolutePath, opts)
        val maxDim = 1024
        var sample = 1
        while (opts.outWidth / sample > maxDim || opts.outHeight / sample > maxDim) sample *= 2
        val bmp = BitmapFactory.decodeFile(
            original.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample }
        ) ?: return null
        val out = File(context.cacheDir, "cf_clean_ref_${System.nanoTime()}.png")
        FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
        bmp.recycle()
        out
    }.getOrNull()

    private fun isQuotaOrFreeTierError(message: String): Boolean {
        val m = message.lowercase()
        return m.contains("429") ||
            m.contains("quota") ||
            m.contains("limit: 0") ||
            m.contains("free tier") ||
            m.contains("billing") ||
            m.contains("resource_exhausted") ||
            m.contains("404")
    }

    private fun writeImageBytes(bytes: ByteArray, ext: String): File {
        val outFile = File(MediaExportHelper.imagesDir(context), "lumina_${UUID.randomUUID()}.$ext")
        FileOutputStream(outFile).use { it.write(bytes) }
        return outFile
    }

    companion object {
        const val GEMINI_INTERACTIONS_URL = "https://generativelanguage.googleapis.com/v1beta/interactions"
        const val GEMINI_API_REVISION = "2026-05-20"

        const val BYOK_NANO_BANANA_3 = "gemini-nano-banana-3"
        const val BYOK_NANO_BANANA_2_1 = "gemini-nano-banana-2.1"
        const val BYOK_NANO_BANANA_PRO = "gemini-3-pro-image"
        val BYOK_GEMINI_CHAIN = listOf(BYOK_NANO_BANANA_3, BYOK_NANO_BANANA_2_1, BYOK_NANO_BANANA_PRO)

        const val CF_FLUX_2_DEV = "@cf/black-forest-labs/flux-2-dev"
        const val CF_FLUX_KLEIN_9B = "@cf/black-forest-labs/flux-2-klein-9b"
        const val CF_FLUX_KLEIN = "@cf/black-forest-labs/flux-2-klein-4b"
        const val CF_LUCID_ORIGIN = "@cf/leonardo/lucid-origin"
        const val CF_PHOENIX = "@cf/leonardo/phoenix-1.0"
        const val CF_FLUX_SCHNELL = "@cf/black-forest-labs/flux-1-schnell"

        fun alignMultipleOf16(dimension: Int, minDim: Int = 256, maxDim: Int = 1920): Int {
            val clamped = dimension.coerceIn(minDim, maxDim)
            val rounded = ((clamped + 8) / 16) * 16
            return rounded.coerceIn(minDim, maxDim)
        }

        fun classifyCloudflareError(httpCode: Int, responseBody: String): CloudflareHealAction {
            val body = responseBody.lowercase()
            return when {
                body.contains("3036") || body.contains("daily free allocation") || body.contains("neurons") ->
                    CloudflareHealAction.ABORT_DAILY_NEURONS_3036
                body.contains("3030") || body.contains("flagged") || body.contains("moderation") ->
                    CloudflareHealAction.REPHRASE_MODERATED_3030
                body.contains("3040") || body.contains("capacity") ->
                    CloudflareHealAction.BACKOFF_CAPACITY_3040
                body.contains("5004") || body.contains("invalid base64") ->
                    CloudflareHealAction.REENCODE_INPUT_5004
                body.contains("5035") || (httpCode == 403 && body.contains("paid")) ->
                    CloudflareHealAction.SKIP_PAID_ONLY_5035
                else -> CloudflareHealAction.SWITCH_NEXT_MODEL
            }
        }

        fun sanitizeBenignPrompt(prompt: String): String =
            prompt
                .replace(Regex("\\b(blood|gore|violent|weapon|gun|nude|nsfw|explode|explosion|kill)\\b", RegexOption.IGNORE_CASE), "dramatic")
                .replace(Regex("\\s+"), " ")
                .trim()
                .let { "$it, clean artistic studio composition, family-friendly editorial lighting" }

        /**
         * Dual-format Cloudflare/image decoder: handles both `application/json` base64 payloads
         * (`result.image` or `image`) AND raw `image/png`, `image/jpeg`, `image/webp`, or
         * `application/octet-stream` binary bytes, validating decoded dimensions with
         * `BitmapFactory.Options(inJustDecodeBounds = true)`.
         */
        fun decodeAndValidateImageResponse(
            contentType: String,
            rawBytes: ByteArray,
            skipBoundsCheckForUnitTest: Boolean = false
        ): ByteArray {
            if (rawBytes.isEmpty()) error("Image response returned 0 bytes.")
            val ct = contentType.lowercase()
            val imageBytes = if (ct.contains("json") || rawBytes.firstOrNull() == '{'.code.toByte()) {
                val json = JSONObject(String(rawBytes, Charsets.UTF_8))
                val b64 = json.optJSONObject("result")?.optString("image").orEmpty()
                    .ifBlank { json.optString("image") }
                if (b64.isBlank()) error("JSON image response missing base64 image field.")
                Base64.decode(b64, Base64.DEFAULT)
            } else {
                rawBytes
            }
            if (imageBytes.isEmpty()) error("Decoded image bytes are empty.")
            if (!skipBoundsCheckForUnitTest) {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, opts)
                if (opts.outWidth <= 0 || opts.outHeight <= 0) {
                    error("Corrupted or invalid image bytes (dimensions ${opts.outWidth}x${opts.outHeight}).")
                }
            }
            return imageBytes
        }

        /**
         * Builds the strict Cloudflare Workers AI `multipart/form-data` request required by
         * `@cf/black-forest-labs/flux-2-klein-4b` and `@cf/black-forest-labs/flux-2-klein-9b`.
         * Intentionally omits `steps` / `num_steps`, clamps dimensions divisible by 16, and sends zero JSON body.
         */
        fun buildFlux2KleinMultipartRequest(
            url: String,
            apiToken: String,
            prompt: String,
            width: Int,
            height: Int,
            guidance: Float = 3.5f,
            seed: Int? = null,
            referenceImageFile: File? = null
        ): Request {
            val builder = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("prompt", prompt)
                .addFormDataPart("width", alignMultipleOf16(width).toString())
                .addFormDataPart("height", alignMultipleOf16(height).toString())
                .addFormDataPart("guidance", guidance.coerceIn(1f, 15f).toString())
            if (seed != null) {
                builder.addFormDataPart("seed", seed.toString())
            }
            if (referenceImageFile != null && referenceImageFile.exists()) {
                builder.addFormDataPart(
                    "input_image_0",
                    referenceImageFile.name,
                    referenceImageFile.asRequestBody("image/png".toMediaType())
                )
            }
            return Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $apiToken")
                .post(builder.build())
                .build()
        }

        /**
         * Builds the `multipart/form-data` request for `@cf/black-forest-labs/flux-2-dev`
         * (maximum-detail 2026 flagship used on High / Extreme Thinking).
         */
        fun buildFlux2DevMultipartRequest(
            url: String,
            apiToken: String,
            prompt: String,
            width: Int,
            height: Int,
            steps: Int = 12,
            guidance: Float = 4.0f,
            seed: Int? = null,
            referenceImageFile: File? = null
        ): Request {
            val builder = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("prompt", prompt)
                .addFormDataPart("width", alignMultipleOf16(width).toString())
                .addFormDataPart("height", alignMultipleOf16(height).toString())
                .addFormDataPart("steps", steps.coerceIn(4, 25).toString())
                .addFormDataPart("guidance", guidance.coerceIn(1f, 15f).toString())
            if (seed != null) {
                builder.addFormDataPart("seed", seed.toString())
            }
            if (referenceImageFile != null && referenceImageFile.exists()) {
                builder.addFormDataPart(
                    "input_image_0",
                    referenceImageFile.name,
                    referenceImageFile.asRequestBody("image/png".toMediaType())
                )
            }
            return Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $apiToken")
                .post(builder.build())
                .build()
        }

        /**
         * Builds the JSON request for `@cf/leonardo/lucid-origin` (Anime / Stylized Art Engine).
         */
        fun buildLucidOriginJsonRequest(
            url: String,
            apiToken: String,
            prompt: String,
            width: Int,
            height: Int,
            guidance: Float = 4.5f,
            numSteps: Int = 16,
            seed: Int? = null
        ): Request {
            val json = JSONObject()
                .put("prompt", prompt)
                .put("width", alignMultipleOf16(width))
                .put("height", alignMultipleOf16(height))
                .put("guidance", guidance.coerceIn(1f, 15f).toDouble())
                .put("num_steps", numSteps.coerceIn(8, 30))
            if (seed != null) {
                json.put("seed", seed)
            }
            return Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $apiToken")
                .header("Content-Type", "application/json")
                .post(json.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
        }

        /**
         * Builds the JSON request for `@cf/black-forest-labs/flux-1-schnell`.
         * Strictly sends ONLY `prompt` and `steps` (never sends `seed`, which causes HTTP 400).
         */
        fun buildFlux1SchnellJsonRequest(
            url: String,
            apiToken: String,
            prompt: String,
            steps: Int = 4
        ): Request {
            val json = JSONObject()
                .put("prompt", prompt)
                .put("steps", steps.coerceIn(1, 8))
            return Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $apiToken")
                .header("Content-Type", "application/json")
                .post(json.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
        }

        fun friendlyBackendName(modelId: String): String = when {
            modelId.contains("nano-banana-3") -> "Nano Banana 3"
            modelId.contains("nano-banana-2.1") -> "Nano Banana 2.1"
            modelId.contains("gemini-3-pro-image") -> "Nano Banana Pro"
            modelId.contains("flux-2-dev") -> "FLUX.2-Dev Flagship"
            modelId.contains("flux-1-schnell") -> "FLUX.1-Schnell"
            modelId.contains("flux-2-klein-9b") -> "FLUX.2-Klein-9B"
            modelId.contains("flux-2-klein") -> "FLUX.2-Klein-4B"
            modelId.contains("phoenix") -> "Leonardo Phoenix 1.0"
            modelId.contains("lucid-origin") -> "Leonardo Lucid Origin"
            else -> modelId.substringAfterLast('/')
        }
    }
}

enum class CloudflareHealAction {
    REPHRASE_MODERATED_3030,
    ABORT_DAILY_NEURONS_3036,
    BACKOFF_CAPACITY_3040,
    REENCODE_INPUT_5004,
    SKIP_PAID_ONLY_5035,
    SWITCH_NEXT_MODEL
}

class CloudflareApiException(
    val httpCode: Int,
    val healAction: CloudflareHealAction,
    override val message: String
) : RuntimeException(message)
