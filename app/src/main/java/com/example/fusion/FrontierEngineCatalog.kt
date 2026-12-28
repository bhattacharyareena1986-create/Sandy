package com.example.fusion

import com.example.orchestration.IntelligentRouter

/**
 * Authoritative Priority Formula & Super-Fusion Engine Catalog.
 * Priority order:
 *  #1 Carbon 4 (default flagship custom formula)
 *  #2 Gemini 4 Neon (custom 1M systems formula)
 *  #3 GPT-6.3 Astra (custom persistent AV formula)
 *  #4 Claude Opus 5.5 (custom security refactor formula)
 *  #5 Fable 5.2 (Made by the Owner creative architecture & hybrid app/game formula)
 *  #6 SUPER MIXED MULTI MODEL (Master Super-Fusion uniting Carbon + Neon + Astra + Opus + Fable across all active APIs)
 */
object FrontierEngineId {
    const val ASTRA_6_3 = "astra-6-3-compound"
    const val NEON_4 = "neon-4-compound"
    const val CARBON_4 = "carbon-4-compound"
    const val OPUS_5_5 = "opus-5-5-compound"
    const val FABLE_5_2 = "fable-5-2-compound"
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
    val opus55LiveApi: Boolean = false,
    val fable52LiveApi: Boolean = false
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
                developer = "Made by the Owner",
                scoreBadge = "FORMULA + ALL APIs",
                subLabel = "Deep RMoA Formula + Gemini 3.8 Flash + Groq GPT-OSS 120B + OpenRouter Nemotron 3.5 + Cerebras GPT-OSS 120B",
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
                developer = "Made by the Owner",
                scoreBadge = "FORMULA + ALL APIs",
                subLabel = "Unified 1M Systems Formula + Gemini 3.8 Flash + Groq GPT-OSS 120B + OpenRouter Gemma 4 + Cerebras Qwen 3.8 27B",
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
                developer = "Made by the Owner",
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
                developer = "Made by the Owner",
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
            ),
            FrontierEngineDescriptor(
                id = FrontierEngineId.FABLE_5_2,
                rank = 5,
                displayName = "Fable 5.2",
                canonicalModelId = "fable-5.2-owner",
                developer = "Made by the Owner",
                scoreBadge = "OWNER FORMULA",
                subLabel = "Creative Architecture, Narrative World-Building & Hybrid App/Game Formula + All Free APIs",
                isDefault = false,
                modules = Fable52Engine.getBlueprints().map {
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
                } +
                Fable52Engine.getBlueprints().take(2).map {
                    EngineCognitiveModule(it.id, it.displayName, it.systemDirective, it.enabledByDefault)
                }
            ).distinctBy { it.id }

        FrontierEngineDescriptor(
            id = FrontierEngineId.SUPER_MIXED,
            rank = 6,
            displayName = "SUPER MIXED MULTI MODEL",
            canonicalModelId = "super-mixed-multi-model",
            developer = "Carbon + Neon + Astra + Opus + Fable",
            scoreBadge = "SUPER FUSION",
            subLabel = "Unites Carbon 4 + Neon 4 + Astra 6.3 + Opus 5.5 + Fable 5.2 across all $0.00 active free APIs",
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
            normalized.startsWith("owner-custom-") ||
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
            FrontierEngineId.FABLE_5_2 -> status.engines.fable52LiveApi
            FrontierEngineId.SUPER_MIXED -> status.engines.carbon4LiveApi ||
                status.engines.astra63LiveApi ||
                status.engines.neon4LiveApi ||
                status.engines.opus55LiveApi ||
                status.engines.fable52LiveApi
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
