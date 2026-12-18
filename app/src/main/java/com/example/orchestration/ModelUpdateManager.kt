package com.example.orchestration

import com.example.data.models.ProviderId
import com.example.data.models.UpgradeAuditEntry
import com.example.data.models.UpgradeDecision
import com.example.models.CatalogUpdateReport
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.models.ModelMetadata
import com.example.providers.AIProviderAdapter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Safely checks official provider model catalogs, enforces $0.00 pricing,
 * disables newly paid/retired models, and executes monotonic upgrade decisions
 * (never silently downgrading a working model).
 */
class ModelUpdateManager(
    private val modelRegistry: ModelRegistry
) {
    private val _auditHistory = mutableListOf<UpgradeAuditEntry>()
    val auditHistory: List<UpgradeAuditEntry>
        get() = _auditHistory.toList()

    fun evaluateUpgradeCandidate(
        activeModel: ModelMetadata,
        candidateModel: ModelMetadata
    ): UpgradeAuditEntry {
        val ts = isoTimestampNow()
        val providerId = activeModel.hostingProvider.providerId ?: ProviderId.GEMINI
        val fromScore = activeModel.capabilityProfile.compositeScore
        val toScore = candidateModel.capabilityProfile.compositeScore

        val (decision, reason) = when {
            !candidateModel.isStrictlyZeroCost ->
                UpgradeDecision.REJECTED_DOWNGRADE to "Candidate has non-zero pricing or paid eligibility; blocked by $0.00 guard."
            toScore > fromScore -> {
                modelRegistry.upsertValidatedFreeModel(candidateModel.copy(isPromotedStable = true))
                UpgradeDecision.PROMOTED to "Candidate scored higher ($toScore > $fromScore) and passed zero-cost validation."
            }
            toScore == fromScore ->
                UpgradeDecision.KEPT_EQUAL to "Candidate scored equal ($toScore == $fromScore); keeping current stable model."
            else ->
                UpgradeDecision.REJECTED_DOWNGRADE to "Monotonic power guard rejected lower-scoring candidate ($toScore < $fromScore)."
        }

        return UpgradeAuditEntry(
            timestampIso = ts,
            providerId = providerId,
            fromModelId = activeModel.officialModelId,
            toModelId = candidateModel.officialModelId,
            fromScore = fromScore,
            toScore = toScore,
            decision = decision,
            reason = reason
        ).also { _auditHistory.add(0, it) }
    }

    suspend fun checkProviderCatalog(adapter: AIProviderAdapter): CatalogUpdateReport {
        val checkedAt = isoTimestampNow()
        val provider = adapter.hostingProvider
        val providerEnum = provider.providerId ?: ProviderId.GEMINI

        if (!adapter.isConfigured()) {
            return CatalogUpdateReport(
                checkedAtIso = checkedAt,
                providerId = provider.id,
                statusMessage = "${provider.displayName} is not configured.",
                verifiedFreeModelsCount = 0,
                flaggedPaidModelsCount = 0,
                auditEntries = emptyList()
            )
        }

        val result = adapter.fetchModelCatalog()
        return result.fold(
            onSuccess = { remoteModels ->
                val remoteById = remoteModels.associateBy { it.id }
                var verifiedFree = 0
                var flaggedPaid = 0
                val entries = mutableListOf<UpgradeAuditEntry>()

                modelRegistry.getModelsByProvider(provider).forEach { local ->
                    val remote = remoteById[local.officialModelId]
                    if (remote != null) {
                        val stillFree = FreeTierGuard.isVerifiedZeroCostPricing(
                            provider = provider,
                            modelId = remote.id,
                            promptPrice = remote.promptPrice,
                            completionPrice = remote.completionPrice
                        )
                        if (!stillFree) {
                            flaggedPaid++
                            modelRegistry.markModelAsPaidAndDisable(
                                internalId = local.internalId,
                                inputPrice = remote.promptPrice ?: 1.0,
                                outputPrice = remote.completionPrice ?: 1.0
                            )
                            val entry = UpgradeAuditEntry(
                                timestampIso = checkedAt,
                                providerId = providerEnum,
                                fromModelId = local.officialModelId,
                                toModelId = local.officialModelId,
                                fromScore = local.capabilityProfile.compositeScore,
                                toScore = 0,
                                decision = UpgradeDecision.REJECTED_DOWNGRADE,
                                reason = "Disabled ${local.modelName}: non-zero pricing detected."
                            )
                            entries.add(entry)
                            _auditHistory.add(0, entry)
                        } else {
                            verifiedFree++
                            modelRegistry.updateAvailability(
                                local.internalId,
                                ModelAvailabilityStatus.FREE_API_AVAILABLE
                            )
                            val entry = UpgradeAuditEntry(
                                timestampIso = checkedAt,
                                providerId = providerEnum,
                                fromModelId = local.officialModelId,
                                toModelId = local.officialModelId,
                                fromScore = local.capabilityProfile.compositeScore,
                                toScore = local.capabilityProfile.compositeScore,
                                decision = UpgradeDecision.KEPT_EQUAL,
                                reason = "Verified $0.00 free endpoint active in live catalog."
                            )
                            entries.add(entry)
                            _auditHistory.add(0, entry)
                        }
                    } else if (remoteModels.isNotEmpty() && provider != HostingProvider.FIREBASE_AI_LOGIC) {
                        modelRegistry.updateAvailability(
                            local.internalId,
                            ModelAvailabilityStatus.FREE_API_UNAVAILABLE
                        )
                    }
                }

                CatalogUpdateReport(
                    checkedAtIso = checkedAt,
                    providerId = provider.id,
                    statusMessage = "Verified $verifiedFree free model(s) across ${remoteModels.size} catalog entries.",
                    verifiedFreeModelsCount = verifiedFree,
                    flaggedPaidModelsCount = flaggedPaid,
                    auditEntries = entries
                )
            },
            onFailure = { error ->
                CatalogUpdateReport(
                    checkedAtIso = checkedAt,
                    providerId = provider.id,
                    statusMessage = "Catalog check failed: ${error.localizedMessage ?: "Network error"}",
                    verifiedFreeModelsCount = 0,
                    flaggedPaidModelsCount = 0,
                    auditEntries = emptyList()
                )
            }
        )
    }

    private fun isoTimestampNow(): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date())
    }
}
