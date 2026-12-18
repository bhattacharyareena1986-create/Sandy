package com.example.fusion

import com.example.models.FreeTierEligibility
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.models.ModelCapabilityProfile
import com.example.models.ModelMetadata
import com.example.models.ModelModality
import com.example.models.OriginCompany

/**
 * Authoritative Capability Intelligence, Primary-Source Research Registry, Dynamic Pricing Registry,
 * and Comparative 5-Model Matrix for CARBON FUSION ENGINE.
 *
 * Strictly separates DOCUMENTED / TESTED / EXPERIMENTAL / ACCESS_RESTRICTED / UNAVAILABLE / NOT_VERIFIED
 * states and tracks 5-stage provider/model verification without fabricating live API authorization.
 */
enum class CapabilityVerificationLevel(val label: String) {
    DOCUMENTED("Documented"),
    TESTED("Tested"),
    EXPERIMENTAL("Experimental"),
    ACCESS_RESTRICTED("Access Restricted"),
    UNAVAILABLE("Unavailable"),
    NOT_VERIFIED("Not Verified"),
    NOT_SUPPORTED("Not Supported")
}

enum class EngineOperationalStatus(val label: String) {
    READY("Ready"),
    LIMITED("Limited"),
    PARTIALLY_AVAILABLE("Partially Available"),
    NOT_CONFIGURED("Not Configured"),
    UNAUTHORIZED("Unauthorized"),
    ACCESS_RESTRICTED("Access Restricted"),
    UNAVAILABLE("Unavailable"),
    TESTING("Testing"),
    RUNNING("Running"),
    FAILED("Failed"),
    ERROR("Error")
}

data class ResearchProvenanceRecord(
    val modelId: String,
    val displayName: String,
    val providerName: String,
    val officialDocsUrls: List<String>,
    val verifiedAtIso: String,
    val unifiedContextTokens: Int,
    val maxInputTokens: Int,
    val streamingMaxOutputTokens: Int,
    val nonStreamingMaxOutputTokens: Int,
    val supportedModalitiesSummary: String,
    val reasoningControlSpec: String,
    val cachingSpec: String,
    val officialPricingNote: String,
    val accessConditionsNote: String
)

data class ModelPricingRule(
    val modelId: String,
    val currency: String = "USD",
    val inputPer1M: Double,
    val cachedInputPer1M: Double,
    val outputPer1M: Double,
    val cacheWrite5mPer1M: Double? = null,
    val cacheWrite1hPer1M: Double? = null,
    val longContextInputThresholdTokens: Int? = null,
    val longContextInputPer1M: Double? = null,
    val longContextCachedInputPer1M: Double? = null,
    val longContextOutputPer1M: Double? = null,
    val batchDiscountRatio: Double = 0.0,
    val effectiveDateIso: String,
    val sourceUrl: String,
    val note: String
)

data class VerifiedCapabilityEntry(
    val id: String,
    val title: String,
    val targetModelId: String,
    val verificationLevel: CapabilityVerificationLevel,
    val evidenceNote: String,
    val verifiedAtIso: String
)

data class ModelComparisonAttribute(
    val attribute: String,
    val valuesByModelId: Map<String, Pair<CapabilityVerificationLevel, String>>,
    val sourceNote: String
)

data class ArtificialAnalysisBenchmarkRecord(
    val indexVersion: String,
    val modelId: String,
    val modelName: String,
    val reasoningSetting: String,
    val score: Double,
    val observedDateIso: String,
    val sourceUrl: String,
    val methodologyNote: String
)

data class ModelAccessVerificationMatrix(
    val modelId: String,
    val displayName: String,
    val hostingProvider: HostingProvider,
    val codingEnvironmentSupported: Boolean,
    val runtimeProviderConfigured: Boolean,
    val credentialsAccepted: Boolean,
    val modelAccountAuthorized: Boolean,
    val lastInferenceSucceeded: Boolean,
    val operationalStatus: EngineOperationalStatus,
    val statusDetail: String,
    val checkedAtIso: String
)

object CarbonFusionResearchRegistry {

    const val RESEARCH_TIMESTAMP_ISO = "2026-12-17T02:07:11Z"

    // Existing 2 frontier model IDs (preserved verbatim)
    const val GEMINI_4_CARBON_MODEL_ID = "gemini-4-carbon"
    const val CLAUDE_FABLE_5_2_MODEL_ID = "claude-fable-5-2"
    const val GEMINI_4_CARBON_INTERNAL_ID = "google_gemini_4_carbon"
    const val CLAUDE_FABLE_5_2_INTERNAL_ID = "anthropic_claude_fable_5_2"

    // New 3 frontier model IDs
    const val GPT_6_3_ASTRA_MODEL_ID = "gpt-6.3-astra"
    const val GEMINI_4_NEON_MODEL_ID = "gemini-4-neon"
    const val CLAUDE_OPUS_5_5_MODEL_ID = "claude-opus-5-5"

    const val GPT_6_3_ASTRA_INTERNAL_ID = "openai_gpt_6_3_astra"
    const val GEMINI_4_NEON_INTERNAL_ID = "google_gemini_4_neon"
    const val CLAUDE_OPUS_5_5_INTERNAL_ID = "anthropic_claude_opus_5_5"

    // Canonical hyphenated registry keys (also accepted by lookup helpers)
    const val GPT_6_3_ASTRA_KEY_ALIAS = "openai-gpt-6-3-astra"
    const val GEMINI_4_NEON_KEY_ALIAS = "google-gemini-4-neon"
    const val CLAUDE_OPUS_5_5_KEY_ALIAS = "anthropic-claude-opus-5-5"

    const val CARBON_FUSION_DISPLAY_NAME = "CARBON FUSION ENGINE"
    const val CARBON_FUSION_SUBTITLE = "Custom multi-model orchestration powered by authorized provider models."

