package com.sandyos.studio.core

import android.content.Context
import android.content.SharedPreferences
import com.example.security.SecureCredentialStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.ceil

enum class CfModelCostProfile(
    val modelId: String,
    val displayLabel: String,
    val isHighCostWarning: Boolean
) {
    FLUX_1_SCHNELL(
        modelId = "@cf/black-forest-labs/flux-1-schnell",
        displayLabel = "FLUX.1-Schnell (~48N)",
        isHighCostWarning = false
    ),
    FLUX_2_KLEIN_4B(
        modelId = "@cf/black-forest-labs/flux-2-klein-4b",
        displayLabel = "FLUX.2-Klein-4B (~126N)",
        isHighCostWarning = false
    ),
    FLUX_2_KLEIN_9B(
        modelId = "@cf/black-forest-labs/flux-2-klein-9b",
        displayLabel = "FLUX.2-Klein-9B Deep (~180N)",
        isHighCostWarning = false
    ),
    PHOENIX_1_0(
        modelId = "@cf/leonardo/phoenix-1.0",
        displayLabel = "Leonardo Phoenix (~530N+)",
        isHighCostWarning = true
    ),
    LUCID_ORIGIN(
        modelId = "@cf/leonardo/lucid-origin",
        displayLabel = "Lucid Origin (~636N+)",
        isHighCostWarning = true
    ),
    MELO_TTS(
        modelId = "@cf/myshell-ai/melotts",
        displayLabel = "MeloTTS (~12N/min)",
        isHighCostWarning = false
    )
}

data class NeuronBudgetSnapshot(
    val utcDayKey: String,
    val usedNeurons: Double,
    val dailyAllowance: Double = CloudflareNeuronBudgetGuard.DAILY_FREE_ALLOWANCE,
    val hasByokCloudflareCredentials: Boolean = false,
    val resetUtcLabel: String = "00:00 UTC",
    val isServerSynced: Boolean = false,
    val lastSyncSource: String = "local"
) {
    val remainingNeurons: Double
        get() = (dailyAllowance - usedNeurons).coerceAtLeast(0.0)

    val usedPercent: Float
        get() = if (dailyAllowance <= 0.0) 0f else ((usedNeurons / dailyAllowance) * 100.0).toFloat().coerceIn(0f, 100f)

    val isAt80PercentWarning: Boolean
        get() = usedPercent >= 80f

    val isExhausted: Boolean
        get() = remainingNeurons < CloudflareNeuronBudgetGuard.FLUX_SCHNELL_MIN_COST
}

data class NeuronBatchEstimate(
    val estimatedNeurons: Double,
    val snapshot: NeuronBudgetSnapshot,
    val canAfford: Boolean,
    val modelCostBadge: String,
    val isHighCostModel: Boolean,
    val recommendationBanner: String?
)

/**
 * Live Daily Cloudflare Neuron Meter (`10,000 Neurons/day`, UTC `00:00` reset) synced with
 * Smart Gateway `/v1/quota` and `X-Neuron-*` response headers (`SYS-01`).
 */
object CloudflareNeuronBudgetGuard {

    const val DAILY_FREE_ALLOWANCE = 10_000.0
    const val FLUX_SCHNELL_MIN_COST = 43.2
    private const val PREFS_NAME = "sandy_cf_neuron_budget_v1"
    private const val KEY_UTC_DAY = "utc_day_key"
    private const val KEY_USED_NEURONS = "used_neurons_fp"
    private const val KEY_DAILY_LIMIT = "daily_limit_fp"
    private const val KEY_RESET_UTC = "reset_utc_label"
    private const val KEY_SERVER_SYNCED = "server_synced_flag"

    private val _liveSnapshot = MutableStateFlow<NeuronBudgetSnapshot?>(null)
    val liveSnapshot: StateFlow<NeuronBudgetSnapshot?> = _liveSnapshot.asStateFlow()

