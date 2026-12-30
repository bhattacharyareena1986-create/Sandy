package com.sandyos.studio.core

import android.content.Context
import android.content.SharedPreferences
import com.example.security.SecureCredentialStore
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
    val hasByokCloudflareCredentials: Boolean = false
) {
    val remainingNeurons: Double
        get() = (dailyAllowance - usedNeurons).coerceAtLeast(0.0)

    val usedPercent: Float
        get() = ((usedNeurons / dailyAllowance) * 100.0).toFloat().coerceIn(0f, 100f)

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
 * Local Daily Cloudflare Neuron Meter (`10,000 Neurons/day`, UTC `00:00` reset) preventing accidental
 * quota exhaustion across multi-scene Video Storyboards and HD Stills.
 *
 * Formulas aligned to Cloudflare Workers AI pricing:
 * - `@cf/black-forest-labs/flux-1-schnell`: `4.80 / 512x512 tile` + `9.60 / step`
 *   (4 steps @ 768x512 -> ~48.0N, 1024x1024 -> ~57.6N)
 * - `@cf/black-forest-labs/flux-2-klein-4b`: `104.20 / first MP` + `21.48 / input MP` (CharacterDNA I2I)
 * - `@cf/leonardo/phoenix-1.0`: `530 / 512x512 + 10 / step` (High-Cost Badge)
 * - `@cf/leonardo/lucid-origin`: `636 / 512x512 + 12 / step` (High-Cost Badge)
 */
object CloudflareNeuronBudgetGuard {

    const val DAILY_FREE_ALLOWANCE = 10_000.0
    const val FLUX_SCHNELL_MIN_COST = 43.2
    private const val PREFS_NAME = "sandy_cf_neuron_budget_v1"
    private const val KEY_UTC_DAY = "utc_day_key"
    private const val KEY_USED_NEURONS = "used_neurons_fp"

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
            norm.contains("flux-2-klein") -> {
                104.20 * megaPixels.coerceAtLeast(1.0) + (if (hasInputReferenceImage) 21.48 * megaPixels else 0.0)
            }
            norm.contains("phoenix") -> {
                530.0 * tileUnits + 10.0 * steps.coerceIn(1, 30)
            }
            norm.contains("lucid-origin") -> {
                636.0 * tileUnits + 12.0 * steps.coerceIn(1, 30)
            }
            norm.contains("melotts") -> {
                12.0
            }
            else -> {
                // @cf/black-forest-labs/flux-1-schnell (default efficient keyframe generator)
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
        val used = if (savedDay == today) {
            Double.fromBits(prefs.getLong(KEY_USED_NEURONS, java.lang.Double.doubleToRawLongBits(0.0)))
                .coerceIn(0.0, DAILY_FREE_ALLOWANCE * 4)
        } else {
            prefs.edit()
                .putString(KEY_UTC_DAY, today)
                .putLong(KEY_USED_NEURONS, java.lang.Double.doubleToRawLongBits(0.0))
                .apply()
            0.0
        }
        val hasByok = runCatching {
            val store = SecureCredentialStore(context)
            !store.getCloudflareAccountId().isNullOrBlank() && !store.getCloudflareAiToken().isNullOrBlank()
        }.getOrDefault(false)
        return NeuronBudgetSnapshot(
            utcDayKey = today,
            usedNeurons = used,
            dailyAllowance = DAILY_FREE_ALLOWANCE,
            hasByokCloudflareCredentials = hasByok
        )
    }

    fun recordUsage(
        context: Context,
        neuronsSpent: Double,
        nowEpochMs: Long = System.currentTimeMillis()
    ): NeuronBudgetSnapshot {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return recordUsageInPrefs(prefs, neuronsSpent, nowEpochMs)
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
        return NeuronBudgetSnapshot(utcDayKey = today, usedNeurons = updated)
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