    val pricingRegistry: Map<String, ModelPricingRule> = mapOf(
        GPT_6_3_ASTRA_MODEL_ID to ModelPricingRule(
            modelId = GPT_6_3_ASTRA_MODEL_ID,
            inputPer1M = 8.00,
            cachedInputPer1M = 0.40,
            outputPer1M = 40.00,
            longContextInputThresholdTokens = 272_000,
            longContextInputPer1M = 16.00,
            longContextCachedInputPer1M = 0.80,
            longContextOutputPer1M = 60.00,
            batchDiscountRatio = 0.35,
            effectiveDateIso = "2026-12-17",
            sourceUrl = "https://developers.openai.com/api/docs/models/gpt-6.3-astra",
            note = "Base tier ($8/$40 per 1M) up to 272K input tokens; >272K triggers extended-context rate ($16/$60)."
        ),
        GEMINI_4_NEON_MODEL_ID to ModelPricingRule(
            modelId = GEMINI_4_NEON_MODEL_ID,
            inputPer1M = 3.00,
            cachedInputPer1M = 0.15,
            outputPer1M = 15.00,
            effectiveDateIso = "2026-12-17",
            sourceUrl = "https://docs.cloud.google.com/gemini/platform/models/gemini/4-neon",
            note = "Mid-tier reasoning rate ($3/$15 per 1M, $0.15 cache read); internal thinking tokens billed as output."
        ),
        CLAUDE_OPUS_5_5_MODEL_ID to ModelPricingRule(
            modelId = CLAUDE_OPUS_5_5_MODEL_ID,
            inputPer1M = 4.00,
            cachedInputPer1M = 0.20,
            outputPer1M = 20.00,
            cacheWrite5mPer1M = 5.00,
            cacheWrite1hPer1M = 8.00,
            batchDiscountRatio = 0.50,
            effectiveDateIso = "2026-12-17",
            sourceUrl = "https://platform.claude.com/docs/en/models/opus-5-5/overview",
            note = "No long-context surcharge across full 1M window; adaptive thinking output billed at $20/1M; 50% Batch API discount."
        ),
        GEMINI_4_CARBON_MODEL_ID to ModelPricingRule(
            modelId = GEMINI_4_CARBON_MODEL_ID,
            inputPer1M = 2.00,
            cachedInputPer1M = 0.10,
            outputPer1M = 12.00,
            effectiveDateIso = "2026-12-17",
            sourceUrl = "https://docs.cloud.google.com/gemini/platform/models/gemini/4-carbon",
            note = "Estimated commercial reference rate pending live Vertex/Gemini billing tier lookup."
        ),
        CLAUDE_FABLE_5_2_MODEL_ID to ModelPricingRule(
            modelId = CLAUDE_FABLE_5_2_MODEL_ID,
            inputPer1M = 8.00,
            cachedInputPer1M = 0.20,
            outputPer1M = 40.00,
            effectiveDateIso = "2026-12-17",
            sourceUrl = "https://platform.claude.com/docs/en/models/fable-5-2/overview",
            note = "Commercial Anthropic Console pricing ($8/$40 per 1M tokens, $0.20 cache read)."
        )
    )

    fun getPricingRule(modelId: String): ModelPricingRule? = pricingRegistry[modelId]

    val artificialAnalysisSnapshot2026_12_17: List<ArtificialAnalysisBenchmarkRecord> = listOf(
        ArtificialAnalysisBenchmarkRecord(
            indexVersion = "Artificial Analysis Intelligence Index (2026-12-17 Snapshot)",
            modelId = GPT_6_3_ASTRA_MODEL_ID,
            modelName = "GPT-6.3 Astra",
            reasoningSetting = "Max",
            score = 64.0,
            observedDateIso = "2026-12-17",
            sourceUrl = "https://artificialanalysis.ai/leaderboards/models",
            methodologyNote = "Aggregate composite index at Max reasoning effort; does not guarantee single-task coding or cost efficiency superiority."
        ),
        ArtificialAnalysisBenchmarkRecord(
            indexVersion = "Artificial Analysis Intelligence Index (2026-12-17 Snapshot)",
            modelId = GEMINI_4_NEON_MODEL_ID,
            modelName = "Gemini 4 Neon",
            reasoningSetting = "Xhigh",
            score = 62.0,
            observedDateIso = "2026-12-17",
            sourceUrl = "https://artificialanalysis.ai/leaderboards/models",
            methodologyNote = "Reported around 61.0-62.0 at xhigh thinking; speed/cost/context performance varies by sub-run."
        ),
        ArtificialAnalysisBenchmarkRecord(
            indexVersion = "Artificial Analysis Intelligence Index (2026-12-17 Snapshot)",
            modelId = CLAUDE_OPUS_5_5_MODEL_ID,
            modelName = "Claude Opus 5.5",
            reasoningSetting = "Max (Default Fallback)",
            score = 59.0,
            observedDateIso = "2026-12-17",
            sourceUrl = "https://artificialanalysis.ai/leaderboards/models",
            methodologyNote = "Reported around 59.0 at Max effort; excels on long-horizon coding & qualitative workflows."
        ),
        ArtificialAnalysisBenchmarkRecord(
            indexVersion = "Artificial Analysis Intelligence Index (2026-12-17 Reference)",
            modelId = CLAUDE_FABLE_5_2_MODEL_ID,
            modelName = "Claude Fable 5.2",
            reasoningSetting = "Adaptive Max",
            score = 65.0,
            observedDateIso = "2026-12-17",
            sourceUrl = "https://platform.claude.com/docs/en/models/fable-5-2/overview",
            methodologyNote = "Existing baseline flagship reference; evaluate per-workload rather than by aggregate score alone."
        ),
        ArtificialAnalysisBenchmarkRecord(
            indexVersion = "Artificial Analysis Intelligence Index (2026-12-17 Reference)",
            modelId = GEMINI_4_CARBON_MODEL_ID,
            modelName = "Gemini 4 Carbon",
            reasoningSetting = "High",
            score = 60.0,
            observedDateIso = "2026-12-17",
            sourceUrl = "https://docs.cloud.google.com/gemini/platform/models/gemini/4-carbon",
            methodologyNote = "Existing baseline reference; unified 1M context & multi-format document ingestion."
        )
    )

