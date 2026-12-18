package com.example.providers

import com.example.models.CatalogUpdateReport
import com.example.models.HostingProvider
import com.example.orchestration.FreeTierGuard
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager

/**
 * Coordinates live provider model discovery and monotonic upgrade/retirement verification
 * while preserving the hard $0.00 spend limit.
 */
class ProviderDiscoveryService(
    private val providerManager: ProviderManager,
    private val modelRegistry: ModelRegistry,
    private val modelUpdateManager: ModelUpdateManager
) {
    suspend fun discoverAllConfiguredCatalogs(): Map<String, CatalogUpdateReport> {
        val reports = mutableMapOf<String, CatalogUpdateReport>()
        providerManager.getConfiguredProviders().forEach { provider ->
            val adapter = providerManager.getAdapter(provider) ?: return@forEach
            val report = modelUpdateManager.checkProviderCatalog(adapter)
            reports[provider.id] = report
        }
        return reports
    }

    suspend fun discoverProvider(provider: HostingProvider): CatalogUpdateReport {
        val adapter = providerManager.getAdapter(provider)
            ?: return CatalogUpdateReport(
                checkedAtIso = "",
                providerId = provider.id,
                statusMessage = "No adapter registered.",
                verifiedFreeModelsCount = 0,
                flaggedPaidModelsCount = 0,
                auditEntries = emptyList()
            )
        val report = modelUpdateManager.checkProviderCatalog(adapter)
        // Ensure zero-cost rule remains strictly intact on every registered item
        modelRegistry.getModelsByProvider(provider).forEach { model ->
            if (!FreeTierGuard.isVerifiedZeroCostPricing(
                    provider = model.hostingProvider,
                    modelId = model.officialModelId,
                    promptPrice = model.inputPricePer1M,
                    completionPrice = model.outputPricePer1M
                )
            ) {
                modelRegistry.markModelAsPaidAndDisable(
                    model.internalId,
                    model.inputPricePer1M,
                    model.outputPricePer1M
                )
            }
        }
        return report
    }
}
