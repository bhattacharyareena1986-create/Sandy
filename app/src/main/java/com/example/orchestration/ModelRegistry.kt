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

    data class RemoteGatewayModel(
        val id: String,
        val provider: String,
        val modelId: String,
        val displayName: String,
        val isFree: Boolean = true,
        val contextWindow: Int = 131_072,
        val supportsVision: Boolean = false,
        val supportsJson: Boolean = false
    )

    data class GatewayModelSyncResult(
        val updatedCount: Int,
        val rejectedPaidCount: Int,
        val syncedProviderKeys: Set<String>
    )

    fun getActiveSelectableModelCount(configuredProviders: Set<HostingProvider>): Int =
        models.values.count { model ->
            model.isStrictlyZeroCost &&
                !model.isRetired &&
                model.hostingProvider in configuredProviders &&
                model.availabilityStatus == ModelAvailabilityStatus.FREE_API_AVAILABLE
        }

    /**
     * Returns strictly the 4 Direct Best Free API Models for Section 1 of the Top-10 dropdown:
     * 1. Gemini 3.8 Flash (Firebase AI Logic)
     * 2. GPT-OSS 120B (Groq)
     * 3. Nemotron 3.5 Super VL (OpenRouter Free)
     * 4. GPT-OSS 120B (Cerebras) — dynamically swaps to configured NVIDIA NIM / Mistral flagship
     *    when Cerebras key is unconfigured and NVIDIA NIM or Mistral Direct is configured.
     */
    fun getTop4DirectFreeModels(configuredProviders: Set<HostingProvider>): List<ModelMetadata> {
        val slot1 = getModelById(TOP_DIRECT_GEMINI_3_8_FLASH_ID)
        val slot2 = getModelById(TOP_DIRECT_GROQ_GPT_OSS_120B_ID)
        val slot3 = getModelById(TOP_DIRECT_OPENROUTER_NEMOTRON_3_5_ID)
        val slot4 = when {
            HostingProvider.CEREBRAS in configuredProviders -> getModelById(TOP_DIRECT_CEREBRAS_GPT_OSS_120B_ID)
            HostingProvider.NVIDIA_NIM in configuredProviders -> getModelById("nvidia_nim_llama_3_1_nemotron_70b")
            HostingProvider.MISTRAL_DIRECT in configuredProviders -> getModelById("mistral_large_latest")
            else -> getModelById(TOP_DIRECT_CEREBRAS_GPT_OSS_120B_ID)
        }
        return listOfNotNull(slot1, slot2, slot3, slot4)
    }

    fun syncFromRemoteGateway(
        entries: List<RemoteGatewayModel>,
        hasExplicitCerebrasKey: Boolean = false
    ): GatewayModelSyncResult {
        var updated = 0
        var rejectedPaid = 0
        val syncedProviders = linkedSetOf<String>()

        for (entry in entries) {
            if (!entry.isFree ||
                (entry.provider.equals("openrouter", ignoreCase = true) &&
                    !entry.modelId.endsWith(":free") &&
                    entry.modelId != "openrouter/free")
            ) {
                rejectedPaid++
                continue
            }
            val hosting = when (entry.provider.lowercase()) {
                "groq" -> HostingProvider.GROQ
                "gemini", "google" -> HostingProvider.FIREBASE_AI_LOGIC
                "cerebras" -> if (hasExplicitCerebrasKey) HostingProvider.CEREBRAS else continue
                "openrouter" -> HostingProvider.OPENROUTER_FREE
                "mistral" -> HostingProvider.MISTRAL_DIRECT
                "nvidia", "nvidia_nim" -> HostingProvider.NVIDIA_NIM
                else -> continue
            }
            syncedProviders.add(entry.provider.lowercase())
            val existing = models.values.firstOrNull {
                it.hostingProvider == hosting && it.officialModelId.equals(entry.modelId, ignoreCase = true)
            }
            if (existing != null) {
                if (existing.freeTierEligibility != FreeTierEligibility.PAID_ONLY) {
                    val updatedModalities = buildSet {
                        addAll(existing.supportedModalities)
                        if (entry.supportsVision) add(ModelModality.VISION)
                        if (entry.supportsJson) add(ModelModality.JSON_MODE)
                    }
                    models[existing.internalId] = existing.copy(
                        availabilityStatus = ModelAvailabilityStatus.FREE_API_AVAILABLE,
                        isRetired = false,
                        contextWindow = maxOf(existing.contextWindow, entry.contextWindow),
                        supportedModalities = updatedModalities
                    )
                    updated++
                }
            } else {
                // Dynamically register newly discovered live free model without requiring an APK rebuild.
                val slug = entry.modelId.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
                val internalId = "${hosting.id}_gw_$slug"
                val modalities = buildSet {
                    add(ModelModality.TEXT)
                    add(ModelModality.CODE)
                    if (entry.supportsVision) add(ModelModality.VISION)
                    if (entry.supportsJson) add(ModelModality.JSON_MODE)
                }
                models[internalId] = ModelMetadata(
                    internalId = internalId,
                    modelName = entry.displayName.ifBlank { entry.modelId },
                    originCompany = inferOriginForGatewayModel(entry.modelId),
                    hostingProvider = hosting,
                    officialModelId = entry.modelId,
                    apiEndpoint = when (hosting) {
                        HostingProvider.GROQ -> "https://api.groq.com/openai/v1/chat/completions"
                        HostingProvider.NVIDIA_NIM -> "https://integrate.api.nvidia.com/v1/chat/completions"
                        HostingProvider.OPENROUTER_FREE -> "https://openrouter.ai/api/v1/chat/completions"
                        HostingProvider.MISTRAL_DIRECT -> "https://api.mistral.ai/v1/chat/completions"
                        HostingProvider.CEREBRAS -> "https://api.cerebras.ai/v1/chat/completions"
                        else -> "firebase-ai-logic://app-check-sdk"
                    },
                    inputPricePer1M = 0.0,
                    outputPricePer1M = 0.0,
                    freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                    rateLimits = "${hosting.displayName} (live-discovered)",
                    contextWindow = entry.contextWindow.coerceAtLeast(8_192),
                    supportedModalities = modalities,
                    availabilityStatus = ModelAvailabilityStatus.FREE_API_AVAILABLE,
                    lastVerifiedTimestamp = VERIFIED_TS,
                    officialDocsUrl = "",
                    version = "live-discovered",
                    capabilityProfile = ModelCapabilityProfile(
                        reasoningScore = 82,
                        codingScore = 82,
                        mathScore = 79,
                        multilingualScore = 82,
                        speedScore = 86,
                        synthesisScore = 81,
                        accuracyScore = 82,
                        instructionScore = 82,
                        reliabilityScore = 84,
                        researchToolsScore = 78
                    )
                )
                updated++
            }
        }
        return GatewayModelSyncResult(
            updatedCount = updated,
            rejectedPaidCount = rejectedPaid,
            syncedProviderKeys = syncedProviders
        )
    }

    private fun inferOriginForGatewayModel(modelId: String): OriginCompany {
        val lower = modelId.lowercase()
        return when {
            lower.contains("gemini") || lower.contains("gemma") || lower.startsWith("google/") -> OriginCompany.GOOGLE
            lower.contains("llama") || lower.startsWith("meta") -> OriginCompany.META
            lower.contains("deepseek") -> OriginCompany.DEEPSEEK
            lower.contains("mistral") || lower.contains("codestral") || lower.contains("devstral") -> OriginCompany.MISTRAL_AI
            lower.contains("nvidia") || lower.contains("nemotron") -> OriginCompany.NVIDIA
            lower.contains("qwen") || lower.contains("alibaba") -> OriginCompany.ALIBABA
            lower.contains("openai") || lower.contains("gpt") -> OriginCompany.OPENAI
            lower.contains("moonshot") || lower.contains("kimi") -> OriginCompany.MOONSHOT_AI
            else -> OriginCompany.RECURSIVE
        }
    }

    companion object {
        private const val VERIFIED_TS = "2026-12-28T00:00:00Z"

        const val TOP_DIRECT_GEMINI_3_8_FLASH_ID = "firebase_gemini_3_8_flash"
        const val TOP_DIRECT_GROQ_GPT_OSS_120B_ID = "groq_openai_gpt_oss_120b"
        const val TOP_DIRECT_OPENROUTER_NEMOTRON_3_5_ID = "openrouter_nemotron_3_5_super_vl_free"
        const val TOP_DIRECT_CEREBRAS_GPT_OSS_120B_ID = "cerebras_gpt_oss_120b"

        fun seedInitialCatalog(): List<ModelMetadata> = listOf(
            // 1. GOOGLE GEMINI via Firebase AI Logic (Dec 2026 Top Direct Flagship + Failover Pool)
            ModelMetadata(
                internalId = "firebase_gemini_3_8_flash",
                modelName = "Gemini 3.8 Flash",
                originCompany = OriginCompany.GOOGLE,
                hostingProvider = HostingProvider.FIREBASE_AI_LOGIC,
                officialModelId = "gemini-3.8-flash",
                apiEndpoint = "firebase-ai-logic://app-check-sdk",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "Google AI / Firebase AI Logic Free Tier (1M ctx)",
                contextWindow = 1_048_576,
                supportedModalities = setOf(
                    ModelModality.TEXT, ModelModality.CODE, ModelModality.VISION, ModelModality.AUDIO, ModelModality.JSON_MODE
                ),
                availabilityStatus = ModelAvailabilityStatus.FREE_API_AVAILABLE,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://ai.google.dev/gemini-api/docs/models",
                version = "3.8-flash",
                capabilityProfile = ModelCapabilityProfile(
                    reasoningScore = 97,
                    codingScore = 96,
                    mathScore = 95,
                    multilingualScore = 97,
                    speedScore = 95,
                    synthesisScore = 97,
                    accuracyScore = 97,
                    instructionScore = 97,
                    reliabilityScore = 97,
                    researchToolsScore = 95
                ),
                supportsNativeThinking = true,
                reasoningEffortParamSupported = false,
                supportsXhighEffort = true,
                showInPrimaryDropdown = true
            ),
            ModelMetadata(
                internalId = "firebase_gemma_4_31b_it",
                modelName = "Gemma 4 31B IT",
                originCompany = OriginCompany.GOOGLE,
                hostingProvider = HostingProvider.FIREBASE_AI_LOGIC,
                officialModelId = "gemma-4-31b-it",
                apiEndpoint = "firebase-ai-logic://app-check-sdk",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "Google AI Open Weights Dec 2026 Free Tier",
                contextWindow = 262_144,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.VISION, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.FREE_API_AVAILABLE,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://ai.google.dev/gemini-api/docs/models",
                version = "gemma-4-31b-it",
                capabilityProfile = ModelCapabilityProfile(
                    reasoningScore = 91,
                    codingScore = 91,
                    mathScore = 90,
                    multilingualScore = 92,
                    speedScore = 93,
                    synthesisScore = 91,
                    accuracyScore = 91,
                    instructionScore = 92,
                    reliabilityScore = 95,
                    researchToolsScore = 88
                ),
                supportsNativeThinking = true
            ),
            ModelMetadata(
                internalId = "firebase_gemini_2_5_pro",
                modelName = "Gemini 2.5 Pro",
                originCompany = OriginCompany.GOOGLE,
                hostingProvider = HostingProvider.FIREBASE_AI_LOGIC,
                officialModelId = "gemini-2.5-pro",
                apiEndpoint = "firebase-ai-logic://app-check-sdk",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "Legacy 2.5 Pro fallback (prefer Gemini 3.8 Flash)",
                contextWindow = 1_048_576,
                supportedModalities = setOf(
                    ModelModality.TEXT, ModelModality.CODE, ModelModality.VISION, ModelModality.JSON_MODE
                ),
                availabilityStatus = ModelAvailabilityStatus.FREE_API_AVAILABLE,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://ai.google.dev/gemini-api/docs/models",
                version = "2.5-pro",
                capabilityProfile = ModelCapabilityProfile(
                    reasoningScore = 90,
                    codingScore = 90,
                    mathScore = 89,
                    multilingualScore = 90,
                    speedScore = 80,
                    synthesisScore = 90,
                    accuracyScore = 90,
                    instructionScore = 90,
                    reliabilityScore = 91,
                    researchToolsScore = 88
                ),
                supportsNativeThinking = true,
                reasoningEffortParamSupported = true,
                supportsXhighEffort = false
            ),
            ModelMetadata(
                internalId = "firebase_gemini_2_5_flash",
                modelName = "Gemini 2.5 Flash",
                originCompany = OriginCompany.GOOGLE,
                hostingProvider = HostingProvider.FIREBASE_AI_LOGIC,
                officialModelId = "gemini-2.5-flash",
                apiEndpoint = "firebase-ai-logic://app-check-sdk",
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
                officialDocsUrl = "https://ai.google.dev/gemini-api/docs/models",
                version = "2.5-flash",
                capabilityProfile = ModelCapabilityProfile(
                    reasoningScore = 92,
                    codingScore = 91,
                    mathScore = 90,
                    multilingualScore = 93,
                    speedScore = 94,
                    synthesisScore = 92,
                    accuracyScore = 92,
                    instructionScore = 92,
                    reliabilityScore = 96,
                    researchToolsScore = 90
                ),
                supportsNativeThinking = true,
                reasoningEffortParamSupported = true
            ),
            ModelMetadata(
                internalId = "firebase_gemini_2_5_flash_lite",
                modelName = "Gemini 2.5 Flash-Lite",
                originCompany = OriginCompany.GOOGLE,
                hostingProvider = HostingProvider.FIREBASE_AI_LOGIC,
                officialModelId = "gemini-2.5-flash-lite",
                apiEndpoint = "firebase-ai-logic://app-check-sdk",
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
                officialDocsUrl = "https://ai.google.dev/gemini-api/docs/models",
                version = "2.5-flash-lite",
                capabilityProfile = ModelCapabilityProfile(
                    reasoningScore = 84,
                    codingScore = 84,
                    mathScore = 82,
                    multilingualScore = 89,
                    speedScore = 98,
                    synthesisScore = 86,
                    accuracyScore = 84,
                    instructionScore = 87,
                    reliabilityScore = 96,
                    researchToolsScore = 82
                ),
                supportsNativeThinking = true,
                reasoningEffortParamSupported = true
            ),
            ModelMetadata(
                internalId = "firebase_gemma_3_27b_it",
                modelName = "Gemma 3 27B IT",
                originCompany = OriginCompany.GOOGLE,
                hostingProvider = HostingProvider.FIREBASE_AI_LOGIC,
                officialModelId = "gemma-3-27b-it",
                apiEndpoint = "firebase-ai-logic://app-check-sdk",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "Google AI Open Weights Free Tier",
                contextWindow = 131_072,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.FREE_API_AVAILABLE,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://ai.google.dev/gemini-api/docs/models",
                version = "gemma-3-27b-it",
                capabilityProfile = ModelCapabilityProfile(
                    reasoningScore = 85,
                    codingScore = 85,
                    mathScore = 84,
                    multilingualScore = 88,
                    speedScore = 91,
                    synthesisScore = 86,
                    accuracyScore = 85,
                    instructionScore = 87,
                    reliabilityScore = 93,
                    researchToolsScore = 82
                )
            ),

            // 2. GROQCLOUD FREE TIER (https://api.groq.com/openai/v1/chat/completions)
            ModelMetadata(
                internalId = "groq_llama_3_3_70b_versatile",
                modelName = "Llama 3.3 70B Versatile (Groq)",
                originCompany = OriginCompany.META,
                hostingProvider = HostingProvider.GROQ,
                officialModelId = "llama-3.3-70b-versatile",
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
                version = "llama-3.3-70b-versatile",
                capabilityProfile = ModelCapabilityProfile(91, 91, 89, 88, 97, 91, accuracyScore = 91, instructionScore = 91, reliabilityScore = 94, researchToolsScore = 87)
            ),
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
                capabilityProfile = ModelCapabilityProfile(95, 94, 93, 89, 96, 94, accuracyScore = 95, instructionScore = 94, reliabilityScore = 93, researchToolsScore = 90),
                supportsNativeThinking = true,
                reasoningEffortParamSupported = true,
                supportsXhighEffort = false,
                groqParsedReasoningRequired = true,
                showInPrimaryDropdown = true
            ),
            ModelMetadata(
                internalId = "groq_qwen_3_8_27b",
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
                capabilityProfile = ModelCapabilityProfile(92, 93, 92, 90, 96, 92, accuracyScore = 92, instructionScore = 92, reliabilityScore = 92, researchToolsScore = 88),
                supportsNativeThinking = true,
                reasoningEffortParamSupported = true
            ),
            ModelMetadata(
                internalId = "groq_llama_3_1_8b_instant",
                modelName = "Llama 3.1 8B Instant (Groq)",
                originCompany = OriginCompany.META,
                hostingProvider = HostingProvider.GROQ,
                officialModelId = "llama-3.1-8b-instant",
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
                version = "llama-3.1-8b-instant",
                capabilityProfile = ModelCapabilityProfile(80, 82, 79, 82, 99, 81, accuracyScore = 81, instructionScore = 83, reliabilityScore = 94, researchToolsScore = 78)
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
                internalId = "nvidia_nim_llama_3_3_70b_instruct",
                modelName = "Llama 3.3 70B Instruct (NVIDIA NIM)",
                originCompany = OriginCompany.META,
                hostingProvider = HostingProvider.NVIDIA_NIM,
                officialModelId = "meta/llama-3.3-70b-instruct",
                apiEndpoint = "https://integrate.api.nvidia.com/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "NVIDIA Build Developer Free Credits (40 RPM)",
                contextWindow = 131_072,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://build.nvidia.com/explore/discover",
                version = "llama-3.3-70b-instruct",
                capabilityProfile = ModelCapabilityProfile(91, 91, 89, 88, 90, 91, accuracyScore = 91, instructionScore = 91, reliabilityScore = 92, researchToolsScore = 87)
            ),
            ModelMetadata(
                internalId = "nvidia_nim_llama_3_1_nemotron_70b",
                modelName = "Nemotron 70B Instruct (NVIDIA NIM)",
                originCompany = OriginCompany.NVIDIA,
                hostingProvider = HostingProvider.NVIDIA_NIM,
                officialModelId = "nvidia/llama-3.1-nemotron-70b-instruct",
                apiEndpoint = "https://integrate.api.nvidia.com/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "NVIDIA Build Developer Free Credits (40 RPM)",
                contextWindow = 131_072,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://build.nvidia.com/explore/discover",
                version = "llama-3.1-nemotron-70b-instruct",
                capabilityProfile = ModelCapabilityProfile(92, 91, 90, 86, 88, 92, accuracyScore = 92, instructionScore = 92, reliabilityScore = 91, researchToolsScore = 88)
            ),

            // 3. OPENROUTER FREE COLLECTION (:free and openrouter/free strictly enforced)
            ModelMetadata(
                internalId = "openrouter_nemotron_3_5_super_vl_free",
                modelName = "Nemotron 3.5 Super VL (OpenRouter Free)",
                originCompany = OriginCompany.NVIDIA,
                hostingProvider = HostingProvider.OPENROUTER_FREE,
                officialModelId = "nvidia/nemotron-3.5-super-vl:free",
                apiEndpoint = "https://openrouter.ai/api/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PROMOTIONAL_FREE,
                rateLimits = "OpenRouter :free pool ($0.00/M)",
                contextWindow = 131_072,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.VISION, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://openrouter.ai/collections/free-models",
                version = "nemotron-3.5-super-vl",
                capabilityProfile = ModelCapabilityProfile(95, 94, 94, 90, 87, 94, accuracyScore = 95, instructionScore = 94, reliabilityScore = 92, researchToolsScore = 91),
                supportsNativeThinking = true,
                supportsReasoningObject = true,
                showInPrimaryDropdown = true
            ),
            ModelMetadata(
                internalId = "openrouter_gemma_4_26b_a4b_free",
                modelName = "Gemma 4 26B A4B (OpenRouter Free)",
                originCompany = OriginCompany.GOOGLE,
                hostingProvider = HostingProvider.OPENROUTER_FREE,
                officialModelId = "google/gemma-4-26b-a4b:free",
                apiEndpoint = "https://openrouter.ai/api/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PROMOTIONAL_FREE,
                rateLimits = "OpenRouter :free pool ($0.00/M)",
                contextWindow = 131_072,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.VISION, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://openrouter.ai/collections/free-models",
                version = "gemma-4-26b-a4b",
                capabilityProfile = ModelCapabilityProfile(90, 91, 89, 91, 92, 90, accuracyScore = 90, instructionScore = 90, reliabilityScore = 90, researchToolsScore = 87),
                supportsNativeThinking = true,
                supportsReasoningObject = true
            ),
            ModelMetadata(
                internalId = "openrouter_deepseek_r1_free",
                modelName = "DeepSeek R1 (OpenRouter Free)",
                originCompany = OriginCompany.DEEPSEEK,
                hostingProvider = HostingProvider.OPENROUTER_FREE,
                officialModelId = "deepseek/deepseek-r1:free",
                apiEndpoint = "https://openrouter.ai/api/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PROMOTIONAL_FREE,
                rateLimits = "OpenRouter :free pool ($0.00/M)",
                contextWindow = 64_000,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://openrouter.ai/collections/free-models",
                version = "deepseek-r1",
                capabilityProfile = ModelCapabilityProfile(95, 93, 94, 88, 82, 93, accuracyScore = 94, instructionScore = 92, reliabilityScore = 89, researchToolsScore = 90),
                supportsNativeThinking = true,
                supportsReasoningObject = true
            ),
            ModelMetadata(
                internalId = "openrouter_llama_3_3_70b_free",
                modelName = "Llama 3.3 70B Instruct (OpenRouter Free)",
                originCompany = OriginCompany.META,
                hostingProvider = HostingProvider.OPENROUTER_FREE,
                officialModelId = "meta-llama/llama-3.3-70b-instruct:free",
                apiEndpoint = "https://openrouter.ai/api/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PROMOTIONAL_FREE,
                rateLimits = "OpenRouter :free pool ($0.00/M)",
                contextWindow = 131_072,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://openrouter.ai/collections/free-models",
                version = "llama-3.3-70b-instruct",
                capabilityProfile = ModelCapabilityProfile(91, 91, 89, 88, 88, 91, accuracyScore = 91, instructionScore = 91, reliabilityScore = 90, researchToolsScore = 87)
            ),
            ModelMetadata(
                internalId = "openrouter_gemma_3_27b_free",
                modelName = "Gemma 3 27B IT (OpenRouter Free)",
                originCompany = OriginCompany.GOOGLE,
                hostingProvider = HostingProvider.OPENROUTER_FREE,
                officialModelId = "google/gemma-3-27b-it:free",
                apiEndpoint = "https://openrouter.ai/api/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PROMOTIONAL_FREE,
                rateLimits = "OpenRouter :free pool ($0.00/M)",
                contextWindow = 96_000,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.VISION, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://openrouter.ai/collections/free-models",
                version = "gemma-3-27b-it",
                capabilityProfile = ModelCapabilityProfile(86, 86, 84, 89, 88, 86)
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
                contextWindow = 64_000,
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
                contextWindow = 128_000,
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
                contextWindow = 128_000,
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
                contextWindow = 128_000,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://docs.mistral.ai/inference/conversations/chat-completion",
                version = "small-latest",
                capabilityProfile = ModelCapabilityProfile(83, 84, 81, 87, 91, 84)
            ),

            // 5. CEREBRAS FREE TIER (https://api.cerebras.ai/v1/chat/completions)
            ModelMetadata(
                internalId = "cerebras_gpt_oss_120b",
                modelName = "GPT-OSS 120B (Cerebras)",
                originCompany = OriginCompany.OPENAI,
                hostingProvider = HostingProvider.CEREBRAS,
                officialModelId = "gpt-oss-120b",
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
                version = "gpt-oss-120b",
                capabilityProfile = ModelCapabilityProfile(94, 93, 92, 88, 99, 93, accuracyScore = 94, instructionScore = 93, reliabilityScore = 92, researchToolsScore = 89),
                supportsNativeThinking = true,
                reasoningEffortParamSupported = true,
                showInPrimaryDropdown = true
            ),
            ModelMetadata(
                internalId = "cerebras_qwen_3_8_27b",
                modelName = "Qwen 3.8 27B (Cerebras)",
                originCompany = OriginCompany.ALIBABA,
                hostingProvider = HostingProvider.CEREBRAS,
                officialModelId = "qwen-3.8-27b",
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
                version = "qwen-3.8-27b",
                capabilityProfile = ModelCapabilityProfile(92, 93, 92, 90, 99, 92, accuracyScore = 92, instructionScore = 92, reliabilityScore = 92, researchToolsScore = 88),
                supportsNativeThinking = true,
                reasoningEffortParamSupported = true
            ),
            ModelMetadata(
                internalId = "cerebras_inkling_2_small",
                modelName = "Inkling 2 Small (Cerebras)",
                originCompany = OriginCompany.RECURSIVE,
                hostingProvider = HostingProvider.CEREBRAS,
                officialModelId = "inkling-2-small",
                apiEndpoint = "https://api.cerebras.ai/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "Cerebras Wafer-Scale Free Tier",
                contextWindow = 65_536,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://inference-docs.cerebras.ai/",
                version = "inkling-2-small",
                capabilityProfile = ModelCapabilityProfile(86, 87, 85, 85, 99, 86)
            ),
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
                rateLimits = "Cerebras Deprecated Fallback Alias (prefer GPT-OSS 120B / Qwen 3.8)",
                contextWindow = 128_000,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://inference-docs.cerebras.ai/",
                version = "llama-3.3-70b",
                capabilityProfile = ModelCapabilityProfile(85, 85, 84, 83, 94, 85, accuracyScore = 85, instructionScore = 85, reliabilityScore = 86, researchToolsScore = 82),
                isPromotedStable = false
            ),
            ModelMetadata(
                internalId = "cerebras_llama_3_1_8b",
                modelName = "Llama 3.1 8B (Cerebras)",
                originCompany = OriginCompany.META,
                hostingProvider = HostingProvider.CEREBRAS,
                officialModelId = "llama3.1-8b",
                apiEndpoint = "https://api.cerebras.ai/v1/chat/completions",
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0,
                freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                rateLimits = "Cerebras Wafer-Scale Free Tier",
                contextWindow = 128_000,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://inference-docs.cerebras.ai/",
                version = "llama3.1-8b",
                capabilityProfile = ModelCapabilityProfile(80, 82, 79, 82, 99, 81)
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
                rateLimits = "Cerebras Deprecated Fallback Alias (prefer Qwen 3.8 27B)",
                contextWindow = 65_536,
                supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
                availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
                lastVerifiedTimestamp = VERIFIED_TS,
                officialDocsUrl = "https://inference-docs.cerebras.ai/",
                version = "qwen-3-32b",
                capabilityProfile = ModelCapabilityProfile(85, 86, 85, 84, 94, 85, accuracyScore = 85, instructionScore = 85, reliabilityScore = 86, researchToolsScore = 82),
                supportsNativeThinking = true,
                isPromotedStable = false
            )
        )
    }
}