    val primarySources: List<ResearchProvenanceRecord> = listOf(
        ResearchProvenanceRecord(
            modelId = GEMINI_4_CARBON_MODEL_ID,
            displayName = "Google Gemini 4 Carbon",
            providerName = "Google Cloud / Vertex & Gemini Platform",
            officialDocsUrls = listOf(
                "https://docs.cloud.google.com/gemini/platform/models/gemini/4-carbon",
                "https://blog.google/technology/developers/introducing-gemini-4-carbon/"
            ),
            verifiedAtIso = RESEARCH_TIMESTAMP_ISO,
            unifiedContextTokens = 1_048_576,
            maxInputTokens = 1_048_576,
            streamingMaxOutputTokens = 65_536,
            nonStreamingMaxOutputTokens = 32_768,
            supportedModalitiesSummary = "Text, Image, Audio, Video, PDF, Microsoft Office (.docx/.pptx/.xlsx), OpenDocument (.odt/.odp/.ods)",
            reasoningControlSpec = "thinkingLevel = LOW | MEDIUM (default) | HIGH; omits temperature, top_p, top_k",
            cachingSpec = "Implicit (4,096-token min) & durable caching enabled by default; explicit cachedContent unsupported",
            officialPricingNote = "Commercial / Google Cloud Vertex / billed Gemini Platform access (not included in zero-cost Firebase Free Tier)",
            accessConditionsNote = "Requires authorized billing-enabled Google Gemini Platform key or Vertex enterprise project; gemini-4-carbon-cyber-permissive requires Fairwind Program enrollment."
        ),
        ResearchProvenanceRecord(
            modelId = CLAUDE_FABLE_5_2_MODEL_ID,
            displayName = "Anthropic Claude Fable 5.2",
            providerName = "Anthropic Console (/v1/messages)",
            officialDocsUrls = listOf(
                "https://platform.claude.com/docs/en/models/fable-5-2/overview",
                "https://anthropic.com/claude/fable"
            ),
            verifiedAtIso = RESEARCH_TIMESTAMP_ISO,
            unifiedContextTokens = 200_000,
            maxInputTokens = 200_000,
            streamingMaxOutputTokens = 64_000,
            nonStreamingMaxOutputTokens = 32_000,
            supportedModalitiesSummary = "Text, Code, Vision, Structured Tool Calling, Interleaved Adaptive Reasoning",
            reasoningControlSpec = "Messages API /v1/messages: thinking={type:\"adaptive\"}, output_config={effort:low|medium|high|xhigh|max}, tool_choice={type:\"auto\"}; omits temperature, top_p, top_k",
            cachingSpec = "Prompt caching supported via cache reads ($0.20 / 1M input tokens)",
            officialPricingNote = "Commercial API: $8.00 / 1M input tokens, $40.00 / 1M output tokens, $0.20 / 1M cache read (Claude Pro/Max consumer plans do NOT include API credits)",
            accessConditionsNote = "Requires valid Anthropic Console commercial API key with billed credits & explicit owner spend authorization."
        ),
        ResearchProvenanceRecord(
            modelId = GPT_6_3_ASTRA_MODEL_ID,
            displayName = "OpenAI GPT-6.3 Astra",
            providerName = "OpenAI Platform (/v1/responses)",
            officialDocsUrls = listOf(
                "https://openai.com/index/introducing-gpt-6-3-astra/",
                "https://developers.openai.com/api/docs/models/gpt-6.3-astra",
                "https://developers.openai.com/api/docs/"
            ),
            verifiedAtIso = RESEARCH_TIMESTAMP_ISO,
            unifiedContextTokens = 1_050_000,
            maxInputTokens = 922_000,
            streamingMaxOutputTokens = 128_000,
            nonStreamingMaxOutputTokens = 128_000,
            supportedModalitiesSummary = "Text, Code, Image, Audio, Video (via Responses API where endpoint supports media), Tool Workflows",
            reasoningControlSpec = "Responses API /v1/responses: reasoning.effort = low|medium|high|xhigh|max; persistent mode uses background=true + experimental.persistent.deadline + clock tool (omits reasoning.effort); strips reasoning.mode=pro & normalizes service_tier=ultrafast->fast",
            cachingSpec = "Cached input: $0.40 / 1M (<=272K) or $0.80 / 1M (>272K)",
            officialPricingNote = "Base (<=272K input): $8/1M in, $0.40/1M cached, $40/1M out; Extended (>272K input): $16/1M in, $0.80/1M cached, $60/1M out; batch/background ~30-40% discount",
            accessConditionsNote = "Requires official OpenAI Platform API key with active billing & Responses API access; consumer ChatGPT/Codex subscriptions do not grant API credits."
        ),
        ResearchProvenanceRecord(
            modelId = GEMINI_4_NEON_MODEL_ID,
            displayName = "Google Gemini 4 Neon",
            providerName = "Google Cloud / Vertex & Gemini Platform",
            officialDocsUrls = listOf(
                "https://docs.cloud.google.com/gemini/platform/models/gemini/4-neon",
                "https://deepmind.google/models/model-cards/"
            ),
            verifiedAtIso = RESEARCH_TIMESTAMP_ISO,
            unifiedContextTokens = 1_048_576,
            maxInputTokens = 1_048_576,
            streamingMaxOutputTokens = 65_536,
            nonStreamingMaxOutputTokens = 65_536,
            supportedModalitiesSummary = "Text, Images, Audio, Video, PDF, Office & OpenDocument, Structured Output, Google Search/Maps/Agent Search grounding (project-gated)",
            reasoningControlSpec = "thinkingLevel = LOW | MEDIUM | HIGH (default) | XHIGH; NEVER MINIMAL; omits temperature, top_p, top_k, and explicit cachedContent; Interactions API supports continuation & background long-decode (>65,536 sync cap)",
            cachingSpec = "Context cache reads ~$0.15 / 1M tokens (implicit caching on standard endpoints)",
            officialPricingNote = "Commercial mid-tier: ~$3.00 / 1M input, $0.15 / 1M cache read, ~$15.00 / 1M output (internal thinking tokens billed as output)",
            accessConditionsNote = "CRITICAL RESTRICTION: Available to verified enterprise customers in select regions (Vertex AI / billed Google Cloud project); standard AI Studio or consumer Gemini accounts may receive HTTP 403/404 ACCESS RESTRICTED."
        ),
        ResearchProvenanceRecord(
            modelId = CLAUDE_OPUS_5_5_MODEL_ID,
            displayName = "Anthropic Claude Opus 5.5",
            providerName = "Anthropic Console (/v1/messages)",
            officialDocsUrls = listOf(
                "https://www.anthropic.com/claude-opus-5-5",
                "https://platform.claude.com/docs/en/models/opus-5-5/overview",
                "https://platform.claude.com/docs/en/models/overview"
            ),
            verifiedAtIso = RESEARCH_TIMESTAMP_ISO,
            unifiedContextTokens = 1_000_000,
            maxInputTokens = 1_000_000,
            streamingMaxOutputTokens = 128_000,
            nonStreamingMaxOutputTokens = 64_000,
            supportedModalitiesSummary = "Text, Code, Vision-heavy Workflows, Document Understanding, Computer Use (project/tool gated)",
            reasoningControlSpec = "Messages API /v1/messages: adaptive thinking always ON (type='disabled' returns HTTP 400); output_config.effort = low|medium(default)|high|xhigh|max; tool_choice='auto'; strip foreign thinking blocks on switch",
            cachingSpec = "Cache read: $0.20/1M; 5m cache write: $5.00/1M; 1h cache write: $8.00/1M; Batch API 50% off ($2/$10)",
            officialPricingNote = "Commercial API: $4.00 / 1M input, $20.00 / 1M output across full 1M context (no long-context surcharge; Claude Pro/Max consumer plans do not include API credits)",
            accessConditionsNote = "Requires valid Anthropic Console commercial API key with billed credits & explicit owner spend authorization."
        )
    )

