package com.example.orchestration

import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.models.ProviderHealthSnapshot
import com.example.models.ProviderUsageStats
import com.example.providers.QUOTA_UNAVAILABLE_MSG
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min

/**
 * Tracks real request counts, successes, failures, rate-limit cooldowns,
 * rolling latency, token estimates (only when provided), and honest quota notes.
 */
class QuotaManager(
    private val usageSink: (suspend (UsageEvent) -> Unit)? = null
) {
    data class UsageEvent(
        val providerId: String,
        val modelId: String,
        val taskCategory: String,
        val success: Boolean,
        val httpStatus: Int?,
        val latencyMs: Long,
        val promptTokens: Int?,
        val completionTokens: Int?,
        val timestamp: Long = System.currentTimeMillis()
    )

    private class MutableStats(val provider: HostingProvider) {
        var totalRequests: Int = 0
        var successfulRequests: Int = 0
        var failedRequests: Int = 0
        var rateLimitErrors: Int = 0
        var totalLatencyMs: Long = 0L
        var latencySamples: Int = 0
        var estimatedTokens: Long = 0L
        var consecutiveFailures: Int = 0
        var cooldownUntilMs: Long = 0L
        var lastError: String? = null
        var quotaSummary: String = QUOTA_UNAVAILABLE_MSG
        var isConfigured: Boolean = provider == HostingProvider.FIREBASE_AI_LOGIC
        var status: ModelAvailabilityStatus = when {
            provider == HostingProvider.FIREBASE_AI_LOGIC -> ModelAvailabilityStatus.FREE_API_AVAILABLE
            provider.isCommercialProvider -> ModelAvailabilityStatus.PAID_API_ONLY
            else -> ModelAvailabilityStatus.NOT_CONFIGURED
        }
    }

    private val statsMap = ConcurrentHashMap<HostingProvider, MutableStats>().apply {
        HostingProvider.entries.forEach { put(it, MutableStats(it)) }
    }

    private val _healthSnapshots = MutableStateFlow<Map<HostingProvider, ProviderHealthSnapshot>>(emptyMap())
    val healthSnapshots: StateFlow<Map<HostingProvider, ProviderHealthSnapshot>> = _healthSnapshots.asStateFlow()

    private val _usageStats = MutableStateFlow<List<ProviderUsageStats>>(emptyList())
    val usageStats: StateFlow<List<ProviderUsageStats>> = _usageStats.asStateFlow()

    init {
        publishSnapshots()
    }

    fun setProviderConfigured(provider: HostingProvider, configured: Boolean) {
        statsMap[provider]?.let { st ->
            st.isConfigured = configured
            if (provider.isCommercialProvider) {
                st.status = if (configured) ModelAvailabilityStatus.PAID_API_ONLY else ModelAvailabilityStatus.NOT_CONFIGURED
            } else if (!configured) {
                st.status = ModelAvailabilityStatus.NOT_CONFIGURED
                st.cooldownUntilMs = 0L
                st.consecutiveFailures = 0
            } else if (st.status == ModelAvailabilityStatus.NOT_CONFIGURED) {
                st.status = ModelAvailabilityStatus.FREE_API_AVAILABLE
            }
        }
        publishSnapshots()
    }

    fun seedPersistedCounts(
        providerId: String,
        total: Int,
        successes: Int,
        failures: Int,
        rateLimits: Int,
        avgLatencyMs: Long,
        totalTokens: Long
    ) {
        val provider = HostingProvider.entries.find { it.id == providerId } ?: return
        statsMap[provider]?.let { st ->
            st.totalRequests = total
            st.successfulRequests = successes
            st.failedRequests = failures
            st.rateLimitErrors = rateLimits
            st.totalLatencyMs = avgLatencyMs * successes.coerceAtLeast(1)
            st.latencySamples = successes
            st.estimatedTokens = totalTokens
        }
        publishSnapshots()
    }

    suspend fun recordSuccess(
        provider: HostingProvider,
        modelId: String,
        taskCategory: String,
        latencyMs: Long,
        promptTokens: Int?,
        completionTokens: Int?,
        quotaNote: String
    ) {
        statsMap[provider]?.let { st ->
            st.totalRequests += 1
            st.successfulRequests += 1
            st.totalLatencyMs += latencyMs
            st.latencySamples += 1
            st.estimatedTokens += ((promptTokens ?: 0) + (completionTokens ?: 0)).toLong()
            st.consecutiveFailures = 0
            st.cooldownUntilMs = 0L
            st.lastError = null
            st.quotaSummary = quotaNote
            st.status = if (provider.isCommercialProvider) {
                ModelAvailabilityStatus.PAID_API_ONLY
            } else {
                ModelAvailabilityStatus.FREE_API_AVAILABLE
            }
        }
        publishSnapshots()
        usageSink?.invoke(
            UsageEvent(
                providerId = provider.id,
                modelId = modelId,
                taskCategory = taskCategory,
                success = true,
                httpStatus = 200,
                latencyMs = latencyMs,
                promptTokens = promptTokens,
                completionTokens = completionTokens
            )
        )
    }

    suspend fun recordFailure(
        provider: HostingProvider,
        modelId: String,
        taskCategory: String,
        httpStatus: Int?,
        isRateLimit: Boolean,
        retryAfterSeconds: Long?,
        errorMessage: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        statsMap[provider]?.let { st ->
            st.totalRequests += 1
            st.failedRequests += 1
            st.consecutiveFailures += 1
            st.lastError = errorMessage
            if (isRateLimit || httpStatus == 429) {
                st.rateLimitErrors += 1
                val waitSec = (retryAfterSeconds ?: (15L * (1L shl min(st.consecutiveFailures - 1, 3)))).coerceAtMost(300L)
                st.cooldownUntilMs = nowMs + waitSec * 1000L
                st.status = ModelAvailabilityStatus.RATE_LIMIT_REACHED
            } else if (httpStatus == 401 || httpStatus == 403) {
                st.cooldownUntilMs = nowMs + 60_000L
                st.status = ModelAvailabilityStatus.FREE_API_UNAVAILABLE
            } else {
                val backoffMs = (5_000L * (1L shl min(st.consecutiveFailures - 1, 3))).coerceAtMost(60_000L)
                st.cooldownUntilMs = nowMs + backoffMs
                st.status = ModelAvailabilityStatus.TEMPORARILY_UNAVAILABLE
            }
        }
        publishSnapshots()
        usageSink?.invoke(
            UsageEvent(
                providerId = provider.id,
                modelId = modelId,
                taskCategory = taskCategory,
                success = false,
                httpStatus = httpStatus,
                latencyMs = 0L,
                promptTokens = null,
                completionTokens = null
            )
        )
    }

    fun updateQuotaNote(provider: HostingProvider, note: String) {
        statsMap[provider]?.let { it.quotaSummary = note }
        publishSnapshots()
    }

    private fun publishSnapshots() {
        val health = statsMap.mapValues { (provider, st) ->
            val avg = if (st.latencySamples > 0) st.totalLatencyMs / st.latencySamples else 0L
            ProviderHealthSnapshot(
                provider = provider,
                status = st.status,
                isConfigured = st.isConfigured,
                averageLatencyMs = avg,
                consecutiveFailures = st.consecutiveFailures,
                cooldownUntilEpochMs = st.cooldownUntilMs,
                lastErrorMessage = st.lastError,
                quotaSummary = st.quotaSummary
            )
        }
        _healthSnapshots.update { health }

        val usage = statsMap.values
            .sortedBy { it.provider.ordinal }
            .map { st ->
                val avg = if (st.latencySamples > 0) st.totalLatencyMs / st.latencySamples else 0L
                ProviderUsageStats(
                    providerId = st.provider.id,
                    providerName = st.provider.displayName,
                    totalRequests = st.totalRequests,
                    successfulRequests = st.successfulRequests,
                    failedRequests = st.failedRequests,
                    rateLimitErrors = st.rateLimitErrors,
                    averageLatencyMs = avg,
                    estimatedTotalTokens = st.estimatedTokens,
                    quotaInformation = st.quotaSummary,
                    connectionStatus = st.status
                )
            }
        _usageStats.update { usage }
    }
}
