package com.sandyos.studio.core

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.delay

enum class HardwareTier(
    val displayLabel: String,
    val depthResolutionPx: Int,
    val maxVideoWidth: Int,
    val maxVideoHeight: Int,
    val targetFps: Int,
    val maxStillEdgePx: Int,
    val maxConcurrentBitmaps: Int
) {
    ENTRY_LOW_RAM(
        displayLabel = "Entry (<=4 GB RAM • vivo Y21 5G class)",
        depthResolutionPx = 256,
        maxVideoWidth = 1280,
        maxVideoHeight = 720,
        targetFps = 24,
        maxStillEdgePx = 1920,
        maxConcurrentBitmaps = 2
    ),
    MID_RANGE(
        displayLabel = "Mid-Range (6–8 GB RAM)",
        depthResolutionPx = 384,
        maxVideoWidth = 1280,
        maxVideoHeight = 720,
        targetFps = 30,
        maxStillEdgePx = 2048,
        maxConcurrentBitmaps = 3
    ),
    FLAGSHIP(
        displayLabel = "Flagship (12+ GB RAM)",
        depthResolutionPx = 518,
        maxVideoWidth = 1920,
        maxVideoHeight = 1080,
        targetFps = 30,
        maxStillEdgePx = 2560,
        maxConcurrentBitmaps = 4
    )
}

data class DeviceRenderProfile(
    val totalRamBytes: Long,
    val tier: HardwareTier,
    val thermalStatus: Int,
    val requiresThermalCooldown: Boolean
) {
    val totalRamGb: Double
        get() = totalRamBytes / (1024.0 * 1024.0 * 1024.0)

    fun resolveVideoDimensions(aspect: AspectRatioPreset, requestedResolution: String = "720p"): Pair<Int, Int> {
        val prefer1080p = requestedResolution.equals("1080p", ignoreCase = true) ||
            requestedResolution.equals("4k", ignoreCase = true)
        return when (aspect) {
            AspectRatioPreset.RATIO_9_16 -> {
                if (tier == HardwareTier.FLAGSHIP && prefer1080p) 1088 to 1920 else 720 to 1280
            }
            AspectRatioPreset.RATIO_1_1 -> {
                if (tier == HardwareTier.FLAGSHIP && prefer1080p) 1088 to 1088 else 1024 to 1024
            }
            AspectRatioPreset.RATIO_16_9 -> {
                if (tier == HardwareTier.FLAGSHIP && prefer1080p) 1920 to 1088 else 1280 to 720
            }
        }
    }

    fun resolveStillDimensions(aspect: AspectRatioPreset): Pair<Int, Int> = when (aspect) {
        AspectRatioPreset.RATIO_9_16 -> if (tier == HardwareTier.FLAGSHIP) 1440 to 2560 else 1080 to 1920
        AspectRatioPreset.RATIO_1_1 -> if (tier == HardwareTier.FLAGSHIP) 2048 to 2048 else 1440 to 1440
        AspectRatioPreset.RATIO_16_9 -> if (tier == HardwareTier.FLAGSHIP) 2560 to 1440 else 1920 to 1080
    }
}

/**
 * Classifies runtime physical RAM and thermal state for strict zero-OOM mobile execution
 * on 4 GB devices (like vivo Y21 5G) up to 12+ GB flagships.
 */
object DeviceCapabilityTier {

    const val FOUR_GB_BYTES = 4_500_000_000L
    const val TEN_GB_BYTES = 10_000_000_000L

    fun classifyRamBytes(totalMemBytes: Long): HardwareTier = when {
        totalMemBytes <= FOUR_GB_BYTES -> HardwareTier.ENTRY_LOW_RAM
        totalMemBytes >= TEN_GB_BYTES -> HardwareTier.FLAGSHIP
        else -> HardwareTier.MID_RANGE
    }

    fun detectProfile(context: Context): DeviceRenderProfile {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        val totalBytes = runCatching {
            am?.getMemoryInfo(memInfo)
            memInfo.totalMem.takeIf { it > 0L } ?: FOUR_GB_BYTES
        }.getOrDefault(FOUR_GB_BYTES)

        val thermal = currentThermalStatus(context)
        val tier = classifyRamBytes(totalBytes)
        return DeviceRenderProfile(
            totalRamBytes = totalBytes,
            tier = tier,
            thermalStatus = thermal,
            requiresThermalCooldown = thermal >= PowerManager.THERMAL_STATUS_SEVERE
        )
    }

    fun currentThermalStatus(context: Context): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return PowerManager.THERMAL_STATUS_NONE
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return PowerManager.THERMAL_STATUS_NONE
        return runCatching { pm.currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
    }

    fun shouldPauseForThermalCooldown(thermalStatus: Int): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE

    suspend fun awaitThermalCooldownIfNeeded(
        context: Context,
        onStatus: (String) -> Unit = {}
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        var checks = 0
        while (checks < 6) {
            val status = currentThermalStatus(context)
            if (status < PowerManager.THERMAL_STATUS_SEVERE) return
            onStatus("Device warm (thermal status $status) — cooling down 5s before next chapter...")
            delay(5_000L)
            checks++
        }
    }
}
