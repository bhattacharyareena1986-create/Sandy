package com.example.fusion

import com.example.models.HostingProvider
import com.example.models.ModelMetadata
import com.example.orchestration.IntelligentRouter

/**
 * Single Source of Truth defining the multi-provider fusion composition (+ sub-models across
 * Google Gemini, NVIDIA Build NIM, OpenRouter Free, and Groq) and cross-provider failover chains
 * for every Custom Formula & Super-Fusion engine.
 *
 * Used dynamically by BOTH orchestration routing (IntelligentRouter / SuperMixedEngine)
 * AND the Settings -> "Models & Fusion Report" UI.
 */
data class FormulaSubModelSlot(
    val internalModelId: String,
    val label: String,
    val hostingProvider: HostingProvider,
    val isAvailableInLivePool: Boolean = false
)

data class FormulaFusionProfile(
    val formulaId: String,
    val rank: Int,
    val displayName: String,
    val badgeLabel: String,
    val roleSummary: String,
    val engineSummary: String,
    val preferredSubModelIds: List<String>,
    val failoverModelIds: List<String>
)

data class ResolvedFormulaFusionPlan(
    val profile: FormulaFusionProfile,
    val activeSubModels: List<ModelMetadata>,
    val allSubModelSlots: List<FormulaSubModelSlot>,
    val activeFailoverChain: List<ModelMetadata>
)

object FormulaFusionRegistry {

    val primaryFreeProviders: List<HostingProvider> = listOf(
        HostingProvider.FIREBASE_AI_LOGIC,
        HostingProvider.OPENROUTER_FREE,
        HostingProvider.NVIDIA_NIM,
        HostingProvider.GROQ
    )

