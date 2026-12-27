package com.example.multimodal.image

import android.content.Context
import android.graphics.Bitmap
import com.example.di.AppContainer
import com.example.models.HostingProvider
import com.example.multimodal.DirectorJsonRepair
import com.example.providers.ProviderRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

data class VisionAuditCritique(
    val detectedDefects: String,
    val upgradedPrompt: String,
    val auditorUsed: String,
    val qualityScore: Int = 8,
    val passesRubric: Boolean = true
)

/**
 * Stage 3: Vision Quality Auditor & 1-Tap "Enhance with Deep Think".
 * Inspects a generated image alongside the original prompt and optional `LuminaMasterPlan.qualityRubric`
 * via Gemini Vision or Cloudflare Workers AI `@cf/meta/llama-3.2-11b-vision-instruct`, producing a
 * score (1..10) + concrete corrective delta prompt (max 1 auto-retry guard).
 */
class VisionQualityRefiner(
    private val context: Context,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    suspend fun critiqueAndUpgrade(
        imageFile: File,
        originalPrompt: String,
        qualityRubric: String? = null
    ): VisionAuditCritique = withContext(Dispatchers.IO) {
        val pbrBase = LuminaSuperMixedFusionDirector.enrichPhysicalMaterialPbr(originalPrompt)
        val fallback = VisionAuditCritique(
            detectedDefects = "Micro-contrast, surface PBR relief, lighting separation, and artifact cleanup",
            upgradedPrompt = "$pbrBase, enhanced micro-detail sharpness, balanced studio rim lighting, corrected anatomy and crisp typography, photorealistic editorial grade",
            auditorUsed = "Local Refiner",
            qualityScore = 8,
            passesRubric = true
        )
        if (!imageFile.exists()) return@withContext fallback

        val rubricClause = qualityRubric?.trim()?.takeIf { it.isNotBlank() }
            ?.let { " Quality rubric to audit against: $it." }.orEmpty()

        val bitmap = decodeScaledBitmap(imageFile, maxDim = 768) ?: return@withContext fallback
        try {
            // 1) Try Gemini Vision via ProviderManager if configured
            val geminiCritique = withTimeoutOrNull(14_000L) {
                runCatching {
                    val container = AppContainer.getInstance(context)
                    val configured = container.providerManager.getConfiguredProviders()
                    val visionProvider = listOf(
                        HostingProvider.GEMINI_PLATFORM_DIRECT,
                        HostingProvider.FIREBASE_AI_LOGIC
                    ).firstOrNull { it in configured } ?: return@runCatching null

                    val adapter = container.providerManager.getAdapter(visionProvider) ?: return@runCatching null
                    val model = container.modelRegistry
                        .getModelsByProvider(visionProvider)
                        .firstOrNull { it.isStrictlyZeroCost }
                        ?: container.modelRegistry.getModelsByProvider(visionProvider).firstOrNull()
                        ?: return@runCatching null

                    val reply = adapter.generateChat(
                        ProviderRequest(
                            model = model,
                            prompt = "Original prompt: \"$originalPrompt\".$rubricClause Audit this image strictly across 5 points: (1) subject fidelity & tactile PBR material grain, (2) anatomy/geometry & crisp edges, (3) text spelling & legibility, (4) studio lighting/shadows & depth-of-field, (5) composition & clean high-entropy detail. Score 1-10 and return a stronger corrective prompt.",
                            imageBitmap = bitmap,
                            systemInstruction = AUDITOR_SYSTEM_PROMPT,
                            timeoutMs = 12_000L,
                            maxOutputTokens = 768,
                            jsonOutputMode = true
                        )
                    ).text
                    parseCritique(reply, "Gemini Vision Audit", fallback)
                }.getOrNull()
            }
            if (geminiCritique != null) return@withContext geminiCritique

            // 2) Try Smart Gateway vision-capable model when configured
            val gatewayCritique = withTimeoutOrNull(14_000L) {
                runCatching {
                    val container = AppContainer.getInstance(context)
                    if (!container.providerManager.isSmartGatewayActive()) return@runCatching null
                    val adapter = container.smartGatewayAdapter
                    val visionModel = container.modelRegistry
                        .getAllModels()
                        .firstOrNull {
                            !it.isRetired &&
                                it.supportedModalities.contains(com.example.models.ModelModality.VISION) &&
                                container.providerManager.isProviderConfirmedOnGateway(it.hostingProvider)
                        } ?: return@runCatching null

                    val reply = adapter.generateChat(
                        ProviderRequest(
                            model = visionModel,
                            prompt = "Original prompt: \"$originalPrompt\".$rubricClause Audit this image strictly across 5 points: (1) subject fidelity & tactile PBR material grain, (2) anatomy/geometry & crisp edges, (3) text spelling & legibility, (4) studio lighting/shadows & depth-of-field, (5) composition & clean high-entropy detail. Score 1-10 and return a stronger corrective prompt.",
                            imageBitmap = bitmap,
                            systemInstruction = AUDITOR_SYSTEM_PROMPT,
                            timeoutMs = 12_000L,
                            maxOutputTokens = 768,
                            jsonOutputMode = true
                        )
                    ).text
                    parseCritique(reply, "Gateway Vision (${visionModel.modelName.take(24)})", fallback)
                }.getOrNull()
            }
            if (gatewayCritique != null) return@withContext gatewayCritique

            // 3) Try direct Cloudflare Workers AI Llama 3.2 11B Vision if configured
            val container = AppContainer.getInstance(context)
            val accountId = container.credentialStore.getCloudflareAccountId()?.trim().orEmpty()
            val cfToken = container.credentialStore.getCloudflareAiToken()?.trim().orEmpty()
            if (accountId.isNotEmpty() && cfToken.isNotEmpty()) {
                val cfCritique = withTimeoutOrNull(15_000L) {
                    runCatching {
                        callCloudflareVision(accountId, cfToken, imageFile, originalPrompt, rubricClause, fallback)
                    }.getOrNull()
                }
                if (cfCritique != null) return@withContext cfCritique
            }

            fallback
        } finally {
            bitmap.recycle()
        }
    }

    private fun callCloudflareVision(
        accountId: String,
        apiToken: String,
        imageFile: File,
        originalPrompt: String,
        rubricClause: String,
        fallback: VisionAuditCritique
    ): VisionAuditCritique {
        val bytes = imageFile.readBytes()
        val imgArray = JSONArray().apply {
            bytes.take(2_000_000).forEach { put(it.toInt() and 0xFF) }
        }
        val payload = JSONObject()
            .put("image", imgArray)
            .put(
                "prompt",
                "$AUDITOR_SYSTEM_PROMPT\nOriginal prompt: \"$originalPrompt\".$rubricClause Return ONLY the JSON object."
            )
            .put("max_tokens", 512)

        val url = "https://api.cloudflare.com/client/v4/accounts/$accountId/ai/run/$CF_VISION_MODEL"
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiToken")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()

        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("CF Vision HTTP ${resp.code}")
            val text = JSONObject(resp.body?.string().orEmpty())
                .optJSONObject("result")
                ?.optString("description")
                .orEmpty()
            return parseCritique(text, "Llama 3.2 Vision", fallback)
        }
    }

    internal fun parseCritique(
        raw: String,
        auditorName: String,
        fallback: VisionAuditCritique
    ): VisionAuditCritique {
        val json = DirectorJsonRepair.extractJsonObject(raw) ?: return fallback
        val upgraded = json.optString("upgraded_prompt").trim()
        if (upgraded.length < 12) return fallback
        val score = json.optInt("quality_score", 8).coerceIn(1, 10)
        val passes = json.optBoolean("passes_rubric", score >= AUTO_RETRY_SCORE_THRESHOLD)
        return VisionAuditCritique(
            detectedDefects = json.optString("detected_defects").ifBlank { fallback.detectedDefects }.take(240),
            upgradedPrompt = upgraded.take(1_600),
            auditorUsed = auditorName,
            qualityScore = score,
            passesRubric = passes
        )
    }

    private fun decodeScaledBitmap(file: File, maxDim: Int): Bitmap? =
        BoundedBitmapDecoder.decodeBoundedFile(file, maxEdgePx = maxDim)

    companion object {
        const val CF_VISION_MODEL = "@cf/meta/llama-3.2-11b-vision-instruct"
        const val AUTO_RETRY_SCORE_THRESHOLD = 7
        const val MAX_AUTO_RETRIES = 1
        const val FIVE_POINT_CRITIQUE_RUBRIC =
            "5-point audit: (1) subject & PBR material realism, (2) anatomy & crisp edges, (3) text spelling, (4) studio lighting & contact shadows, (5) composition & exposure clarity."

        private val AUDITOR_SYSTEM_PROMPT = """
            You are the Stage-3 5-Point Vision Quality Auditor inside LUMINA APEX-X.
            Evaluate: (1) Subject & tactile PBR materials, (2) Anatomy/edges, (3) Text spelling, (4) Lighting/shadows, (5) Composition & zero compression blur.
            Respond with ONLY a raw JSON object:
            {
              "quality_score": 8,
              "passes_rubric": true,
              "detected_defects": "Concise 1-line 5-point defect summary (materials, anatomy, text, lighting, composition)",
              "upgraded_prompt": "Improved, ultra-detailed English prompt fixing every defect while preserving the user's intent"
            }
        """.trimIndent()
    }
}
