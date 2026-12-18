package com.example.orchestration

import com.example.models.FreeTierEligibility
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.models.ModelCapabilityProfile
import com.example.models.ModelMetadata
import com.example.models.ModelModality
import com.example.models.OriginCompany
import java.util.concurrent.ConcurrentHashMap

/**
 * Central catalog tracking all 14 mandatory free-tier metadata fields per model,
 * strictly separating originCompany from hostingProvider across 6+ providers.
 */
class ModelRegistry {

    private val models = ConcurrentHashMap<String, ModelMetadata>()

    init {
        seedInitialCatalog().forEach { models[it.internalId] = it }
    }

    fun getAllModels(): List<ModelMetadata> =
        models.values.sortedWith(
            compareBy<ModelMetadata> { it.freeTierEligibility == FreeTierEligibility.PAID_ONLY }
                .thenBy { it.hostingProvider.ordinal }
                .thenByDescending { it.capabilityProfile.compositeScore }
        )

    fun getModelById(internalId: String): ModelMetadata? = models[internalId]

    fun getModelsByProvider(provider: HostingProvider): List<ModelMetadata> =
        models.values.filter { it.hostingProvider == provider }

    fun updateAvailability(internalId: String, status: ModelAvailabilityStatus) {
        models.computeIfPresent(internalId) { _, existing ->
            if (existing.freeTierEligibility == FreeTierEligibility.PAID_ONLY &&
                status == ModelAvailabilityStatus.FREE_API_AVAILABLE
            ) {
                existing.copy(availabilityStatus = ModelAvailabilityStatus.PAID_API_ONLY)
            } else {
                existing.copy(availabilityStatus = status)
            }
        }
    }

    fun updateProviderAvailability(provider: HostingProvider, status: ModelAvailabilityStatus) {
        models.keys.forEach { key ->
            val current = models[key] ?: return@forEach
            if (current.hostingProvider == provider &&
                current.freeTierEligibility != FreeTierEligibility.PAID_ONLY
            ) {
                models[key] = current.copy(availabilityStatus = status)
            }
        }
    }

    fun markModelAsPaidAndDisable(internalId: String, inputPrice: Double, outputPrice: Double) {
        models.computeIfPresent(internalId) { _, existing ->
            existing.copy(
                inputPricePer1M = inputPrice,
                outputPricePer1M = outputPrice,
                freeTierEligibility = FreeTierEligibility.PAID_ONLY,
                availabilityStatus = ModelAvailabilityStatus.PAID_API_ONLY,
                isPromotedStable = false
            )
        }
    }

    fun markModelRetired(internalId: String, replacementNote: String = "Retired upstream") {
        models.computeIfPresent(internalId) { _, existing ->
            existing.copy(
                isRetired = true,
                isPromotedStable = false,
                availabilityStatus = ModelAvailabilityStatus.FREE_API_UNAVAILABLE,
                rateLimits = replacementNote
            )
        }
    }

    fun findBestReplacementFor(
        retiredOrLimited: ModelMetadata,
        configuredProviders: Set<HostingProvider>
    ): ModelMetadata? {
        return getAllModels()
            .filter { candidate ->
                candidate.internalId != retiredOrLimited.internalId &&
                    candidate.isStrictlyZeroCost &&
                    candidate.isPromotedStable &&
                    candidate.hostingProvider in configuredProviders &&
                    candidate.availabilityStatus == ModelAvailabilityStatus.FREE_API_AVAILABLE
            }
            .sortedWith(
                compareByDescending<ModelMetadata> { it.originCompany == retiredOrLimited.originCompany }
                    .thenByDescending { it.capabilityProfile.weightedRankingScore }
            )
            .firstOrNull()
    }

    fun upsertValidatedFreeModel(model: ModelMetadata) {
        require(model.isStrictlyZeroCost) {
            "Refusing to register non-zero cost model ${model.modelName} as free."
        }
        models[model.internalId] = model
    }