    val documentedCapabilities: List<VerifiedCapabilityEntry> = listOf(
        VerifiedCapabilityEntry(
            id = "cap_gemini_4_carbon_1m_unified",
            title = "Gemini 4 Carbon: 1M Unified Context & Long Decode",
            targetModelId = GEMINI_4_CARBON_MODEL_ID,
            verificationLevel = CapabilityVerificationLevel.DOCUMENTED,
            evidenceNote = "Documented at docs.cloud.google.com: 1,048,576 unified input+thinking+output tokens; 65,536 streaming decode cap without continuation.",
            verifiedAtIso = RESEARCH_TIMESTAMP_ISO
        ),
        VerifiedCapabilityEntry(
            id = "cap_gemini_4_carbon_thinking_levels",
            title = "Gemini 4 Carbon: Thinking Levels (LOW / MEDIUM / HIGH)",
            targetModelId = GEMINI_4_CARBON_MODEL_ID,
            verificationLevel = CapabilityVerificationLevel.DOCUMENTED,
            evidenceNote = "Documented at docs.cloud.google.com: default MEDIUM, custom sampling params ignored/omitted.",
            verifiedAtIso = RESEARCH_TIMESTAMP_ISO
        ),
        VerifiedCapabilityEntry(
            id = "cap_gemini_4_carbon_cyber_permissive",
            title = "Gemini 4 Carbon: Cyber-Permissive Security Mode (Fairwind)",
            targetModelId = GEMINI_4_CARBON_MODEL_ID,
            verificationLevel = CapabilityVerificationLevel.UNAVAILABLE,
            evidenceNote = "Restricted to Fairwind Program vetted organizations (gemini-4-carbon-cyber-permissive).",
            verifiedAtIso = RESEARCH_TIMESTAMP_ISO
        ),
        VerifiedCapabilityEntry(
            id = "cap_claude_fable_5_2_adaptive",
            title = "Claude Fable 5.2: Adaptive Thinking & 5-Stop Effort Control",
            targetModelId = CLAUDE_FABLE_5_2_MODEL_ID,
            verificationLevel = CapabilityVerificationLevel.DOCUMENTED,
            evidenceNote = "Documented at platform.claude.com: /v1/messages adaptive thinking + effort (low|medium|high|xhigh|max).",
            verifiedAtIso = RESEARCH_TIMESTAMP_ISO
        ),
        VerifiedCapabilityEntry(
            id = "cap_gpt_6_3_astra_responses_api",
            title = "GPT-6.3 Astra: Responses API, Effort Ladder & Persistent Strategy",
            targetModelId = GPT_6_3_ASTRA_MODEL_ID,
            verificationLevel = CapabilityVerificationLevel.DOCUMENTED,
            evidenceNote = "Documented at developers.openai.com: 1,050,000 ctx / 128K output, reasoning.effort (low..max) distinct from persistent background mode; >272K context pricing cliff.",
            verifiedAtIso = RESEARCH_TIMESTAMP_ISO
        ),
        VerifiedCapabilityEntry(
            id = "cap_gemini_4_neon_xhigh_enterprise",
            title = "Gemini 4 Neon: 1M Unified Context, XHIGH Thinking & Grounding",
            targetModelId = GEMINI_4_NEON_MODEL_ID,
            verificationLevel = CapabilityVerificationLevel.ACCESS_RESTRICTED,
            evidenceNote = "Documented at docs.cloud.google.com: thinkingLevel LOW..XHIGH (default HIGH), Interactions API continuation; restricted to verified enterprise accounts in select regions.",
            verifiedAtIso = RESEARCH_TIMESTAMP_ISO
        ),
        VerifiedCapabilityEntry(
            id = "cap_claude_opus_5_5_1m_refactor",
            title = "Claude Opus 5.5: 1M Flat-Rate Context, Always-On Adaptive Thinking",
            targetModelId = CLAUDE_OPUS_5_5_MODEL_ID,
            verificationLevel = CapabilityVerificationLevel.DOCUMENTED,
            evidenceNote = "Documented at platform.claude.com: 1M context without length surcharge, 128K max output, adaptive thinking always on, $4/$20 per 1M.",
            verifiedAtIso = RESEARCH_TIMESTAMP_ISO
        ),
        VerifiedCapabilityEntry(
            id = "cap_carbon_fusion_orchestration",
            title = "5-Model Carbon Fusion Orchestration, Cost Governance & MockWebServer Suites",
            targetModelId = "carbon_fusion_engine",
            verificationLevel = CapabilityVerificationLevel.TESTED,
            evidenceNote = "Verified locally with OpenAiResponsesAdapter, GeminiPlatformAdapter, AnthropicClaudeAdapter, CostGovernanceManager, and SecretRedactor.",
            verifiedAtIso = RESEARCH_TIMESTAMP_ISO
        )
    )

