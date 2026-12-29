package com.example.research

import com.example.fusion.FrontierEngineCatalog
import com.example.fusion.FrontierEngineId
import com.example.models.ModelMetadata
import com.example.models.ModelModality
import com.example.orchestration.ModelRegistry

/**
 * Active interaction mode inside the Live Voice / Camera / Screen Share / Agent experience.
 */
enum class LiveInteractionMode {
    VOICE,
    SCREEN_VIEW,
    SCOPED_AGENT
}

/**
 * Immutable routing decision produced by [UnifiedActiveModelRouter] for a single mode/turn.
 */
data class UnifiedModelRoute(
    val selectedEngineId: String,
    val effectiveEngineId: String,
    val badgeLabel: String,
    val isSuperMix: Boolean,
    val isMultimodal: Boolean,
    val usedVisionFallback: Boolean,
    val fallbackBannerMessage: String?,
    val usesLocalAccessibilityMatching: Boolean
)

/**
 * Pillar 6 — Unified Active-Model & Super Mix Router across Voice, Screen View, and Scoped Agent.
 *
 * Ensures ZERO hardcoded standalone model IDs inside LiveVoiceModeDialog, Screen View, or
 * ScopedAgentExecutor:
 * - Rule 1 (Multimodal selected): Route all 3 modes directly through the selected model.
 * - Rule 2 (Super Mix / compound engine selected): Route reasoning/analysis/planning through the
 *   active compound engine while keeping low-level Accessibility node matching strictly local/instant.
 * - Rule 3 (Text-only selected + Screen View frame): Auto-route the image frame through the app's
 *   configured default vision model (or Super Mix if none available) with a non-blocking banner.
 */
object UnifiedActiveModelRouter {

    const val THINKING_ACK_DELAY_MS: Long = 2_000L

    private val defaultRegistry: ModelRegistry by lazy { ModelRegistry() }

    fun defaultCatalog(): List<ModelMetadata> = defaultRegistry.getAllModels()

    fun resolveRoute(
        selectedModelId: String?,
        mode: LiveInteractionMode,
        requiresVisionFrame: Boolean,
        configuredVisionFallbackId: String? = null,
        availableModels: List<ModelMetadata> = defaultCatalog()
    ): UnifiedModelRoute {
        val normalized = FrontierEngineCatalog.normalizeEngineId(selectedModelId)
        val isSuperMix = normalized == FrontierEngineId.SUPER_MIXED
        val isCompound = FrontierEngineCatalog.isCompoundEngineId(normalized)
        val badgeLabel = buildBadgeLabel(normalized, availableModels)
        val localAccessibility = mode == LiveInteractionMode.SCOPED_AGENT

        // Rule 2: Super Mix or any Owner compound formula engine handles all 3 modes natively.
        if (isCompound) {
            return UnifiedModelRoute(
                selectedEngineId = normalized,
                effectiveEngineId = normalized,
                badgeLabel = badgeLabel,
                isSuperMix = isSuperMix,
                isMultimodal = true,
                usedVisionFallback = false,
                fallbackBannerMessage = null,
                usesLocalAccessibilityMatching = localAccessibility
            )
        }

        val selectedMeta = availableModels.firstOrNull { it.internalId == normalized }
            ?: runCatching { defaultRegistry.getModelById(normalized) }.getOrNull()
        val selectedSupportsVision = selectedMeta?.let {
            ModelModality.VISION in it.supportedModalities
        } ?: false

        // Rule 1: Direct multimodal model routes all 3 modes with zero fallback.
        if (selectedSupportsVision) {
            return UnifiedModelRoute(
                selectedEngineId = normalized,
                effectiveEngineId = normalized,
                badgeLabel = badgeLabel,
                isSuperMix = false,
                isMultimodal = true,
                usedVisionFallback = false,
                fallbackBannerMessage = null,
                usesLocalAccessibilityMatching = localAccessibility
            )
        }

        // Rule 3: Text-only model with a Screen View / Camera frame auto-routes the visual turn.
        if (requiresVisionFrame) {
            val selectedDisplay = selectedMeta?.modelName?.takeIf { it.isNotBlank() } ?: normalized
            val fallbackMeta = selectDefaultVisionModel(
                configuredVisionFallbackId = configuredVisionFallbackId,
                availableModels = availableModels
            )
            return if (fallbackMeta != null) {
                UnifiedModelRoute(
                    selectedEngineId = normalized,
                    effectiveEngineId = fallbackMeta.internalId,
                    badgeLabel = badgeLabel,
                    isSuperMix = false,
                    isMultimodal = false,
                    usedVisionFallback = true,
                    fallbackBannerMessage = "Screen frame auto-routed via ${fallbackMeta.modelName} ($selectedDisplay is text-only).",
                    usesLocalAccessibilityMatching = localAccessibility
                )
            } else if (!configuredVisionFallbackId.isNullOrBlank()) {
                UnifiedModelRoute(
                    selectedEngineId = normalized,
                    effectiveEngineId = configuredVisionFallbackId.trim(),
                    badgeLabel = badgeLabel,
                    isSuperMix = false,
                    isMultimodal = false,
                    usedVisionFallback = true,
                    fallbackBannerMessage = "Screen frame auto-routed via default vision model ($selectedDisplay is text-only).",
                    usesLocalAccessibilityMatching = localAccessibility
                )
            } else {
                UnifiedModelRoute(
                    selectedEngineId = normalized,
                    effectiveEngineId = FrontierEngineId.SUPER_MIXED,
                    badgeLabel = badgeLabel,
                    isSuperMix = false,
                    isMultimodal = false,
                    usedVisionFallback = true,
                    fallbackBannerMessage = "Screen frame auto-routed via Super Mix ($selectedDisplay is text-only).",
                    usesLocalAccessibilityMatching = localAccessibility
                )
            }
        }

        // Text-only model with no visual frame (e.g., Voice-only or Scoped Agent text reasoning).
        return UnifiedModelRoute(
            selectedEngineId = normalized,
            effectiveEngineId = normalized,
            badgeLabel = badgeLabel,
            isSuperMix = false,
            isMultimodal = false,
            usedVisionFallback = false,
            fallbackBannerMessage = null,
            usesLocalAccessibilityMatching = localAccessibility
        )
    }