    fun currentUtcDayKey(nowEpochMs: Long = System.currentTimeMillis()): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return fmt.format(Date(nowEpochMs))
    }

    fun estimateImageNeurons(
        modelId: String,
        width: Int = 768,
        height: Int = 512,
        steps: Int = 4,
        hasInputReferenceImage: Boolean = false
    ): Double {
        val norm = modelId.lowercase()
        val megaPixels = ((width.coerceAtLeast(256) * height.coerceAtLeast(256)) / 1_000_000.0).coerceAtLeast(0.25)
        val tileUnits = ceil((width * height).toDouble() / (512.0 * 512.0)).coerceAtLeast(1.0)
        return when {
            norm.contains("flux-2-klein-9b") -> {
                148.0 * megaPixels.coerceAtLeast(1.0) + (if (hasInputReferenceImage) 28.0 * megaPixels else 0.0)
            }
            norm.contains("flux-2-klein") -> {
                104.20 * megaPixels.coerceAtLeast(1.0) + (if (hasInputReferenceImage) 21.48 * megaPixels else 0.0)
            }
            norm.contains("phoenix") -> {
                530.0 * tileUnits + 10.0 * steps.coerceIn(1, 30)
            }
            norm.contains("lucid-origin") -> {
                636.0 * tileUnits + 12.0 * steps.coerceIn(1, 30)
            }
            norm.contains("melotts") -> 12.0
            else -> {
                val stepFactor = steps.coerceIn(1, 8)
                4.80 * tileUnits + 9.60 * stepFactor
            }
        }
    }

    fun estimateBatchNeurons(
        modelId: String,
        sceneCount: Int,
        width: Int = 768,
        height: Int = 512,
        steps: Int = 4,
        hasReferenceImage: Boolean = false,
        narrationMinutes: Double = 0.0
    ): Double {
        val perScene = estimateImageNeurons(modelId, width, height, steps, hasReferenceImage)
        val ttsNeurons = narrationMinutes.coerceAtLeast(0.0) * 12.0
        return perScene * sceneCount.coerceAtLeast(1) + ttsNeurons
    }

    fun readSnapshot(
        context: Context,
        nowEpochMs: Long = System.currentTimeMillis()
    ): NeuronBudgetSnapshot {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val today = currentUtcDayKey(nowEpochMs)
        val savedDay = prefs.getString(KEY_UTC_DAY, null)
        val limit = Double.fromBits(
            prefs.getLong(KEY_DAILY_LIMIT, java.lang.Double.doubleToRawLongBits(DAILY_FREE_ALLOWANCE))
        ).takeIf { it > 0.0 && it <= 1_000_000.0 } ?: DAILY_FREE_ALLOWANCE
        val used = if (savedDay == today) {
            Double.fromBits(prefs.getLong(KEY_USED_NEURONS, java.lang.Double.doubleToRawLongBits(0.0)))
                .coerceIn(0.0, limit * 4)
        } else {
            prefs.edit()
                .putString(KEY_UTC_DAY, today)
                .putLong(KEY_USED_NEURONS, java.lang.Double.doubleToRawLongBits(0.0))
                .putBoolean(KEY_SERVER_SYNCED, false)
                .apply()
            0.0
        }
        val resetLabel = prefs.getString(KEY_RESET_UTC, "00:00 UTC").orEmpty().ifBlank { "00:00 UTC" }
        val serverSynced = prefs.getBoolean(KEY_SERVER_SYNCED, false)
        val hasByok = runCatching {
            val store = SecureCredentialStore(context)
            !store.getCloudflareAccountId().isNullOrBlank() && !store.getCloudflareAiToken().isNullOrBlank()
        }.getOrDefault(false)
        val snap = NeuronBudgetSnapshot(
            utcDayKey = today,
            usedNeurons = used,
            dailyAllowance = limit,
            hasByokCloudflareCredentials = hasByok,
            resetUtcLabel = resetLabel,
            isServerSynced = serverSynced,
            lastSyncSource = if (serverSynced) "gateway_synced" else "local"
        )
        _liveSnapshot.value = snap
        return snap
    }

    fun recordUsage(
        context: Context,
        neuronsSpent: Double,
        nowEpochMs: Long = System.currentTimeMillis()
    ): NeuronBudgetSnapshot {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return recordUsageInPrefs(prefs, neuronsSpent, nowEpochMs).also { _liveSnapshot.value = it }
    }

    internal fun recordUsageInPrefs(
        prefs: SharedPreferences,
        neuronsSpent: Double,
        nowEpochMs: Long = System.currentTimeMillis()
    ): NeuronBudgetSnapshot {
        val today = currentUtcDayKey(nowEpochMs)
        val savedDay = prefs.getString(KEY_UTC_DAY, null)
        val currentUsed = if (savedDay == today) {
            Double.fromBits(prefs.getLong(KEY_USED_NEURONS, java.lang.Double.doubleToRawLongBits(0.0)))
        } else {
            0.0
        }
        val updated = (currentUsed + neuronsSpent.coerceAtLeast(0.0)).coerceAtLeast(0.0)
        prefs.edit()
            .putString(KEY_UTC_DAY, today)
            .putLong(KEY_USED_NEURONS, java.lang.Double.doubleToRawLongBits(updated))
            .apply()
        val snap = NeuronBudgetSnapshot(utcDayKey = today, usedNeurons = updated)
        _liveSnapshot.value = snap
        return snap
    }

    fun syncFromResponseHeaders(
        context: Context,
        headers: Headers,
        nowEpochMs: Long = System.currentTimeMillis()
    ): NeuronBudgetSnapshot? {
        val used = headers["X-Neuron-Used"]?.trim()?.toDoubleOrNull()
        val remaining = headers["X-Neuron-Remaining"]?.trim()?.toDoubleOrNull()
        val dailyLimit = headers["X-Neuron-Daily-Limit"]?.trim()?.toDoubleOrNull()
        val utcDay = headers["X-Neuron-Utc-Day"]?.trim()?.takeIf { it.isNotBlank() }
        val resetUtc = headers["X-Neuron-Reset-Utc"]?.trim()?.takeIf { it.isNotBlank() }
        if (used == null && remaining == null) return null
        return syncFromQuotaValues(
            context = context,
            utcDay = utcDay ?: currentUtcDayKey(nowEpochMs),
            dailyLimit = dailyLimit,
            usedNeurons = used,
            remainingNeurons = remaining,
            resetUtc = resetUtc,
            source = "response_headers"
        )
    }

    fun syncFromQuotaJson(
        context: Context?,
        json: JSONObject,
        nowEpochMs: Long = System.currentTimeMillis()
    ): NeuronBudgetSnapshot {
        val utcDay = json.optString("utc_day").ifBlank { currentUtcDayKey(nowEpochMs) }
        val dailyLimit = if (json.has("daily_limit")) json.optDouble("daily_limit", DAILY_FREE_ALLOWANCE) else DAILY_FREE_ALLOWANCE
        val used = if (json.has("used_neurons")) json.optDouble("used_neurons", 0.0) else null
        val remaining = if (json.has("remaining_neurons")) json.optDouble("remaining_neurons", dailyLimit) else null
        val resetUtc = json.optString("reset_utc").ifBlank { null }
        return syncFromQuotaValues(
            context = context,
            utcDay = utcDay,
            dailyLimit = dailyLimit,
            usedNeurons = used,
            remainingNeurons = remaining,
            resetUtc = resetUtc,
            source = "gateway_quota_api"
        )
    }

    fun syncFromQuotaValues(
        context: Context?,
        utcDay: String?,
        dailyLimit: Double?,
        usedNeurons: Double?,
        remainingNeurons: Double?,
        resetUtc: String?,
        source: String
    ): NeuronBudgetSnapshot {
        val limit = dailyLimit?.takeIf { it.isFinite() && it > 0.0 } ?: DAILY_FREE_ALLOWANCE
        val resolvedUsed = when {
            usedNeurons != null && usedNeurons.isFinite() -> usedNeurons.coerceAtLeast(0.0)
            remainingNeurons != null && remainingNeurons.isFinite() -> (limit - remainingNeurons).coerceAtLeast(0.0)
            else -> 0.0
        }
        val day = utcDay?.takeIf { it.isNotBlank() } ?: currentUtcDayKey()
        val resetLabel = resetUtc?.takeIf { it.isNotBlank() } ?: "00:00 UTC"

        if (context != null) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit()
                .putString(KEY_UTC_DAY, day)
                .putLong(KEY_USED_NEURONS, java.lang.Double.doubleToRawLongBits(resolvedUsed))
                .putLong(KEY_DAILY_LIMIT, java.lang.Double.doubleToRawLongBits(limit))
                .putString(KEY_RESET_UTC, resetLabel)
                .putBoolean(KEY_SERVER_SYNCED, true)
                .apply()
        }

        val hasByok = context?.let {
            runCatching {
                val store = SecureCredentialStore(it)
                !store.getCloudflareAccountId().isNullOrBlank() && !store.getCloudflareAiToken().isNullOrBlank()
            }.getOrDefault(false)
        } ?: false

        val snap = NeuronBudgetSnapshot(
            utcDayKey = day,
            usedNeurons = resolvedUsed,
            dailyAllowance = limit,
            hasByokCloudflareCredentials = hasByok,
            resetUtcLabel = resetLabel,
            isServerSynced = true,
            lastSyncSource = source
        )
        _liveSnapshot.value = snap
        return snap
    }

    suspend fun syncFromGatewayQuota(
        context: Context,
        baseUrl: String,
        authToken: String,
        client: OkHttpClient = OkHttpClient()
    ): Result<NeuronBudgetSnapshot> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanBase = baseUrl.trim().trimEnd('/')
            require(cleanBase.isNotEmpty() && authToken.isNotBlank()) { "Gateway quota sync requires active session." }
            val req = Request.Builder()
                .url("$cleanBase/v1/quota")
                .header("Authorization", "Bearer $authToken")
                .header("Accept", "application/json")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("Quota endpoint HTTP ${resp.code}")
                }
                val bodyStr = resp.body?.string().orEmpty()
                val json = JSONObject(bodyStr)
                syncFromQuotaJson(context, json)
            }
        }
    }

    fun evaluateRequest(
        context: Context,
        modelId: String,
        sceneCount: Int = 1,
        width: Int = 768,
        height: Int = 512,
        steps: Int = 4,
        hasReferenceImage: Boolean = false
    ): NeuronBatchEstimate {
        val snap = readSnapshot(context)
        val cost = estimateBatchNeurons(modelId, sceneCount, width, height, steps, hasReferenceImage)
        val isHighCost = modelId.contains("phoenix", ignoreCase = true) ||
            modelId.contains("lucid-origin", ignoreCase = true)
        val canAfford = snap.remainingNeurons >= cost
        val banner = when {
            !canAfford ->
                "Estimated ~${cost.toInt()} Neurons exceeds remaining ${snap.remainingNeurons.toInt()}N today (resets 00:00 UTC). Switch to Path 2 (Offline Shadow Puppet, $0) or reduce batch."
            snap.isAt80PercentWarning ->
                "80%+ Daily Free Neuron Budget used (${snap.usedPercent.toInt()}%). Resets ${snap.resetUtcLabel}."
            isHighCost ->
                "High-Cost Model (~${cost.toInt()}N) selected. FLUX.1-Schnell (~48N) yields ~20x more daily frames."
            else -> null
        }
        val badge = "~${estimateImageNeurons(modelId, width, height, steps, hasReferenceImage).toInt()}N/frame"
        return NeuronBatchEstimate(
            estimatedNeurons = cost,
            snapshot = snap,
            canAfford = canAfford,
            modelCostBadge = badge,
            isHighCostModel = isHighCost,
            recommendationBanner = banner
        )
    }
}