    companion object {
        private const val VERIFIED_TS = "2026-12-16T00:00:00Z"

        fun seedInitialCatalog(): List<ModelMetadata> = listOf(
            // 1. GOOGLE GEMINI via Firebase AI Logic (Zero-Config Day-1 Anchor; zero deprecated 2.5 or argon)
            ModelMetadata(
                internalId = "firebase_gemini_4_hydrogen",
                modelName = "Gemini 4 Hydrogen",
                originCompany = OriginCompany.GOOGLE,
                hostingProvider = HostingProvider.FIREBASE_AI_LOGIC,
                officialModelId = "gemini-4-hydrogen",
                apiEndpoint = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "Google AI / Firebase AI Logic Free Tier",
                contextWindow = 1_048_576,
                supportedModalities = setOf(
                    ModelModality.TEXT, ModelModality.CODE, ModelModality.VISION, ModelModality.JSON_MODE
                ),
                availabilityStatus = ModelAvailabilityStatus.FREE_API_AVAILABLE,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://aistudio.google.com/docs/models",
                version = "4.0-hydrogen",
                capabilityProfile = ModelCapabilityProfile(
                    reasoningScore = 96,
                    codingScore = 94,
                    mathScore = 94,
                    multilingualScore = 96,
                    speedScore = 88,
                    synthesisScore = 96,
                    accuracyScore = 96,
                    instructionScore = 96,
                    reliabilityScore = 96,
                    researchToolsScore = 94
                ),
                supportsNativeThinking = true,
                reasoningEffortParamSupported = true,
                supportsXhighEffort = true
            ),
            ModelMetadata(
                internalId = "firebase_gemini_3_8_flash",
                modelName = "Gemini 3.8 Flash",
                originCompany = OriginCompany.GOOGLE,
                hostingProvider = HostingProvider.FIREBASE_AI_LOGIC,
                officialModelId = "gemini-3.8-flash",
                apiEndpoint = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "Google AI / Firebase AI Logic Free Tier",
                contextWindow = 1_048_576,
                supportedModalities = setOf(
                    ModelModality.TEXT, ModelModality.CODE, ModelModality.VISION, ModelModality.JSON_MODE
                ),
                availabilityStatus = ModelAvailabilityStatus.FREE_API_AVAILABLE,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://aistudio.google.com/docs/models",
                version = "3.8-flash",
                capabilityProfile = ModelCapabilityProfile(
                    reasoningScore = 91,
                    codingScore = 90,
                    mathScore = 89,
                    multilingualScore = 93,
                    speedScore = 93,
                    synthesisScore = 91,
                    accuracyScore = 91,
                    instructionScore = 91,
                    reliabilityScore = 95,
                    researchToolsScore = 89
                ),
                supportsNativeThinking = true,
                reasoningEffortParamSupported = true
            ),
            ModelMetadata(
                internalId = "firebase_gemini_3_6_flash",
                modelName = "Gemini 3.6 Flash",
                originCompany = OriginCompany.GOOGLE,
                hostingProvider = HostingProvider.FIREBASE_AI_LOGIC,
                officialModelId = "gemini-3.6-flash",
                apiEndpoint = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "Google AI / Firebase AI Logic Free Tier",
                contextWindow = 1_048_576,
                supportedModalities = setOf(
                    ModelModality.TEXT, ModelModality.CODE, ModelModality.VISION, ModelModality.JSON_MODE
                ),
                availabilityStatus = ModelAvailabilityStatus.FREE_API_AVAILABLE,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://aistudio.google.com/docs/models",
                version = "3.6-flash",
                capabilityProfile = ModelCapabilityProfile(
                    reasoningScore = 87,
                    codingScore = 87,
                    mathScore = 86,
                    multilingualScore = 90,
                    speedScore = 94,
                    synthesisScore = 88,
                    accuracyScore = 87,
                    instructionScore = 89,
                    reliabilityScore = 94,
                    researchToolsScore = 86
                ),
                supportsNativeThinking = true,
                reasoningEffortParamSupported = true
            ),
            ModelMetadata(
                internalId = "firebase_gemini_3_5_flash_lite",
                modelName = "Gemini 3.5 Flash-Lite",
                originCompany = OriginCompany.GOOGLE,
                hostingProvider = HostingProvider.FIREBASE_AI_LOGIC,
                officialModelId = "gemini-3.5-flash-lite",
                apiEndpoint = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "Firebase AI Logic Free Tier (Ultra-fast failover)",
                contextWindow = 1_048_576,
                supportedModalities = setOf(
                    ModelModality.TEXT, ModelModality.CODE, ModelModality.VISION, ModelModality.JSON_MODE
                ),
                availabilityStatus = ModelAvailabilityStatus.FREE_API_AVAILABLE,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://aistudio.google.com/docs/models",
                version = "3.5-flash-lite",
                capabilityProfile = ModelCapabilityProfile(
                    reasoningScore = 82,
                    codingScore = 83,
                    mathScore = 81,
                    multilingualScore = 88,
                    speedScore = 98,
                    synthesisScore = 85,
                    accuracyScore = 83,
                    instructionScore = 86,
                    reliabilityScore = 95,
                    researchToolsScore = 81
                ),
                supportsNativeThinking = true,
                reasoningEffortParamSupported = true
            ),
            ModelMetadata(
                internalId = "firebase_gemma_4_31b_it",
                modelName = "Gemma 4 31B IT",
                originCompany = OriginCompany.GOOGLE,
                hostingProvider = HostingProvider.FIREBASE_AI_LOGIC,
                officialModelId = "gemma-4-31b-it",
                apiEndpoint = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "Google AI Open Weights Free Tier",
                contextWindow = 131_072,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.FREE_API_AVAILABLE,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://aistudio.google.com/docs/models",
                version = "gemma-4-31b-it",
                capabilityProfile = ModelCapabilityProfile(
                    reasoningScore = 85,
                    codingScore = 86,
                    mathScore = 84,
                    multilingualScore = 88,
                    speedScore = 91,
                    synthesisScore = 86,
                    accuracyScore = 85,
                    instructionScore = 87,
                    reliabilityScore = 92,
                    researchToolsScore = 82
                )
            ),

            // 2. GROQCLOUD FREE TIER (https://api.groq.com/openai/v1/chat/completions)
            ModelMetadata(
                internalId = "groq_openai_gpt_oss_120b",
                modelName = "GPT-OSS 120B (Groq)",
                originCompany = OriginCompany.OPENAI,
                hostingProvider = HostingProvider.GROQ,
                officialModelId = "openai/gpt-oss-120b",
                apiEndpoint = "https://api.groq.com/openai/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "Groq Free LPU Tier (headers reported)",
                contextWindow = 131_072,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://console.groq.com/docs/models",
                version = "gpt-oss-120b",
                capabilityProfile = ModelCapabilityProfile(94, 92, 92, 88, 96, 93, accuracyScore = 94, instructionScore = 93, reliabilityScore = 92, researchToolsScore = 89),
                supportsNativeThinking = true,
                reasoningEffortParamSupported = true,
                supportsXhighEffort = true,
                groqParsedReasoningRequired = true
            ),
            ModelMetadata(
                internalId = "groq_qwen3_8_27b",
                modelName = "Qwen 3.8 27B (Groq)",
                originCompany = OriginCompany.ALIBABA,
                hostingProvider = HostingProvider.GROQ,
                officialModelId = "qwen/qwen3.8-27b",
                apiEndpoint = "https://api.groq.com/openai/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "Groq Free LPU Tier",
                contextWindow = 131_072,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://console.groq.com/docs/models",
                version = "qwen3.8-27b",
                capabilityProfile = ModelCapabilityProfile(90, 92, 90, 88, 94, 89, accuracyScore = 90, instructionScore = 89, reliabilityScore = 90, researchToolsScore = 86),
                supportsNativeThinking = true,
                reasoningEffortParamSupported = true,
                groqParsedReasoningRequired = true
            ),
            ModelMetadata(
                internalId = "groq_openai_gpt_oss_20b",
                modelName = "GPT-OSS 20B (Groq)",
                originCompany = OriginCompany.OPENAI,
                hostingProvider = HostingProvider.GROQ,
                officialModelId = "openai/gpt-oss-20b",
                apiEndpoint = "https://api.groq.com/openai/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "Groq Free LPU Tier",
                contextWindow = 131_072,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://console.groq.com/docs/models",
                version = "gpt-oss-20b",
                capabilityProfile = ModelCapabilityProfile(86, 86, 85, 83, 98, 85, accuracyScore = 86, instructionScore = 86, reliabilityScore = 90, researchToolsScore = 83),
                supportsNativeThinking = true,
                reasoningEffortParamSupported = true,
                groqParsedReasoningRequired = true
            ),

            // 2B. NVIDIA BUILD (NIM) FREE DEVELOPER TIER (https://integrate.api.nvidia.com/v1/chat/completions)
            ModelMetadata(
                internalId = "nvidia_nim_kimi_k3_1_pro",
                modelName = "Kimi K3.1 Pro (NVIDIA NIM)",
                originCompany = OriginCompany.MOONSHOT_AI,
                hostingProvider = HostingProvider.NVIDIA_NIM,
                officialModelId = "moonshotai/kimi-k3.1-pro",
                apiEndpoint = "https://integrate.api.nvidia.com/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "NVIDIA Build Developer Free Credits (40 RPM)",
                contextWindow = 1_048_576,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://build.nvidia.com/explore/discover",
                version = "kimi-k3.1-pro",
                capabilityProfile = ModelCapabilityProfile(93, 93, 91, 90, 86, 92, accuracyScore = 93, instructionScore = 92, reliabilityScore = 90, researchToolsScore = 89)
            ),
            ModelMetadata(
                internalId = "nvidia_nim_qwen4_35b_a3b",
                modelName = "Qwen4 35B A3B (NVIDIA NIM)",
                originCompany = OriginCompany.ALIBABA,
                hostingProvider = HostingProvider.NVIDIA_NIM,
                officialModelId = "Qwen4-35B-A3B",
                apiEndpoint = "https://integrate.api.nvidia.com/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "NVIDIA Build Developer Free Credits (40 RPM)",
                contextWindow = 131_072,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.VISION, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://build.nvidia.com/explore/discover",
                version = "Qwen4-35B-A3B",
                capabilityProfile = ModelCapabilityProfile(91, 92, 91, 89, 90, 90, accuracyScore = 91, instructionScore = 90, reliabilityScore = 90, researchToolsScore = 87)
            ),

            // 3. OPENROUTER FREE COLLECTION (:free and openrouter/free strictly enforced)
            ModelMetadata(
                internalId = "openrouter_muse_ember_1_1_free",
                modelName = "Muse Ember 1.1 (Free)",
                originCompany = OriginCompany.META,
                hostingProvider = HostingProvider.OPENROUTER_FREE,
                officialModelId = "meta/muse-ember-1.1:free",
                apiEndpoint = "https://openrouter.ai/api/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PROMOTIONAL_FREE,
                rateLimits = "OpenRouter :free pool ($0.00/M)",
                contextWindow = 1_048_576,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.VISION, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://openrouter.ai/collections/free-models",
                version = "muse-ember-1.1",
                capabilityProfile = ModelCapabilityProfile(94, 93, 92, 90, 86, 94, accuracyScore = 94, instructionScore = 93, reliabilityScore = 90, researchToolsScore = 91),
                supportsNativeThinking = true,
                reasoningEffortParamSupported = true
            ),
            ModelMetadata(
                internalId = "openrouter_glm_5_3_free",
                modelName = "GLM 5.3 (Free)",
                originCompany = OriginCompany.Z_AI,
                hostingProvider = HostingProvider.OPENROUTER_FREE,
                officialModelId = "z-ai/glm-5.3:free",
                apiEndpoint = "https://openrouter.ai/api/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PROMOTIONAL_FREE,
                rateLimits = "OpenRouter :free pool ($0.00/M)",
                contextWindow = 1_048_576,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://openrouter.ai/collections/free-models",
                version = "glm-5.3",
                capabilityProfile = ModelCapabilityProfile(94, 95, 92, 89, 85, 93, accuracyScore = 94, instructionScore = 93, reliabilityScore = 90, researchToolsScore = 90),
                supportsNativeThinking = true,
                reasoningEffortParamSupported = true
            ),
            ModelMetadata(
                internalId = "openrouter_nemotron_3_ultra_free",
                modelName = "Nemotron 3 Ultra 550B (Free)",
                originCompany = OriginCompany.NVIDIA,
                hostingProvider = HostingProvider.OPENROUTER_FREE,
                officialModelId = "nvidia/nemotron-3-ultra-550b-a55b:free",
                apiEndpoint = "https://openrouter.ai/api/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PROMOTIONAL_FREE,
                rateLimits = "OpenRouter :free pool ($0.00/M)",
                contextWindow = 1_048_576,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://openrouter.ai/collections/free-models",
                version = "nemotron-3-ultra",
                capabilityProfile = ModelCapabilityProfile(94, 92, 92, 86, 80, 92, accuracyScore = 93, instructionScore = 92, reliabilityScore = 88, researchToolsScore = 89),
                supportsNativeThinking = true,
                reasoningEffortParamSupported = true
            ),
            ModelMetadata(
                internalId = "openrouter_flint_v1_1_free",
                modelName = "Recursive Flint v1.1 (Free)",
                originCompany = OriginCompany.RECURSIVE,
                hostingProvider = HostingProvider.OPENROUTER_FREE,
                officialModelId = "recursive/flint-v1.1:free",
                apiEndpoint = "https://openrouter.ai/api/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PROMOTIONAL_FREE,
                rateLimits = "OpenRouter :free pool ($0.00/M)",
                contextWindow = 262_144,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://openrouter.ai/collections/free-models",
                version = "flint-v1.1",
                capabilityProfile = ModelCapabilityProfile(91, 91, 89, 84, 86, 90, accuracyScore = 91, instructionScore = 90, reliabilityScore = 87, researchToolsScore = 86)
            ),
            ModelMetadata(
                internalId = "openrouter_nemotron_3_5_super_vl_free",
                modelName = "Nemotron 3.5 Super VL (Free)",
                originCompany = OriginCompany.NVIDIA,
                hostingProvider = HostingProvider.OPENROUTER_FREE,
                officialModelId = "nvidia/nemotron-3.5-super-vl:free",
                apiEndpoint = "https://openrouter.ai/api/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PROMOTIONAL_FREE,
                rateLimits = "OpenRouter :free Vision & Text pool",
                contextWindow = 1_048_576,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.VISION, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://openrouter.ai/collections/free-models",
                version = "nemotron-3.5-vl",
                capabilityProfile = ModelCapabilityProfile(90, 88, 88, 85, 84, 89, accuracyScore = 90, instructionScore = 89, reliabilityScore = 87, researchToolsScore = 87)
            ),
            ModelMetadata(
                internalId = "openrouter_nemotron_nano_reasoning_free",
                modelName = "Nemotron 3 Nano Reasoning (Free)",
                originCompany = OriginCompany.NVIDIA,
                hostingProvider = HostingProvider.OPENROUTER_FREE,
                officialModelId = "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free",
                apiEndpoint = "https://openrouter.ai/api/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PROMOTIONAL_FREE,
                rateLimits = "OpenRouter :free pool (reasoning: enabled)",
                contextWindow = 131_072,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://openrouter.ai/collections/free-models",
                version = "nemotron-nano-30b",
                capabilityProfile = ModelCapabilityProfile(89, 86, 89, 82, 89, 86, accuracyScore = 88, instructionScore = 87, reliabilityScore = 86, researchToolsScore = 84),
                supportsNativeThinking = true,
                supportsReasoningObject = true
            ),
            ModelMetadata(
                internalId = "openrouter_gemma_4_31b_free",
                modelName = "Gemma 4 31B IT (OpenRouter Free)",
                originCompany = OriginCompany.GOOGLE,
                hostingProvider = HostingProvider.OPENROUTER_FREE,
                officialModelId = "google/gemma-4-31b-it:free",
                apiEndpoint = "https://openrouter.ai/api/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PROMOTIONAL_FREE,
                rateLimits = "OpenRouter :free pool ($0.00/M)",
                contextWindow = 262_144,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.VISION, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://openrouter.ai/collections/free-models",
                version = "gemma-4-31b-free",
                capabilityProfile = ModelCapabilityProfile(86, 86, 84, 89, 87, 86)
            ),
            ModelMetadata(
                internalId = "openrouter_free_auto",
                modelName = "OpenRouter Free Auto Router",
                originCompany = OriginCompany.NVIDIA,
                hostingProvider = HostingProvider.OPENROUTER_FREE,
                officialModelId = "openrouter/free",
                apiEndpoint = "https://openrouter.ai/api/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "OpenRouter Automatic $0/M Router",
                contextWindow = 131_072,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://openrouter.ai/openrouter/free",
                version = "openrouter-free",
                capabilityProfile = ModelCapabilityProfile(82, 82, 80, 82, 88, 83)
            ),

            // 4. MISTRAL AI FREE TIER (https://api.mistral.ai/v1/chat/completions)
            ModelMetadata(
                internalId = "mistral_codestral_latest",
                modelName = "Codestral Latest",
                originCompany = OriginCompany.MISTRAL_AI,
                hostingProvider = HostingProvider.MISTRAL_DIRECT,
                officialModelId = "codestral-latest",
                apiEndpoint = "https://api.mistral.ai/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "Mistral AI Free Tier",
                contextWindow = 256_000,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://docs.mistral.ai/inference/conversations/chat-completion",
                version = "codestral-latest",
                capabilityProfile = ModelCapabilityProfile(87, 94, 86, 82, 89, 86, accuracyScore = 88, instructionScore = 88, reliabilityScore = 89, researchToolsScore = 84)
            ),
            ModelMetadata(
                internalId = "mistral_large_latest",
                modelName = "Mistral Large Latest",
                originCompany = OriginCompany.MISTRAL_AI,
                hostingProvider = HostingProvider.MISTRAL_DIRECT,
                officialModelId = "mistral-large-latest",
                apiEndpoint = "https://api.mistral.ai/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "Mistral AI Free Tier",
                contextWindow = 131_072,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://docs.mistral.ai/inference/conversations/chat-completion",
                version = "mistral-large-latest",
                capabilityProfile = ModelCapabilityProfile(89, 88, 87, 89, 84, 89, accuracyScore = 89, instructionScore = 90, reliabilityScore = 89, researchToolsScore = 86)
            ),
            ModelMetadata(
                internalId = "mistral_small_latest",
                modelName = "Mistral Small Latest",
                originCompany = OriginCompany.MISTRAL_AI,
                hostingProvider = HostingProvider.MISTRAL_DIRECT,
                officialModelId = "mistral-small-latest",
                apiEndpoint = "https://api.mistral.ai/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "Mistral AI Free Tier",
                contextWindow = 32_768,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://docs.mistral.ai/inference/conversations/chat-completion",
                version = "small-latest",
                capabilityProfile = ModelCapabilityProfile(83, 84, 81, 87, 91, 84)
            ),

            // 5. CEREBRAS FREE TIER (https://api.cerebras.ai/v1/chat/completions)
            ModelMetadata(
                internalId = "cerebras_llama_3_3_70b",
                modelName = "Llama 3.3 70B (Cerebras)",
                originCompany = OriginCompany.META,
                hostingProvider = HostingProvider.CEREBRAS,
                officialModelId = "llama-3.3-70b",
                apiEndpoint = "https://api.cerebras.ai/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "Cerebras Wafer-Scale Free Tier",
                contextWindow = 131_072,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://inference-docs.cerebras.ai/",
                version = "llama-3.3-70b",
                capabilityProfile = ModelCapabilityProfile(89, 89, 87, 85, 98, 89, accuracyScore = 89, instructionScore = 89, reliabilityScore = 90, researchToolsScore = 85)
            ),
            ModelMetadata(
                internalId = "cerebras_qwen_3_32b",
                modelName = "Qwen 3 32B (Cerebras)",
                originCompany = OriginCompany.ALIBABA,
                hostingProvider = HostingProvider.CEREBRAS,
                officialModelId = "qwen-3-32b",
                apiEndpoint = "https://api.cerebras.ai/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "Cerebras Wafer-Scale Free Tier",
                contextWindow = 131_072,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://inference-docs.cerebras.ai/",
                version = "qwen-3-32b",
                capabilityProfile = ModelCapabilityProfile(90, 91, 90, 87, 97, 89, accuracyScore = 90, instructionScore = 90, reliabilityScore = 89, researchToolsScore = 86),
                supportsNativeThinking = true
            ),

            // 6. GITHUB MODELS FREE TIER (https://models.inference.ai.azure.com/chat/completions)
            ModelMetadata(
                internalId = "github_deepseek_r1",
                modelName = "DeepSeek R1 (GitHub Models)",
                originCompany = OriginCompany.DEEPSEEK,
                hostingProvider = HostingProvider.GITHUB_MODELS,
                officialModelId = "DeepSeek-R1",
                apiEndpoint = "https://models.inference.ai.azure.com/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "GitHub Models Free Rate Tier",
                contextWindow = 128_000,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://docs.github.com/en/github-models",
                version = "DeepSeek-R1",
                capabilityProfile = ModelCapabilityProfile(93, 91, 93, 85, 82, 90, accuracyScore = 93, instructionScore = 90, reliabilityScore = 89, researchToolsScore = 87),
                supportsNativeThinking = true
            ),
            ModelMetadata(
                internalId = "github_gpt_4o_mini",
                modelName = "GPT-4o mini (GitHub Models)",
                originCompany = OriginCompany.OPENAI,
                hostingProvider = HostingProvider.GITHUB_MODELS,
                officialModelId = "gpt-4o-mini",
                apiEndpoint = "https://models.inference.ai.azure.com/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "GitHub Models Free Rate Tier",
                contextWindow = 128_000,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://docs.github.com/en/github-models",
                version = "gpt-4o-mini",
                capabilityProfile = ModelCapabilityProfile(84, 86, 84, 87, 94, 86, accuracyScore = 85, instructionScore = 87, reliabilityScore = 92, researchToolsScore = 85)
            )
        )
    }
}
