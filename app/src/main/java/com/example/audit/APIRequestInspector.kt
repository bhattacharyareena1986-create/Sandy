package com.example.audit

import com.example.data.models.RequestAuditRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Records sanitized live API request/response metadata for transparency and verification.
 * Strictly scrubs any secret tokens before retaining error summaries.
 */
class APIRequestInspector {

    private val _records = MutableStateFlow<List<RequestAuditRecord>>(emptyList())
    val records: StateFlow<List<RequestAuditRecord>> = _records.asStateFlow()

    fun recordExecution(
        requestId: String,
        selectedEngine: String,
        thinkingMode: com.example.data.models.ThinkingMode,
        backendModelId: String,
        hostingProvider: String,
        requestedCapability: String,
        appliedReasoningConfig: String,
        modelsCalledCount: Int,
        success: Boolean,
        latencyMs: Long,
        promptTokens: Int?,
        completionTokens: Int?,
        fallbackUsed: Boolean,
        synthesisUsed: Boolean,
        errorSummary: String? = null
    ) {
        val sanitizedError = errorSummary?.let(::scrubSecrets)
        val record = RequestAuditRecord(
            requestId = requestId,
            timestampIso = isoTimestampNow(),
            selectedEngine = selectedEngine,
            thinkingMode = thinkingMode,
            backendModelId = backendModelId,
            hostingProvider = hostingProvider,
            requestedCapability = requestedCapability,
            appliedReasoningConfig = appliedReasoningConfig,
            modelsCalledCount = modelsCalledCount,
            success = success,
            latencyMs = latencyMs,
            promptTokens = promptTokens,
            completionTokens = completionTokens,
            fallbackUsed = fallbackUsed,
            synthesisUsed = synthesisUsed,
            errorSummary = sanitizedError
        )
        _records.update { current ->
            (listOf(record) + current).take(MAX_RECORDS)
        }
    }

    fun clear() {
        _records.value = emptyList()
    }

    companion object {
        private const val MAX_RECORDS = 100
        private val SECRET_PATTERN = Regex(
            "(Bearer\\s+[A-Za-z0-9._-]+|AIza[A-Za-z0-9_-]{10,}|sk-[A-Za-z0-9_-]{10,}|gsk_[A-Za-z0-9_-]{10,}|ghp_[A-Za-z0-9_-]{10,})"
        )

        fun scrubSecrets(raw: String): String =
            SECRET_PATTERN.replace(raw, "[REDACTED]")

        private fun isoTimestampNow(): String {
            val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            sdf.timeZone = TimeZone.getTimeZone("UTC")
            return sdf.format(Date())
        }
    }
}
