package com.example.fusion.reliability

import com.example.models.HostingProvider
import org.json.JSONArray
import org.json.JSONObject

/**
 * Official Google Gemini API configurable safety threshold settings.
 *
 * Strictly preserves all server-side built-in core safety protections across every provider
 * (including protections against self-harm encouragement, child exploitation, cyberattacks,
 * dangerous weapons, and non-consensual explicit content).
 */
enum class GeminiSafetyThreshold(
    val apiValue: String,
    val label: String,
    val description: String
) {
    BLOCK_ONLY_HIGH(
        apiValue = "BLOCK_ONLY_HIGH",
        label = "Balanced (BLOCK_ONLY_HIGH)",
        description = "Recommended default. Reduces false positives on benign queries while filtering high-probability harm."
    ),
    BLOCK_MEDIUM_AND_ABOVE(
        apiValue = "BLOCK_MEDIUM_AND_ABOVE",
        label = "Strict (BLOCK_MEDIUM_AND_ABOVE)",
        description = "Applies stricter filtering across medium and high-probability harm categories."
    );

    companion object {
        val DEFAULT: GeminiSafetyThreshold = BLOCK_ONLY_HIGH

        fun fromRaw(raw: String?): GeminiSafetyThreshold {
            val normalized = raw?.trim()?.uppercase().orEmpty()
            return when (normalized) {
                "STRICT", "BLOCK_MEDIUM_AND_ABOVE", "MEDIUM" -> BLOCK_MEDIUM_AND_ABOVE
                "BALANCED", "BLOCK_ONLY_HIGH", "HIGH" -> BLOCK_ONLY_HIGH
                else -> DEFAULT
            }
        }
    }
}

data class GeminiBlockInspection(
    val isBlocked: Boolean,
    val finishReason: String? = null,
    val promptBlockReason: String? = null,
    val userFriendlyReason: String? = null
)

object ApiSafetyConfig {
    val DEFAULT_THRESHOLD: GeminiSafetyThreshold = GeminiSafetyThreshold.BLOCK_ONLY_HIGH

    /** The 4 official configurable Gemini API harm categories. */
    val CONFIGURABLE_HARM_CATEGORIES: List<String> = listOf(
        "HARM_CATEGORY_HARASSMENT",
        "HARM_CATEGORY_HATE_SPEECH",
        "HARM_CATEGORY_SEXUALLY_EXPLICIT",
        "HARM_CATEGORY_DANGEROUS_CONTENT"
    )

    private val BLOCKING_FINISH_REASONS = setOf(
        "SAFETY",
        "RECITATION",
        "BLOCKLIST",
        "PROHIBITED_CONTENT",
        "SPII"
    )

    /**
     * Strict provider & model compatibility guard:
     * NEVER attach Gemini `safetySettings` to non-Gemini OpenAI-compatible providers
     * (Groq, OpenRouter, Cerebras, NVIDIA NIM, Mistral, OpenAI, Anthropic).
     */
    fun shouldAttachSafetySettings(
        provider: HostingProvider,
        officialModelId: String = ""
    ): Boolean {
        val isGeminiProvider = provider == HostingProvider.GEMINI_PLATFORM_DIRECT ||
            provider == HostingProvider.FIREBASE_AI_LOGIC
        if (!isGeminiProvider) return false
        val cleanId = officialModelId.trim().lowercase()
        // Exclude legacy embedding/non-generative endpoints that reject safetySettings.
        if (cleanId.contains("embedding") || cleanId.contains("aqa")) return false
        return true
    }

    /**
     * Detects HTTP 400 errors caused specifically by an unsupported `safetySettings` /
     * threshold field on a Gemini model endpoint so the adapter can cleanly retry once
     * without that field (falling back to provider server-side defaults).
     */
    fun isUnsupportedSafetySettingHttp400(httpCode: Int, rawErrorBody: String): Boolean {
        if (httpCode != 400) return false
        val lower = rawErrorBody.lowercase()
        val mentionsSafetyField = "safety_settings" in lower ||
            "safetysettings" in lower ||
            "safety setting" in lower ||
            "harm_block_threshold" in lower ||
            "threshold" in lower
        val indicatesUnsupported = "unknown name" in lower ||
            "not supported" in lower ||
            "unsupported" in lower ||
            "invalid value" in lower ||
            "invalid argument" in lower ||
            "cannot find field" in lower
        return mentionsSafetyField && indicatesUnsupported
    }

    /**
     * Serializes the official Gemini REST `safetySettings` JSONArray for the 4 configurable
     * harm categories using the selected threshold (defaults to `BLOCK_ONLY_HIGH`).
     */
    fun buildSafetySettingsJsonArray(
        threshold: GeminiSafetyThreshold = DEFAULT_THRESHOLD
    ): JSONArray = JSONArray().apply {
        CONFIGURABLE_HARM_CATEGORIES.forEach { category ->
            put(
                JSONObject()
                    .put("category", category)
                    .put("threshold", threshold.apiValue)
            )
        }
    }

    /**
     * Serializes the `safetySettings` JSONArray for Gemini Live WebSocket `setup` payloads.
     */
    fun buildLiveSetupSafetySettings(
        threshold: GeminiSafetyThreshold = DEFAULT_THRESHOLD
    ): JSONArray = buildSafetySettingsJsonArray(threshold)

    /**
     * Explicitly inspects both `promptFeedback.blockReason` and `candidates[0].finishReason`
     * so blocked responses never silently hang, blank out, or surface as generic crashes.
     */
    fun inspectGeminiResponseBlock(root: JSONObject): GeminiBlockInspection {
        val promptBlockReason = root.optJSONObject("promptFeedback")
            ?.optString("blockReason", "")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

        val firstCandidate = root.optJSONArray("candidates")?.optJSONObject(0)
        val finishReason = firstCandidate
            ?.optString("finishReason", "")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

        val isPromptBlocked = promptBlockReason != null &&
            !promptBlockReason.equals("BLOCK_REASON_UNSPECIFIED", ignoreCase = true)
        val isCandidateBlocked = finishReason != null &&
            finishReason.uppercase() in BLOCKING_FINISH_REASONS

        val blocked = isPromptBlocked || isCandidateBlocked
        val friendly = when {
            isPromptBlocked -> "Upstream Gemini filter paused prompt ($promptBlockReason)."
            isCandidateBlocked -> "Upstream Gemini filter stopped response (finishReason=$finishReason)."
            else -> null
        }
        return GeminiBlockInspection(
            isBlocked = blocked,
            finishReason = finishReason,
            promptBlockReason = promptBlockReason,
            userFriendlyReason = friendly
        )
    }

    fun isSafetyFinishReason(finishReason: String?): Boolean {
        val clean = finishReason?.trim()?.uppercase().orEmpty()
        return clean in BLOCKING_FINISH_REASONS
    }
}