    val profiles: List<FormulaFusionProfile> = listOf(
        FormulaFusionProfile(
            formulaId = FrontierEngineId.CARBON_4,
            rank = 1,
            displayName = "Carbon 4",
            badgeLabel = "FORMULA + ALL APIs",
            roleSummary = "Flagship Deep RMoA & Coding Reasoning",
            engineSummary = "Carbon 4 RMoA formula + NVIDIA Kimi K3.1 Pro + OpenRouter Nemotron 3 Ultra + Groq GPT-OSS 120B + Gemini 4 Hydrogen",
            preferredSubModelIds = listOf(
                "nvidia_nim_kimi_k3_1_pro",
                "openrouter_nemotron_3_ultra_free",
                "groq_openai_gpt_oss_120b",
                "firebase_gemini_4_hydrogen"
            ),
            failoverModelIds = listOf(
                "openrouter_glm_5_3_free",
                "nvidia_nim_qwen4_35b_a3b",
                "groq_qwen3_8_27b",
                "firebase_gemini_3_8_flash",
                "openrouter_free_auto",
                "firebase_gemini_3_5_flash_lite"
            )
        ),
        FormulaFusionProfile(
            formulaId = FrontierEngineId.FABLE_5_2,
            rank = 2,
            displayName = "Fable 5.2",
            badgeLabel = "FORMULA + ALL APIs",
            roleSummary = "Adaptive Interleaved Narrative, Instruction & Structured XML Execution",
            engineSummary = "Fable 5.2 XML formula + OpenRouter Muse Ember 1.1 + NVIDIA Kimi K3.1 Pro + Groq GPT-OSS 120B + Gemini 4 Hydrogen",
            preferredSubModelIds = listOf(
                "openrouter_muse_ember_1_1_free",
                "nvidia_nim_kimi_k3_1_pro",
                "groq_openai_gpt_oss_120b",
                "firebase_gemini_4_hydrogen"
            ),
            failoverModelIds = listOf(
                "openrouter_flint_v1_1_free",
                "openrouter_nemotron_3_ultra_free",
                "nvidia_nim_qwen4_35b_a3b",
                "firebase_gemini_3_8_flash",
                "groq_openai_gpt_oss_20b",
                "openrouter_free_auto"
            )
        ),
        FormulaFusionProfile(
            formulaId = FrontierEngineId.NEON_4,
            rank = 3,
            displayName = "Gemini 4 Neon",
            badgeLabel = "FORMULA + ALL APIs",
            roleSummary = "Ultra-Fast Unified-Context Multimodal & High-Throughput Systems",
            engineSummary = "Neon formula + Groq GPT-OSS 120B + Groq Qwen 3.8 27B + OpenRouter GLM 5.3 + NVIDIA Qwen4 35B + Gemini 3.8 Flash",
            preferredSubModelIds = listOf(
                "groq_openai_gpt_oss_120b",
                "groq_qwen3_8_27b",
                "openrouter_glm_5_3_free",
                "nvidia_nim_qwen4_35b_a3b",
                "firebase_gemini_3_8_flash"
            ),
            failoverModelIds = listOf(
                "openrouter_nemotron_3_5_super_vl_free",
                "groq_openai_gpt_oss_20b",
                "firebase_gemini_4_hydrogen",
                "openrouter_gemma_4_31b_free",
                "firebase_gemini_3_5_flash_lite"
            )
        ),
        FormulaFusionProfile(
            formulaId = FrontierEngineId.ASTRA_6_3,
            rank = 4,
            displayName = "GPT-6.3 Astra",
            badgeLabel = "FORMULA + ALL APIs",
            roleSummary = "Independent Judgment & Persistent Verification Loop",
            engineSummary = "Astra persistent verification formula + NVIDIA Kimi K3.1 Pro + OpenRouter Muse Ember 1.1 + Groq GPT-OSS 120B + Gemini 4 Hydrogen",
            preferredSubModelIds = listOf(
                "nvidia_nim_kimi_k3_1_pro",
                "openrouter_muse_ember_1_1_free",
                "groq_openai_gpt_oss_120b",
                "firebase_gemini_4_hydrogen"
            ),
            failoverModelIds = listOf(
                "openrouter_nemotron_3_ultra_free",
                "groq_qwen3_8_27b",
                "nvidia_nim_qwen4_35b_a3b",
                "firebase_gemini_3_8_flash",
                "openrouter_free_auto"
            )
        ),
        FormulaFusionProfile(
            formulaId = FrontierEngineId.OPUS_5_5,
            rank = 5,
            displayName = "Claude Opus 5.5",
            badgeLabel = "FORMULA + ALL APIs",
            roleSummary = "Architecture Refactor Lead, Injection Shield & Vision Reasoning",
            engineSummary = "Opus security refactor formula + OpenRouter GLM 5.3 + Recursive Flint v1.1 + NVIDIA Kimi K3.1 Pro + Groq Qwen 3.8 27B + Gemini 4 Hydrogen",
            preferredSubModelIds = listOf(
                "openrouter_glm_5_3_free",
                "openrouter_flint_v1_1_free",
                "nvidia_nim_kimi_k3_1_pro",
                "groq_qwen3_8_27b",
                "firebase_gemini_4_hydrogen"
            ),
            failoverModelIds = listOf(
                "openrouter_muse_ember_1_1_free",
                "nvidia_nim_qwen4_35b_a3b",
                "groq_openai_gpt_oss_120b",
                "firebase_gemini_3_8_flash",
                "openrouter_free_auto"
            )
        ),
        FormulaFusionProfile(
            formulaId = IntelligentRouter.SUPER_MIXED_ENGINE_ID,
            rank = 6,
            displayName = "SUPER MIXED MULTI MODEL",
            badgeLabel = "SUPER FUSION",
            roleSummary = "Master Super-Fusion uniting Carbon 4 + Fable 5.2 + Gemini 4 Neon + Astra + Opus across ALL 4 APIs",
            engineSummary = "Unites Carbon + Fable 5.2 + Neon + Astra + Opus across NVIDIA (Kimi K3.1 Pro) + OpenRouter (Muse Ember 1.1, GLM 5.3, Nemotron 3 Ultra) + Groq (GPT-OSS 120B) + Gemini 4 Hydrogen",
            preferredSubModelIds = listOf(
                "nvidia_nim_kimi_k3_1_pro",
                "openrouter_muse_ember_1_1_free",
                "openrouter_glm_5_3_free",
                "openrouter_nemotron_3_ultra_free",
                "groq_openai_gpt_oss_120b",
                "firebase_gemini_4_hydrogen"
            ),
            failoverModelIds = listOf(
                "groq_qwen3_8_27b",
                "nvidia_nim_qwen4_35b_a3b",
                "openrouter_flint_v1_1_free",
                "firebase_gemini_3_8_flash",
                "openrouter_free_auto",
                "firebase_gemini_3_5_flash_lite"
            )
        )
    )

