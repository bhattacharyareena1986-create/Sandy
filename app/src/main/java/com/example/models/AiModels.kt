package com.example.models

import com.example.data.models.MoADepth
import com.example.data.models.ModelAvailability
import com.example.data.models.ProviderId
import com.example.data.models.TaskCategory
import com.example.data.models.ThinkingMode

enum class OriginCompany(val displayName: String) {
    GOOGLE("Google"),
    META("Meta"),
    DEEPSEEK("DeepSeek"),
    MISTRAL_AI("Mistral AI"),
    NVIDIA("NVIDIA"),
    ALIBABA("Alibaba"),
    RECURSIVE("Recursive AI"),
    MOONSHOT_AI("Moonshot AI"),
    Z_AI("Z.ai"),
    OPENAI("OpenAI"),
    ANTHROPIC("Anthropic")
}

enum class HostingProvider(
    val id: String,
    val providerId: ProviderId?,
    val displayName: String,
    val requiresUserApiKey: Boolean,
    val defaultBaseUrl: String,
    val docsUrl: String
) {
    FIREBASE_AI_LOGIC(
        id = "firebase_ai_logic",
        providerId = ProviderId.GEMINI,
        displayName = "Google Gemini (Free API Key / Firebase)",
        requiresUserApiKey = true,
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta/",
        docsUrl = "https://aistudio.google.com/apikey"
    ),
    OPENROUTER_FREE(
        id = "openrouter_free",
        providerId = ProviderId.OPENROUTER,
        displayName = "OpenRouter Free Pool (:free)",
        requiresUserApiKey = true,
        defaultBaseUrl = "https://openrouter.ai/api/v1/",
        docsUrl = "https://openrouter.ai/collections/free-models"
    ),
    NVIDIA_NIM(
        id = "nvidia_nim",
        providerId = ProviderId.NVIDIA_NIM,
        displayName = "NVIDIA Build (NIM)",
        requiresUserApiKey = true,
        defaultBaseUrl = "https://integrate.api.nvidia.com/v1/",
        docsUrl = "https://build.nvidia.com/explore/discover"
    ),
    GROQ(
        id = "groq",
        providerId = ProviderId.GROQ,
        displayName = "GroqCloud Free Tier",
        requiresUserApiKey = true,
        defaultBaseUrl = "https://api.groq.com/openai/v1/",
        docsUrl = "https://console.groq.com/docs/models"
    ),
    MISTRAL_DIRECT(
        id = "mistral_direct",
        providerId = ProviderId.MISTRAL,
        displayName = "Mistral AI Free Tier",
        requiresUserApiKey = true,
        defaultBaseUrl = "https://api.mistral.ai/v1/",
        docsUrl = "https://docs.mistral.ai/inference/conversations/chat-completion"
    ),
    CEREBRAS(
        id = "cerebras",
        providerId = ProviderId.CEREBRAS,
        displayName = "Cerebras Free Tier",
        requiresUserApiKey = true,
        defaultBaseUrl = "https://api.cerebras.ai/v1/",
        docsUrl = "https://inference-docs.cerebras.ai/"
    ),
    @Deprecated("GitHub Models free tier retired; kept strictly for legacy deserialization.")
    GITHUB_MODELS(
        id = "github_models",
        providerId = ProviderId.GITHUB_MODELS,
        displayName = "GitHub Models (Retired)",
        requiresUserApiKey = true,
        defaultBaseUrl = "https://models.inference.ai.azure.com/",
        docsUrl = "https://docs.github.com/en/github-models"
    ),
    OPENAI_DIRECT(
        id = "openai_direct",
        providerId = null,
        displayName = "OpenAI Platform",
        requiresUserApiKey = true,
        defaultBaseUrl = "https://api.openai.com/v1/",
        docsUrl = "https://platform.openai.com/docs/pricing"
    ),
    ANTHROPIC_DIRECT(
        id = "anthropic_direct",
        providerId = ProviderId.ANTHROPIC,
        displayName = "Anthropic Console",
        requiresUserApiKey = true,
        defaultBaseUrl = "https://api.anthropic.com/v1/",
        docsUrl = "https://platform.claude.com/docs/en/models/opus-5-5/overview"
    ),
    GEMINI_PLATFORM_DIRECT(
        id = "gemini_platform_direct",
        providerId = ProviderId.GEMINI,
        displayName = "Google Gemini Platform (Official Key)",
        requiresUserApiKey = true,
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta/",
        docsUrl = "https://docs.cloud.google.com/gemini/platform/models/gemini/4-carbon"
    );

    val isCommercialProvider: Boolean
        get() = this == OPENAI_DIRECT || this == ANTHROPIC_DIRECT || this == GEMINI_PLATFORM_DIRECT
}

