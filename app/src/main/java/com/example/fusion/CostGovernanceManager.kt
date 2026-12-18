package com.example.fusion

import android.content.SharedPreferences
import com.example.models.FreeTierEligibility
import com.example.models.HostingProvider
import com.example.models.ModelMetadata
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap

/**
 * Explicit Budget & Cost Governance Service for CARBON FUSION ENGINE.
 * Default safety invariant: paidApiExecutionEnabled = false and max budget = $0.00.
 * Commercial endpoints (Anthropic Console, Gemini Platform Billing, OpenAI Platform) are
 * strictly blocked unless the owner explicitly authorizes paid execution AND sets positive limits.
 */
data class CostLimitPolicy(
    val paidApiExecutionEnabled: Boolean = false,
    val ownerApprovedPaidSession: Boolean = false,
    val globalSpendLimitUsd: Double = 0.0,
    val sessionSpendLimitUsd: Double = 0.0,
    val perRequestLimitUsd: Double = 0.0,
    val perProviderLimitsUsd: Map<HostingProvider, Double> = emptyMap(),
    val perModelLimitsUsd: Map<String, Double> = emptyMap(),
    val warningThresholdRatio: Double = 0.80
)

data class CostEstimate(
    val estimatedInputTokens: Int,
    val estimatedMaxOutputTokens: Int,
    val estimatedMaxCostUsd: Double,
    val pricingKnown: Boolean,
    val pricingNote: String
)

data class CostUsageEntry(
    val timestampMs: Long,
    val provider: HostingProvider,
    val modelId: String,
    val promptTokens: Int,
    val completionTokens: Int,
    val costUsd: Double,
    val isProviderReported: Boolean
)

data class CostGovernanceSnapshot(
    val policy: CostLimitPolicy = CostLimitPolicy(),
    val globalSpentUsd: Double = 0.0,
    val sessionSpentUsd: Double = 0.0,
    val providerSpentUsd: Map<HostingProvider, Double> = emptyMap(),
    val modelSpentUsd: Map<String, Double> = emptyMap(),
    val recentEntries: List<CostUsageEntry> = emptyList(),
    val budgetAlerts: List<String> = emptyList(),
    val isBudgetLockedOut: Boolean = false
) {
    val remainingSessionUsd: Double
        get() = (policy.sessionSpendLimitUsd - sessionSpentUsd).coerceAtLeast(0.0)
    val remainingGlobalUsd: Double
        get() = (policy.globalSpendLimitUsd - globalSpentUsd).coerceAtLeast(0.0)
}

sealed interface CostAuthorizationDecision {
    data object ApprovedZeroCost : CostAuthorizationDecision
    data class ApprovedPaidBudget(val estimate: CostEstimate, val remainingSessionUsd: Double) : CostAuthorizationDecision
    data class RequiresPaidOptIn(val modelName: String, val estimate: CostEstimate, val reason: String) : CostAuthorizationDecision
    data class RequiresOwnerApproval(val modelName: String, val estimate: CostEstimate, val reason: String) : CostAuthorizationDecision
    data class BudgetExceeded(val scope: String, val spentUsd: Double, val limitUsd: Double, val reason: String) : CostAuthorizationDecision
}

