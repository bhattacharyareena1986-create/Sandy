package com.example.fusion

import com.example.orchestration.IntelligentRouter

/**
 * Authoritative Priority Formula & Super-Fusion Engine Catalog.
 * Priority order:
 *  #1 Carbon 4 (default flagship custom formula)
 *  #2 Gemini 4 Neon (custom 1M systems formula)
 *  #3 GPT-6.3 Astra (custom persistent AV formula)
 *  #4 Claude Opus 5.5 (custom security refactor formula)
 *  #5 SUPER MIXED MULTI MODEL (Master Super-Fusion uniting Carbon + Neon + Astra + Opus across all active APIs)
 */
object FrontierEngineId {
    const val ASTRA_6_3 = "astra-6-3-compound"
    const val NEON_4 = "neon-4-compound"
    const val CARBON_4 = "carbon-4-compound"
    const val OPUS_5_5 = "opus-5-5-compound"
    const val SUPER_MIXED = IntelligentRouter.SUPER_MIXED_ENGINE_ID
}

enum class EngineTierMode(val label: String) {
    FREE_POOL("Free Pool"),
    HYBRID("Hybrid"),
    PAID_FRONTIER("Live Paid API")
}

data class EngineLiveApiFlags(
    val astra63LiveApi: Boolean = false,
    val neon4LiveApi: Boolean = false,
    val carbon4LiveApi: Boolean = false,
    val opus55LiveApi: Boolean = false
)

data class ProviderPoolHealthItem(
    val provider: String,
    val model: String,
    val tier: String, // "free" | "paid"
    val cooldownUntil: Long? = null
)

data class EngineRuntimeStatus(
    val activeTier: EngineTierMode = EngineTierMode.FREE_POOL,
    val engines: EngineLiveApiFlags = EngineLiveApiFlags(),
    val healthyProviders: List<ProviderPoolHealthItem> = emptyList(),
    val carbon4Ready: Boolean = true
)

data class EngineCognitiveModule(
    val id: String,
    val displayName: String,
    val description: String,
    val enabledByDefault: Boolean = true
)

data class EngineControlOverrides(
    val astraPersistentMode: Boolean = false,
    val useMaxEffortCeiling: Boolean = false,
    val disabledModuleIds: Set<String> = emptySet()
)

data class FrontierEngineDescriptor(
    val id: String,
    val rank: Int,
    val displayName: String,
    val canonicalModelId: String,
    val developer: String,
    val scoreBadge: String,
    val subLabel: String,
    val isDefault: Boolean = false,
    val modules: List<EngineCognitiveModule>
)

object FrontierEngineCatalog {

    val topFrontierEngines: List<FrontierEngineDescriptor> by lazy {
        listOf(
            FrontierEngineDescriptor(
                id = FrontierEngineId.CARBON_4,
                rank = 1,
                displayName = "Carbon 4",
                canonicalModelId = "gemini-4-carbon",
                developer = "Google DeepMind",
                scoreBadge = "FORMULA + ALL APIs",
                subLabel = "Deep RMoA Formula + NVIDIA Kimi K3.1 + OpenRouter Nemotron Ultra + Groq GPT-OSS 120B + Gemini",
                isDefault = true,
                modules = Carbon4Blueprints.getBlueprints().map {
                    EngineCognitiveModule(
                        id = it.id,
                        displayName = it.displayName,
                        description = it.systemDirective,
                        enabledByDefault = it.enabledByDefault
                    )
                }
            ),
            FrontierEngineDescriptor(
                id = FrontierEngineId.NEON_4,
                rank = 2,
                displayName = "Gemini 4 Neon",
                canonicalModelId = "gemini-4-neon",
                developer = "Google DeepMind",
                scoreBadge = "FORMULA + ALL APIs",
                subLabel = "Unified 1M Systems Formula + Groq LPU + OpenRouter GLM 5.3 + NVIDIA Qwen4 + Gemini",
                isDefault = false,
                modules = Neon4Blueprints.getBlueprints().map {
                    EngineCognitiveModule(
                        id = it.id,
                        displayName = it.displayName,
                        description = it.systemDirective,
                        enabledByDefault = it.enabledByDefault
                    )
                }
            ),
            FrontierEngineDescriptor(
                id = FrontierEngineId.ASTRA_6_3,
                rank = 3,
                displayName = "GPT-6.3 Astra",
                canonicalModelId = "gpt-6.3-astra",
                developer = "OpenAI",
                scoreBadge = "FORMULA + ALL APIs",
                subLabel = "Independent Judgment • Persistent AV + Multi-Provider Pool",
                isDefault = false,
                modules = Astra63Blueprints.getBlueprints().map {
                    EngineCognitiveModule(
                        id = it.id,
                        displayName = it.displayName,
                        description = it.systemDirective,
                        enabledByDefault = it.enabledByDefault
                    )
                }
            ),
            FrontierEngineDescriptor(
                id = FrontierEngineId.OPUS_5_5,
                rank = 4,
                displayName = "Claude Opus 5.5",
                canonicalModelId = "claude-opus-5-5",
                developer = "Anthropic",
                scoreBadge = "FORMULA + ALL APIs",
                subLabel = "Refactor Lead • Injection Shield & Vision + Multi-Provider Pool",
                isDefault = false,
                modules = Opus55Blueprints.getBlueprints().map {
                    EngineCognitiveModule(
                        id = it.id,
                        displayName = it.displayName,
                        description = it.systemDirective,
                        enabledByDefault = it.enabledByDefault
                    )
                }
            )
        )
    }

