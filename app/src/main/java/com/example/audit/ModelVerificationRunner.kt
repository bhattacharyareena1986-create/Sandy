package com.example.audit

import android.content.SharedPreferences
import com.example.data.models.PowerStop
import com.example.data.models.ThinkingMode
import com.example.models.FreeTierEligibility
import com.example.models.HostingProvider
import com.example.models.ModelMetadata
import com.example.orchestration.FreeTierGuard
import com.example.orchestration.ModelRegistry
import com.example.providers.OpenAiCompatibleAdapter
import com.example.providers.ProviderException
import com.example.providers.ProviderManager
import com.example.providers.ProviderRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Honest per-model live diagnostic verification entry.
 * Records strictly observed outcomes — never fabricates pings or hides missing model IDs.
 */
data class ModelVerificationEntry(
    val internalId: String,
    val modelId: String,
    val displayName: String,
    val provider: String,
    val providerId: String,
    val isFreeTier: Boolean,
    val httpStatus: String,
    val latencyMillis: Long,
    val responseReceived: Boolean,
    val actualModelReturned: String?,
    val modelMismatchDetected: Boolean,
    val errorReason: String?,
    val verifiedAtEpochMs: Long
)

data class ModelVerificationSummary(
    val total: Int = 0,
    val responded: Int = 0,
    val failedOrSkipped: Int = 0,
    val noApiKey: Int = 0,
    val mismatches: Int = 0,
    val entries: List<ModelVerificationEntry> = emptyList(),
    val lastRunEpochMs: Long? = null,
    val openRouterFreeRemaining: Int? = null,
    val openRouterFreeLimit: Int? = null
) {
    companion object {
        fun fromEntries(
            entries: List<ModelVerificationEntry>,
            lastRunEpochMs: Long?,
            openRouterFreeRemaining: Int? = null,
            openRouterFreeLimit: Int? = null
        ): ModelVerificationSummary {
            val responded = entries.count { it.responseReceived }
            val noApiKey = entries.count { it.httpStatus == STATUS_NO_API_KEY }
            val failedOrSkipped = entries.count { !it.responseReceived && it.httpStatus != STATUS_NO_API_KEY }
            val mismatches = entries.count { it.modelMismatchDetected }
            return ModelVerificationSummary(
                total = entries.size,
                responded = responded,
                failedOrSkipped = failedOrSkipped,
                noApiKey = noApiKey,
                mismatches = mismatches,
                entries = entries,
                lastRunEpochMs = lastRunEpochMs,
                openRouterFreeRemaining = openRouterFreeRemaining,
                openRouterFreeLimit = openRouterFreeLimit
            )
        }

        const val STATUS_NO_API_KEY = "NO_API_KEY"
        const val STATUS_SKIPPED = "SKIPPED"
        const val STATUS_TIMEOUT = "TIMEOUT"
        const val STATUS_EMPTY = "EMPTY_RESPONSE"
        const val STATUS_EMPTY_OUTPUT = "EMPTY_OUTPUT"
        const val STATUS_REASONING_TRUNCATED = "REASONING_TRUNCATED"
        const val STATUS_RATE_LIMITED_429 = "RATE_LIMITED_429"
        const val STATUS_AUTH_ERROR = "AUTH_ERROR"
        const val STATUS_RETIRED_404 = "RETIRED_404"
        const val STATUS_PARAM_ERROR = "PARAM_ERROR"
        const val STATUS_PASS = "PASS"
        const val STATUS_ERROR = "ERROR"

        fun diagnosticLabelFor(entry: ModelVerificationEntry): String = when {
            entry.responseReceived && entry.modelMismatchDetected -> "MISMATCH"
            entry.responseReceived -> STATUS_PASS
            entry.httpStatus == "429" -> STATUS_RATE_LIMITED_429
            entry.httpStatus == "401" || entry.httpStatus == "403" -> STATUS_AUTH_ERROR
            entry.httpStatus == "404" -> STATUS_RETIRED_404
            entry.httpStatus == "400" || entry.httpStatus == "422" -> STATUS_PARAM_ERROR
            entry.httpStatus == STATUS_REASONING_TRUNCATED -> STATUS_REASONING_TRUNCATED
            entry.httpStatus == STATUS_EMPTY || entry.httpStatus == STATUS_EMPTY_OUTPUT -> STATUS_EMPTY_OUTPUT
            else -> entry.httpStatus
        }
    }
}

