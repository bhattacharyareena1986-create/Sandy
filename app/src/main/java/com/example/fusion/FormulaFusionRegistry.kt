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
            engineSummary = "Carbon 4 RMoA formula + NVIDIA Nemotron 70B + OpenRouter DeepSeek R1 + Groq GPT-OSS 120B + Gemini 2.5 Pro",
            preferredSubModelIds = listOf(
                "nvidia_nim_llama_3_1_nemotron_70b",
                "openrouter_deepseek_r1_free",
                "groq_openai_gpt_oss_120b",
                "firebase_gemini_2_5_pro"
            ),
            failoverModelIds = listOf(
                "openrouter_llama_3_3_70b_free",
                "nvidia_nim_llama_3_3_70b_instruct",
                "groq_llama_3_3_70b_versatile",
                "firebase_gemini_2_5_flash",
                "openrouter_free_auto",
                "firebase_gemini_2_5_flash_lite"
            )
        ),
        FormulaFusionProfile(
            formulaId = FrontierEngineId.NEON_4,
            rank = 2,
            displayName = "Gemini 4 Neon",
            badgeLabel = "FORMULA + ALL APIs",
            roleSummary = "Ultra-Fast Unified-Context Multimodal & High-Throughput Systems",
            engineSummary = "Neon formula + Groq GPT-OSS 120B + Groq Llama 3.3 70B + OpenRouter Llama 3.3 70B + NVIDIA Llama 3.3 70B + Gemini 2.5 Flash",
            preferredSubModelIds = listOf(
                "groq_openai_gpt_oss_120b",
                "groq_llama_3_3_70b_versatile",
                "openrouter_llama_3_3_70b_free",
                "nvidia_nim_llama_3_3_70b_instruct",
                "firebase_gemini_2_5_flash"
            ),
            failoverModelIds = listOf(
                "groq_llama_3_1_8b_instant",
                "groq_openai_gpt_oss_20b",
                "firebase_gemini_2_5_pro",
                "openrouter_gemma_3_27b_free",
                "firebase_gemini_2_5_flash_lite"
            )
        ),
        FormulaFusionProfile(
            formulaId = FrontierEngineId.ASTRA_6_3,
            rank = 3,
            displayName = "GPT-6.3 Astra",
            badgeLabel = "FORMULA + ALL APIs",
            roleSummary = "Independent Judgment & Persistent Verification Loop",
            engineSummary = "Astra persistent verification formula + NVIDIA Nemotron 70B + OpenRouter DeepSeek R1 + Groq GPT-OSS 120B + Gemini 2.5 Pro",
            preferredSubModelIds = listOf(
                "nvidia_nim_llama_3_1_nemotron_70b",
                "openrouter_deepseek_r1_free",
                "groq_openai_gpt_oss_120b",
                "firebase_gemini_2_5_pro"
            ),
            failoverModelIds = listOf(
                "openrouter_llama_3_3_70b_free",
                "groq_llama_3_3_70b_versatile",
                "nvidia_nim_llama_3_3_70b_instruct",
                "firebase_gemini_2_5_flash",
                "openrouter_free_auto"
            )
        ),
        FormulaFusionProfile(
            formulaId = FrontierEngineId.OPUS_5_5,
            rank = 4,
            displayName = "Claude Opus 5.5",
            badgeLabel = "FORMULA + ALL APIs",
            roleSummary = "Architecture Refactor Lead, Injection Shield & Vision Reasoning",
            engineSummary = "Opus security refactor formula + OpenRouter DeepSeek R1 + Mistral Codestral + NVIDIA Nemotron 70B + Groq Llama 3.3 70B + Gemini 2.5 Pro",
            preferredSubModelIds = listOf(
                "openrouter_deepseek_r1_free",
                "mistral_codestral_latest",
                "nvidia_nim_llama_3_1_nemotron_70b",
                "groq_llama_3_3_70b_versatile",
                "firebase_gemini_2_5_pro"
            ),
            failoverModelIds = listOf(
                "openrouter_llama_3_3_70b_free",
                "nvidia_nim_llama_3_3_70b_instruct",
                "groq_openai_gpt_oss_120b",
                "firebase_gemini_2_5_flash",
                "openrouter_free_auto"
            )
        ),
        FormulaFusionProfile(
            formulaId = IntelligentRouter.SUPER_MIXED_ENGINE_ID,
            rank = 5,
            displayName = "SUPER MIXED MULTI MODEL",
            badgeLabel = "SUPER FUSION",
            roleSummary = "Master Super-Fusion uniting Carbon 4 + Gemini 4 Neon + Astra + Opus across ALL free APIs",
            engineSummary = "Unites Carbon + Neon + Astra + Opus across NVIDIA (Nemotron 70B) + OpenRouter (DeepSeek R1, Llama 3.3 70B) + Groq (GPT-OSS 120B, Llama 3.3 70B) + Gemini 2.5 Pro",
            preferredSubModelIds = listOf(
                "nvidia_nim_llama_3_1_nemotron_70b",
                "openrouter_deepseek_r1_free",
                "openrouter_llama_3_3_70b_free",
                "groq_openai_gpt_oss_120b",
                "groq_llama_3_3_70b_versatile",
                "firebase_gemini_2_5_pro"
            ),
            failoverModelIds = listOf(
                "nvidia_nim_llama_3_3_70b_instruct",
                "openrouter_gemma_3_27b_free",
                "mistral_codestral_latest",
                "firebase_gemini_2_5_flash",
                "openrouter_free_auto",
                "firebase_gemini_2_5_flash_lite"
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
        "firebase_gemini_2_5_pro" -> "Flagship 1M Multimodal Reasoning & Code"
        "firebase_gemini_2_5_flash" -> "Fast 1M Context & Multimodal Tools"
        "firebase_gemini_2_5_flash_lite" -> "Ultra-Fast Failover & Low Latency"
        "firebase_gemma_3_27b_it" -> "Open-Weights General & Code"
        "nvidia_nim_llama_3_1_nemotron_70b" -> "70B Instruction & Deep Reasoning"
        "nvidia_nim_llama_3_3_70b_instruct" -> "128K General Coding & Synthesis"
        "openrouter_deepseek_r1_free" -> "Deep Chain-of-Thought Reasoning & Math"
        "openrouter_llama_3_3_70b_free" -> "128K Free Coding & Instruction"
        "openrouter_gemma_3_27b_free" -> "Multimodal Text & Visual Reasoning"
        "openrouter_free_auto" -> "Automatic OpenRouter Free Failover"
        "groq_openai_gpt_oss_120b" -> "Ultra-Fast High Reasoning on LPU"
        "groq_llama_3_3_70b_versatile" -> "Ultra-Fast 70B Versatile on LPU"
        "groq_llama_3_1_8b_instant" -> "Instant Low-Latency LPU Route"
        "groq_openai_gpt_oss_20b" -> "Sub-Second Light Fast Route"
        "mistral_codestral_latest" -> "Dedicated Code Generation & Refactor"
        "mistral_large_latest" -> "Flagship Mistral Reasoning & Text"
        "mistral_small_latest" -> "Fast General & JSON Route"
        "cerebras_llama_3_3_70b" -> "Wafer-Scale Ultra-Fast 70B"
        "cerebras_llama_3_1_8b" -> "Wafer-Scale Instant 8B"
        "cerebras_qwen_3_32b" -> "Wafer-Scale Reasoning & Code"
        else -> "General Free-Tier Text & Code"
    }
}