    val superMixedFusionEngine: FrontierEngineDescriptor by lazy {
        val combinedModules = (
            Carbon4Blueprints.getBlueprints().take(2).map {
                EngineCognitiveModule(it.id, it.displayName, it.systemDirective, it.enabledByDefault)
            } +
                AdaptiveBlueprintRegistry.getBlueprints().take(2).map {
                    EngineCognitiveModule(it.id, it.displayName, it.systemDirective, it.enabledByDefault)
                } +
                Neon4Blueprints.getBlueprints().take(2).map {
                    EngineCognitiveModule(it.id, it.displayName, it.systemDirective, it.enabledByDefault)
                }
            ).distinctBy { it.id }

        FrontierEngineDescriptor(
            id = FrontierEngineId.SUPER_MIXED,
            rank = 5,
            displayName = "SUPER MIXED MULTI MODEL",
            canonicalModelId = "super-mixed-multi-model",
            developer = "Carbon + Neon + Astra + Opus",
            scoreBadge = "SUPER FUSION",
            subLabel = "Unites all $0.00 active free models across Gemini + NVIDIA + OpenRouter + Groq",
            isDefault = false,
            modules = combinedModules
        )
    }

    val allTopFormulaAndFusionEngines: List<FrontierEngineDescriptor> by lazy {
        topFrontierEngines + superMixedFusionEngine
    }

    fun normalizeEngineId(rawId: String?): String = when (rawId) {
        null, "" -> IntelligentRouter.SUPER_MIXED_ENGINE_ID
        else -> rawId
    }

    fun isCompoundEngineId(engineId: String?): Boolean {
        val normalized = normalizeEngineId(engineId)
        return normalized == IntelligentRouter.SUPER_MIXED_ENGINE_ID ||
            allTopFormulaAndFusionEngines.any { it.id == normalized }
    }

    fun findEngine(engineId: String?): FrontierEngineDescriptor? {
        val normalized = normalizeEngineId(engineId)
        return allTopFormulaAndFusionEngines.find { it.id == normalized }
    }

    fun displayLabelFor(engineId: String?): String {
        val desc = findEngine(engineId) ?: return "SUPER MIXED MULTI MODEL"
        return desc.displayName
    }

    fun liveTierLabelForEngine(engineId: String, status: EngineRuntimeStatus): String {
        val normalized = normalizeEngineId(engineId)
        val hasDirectPaidKey = when (normalized) {
            FrontierEngineId.ASTRA_6_3 -> status.engines.astra63LiveApi
            FrontierEngineId.NEON_4 -> status.engines.neon4LiveApi
            FrontierEngineId.CARBON_4 -> status.engines.carbon4LiveApi
            FrontierEngineId.OPUS_5_5 -> status.engines.opus55LiveApi
            FrontierEngineId.SUPER_MIXED -> status.engines.carbon4LiveApi ||
                status.engines.astra63LiveApi ||
                status.engines.neon4LiveApi ||
                status.engines.opus55LiveApi
            else -> false
        }
        return when {
            hasDirectPaidKey && status.activeTier == EngineTierMode.PAID_FRONTIER -> EngineTierMode.PAID_FRONTIER.label
            hasDirectPaidKey -> EngineTierMode.HYBRID.label
            status.activeTier == EngineTierMode.HYBRID -> EngineTierMode.HYBRID.label
            else -> EngineTierMode.FREE_POOL.label
        }
    }
}