/**
 * Runs a real, non-faking verification pass across every model registered in [ModelRegistry].
 * Enforces strict $0.00 cost guard, bounded concurrency, per-model timeouts, exact HTTP codes,
 * JSON `model` field spoofing/redirection checks, and persistent storage across restarts.
 */
class ModelVerificationRunner(
    private val modelRegistry: ModelRegistry,
    private val providerManager: ProviderManager,
    private val prefs: SharedPreferences? = null,
    private val maxConcurrency: Int = DEFAULT_MAX_CONCURRENCY,
    private val perModelTimeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val perProviderDelayMs: Long = DEFAULT_PER_PROVIDER_DELAY_MS
) {
    private val providerMutexes = ConcurrentHashMap<HostingProvider, Mutex>()
    private val providerLastCallAtMs = ConcurrentHashMap<HostingProvider, Long>()
    private val _summary = MutableStateFlow(loadPersistedSummary())
    val summary: StateFlow<ModelVerificationSummary> = _summary.asStateFlow()

    private suspend fun paceProviderRequest(provider: HostingProvider) {
        if (perProviderDelayMs <= 0L) return
        val mutex = providerMutexes.computeIfAbsent(provider) { Mutex() }
        mutex.withLock {
            val lastAt = providerLastCallAtMs[provider] ?: 0L
            val now = System.currentTimeMillis()
            val waitMs = (lastAt + perProviderDelayMs) - now
            if (waitMs > 0L) {
                delay(waitMs)
            }
            providerLastCallAtMs[provider] = System.currentTimeMillis()
        }
    }

    suspend fun runFullVerification(
        onProgress: ((done: Int, total: Int, latest: ModelVerificationEntry) -> Unit)? = null
    ): ModelVerificationSummary = withContext(Dispatchers.IO) {
        val models = modelRegistry.getAllModels()
        val semaphore = Semaphore(maxConcurrency.coerceAtLeast(1))
        val progressMutex = Mutex()
        var doneCount = 0
        val runTimestamp = System.currentTimeMillis()

        val entries = coroutineScope {
            models.map { model ->
                async(Dispatchers.IO) {
                    val entry = semaphore.withPermit {
                        verifySingleModel(model)
                    }
                    progressMutex.withLock {
                        doneCount += 1
                        onProgress?.invoke(doneCount, models.size, entry)
                    }
                    entry
                }
            }.awaitAll()
        }.sortedWith(
            compareByDescending<ModelVerificationEntry> { it.responseReceived }
                .thenBy { it.httpStatus == ModelVerificationSummary.STATUS_NO_API_KEY }
                .thenBy { it.provider }
                .thenBy { it.displayName }
        )

        val openRouterQuota = (providerManager.getAdapter(HostingProvider.OPENROUTER_FREE) as? OpenAiCompatibleAdapter)
            ?.takeIf { it.isConfigured() }
            ?.fetchOpenRouterKeyQuota()

        val result = ModelVerificationSummary.fromEntries(
            entries = entries,
            lastRunEpochMs = runTimestamp,
            openRouterFreeRemaining = openRouterQuota?.freeDailyRemaining,
            openRouterFreeLimit = openRouterQuota?.freeDailyLimit
        )
        _summary.value = result
        persistSummary(result)
        result
    }

    suspend fun verifySingleModel(model: ModelMetadata): ModelVerificationEntry {
        val nowMs = System.currentTimeMillis()
        val isFree = model.isStrictlyZeroCost &&
            FreeTierGuard.isVerifiedZeroCostPricing(
                provider = model.hostingProvider,
                modelId = model.officialModelId,
                promptPrice = model.inputPricePer1M,
                completionPrice = model.outputPricePer1M
            )

        if (model.isRetired) {
            return ModelVerificationEntry(
                internalId = model.internalId,
                modelId = model.officialModelId,
                displayName = model.modelName,
                provider = model.hostingProvider.displayName,
                providerId = model.hostingProvider.id,
                isFreeTier = isFree,
                httpStatus = ModelVerificationSummary.STATUS_SKIPPED,
                latencyMillis = 0L,
                responseReceived = false,
                actualModelReturned = null,
                modelMismatchDetected = false,
                errorReason = "Retired model: ${model.rateLimits}",
                verifiedAtEpochMs = nowMs
            )
        }

        if (!isFree || model.freeTierEligibility == FreeTierEligibility.PAID_ONLY) {
            return ModelVerificationEntry(
                internalId = model.internalId,
                modelId = model.officialModelId,
                displayName = model.modelName,
                provider = model.hostingProvider.displayName,
                providerId = model.hostingProvider.id,
                isFreeTier = false,
                httpStatus = ModelVerificationSummary.STATUS_SKIPPED,
                latencyMillis = 0L,
                responseReceived = false,
                actualModelReturned = null,
                modelMismatchDetected = false,
                errorReason = "Blocked by $0.00 FreeTierGuard (paid/non-zero cost tier).",
                verifiedAtEpochMs = nowMs
            )
        }

        val adapter = providerManager.getAdapter(model.hostingProvider)
        if (adapter == null) {
            return ModelVerificationEntry(
                internalId = model.internalId,
                modelId = model.officialModelId,
                displayName = model.modelName,
                provider = model.hostingProvider.displayName,
                providerId = model.hostingProvider.id,
                isFreeTier = true,
                httpStatus = ModelVerificationSummary.STATUS_SKIPPED,
                latencyMillis = 0L,
                responseReceived = false,
                actualModelReturned = null,
                modelMismatchDetected = false,
                errorReason = "No active adapter registered for ${model.hostingProvider.displayName}.",
                verifiedAtEpochMs = nowMs
            )
        }

        if (!adapter.isConfigured()) {
            return ModelVerificationEntry(
                internalId = model.internalId,
                modelId = model.officialModelId,
                displayName = model.modelName,
                provider = model.hostingProvider.displayName,
                providerId = model.hostingProvider.id,
                isFreeTier = true,
                httpStatus = ModelVerificationSummary.STATUS_NO_API_KEY,
                latencyMillis = 0L,
                responseReceived = false,
                actualModelReturned = null,
                modelMismatchDetected = false,
                errorReason = "No API key configured for ${model.hostingProvider.displayName}.",
                verifiedAtEpochMs = nowMs
            )
        }

        paceProviderRequest(model.hostingProvider)
        val startMs = System.currentTimeMillis()
        return try {
            val completion = withTimeout(perModelTimeoutMs) {
                adapter.generateChat(
                    ProviderRequest(
                        model = model,
                        prompt = "Reply with OK.",
                        thinkingMode = ThinkingMode.NORMAL,
                        powerStop = PowerStop.DEFAULT,
                        timeoutMs = perModelTimeoutMs
                    )
                )
            }
            val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(completion.latencyMs)
            val nonEmpty = completion.text.isNotBlank()
            val rawReturned = completion.rawServerModelId?.takeIf { it.isNotBlank() }
            val mismatch = detectModelMismatch(
                requestedModelId = model.officialModelId,
                actualModelReturned = rawReturned,
                hostingProvider = model.hostingProvider
            )
            ModelVerificationEntry(
                internalId = model.internalId,
                modelId = model.officialModelId,
                displayName = model.modelName,
                provider = model.hostingProvider.displayName,
                providerId = model.hostingProvider.id,
                isFreeTier = true,
                httpStatus = if (nonEmpty) "200" else ModelVerificationSummary.STATUS_EMPTY,
                latencyMillis = latency,
                responseReceived = nonEmpty,
                actualModelReturned = rawReturned,
                modelMismatchDetected = mismatch,
                errorReason = when {
                    !nonEmpty -> "HTTP 200 returned blank/empty content."
                    mismatch -> "Model mismatch: requested '${model.officialModelId}', server returned '$rawReturned'."
                    else -> null
                },
                verifiedAtEpochMs = System.currentTimeMillis()
            )
        } catch (e: CancellationException) {
            if (e is TimeoutCancellationException) {
                ModelVerificationEntry(
                    internalId = model.internalId,
                    modelId = model.officialModelId,
                    displayName = model.modelName,
                    provider = model.hostingProvider.displayName,
                    providerId = model.hostingProvider.id,
                    isFreeTier = true,
                    httpStatus = ModelVerificationSummary.STATUS_TIMEOUT,
                    latencyMillis = System.currentTimeMillis() - startMs,
                    responseReceived = false,
                    actualModelReturned = null,
                    modelMismatchDetected = false,
                    errorReason = "Timed out after ${perModelTimeoutMs}ms.",
                    verifiedAtEpochMs = System.currentTimeMillis()
                )
            } else {
                throw e
            }
        } catch (e: ProviderException) {
            val statusStr = when {
                e.message.contains("REASONING_TRUNCATED", ignoreCase = true) -> ModelVerificationSummary.STATUS_REASONING_TRUNCATED
                e.message.contains("EMPTY_RESPONSE", ignoreCase = true) -> ModelVerificationSummary.STATUS_EMPTY_OUTPUT
                e.httpCode == 504 -> ModelVerificationSummary.STATUS_TIMEOUT
                e.httpCode != null -> e.httpCode.toString()
                else -> ModelVerificationSummary.STATUS_ERROR
            }
            ModelVerificationEntry(
                internalId = model.internalId,
                modelId = model.officialModelId,
                displayName = model.modelName,
                provider = model.hostingProvider.displayName,
                providerId = model.hostingProvider.id,
                isFreeTier = true,
                httpStatus = statusStr,
                latencyMillis = System.currentTimeMillis() - startMs,
                responseReceived = false,
                actualModelReturned = null,
                modelMismatchDetected = false,
                errorReason = e.message.take(260),
                verifiedAtEpochMs = System.currentTimeMillis()
            )
        } catch (e: Exception) {
            ModelVerificationEntry(
                internalId = model.internalId,
                modelId = model.officialModelId,
                displayName = model.modelName,
                provider = model.hostingProvider.displayName,
                providerId = model.hostingProvider.id,
                isFreeTier = true,
                httpStatus = ModelVerificationSummary.STATUS_ERROR,
                latencyMillis = System.currentTimeMillis() - startMs,
                responseReceived = false,
                actualModelReturned = null,
                modelMismatchDetected = false,
                errorReason = (e.localizedMessage ?: e::class.java.simpleName).take(260),
                verifiedAtEpochMs = System.currentTimeMillis()
            )
        }
    }

    private fun persistSummary(summary: ModelVerificationSummary) {
        val store = prefs ?: return
        val arr = JSONArray()
        summary.entries.forEach { e ->
            arr.put(
                JSONObject().apply {
                    put("internalId", e.internalId)
                    put("modelId", e.modelId)
                    put("displayName", e.displayName)
                    put("provider", e.provider)
                    put("providerId", e.providerId)
                    put("isFreeTier", e.isFreeTier)
                    put("httpStatus", e.httpStatus)
                    put("latencyMillis", e.latencyMillis)
                    put("responseReceived", e.responseReceived)
                    if (e.actualModelReturned != null) put("actualModelReturned", e.actualModelReturned)
                    put("modelMismatchDetected", e.modelMismatchDetected)
                    if (e.errorReason != null) put("errorReason", e.errorReason)
                    put("verifiedAtEpochMs", e.verifiedAtEpochMs)
                }
            )
        }
        store.edit()
            .putString(KEY_RESULTS_JSON, arr.toString())
            .putLong(KEY_LAST_RUN_MS, summary.lastRunEpochMs ?: 0L)
            .apply {
                if (summary.openRouterFreeRemaining != null) putInt(KEY_OR_FREE_REMAINING, summary.openRouterFreeRemaining)
                else remove(KEY_OR_FREE_REMAINING)
                if (summary.openRouterFreeLimit != null) putInt(KEY_OR_FREE_LIMIT, summary.openRouterFreeLimit)
                else remove(KEY_OR_FREE_LIMIT)
            }
            .apply()
    }

    private fun loadPersistedSummary(): ModelVerificationSummary {
        val store = prefs ?: return ModelVerificationSummary()
        val raw = store.getString(KEY_RESULTS_JSON, null) ?: return ModelVerificationSummary()
        val lastRun = store.getLong(KEY_LAST_RUN_MS, 0L).takeIf { it > 0L }
        return runCatching {
            val arr = JSONArray(raw)
            val list = buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    add(
                        ModelVerificationEntry(
                            internalId = obj.optString("internalId"),
                            modelId = obj.optString("modelId"),
                            displayName = obj.optString("displayName"),
                            provider = obj.optString("provider"),
                            providerId = obj.optString("providerId"),
                            isFreeTier = obj.optBoolean("isFreeTier", true),
                            httpStatus = obj.optString("httpStatus", ModelVerificationSummary.STATUS_ERROR),
                            latencyMillis = obj.optLong("latencyMillis", 0L),
                            responseReceived = obj.optBoolean("responseReceived", false),
                            actualModelReturned = obj.optString("actualModelReturned").takeIf { it.isNotBlank() && it != "null" },
                            modelMismatchDetected = obj.optBoolean("modelMismatchDetected", false),
                            errorReason = obj.optString("errorReason").takeIf { it.isNotBlank() && it != "null" },
                            verifiedAtEpochMs = obj.optLong("verifiedAtEpochMs", 0L)
                        )
                    )
                }
            }
            val orRem = if (store.contains(KEY_OR_FREE_REMAINING)) store.getInt(KEY_OR_FREE_REMAINING, 0) else null
            val orLim = if (store.contains(KEY_OR_FREE_LIMIT)) store.getInt(KEY_OR_FREE_LIMIT, 0) else null
            ModelVerificationSummary.fromEntries(list, lastRun, orRem, orLim)
        }.getOrDefault(ModelVerificationSummary())
    }

    companion object {
        const val DEFAULT_MAX_CONCURRENCY = 3
        const val DEFAULT_TIMEOUT_MS = 15_000L
        const val DEFAULT_PER_PROVIDER_DELAY_MS = 450L
        const val PREFS_NAME = "model_verification_results"
        private const val KEY_RESULTS_JSON = "results_json_v1"
        private const val KEY_LAST_RUN_MS = "last_run_epoch_ms"
        private const val KEY_OR_FREE_REMAINING = "or_free_daily_remaining"
        private const val KEY_OR_FREE_LIMIT = "or_free_daily_limit"

        /**
         * Flags genuine server-side model redirection or spoofing.
         * Returns false when the server omits the `model` field (unreported) or when
         * `openrouter/free` auto-router dynamically selects any model.
         */
        fun detectModelMismatch(
            requestedModelId: String,
            actualModelReturned: String?,
            hostingProvider: HostingProvider
        ): Boolean {
            if (actualModelReturned.isNullOrBlank()) return false
            if (hostingProvider == HostingProvider.OPENROUTER_FREE &&
                requestedModelId.equals("openrouter/free", ignoreCase = true)
            ) {
                return false
            }
            val cleanReq = requestedModelId.trim().removePrefix("models/")
            val cleanRet = actualModelReturned.trim().removePrefix("models/")
            return !cleanReq.equals(cleanRet, ignoreCase = true)
        }
    }
}