enum class FreeTierEligibility(val label: String) {
    PERMANENT_FREE("Permanent Free Tier"),
    PROMOTIONAL_FREE("Promotional Free Tier"),
    PAID_ONLY("Zero-Cost Restricted"),
    UNAVAILABLE("Unavailable")
}

enum class ModelAvailabilityStatus(val label: String) {
    FREE_API_AVAILABLE("Free API available"),
    FREE_API_UNAVAILABLE("Free API unavailable"),
    PAID_API_ONLY("Disabled"),
    RATE_LIMIT_REACHED("Cooling down"),
    NOT_CONFIGURED("Not configured"),
    TEMPORARILY_UNAVAILABLE("Temporarily unavailable");

    fun toModelAvailability(): ModelAvailability = when (this) {
        FREE_API_AVAILABLE -> ModelAvailability.AVAILABLE
        RATE_LIMIT_REACHED -> ModelAvailability.RATE_LIMITED
        NOT_CONFIGURED -> ModelAvailability.NOT_CONFIGURED
        PAID_API_ONLY -> ModelAvailability.DISABLED
        FREE_API_UNAVAILABLE -> ModelAvailability.RETIRED
        TEMPORARILY_UNAVAILABLE -> ModelAvailability.UNKNOWN
    }
}

enum class ModelModality(val label: String) {
    TEXT("TEXT"),
    CODE("CODE"),
    VISION("VISION"),
    AUDIO("AUDIO"),
    JSON_MODE("JSON_MODE")
}

enum class TaskComplexity {
    SIMPLE,
    MODERATE,
    COMPLEX
}

data class ModelCapabilityProfile(
    val reasoningScore: Int,
    val codingScore: Int,
    val mathScore: Int,
    val multilingualScore: Int,
    val speedScore: Int,
    val synthesisScore: Int,
    val accuracyScore: Int = reasoningScore,
    val instructionScore: Int = synthesisScore,
    val reliabilityScore: Int = 88,
    val researchToolsScore: Int = 82
) {
    val compositeScore: Int
        get() = (reasoningScore + codingScore + mathScore + multilingualScore + speedScore + synthesisScore) / 6

    /**
     * Exact evidence-weighted overall ranking score:
     * Accuracy 25%, Reasoning 25%, Coding 15%, Instruction 10%,
     * Reliability 10%, Research/Tools 5%, Speed 5%, Multilingual 5%.
     */
    val weightedRankingScore: Double
        get() = (accuracyScore * 0.25) +
            (reasoningScore * 0.25) +
            (codingScore * 0.15) +
            (instructionScore * 0.10) +
            (reliabilityScore * 0.10) +
            (researchToolsScore * 0.05) +
            (speedScore * 0.05) +
            (multilingualScore * 0.05)
}

/**
 * Mandatory Free-Tier Metadata + Thinking & Availability Metadata Per Model.
 */
