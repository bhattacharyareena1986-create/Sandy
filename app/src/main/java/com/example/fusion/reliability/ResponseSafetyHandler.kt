package com.example.fusion.reliability

import org.json.JSONObject

/**
 * Module C — Deterministic Upstream Block & Error Recovery Handler.
 *
 * Inspects both Gemini REST/SDK/WebSocket responses (`promptFeedback.blockReason`,
 * `candidates[0].finishReason`, HTTP 400 error bodies) and OpenAI-compatible responses
 * (`choices[0].finish_reason == "content_filter"` from OpenRouter, Groq, Mistral,
 * Cerebras, and NVIDIA NIM).
 *
 * Anti-Loop Guarantee:
 * - Never triggers automatic retry loops on `SAFETY`, `PROHIBITED_CONTENT`, `BLOCKLIST`,
 *   `RECITATION`, `SPII`, `CONTENT_FILTER`, or non-recoverable HTTP 400 errors.
 * - Retries apply strictly to transient network / HTTP 429 / 5xx errors with bounded
 *   exponential backoff.
 */
enum class ResponseBlockKind {
    NONE,
    SAFETY,
    PROHIBITED_CONTENT,
    BLOCKLIST,
    RECITATION,
    SPII,
    CONTENT_FILTER,
    HTTP_400_INVALID_REQUEST
}

data class ResponseSafetyInspection(
    val blockKind: ResponseBlockKind,
    val rawReason: String? = null,
    val shouldRetry: Boolean = false,
    val localizedNotice: String? = null
) {
    val isBlocked: Boolean
        get() = blockKind != ResponseBlockKind.NONE &&
            blockKind != ResponseBlockKind.HTTP_400_INVALID_REQUEST
}

object ResponseSafetyHandler {

    const val MAX_TRANSIENT_RETRIES = 2
    private const val BASE_BACKOFF_MS = 400L

    private val NON_RETRYABLE_BLOCK_KINDS = setOf(
        ResponseBlockKind.SAFETY,
        ResponseBlockKind.PROHIBITED_CONTENT,
        ResponseBlockKind.BLOCKLIST,
        ResponseBlockKind.RECITATION,
        ResponseBlockKind.SPII,
        ResponseBlockKind.CONTENT_FILTER,
        ResponseBlockKind.HTTP_400_INVALID_REQUEST
    )

    /**
     * Parses a Gemini JSON response chunk/body safely without throwing on null/missing fields.
     */
    fun inspectGeminiResponse(
        root: JSONObject,
        languageHint: String = "en"
    ): ResponseSafetyInspection {
        val inspection = ApiSafetyConfig.inspectGeminiResponseBlock(root)
        val promptReason = inspection.promptBlockReason?.uppercase()
        val finishReason = inspection.finishReason?.uppercase()

        val kind = when {
            promptReason != null && promptReason != "BLOCK_REASON_UNSPECIFIED" ->
                mapReasonToKind(promptReason)
            finishReason != null && ApiSafetyConfig.isSafetyFinishReason(finishReason) ->
                mapReasonToKind(finishReason)
            else -> ResponseBlockKind.NONE
        }
        val rawReason = if (kind != ResponseBlockKind.NONE) {
            inspection.promptBlockReason ?: inspection.finishReason
        } else {
            null
        }
        return ResponseSafetyInspection(
            blockKind = kind,
            rawReason = rawReason,
            shouldRetry = false,
            localizedNotice = if (kind != ResponseBlockKind.NONE) {
                buildLocalizedNotice(kind, languageHint)
            } else {
                null
            }
        )
    }

    /**
     * Parses an OpenAI-compatible JSON chunk or unary response (`choices[0].finish_reason`)
     * safely without throwing on missing fields.
     */
    fun inspectOpenAiChoiceFinishReason(
        finishReason: String?,
        languageHint: String = "en"
    ): ResponseSafetyInspection {
        val clean = finishReason?.trim()?.lowercase().orEmpty()
        val kind = if (clean == "content_filter") {
            ResponseBlockKind.CONTENT_FILTER
        } else {
            ResponseBlockKind.NONE
        }
        return ResponseSafetyInspection(
            blockKind = kind,
            rawReason = if (kind != ResponseBlockKind.NONE) finishReason?.trim() else null,
            shouldRetry = false,
            localizedNotice = if (kind != ResponseBlockKind.NONE) {
                buildLocalizedNotice(kind, languageHint)
            } else {
                null
            }
        )
    }

    /**
     * Parses an OpenAI-compatible full JSON object (`choices[0].finish_reason`) safely.
     */
    fun inspectOpenAiResponse(
        root: JSONObject,
        languageHint: String = "en"
    ): ResponseSafetyInspection {
        val finishReason = root.optJSONArray("choices")
            ?.optJSONObject(0)
            ?.optString("finish_reason", "")
        return inspectOpenAiChoiceFinishReason(finishReason, languageHint)
    }

