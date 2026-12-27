package com.example.providers

import com.example.models.CatalogUpdateReport
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.repositories.ConnectionMode
import com.example.diagnostics.ForensicErrorStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach

/**
 * Coordinates all configured provider adapters and propagates configuration/status changes.
 * Supports Dual-Mode routing: Smart Gateway (Cloudflare Workers $0.00 proxy) with seamless
 * auto-fallback to Direct Local Mode when Error 1027 / 5xx / DNS / timeout occurs.
 */
class ProviderManager(
    private val adapters: Map<HostingProvider, AIProviderAdapter>,
    private val modelRegistry: ModelRegistry,
    private val quotaManager: QuotaManager,
    private val modelUpdateManager: ModelUpdateManager,
    val smartGatewayAdapter: SmartGatewayAdapter? = null,
    private val connectionModeProvider: () -> ConnectionMode = { ConnectionMode.DIRECT_LOCAL },
    private val autoFallbackToDirectProvider: () -> Boolean = { true },
    private val onGatewayFallbackNotice: (String) -> Unit = {}
) {
    fun isDirectGeminiFallbackAvailable(): Boolean {
        val firebase = adapters[HostingProvider.FIREBASE_AI_LOGIC]
        val directGemini = adapters[HostingProvider.GEMINI_PLATFORM_DIRECT]
        return firebase?.isConfigured() != true && directGemini?.isConfigured() == true
    }

    fun isProviderConfirmedOnGateway(provider: HostingProvider): Boolean =
        isProviderConfirmedOnGateway(provider, smartGatewayAdapter?.verifiedGatewayProviders.orEmpty())

    internal fun isProviderConfirmedOnGateway(
        provider: HostingProvider,
        verifiedMap: Map<String, Boolean>
    ): Boolean {
        if (verifiedMap.isEmpty()) return false
        return when (provider) {
            HostingProvider.FIREBASE_AI_LOGIC,
            HostingProvider.GEMINI_PLATFORM_DIRECT -> verifiedMap["gemini"] == true
            HostingProvider.NVIDIA_NIM -> verifiedMap["nvidia_nim"] == true || verifiedMap["nvidia"] == true
            HostingProvider.GROQ -> verifiedMap["groq"] == true
            HostingProvider.OPENROUTER_FREE -> verifiedMap["openrouter"] == true
            HostingProvider.CEREBRAS -> verifiedMap["cerebras"] == true
            HostingProvider.MISTRAL_DIRECT -> verifiedMap["mistral"] == true
            else -> false
        }
    }

    private val _configurationRevision = MutableStateFlow(0)
    val configurationRevision: StateFlow<Int> = _configurationRevision.asStateFlow()

    fun refreshConfigurationStates() {
        val gatewayActive = isSmartGatewayActive()
        val gatewayMap = smartGatewayAdapter?.verifiedGatewayProviders.orEmpty()
        val geminiDirectFallback = isDirectGeminiFallbackAvailable()
        val configuredProviders = linkedSetOf<HostingProvider>()
        adapters.forEach { (provider, adapter) ->
            val fallbackOk = provider == HostingProvider.FIREBASE_AI_LOGIC && geminiDirectFallback
            val gatewayOk = gatewayActive && !provider.isCommercialProvider &&
                isProviderConfirmedOnGateway(provider, gatewayMap)
            val configured = adapter.isConfigured() || fallbackOk || gatewayOk
            if (configured && !provider.isCommercialProvider) {
                configuredProviders.add(provider)
            }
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
        val activeModelCount = modelRegistry.getActiveSelectableModelCount(configuredProviders)
        ForensicErrorStore.updateRuntimeContext(activeModelCount = activeModelCount)
        _configurationRevision.value += 1
    }

    fun isSmartGatewayActive(): Boolean =
        connectionModeProvider() == ConnectionMode.SMART_GATEWAY && smartGatewayAdapter?.isConfigured() == true

    fun getAdapter(provider: HostingProvider): AIProviderAdapter? {
        val direct = adapters[provider]
        val effectiveDirect = if (provider == HostingProvider.FIREBASE_AI_LOGIC && isDirectGeminiFallbackAvailable()) {
            adapters[HostingProvider.GEMINI_PLATFORM_DIRECT] ?: direct
        } else {
            direct
        }
        val gateway = smartGatewayAdapter
        if (provider.isCommercialProvider || gateway == null || !isSmartGatewayActive()) {
            return effectiveDirect
        }
        val gatewayMap = gateway.verifiedGatewayProviders
        val confirmedOnGateway = isProviderConfirmedOnGateway(provider, gatewayMap)
        val hasLocalByok = effectiveDirect?.isConfigured() == true
        // Hybrid BYOK + Gateway routing:
        // If user has a local key and Gateway has NOT confirmed this provider, use local BYOK directly.
        if (hasLocalByok && !confirmedOnGateway) {
            return effectiveDirect
        }
        // If both local BYOK and Gateway are confirmed, pass strict_provider=true so Gateway never silently swaps providers.
        return GatewayRoutingAdapter(
            hostingProvider = provider,
            gateway = gateway,
            directAdapter = effectiveDirect,
            allowFallback = autoFallbackToDirectProvider,
            onFallback = onGatewayFallbackNotice,
            strictProviderForGateway = hasLocalByok && confirmedOnGateway
        )
    }

    fun getConfiguredProviders(): Set<HostingProvider> {
        val gatewayActive = isSmartGatewayActive()
        val gatewayMap = smartGatewayAdapter?.verifiedGatewayProviders.orEmpty()
        val geminiDirectFallback = isDirectGeminiFallbackAvailable()
        return adapters.filter { (provider, adapter) ->
            !provider.isCommercialProvider &&
                (adapter.isConfigured() ||
                    (provider == HostingProvider.FIREBASE_AI_LOGIC && geminiDirectFallback) ||
                    (gatewayActive && isProviderConfirmedOnGateway(provider, gatewayMap)))
        }.keys
    }

    fun getConfiguredCommercialProviders(): Set<HostingProvider> =
        adapters.filter { (provider, adapter) ->
            provider.isCommercialProvider && adapter.isConfigured()
        }.keys

    suspend fun testGatewayAndSyncModels(): GatewayHealthResult {
        val gateway = smartGatewayAdapter ?: return GatewayHealthResult(
            ok = false,
            message = "Smart Gateway adapter is not initialized.",
            latencyMs = 0L
        )
        val health = gateway.checkHealth()
        if (!health.ok) return health
        val syncResult = syncGatewayModels()
        return health.copy(
            syncedModelsCount = syncResult.updatedCount,
            rejectedPaidCount = syncResult.rejectedPaidCount,
            message = buildString {
                val activeCount = health.configuredProviders.count { it.value }
                append("Online (${health.latencyMs}ms) • $activeCount provider")
                if (activeCount != 1) append("s")
                append(" • ${syncResult.updatedCount} free models synced")
                if (syncResult.rejectedPaidCount > 0) {
                    append(" • ${syncResult.rejectedPaidCount} paid blocked")
                }
            }
        )
    }

    suspend fun syncGatewayModels(): ModelRegistry.GatewayModelSyncResult {
        val gateway = smartGatewayAdapter ?: return ModelRegistry.GatewayModelSyncResult(0, 0, emptySet())
        val fetched = gateway.fetchRemoteGatewayModels()
        val list = fetched.getOrNull() ?: return ModelRegistry.GatewayModelSyncResult(0, 0, emptySet())
        val hasCerebrasKey = adapters[HostingProvider.CEREBRAS]?.isConfigured() == true
        return modelRegistry.syncFromRemoteGateway(
            list,
            hasExplicitCerebrasKey = hasCerebrasKey || isSmartGatewayActive()
        )
    }

    suspend fun testProviderConnection(provider: HostingProvider): ConnectionTestResult {
        val directFallback = provider == HostingProvider.FIREBASE_AI_LOGIC && isDirectGeminiFallbackAvailable()
        val adapter = (if (directFallback) adapters[HostingProvider.GEMINI_PLATFORM_DIRECT] else adapters[provider])
            ?: return ConnectionTestResult(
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
                message = "${provider.displayName} is not configured. Add a free Gemini API key (AIza...) to connect.",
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

/**
 * Transparent delegating adapter that attempts Smart Gateway first and falls back to
 * Direct Mode on Error 1027 / 5xx / DNS / timeout when local credentials are configured.
 */
class GatewayRoutingAdapter(
    override val hostingProvider: HostingProvider,
    private val gateway: SmartGatewayAdapter,
    private val directAdapter: AIProviderAdapter?,
    private val allowFallback: () -> Boolean,
    private val onFallback: (String) -> Unit,
    private val strictProviderForGateway: Boolean = false
) : AIProviderAdapter {

    override fun isConfigured(): Boolean = gateway.isConfigured() || (directAdapter?.isConfigured() == true)

    override suspend fun testConnection(): ConnectionTestResult = gateway.testConnection()

    private fun prepareGatewayRequest(request: ProviderRequest): ProviderRequest =
        if (strictProviderForGateway && !request.strictProvider) {
            request.copy(strictProvider = true)
        } else {
            request
        }

    override fun streamChat(request: ProviderRequest): Flow<ProviderStreamEvent> = flow {
        var emittedAnyDelta = false
        val shouldFallbackOnError: (Throwable) -> Boolean = { err ->
            !emittedAnyDelta &&
                allowFallback() &&
                directAdapter?.isConfigured() == true &&
                isEligibleGatewayFallbackError(err)
        }
        val gwRequest = prepareGatewayRequest(request)
        gateway.streamChat(gwRequest)
            .onEach { event ->
                if (event is ProviderStreamEvent.TextDelta || event is ProviderStreamEvent.ThinkingDelta) {
                    emittedAnyDelta = true
                }
            }
            .catch { err ->
                if (shouldFallbackOnError(err)) {
                    val notice = SmartGatewayAdapter.GATEWAY_BUSY_FALLBACK_NOTICE
                    onFallback(notice)
                    directAdapter?.streamChat(request)
                        ?.onEach { directEvent ->
                            if (directEvent is ProviderStreamEvent.Completed) {
                                gateway.recordDirectTelemetry(
                                    providerName = hostingProvider.displayName,
                                    modelName = directEvent.result.serverReturnedModelId ?: request.model.modelName,
                                    latencyMs = directEvent.result.latencyMs,
                                    promptTokens = directEvent.result.promptTokens,
                                    completionTokens = directEvent.result.completionTokens,
                                    fallbackBanner = notice
                                )
                            }
                        }
                        ?.let { emitAll(it) }
                } else {
                    throw err
                }
            }
            .collect { emit(it) }
    }

    override suspend fun generateChat(request: ProviderRequest): ProviderCompletionResult {
        val gwRequest = prepareGatewayRequest(request)
        return try {
            gateway.generateChat(gwRequest)
        } catch (err: Throwable) {
            if (allowFallback() && directAdapter?.isConfigured() == true && isEligibleGatewayFallbackError(err)) {
                val notice = SmartGatewayAdapter.GATEWAY_BUSY_FALLBACK_NOTICE
                onFallback(notice)
                val result = directAdapter.generateChat(request)
                gateway.recordDirectTelemetry(
                    providerName = hostingProvider.displayName,
                    modelName = result.serverReturnedModelId ?: request.model.modelName,
                    latencyMs = result.latencyMs,
                    promptTokens = result.promptTokens,
                    completionTokens = result.completionTokens,
                    fallbackBanner = notice
                )
                result
            } else {
                throw err
            }
        }
    }

    override suspend fun fetchModelCatalog(): Result<List<RemoteModelDescriptor>> =
        gateway.fetchModelCatalog().recoverCatching {
            directAdapter?.fetchModelCatalog()?.getOrThrow() ?: throw it
        }

    companion object {
        private val FALLBACK_HTTP_CODES = setOf(401, 403, 404, 408, 410, 424, 429)

        fun isEligibleGatewayFallbackError(err: Throwable): Boolean {
            if (err is ProviderException) {
                val code = err.httpCode ?: 0
                return err.isGatewayFallbackEligible ||
                    err.isTransient ||
                    code in FALLBACK_HTTP_CODES ||
                    code >= 500 ||
                    err.message.contains("1027")
            }
            return err is java.io.IOException || err is java.net.SocketTimeoutException
        }
    }
}

