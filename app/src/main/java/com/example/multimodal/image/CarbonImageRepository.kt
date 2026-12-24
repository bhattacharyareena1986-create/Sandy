package com.example.multimodal.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Base64
import com.example.BuildConfig
import com.example.fusion.CarbonThinkingTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Android Gateway client repository for Carbon Fusion Image Intelligence endpoints:
 *  - GET  /v1/image/providers
 *  - POST /v1/image/plan
 *  - POST /v1/image/generate
 *  - POST /v1/image/edit
 *  - POST /v1/image/evaluate
 * Also provides local Android Canvas crisp typography fallback overlay when non-Latin text drifts.
 */
class CarbonImageRepository(
    private val context: Context,
    private val gatewayBaseUrlProvider: () -> String,
    private val authCredentialProvider: suspend (forceRefresh: Boolean) -> String?,
    val projectStore: CarbonImageProjectStore,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .build()
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val _providersFlow = MutableStateFlow<CarbonImageProvidersSnapshot?>(null)
    val providersFlow: StateFlow<CarbonImageProvidersSnapshot?> = _providersFlow.asStateFlow()

    suspend fun fetchProviders(): Result<CarbonImageProvidersSnapshot> = withContext(Dispatchers.IO) {
        runCatching {
            val raw = executeAuthedRequest(method = "GET", path = "/v1/image/providers", body = null)
            CarbonImageProvidersSnapshot.fromJson(JSONObject(raw)).also {
                _providersFlow.value = it
            }
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun planImage(
        prompt: String,
        thinkingMode: VisualThinkingMode,
        routingMode: CarbonImageRoutingMode,
        aspectRatio: String,
        resolution: String,
        outputFormat: String,
        background: String,
        numberOfImages: Int,
        exactText: String? = null,
        references: List<CarbonImageReference> = emptyList(),
        thinkingTier: CarbonThinkingTier? = null
    ): Result<CarbonImagePlanResult> = withContext(Dispatchers.IO) {
        runCatching {
            val resolvedTier = thinkingTier ?: CarbonThinkingTier.fromLegacyVisualMode(thinkingMode)
            val payload = JSONObject().apply {
                put("prompt", prompt)
                put("thinking_mode", thinkingMode.wireName)
                put("thinking_tier", resolvedTier.wireId)
                put("routing_mode", routingMode.wireName)
                put("aspect_ratio", aspectRatio)
                put("resolution", resolution)
                put("output_format", outputFormat)
                put("background", background)
                put("number_of_images", numberOfImages.coerceIn(1, 10))
                if (!exactText.isNullOrBlank()) put("exact_text", exactText)
                if (references.isNotEmpty()) {
                    put("references", JSONArray().apply { references.forEach { put(it.toRequestJson()) } })
                }
            }
            val raw = executeAuthedRequest(method = "POST", path = "/v1/image/plan", body = payload)
            val root = JSONObject(raw)
            val bp = CarbonImageBlueprint.fromJson(root.getJSONObject("blueprint"))
            val costArr = root.optJSONArray("cost_matrix") ?: JSONArray()
            val costs = buildList {
                for (i in 0 until costArr.length()) {
                    costArr.optJSONObject(i)?.let { add(CarbonImageCostEstimate.fromJson(it)) }
                }
            }
            val rankedArr = root.optJSONArray("ranked_providers") ?: JSONArray()
            val warnings = mutableListOf<String>()
            val topRec = root.optString("recommended_provider").ifBlank { null }
            for (i in 0 until rankedArr.length()) {
                val r = rankedArr.optJSONObject(i) ?: continue
                if (r.optString("provider") == topRec || routingMode.wireName.contains(r.optString("provider"))) {
                    warnings.addAll(r.optJSONArray("requirement_warnings").toStrings())
                    break
                }
            }
            CarbonImagePlanResult(
                tier0FreeAvailable = root.optBoolean("tier_0_free_available", true),
                recommendedProvider = topRec,
                blueprint = bp,
                costMatrix = costs,
                requirementWarnings = warnings.distinct(),
                zeroSpendNotice = root.optString("zero_spend_notice")
            )
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun generateImage(
        prompt: String,
        thinkingMode: VisualThinkingMode,
        routingMode: CarbonImageRoutingMode,
        aspectRatio: String,
        resolution: String,
        outputFormat: String,
        background: String,
        numberOfImages: Int,
        complexity: String = "medium",
        quality: String = "high",
        exactText: String? = null,
        references: List<CarbonImageReference> = emptyList(),
        blueprintRawJson: String? = null,
        confirmPaidRender: Boolean = false,
        maxApprovedCostUsd: Double? = null,
        thinkingTier: CarbonThinkingTier? = null
    ): Result<CarbonImageGenerateResult> = withContext(Dispatchers.IO) {
        runCatching {
            val resolvedTier = thinkingTier ?: CarbonThinkingTier.fromLegacyVisualMode(thinkingMode)
            val payload = JSONObject().apply {
                put("prompt", prompt)
                put("thinking_mode", thinkingMode.wireName)
                put("thinking_tier", resolvedTier.wireId)
                put("routing_mode", routingMode.wireName)
                put("aspect_ratio", aspectRatio)
                put("resolution", resolution)
                put("output_format", outputFormat)
                put("background", background)
                put("number_of_images", numberOfImages.coerceIn(1, 10))
                put("complexity", complexity)
                put("quality", quality)
                if (!exactText.isNullOrBlank()) put("exact_text", exactText)
                if (confirmPaidRender) put("confirmPaidRender", true)
                if (maxApprovedCostUsd != null) put("maxApprovedCostUsd", maxApprovedCostUsd)
                if (references.isNotEmpty()) {
                    put("references", JSONArray().apply { references.forEach { put(it.toRequestJson()) } })
                }
                if (!blueprintRawJson.isNullOrBlank()) {
                    runCatching { JSONObject(blueprintRawJson) }.getOrNull()?.let { put("blueprint", it) }
                }
            }
            val raw = executeAuthedRequest(method = "POST", path = "/v1/image/generate", body = payload)
            parseAndSaveArtifacts(JSONObject(raw))
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun editImage(
        prompt: String,
        operation: String,
        provider: String?,
        routingMode: CarbonImageRoutingMode,
        baseImageFile: File,
        maskImageFile: File? = null,
        outputFormat: String = "png",
        resolution: String = "1K",
        background: String = "opaque",
        confirmPaidRender: Boolean = false,
        maxApprovedCostUsd: Double? = null
    ): Result<CarbonImageGenerateResult> = withContext(Dispatchers.IO) {
        runCatching {
            val baseB64 = encodeFileToBase64(baseImageFile)
                ?: throw IllegalStateException("Base image could not be read.")
            val maskB64 = maskImageFile?.let { encodeFileToBase64(it) }
            val payload = JSONObject().apply {
                put("prompt", prompt)
                put("operation", operation)
                if (!provider.isNullOrBlank()) put("provider", provider)
                put("routing_mode", routingMode.wireName)
                put("base_image_base64", baseB64)
                if (!maskB64.isNullOrBlank()) put("mask_image_base64", maskB64)
                put("output_format", outputFormat)
                put("resolution", resolution)
                put("background", background)
                if (confirmPaidRender) put("confirmPaidRender", true)
                if (maxApprovedCostUsd != null) put("maxApprovedCostUsd", maxApprovedCostUsd)
            }
            val raw = executeAuthedRequest(method = "POST", path = "/v1/image/edit", body = payload)
            parseAndSaveArtifacts(JSONObject(raw))
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun evaluateImage(
        originalPrompt: String,
        imageFile: File,
        exactText: String? = null,
        expectTransparent: Boolean = false,
        svgText: String? = null
    ): Result<CarbonImageQaReport> = withContext(Dispatchers.IO) {
        runCatching {
            val b64 = if (imageFile.exists() && svgText.isNullOrBlank()) encodeScaledBase64(imageFile, 768) else null
            val payload = JSONObject().apply {
                put("original_prompt", originalPrompt)
                if (!exactText.isNullOrBlank()) put("exact_text", exactText)
                put("expect_transparent", expectTransparent)
                if (!b64.isNullOrBlank()) put("image_base64", b64)
                if (!svgText.isNullOrBlank()) put("svg_text", svgText)
            }
            val raw = executeAuthedRequest(method = "POST", path = "/v1/image/evaluate", body = payload)
            CarbonImageQaReport.fromJson(JSONObject(raw))
        }.onFailure { if (it is CancellationException) throw it }
    }

    /**
     * Local Android Canvas Non-Latin Script Overlay Fallback: renders clean sharp Unicode text
     * onto the generated image top/bottom safe zone so Bengali / Hindi / Arabic posters are 100% legible.
     */
    fun renderCrispTextOverlayBitmap(sourceFile: File, exactText: String): File? {
        if (!sourceFile.exists() || exactText.isBlank()) return null
        val src = BitmapFactory.decodeFile(sourceFile.absolutePath)?.copy(Bitmap.Config.ARGB_8888, true) ?: return null
        return try {
            val canvas = Canvas(src)
            val padX = (src.width * 0.08f)
            val textWidth = (src.width - padX * 2).toInt().coerceAtLeast(120)
            val textSizePx = (src.width / 14f).coerceIn(28f, 128f)
            val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                this.textSize = textSizePx
                isFakeBoldText = true
                setShadowLayer(8f, 0f, 3f, Color.argb(210, 0, 0, 0))
            }
            val layout = StaticLayout.Builder
                .obtain(exactText, 0, exactText.length, textPaint, textWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .build()
            val bandHeight = (layout.height + src.height * 0.06f).toFloat()
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(145, 10, 12, 20)
            }
            canvas.drawRect(0f, 0f, src.width.toFloat(), bandHeight, bgPaint)
            canvas.save()
            canvas.translate(padX, src.height * 0.025f)
            layout.draw(canvas)
            canvas.restore()

            val outFile = File(projectStore.assetsDir(), "carbon_overlay_${System.currentTimeMillis()}.png")
            FileOutputStream(outFile).use { fos ->
                src.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }
            outFile
        } finally {
            src.recycle()
        }
    }

    fun encodeScaledBase64(file: File, maxDim: Int = 1024): String? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0) return encodeFileToBase64(file)
        var sample = 1
        while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) sample *= 2
        val bmp = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return encodeFileToBase64(file)
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 95, baos)
        bmp.recycle()
        Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }.getOrNull()

    private fun encodeFileToBase64(file: File): String? = runCatching {
        if (!file.exists()) return null
        Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
    }.getOrNull()

    private fun parseAndSaveArtifacts(root: JSONObject): CarbonImageGenerateResult {
        val provider = root.optString("provider", "cloudflare_flux")
        val modelId = root.optString("model_id", "flux")
        val tier = root.optString("tier", "tier_0_free")
        val costUsd = root.optDouble("estimated_cost_usd", 0.0)
        val warnings = root.optJSONArray("requirement_warnings").toStrings()
        val bp = root.optJSONObject("blueprint")?.let { CarbonImageBlueprint.fromJson(it) }
        val arr = root.optJSONArray("artifacts") ?: JSONArray()
        val saved = mutableListOf<CarbonImageSavedArtifact>()

        val ts = System.currentTimeMillis()
        for (i in 0 until arr.length()) {
            val a = arr.optJSONObject(i) ?: continue
            val mime = a.optString("mime_type", "image/png")
            val b64 = a.optString("b64_json").trim()
            val svgText = a.optString("svg_text").trim()
            val layerRole = a.optString("layer_role").ifBlank { null }
            val retentionWarn = a.optString("retention_warning").ifBlank { null }

            if (svgText.isNotBlank()) {
                val svgFile = File(projectStore.assetsDir(), "carbon_${ts}_${i}.svg")
                svgFile.writeText(svgText)
                saved.add(
                    CarbonImageSavedArtifact(
                        localPath = svgFile.absolutePath,
                        mimeType = "image/svg+xml",
                        isSvg = true,
                        svgPath = svgFile.absolutePath,
                        layerRole = layerRole,
                        retentionWarning = retentionWarn
                    )
                )
            } else if (b64.isNotBlank()) {
                val ext = when {
                    mime.contains("jpeg") -> "jpg"
                    mime.contains("webp") -> "webp"
                    mime.contains("gif") -> "gif"
                    else -> "png"
                }
                val bytes = Base64.decode(b64.substringAfter("base64,", b64), Base64.DEFAULT)
                val imgFile = File(projectStore.assetsDir(), "carbon_${ts}_${i}_${UUID.randomUUID().toString().take(6)}.$ext")
                imgFile.writeBytes(bytes)
                saved.add(
                    CarbonImageSavedArtifact(
                        localPath = imgFile.absolutePath,
                        mimeType = mime,
                        isSvg = false,
                        layerRole = layerRole,
                        retentionWarning = retentionWarn
                    )
                )
            }
        }
        return CarbonImageGenerateResult(
            provider = provider,
            modelId = modelId,
            tier = tier,
            estimatedCostUsd = costUsd,
            requirementWarnings = warnings,
            blueprint = bp,
            savedArtifacts = saved
        )
    }

    private suspend fun executeAuthedRequest(
        method: String,
        path: String,
        body: JSONObject?
    ): String {
        val baseUrl = gatewayBaseUrlProvider().trim().trimEnd('/')
        if (baseUrl.isEmpty()) throw IllegalStateException("Smart Gateway URL not configured.")
        var token = authCredentialProvider(false)
            ?: throw IllegalStateException("Sign in with Google or configure Gateway token first.")

        for (attempt in 0..1) {
            val reqBuilder = Request.Builder()
                .url("$baseUrl$path")
                .header("Authorization", "Bearer $token")
                .header("X-App-Package", BuildConfig.APPLICATION_ID)
            if (method == "GET") {
                reqBuilder.get()
            } else {
                reqBuilder.post((body?.toString() ?: "{}").toRequestBody(jsonMedia))
            }
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (resp.code == 401 && attempt == 0) {
                    token = authCredentialProvider(true) ?: break
                    return@use
                }
                if (resp.code == 402) {
                    val obj = runCatching { JSONObject(text) }.getOrNull()
                    val errObj = obj?.optJSONObject("error")
                    val costEst = errObj?.optJSONObject("cost_breakdown")?.let { CarbonImageCostEstimate.fromJson(it) }
                    val estUsd = errObj?.optDouble("estimated_cost_usd", costEst?.estimatedCostUsd ?: 0.0) ?: 0.0
                    val msg = errObj?.optString("message").orEmpty().ifBlank { "Paid render confirmation required." }
                    throw CarbonImageBillingGuardException(estUsd, costEst, msg)
                }
                if (!resp.isSuccessful) {
                    val errMsg = runCatching {
                        JSONObject(text).optJSONObject("error")?.optString("message")
                    }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Gateway HTTP ${resp.code}: ${text.take(220)}"
                    throw IllegalStateException(errMsg)
                }
                return text
            }
        }
        throw IllegalStateException("Gateway authentication failed.")
    }
}
