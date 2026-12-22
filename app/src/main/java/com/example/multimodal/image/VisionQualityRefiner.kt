package com.example.multimodal.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.example.di.AppContainer
import com.example.models.HostingProvider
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
    val auditorUsed: String
)

/**
 * Stage 3: Vision Quality Auditor & 1-Tap "Enhance with Deep Think".
 * Inspects a generated image alongside the original prompt via Gemini Free Vision or
 * Cloudflare Workers AI `@cf/meta/llama-3.2-11b-vision-instruct` and produces a sharper
 * corrective prompt for immediate regeneration.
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
        originalPrompt: String
    ): VisionAuditCritique = withContext(Dispatchers.IO) {
        val fallback = VisionAuditCritique(
            detectedDefects = "General micro-contrast and lighting refinement",
            upgradedPrompt = "$originalPrompt, enhanced micro-detail sharpness, balanced studio rim lighting, corrected anatomy and crisp typography, photorealistic editorial grade",
            auditorUsed = "Local Refiner"
        )
        if (!imageFile.exists()) return@withContext fallback

        val bitmap = decodeScaledBitmap(imageFile, maxDim = 768) ?: return@withContext fallback
        try {
            // 1) Try Gemini Free Vision via ProviderManager if configured
            val geminiCritique = withTimeoutOrNull(12_000L) {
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
                        .firstOrNull { it.isStrictlyZeroCost } ?: return@runCatching null

                    val reply = adapter.generateChat(
                        ProviderRequest(
                            model = model,
                            prompt = "Original prompt: \"$originalPrompt\". Audit this image for visual defects, anatomy, text spelling, lighting, and framing, then return a stronger corrective image prompt.",
                            imageBitmap = bitmap,
                            systemInstruction = AUDITOR_SYSTEM_PROMPT,
                            timeoutMs = 11_000L,
                            jsonOutputMode = true
                        )
                    ).text
                    parseCritique(reply, "Gemini Free Vision", fallback)
                }.getOrNull()
            }
            if (geminiCritique != null) return@withContext geminiCritique

            // 2) Try direct Cloudflare Workers AI Llama 3.2 11B Vision if configured
            val container = AppContainer.getInstance(context)
            val accountId = container.credentialStore.getCloudflareAccountId()?.trim().orEmpty()
            val cfToken = container.credentialStore.getCloudflareAiToken()?.trim().orEmpty()
            if (accountId.isNotEmpty() && cfToken.isNotEmpty()) {
                val cfCritique = withTimeoutOrNull(15_000L) {
                    runCatching {
                        callCloudflareVision(accountId, cfToken, imageFile, originalPrompt, fallback)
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
                "$AUDITOR_SYSTEM_PROMPT\nOriginal prompt: \"$originalPrompt\". Return ONLY the JSON object."
            )
            .put("max_tokens", 320)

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

    private fun parseCritique(
        raw: String,
        auditorName: String,
        fallback: VisionAuditCritique
    ): VisionAuditCritique = runCatching {
        val body = raw
            .substringAfter("{", "")
            .let { if (it.isNotEmpty()) "{$it" else raw }
            .substringBeforeLast("}", "")
            .let { if (it.isNotEmpty()) "$it}" else raw }
        val json = JSONObject(body)
        val upgraded = json.optString("upgraded_prompt").trim()
        if (upgraded.length < 12) return fallback
        VisionAuditCritique(
            detectedDefects = json.optString("detected_defects").ifBlank { fallback.detectedDefects }.take(220),
            upgradedPrompt = upgraded.take(1_400),
            auditorUsed = auditorName
        )
    }.getOrElse { fallback }

    private fun decodeScaledBitmap(file: File, maxDim: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) sample *= 2
        BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()

    companion object {
        const val CF_VISION_MODEL = "@cf/meta/llama-3.2-11b-vision-instruct"

        private val AUDITOR_SYSTEM_PROMPT = """
            You are the Stage-3 Vision Quality Auditor inside LUMINA APEX-X.
            Inspect the generated image and respond with ONLY a raw JSON object:
            {
              "detected_defects": "Concise 1-line summary of issues (anatomy, text, lighting, composition)",
              "upgraded_prompt": "Improved, ultra-detailed English prompt fixing every defect while preserving the user's intent"
            }
        """.trimIndent()
    }
}
