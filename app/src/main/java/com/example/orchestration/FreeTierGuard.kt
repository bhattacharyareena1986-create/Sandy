package com.example.orchestration

import com.example.models.FreeTierEligibility
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.models.ModelMetadata

sealed interface GuardDecision {
    data object Allowed : GuardDecision
    data class Rejected(val reason: String) : GuardDecision
}

/**
 * Enforces the hard non-bypassable spending invariant MAX_ALLOWED_API_COST = $0.00.
 */
object FreeTierGuard {

    const val MAX_ALLOWED_API_COST: Double = 0.0

    fun validate(
        model: ModelMetadata,
        isProviderConfigured: Boolean = true,
        allowDirectGeminiFallback: Boolean = false
    ): GuardDecision {
        if (MAX_ALLOWED_API_COST != 0.0) {
            return GuardDecision.Rejected("Global MAX_ALLOWED_API_COST invariant violation.")
        }
        if (model.inputPricePer1M > MAX_ALLOWED_API_COST ||
            model.outputPricePer1M > MAX_ALLOWED_API_COST
        ) {
            return GuardDecision.Rejected(
                "${model.modelName} has non-zero pricing ($${model.inputPricePer1M}/$${model.outputPricePer1M}) and is blocked."
            )
        }
        if (model.freeTierEligibility == FreeTierEligibility.PAID_ONLY ||
            model.freeTierEligibility == FreeTierEligibility.UNAVAILABLE ||
            model.availabilityStatus == ModelAvailabilityStatus.PAID_API_ONLY
        ) {
            return GuardDecision.Rejected("${model.modelName} is not eligible for free-tier execution.")
        }
        if (model.hostingProvider == HostingProvider.OPENROUTER_FREE &&
            !model.officialModelId.endsWith(":free") &&
            model.officialModelId != "openrouter/free"
        ) {
            return GuardDecision.Rejected(
                "OpenRouter endpoint ${model.officialModelId} lacks required :free suffix."
            )
        }
        if (model.hostingProvider == HostingProvider.OPENAI_DIRECT ||
            model.hostingProvider == HostingProvider.ANTHROPIC_DIRECT
        ) {
            return GuardDecision.Rejected(
                "${model.hostingProvider.displayName} has no permanent zero-cost API tier without explicit owner budget approval."
            )
        }
        if (model.hostingProvider == HostingProvider.GEMINI_PLATFORM_DIRECT) {
            val isStrictlyZeroCost = model.inputPricePer1M == 0.0 && model.outputPricePer1M == 0.0
            if (!allowDirectGeminiFallback || !isStrictlyZeroCost) {
                return GuardDecision.Rejected(
                    "${model.hostingProvider.displayName} has no permanent zero-cost API tier without explicit owner budget approval."
                )
            }
        }
        if (!isProviderConfigured) {
            return GuardDecision.Rejected("${model.hostingProvider.displayName} is not configured.")
        }
        if (model.availabilityStatus == ModelAvailabilityStatus.FREE_API_UNAVAILABLE ||
            model.availabilityStatus == ModelAvailabilityStatus.TEMPORARILY_UNAVAILABLE ||
            model.availabilityStatus == ModelAvailabilityStatus.RATE_LIMIT_REACHED
        ) {
            return GuardDecision.Rejected("${model.modelName} is currently ${model.availabilityStatus.label}.")
        }
        return GuardDecision.Allowed
    }

    fun evaluate(
        model: ModelMetadata,
        isProviderConfigured: Boolean,
        allowDirectGeminiFallback: Boolean = false
    ): GuardDecision = validate(model, isProviderConfigured, allowDirectGeminiFallback)

    fun isVerifiedZeroCostPricing(
        provider: HostingProvider,
        modelId: String,
        promptPrice: Double?,
        completionPrice: Double?,
        allowDirectGeminiFallback: Boolean = false
    ): Boolean {
        if (promptPrice != null && promptPrice > MAX_ALLOWED_API_COST) return false
        if (completionPrice != null && completionPrice > MAX_ALLOWED_API_COST) return false
        if (provider == HostingProvider.OPENROUTER_FREE && !modelId.endsWith(":free") && modelId != "openrouter/free") return false
        if (provider == HostingProvider.OPENAI_DIRECT || provider == HostingProvider.ANTHROPIC_DIRECT) return false
        if (provider == HostingProvider.GEMINI_PLATFORM_DIRECT) {
            return allowDirectGeminiFallback &&
                (promptPrice == null || promptPrice == 0.0) &&
                (completionPrice == null || completionPrice == 0.0)
        }
        return true
    }
}