    fun getProfile(engineId: String?): FormulaFusionProfile {
        val normalized = FrontierEngineCatalog.normalizeEngineId(engineId)
        return profiles.find { it.formulaId == normalized }
            ?: profiles.last()
    }

    fun resolveForLivePool(
        engineId: String?,
        allRegistryModels: List<ModelMetadata>,
        healthyCandidates: List<ModelMetadata>
    ): ResolvedFormulaFusionPlan {
        val profile = getProfile(engineId)
        val registryById = allRegistryModels.associateBy { it.internalId }
        val healthyById = healthyCandidates.associateBy { it.internalId }

        val activeSubModels = profile.preferredSubModelIds.mapNotNull { healthyById[it] }
        val activeFailoverChain = (
            profile.failoverModelIds.mapNotNull { healthyById[it] } +
                healthyCandidates.filterNot { candidate ->
                    candidate.internalId in profile.preferredSubModelIds ||
                        candidate.internalId in profile.failoverModelIds
                }
            ).distinctBy { it.internalId }

        val allSlots = profile.preferredSubModelIds.mapNotNull { modelId ->
            val model = registryById[modelId] ?: return@mapNotNull null
            FormulaSubModelSlot(
                internalModelId = model.internalId,
                label = "${model.modelName} (${model.officialModelId})",
                hostingProvider = model.hostingProvider,
                isAvailableInLivePool = model.internalId in healthyById
            )
        }

        return ResolvedFormulaFusionPlan(
            profile = profile,
            activeSubModels = activeSubModels,
            allSubModelSlots = allSlots,
            activeFailoverChain = activeFailoverChain
        )
    }

    fun formatPrimaryStrength(model: ModelMetadata): String = when (model.internalId) {
        "firebase_gemini_4_hydrogen" -> "Flagship Multimodal Reasoning & Code"
        "firebase_gemini_3_8_flash" -> "Fast 1M Context & Multimodal Tools"
        "firebase_gemini_3_6_flash" -> "Balanced Speed & General Coding"
        "firebase_gemini_3_5_flash_lite" -> "Ultra-Fast Failover & Low Latency"
        "firebase_gemma_4_31b_it" -> "Open-Weights General & Code"
        "nvidia_nim_kimi_k3_1_pro" -> "1M Long-Context Coding & Research"
        "nvidia_nim_qwen4_35b_a3b" -> "MoE Coding & Vision-Language"
        "openrouter_muse_ember_1_1_free" -> "1M Reasoning, Vision & Tools"
        "openrouter_glm_5_3_free" -> "1M Deep Coding & Complex Text"
        "openrouter_nemotron_3_ultra_free" -> "550B Sparse MoE Deep Logic"
        "openrouter_nemotron_3_5_super_vl_free" -> "1M Vision-Language & Agentic Reasoning"
        "openrouter_gemma_4_31b_free" -> "262K Multimodal Text & Visual"
        "openrouter_flint_v1_1_free" -> "262K Recursive Logic & Refactor"
        "openrouter_nemotron_nano_reasoning_free" -> "Compact Reasoning Object Agent"
        "openrouter_free_auto" -> "Automatic OpenRouter Free Failover"
        "groq_openai_gpt_oss_120b" -> "Ultra-Fast High Reasoning on LPU"
        "groq_qwen3_8_27b" -> "Ultra-Fast Code, Logic & Math"
        "groq_openai_gpt_oss_20b" -> "Sub-Second Light Fast Route"
        else -> "General Free-Tier Text & Code"
    }
}
