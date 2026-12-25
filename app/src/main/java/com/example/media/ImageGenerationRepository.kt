package com.example.media

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import com.example.providers.GatewayAuthCredential
import com.example.providers.SmartGatewayAdapter
import com.example.security.SecureCredentialStore
import kotlinx.coroutines.Dispatchers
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

data class GeneratedImageResult(
    val file: File,
    val modelUsed: String
)

enum class ImageModelOption(val id: String, val label: String, val isFreeTier: Boolean) {
    FLUX_SCHNELL("@cf/black-forest-labs/flux-1-schnell", "FLUX.1 Schnell (Free)", true),
    FLUX_KLEIN("@cf/black-forest-labs/flux-2-klein-4b", "FLUX.2 Klein 4B (Free)", true),
    GEMINI_IMAGEN("gemini-2.5-flash-image", "Gemini Flash Image (BYOK)", false)
}

enum class ImageAspectRatio(val label: String, val width: Int, val height: Int, val ratioFloat: Float) {
    SQUARE("1:1", 1024, 1024, 1f),
    LANDSCAPE("16:9", 1280, 720, 16f / 9f),
    PORTRAIT("9:16", 720, 1280, 9f / 16f),
    FOUR_FIVE("4:5", 864, 1080, 4f / 5f),
    FOUR_THREE("4:3", 1152, 864, 4f / 3f)
}

enum class ImageStylePreset(val label: String, val promptSuffix: String) {
    AUTO("Auto (Exact Prompt)", ""),
    PHOTOREALISTIC("Cinematic Photo", "photorealistic 35mm cinema still, ultra detailed, natural lighting, 8k photography"),
    CINEMATIC("Cinema 8K", "cinematic 8K film still, dramatic volumetric lighting, shallow depth of field, anamorphic"),
    ANIME("Anime / 2D", "high-budget Japanese anime feature frame, crisp cel shading, expressive dynamic lighting"),
    CYBERPUNK("VFX Cyberpunk", "futuristic VFX cyberpunk neon night atmosphere, wet reflective streets, volumetric fog"),
    LOGO_POSTER("Logo / Poster", "crisp editorial poster or minimalist vector logo, bold balanced layout, clean typography"),
    THREE_D("3D Animation", "Pixar and Unreal Engine 5 stylized 3D animated render, physically based lighting, smooth shaders"),
    FANTASY_CONCEPT("Fantasy Concept", "epic fantasy matte painting concept art, atmospheric perspective, dramatic god rays"),
    ULTRA_PORTRAIT("Ultra Portrait", "editorial 85mm f/1.4 studio portrait photography, razor-sharp eyes, softbox catchlights"),
    MINIMALIST("Minimalist", "clean minimalist vector design, balanced composition, soft palette")
}

/**
 * Real $0.00-first Image Generation Repository.
 * Order:
 *  1) Cloudflare Smart Proxy `/v1/images/generations` (when gateway URL + client token are configured)
 *  2) Direct Cloudflare Workers AI REST (`flux-1-schnell` -> `flux-2-klein-4b`, 10,000 free daily Neurons)
 *  3) BYOK Gemini Imagen REST (only when user explicitly supplies their paid Gemini key & selects Imagen)
 */
