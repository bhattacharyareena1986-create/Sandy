package com.example.repositories

import android.content.Context
import com.example.data.models.ThinkingLevelOption

enum class ThinkingLevelMode(val prefsKey: String) {
    PLAYGROUND("thinking_level_playground"),
    IMAGES("thinking_level_images"),
    VIDEO("thinking_level_video")
}

/**
 * Lightweight per-mode persistence for the unified 5-option Thinking Level Dropdown
 * across Playground, Images (LUMINA APEX-X), and Video (CHRONOS APEX-V).
 * Always defaults to [ThinkingLevelOption.AUTO_3_GEAR].
 */
object ThinkingLevelPreferences {
    private const val PREFS_NAME = "super_mixed_thinking_levels"

    fun load(context: Context, mode: ThinkingLevelMode): ThinkingLevelOption {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(mode.prefsKey, null) ?: return ThinkingLevelOption.AUTO_3_GEAR
        return ThinkingLevelOption.entries.firstOrNull { it.name == raw } ?: ThinkingLevelOption.AUTO_3_GEAR
    }

    fun save(context: Context, mode: ThinkingLevelMode, option: ThinkingLevelOption) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(mode.prefsKey, option.name)
            .apply()
    }
}
