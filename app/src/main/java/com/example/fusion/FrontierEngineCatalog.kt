package com.example.fusion

import com.example.orchestration.IntelligentRouter

/**
 * Authoritative Priority Formula & Super-Fusion Engine Catalog.
 * Top priority order:
 *  #1 Carbon 4 (promoted default flagship custom formula)
 *  #2 Fable 5.2 (custom adaptive XML formula)
 *  #3 Gemini 4 Neon (custom 1M systems formula)
 *  #4 GPT-6.3 Astra (preserved custom persistent AV formula)
 *  #5 Claude Opus 5.5 (preserved custom security refactor formula)
 *  #6 SUPER MIXED MULTI MODEL (Master Super-Fusion uniting Carbon + Fable 5.2 + Neon + Astra + Opus across all 4 APIs)
 */
object FrontierEngineId {
    const val FABLE_5_2 = "fable-5-2-compound"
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
    val fable52LiveApi: Boolean = false,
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

    val topFiveEngines: List<FrontierEngineDescriptor> by lazy {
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
                id = FrontierEngineId.FABLE_5_2,
                rank = 2,
                displayName = "Fable 5.2",
                canonicalModelId = "claude-fable-5-2",
                developer = "Anthropic",
                scoreBadge = "FORMULA + ALL APIs",
                subLabel = "Adaptive XML Formula + OpenRouter Muse Ember 1.1 + NVIDIA Kimi K3.1 + Groq + Gemini",
                isDefault = false,
                modules = FableBlueprintRegistry.getBlueprints().map {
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
                rank = 3,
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
                rank = 4,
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
                rank = 5,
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
                FableBlueprintRegistry.getBlueprints().take(2).map {
                    EngineCognitiveModule(it.id, it.displayName, it.systemDirective, it.enabledByDefault)
                } +
                Neon4Blueprints.getBlueprints().take(2).map {
                    EngineCognitiveModule(it.id, it.displayName, it.systemDirective, it.enabledByDefault)
                }
            ).distinctBy { it.id }

        FrontierEngineDescriptor(
            id = FrontierEngineId.SUPER_MIXED,
            rank = 6,
            displayName = "SUPER MIXED MULTI MODEL",
            canonicalModelId = "super-mixed-multi-model",
            developer = "Carbon + Fable 5.2 + Neon + Astra + Opus",
            scoreBadge = "SUPER FUSION",
            subLabel = "Unites Carbon + Fable 5.2 + Neon across Gemini + NVIDIA + OpenRouter + Groq",
            isDefault = false,
            modules = combinedModules
        )
    }

    val allTopFormulaAndFusionEngines: List<FrontierEngineDescriptor> by lazy {
        topFiveEngines + superMixedFusionEngine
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
            FrontierEngineId.FABLE_5_2 -> status.engines.fable52LiveApi
            FrontierEngineId.ASTRA_6_3 -> status.engines.astra63LiveApi
            FrontierEngineId.NEON_4 -> status.engines.neon4LiveApi
            FrontierEngineId.CARBON_4 -> status.engines.carbon4LiveApi
            FrontierEngineId.OPUS_5_5 -> status.engines.opus55LiveApi
            FrontierEngineId.SUPER_MIXED -> status.engines.carbon4LiveApi ||
                status.engines.fable52LiveApi ||
                status.engines.neon4LiveApi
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