class CostGovernanceManager(
    private val prefs: SharedPreferences? = null
) {
    private var policy = loadPolicyFromPrefs()
    private var globalSpentUsd: Double = prefs?.getFloat(KEY_GLOBAL_SPENT, 0f)?.toDouble() ?: 0.0
    private var sessionSpentUsd: Double = 0.0
    private val providerSpent = ConcurrentHashMap<HostingProvider, Double>()
    private val modelSpent = ConcurrentHashMap<String, Double>()
    private val entries = mutableListOf<CostUsageEntry>()
    private val alerts = mutableListOf<String>()

    private val _snapshot = MutableStateFlow(buildSnapshot())
    val snapshot: StateFlow<CostGovernanceSnapshot> = _snapshot.asStateFlow()

    @Synchronized
    fun configurePolicy(
        paidApiExecutionEnabled: Boolean,
        ownerApprovedPaidSession: Boolean = paidApiExecutionEnabled,
        globalSpendLimitUsd: Double = policy.globalSpendLimitUsd,
        sessionSpendLimitUsd: Double = policy.sessionSpendLimitUsd,
        perRequestLimitUsd: Double = policy.perRequestLimitUsd,
        perProviderLimitsUsd: Map<HostingProvider, Double> = policy.perProviderLimitsUsd,
        perModelLimitsUsd: Map<String, Double> = policy.perModelLimitsUsd
    ) {
        policy = CostLimitPolicy(
            paidApiExecutionEnabled = paidApiExecutionEnabled,
            ownerApprovedPaidSession = ownerApprovedPaidSession,
            globalSpendLimitUsd = globalSpendLimitUsd.coerceAtLeast(0.0),
            sessionSpendLimitUsd = sessionSpendLimitUsd.coerceAtLeast(0.0),
            perRequestLimitUsd = perRequestLimitUsd.coerceAtLeast(0.0),
            perProviderLimitsUsd = perProviderLimitsUsd.mapValues { it.value.coerceAtLeast(0.0) },
            perModelLimitsUsd = perModelLimitsUsd.mapValues { it.value.coerceAtLeast(0.0) }
        )
        persistPolicy()
        publish()
    }

    @Synchronized
    fun approveFirstPaidAction() {
        policy = policy.copy(
            paidApiExecutionEnabled = true,
            ownerApprovedPaidSession = true
        )
        persistPolicy()
        publish()
    }

    @Synchronized
    fun resetSessionSpend() {
        sessionSpentUsd = 0.0
        alerts.clear()
        publish()
    }

    @Synchronized
    fun resetAllSpend() {
        globalSpentUsd = 0.0
        sessionSpentUsd = 0.0
        providerSpent.clear()
        modelSpent.clear()
        entries.clear()
        alerts.clear()
        prefs?.edit()?.putFloat(KEY_GLOBAL_SPENT, 0f)?.apply()
        publish()
    }

    fun isZeroCostModel(model: ModelMetadata): Boolean =
        model.isStrictlyZeroCost &&
            model.hostingProvider != HostingProvider.ANTHROPIC_DIRECT &&
            model.hostingProvider != HostingProvider.OPENAI_DIRECT &&
            model.hostingProvider != HostingProvider.GEMINI_PLATFORM_DIRECT

    fun estimateRequestCost(
        model: ModelMetadata,
        promptText: String,
        expectedOutputTokens: Int = 2_048
    ): CostEstimate {
        if (isZeroCostModel(model)) {
            return CostEstimate(
                estimatedInputTokens = estimateTokenCount(promptText),
                estimatedMaxOutputTokens = expectedOutputTokens,
                estimatedMaxCostUsd = 0.0,
                pricingKnown = true,
                pricingNote = "$0.00 verified free-tier model"
            )
        }
        val inputTokens = estimateTokenCount(promptText).coerceAtLeast(16)
        val pricingRule = CarbonFusionResearchRegistry.getPricingRule(model.officialModelId)
        val overLongContextCliff = pricingRule?.longContextInputThresholdTokens != null &&
            inputTokens > pricingRule.longContextInputThresholdTokens
        val inputRate = when {
            overLongContextCliff && pricingRule?.longContextInputPer1M != null -> pricingRule.longContextInputPer1M
            pricingRule != null -> pricingRule.inputPer1M
            else -> model.inputPricePer1M.coerceAtLeast(0.0)
        }
        val outputRate = when {
            overLongContextCliff && pricingRule?.longContextOutputPer1M != null -> pricingRule.longContextOutputPer1M
            pricingRule != null -> pricingRule.outputPer1M
            else -> model.outputPricePer1M.coerceAtLeast(0.0)
        }
        val pricingKnown = inputRate > 0.0 || outputRate > 0.0
        val estimatedUsd = (inputTokens / 1_000_000.0) * inputRate + (expectedOutputTokens / 1_000_000.0) * outputRate
        return CostEstimate(
            estimatedInputTokens = inputTokens,
            estimatedMaxOutputTokens = expectedOutputTokens,
            estimatedMaxCostUsd = estimatedUsd,
            pricingKnown = pricingKnown,
            pricingNote = if (pricingKnown) {
                val cliffSuffix = if (overLongContextCliff) " (extended context >${pricingRule?.longContextInputThresholdTokens} tokens)" else ""
                "Estimated at $$inputRate/1M in, $$outputRate/1M out$cliffSuffix"
            } else {
                "Commercial pricing unverified for ${model.officialModelId}"
            }
        )
    }

    @Synchronized
    fun authorizeCall(
        model: ModelMetadata,
        promptText: String,
        expectedOutputTokens: Int = 2_048
    ): CostAuthorizationDecision {
        if (isZeroCostModel(model) && model.freeTierEligibility != FreeTierEligibility.PAID_ONLY) {
            return CostAuthorizationDecision.ApprovedZeroCost
        }

        val estimate = estimateRequestCost(model, promptText, expectedOutputTokens)
        if (!policy.paidApiExecutionEnabled) {
            return CostAuthorizationDecision.RequiresPaidOptIn(
                modelName = model.modelName,
                estimate = estimate,
                reason = "Commercial API execution is disabled by default ($0.00 Free-Only Guard). Enable Paid API Opt-In in Settings -> Cost Governance to invoke ${model.modelName}."
            )
        }
        if (!policy.ownerApprovedPaidSession) {
            return CostAuthorizationDecision.RequiresOwnerApproval(
                modelName = model.modelName,
                estimate = estimate,
                reason = "Owner approval required before invoking paid model ${model.modelName} (estimated <= $${"%.4f".format(estimate.estimatedMaxCostUsd)})."
            )
        }
        if (policy.globalSpendLimitUsd <= 0.0 || policy.sessionSpendLimitUsd <= 0.0) {
            return CostAuthorizationDecision.BudgetExceeded(
                scope = "Global/Session Limit",
                spentUsd = sessionSpentUsd,
                limitUsd = policy.sessionSpendLimitUsd,
                reason = "Configured USD spend cap is $0.00. Raise session & global budget caps before calling ${model.modelName}."
            )
        }
        if (policy.perRequestLimitUsd > 0.0 && estimate.estimatedMaxCostUsd > policy.perRequestLimitUsd) {
            return CostAuthorizationDecision.BudgetExceeded(
                scope = "Per-Request Limit",
                spentUsd = estimate.estimatedMaxCostUsd,
                limitUsd = policy.perRequestLimitUsd,
                reason = "Estimated request cost ($${"%.4f".format(estimate.estimatedMaxCostUsd)}) exceeds per-request cap ($${"%.2f".format(policy.perRequestLimitUsd)})."
            )
        }
        if (globalSpentUsd + estimate.estimatedMaxCostUsd > policy.globalSpendLimitUsd) {
            return CostAuthorizationDecision.BudgetExceeded(
                scope = "Global Limit",
                spentUsd = globalSpentUsd,
                limitUsd = policy.globalSpendLimitUsd,
                reason = "Global spend cap ($${"%.2f".format(policy.globalSpendLimitUsd)}) reached or exceeded; paid calls locked."
            )
        }
        if (sessionSpentUsd + estimate.estimatedMaxCostUsd > policy.sessionSpendLimitUsd) {
            return CostAuthorizationDecision.BudgetExceeded(
                scope = "Session Limit",
                spentUsd = sessionSpentUsd,
                limitUsd = policy.sessionSpendLimitUsd,
                reason = "Session spend cap ($${"%.2f".format(policy.sessionSpendLimitUsd)}) reached or exceeded; paid calls locked."
            )
        }
        policy.perProviderLimitsUsd[model.hostingProvider]?.let { cap ->
            val current = providerSpent[model.hostingProvider] ?: 0.0
            if (current + estimate.estimatedMaxCostUsd > cap) {
                return CostAuthorizationDecision.BudgetExceeded(
                    scope = "Provider Limit (${model.hostingProvider.displayName})",
                    spentUsd = current,
                    limitUsd = cap,
                    reason = "Provider budget cap ($${"%.2f".format(cap)}) exceeded for ${model.hostingProvider.displayName}."
                )
            }
        }
        policy.perModelLimitsUsd[model.officialModelId]?.let { cap ->
            val current = modelSpent[model.officialModelId] ?: 0.0
            if (current + estimate.estimatedMaxCostUsd > cap) {
                return CostAuthorizationDecision.BudgetExceeded(
                    scope = "Model Limit (${model.officialModelId})",
                    spentUsd = current,
                    limitUsd = cap,
                    reason = "Model budget cap ($${"%.2f".format(cap)}) exceeded for ${model.officialModelId}."
                )
            }
        }

        val remaining = (policy.sessionSpendLimitUsd - sessionSpentUsd).coerceAtLeast(0.0)
        return CostAuthorizationDecision.ApprovedPaidBudget(estimate, remaining)
    }

    @Synchronized
    fun recordUsage(
        model: ModelMetadata,
        promptText: String,
        outputText: String,
        reportedPromptTokens: Int?,
        reportedCompletionTokens: Int?
    ): CostUsageEntry {
        val isReported = reportedPromptTokens != null && reportedCompletionTokens != null
        val pTokens = reportedPromptTokens ?: estimateTokenCount(promptText)
        val cTokens = reportedCompletionTokens ?: estimateTokenCount(outputText)
        val costUsd = if (isZeroCostModel(model)) {
            0.0
        } else {
            val rule = CarbonFusionResearchRegistry.getPricingRule(model.officialModelId)
            val overCliff = rule?.longContextInputThresholdTokens != null && pTokens > rule.longContextInputThresholdTokens
            val inRate = when {
                overCliff && rule?.longContextInputPer1M != null -> rule.longContextInputPer1M
                rule != null -> rule.inputPer1M
                else -> model.inputPricePer1M
            }
            val outRate = when {
                overCliff && rule?.longContextOutputPer1M != null -> rule.longContextOutputPer1M
                rule != null -> rule.outputPer1M
                else -> model.outputPricePer1M
            }
            (pTokens / 1_000_000.0) * inRate + (cTokens / 1_000_000.0) * outRate
        }
        if (costUsd > 0.0) {
            globalSpentUsd += costUsd
            sessionSpentUsd += costUsd
            providerSpent[model.hostingProvider] = (providerSpent[model.hostingProvider] ?: 0.0) + costUsd
            modelSpent[model.officialModelId] = (modelSpent[model.officialModelId] ?: 0.0) + costUsd
            prefs?.edit()?.putFloat(KEY_GLOBAL_SPENT, globalSpentUsd.toFloat())?.apply()
            evaluateBudgetAlerts()
        }
        val entry = CostUsageEntry(
            timestampMs = System.currentTimeMillis(),
            provider = model.hostingProvider,
            modelId = model.officialModelId,
            promptTokens = pTokens,
            completionTokens = cTokens,
            costUsd = costUsd,
            isProviderReported = isReported
        )
        entries.add(0, entry)
        if (entries.size > 100) {
            entries.removeAt(entries.lastIndex)
        }
        publish()
        return entry
    }

    private fun evaluateBudgetAlerts() {
        alerts.clear()
        if (policy.sessionSpendLimitUsd > 0.0) {
            val ratio = sessionSpentUsd / policy.sessionSpendLimitUsd
            if (ratio >= 1.0) {
                alerts.add("Session budget limit ($${"%.2f".format(policy.sessionSpendLimitUsd)}) reached. Commercial calls locked.")
            } else if (ratio >= policy.warningThresholdRatio) {
                alerts.add("Session budget at ${(ratio * 100).toInt()}% of $${"%.2f".format(policy.sessionSpendLimitUsd)} limit.")
            }
        }
        if (policy.globalSpendLimitUsd > 0.0) {
            val ratio = globalSpentUsd / policy.globalSpendLimitUsd
            if (ratio >= 1.0) {
                alerts.add("Global budget limit ($${"%.2f".format(policy.globalSpendLimitUsd)}) reached. Commercial calls locked.")
            } else if (ratio >= policy.warningThresholdRatio) {
                alerts.add("Global budget at ${(ratio * 100).toInt()}% of $${"%.2f".format(policy.globalSpendLimitUsd)} limit.")
            }
        }
    }

    private fun loadPolicyFromPrefs(): CostLimitPolicy {
        if (prefs == null) return CostLimitPolicy()
        return CostLimitPolicy(
            paidApiExecutionEnabled = prefs.getBoolean(KEY_PAID_ENABLED, false),
            ownerApprovedPaidSession = prefs.getBoolean(KEY_OWNER_APPROVED, false),
            globalSpendLimitUsd = prefs.getFloat(KEY_GLOBAL_LIMIT, 0f).toDouble(),
            sessionSpendLimitUsd = prefs.getFloat(KEY_SESSION_LIMIT, 0f).toDouble(),
            perRequestLimitUsd = prefs.getFloat(KEY_PER_REQUEST_LIMIT, 0f).toDouble()
        )
    }

    private fun persistPolicy() {
        prefs?.edit()
            ?.putBoolean(KEY_PAID_ENABLED, policy.paidApiExecutionEnabled)
            ?.putBoolean(KEY_OWNER_APPROVED, policy.ownerApprovedPaidSession)
            ?.putFloat(KEY_GLOBAL_LIMIT, policy.globalSpendLimitUsd.toFloat())
            ?.putFloat(KEY_SESSION_LIMIT, policy.sessionSpendLimitUsd.toFloat())
            ?.putFloat(KEY_PER_REQUEST_LIMIT, policy.perRequestLimitUsd.toFloat())
            ?.apply()
    }

    private fun publish() {
        _snapshot.update { buildSnapshot() }
    }

    private fun buildSnapshot(): CostGovernanceSnapshot {
        val lockedOut = policy.paidApiExecutionEnabled && (
            (policy.globalSpendLimitUsd > 0.0 && globalSpentUsd >= policy.globalSpendLimitUsd) ||
                (policy.sessionSpendLimitUsd > 0.0 && sessionSpentUsd >= policy.sessionSpendLimitUsd)
            )
        return CostGovernanceSnapshot(
            policy = policy,
            globalSpentUsd = globalSpentUsd,
            sessionSpentUsd = sessionSpentUsd,
            providerSpentUsd = providerSpent.toMap(),
            modelSpentUsd = modelSpent.toMap(),
            recentEntries = entries.toList(),
            budgetAlerts = alerts.toList(),
            isBudgetLockedOut = lockedOut
        )
    }

    companion object {
        private const val KEY_PAID_ENABLED = "cost_gov_paid_enabled"
        private const val KEY_OWNER_APPROVED = "cost_gov_owner_approved"
        private const val KEY_GLOBAL_LIMIT = "cost_gov_global_limit"
        private const val KEY_SESSION_LIMIT = "cost_gov_session_limit"
        private const val KEY_PER_REQUEST_LIMIT = "cost_gov_per_req_limit"
        private const val KEY_GLOBAL_SPENT = "cost_gov_global_spent"

        fun estimateTokenCount(text: String): Int =
            if (text.isBlank()) 0 else ((text.length + 3) / 4).coerceAtLeast(1)
    }
}