    fun selectDefaultVisionModel(
        configuredVisionFallbackId: String? = null,
        availableModels: List<ModelMetadata> = defaultCatalog()
    ): ModelMetadata? {
        val activeVision = availableModels.filter {
            !it.isRetired && ModelModality.VISION in it.supportedModalities
        }
        if (activeVision.isEmpty()) return null
        if (!configuredVisionFallbackId.isNullOrBlank()) {
            activeVision.firstOrNull { it.internalId == configuredVisionFallbackId }?.let { return it }
        }
        return activeVision.firstOrNull { it.isStrictlyZeroCost && it.showInPrimaryDropdown }
            ?: activeVision.firstOrNull { it.isStrictlyZeroCost }
            ?: activeVision.firstOrNull { it.showInPrimaryDropdown }
            ?: activeVision.first()
    }

    fun buildBadgeLabel(
        selectedModelId: String?,
        availableModels: List<ModelMetadata> = defaultCatalog()
    ): String {
        val normalized = FrontierEngineCatalog.normalizeEngineId(selectedModelId)
        if (normalized == FrontierEngineId.SUPER_MIXED) {
            return "Engine: Super Mix"
        }
        if (FrontierEngineCatalog.isCompoundEngineId(normalized)) {
            return "Engine: ${FrontierEngineCatalog.displayLabelFor(normalized)}"
        }
        val meta = availableModels.firstOrNull { it.internalId == normalized }
            ?: runCatching { defaultRegistry.getModelById(normalized) }.getOrNull()
        val displayName = meta?.modelName?.takeIf { it.isNotBlank() } ?: normalized
        return "Engine: $displayName"
    }

    fun buildThinkingAck(languageTag: String): String = when {
        languageTag.startsWith("bn", ignoreCase = true) -> "এক সেকেন্ড, চেক করছি..."
        languageTag.startsWith("hi", ignoreCase = true) -> "एक सेकंड, देख रहा हूँ..."
        else -> "Just a second, checking on that..."
    }
}
