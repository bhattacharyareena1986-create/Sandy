package com.example.fusion

import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.models.ModelMetadata
import com.example.orchestration.ModelRegistry
import com.example.orchestration.QuotaManager
import com.example.quota.ModelCooldownRegistry
import com.example.security.SecureCredentialStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * Adaptive Anthropic Messages Sanitized API Payload Helper enforcing Claude Opus 5.5 rules:
 * - ALWAYS omit temperature, top_p, top_k
 * - ALWAYS send thinking = { type: "adaptive" }
 * - NEVER send forced tool_choice ("any" or "tool"); strictly "auto"
 */
data class AdaptiveAnthropicRequestPayload(
    val model: String = "claude-opus-5-5",
    val prompt: String,
    val effort: String = AdaptiveEffort.HIGH,
    val temperature: Double? = null,
    val topP: Double? = null,
    val topK: Int? = null,
    val thinkingType: String = "adaptive",
    val toolChoiceType: String = "auto"
)

object MultiEngineGuard {

    fun sanitizeAdaptiveAnthropicPayload(payload: AdaptiveAnthropicRequestPayload): AdaptiveAnthropicRequestPayload {
        val safeEffort = payload.effort.lowercase().takeIf {
            it in setOf(AdaptiveEffort.LOW, AdaptiveEffort.MEDIUM, AdaptiveEffort.HIGH, AdaptiveEffort.XHIGH, AdaptiveEffort.MAX)
        } ?: AdaptiveEffort.HIGH
        val safeToolChoice = if (payload.toolChoiceType.lowercase() in setOf("any", "tool")) {
            "auto"
        } else {
            payload.toolChoiceType.lowercase().ifBlank { "auto" }
        }
        return payload.copy(
            model = "claude-opus-5-5",
            effort = safeEffort,
            temperature = null,
            topP = null,
            topK = null,
            thinkingType = "adaptive",
            toolChoiceType = safeToolChoice
        )
    }

    fun toAdaptiveMessagesJson(payload: AdaptiveAnthropicRequestPayload): JSONObject {
        val safe = sanitizeAdaptiveAnthropicPayload(payload)
        return JSONObject().apply {
            put("model", safe.model)
            put("thinking", JSONObject().put("type", "adaptive"))
            put("output_config", JSONObject().put("effort", safe.effort))
            put("tool_choice", JSONObject().put("type", safe.toolChoiceType))
            put(
                "messages",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("content", safe.prompt)
                )
            )
        }
    }

    fun sanitizeAstraPayload(payload: AstraRequestPayload): AstraRequestPayload =
        Astra63Engine.sanitizeAstraPayload(payload)

    fun sanitizeNeonPayload(payload: NeonRequestPayload): NeonRequestPayload =
        Neon4Engine.sanitizeNeonPayload(payload)

    fun sanitizeOpusPayload(payload: OpusRequestPayload): OpusRequestPayload =
        Opus55Engine.sanitizeOpusPayload(payload)
}

/**
 * Unified Dual-Tier API Key Pool & Self-Healing 429 Cooldown Router.
 * Evaluates configured Free Pool + optional official Paid Frontier credentials from Android Keystore
 * without ever exposing raw secrets to UI layers.
 */