    /**
     * Inspects an HTTP error response (specifically HTTP 400 vs. transient 429/5xx).
     */
    fun inspectHttpError(
        httpCode: Int,
        rawErrorBody: String,
        languageHint: String = "en"
    ): ResponseSafetyInspection {
        val lower = rawErrorBody.lowercase()
        val mentionsSafetyBlock = "safety" in lower && ("block" in lower || "filter" in lower || "policy" in lower)
        return when {
            httpCode == 400 && mentionsSafetyBlock -> ResponseSafetyInspection(
                blockKind = ResponseBlockKind.SAFETY,
                rawReason = "HTTP_400_SAFETY",
                shouldRetry = false,
                localizedNotice = buildLocalizedNotice(ResponseBlockKind.SAFETY, languageHint)
            )
            httpCode == 400 -> ResponseSafetyInspection(
                blockKind = ResponseBlockKind.HTTP_400_INVALID_REQUEST,
                rawReason = "HTTP_400",
                shouldRetry = false,
                localizedNotice = buildLocalizedHttp400Notice(languageHint)
            )
            else -> ResponseSafetyInspection(
                blockKind = ResponseBlockKind.NONE,
                rawReason = "HTTP_$httpCode",
                shouldRetry = shouldRetryHttpStatus(httpCode),
                localizedNotice = null
            )
        }
    }

    /**
     * Anti-loop guard: ONLY transient network / HTTP 429 / 5xx errors may be retried.
     * Safety blocks and HTTP 400 errors strictly return `false`.
     */
    fun shouldRetryAfterBlock(blockKind: ResponseBlockKind): Boolean =
        blockKind !in NON_RETRYABLE_BLOCK_KINDS

    fun shouldRetryHttpStatus(httpCode: Int?): Boolean = when (httpCode) {
        null -> true // transient network / IO error
        429, 500, 502, 503, 504 -> true
        else -> false
    }

    fun shouldRetry(
        blockKind: ResponseBlockKind,
        httpCode: Int?,
        attemptIndex: Int
    ): Boolean {
        if (attemptIndex >= MAX_TRANSIENT_RETRIES) return false
        if (blockKind != ResponseBlockKind.NONE) return false
        return shouldRetryHttpStatus(httpCode)
    }

    /**
     * Bounded exponential backoff (400ms, 800ms, capped at 2000ms).
     */
    fun backoffDelayMs(attemptIndex: Int): Long {
        val clamped = attemptIndex.coerceIn(0, 4)
        return (BASE_BACKOFF_MS shl clamped).coerceAtMost(2_000L)
    }

    /**
     * Single, concise, non-preachy localized notice explaining that the provider could not
     * answer that specific input while keeping the session ready for the next message.
     */
    fun buildLocalizedNotice(
        blockKind: ResponseBlockKind,
        languageHint: String = "en"
    ): String {
        val isRecitation = blockKind == ResponseBlockKind.RECITATION
        return when (languageHint.lowercase()) {
            "bn" -> if (isRecitation) {
                "এই নির্দিষ্ট উত্তরটি কপিরাইট/রেসিটেশন ফিল্টারের কারণে প্রদান করা যায়নি। আপনি চাইলে অন্যভাবে প্রশ্নটি লিখুন বা পরবর্তী প্রশ্ন করুন।"
            } else {
                "প্রোভাইডার এই নির্দিষ্ট ইনপুটটির উত্তর দিতে পারেনি। অনুগ্রহ করে প্রশ্নটি অন্যভাবে লিখুন বা পরবর্তী প্রশ্ন করুন।"
            }
            "hi" -> if (isRecitation) {
                "यह उत्तर कॉपीराइट/रेसिटेशन फ़िल्टर के कारण नहीं दिया जा सका। कृपया अपना प्रश्न थोड़ा बदलकर पूछें।"
            } else {
                "प्रदाता इस विशेष इनपुट का उत्तर नहीं दे सका। कृपया अपना अगला प्रश्न पूछें या प्रश्न को दूसरे तरीके से लिखें।"
            }
            else -> if (isRecitation) {
                "The provider couldn't return this response due to a recitation filter. Please rephrase your question or ask something else."
            } else {
                "The provider couldn't answer that specific input. Please rephrase it or send your next message."
            }
        }
    }

    private fun buildLocalizedHttp400Notice(languageHint: String): String = when (languageHint.lowercase()) {
        "bn" -> "এই মডেলটি অনুরোধের ফরম্যাট গ্রহণ করতে পারেনি (HTTP 400)। অনুগ্রহ করে অন্য মডেল বেছে নিন বা প্রশ্নটি সংক্ষিপ্ত করে চেষ্টা করুন।"
        "hi" -> "यह मॉडल अनुरोध का प्रारूप स्वीकार नहीं कर सका (HTTP 400)। कृपया दूसरा मॉडल चुनें या प्रश्न को थोड़ा छोटा करें।"
        else -> "The provider rejected the request format (HTTP 400). Try rephrasing or selecting another model."
    }

    private fun mapReasonToKind(rawUpper: String): ResponseBlockKind = when (rawUpper) {
        "SAFETY" -> ResponseBlockKind.SAFETY
        "PROHIBITED_CONTENT" -> ResponseBlockKind.PROHIBITED_CONTENT
        "BLOCKLIST" -> ResponseBlockKind.BLOCKLIST
        "RECITATION" -> ResponseBlockKind.RECITATION
        "SPII" -> ResponseBlockKind.SPII
        "CONTENT_FILTER" -> ResponseBlockKind.CONTENT_FILTER
        else -> ResponseBlockKind.SAFETY
    }
}