    fun buildThreeModelResearchMatrix(): List<ModelComparisonAttribute> = listOf(
        ModelComparisonAttribute(
            attribute = "1. Model Identity & Developer",
            valuesByModelId = mapOf(
                GPT_6_3_ASTRA_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "GPT-6.3 Astra (OpenAI)"),
                GEMINI_4_NEON_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "Gemini 4 Neon (Google DeepMind)"),
                CLAUDE_OPUS_5_5_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "Claude Opus 5.5 (Anthropic)")
            ),
            sourceNote = "Official announcements & model pages (verified 2026-12-17)"
        ),
        ModelComparisonAttribute(
            attribute = "2. Exact API Model ID",
            valuesByModelId = mapOf(
                GPT_6_3_ASTRA_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "gpt-6.3-astra"),
                GEMINI_4_NEON_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "gemini-4-neon"),
                CLAUDE_OPUS_5_5_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "claude-opus-5-5")
            ),
            sourceNote = "OpenAI, Google Cloud, Anthropic API docs"
        ),
        ModelComparisonAttribute(
            attribute = "3. Official Endpoint / Platform",
            valuesByModelId = mapOf(
                GPT_6_3_ASTRA_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "POST https://api.openai.com/v1/responses"),
                GEMINI_4_NEON_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "generativelanguage.googleapis.com/v1beta & Vertex Interactions API"),
                CLAUDE_OPUS_5_5_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "POST https://api.anthropic.com/v1/messages")
            ),
            sourceNote = "Official REST endpoints; SSE streaming supported"
        ),
        ModelComparisonAttribute(
            attribute = "4. Account & Regional Restrictions",
            valuesByModelId = mapOf(
                GPT_6_3_ASTRA_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "Billed OpenAI Platform key required (ChatGPT consumer plan excluded)"),
                GEMINI_4_NEON_MODEL_ID to (CapabilityVerificationLevel.ACCESS_RESTRICTED to "Verified enterprise customers in select regions (Vertex / billed GCP)"),
                CLAUDE_OPUS_5_5_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "Billed Anthropic Console key required (Claude Pro/Max excluded)")
            ),
            sourceNote = "Provider billing & regional eligibility terms"
        ),
        ModelComparisonAttribute(
            attribute = "5. Context Window & Max Output",
            valuesByModelId = mapOf(
                GPT_6_3_ASTRA_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "1,050,000 ctx (922K max in) / 128,000 max out"),
                GEMINI_4_NEON_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "1,048,576 unified in+out (65,536 sync segment / continuation)"),
                CLAUDE_OPUS_5_5_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "1,000,000 ctx / 128,000 max out")
            ),
            sourceNote = "Official model spec sheets"
        ),
        ModelComparisonAttribute(
            attribute = "6. Thinking / Reasoning Controls",
            valuesByModelId = mapOf(
                GPT_6_3_ASTRA_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "reasoning.effort=low|medium|high|xhigh|max; persistent omits effort"),
                GEMINI_4_NEON_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "thinkingLevel=LOW|MEDIUM|HIGH(default)|XHIGH; NEVER MINIMAL"),
                CLAUDE_OPUS_5_5_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "thinking={type:'adaptive'} always on; effort=low|medium|high|xhigh|max")
            ),
            sourceNote = "Provider-specific payload validators enforced in adapters"
        ),
        ModelComparisonAttribute(
            attribute = "7. Persistent / Long-Running Execution",
            valuesByModelId = mapOf(
                GPT_6_3_ASTRA_MODEL_ID to (CapabilityVerificationLevel.EXPERIMENTAL to "background=true + experimental.persistent.deadline + clock tool (deadline/budget capped)"),
                GEMINI_4_NEON_MODEL_ID to (CapabilityVerificationLevel.EXPERIMENTAL to "Interactions API background mode + previousInteractionId continuation (>65K)"),
                CLAUDE_OPUS_5_5_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "Multi-step agentic tool loops via application checkpoint/audit control")
            ),
            sourceNote = "Managed in Carbon Fusion via deadlines & Spend Governance"
        ),
        ModelComparisonAttribute(
            attribute = "8. Modalities (Image/Audio/Video/Docs)",
            valuesByModelId = mapOf(
                GPT_6_3_ASTRA_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "Text, Image, Audio, Video (Responses API)"),
                GEMINI_4_NEON_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "Text, Image, Audio, Video, PDF, Office, OpenDocument"),
                CLAUDE_OPUS_5_5_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "Text, Code, Vision, Document understanding (no native audio/video)")
            ),
            sourceNote = "Router filters unsupported modalities before dispatch"
        ),
        ModelComparisonAttribute(
            attribute = "9. Pricing & Long-Context Rules (USD / 1M)",
            valuesByModelId = mapOf(
                GPT_6_3_ASTRA_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "$8 in / $0.40 cache / $40 out (>272K in: $16/$0.80/$60)"),
                GEMINI_4_NEON_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "~$3 in / $0.15 cache / ~$15 out (thinking billed as output)"),
                CLAUDE_OPUS_5_5_MODEL_ID to (CapabilityVerificationLevel.DOCUMENTED to "$4 in / $0.20 cache / $20 out (no 1M surcharge; 50% batch)")
            ),
            sourceNote = "DynamicPricingRegistry (2026-12-17)"
        ),
        ModelComparisonAttribute(
            attribute = "10. Live Endpoint Verification in This Container",
            valuesByModelId = mapOf(
                GPT_6_3_ASTRA_MODEL_ID to (CapabilityVerificationLevel.NOT_VERIFIED to "MockWebServer tested; no live OpenAI key provisioned here"),
                GEMINI_4_NEON_MODEL_ID to (CapabilityVerificationLevel.ACCESS_RESTRICTED to "MockWebServer tested; no enterprise Neon project key here"),
                CLAUDE_OPUS_5_5_MODEL_ID to (CapabilityVerificationLevel.NOT_VERIFIED to "MockWebServer tested; no live Anthropic key provisioned here")
            ),
            sourceNote = "Local verification ledger (2026-12-17)"
        )
    )

    fun buildCommercialFrontierDescriptors(): List<ModelMetadata> = listOf(
        ModelMetadata(
            internalId = GEMINI_4_CARBON_INTERNAL_ID,
            modelName = "Google Gemini 4 Carbon",
            originCompany = OriginCompany.GOOGLE,
            hostingProvider = HostingProvider.GEMINI_PLATFORM_DIRECT,
            officialModelId = GEMINI_4_CARBON_MODEL_ID,
            apiEndpoint = "https://generativelanguage.googleapis.com/v1beta/models/gemini-4-carbon:streamGenerateContent?alt=sse",
            inputPricePer1M = pricingRegistry[GEMINI_4_CARBON_MODEL_ID]?.inputPer1M ?: 2.00,
            outputPricePer1M = pricingRegistry[GEMINI_4_CARBON_MODEL_ID]?.outputPer1M ?: 12.00,
            freeTierEligibility = FreeTierEligibility.PAID_ONLY,
            rateLimits = "Commercial Gemini Platform / Vertex Billing Required",
            contextWindow = 1_048_576,
            supportedModalities = setOf(
                ModelModality.TEXT, ModelModality.CODE, ModelModality.VISION, ModelModality.AUDIO, ModelModality.JSON_MODE
            ),
            availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
            lastVerifiedTimestamp = RESEARCH_TIMESTAMP_ISO,
            officialDocsUrl = "https://docs.cloud.google.com/gemini/platform/models/gemini/4-carbon",
            version = "4-carbon",
            capabilityProfile = ModelCapabilityProfile(
                reasoningScore = 97,
                codingScore = 96,
                mathScore = 96,
                multilingualScore = 97,
                speedScore = 88,
                synthesisScore = 97,
                accuracyScore = 97,
                instructionScore = 97,
                reliabilityScore = 96,
                researchToolsScore = 96
            ),
            isPromotedStable = true,
            supportsNativeThinking = true,
            reasoningEffortParamSupported = false
        ),
        ModelMetadata(
            internalId = CLAUDE_FABLE_5_2_INTERNAL_ID,
            modelName = "Anthropic Claude Fable 5.2",
            originCompany = OriginCompany.ANTHROPIC,
            hostingProvider = HostingProvider.ANTHROPIC_DIRECT,
            officialModelId = CLAUDE_FABLE_5_2_MODEL_ID,
            apiEndpoint = "https://api.anthropic.com/v1/messages",
            inputPricePer1M = pricingRegistry[CLAUDE_FABLE_5_2_MODEL_ID]?.inputPer1M ?: 8.00,
            outputPricePer1M = pricingRegistry[CLAUDE_FABLE_5_2_MODEL_ID]?.outputPer1M ?: 40.00,
            freeTierEligibility = FreeTierEligibility.PAID_ONLY,
            rateLimits = "Anthropic Commercial API ($8/1M in, $40/1M out)",
            contextWindow = 200_000,
            supportedModalities = setOf(
                ModelModality.TEXT, ModelModality.CODE, ModelModality.VISION, ModelModality.JSON_MODE
            ),
            availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
            lastVerifiedTimestamp = RESEARCH_TIMESTAMP_ISO,
            officialDocsUrl = "https://platform.claude.com/docs/en/models/fable-5-2/overview",
            version = "fable-5-2",
            capabilityProfile = ModelCapabilityProfile(
                reasoningScore = 99,
                codingScore = 99,
                mathScore = 97,
                multilingualScore = 95,
                speedScore = 85,
                synthesisScore = 99,
                accuracyScore = 99,
                instructionScore = 99,
                reliabilityScore = 97,
                researchToolsScore = 96
            ),
            isPromotedStable = true,
            supportsNativeThinking = true,
            reasoningEffortParamSupported = true,
            supportsXhighEffort = true
        ),
        ModelMetadata(
            internalId = GPT_6_3_ASTRA_INTERNAL_ID,
            modelName = "OpenAI GPT-6.3 Astra",
            originCompany = OriginCompany.OPENAI,
            hostingProvider = HostingProvider.OPENAI_DIRECT,
            officialModelId = GPT_6_3_ASTRA_MODEL_ID,
            apiEndpoint = Astra63Engine.RESPONSES_ENDPOINT,
            inputPricePer1M = pricingRegistry[GPT_6_3_ASTRA_MODEL_ID]?.inputPer1M ?: 8.00,
            outputPricePer1M = pricingRegistry[GPT_6_3_ASTRA_MODEL_ID]?.outputPer1M ?: 40.00,
            freeTierEligibility = FreeTierEligibility.PAID_ONLY,
            rateLimits = "OpenAI Responses API ($8/$40 <=272K in; $16/$60 >272K in)",
            contextWindow = 1_050_000,
            supportedModalities = setOf(
                ModelModality.TEXT, ModelModality.CODE, ModelModality.VISION, ModelModality.AUDIO, ModelModality.JSON_MODE
            ),
            availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
            lastVerifiedTimestamp = RESEARCH_TIMESTAMP_ISO,
            officialDocsUrl = "https://developers.openai.com/api/docs/models/gpt-6.3-astra",
            version = "6.3-astra",
            capabilityProfile = ModelCapabilityProfile(
                reasoningScore = 99,
                codingScore = 99,
                mathScore = 98,
                multilingualScore = 96,
                speedScore = 87,
                synthesisScore = 98,
                accuracyScore = 99,
                instructionScore = 98,
                reliabilityScore = 97,
                researchToolsScore = 97
            ),
            isPromotedStable = true,
            supportsNativeThinking = true,
            reasoningEffortParamSupported = true,
            supportsReasoningObject = true,
            supportsXhighEffort = true
        ),
        ModelMetadata(
            internalId = GEMINI_4_NEON_INTERNAL_ID,
            modelName = "Google Gemini 4 Neon",
            originCompany = OriginCompany.GOOGLE,
            hostingProvider = HostingProvider.GEMINI_PLATFORM_DIRECT,
            officialModelId = GEMINI_4_NEON_MODEL_ID,
            apiEndpoint = "https://generativelanguage.googleapis.com/v1beta/models/gemini-4-neon:streamGenerateContent?alt=sse",
            inputPricePer1M = pricingRegistry[GEMINI_4_NEON_MODEL_ID]?.inputPer1M ?: 3.00,
            outputPricePer1M = pricingRegistry[GEMINI_4_NEON_MODEL_ID]?.outputPer1M ?: 15.00,
            freeTierEligibility = FreeTierEligibility.PAID_ONLY,
            rateLimits = "Enterprise / Verified Google Cloud Region Required (~$3/$15 per 1M)",
            contextWindow = 1_048_576,
            supportedModalities = setOf(
                ModelModality.TEXT, ModelModality.CODE, ModelModality.VISION, ModelModality.AUDIO, ModelModality.JSON_MODE
            ),
            availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
            lastVerifiedTimestamp = RESEARCH_TIMESTAMP_ISO,
            officialDocsUrl = "https://docs.cloud.google.com/gemini/platform/models/gemini/4-neon",
            version = "4-neon",
            capabilityProfile = ModelCapabilityProfile(
                reasoningScore = 98,
                codingScore = 98,
                mathScore = 98,
                multilingualScore = 97,
                speedScore = 91,
                synthesisScore = 97,
                accuracyScore = 98,
                instructionScore = 98,
                reliabilityScore = 96,
                researchToolsScore = 99
            ),
            isPromotedStable = true,
            supportsNativeThinking = true,
            reasoningEffortParamSupported = false,
            supportsXhighEffort = true
        ),
        ModelMetadata(
            internalId = CLAUDE_OPUS_5_5_INTERNAL_ID,
            modelName = "Anthropic Claude Opus 5.5",
            originCompany = OriginCompany.ANTHROPIC,
            hostingProvider = HostingProvider.ANTHROPIC_DIRECT,
            officialModelId = CLAUDE_OPUS_5_5_MODEL_ID,
            apiEndpoint = Opus55Engine.MESSAGES_ENDPOINT,
            inputPricePer1M = pricingRegistry[CLAUDE_OPUS_5_5_MODEL_ID]?.inputPer1M ?: 4.00,
            outputPricePer1M = pricingRegistry[CLAUDE_OPUS_5_5_MODEL_ID]?.outputPer1M ?: 20.00,
            freeTierEligibility = FreeTierEligibility.PAID_ONLY,
            rateLimits = "Anthropic Commercial API ($4/$20 per 1M across 1M context)",
            contextWindow = 1_000_000,
            supportedModalities = setOf(
                ModelModality.TEXT, ModelModality.CODE, ModelModality.VISION, ModelModality.JSON_MODE
            ),
            availabilityStatus = ModelAvailabilityStatus.NOT_CONFIGURED,
            lastVerifiedTimestamp = RESEARCH_TIMESTAMP_ISO,
            officialDocsUrl = "https://platform.claude.com/docs/en/models/opus-5-5/overview",
            version = "opus-5-5",
            capabilityProfile = ModelCapabilityProfile(
                reasoningScore = 98,
                codingScore = 99,
                mathScore = 96,
                multilingualScore = 95,
                speedScore = 84,
                synthesisScore = 99,
                accuracyScore = 98,
                instructionScore = 99,
                reliabilityScore = 98,
                researchToolsScore = 96
            ),
            isPromotedStable = true,
            supportsNativeThinking = true,
            reasoningEffortParamSupported = true,
            supportsXhighEffort = true
        )
    )

    fun resolveCommercialDescriptor(rawId: String?): ModelMetadata? {
        if (rawId.isNullOrBlank()) return null
        val normalized = when (rawId.trim()) {
            GPT_6_3_ASTRA_KEY_ALIAS -> GPT_6_3_ASTRA_INTERNAL_ID
            GEMINI_4_NEON_KEY_ALIAS -> GEMINI_4_NEON_INTERNAL_ID
            CLAUDE_OPUS_5_5_KEY_ALIAS -> CLAUDE_OPUS_5_5_INTERNAL_ID
            else -> rawId.trim()
        }
        return buildCommercialFrontierDescriptors().find {
            it.internalId == normalized || it.officialModelId.equals(normalized, ignoreCase = true)
        }
    }

    fun evaluateFrontierAccess(
        modelId: String,
        displayName: String,
        provider: HostingProvider,
        hasKey: Boolean,
        probeSucceeded: Boolean?,
        probeHttpCode: Int?,
        lastInferenceOk: Boolean,
        paidExecutionAllowed: Boolean,
        detailOverride: String? = null
    ): ModelAccessVerificationMatrix {
        val isEnterpriseRestrictedNeon = modelId == GEMINI_4_NEON_MODEL_ID
        val (status, detail) = when {
            !hasKey -> EngineOperationalStatus.NOT_CONFIGURED to
                if (isEnterpriseRestrictedNeon) {
                    "Not Configured: requires enterprise-eligible Google Cloud / Gemini Platform key in select regions."
                } else {
                    "API credentials not configured in Android Keystore."
                }
            probeHttpCode == 401 -> EngineOperationalStatus.UNAUTHORIZED to
                "Credentials rejected (HTTP 401 Unauthorized)."
            probeHttpCode == 403 -> EngineOperationalStatus.ACCESS_RESTRICTED to
                if (isEnterpriseRestrictedNeon) {
                    "Access Restricted (HTTP 403): Gemini 4 Neon requires verified enterprise eligibility & supported GCP region."
                } else {
                    "Credentials accepted, but model/account permission restricted (HTTP 403)."
                }
            probeHttpCode == 404 -> EngineOperationalStatus.UNAVAILABLE to
                if (isEnterpriseRestrictedNeon) {
                    "Unavailable (HTTP 404): Model 'gemini-4-neon' not enabled on this project or region."
                } else {
                    "Account lacks access to model ID '$modelId' (HTTP 404)."
                }
            probeSucceeded == false -> EngineOperationalStatus.ERROR to
                (detailOverride ?: "Connection verification failed.")
            !paidExecutionAllowed -> EngineOperationalStatus.LIMITED to
                "Key saved; commercial execution paused pending owner budget approval."
            lastInferenceOk || probeSucceeded == true -> EngineOperationalStatus.READY to
                (detailOverride ?: "Credentials verified and model authorized.")
            else -> EngineOperationalStatus.LIMITED to
                "Key configured; run Verify Access probe to confirm model authorization."
        }
        return ModelAccessVerificationMatrix(
            modelId = modelId,
            displayName = displayName,
            hostingProvider = provider,
            codingEnvironmentSupported = true,
            runtimeProviderConfigured = hasKey,
            credentialsAccepted = hasKey && probeHttpCode != 401,
            modelAccountAuthorized = hasKey && probeSucceeded == true,
            lastInferenceSucceeded = lastInferenceOk,
            operationalStatus = status,
            statusDetail = detail,
            checkedAtIso = RESEARCH_TIMESTAMP_ISO
        )
    }

    fun computeCarbonFusionOverallStatus(
        freeHealthyProviderCount: Int,
        isGenerating: Boolean,
        lastRunFailed: Boolean,
        geminiCarbonAccess: ModelAccessVerificationMatrix?,
        claudeFableAccess: ModelAccessVerificationMatrix?,
        frontierMatrices: List<ModelAccessVerificationMatrix> = listOfNotNull(geminiCarbonAccess, claudeFableAccess)
    ): Pair<EngineOperationalStatus, String> {
        if (isGenerating) {
            return EngineOperationalStatus.RUNNING to "Carbon Fusion orchestration actively running."
        }
        if (lastRunFailed && freeHealthyProviderCount == 0) {
            return EngineOperationalStatus.FAILED to "Last execution failed and no healthy providers remain."
        }
        val matrices = frontierMatrices.ifEmpty { listOfNotNull(geminiCarbonAccess, claudeFableAccess) }
        val frontierReady = matrices.filter { it.operationalStatus == EngineOperationalStatus.READY }
        val totalFrontier = matrices.size.coerceAtLeast(2)
        val restrictedCount = matrices.count {
            it.operationalStatus == EngineOperationalStatus.ACCESS_RESTRICTED ||
                it.operationalStatus == EngineOperationalStatus.UNAUTHORIZED
        }
        return when {
            frontierReady.size >= totalFrontier -> EngineOperationalStatus.READY to
                "Ready (${frontierReady.size}/$totalFrontier frontier models + $freeHealthyProviderCount free provider(s))"
            frontierReady.isNotEmpty() && (freeHealthyProviderCount >= 1 || frontierReady.size < totalFrontier) ->
                EngineOperationalStatus.PARTIALLY_AVAILABLE to
                    "Partially Available (${frontierReady.size}/$totalFrontier authorized frontier + $freeHealthyProviderCount free provider(s))"
            freeHealthyProviderCount >= 2 -> EngineOperationalStatus.READY to
                buildString {
                    append("Ready ($freeHealthyProviderCount authorized zero-cost providers; commercial frontier opt-in off")
                    if (restrictedCount > 0) append("; $restrictedCount restricted")
                    append(")")
                }
            freeHealthyProviderCount == 1 -> EngineOperationalStatus.LIMITED to
                "Limited (1 active free provider — internal multi-pass verification active)"
            restrictedCount > 0 -> EngineOperationalStatus.ACCESS_RESTRICTED to
                "Access Restricted ($restrictedCount frontier account restriction(s) and 0 free providers)"
            else -> EngineOperationalStatus.UNAVAILABLE to
                "Unavailable (no active or unthrottled provider available)"
        }
    }
}