class ApiKeyVaultRouter(
    private val modelRegistry: ModelRegistry,
    private val credentialStore: SecureCredentialStore? = null,
    private val quotaManager: QuotaManager? = null,
    private val cooldownRegistry: ModelCooldownRegistry? = null
) {

    fun computeRuntimeStatus(
        configuredFreeProviders: Set<HostingProvider>,
        nowEpochMs: Long = System.currentTimeMillis()
    ): EngineRuntimeStatus {
        val hasOpenAiKey = credentialStore?.hasApiKey(HostingProvider.OPENAI_DIRECT) == true
        val hasAnthropicKey = credentialStore?.hasApiKey(HostingProvider.ANTHROPIC_DIRECT) == true
        val hasPaidGeminiKey = credentialStore?.hasPaidGeminiBillingKey() == true

        val flags = EngineLiveApiFlags(
            astra63LiveApi = hasOpenAiKey,
            neon4LiveApi = hasPaidGeminiKey,
            carbon4LiveApi = hasPaidGeminiKey,
            opus55LiveApi = hasAnthropicKey,
            fable52LiveApi = hasOpenAiKey || hasAnthropicKey || hasPaidGeminiKey
        )

        val anyPaidActive = hasOpenAiKey || hasAnthropicKey || hasPaidGeminiKey
        val activeTier = when {
            anyPaidActive && configuredFreeProviders.isNotEmpty() -> EngineTierMode.HYBRID
            anyPaidActive -> EngineTierMode.PAID_FRONTIER
            else -> EngineTierMode.FREE_POOL
        }

        val healthMap = quotaManager?.healthSnapshots?.value.orEmpty()
        val healthyPool = buildList {
            modelRegistry.getAllModels()
                .filter { it.isStrictlyZeroCost && it.isPromotedStable && it.hostingProvider in configuredFreeProviders }
                .forEach { model ->
                    val cooldownUntil = healthMap[model.hostingProvider]?.cooldownUntilEpochMs
                        ?.takeIf { it > nowEpochMs }
                    val remainingCooldown = cooldownRegistry?.remainingCooldownMs(model.internalId, nowEpochMs) ?: 0L
                    val effectiveCooldown = if (remainingCooldown > 0L) {
                        nowEpochMs + remainingCooldown
                    } else {
                        cooldownUntil
                    }
                    add(
                        ProviderPoolHealthItem(
                            provider = model.hostingProvider.displayName,
                            model = model.officialModelId,
                            tier = "free",
                            cooldownUntil = effectiveCooldown
                        )
                    )
                }

            if (hasAnthropicKey) {
                add(ProviderPoolHealthItem("Anthropic Console", "claude-opus-5-5", "paid"))
            }
            if (hasOpenAiKey) {
                add(ProviderPoolHealthItem("OpenAI Platform", "gpt-6.3-astra", "paid"))
            }
            if (hasPaidGeminiKey) {
                add(ProviderPoolHealthItem("Google AI Billing", "gemini-4-neon", "paid"))
                add(ProviderPoolHealthItem("Google AI Billing", "gemini-4-carbon", "paid"))
            }
        }

        val anyFreeHealthy = healthyPool.any {
            it.tier == "free" && (it.cooldownUntil == null || it.cooldownUntil <= nowEpochMs)
        }
        return EngineRuntimeStatus(
            activeTier = activeTier,
            engines = flags,
            healthyProviders = healthyPool,
            carbon4Ready = anyFreeHealthy || hasPaidGeminiKey
        )
    }

    /**
     * Self-healing 429 / 503 handler: places ONLY the failed model into timed cooldown
     * and returns the next healthy sibling model immediately. Once cooldown expires,
     * [isModelHealthy] automatically returns true with zero manual reset needed.
     */
    fun recordRateLimitCooldown(
        failedModel: ModelMetadata,
        retryAfterSeconds: Long? = 60L,
        errorMessage: String = "HTTP 429 Rate Limit",
        nowEpochMs: Long = System.currentTimeMillis()
    ): Long {
        return cooldownRegistry?.recordModelCooldown(
            internalModelId = failedModel.internalId,
            retryAfterSeconds = retryAfterSeconds,
            errorMessage = errorMessage,
            nowEpochMs = nowEpochMs
        ) ?: 60_000L
    }

    fun isModelHealthy(
        model: ModelMetadata,
        configuredProviders: Set<HostingProvider>,
        nowEpochMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (model.hostingProvider !in configuredProviders) return false
        if (model.availabilityStatus == ModelAvailabilityStatus.FREE_API_UNAVAILABLE ||
            model.availabilityStatus == ModelAvailabilityStatus.PAID_API_ONLY ||
            model.isRetired
        ) return false
        return cooldownRegistry?.isCoolingDown(model.internalId, nowEpochMs) != true
    }

    fun selectNextHealthyFailover(
        excludedModelId: String,
        configuredProviders: Set<HostingProvider>,
        nowEpochMs: Long = System.currentTimeMillis()
    ): ModelMetadata? {
        return modelRegistry.getAllModels()
            .filter {
                it.internalId != excludedModelId &&
                    it.isStrictlyZeroCost &&
                    it.isPromotedStable &&
                    isModelHealthy(it, configuredProviders, nowEpochMs)
            }
            .sortedByDescending { it.capabilityProfile.weightedRankingScore }
            .firstOrNull()
    }
}