class ImageGenerationRepository(
    private val context: Context,
    private val credentialStore: SecureCredentialStore,
    private val gatewayBaseUrlProvider: () -> String,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .callTimeout(150, TimeUnit.SECONDS)
        .build(),
    private val authCredentialProvider: (suspend (forceRefresh: Boolean) -> GatewayAuthCredential?)? = null
) {
    internal val configuredHttpClient: OkHttpClient get() = httpClient
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private class ProxyHttpException(
        val httpCode: Int,
        override val message: String
    ) : RuntimeException(message)

    private suspend fun resolveGatewayCredential(forceRefresh: Boolean = false): GatewayAuthCredential? {
        val masterToken = credentialStore.getGatewayClientToken()?.trim().orEmpty()
        if (masterToken.isNotEmpty()) {
            return GatewayAuthCredential(
                token = masterToken,
                authMode = SmartGatewayAdapter.AUTH_MODE_MASTER_TOKEN
            )
        }
        return authCredentialProvider?.invoke(forceRefresh)?.takeIf { it.token.isNotBlank() }
    }

    suspend fun generateImage(
        prompt: String,
        aspectRatio: ImageAspectRatio,
        stylePreset: ImageStylePreset?,
        modelOption: ImageModelOption,
        referenceImagePath: String? = null,
        onStage: (Int, String) -> Unit = { _, _ -> }
    ): Result<GeneratedImageResult> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanPrompt = buildString {
                append(prompt.trim().take(1_200))
                if (stylePreset != null && stylePreset.promptSuffix.isNotBlank()) {
                    append(", ")
                    append(stylePreset.promptSuffix)
                }
            }
            require(cleanPrompt.isNotBlank()) { "Please enter an image prompt." }

            onStage(20, "Sketching it out...")

            // BYOK Gemini Image explicitly requested
            if (modelOption == ImageModelOption.GEMINI_IMAGEN) {
                val paidKey = credentialStore.getPaidGeminiKey()
                    ?: error("Gemini Flash Image requires your BYOK Gemini API key in Settings.")
                onStage(55, "Making the first draft...")
                val bytes = callGeminiImagen(cleanPrompt, aspectRatio, paidKey)
                onStage(92, "Finalizing high-res image...")
                val file = writeImageBytes(bytes)
                return@runCatching GeneratedImageResult(file, "Gemini Flash Image (BYOK)")
            }

            // 1. Primary $0.00 backend: Cloudflare Worker Smart Proxy `/v1/images/generations` (dual-auth)
            val gatewayUrl = gatewayBaseUrlProvider().trim().trimEnd('/')
            val initialProxyCred = if (gatewayUrl.startsWith("https://", ignoreCase = true)) {
                resolveGatewayCredential(forceRefresh = false)
            } else {
                null
            }
            var proxyError: String? = null
            if (gatewayUrl.startsWith("https://", ignoreCase = true) && initialProxyCred != null) {
                onStage(45, "Making the first draft...")
                val proxyRes = runCatching {
                    callCloudflareProxyWithRefresh(
                        baseUrl = gatewayUrl,
                        initialCredential = initialProxyCred,
                        prompt = cleanPrompt,
                        modelId = modelOption.id,
                        width = aspectRatio.width,
                        height = aspectRatio.height,
                        referenceImagePath = referenceImagePath
                    )
                }
                if (proxyRes.isSuccess) {
                    val (bytes, usedModel) = proxyRes.getOrThrow()
                    onStage(92, "Finalizing high-res image...")
                    return@runCatching GeneratedImageResult(writeImageBytes(bytes), usedModel)
                } else {
                    proxyError = proxyRes.exceptionOrNull()?.localizedMessage
                }
            } else if (gatewayUrl.startsWith("https://", ignoreCase = true)) {
                proxyError = "Smart Gateway authentication required (sign in with Google or set Owner Master Token)."
            }

            // 2. Fallback $0.00 backend: Direct Cloudflare Workers AI REST API
            val accountId = credentialStore.getCloudflareAccountId()?.trim().orEmpty()
            val cfToken = credentialStore.getCloudflareAiToken()?.trim().orEmpty()
            if (accountId.isNotEmpty() && cfToken.isNotEmpty()) {
                val chain = listOf(
                    modelOption.id,
                    ImageModelOption.FLUX_SCHNELL.id,
                    ImageModelOption.FLUX_KLEIN.id
                ).distinct()
                var lastErr = "Cloudflare Workers AI request failed."
                for ((idx, modelId) in chain.withIndex()) {
                    onStage(55 + idx * 15, if (idx == 0) "Refining details..." else "Switching to backup FLUX model...")
                    val directRes = runCatching {
                        callCloudflareDirect(accountId, cfToken, modelId, cleanPrompt, aspectRatio.width, aspectRatio.height, referenceImagePath)
                    }
                    if (directRes.isSuccess) {
                        onStage(94, "Finalizing high-res image...")
                        return@runCatching GeneratedImageResult(writeImageBytes(directRes.getOrThrow()), modelId)
                    } else {
                        lastErr = directRes.exceptionOrNull()?.localizedMessage ?: lastErr
                    }
                }
                error(lastErr)
            }

            val reason = buildString {
                append("No image backend configured. ")
                append("Add your Cloudflare Smart Proxy URL + Token OR your Cloudflare Account ID + Workers AI Token in Settings.")
                if (!proxyError.isNullOrBlank()) append(" (Last proxy error: $proxyError)")
            }
            error(reason)
        }
    }

    private suspend fun callCloudflareProxyWithRefresh(
        baseUrl: String,
        initialCredential: GatewayAuthCredential,
        prompt: String,
        modelId: String,
        width: Int,
        height: Int,
        referenceImagePath: String?
    ): Pair<ByteArray, String> {
        return try {
            callCloudflareProxy(
                baseUrl = baseUrl,
                clientToken = initialCredential.token,
                prompt = prompt,
                modelId = modelId,
                width = width,
                height = height,
                referenceImagePath = referenceImagePath
            )
        } catch (err: ProxyHttpException) {
            if (err.httpCode == 401 && initialCredential.authMode == SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT) {
                val refreshed = resolveGatewayCredential(forceRefresh = true)
                    ?: throw ProxyHttpException(401, "Firebase session expired — please sign in again.")
                callCloudflareProxy(
                    baseUrl = baseUrl,
                    clientToken = refreshed.token,
                    prompt = prompt,
                    modelId = modelId,
                    width = width,
                    height = height,
                    referenceImagePath = referenceImagePath
                )
            } else {
                throw err
            }
        }
    }

    private fun callCloudflareProxy(
        baseUrl: String,
        clientToken: String,
        prompt: String,
        modelId: String,
        width: Int,
        height: Int,
        referenceImagePath: String?
    ): Pair<ByteArray, String> {
        val payload = JSONObject()
            .put("prompt", prompt)
            .put("model", modelId)
            .put("width", width)
            .put("height", height)
            .put("steps", 4)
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
                throw ProxyHttpException(resp.code, "Proxy image error (HTTP ${resp.code}): $errMsg")
            }
            val json = JSONObject(raw)
            val b64 = json.optJSONArray("data")?.optJSONObject(0)?.optString("b64_json").orEmpty()
            if (b64.isBlank()) error("Proxy returned empty image data.")
            val usedModel = json.optString("model_used").ifBlank { modelId }
            val decodedBytes = Base64.decode(b64, Base64.DEFAULT)
            if (decodedBytes.isEmpty()) error("Proxy returned 0 decoded image bytes.")
            return decodedBytes to usedModel
        }
    }

    private fun callCloudflareDirect(
        accountId: String,
        apiToken: String,
        modelId: String,
        prompt: String,
        width: Int,
        height: Int,
        referenceImagePath: String? = null
    ): ByteArray {
        val url = "https://api.cloudflare.com/client/v4/accounts/$accountId/ai/run/$modelId"
        val alignedW = com.example.multimodal.image.ImageProviderRouter.alignMultipleOf16(width)
        val alignedH = com.example.multimodal.image.ImageProviderRouter.alignMultipleOf16(height)
        val refFile = referenceImagePath?.let { File(it) }?.takeIf { it.exists() && it.length() > 0L }
        val req = if (modelId.contains("flux-2", ignoreCase = true)) {
            com.example.multimodal.image.ImageProviderRouter.buildFlux2KleinMultipartRequest(
                url = url,
                apiToken = apiToken,
                prompt = prompt,
                width = alignedW,
                height = alignedH,
                referenceImageFile = refFile
            )
        } else {
            val payload = if (modelId.contains("flux-1-schnell", ignoreCase = true)) {
                JSONObject()
                    .put("prompt", prompt)
                    .put("steps", 4)
            } else {
                JSONObject()
                    .put("prompt", prompt)
                    .put("num_steps", 12)
                    .put("width", alignedW)
                    .put("height", alignedH)
            }
            Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $apiToken")
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
        }

        httpClient.newCall(req).execute().use { resp ->
            val contentType = resp.header("Content-Type").orEmpty().lowercase()
            if (!resp.isSuccessful) {
                val bodyErr = resp.body?.string().orEmpty().take(240)
                error("Cloudflare AI HTTP ${resp.code}: $bodyErr")
            }
            if (contentType.startsWith("image/")) {
                return resp.body?.bytes() ?: error("Empty image stream.")
            }
            val json = JSONObject(resp.body?.string().orEmpty())
            val b64 = json.optJSONObject("result")?.optString("image").orEmpty()
            if (b64.isBlank()) error("Cloudflare AI response missing base64 image.")
            return Base64.decode(b64, Base64.DEFAULT)
        }
    }

    private fun callGeminiImagen(
        prompt: String,
        aspectRatio: ImageAspectRatio,
        apiKey: String
    ): ByteArray {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-image:generateContent"
        val parts = org.json.JSONArray().put(JSONObject().put("text", prompt))
        val genConfig = JSONObject()
            .put("responseModalities", org.json.JSONArray().put("IMAGE").put("TEXT"))
            .put("imageConfig", JSONObject().put("aspectRatio", aspectRatio.label))
        val payload = JSONObject()
            .put("contents", org.json.JSONArray().put(JSONObject().put("parts", parts)))
            .put("generationConfig", genConfig)
        val req = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("Gemini Flash Image HTTP ${resp.code}: ${raw.take(200)}")
            return com.example.multimodal.image.ImageProviderRouter.extractGeminiGenerateContentImageBytes(raw)
        }
    }

    private fun writeImageBytes(bytes: ByteArray): File {
        require(bytes.isNotEmpty()) { "Generated image payload is empty (0 bytes)." }
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        require(opts.outWidth > 0 && opts.outHeight > 0) {
            "Corrupted or unreadable image payload (${opts.outWidth}x${opts.outHeight})."
        }
        val ext = com.example.multimodal.image.ImageProviderRouter.detectImageExtension(bytes)
        val outFile = File(MediaExportHelper.imagesDir(context), "img_${UUID.randomUUID()}.$ext")
        FileOutputStream(outFile).use { it.write(bytes) }
        return outFile
    }
}
