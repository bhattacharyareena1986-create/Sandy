package com.example.providers

import com.example.models.CatalogUpdateReport
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager

/**
 * Coordinates all configured provider adapters and propagates configuration/status changes.
 */
class ProviderManager(
    private val adapters: Map<HostingProvider, AIProviderAdapter>,
    private val modelRegistry: ModelRegistry,
    private val quotaManager: QuotaManager,
    private val modelUpdateManager: ModelUpdateManager
) {
    fun refreshConfigurationStates() {
        adapters.forEach { (provider, adapter) ->
            val configured = adapter.isConfigured()
            quotaManager.setProviderConfigured(provider, configured)
            if (!provider.isCommercialProvider) {
                val status = if (configured) {
                    ModelAvailabilityStatus.FREE_API_AVAILABLE
                } else {
                    ModelAvailabilityStatus.NOT_CONFIGURED
                }
                modelRegistry.updateProviderAvailability(provider, status)
            }
        }
    }

    fun getAdapter(provider: HostingProvider): AIProviderAdapter? = adapters[provider]

    fun getConfiguredProviders(): Set<HostingProvider> =
        adapters.filter { (provider, adapter) ->
            !provider.isCommercialProvider && adapter.isConfigured()
        }.keys

    fun getConfiguredCommercialProviders(): Set<HostingProvider> =
        adapters.filter { (provider, adapter) ->
            provider.isCommercialProvider && adapter.isConfigured()
        }.keys

    suspend fun testProviderConnection(provider: HostingProvider): ConnectionTestResult {
        val adapter = adapters[provider] ?: return ConnectionTestResult(
            success = false,
            message = "No adapter registered for ${provider.displayName}.",
            latencyMs = 0L
        )
        if (!adapter.isConfigured()) {
            quotaManager.setProviderConfigured(provider, false)
            if (!provider.isCommercialProvider) {
                modelRegistry.updateProviderAvailability(provider, ModelAvailabilityStatus.NOT_CONFIGURED)
            }
            return ConnectionTestResult(
                success = false,
                message = "${provider.displayName} is not configured.",
                latencyMs = 0L,
                httpCode = 401
            )
        }
        val result = adapter.testConnection()
        if (result.success) {
            quotaManager.setProviderConfigured(provider, true)
            quotaManager.updateQuotaNote(provider, result.quotaNote)
            if (!provider.isCommercialProvider) {
                modelRegistry.updateProviderAvailability(provider, ModelAvailabilityStatus.FREE_API_AVAILABLE)
            }
        } else if (!provider.isCommercialProvider) {
            modelRegistry.updateProviderAvailability(provider, ModelAvailabilityStatus.TEMPORARILY_UNAVAILABLE)
        }
        return result
    }

    suspend fun probeCommercialModelAccess(provider: HostingProvider, modelId: String): ModelProbeResult {
        val adapter = adapters[provider] ?: return ModelProbeResult(
            modelId = modelId,
            success = false,
            httpCode = null,
            message = "No adapter registered for ${provider.displayName}.",
            latencyMs = 0L
        )
        return adapter.probeModelAccess(modelId)
    }

    suspend fun refreshCatalog(provider: HostingProvider): CatalogUpdateReport {
        val adapter = adapters[provider] ?: return CatalogUpdateReport(
            checkedAtIso = "",
            providerId = provider.id,
            statusMessage = "Adapter unavailable.",
            verifiedFreeModelsCount = 0,
            flaggedPaidModelsCount = 0,
            auditEntries = emptyList()
        )
        return modelUpdateManager.checkProviderCatalog(adapter)
    }
}