data class ModelMetadata(
    val internalId: String,
    val modelName: String,
    val originCompany: OriginCompany,
    val hostingProvider: HostingProvider,
    val officialModelId: String,
    val apiEndpoint: String,
    val inputPricePer1M: Double,
    val outputPricePer1M: Double,
    val freeTierEligibility: FreeTierEligibility,
    val rateLimits: String,
    val contextWindow: Int,
    val supportedModalities: Set<ModelModality>,
    val availabilityStatus: ModelAvailabilityStatus,
    val lastVerifiedTimestamp: String,
    val officialDocsUrl: String,
    val version: String,
    val capabilityProfile: ModelCapabilityProfile,
    val isPromotedStable: Boolean = true,
    val supportsNativeThinking: Boolean = false,
    val supportedThinkingModes: Set<ThinkingMode> = setOf(
        ThinkingMode.NORMAL,
        ThinkingMode.HIGH,
        ThinkingMode.CRITICAL,
        ThinkingMode.SUPER_EXTREME
    ),
    val reasoningEffortParamSupported: Boolean = false,
    val groqParsedReasoningRequired: Boolean = false,
    val supportsReasoningObject: Boolean = false,
    val supportsXhighEffort: Boolean = false,
    val isRetired: Boolean = false,
    val showInPrimaryDropdown: Boolean = false
) {
    val isStrictlyZeroCost: Boolean
        get() = !isRetired &&
            inputPricePer1M == 0.0 &&
            outputPricePer1M == 0.0 &&
            freeTierEligibility != FreeTierEligibility.PAID_ONLY &&
            freeTierEligibility != FreeTierEligibility.UNAVAILABLE
}

typealias RegisteredModel = ModelMetadata

data class RankedModelItem(
    val rank: Int,
    val model: ModelMetadata,
    val weightedScore: Double,
    val availability: ModelAvailability,
    val isSelectable: Boolean,
    val verifiedCapabilityCount: Int,
    val liveBenchmarkAccuracyPct: Int? = null
)

data class ClassificationResult(
    val category: TaskCategory,
    val complexity: TaskComplexity,
    val requiresVision: Boolean,
    val detectedLanguageHint: String?,
    val confidenceReason: String,
    val isCasualGreeting: Boolean = false
)

data class RoutingPlan(
    val classification: ClassificationResult,
    val depth: MoADepth,
    val primaryModel: ModelMetadata?,
    val collaborators: List<ModelMetadata>,
    val synthesizerModel: ModelMetadata?,
    val fallbackChain: List<ModelMetadata>,
    val ensembleMode: String, // "MULTI_PROVIDER_MOA" | "SEQUENTIAL_RELAY_REPAIR" | "INTERNAL_3PASS_MOA" | "SINGLE_FAST_ROUTE"
    val rejectionReason: String? = null,
    val earliestRecoveryMs: Long? = null,
    val topology: com.example.orchestration.ExecutionTopology = com.example.orchestration.ExecutionTopology.FAST_CASCADE,
    val indexedPoolSize: Int = 0
)

data class ProviderHealthSnapshot(
    val provider: HostingProvider,
    val status: ModelAvailabilityStatus,
    val isConfigured: Boolean,
    val averageLatencyMs: Long,
    val consecutiveFailures: Int,
    val cooldownUntilEpochMs: Long,
    val lastErrorMessage: String?,
    val quotaSummary: String
)

data class ProviderUsageStats(
    val providerId: String,
    val providerName: String,
    val totalRequests: Int,
    val successfulRequests: Int,
    val failedRequests: Int,
    val rateLimitErrors: Int,
    val averageLatencyMs: Long,
    val estimatedTotalTokens: Long,
    val quotaInformation: String,
    val connectionStatus: ModelAvailabilityStatus
)

data class CatalogUpdateReport(
    val checkedAtIso: String,
    val providerId: String,
    val statusMessage: String,
    val verifiedFreeModelsCount: Int,
    val flaggedPaidModelsCount: Int,
    val auditEntries: List<com.example.data.models.UpgradeAuditEntry>
)
