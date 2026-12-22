package com.example.data.models

/**
 * Unified 5-level Manual Thinking Override dropdown options shared across
 * Playground, Image Studio (LUMINA APEX-X), and Video Studio (CHRONOS APEX-V).
 * App Generation remains intentionally untouched.
 */
enum class ThinkingLevelOption(
    val storageKey: String,
    val label: String,
    val shortLabel: String,
    val description: String,
    val badgeSymbol: String,
    val targetGear: Int,
    val minParallelModels: Int,
    val thinkingMode: ThinkingMode,
    val powerStop: PowerStop,
    val directorMaxTokens: Int,
    val enablePromptDirector: Boolean
) {
    AUTO_3_GEAR(
        storageKey = "AUTO_3_GEAR",
        label = "Auto (3-Gear Smart)",
        shortLabel = "Auto",
        description = "Instant Gear 1 for chat, Specialist Gear 2, Apex Gear 3 for hard tasks.",
        badgeSymbol = "⚡",
        targetGear = 0,
        minParallelModels = 1,
        thinkingMode = ThinkingMode.HIGH,
        powerStop = PowerStop.DEFAULT,
        directorMaxTokens = 320,
        enablePromptDirector = true
    ),
    NORMAL(
        storageKey = "NORMAL",
        label = "Normal Thinking",
        shortLabel = "Normal",
        description = "Fast single-pass reply or concise visual prompt refinement.",
        badgeSymbol = "○",
        targetGear = 1,
        minParallelModels = 1,
        thinkingMode = ThinkingMode.NORMAL,
        powerStop = PowerStop.DEFAULT,
        directorMaxTokens = 180,
        enablePromptDirector = false
    ),
    THINKING(
        storageKey = "THINKING",
        label = "Thinking",
        shortLabel = "Thinking",
        description = "Balanced reasoning with focused prompt planning.",
        badgeSymbol = "◔",
        targetGear = 2,
        minParallelModels = 2,
        thinkingMode = ThinkingMode.HIGH,
        powerStop = PowerStop.DEFAULT,
        directorMaxTokens = 420,
        enablePromptDirector = true
    ),
    HIGH(
        storageKey = "HIGH",
        label = "High Thinking",
        shortLabel = "High",
        description = "Deep multi-model verification or rich director storyboard.",
        badgeSymbol = "◑",
        targetGear = 3,
        minParallelModels = 4,
        thinkingMode = ThinkingMode.CRITICAL,
        powerStop = PowerStop.ULTIMATE_MAX_POWER,
        directorMaxTokens = 760,
        enablePromptDirector = true
    ),
    EXTREME_SUPER_POWERFUL(
        storageKey = "EXTREME_SUPER_POWERFUL",
        label = "Extreme Super Powerful Thinking",
        shortLabel = "Extreme",
        description = "Full active parallel quorum with exhaustive synthesis and direction.",
        badgeSymbol = "●",
        targetGear = 3,
        minParallelModels = 10,
        thinkingMode = ThinkingMode.SUPER_EXTREME,
        powerStop = PowerStop.MAXIMUM_POWER,
        directorMaxTokens = 1200,
        enablePromptDirector = true
    );

    companion object {
        fun fromStorageKey(key: String?): ThinkingLevelOption =
            entries.firstOrNull { it.storageKey.equals(key, ignoreCase = true) } ?: AUTO_3_GEAR
    }
}
