package com.example.ui.state

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.audit.APIRequestInspector
import com.example.audit.GeminiQaRunState
import com.example.audit.GeminiTestRunner
import com.example.audit.ModelPowerAuditEngine
import com.example.audit.ModelPowerAuditReport
import com.example.audit.ModelVerificationEntry
import com.example.audit.ModelVerificationRunner
import com.example.audit.ModelVerificationSummary
import com.example.database.GeminiTestReportEntity
import com.example.benchmark.ModelBenchmarkEngine
import com.example.benchmark.ModelBenchmarkSummary
import com.example.benchmark.ModelPerformanceEvaluator
import com.example.data.models.RequestAuditRecord
import com.example.data.models.TargetFramework
import com.example.database.DeferredTaskEntity
import com.example.database.UsageDao
import com.example.fusion.CarbonFusionResearchRegistry
import com.example.fusion.CostGovernanceManager
import com.example.fusion.CostGovernanceSnapshot
import com.example.fusion.FormulaFusionRegistry
import com.example.fusion.ModelAccessVerificationMatrix
import com.example.fusion.ResearchProvenanceRecord
import com.example.fusion.ToolAuditRecord
import com.example.fusion.ToolExecutionEngine
import com.example.fusion.VerifiedCapabilityEntry
import com.example.models.CatalogUpdateReport
import com.example.models.HostingProvider
import com.example.models.ProviderHealthSnapshot
import com.example.models.ProviderUsageStats
import com.example.models.RankedModelItem
import com.example.models.RegisteredModel
import com.example.orchestration.FreeTierGuard
import com.example.orchestration.ModelRegistry
import com.example.orchestration.QuotaManager
import com.example.providers.ConnectionTestResult
import com.example.providers.ModelProbeResult
import com.example.providers.ProviderManager
import com.example.quota.QuotaCooldownInfo
import com.example.quota.QuotaRecoveryManager
import com.example.network.LiveNetConnectionTestResult
import com.example.network.LiveNetEngine
import com.example.network.NetworkMonitor
import com.example.network.NetworkStatus
import com.example.repositories.AppPreferences
import com.example.repositories.AppPreferencesRepository
import com.example.repositories.AppThemeMode
import com.example.repositories.CloudSyncStatus
import com.example.repositories.ConnectionMode
import com.example.repositories.ConversationRepository
import com.example.repositories.FirestoreSyncRepository
import com.example.repositories.NetMode
import com.example.providers.GatewayActivationStatus
import com.example.providers.GatewayHealthResult
import com.example.providers.GatewayVerificationResult
import com.example.repositories.WorkspaceBackupManager
import com.example.security.FirebaseReadiness
import com.example.security.GoogleAuthManager
import com.example.security.GoogleSignInOutcome
import com.example.security.OwnerAuthManager
import com.example.security.SecureCredentialStore
import com.example.workspace.ProjectWorkspaceManager
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class ProviderUiItem(
    val provider: HostingProvider,
    val isConfigured: Boolean,
    val maskedKeyPreview: String?,
    val isTesting: Boolean = false,
    val lastTestResult: ConnectionTestResult? = null,
    val isByokActive: Boolean = false,
    val isGatewayVerified: Boolean = false,
    val connectionStatusLabel: String = "Unverified / Not Configured"
)

data class FormulaSubModelStatusUi(
    val internalModelId: String,
    val label: String,
    val providerShortLabel: String,
    val isConfiguredAndHealthy: Boolean
)

data class FormulaFusionReportUiItem(
    val formulaId: String,
    val rank: Int,
    val displayName: String,
    val badgeLabel: String,
    val roleSummary: String,
    val subModels: List<FormulaSubModelStatusUi>,
    val failoverChainLabels: List<String>
)

data class FreeModelDirectoryUiItem(
    val internalId: String,
    val modelName: String,
    val officialModelId: String,
    val providerDisplayName: String,
    val providerShortBadge: String,
    val contextLabel: String,
    val primaryStrength: String,
    val statusLabel: String,
    val isActive: Boolean
)

data class SuperMixedProviderGroupUi(
    val provider: HostingProvider,
    val providerLabel: String,
    val providerShortBadge: String,
    val isConfigured: Boolean,
    val activeModelNames: List<String>
)

data class SettingsUiState(
    val providers: List<ProviderUiItem> = emptyList(),
    val officialFrontierProviders: List<ProviderUiItem> = emptyList(),
    val paidGeminiConfigured: Boolean = false,
    val paidGeminiMaskedPreview: String? = null,
    val registryModels: List<RegisteredModel> = emptyList(),
    val topRankedModels: List<RankedModelItem> = emptyList(),
    val catalogReports: Map<String, CatalogUpdateReport> = emptyMap(),
    val isCheckingCatalogs: Boolean = false,
    val isRunningAudit: Boolean = false,
    val isRunningBenchmarks: Boolean = false,
    val isTestingActiveApis: Boolean = false,
    val activeApiTestSummary: String? = null,
    val isOwnerPasscodeConfigured: Boolean = false,
    val isOwnerUnlocked: Boolean = false,
    val ownerStatusMessage: String? = null,
    val feedbackBanner: String? = null,
    val honestReportMarkdown: String? = null,
    val hasActiveWorkspaceFiles: Boolean = false,
    val paidGeminiTestResult: ConnectionTestResult? = null,
    val isTestingPaidGemini: Boolean = false,
    val costGovernanceSnapshot: CostGovernanceSnapshot = CostGovernanceSnapshot(),
    val frontierAccessMatrices: List<ModelAccessVerificationMatrix> = emptyList(),
    val fusionReportProfiles: List<FormulaFusionReportUiItem> = emptyList(),
    val freeModelDirectory: List<FreeModelDirectoryUiItem> = emptyList(),
    val primarySources: List<ResearchProvenanceRecord> = CarbonFusionResearchRegistry.primarySources,
    val capabilityEntries: List<VerifiedCapabilityEntry> = CarbonFusionResearchRegistry.documentedCapabilities,
    val toolAuditRecords: List<ToolAuditRecord> = emptyList(),
    val probingModelIds: Set<String> = emptySet(),
    val activeFusedProviderGroups: List<SuperMixedProviderGroupUi> = emptyList(),
    val activeFusedModelsCount: Int = 0,
    val isRefreshingFusedModels: Boolean = false,
    val qaState: GeminiQaRunState = GeminiQaRunState(),
    val savedQaReports: List<GeminiTestReportEntity> = emptyList(),
    val isVerifyingAllModels: Boolean = false,
    val verificationProgressText: String? = null,
    val modelVerificationSummary: ModelVerificationSummary = ModelVerificationSummary(),
    val isGitHubTokenSaved: Boolean = false,
    val apkBuildState: com.example.workspace.ApkBuildState = com.example.workspace.ApkBuildState(),
    val networkStatus: NetworkStatus = NetworkStatus.ONLINE_WIFI,
    val isTestingLiveNet: Boolean = false,
    val liveNetTestResult: LiveNetConnectionTestResult? = null,
    val liveNetCacheCount: Int = 0,
    val isLinkingGoogle: Boolean = false,
    val isBackingUp: Boolean = false,
    val backupStatusMessage: String? = null,
    val isGatewayTokenSaved: Boolean = false,
    val gatewayTokenMaskedPreview: String? = null,
    val isTestingGateway: Boolean = false,
    val gatewayHealthResult: GatewayHealthResult? = null,
    val gatewayVerification: GatewayVerificationResult? = null,
    val gatewayActivationStatus: GatewayActivationStatus = GatewayActivationStatus(),
    val carbonVideoProviders: com.example.multimodal.video.CarbonProvidersSnapshot? = null,
    val isLoadingCarbonVideoProviders: Boolean = false,
    val carbonImageProviders: com.example.multimodal.image.CarbonImageProvidersSnapshot? = null,
    val isLoadingCarbonImageProviders: Boolean = false,
    val ownerModels: List<com.example.fusion.OwnerModelDefinition> = emptyList(),
    val ownerVaultStatusMessage: String? = null
)

class SettingsViewModel(
    private val credentialStore: SecureCredentialStore,
    private val ownerAuthManager: OwnerAuthManager,
    private val providerManager: ProviderManager,
    private val modelRegistry: ModelRegistry,
    private val quotaManager: QuotaManager,
    private val preferencesRepository: AppPreferencesRepository,
    private val conversationRepository: ConversationRepository,
    private val usageDao: UsageDao,
    private val powerAuditEngine: ModelPowerAuditEngine? = null,
    private val benchmarkEngine: ModelBenchmarkEngine? = null,
    private val performanceEvaluator: ModelPerformanceEvaluator? = null,
    private val requestInspector: APIRequestInspector? = null,
    private val quotaRecoveryManager: QuotaRecoveryManager? = null,
    private val firestoreSyncRepository: FirestoreSyncRepository? = null,
    private val googleAuthManager: GoogleAuthManager? = null,
    private val workspaceManager: ProjectWorkspaceManager? = null,
    private val costGovernanceManager: CostGovernanceManager? = null,
    private val toolExecutionEngine: ToolExecutionEngine? = null,
    private val geminiTestRunner: GeminiTestRunner? = null,
    private val modelVerificationRunner: ModelVerificationRunner? = null,
    private val gitHubApkBuilderService: com.example.workspace.GitHubApkBuilderService = com.example.workspace.GitHubApkBuilderService(),
    private val networkMonitor: NetworkMonitor? = null,
    private val liveNetEngine: LiveNetEngine? = null,
    private val workspaceBackupManager: WorkspaceBackupManager? = null,
    private val preferencesSyncUpdater: ((AppPreferences) -> AppPreferences) -> Unit = {},
    private val carbonVideoRepository: com.example.multimodal.video.CarbonVideoRepository? = null,
    private val carbonImageRepository: com.example.multimodal.image.CarbonImageRepository? = null,
    private val onGoogleSignInActivated: (suspend () -> GatewayVerificationResult?)? = null,
    private val activeModelHealthManager: com.example.orchestration.ActiveModelHealthManager? = null,
    private val modelCooldownRegistry: com.example.quota.ModelCooldownRegistry? = null,
    private val ownerModelVaultStore: com.example.fusion.OwnerModelVaultStore? = null
) : ViewModel() {

    private val probeResultsByModel = mutableMapOf<String, ModelProbeResult>()
    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    val preferences: StateFlow<AppPreferences> = preferencesRepository.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), AppPreferences())

    val healthSnapshots: StateFlow<Map<HostingProvider, ProviderHealthSnapshot>> =
        quotaManager.healthSnapshots

    val usageStats: StateFlow<List<ProviderUsageStats>> =
        quotaManager.usageStats

    val powerAuditReports: StateFlow<List<ModelPowerAuditReport>> =
        powerAuditEngine?.reports ?: MutableStateFlow(emptyList())

    val benchmarkSummaries: StateFlow<List<ModelBenchmarkSummary>> =
        benchmarkEngine?.summaries ?: MutableStateFlow(emptyList())

    val requestAuditRecords: StateFlow<List<RequestAuditRecord>> =
        requestInspector?.records ?: MutableStateFlow(emptyList())

    val quotaCooldowns: StateFlow<Map<HostingProvider, QuotaCooldownInfo>> =
        quotaRecoveryManager?.cooldowns ?: MutableStateFlow(emptyMap())

    val deferredTasks: StateFlow<List<DeferredTaskEntity>> =
        quotaRecoveryManager?.deferredTasks ?: MutableStateFlow(emptyList())

    val cloudSyncStatus: StateFlow<CloudSyncStatus> =
        firestoreSyncRepository?.syncStatus ?: MutableStateFlow(CloudSyncStatus.Idle)

    val userInfo: StateFlow<Pair<String?, String?>> =
        preferencesRepository.userInfoFlow
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), Pair(null, null))

    init {
        refreshAll()
        workspaceManager?.let { wm ->
            viewModelScope.launch {
                wm.state.collect { ws ->
                    _uiState.update {
                        it.copy(
                            hasActiveWorkspaceFiles = ws.files.isNotEmpty() || !ws.previewHtml.isNullOrBlank()
                        )
                    }
                }
            }
        }
        costGovernanceManager?.let { cgm ->
            viewModelScope.launch {
                cgm.snapshot.collect { snap ->
                    _uiState.update { it.copy(costGovernanceSnapshot = snap) }
                    refreshFrontierAccessMatrices(snap)
                }
            }
        }
        geminiTestRunner?.let { runner ->
            viewModelScope.launch {
                runner.runState.collect { state ->
                    _uiState.update { it.copy(qaState = state) }
                }
            }
            viewModelScope.launch {
                runner.observeAllReports().collect { reports ->
                    _uiState.update { it.copy(savedQaReports = reports) }
                }
            }
        }
        modelVerificationRunner?.let { verifier ->
            viewModelScope.launch {
                verifier.summary.collect { sum ->
                    _uiState.update { it.copy(modelVerificationSummary = sum) }
                }
            }
        }
        viewModelScope.launch {
            val gwTok = credentialStore.getGatewayClientToken()
            _uiState.update {
                it.copy(
                    isGitHubTokenSaved = !credentialStore.getGitHubToken().isNullOrBlank(),
                    liveNetCacheCount = liveNetEngine?.cacheSize() ?: 0,
                    isGatewayTokenSaved = !gwTok.isNullOrBlank(),
                    gatewayTokenMaskedPreview = gwTok?.let { tok -> maskSecret(tok) }
                )
            }
            gitHubApkBuilderService.state.collect { st ->
                _uiState.update { it.copy(apkBuildState = st) }
            }
        }
        networkMonitor?.let { nm ->
            viewModelScope.launch {
                nm.status.collect { st ->
                    _uiState.update { it.copy(networkStatus = st) }
                }
            }
        }
        providerManager.smartGatewayAdapter?.let { gw ->
            viewModelScope.launch {
                gw.verificationFlow.collect { vRes ->
                    _uiState.update { it.copy(gatewayVerification = vRes) }
                    if (vRes?.ok == true) {
                        refreshAll()
                    }
                }
            }
            viewModelScope.launch {
                gw.activationStatusFlow.collect { status ->
                    _uiState.update { it.copy(gatewayActivationStatus = status) }
                }
            }
        }
        carbonVideoRepository?.let { repo ->
            viewModelScope.launch {
                repo.providersFlow.collect { snap ->
                    _uiState.update { it.copy(carbonVideoProviders = snap) }
                }
            }
        }
        carbonImageRepository?.let { repo ->
            viewModelScope.launch {
                repo.providersFlow.collect { snap ->
                    _uiState.update { it.copy(carbonImageProviders = snap) }
                }
            }
        }
        ownerModelVaultStore?.let { vault ->
            _uiState.update { it.copy(ownerModels = vault.getAllModels()) }
            viewModelScope.launch {
                vault.modelsFlow.collect { models ->
                    _uiState.update { it.copy(ownerModels = models) }
                }
            }
        }
    }

    fun refreshAll() {
        providerManager.refreshConfigurationStates()
        val configured = providerManager.getConfiguredProviders()
        quotaRecoveryManager?.recomputeUnifiedAvailability(configured)
        val gatewayActive = providerManager.isSmartGatewayActive()
        val providerItems = listOf(
            HostingProvider.FIREBASE_AI_LOGIC,
            HostingProvider.GROQ,
            HostingProvider.OPENROUTER_FREE,
            HostingProvider.NVIDIA_NIM,
            HostingProvider.MISTRAL_DIRECT,
            HostingProvider.CEREBRAS
        ).map { provider ->
            val rawKey = if (
                provider.requiresUserApiKey ||
                provider == HostingProvider.FIREBASE_AI_LOGIC ||
                provider == HostingProvider.GEMINI_PLATFORM_DIRECT
            ) {
                credentialStore.getApiKey(provider)
            } else {
                null
            }
            val hasLocalKey = !rawKey.isNullOrBlank() ||
                (provider == HostingProvider.FIREBASE_AI_LOGIC && providerManager.isDirectGeminiFallbackAvailable())
            val isGwVerified = gatewayActive && providerManager.isProviderConfirmedOnGateway(provider)
            val isConf = hasLocalKey || isGwVerified || (provider in configured)
            val statusLabel = when {
                hasLocalKey -> "BYOK Active"
                isGwVerified -> "Gateway Verified"
                else -> "Unverified / Not Configured"
            }
            val existing = _uiState.value.providers.find { it.provider == provider }
            ProviderUiItem(
                provider = provider,
                isConfigured = isConf,
                maskedKeyPreview = rawKey?.let { maskSecret(it) },
                isTesting = existing?.isTesting ?: false,
                lastTestResult = existing?.lastTestResult,
                isByokActive = hasLocalKey,
                isGatewayVerified = isGwVerified,
                connectionStatusLabel = statusLabel
            )
        }
        val ranked = performanceEvaluator?.getTopRankedIndividualModels(
            configuredProviders = configured,
            healthMap = quotaManager.healthSnapshots.value,
            limit = 50
        ) ?: modelRegistry.getAllModels()
            .filter { it.isStrictlyZeroCost && it.isPromotedStable && !it.isRetired }
            .sortedWith(
                compareByDescending<com.example.models.ModelMetadata> {
                    it.hostingProvider in configured &&
                        it.availabilityStatus == com.example.models.ModelAvailabilityStatus.FREE_API_AVAILABLE
                }.thenByDescending { it.capabilityProfile.weightedRankingScore }
            )
            .mapIndexed { idx, model ->
                com.example.models.RankedModelItem(
                    rank = idx + 1,
                    model = model,
                    weightedScore = model.capabilityProfile.weightedRankingScore,
                    availability = model.availabilityStatus.toModelAvailability(),
                    isSelectable = model.hostingProvider in configured &&
                        model.availabilityStatus == com.example.models.ModelAvailabilityStatus.FREE_API_AVAILABLE,
                    verifiedCapabilityCount = 0
                )
            }
        val frontierItems = listOf(
            HostingProvider.OPENAI_DIRECT,
            HostingProvider.ANTHROPIC_DIRECT
        ).map { provider ->
            val rawKey = credentialStore.getApiKey(provider)
            val existing = _uiState.value.officialFrontierProviders.find { it.provider == provider }
            val hasKey = !rawKey.isNullOrBlank()
            ProviderUiItem(
                provider = provider,
                isConfigured = hasKey,
                maskedKeyPreview = rawKey?.let { maskSecret(it) },
                isTesting = existing?.isTesting ?: false,
                lastTestResult = existing?.lastTestResult,
                isByokActive = hasKey,
                isGatewayVerified = false,
                connectionStatusLabel = if (hasKey) "BYOK Active" else "Unverified / Not Configured"
            )
        }
        val paidGeminiRaw = credentialStore.getPaidGeminiKey()
        val ws = workspaceManager?.state?.value
        val hasWsFiles = ws != null && (ws.files.isNotEmpty() || !ws.previewHtml.isNullOrBlank())
        val govSnap = costGovernanceManager?.snapshot?.value ?: _uiState.value.costGovernanceSnapshot
        val allModels = modelRegistry.getAllModels()
        val healthyCandidates = allModels.filter { m ->
            m.isStrictlyZeroCost &&
                m.isPromotedStable &&
                !m.isRetired &&
                m.hostingProvider in configured &&
                m.availabilityStatus == com.example.models.ModelAvailabilityStatus.FREE_API_AVAILABLE
        }
        val fusionProfiles = FormulaFusionRegistry.profiles.map { profile ->
            val resolved = FormulaFusionRegistry.resolveForLivePool(
                engineId = profile.formulaId,
                allRegistryModels = allModels,
                healthyCandidates = healthyCandidates
            )
            FormulaFusionReportUiItem(
                formulaId = profile.formulaId,
                rank = profile.rank,
                displayName = profile.displayName,
                badgeLabel = profile.badgeLabel,
                roleSummary = profile.roleSummary,
                subModels = resolved.allSubModelSlots.map { slot ->
                    FormulaSubModelStatusUi(
                        internalModelId = slot.internalModelId,
                        label = slot.label,
                        providerShortLabel = providerShortBadge(slot.hostingProvider),
                        isConfiguredAndHealthy = slot.isAvailableInLivePool
                    )
                },
                failoverChainLabels = profile.failoverModelIds.mapNotNull { fid ->
                    allModels.find { it.internalId == fid }?.let { fm ->
                        val activeSuffix = if (fm in healthyCandidates) "" else " [standby]"
                        "${fm.modelName} (${providerShortBadge(fm.hostingProvider)})$activeSuffix"
                    }
                }
            )
        }
        val providerPriority = listOf(
            HostingProvider.FIREBASE_AI_LOGIC,
            HostingProvider.NVIDIA_NIM,
            HostingProvider.OPENROUTER_FREE,
            HostingProvider.GROQ,
            HostingProvider.MISTRAL_DIRECT,
            HostingProvider.CEREBRAS
        )
        val directoryItems = allModels
            .filter { it.isStrictlyZeroCost && !it.isRetired }
            .sortedWith(
                compareBy<com.example.models.ModelMetadata> { p ->
                    val idx = providerPriority.indexOf(p.hostingProvider)
                    if (idx >= 0) idx else 99
                }.thenByDescending { it.capabilityProfile.weightedRankingScore }
            )
            .map { m ->
                val isConf = m.hostingProvider in configured
                val isAvail = isConf && m.availabilityStatus == com.example.models.ModelAvailabilityStatus.FREE_API_AVAILABLE
                FreeModelDirectoryUiItem(
                    internalId = m.internalId,
                    modelName = m.modelName,
                    officialModelId = m.officialModelId,
                    providerDisplayName = m.hostingProvider.displayName,
                    providerShortBadge = providerShortBadge(m.hostingProvider),
                    contextLabel = if (m.contextWindow >= 1_000_000) "1M ctx" else "${m.contextWindow / 1000}K ctx",
                    primaryStrength = FormulaFusionRegistry.formatPrimaryStrength(m),
                    statusLabel = when {
                        isAvail -> "Active"
                        !isConf -> "Not Configured"
                        else -> m.availabilityStatus.label
                    },
                    isActive = isAvail
                )
            }
        val nowMs = System.currentTimeMillis()
        val healthMap = quotaManager.healthSnapshots.value
        val orderedFreeProviders = listOf(
            HostingProvider.FIREBASE_AI_LOGIC,
            HostingProvider.GROQ,
            HostingProvider.OPENROUTER_FREE,
            HostingProvider.NVIDIA_NIM,
            HostingProvider.MISTRAL_DIRECT,
            HostingProvider.CEREBRAS
        )
        val fusedGroups = orderedFreeProviders.map { provider ->
            val isConf = provider in configured
            val providerHealth = healthMap[provider]
            val providerCooling = providerHealth != null && providerHealth.cooldownUntilEpochMs > nowMs
            val activeModelsForProvider = if (!isConf || providerCooling) {
                emptyList()
            } else {
                allModels
                    .filter { m ->
                        m.hostingProvider == provider &&
                            m.isStrictlyZeroCost &&
                            m.isPromotedStable &&
                            !m.isRetired &&
                            m.availabilityStatus == com.example.models.ModelAvailabilityStatus.FREE_API_AVAILABLE
                    }
                    .sortedByDescending { it.capabilityProfile.weightedRankingScore }
                    .map { it.modelName }
            }
            SuperMixedProviderGroupUi(
                provider = provider,
                providerLabel = when (provider) {
                    HostingProvider.FIREBASE_AI_LOGIC -> "Gemini"
                    HostingProvider.GROQ -> "Groq"
                    HostingProvider.OPENROUTER_FREE -> "OpenRouter"
                    HostingProvider.NVIDIA_NIM -> "NVIDIA"
                    HostingProvider.MISTRAL_DIRECT -> "Mistral"
                    HostingProvider.CEREBRAS -> "Cerebras"
                    else -> provider.displayName
                },
                providerShortBadge = providerShortBadge(provider),
                isConfigured = isConf,
                activeModelNames = activeModelsForProvider
            )
        }
        val activeFusedTotal = fusedGroups.sumOf { it.activeModelNames.size }
        val gwAdapter = providerManager.smartGatewayAdapter
        gwAdapter?.refreshActivationStatusSnapshot()
        val activationSnapshot = gwAdapter?.activationStatusFlow?.value
        _uiState.update {
            it.copy(
                providers = providerItems,
                officialFrontierProviders = frontierItems,
                paidGeminiConfigured = !paidGeminiRaw.isNullOrBlank(),
                paidGeminiMaskedPreview = paidGeminiRaw?.let { k -> maskSecret(k) },
                registryModels = allModels,
                topRankedModels = ranked,
                fusionReportProfiles = fusionProfiles,
                freeModelDirectory = directoryItems,
                activeFusedProviderGroups = fusedGroups,
                activeFusedModelsCount = activeFusedTotal,
                isOwnerPasscodeConfigured = ownerAuthManager.isPasscodeConfigured(),
                hasActiveWorkspaceFiles = hasWsFiles,
                costGovernanceSnapshot = govSnap,
                toolAuditRecords = toolExecutionEngine?.getAuditLog().orEmpty(),
                gatewayActivationStatus = activationSnapshot ?: it.gatewayActivationStatus
            )
        }
        refreshFrontierAccessMatrices(govSnap)
    }

    fun refreshActiveFusedModels() {
        _uiState.update { it.copy(isRefreshingFusedModels = true) }
        refreshAll()
        val count = _uiState.value.activeFusedModelsCount
        _uiState.update {
            it.copy(
                isRefreshingFusedModels = false,
                feedbackBanner = "Refreshed SUPER MIXED active pool: $count active \$0.00 free model(s) ready."
            )
        }
    }

    private fun refreshFrontierAccessMatrices(govSnap: CostGovernanceSnapshot) {
        val paidAllowed = govSnap.policy.paidApiExecutionEnabled &&
            govSnap.policy.ownerApprovedPaidSession &&
            govSnap.policy.globalSpendLimitUsd > 0.0 &&
            govSnap.policy.sessionSpendLimitUsd > 0.0 &&
            !govSnap.isBudgetLockedOut

        val hasOpenAiKey = !credentialStore.getApiKey(HostingProvider.OPENAI_DIRECT).isNullOrBlank() ||
            providerManager.getAdapter(HostingProvider.OPENAI_DIRECT)?.isConfigured() == true
        val hasGeminiKey = !credentialStore.getPaidGeminiKey().isNullOrBlank() ||
            providerManager.getAdapter(HostingProvider.GEMINI_PLATFORM_DIRECT)?.isConfigured() == true
        val hasAnthropicKey = !credentialStore.getApiKey(HostingProvider.ANTHROPIC_DIRECT).isNullOrBlank() ||
            providerManager.getAdapter(HostingProvider.ANTHROPIC_DIRECT)?.isConfigured() == true

        val geminiCarbonProbe = probeResultsByModel[CarbonFusionResearchRegistry.GEMINI_4_CARBON_MODEL_ID]
        val astraProbe = probeResultsByModel[CarbonFusionResearchRegistry.GPT_6_3_ASTRA_MODEL_ID]
        val neonProbe = probeResultsByModel[CarbonFusionResearchRegistry.GEMINI_4_NEON_MODEL_ID]
        val opusProbe = probeResultsByModel[CarbonFusionResearchRegistry.CLAUDE_OPUS_5_5_MODEL_ID]

        val matrices = listOf(
            CarbonFusionResearchRegistry.evaluateFrontierAccess(
                modelId = CarbonFusionResearchRegistry.GEMINI_4_CARBON_MODEL_ID,
                displayName = "Google Gemini 4 Carbon",
                provider = HostingProvider.GEMINI_PLATFORM_DIRECT,
                hasKey = hasGeminiKey,
                probeSucceeded = geminiCarbonProbe?.success,
                probeHttpCode = geminiCarbonProbe?.httpCode,
                lastInferenceOk = geminiCarbonProbe?.success == true,
                paidExecutionAllowed = paidAllowed,
                detailOverride = geminiCarbonProbe?.message
            ),
            CarbonFusionResearchRegistry.evaluateFrontierAccess(
                modelId = CarbonFusionResearchRegistry.GPT_6_3_ASTRA_MODEL_ID,
                displayName = "OpenAI GPT-6.3 Astra",
                provider = HostingProvider.OPENAI_DIRECT,
                hasKey = hasOpenAiKey,
                probeSucceeded = astraProbe?.success,
                probeHttpCode = astraProbe?.httpCode,
                lastInferenceOk = astraProbe?.success == true,
                paidExecutionAllowed = paidAllowed,
                detailOverride = astraProbe?.message
            ),
            CarbonFusionResearchRegistry.evaluateFrontierAccess(
                modelId = CarbonFusionResearchRegistry.GEMINI_4_NEON_MODEL_ID,
                displayName = "Google Gemini 4 Neon",
                provider = HostingProvider.GEMINI_PLATFORM_DIRECT,
                hasKey = hasGeminiKey,
                probeSucceeded = neonProbe?.success,
                probeHttpCode = neonProbe?.httpCode,
                lastInferenceOk = neonProbe?.success == true,
                paidExecutionAllowed = paidAllowed,
                detailOverride = neonProbe?.message
            ),
            CarbonFusionResearchRegistry.evaluateFrontierAccess(
                modelId = CarbonFusionResearchRegistry.CLAUDE_OPUS_5_5_MODEL_ID,
                displayName = "Anthropic Claude Opus 5.5",
                provider = HostingProvider.ANTHROPIC_DIRECT,
                hasKey = hasAnthropicKey,
                probeSucceeded = opusProbe?.success,
                probeHttpCode = opusProbe?.httpCode,
                lastInferenceOk = opusProbe?.success == true,
                paidExecutionAllowed = paidAllowed,
                detailOverride = opusProbe?.message
            )
        )
        _uiState.update { it.copy(frontierAccessMatrices = matrices) }
    }

    fun runPowerAudit(runLiveMiniTests: Boolean) {
        val engine = powerAuditEngine ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isRunningAudit = true) }
            val reports = engine.runAudit(runLiveMiniTests = runLiveMiniTests)
            refreshAll()
            _uiState.update {
                it.copy(
                    isRunningAudit = false,
                    feedbackBanner = "Power Audit complete across ${reports.size} free-tier models (Live probe=$runLiveMiniTests)."
                )
            }
        }
    }

    fun runBenchmarkSuite(runLiveCalls: Boolean) {
        val engine = benchmarkEngine ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isRunningBenchmarks = true) }
            val results = engine.runBenchmarkSuite(runLiveCalls = runLiveCalls)
            val liveCount = results.count { it.isLiveTested }
            refreshAll()
            _uiState.update {
                it.copy(
                    isRunningBenchmarks = false,
                    feedbackBanner = "Benchmark run complete: $liveCount model(s) tested live."
                )
            }
        }
    }

    fun triggerQuotaRecoveryProbe(provider: HostingProvider) {
        viewModelScope.launch {
            val result = providerManager.testProviderConnection(provider)
            if (result.success) {
                quotaRecoveryManager?.markProviderRecovered(
                    provider = provider,
                    configuredProviders = providerManager.getConfiguredProviders()
                )
            }
            refreshAll()
            _uiState.update {
                it.copy(
                    feedbackBanner = if (result.success) {
                        "${provider.displayName} recovered and restored."
                    } else {
                        "Recovery probe for ${provider.displayName}: ${result.message}"
                    }
                )
            }
        }
    }

    fun clearFinishedDeferredTasks() {
        viewModelScope.launch {
            quotaRecoveryManager?.clearFinishedDeferredTasks()
            _uiState.update { it.copy(feedbackBanner = "Cleared finished deferred tasks.") }
        }
    }

    fun clearRequestInspector() {
        requestInspector?.clear()
    }

    fun buildHonestSystemReport() {
        val state = _uiState.value
        val audits = powerAuditReports.value
        val benchmarks = benchmarkSummaries.value
        val traces = requestAuditRecords.value
        val cooldownMap = quotaCooldowns.value

        val report = buildString {
            appendLine("# SUPER MIXED MULTI MODEL — LIVE DIAGNOSTIC REPORT")
            appendLine("Cost Guard: MAX_ALLOWED_API_COST = \$${FreeTierGuard.MAX_ALLOWED_API_COST}0 (Commercial fallback strictly disabled)")
            appendLine("Configured Providers: ${state.providers.count { it.isConfigured }} / ${state.providers.size}")
            appendLine()
            appendLine("## Ranked Individual Models (Strongest to Lightest)")
            if (state.topRankedModels.isEmpty()) {
                appendLine("- No ranking snapshot computed yet.")
            } else {
                state.topRankedModels.forEach { item ->
                    val benchStr = item.liveBenchmarkAccuracyPct?.let { "Measured=${it}%" } ?: "Benchmark=Unknown (not run yet)"
                    appendLine("${item.rank}. ${item.model.modelName} (${item.model.originCompany.displayName} / ${item.model.hostingProvider.displayName}) — Score: ${"%.1f".format(item.weightedScore)} — $benchStr — Status: ${item.availability.label} — Verified Caps: ${item.verifiedCapabilityCount}")
                }
            }
            appendLine()
            appendLine("## Power Audit (${audits.size} models)")
            audits.forEach { a ->
                appendLine("- ${a.modelName} [${a.officialModelId}]: ${a.availability.label} | Level2=${a.level2ReasoningConfigNote} | Level3=${a.level3ExecutionNote}")
            }
            appendLine()
            val testedCount = benchmarks.count { it.isLiveTested }
            appendLine("## Benchmarks ($testedCount live tested)")
            if (testedCount == 0) {
                appendLine("- Benchmarks: Unknown (not run yet)")
            } else {
                benchmarks.filter { it.isLiveTested }.forEach { b ->
                    appendLine("- ${b.modelName}: Accuracy=${b.measuredAccuracyPct}% | AvgLatency=${b.averageLatencyMs}ms")
                }
            }
            appendLine()
            appendLine("## Quota Recovery & Cooldowns (${cooldownMap.size} active)")
            if (cooldownMap.isEmpty()) {
                appendLine("- No providers currently in rate-limit cooldown.")
            } else {
                cooldownMap.values.forEach { c ->
                    appendLine("- ${c.provider.displayName}: ${c.exhaustionType.label} (Recoverable=${c.isRecoverable}, Attempt=${c.retryAttempt})")
                }
            }
            appendLine()
            appendLine("## Request Inspector (${traces.size} recent live executions)")
            traces.take(10).forEach { r ->
                appendLine("- [${r.thinkingMode.displayName}] ${r.backendModelId} (${r.hostingProvider}) | Config=${r.appliedReasoningConfig} | OK=${r.success} | ${r.latencyMs}ms")
            }
            appendLine()
            appendLine("## Carbon Fusion Cost Governance & Frontier Access")
            val gov = state.costGovernanceSnapshot
            appendLine("- Paid Execution Opt-In: ${gov.policy.paidApiExecutionEnabled} | Owner Approved: ${gov.policy.ownerApprovedPaidSession}")
            appendLine("- Session Spent: $${"%.4f".format(gov.sessionSpentUsd)} / $${"%.2f".format(gov.policy.sessionSpendLimitUsd)} | Global Spent: $${"%.4f".format(gov.globalSpentUsd)} / $${"%.2f".format(gov.policy.globalSpendLimitUsd)}")
            state.frontierAccessMatrices.forEach { m ->
                appendLine("- ${m.displayName} [${m.modelId}]: ${m.operationalStatus.label} (${m.statusDetail})")
            }
        }
        _uiState.update { it.copy(honestReportMarkdown = report) }
    }

    fun dismissHonestReport() {
        _uiState.update { it.copy(honestReportMarkdown = null) }
    }

    private fun resetProviderHealthAndCooldowns(provider: HostingProvider) {
        val affectedProviders = if (
            provider == HostingProvider.GEMINI_PLATFORM_DIRECT ||
            provider == HostingProvider.FIREBASE_AI_LOGIC
        ) {
            listOf(HostingProvider.FIREBASE_AI_LOGIC, HostingProvider.GEMINI_PLATFORM_DIRECT)
        } else {
            listOf(provider)
        }
        affectedProviders.forEach { target ->
            activeModelHealthManager?.resetProviderHealth(target)
            val modelIds = modelRegistry.getModelsByProvider(target).map { it.internalId }
            modelCooldownRegistry?.clearModels(modelIds)
            if (!target.isCommercialProvider) {
                quotaRecoveryManager?.let { qrm ->
                    viewModelScope.launch {
                        qrm.markProviderRecovered(target, providerManager.getConfiguredProviders())
                    }
                }
            }
        }
    }

    fun saveProviderKey(provider: HostingProvider, rawKey: String) {
        credentialStore.saveApiKey(provider, rawKey)
        resetProviderHealthAndCooldowns(provider)
        refreshAll()
        _uiState.update {
            it.copy(feedbackBanner = "Saved ${provider.displayName} key to Android Keystore.")
        }
    }

    fun clearProviderKey(provider: HostingProvider) {
        credentialStore.clearApiKey(provider)
        _uiState.update { state ->
            state.copy(
                providers = state.providers.map {
                    if (it.provider == provider) it.copy(lastTestResult = null) else it
                },
                officialFrontierProviders = state.officialFrontierProviders.map {
                    if (it.provider == provider) it.copy(lastTestResult = null) else it
                },
                feedbackBanner = "Cleared ${provider.displayName} key."
            )
        }
        refreshAll()
    }

    fun savePaidGeminiKey(rawKey: String) {
        credentialStore.savePaidGeminiKey(rawKey)
        resetProviderHealthAndCooldowns(HostingProvider.GEMINI_PLATFORM_DIRECT)
        refreshAll()
        _uiState.update {
            it.copy(feedbackBanner = "Saved official Google AI Studio billing key to Android Keystore.")
        }
    }

    fun clearPaidGeminiKey() {
        credentialStore.clearPaidGeminiKey()
        refreshAll()
        _uiState.update {
            it.copy(feedbackBanner = "Cleared official Google AI Studio billing key.")
        }
    }

    fun testProviderConnection(provider: HostingProvider) {
        viewModelScope.launch {
            _uiState.update { state ->
                state.copy(
                    providers = state.providers.map {
                        if (it.provider == provider) it.copy(isTesting = true) else it
                    },
                    officialFrontierProviders = state.officialFrontierProviders.map {
                        if (it.provider == provider) it.copy(isTesting = true) else it
                    },
                    isTestingPaidGemini = if (provider == HostingProvider.GEMINI_PLATFORM_DIRECT) true else state.isTestingPaidGemini
                )
            }
            val result = providerManager.testProviderConnection(provider)
            if (result.success && !provider.isCommercialProvider) {
                quotaRecoveryManager?.markProviderRecovered(provider, providerManager.getConfiguredProviders())
            }
            _uiState.update { state ->
                state.copy(
                    providers = state.providers.map {
                        if (it.provider == provider) it.copy(isTesting = false, lastTestResult = result) else it
                    },
                    officialFrontierProviders = state.officialFrontierProviders.map {
                        if (it.provider == provider) it.copy(isTesting = false, lastTestResult = result) else it
                    },
                    paidGeminiTestResult = if (provider == HostingProvider.GEMINI_PLATFORM_DIRECT) result else state.paidGeminiTestResult,
                    isTestingPaidGemini = if (provider == HostingProvider.GEMINI_PLATFORM_DIRECT) false else state.isTestingPaidGemini,
                    registryModels = modelRegistry.getAllModels(),
                    feedbackBanner = "${provider.displayName}: ${result.message}"
                )
            }
            refreshAll()
        }
    }

    /**
     * Routes a smart-pasted key directly to [provider], refreshes all models/health snapshots,
     * and returns the updated active model count.
     */
    fun saveSmartProviderKey(provider: HostingProvider, rawKey: String): Int {
        val clean = rawKey.trim()
        if (clean.isBlank()) return 0
        if (provider == HostingProvider.GEMINI_PLATFORM_DIRECT || provider == HostingProvider.FIREBASE_AI_LOGIC) {
            credentialStore.saveGeminiApiKey(clean)
        } else {
            credentialStore.saveApiKey(provider, clean)
        }
        resetProviderHealthAndCooldowns(provider)
        refreshAll()
        val label = com.example.security.ApiKeyPrefixDetector.friendlyLabel(provider)
        val activeCount = _uiState.value.activeFusedModelsCount
            .coerceAtLeast(_uiState.value.topRankedModels.count { it.isSelectable })
        _uiState.update {
            it.copy(feedbackBanner = "Saved to $label • $activeCount Models Active")
        }
        return activeCount
    }

    fun exportEncryptedVault(pin: String): Result<String> =
        com.example.security.EncryptedKeyVaultManager.exportFromStore(credentialStore, pin)

    fun restoreEncryptedVault(vaultJson: String, pin: String): Result<Int> =
        com.example.security.EncryptedKeyVaultManager.restoreIntoStore(credentialStore, vaultJson, pin)
            .onSuccess { restoredCount ->
                activeModelHealthManager?.clearDegradedAndDead()
                modelCooldownRegistry?.clearAll()
                refreshAll()
                val activeCount = _uiState.value.activeFusedModelsCount
                    .coerceAtLeast(_uiState.value.topRankedModels.count { it.isSelectable })
                _uiState.update {
                    it.copy(
                        feedbackBanner = "Restored $restoredCount API key${if (restoredCount == 1) "" else "s"} • $activeCount Models Active"
                    )
                }
            }

    fun testActiveApis() {
        viewModelScope.launch {
            val configured = providerManager.getConfiguredProviders()
            val targetProviders = FormulaFusionRegistry.primaryFreeProviders.filter { provider ->
                provider in configured || !credentialStore.getApiKey(provider).isNullOrBlank()
            }
            if (targetProviders.isEmpty()) {
                _uiState.update {
                    it.copy(
                        activeApiTestSummary = "No active free API providers configured to test.",
                        feedbackBanner = "No active APIs configured to test."
                    )
                }
                return@launch
            }
            _uiState.update { state ->
                state.copy(
                    isTestingActiveApis = true,
                    providers = state.providers.map {
                        if (it.provider in targetProviders) it.copy(isTesting = true) else it
                    }
                )
            }
            var results: Map<HostingProvider, ConnectionTestResult> = emptyMap()
            var summaryText = "Active API check did not complete."
            try {
                results = coroutineScope {
                    targetProviders.map { provider ->
                        async {
                            val result = try {
                                providerManager.testProviderConnection(provider)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (t: Throwable) {
                                ConnectionTestResult(
                                    success = false,
                                    message = t.localizedMessage ?: t::class.java.simpleName,
                                    latencyMs = 0L
                                )
                            }
                            provider to result
                        }
                    }.awaitAll()
                }.toMap()

                results.forEach { (provider, result) ->
                    if (result.success && !provider.isCommercialProvider) {
                        quotaRecoveryManager?.markProviderRecovered(provider, providerManager.getConfiguredProviders())
                    }
                }
                val passCount = results.values.count { it.success }
                summaryText = "$passCount/${results.size} active API(s) passed health check (" +
                    results.entries.joinToString(" • ") { (p, res) ->
                        "${providerShortBadge(p)}: ${if (res.success) "OK ${res.latencyMs}ms" else "ERR"}"
                    } + ")"
            } finally {
                _uiState.update { state ->
                    state.copy(
                        isTestingActiveApis = false,
                        activeApiTestSummary = if (results.isNotEmpty()) summaryText else state.activeApiTestSummary,
                        providers = state.providers.map { item ->
                            val res = results[item.provider]
                            when {
                                res != null -> item.copy(isTesting = false, lastTestResult = res)
                                item.provider in targetProviders -> item.copy(isTesting = false)
                                else -> item
                            }
                        },
                        feedbackBanner = if (results.isNotEmpty()) summaryText else state.feedbackBanner
                    )
                }
                if (results.isNotEmpty()) {
                    refreshAll()
                }
            }
        }
    }

    private fun providerShortBadge(provider: HostingProvider): String = when (provider) {
        HostingProvider.FIREBASE_AI_LOGIC -> "GEMINI"
        HostingProvider.NVIDIA_NIM -> "NVIDIA"
        HostingProvider.OPENROUTER_FREE -> "OPENROUTER"
        HostingProvider.GROQ -> "GROQ"
        HostingProvider.MISTRAL_DIRECT -> "MISTRAL"
        HostingProvider.CEREBRAS -> "CEREBRAS"
        else -> provider.id.uppercase()
    }

    fun probeFrontierModelAccess(modelId: String) {
        val descriptor = CarbonFusionResearchRegistry.resolveCommercialDescriptor(modelId)
        val canonicalModelId = descriptor?.officialModelId ?: modelId
        val provider = descriptor?.hostingProvider ?: when (canonicalModelId) {
            CarbonFusionResearchRegistry.GEMINI_4_CARBON_MODEL_ID,
            CarbonFusionResearchRegistry.GEMINI_4_NEON_MODEL_ID -> HostingProvider.GEMINI_PLATFORM_DIRECT
            CarbonFusionResearchRegistry.CLAUDE_OPUS_5_5_MODEL_ID -> HostingProvider.ANTHROPIC_DIRECT
            CarbonFusionResearchRegistry.GPT_6_3_ASTRA_MODEL_ID -> HostingProvider.OPENAI_DIRECT
            else -> return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(probingModelIds = it.probingModelIds + canonicalModelId) }
            val probe = providerManager.probeCommercialModelAccess(provider, canonicalModelId)
            probeResultsByModel[canonicalModelId] = probe
            _uiState.update {
                it.copy(
                    probingModelIds = it.probingModelIds - canonicalModelId,
                    feedbackBanner = "$canonicalModelId probe: ${probe.message}"
                )
            }
            refreshFrontierAccessMatrices(_uiState.value.costGovernanceSnapshot)
        }
    }

    fun setPaidApiExecutionEnabled(enabled: Boolean) {
        val mgr = costGovernanceManager ?: return
        val current = mgr.snapshot.value.policy
        mgr.configurePolicy(
            paidApiExecutionEnabled = enabled,
            ownerApprovedPaidSession = enabled,
            globalSpendLimitUsd = current.globalSpendLimitUsd,
            sessionSpendLimitUsd = current.sessionSpendLimitUsd,
            perRequestLimitUsd = current.perRequestLimitUsd
        )
        _uiState.update {
            it.copy(
                feedbackBanner = if (enabled) {
                    "Commercial API execution enabled (governed by configured USD caps)."
                } else {
                    "Commercial API execution disabled ($0.00 Free-Only Guard active)."
                }
            )
        }
    }

    fun setBudgetLimits(globalUsd: Double, sessionUsd: Double, perRequestUsd: Double) {
        val mgr = costGovernanceManager ?: return
        val current = mgr.snapshot.value.policy
        val autoEnable = (globalUsd > 0.0 && sessionUsd > 0.0) && current.paidApiExecutionEnabled
        mgr.configurePolicy(
            paidApiExecutionEnabled = autoEnable,
            ownerApprovedPaidSession = autoEnable,
            globalSpendLimitUsd = globalUsd,
            sessionSpendLimitUsd = sessionUsd,
            perRequestLimitUsd = perRequestUsd
        )
        _uiState.update {
            it.copy(
                feedbackBanner = "Budget caps updated: Session $${"%.2f".format(sessionUsd)}, Global $${"%.2f".format(globalUsd)}, Per-Req $${"%.2f".format(perRequestUsd)}."
            )
        }
    }

    fun resetSessionBudget() {
        costGovernanceManager?.resetSessionSpend()
        _uiState.update { it.copy(feedbackBanner = "Session spend counter reset to $0.00.") }
    }

    fun resetAllBudget() {
        costGovernanceManager?.resetAllSpend()
        _uiState.update { it.copy(feedbackBanner = "All session & global spend counters reset to $0.00.") }
    }

    fun clearToolAuditLog() {
        toolExecutionEngine?.clearAuditLog()
        _uiState.update { it.copy(toolAuditRecords = emptyList()) }
    }

    fun checkCatalogUpdates() {
        viewModelScope.launch {
            _uiState.update { it.copy(isCheckingCatalogs = true) }
            val reports = mutableMapOf<String, CatalogUpdateReport>()
            providerManager.getConfiguredProviders().forEach { provider ->
                val report = providerManager.refreshCatalog(provider)
                reports[provider.id] = report
            }
            _uiState.update {
                it.copy(
                    isCheckingCatalogs = false,
                    catalogReports = reports,
                    registryModels = modelRegistry.getAllModels(),
                    feedbackBanner = "Model catalog check complete."
                )
            }
            refreshAll()
        }
    }

    fun setThemeMode(mode: AppThemeMode) {
        viewModelScope.launch { preferencesRepository.setThemeMode(mode) }
    }

    fun setPreferredLanguage(language: String) {
        viewModelScope.launch { preferencesRepository.setPreferredLanguage(language) }
    }

    fun setMultiModelCollaboration(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setMultiModelCollaboration(enabled) }
    }

    fun setShowRoutingBadge(show: Boolean) {
        viewModelScope.launch { preferencesRepository.setShowRoutingBadge(show) }
    }

    fun setTargetFramework(framework: TargetFramework, clearExistingWorkspace: Boolean = false) {
        workspaceManager?.switchTargetFramework(framework, clearExistingArtifacts = clearExistingWorkspace)
        viewModelScope.launch { preferencesRepository.setTargetFramework(framework) }
        refreshAll()
    }

    fun clearAllConversations() {
        viewModelScope.launch {
            conversationRepository.deleteAllConversations()
            _uiState.update { it.copy(feedbackBanner = "All local and Cloud Vault conversation history deleted.") }
        }
    }

    fun syncCloudVaultNow() {
        val syncRepo = firestoreSyncRepository ?: return
        val uid = googleAuthManager?.currentUser?.uid
        if (uid.isNullOrBlank()) {
            _uiState.update { it.copy(feedbackBanner = "Sign in with Google to sync Cloud Vault.") }
            return
        }
        viewModelScope.launch {
            val res = syncRepo.syncWithCloudVault(uid)
            res.fold(
                onSuccess = { summary ->
                    _uiState.update {
                        it.copy(
                            feedbackBanner = "Cloud Vault synced (${summary.restoredConversations} cloud chats, ${summary.uploadedConversations} uploaded)."
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(feedbackBanner = err.localizedMessage ?: "Cloud Vault sync failed.")
                    }
                }
            )
        }
    }

    fun checkFirebaseAuthReadiness(context: Context): FirebaseReadiness {
        return googleAuthManager?.checkFirebaseReadiness(context)
            ?: FirebaseReadiness.MissingConfig("Google Sign-In manager is not initialized in this build.")
    }

    fun linkGoogleAccount(activityContext: Context) {
        val authMgr = googleAuthManager ?: run {
            _uiState.update { it.copy(feedbackBanner = "Google Sign-In is unavailable in this build. Local Mode remains active.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isLinkingGoogle = true) }
            when (val outcome = authMgr.signInInteractive(activityContext)) {
                is GoogleSignInOutcome.Success -> {
                    val user = outcome.user
                    val name = user.displayName?.takeIf { it.isNotBlank() } ?: "Google User"
                    val email = user.email.orEmpty()
                    preferencesRepository.setUserProfileForUid(user.uid, name, email)
                    runCatching { firestoreSyncRepository?.syncWithCloudVault(user.uid) }
                    val activationVerify = runCatching {
                        onGoogleSignInActivated?.invoke()
                    }.getOrNull()
                    if (onGoogleSignInActivated == null && providerManager.smartGatewayAdapter != null) {
                        testGatewayAndSyncModels()
                    } else {
                        refreshAll()
                    }
                    val gwNote = if (activationVerify?.ok == true) {
                        " • Smart Gateway connected (${activationVerify.activeProviderCount} provider(s))"
                    } else {
                        ""
                    }
                    _uiState.update {
                        it.copy(
                            isLinkingGoogle = false,
                            gatewayVerification = activationVerify ?: it.gatewayVerification,
                            gatewayActivationStatus = providerManager.smartGatewayAdapter?.activationStatusFlow?.value
                                ?: it.gatewayActivationStatus,
                            feedbackBanner = "Linked Google Account ($email)$gwNote. All local chats and projects remain intact."
                        )
                    }
                }
                GoogleSignInOutcome.Cancelled -> {
                    _uiState.update {
                        it.copy(
                            isLinkingGoogle = false,
                            feedbackBanner = GoogleSignInOutcome.Cancelled.USER_MESSAGE
                        )
                    }
                }
                is GoogleSignInOutcome.Error -> {
                    _uiState.update {
                        it.copy(
                            isLinkingGoogle = false,
                            feedbackBanner = outcome.message
                        )
                    }
                }
            }
        }
    }

    fun exportWorkspaceBackup(context: Context, destinationUri: android.net.Uri) {
        val mgr = workspaceBackupManager ?: run {
            _uiState.update { it.copy(backupStatusMessage = "Backup manager unavailable.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isBackingUp = true, backupStatusMessage = "Exporting workspace backup...") }
            val result = mgr.exportToUri(context, destinationUri)
            result.fold(
                onSuccess = { summary ->
                    val msg = "Exported ${summary.conversationsCount} chat(s), ${summary.messagesCount} message(s), and ${summary.projectVersionsCount} project snapshot(s)."
                    _uiState.update {
                        it.copy(
                            isBackingUp = false,
                            backupStatusMessage = msg,
                            feedbackBanner = msg
                        )
                    }
                },
                onFailure = { err ->
                    val msg = "Backup export failed: ${err.localizedMessage ?: "Unknown error"}"
                    _uiState.update {
                        it.copy(
                            isBackingUp = false,
                            backupStatusMessage = msg,
                            feedbackBanner = msg
                        )
                    }
                }
            )
        }
    }

    fun importWorkspaceBackup(context: Context, sourceUri: android.net.Uri) {
        val mgr = workspaceBackupManager ?: run {
            _uiState.update { it.copy(backupStatusMessage = "Backup manager unavailable.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isBackingUp = true, backupStatusMessage = "Validating & importing backup...") }
            val result = mgr.importFromUri(context, sourceUri)
            result.fold(
                onSuccess = { summary ->
                    val msg = "Restored ${summary.conversationsCount} chat(s), ${summary.messagesCount} message(s), and ${summary.projectVersionsCount} project snapshot(s)."
                    _uiState.update {
                        it.copy(
                            isBackingUp = false,
                            backupStatusMessage = msg,
                            feedbackBanner = msg
                        )
                    }
                    refreshAll()
                },
                onFailure = { err ->
                    val msg = "Backup import rejected: ${err.localizedMessage ?: "Invalid backup JSON"}"
                    _uiState.update {
                        it.copy(
                            isBackingUp = false,
                            backupStatusMessage = msg,
                            feedbackBanner = msg
                        )
                    }
                }
            )
        }
    }

    fun signOut(context: Context) {
        val authMgr = googleAuthManager
        viewModelScope.launch {
            authMgr?.signOut(context)
            preferencesRepository.clearCloudAndFallbackToLocal()
            _uiState.update {
                it.copy(feedbackBanner = "Signed out of Google Cloud Sync. Switched safely to Local Mode with all local data intact.")
            }
        }
    }

    fun clearUsageStats() {
        viewModelScope.launch {
            usageDao.clearAllUsageRecords()
            HostingProvider.entries.forEach { provider ->
                quotaManager.seedPersistedCounts(provider.id, 0, 0, 0, 0, 0L, 0L)
            }
            _uiState.update { it.copy(feedbackBanner = "Local usage counters cleared.") }
        }
    }

    fun setupOwnerPasscode(passcode: String) {
        val result = ownerAuthManager.setupPasscode(passcode)
        result.fold(
            onSuccess = {
                _uiState.update {
                    it.copy(
                        isOwnerPasscodeConfigured = true,
                        isOwnerUnlocked = true,
                        ownerStatusMessage = "Owner passcode created and protected with Android Keystore."
                    )
                }
            },
            onFailure = { err ->
                _uiState.update {
                    it.copy(ownerStatusMessage = err.message ?: "Invalid passcode.")
                }
            }
        )
    }

    fun unlockOwnerSettings(passcode: String) {
        val ok = ownerAuthManager.verifyPasscode(passcode)
        _uiState.update {
            it.copy(
                isOwnerUnlocked = ok,
                ownerStatusMessage = if (ok) {
                    "Owner Settings unlocked."
                } else {
                    "Incorrect owner passcode."
                }
            )
        }
    }

    fun lockOwnerSettings() {
        _uiState.update {
            it.copy(
                isOwnerUnlocked = false,
                ownerStatusMessage = "Owner Settings locked."
            )
        }
    }

    fun changeOwnerPasscode(current: String, updated: String) {
        val result = ownerAuthManager.changePasscode(current, updated)
        result.fold(
            onSuccess = {
                _uiState.update {
                    it.copy(ownerStatusMessage = "Owner passcode updated.")
                }
            },
            onFailure = { err ->
                _uiState.update {
                    it.copy(ownerStatusMessage = err.message ?: "Failed to update passcode.")
                }
            }
        )
    }

    fun resetOwnerCredentialAndKeys() {
        ownerAuthManager.resetOwnerCredentialAndWipeKeys()
        _uiState.update {
            it.copy(
                isOwnerPasscodeConfigured = false,
                isOwnerUnlocked = false,
                ownerStatusMessage = "Owner passcode reset and stored provider API keys cleared."
            )
        }
        refreshAll()
    }

    fun dismissFeedbackBanner() {
        _uiState.update { it.copy(feedbackBanner = null) }
    }

    fun runGeminiTest(context: Context) {
        val runner = geminiTestRunner ?: return
        val appContext = context.applicationContext
        viewModelScope.launch {
            runner.runQaPipeline(
                context = appContext,
                conversationId = "settings_qa",
                projectTitle = "Super Mixed Multi Model QA Audit",
                previewHtml = null,
                files = emptyList()
            )
        }
    }

    fun downloadQaReport(context: Context, report: GeminiTestReportEntity) {
        val runner = geminiTestRunner ?: return
        val appContext = context.applicationContext
        viewModelScope.launch {
            runner.downloadReport(appContext, report)
        }
    }

    fun downloadQaProjectZip(context: Context, report: GeminiTestReportEntity) {
        val runner = geminiTestRunner ?: return
        val appContext = context.applicationContext
        viewModelScope.launch {
            runner.downloadProjectZip(appContext, report)
        }
    }

    fun shareQaFiles(context: Context, report: GeminiTestReportEntity) {
        val runner = geminiTestRunner ?: return
        val appContext = context.applicationContext
        viewModelScope.launch {
            runner.shareReportFiles(appContext, report)
        }
    }

    fun copyQaLiveLink(context: Context, report: GeminiTestReportEntity) {
        val runner = geminiTestRunner ?: return
        val appContext = context.applicationContext
        viewModelScope.launch {
            runner.createOrCopyLiveLink(appContext, report, null, emptyList())
        }
    }

    fun deleteQaReport(report: GeminiTestReportEntity) {
        val runner = geminiTestRunner ?: return
        viewModelScope.launch {
            runner.deleteReport(report)
        }
    }

    fun clearQaFeedback() {
        geminiTestRunner?.clearActionFeedback()
    }

    fun verifyAllModels() {
        val verifier = modelVerificationRunner ?: return
        if (_uiState.value.isVerifyingAllModels) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isVerifyingAllModels = true,
                    verificationProgressText = "Starting live verification..."
                )
            }
            try {
                val summary = verifier.runFullVerification { done, total, latest ->
                    val statusTag = if (latest.responseReceived) "${latest.httpStatus} (${latest.latencyMillis}ms)" else latest.httpStatus
                    _uiState.update {
                        it.copy(verificationProgressText = "Checked $done/$total • ${latest.displayName}: $statusTag")
                    }
                }
                _uiState.update {
                    it.copy(
                        isVerifyingAllModels = false,
                        verificationProgressText = null,
                        modelVerificationSummary = summary,
                        feedbackBanner = "Verified ${summary.total} models: ${summary.responded} responded, ${summary.noApiKey} no key, ${summary.failedOrSkipped} failed/skipped" +
                            if (summary.mismatches > 0) ", ${summary.mismatches} model mismatch(es)!" else "."
                    )
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                _uiState.update {
                    it.copy(
                        isVerifyingAllModels = false,
                        verificationProgressText = null
                    )
                }
                throw ce
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isVerifyingAllModels = false,
                        verificationProgressText = null,
                        feedbackBanner = "Model verification error: ${e.localizedMessage ?: e::class.java.simpleName}"
                    )
                }
            }
        }
    }

    fun saveGitHubTokenForApk(token: String) {
        val clean = token.trim()
        if (clean.isEmpty()) return
        credentialStore.saveGitHubToken(clean)
        _uiState.update {
            it.copy(
                isGitHubTokenSaved = true,
                feedbackBanner = "GitHub token encrypted and stored in Android Keystore."
            )
        }
    }

    fun clearGitHubTokenForApk() {
        credentialStore.clearGitHubToken()
        _uiState.update {
            it.copy(
                isGitHubTokenSaved = false,
                feedbackBanner = "Cleared stored GitHub token."
            )
        }
    }

    fun exportPwaZip(context: android.content.Context) {
        val ws = workspaceManager?.state?.value
        if (ws == null) {
            _uiState.update { it.copy(feedbackBanner = "No workspace available to export.") }
            return
        }
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            com.example.workspace.PwaBundleExporter.exportToDownloads(
                context = context,
                appTitle = ws.selectedFilePath?.substringBeforeLast('.') ?: "Super Mixed Web App",
                previewHtml = ws.previewHtml,
                files = ws.files
            ).onSuccess { res ->
                _uiState.update {
                    it.copy(
                        feedbackBanner = if (res.savedToDownloads) {
                            "Saved installable PWA ZIP to Downloads/SuperMixedMultiModel/${res.savedDisplayName}."
                        } else {
                            "Built PWA ZIP (${res.savedDisplayName}) in app cache."
                        }
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(feedbackBanner = err.localizedMessage ?: "PWA export failed.")
                }
            }
        }
    }

    fun pushAndBuildApk(context: android.content.Context, repoSlug: String) {
        val token = credentialStore.getGitHubToken()?.trim().orEmpty()
        val ws = workspaceManager?.state?.value
        if (token.isEmpty()) {
            _uiState.update { it.copy(feedbackBanner = "Save a GitHub token first (repo + workflow scopes).") }
            return
        }
        if (ws == null) {
            _uiState.update { it.copy(feedbackBanner = "Generate an HTML web app first before building an APK.") }
            return
        }
        viewModelScope.launch {
            gitHubApkBuilderService.pushAndBuildApk(
                context = context,
                token = token,
                repoSlug = repoSlug,
                appTitle = ws.selectedFilePath?.substringBeforeLast('.') ?: "Super Mixed App",
                previewHtml = ws.previewHtml,
                files = ws.files
            ).onFailure { err ->
                _uiState.update {
                    it.copy(feedbackBanner = err.localizedMessage ?: "Direct APK build failed.")
                }
            }
        }
    }

    fun installBuiltApk(context: android.content.Context, apkPath: String) {
        val apkFile = java.io.File(apkPath)
        if (!apkFile.exists()) {
            _uiState.update { it.copy(feedbackBanner = "APK file not found on device.") }
            return
        }
        runCatching {
            val intent = com.example.workspace.GitHubApkBuilderService.createInstallApkIntent(context, apkFile)
            context.startActivity(intent)
        }.onFailure { err ->
            _uiState.update {
                it.copy(feedbackBanner = "Unable to launch installer: ${err.localizedMessage ?: err::class.java.simpleName}")
            }
        }
    }

    private fun maskSecret(secret: String): String {
        if (secret.length <= 8) return "••••••••"
        return "${secret.take(4)}••••${secret.takeLast(4)}"
    }

    class Factory(
        private val credentialStore: SecureCredentialStore,
        private val ownerAuthManager: OwnerAuthManager,
        private val providerManager: ProviderManager,
        private val modelRegistry: ModelRegistry,
        private val quotaManager: QuotaManager,
        private val preferencesRepository: AppPreferencesRepository,
        private val conversationRepository: ConversationRepository,
        private val usageDao: UsageDao,
        private val powerAuditEngine: ModelPowerAuditEngine? = null,
        private val benchmarkEngine: ModelBenchmarkEngine? = null,
        private val performanceEvaluator: ModelPerformanceEvaluator? = null,
        private val requestInspector: APIRequestInspector? = null,
        private val quotaRecoveryManager: QuotaRecoveryManager? = null,
        private val firestoreSyncRepository: FirestoreSyncRepository? = null,
        private val googleAuthManager: GoogleAuthManager? = null,
        private val workspaceManager: ProjectWorkspaceManager? = null,
        private val costGovernanceManager: CostGovernanceManager? = null,
        private val toolExecutionEngine: ToolExecutionEngine? = null,
        private val geminiTestRunner: GeminiTestRunner? = null,
        private val modelVerificationRunner: ModelVerificationRunner? = null,
        private val networkMonitor: NetworkMonitor? = null,
        private val liveNetEngine: LiveNetEngine? = null,
        private val workspaceBackupManager: WorkspaceBackupManager? = null,
        private val preferencesSyncUpdater: ((AppPreferences) -> AppPreferences) -> Unit = {},
        private val carbonVideoRepository: com.example.multimodal.video.CarbonVideoRepository? = null,
        private val carbonImageRepository: com.example.multimodal.image.CarbonImageRepository? = null,
        private val onGoogleSignInActivated: (suspend () -> GatewayVerificationResult?)? = null,
        private val activeModelHealthManager: com.example.orchestration.ActiveModelHealthManager? = null,
        private val modelCooldownRegistry: com.example.quota.ModelCooldownRegistry? = null,
        private val ownerModelVaultStore: com.example.fusion.OwnerModelVaultStore? = null
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return SettingsViewModel(
                credentialStore = credentialStore,
                ownerAuthManager = ownerAuthManager,
                providerManager = providerManager,
                modelRegistry = modelRegistry,
                quotaManager = quotaManager,
                preferencesRepository = preferencesRepository,
                conversationRepository = conversationRepository,
                usageDao = usageDao,
                powerAuditEngine = powerAuditEngine,
                benchmarkEngine = benchmarkEngine,
                performanceEvaluator = performanceEvaluator,
                requestInspector = requestInspector,
                quotaRecoveryManager = quotaRecoveryManager,
                firestoreSyncRepository = firestoreSyncRepository,
                googleAuthManager = googleAuthManager,
                workspaceManager = workspaceManager,
                costGovernanceManager = costGovernanceManager,
                toolExecutionEngine = toolExecutionEngine,
                geminiTestRunner = geminiTestRunner,
                modelVerificationRunner = modelVerificationRunner,
                networkMonitor = networkMonitor,
                liveNetEngine = liveNetEngine,
                workspaceBackupManager = workspaceBackupManager,
                preferencesSyncUpdater = preferencesSyncUpdater,
                carbonVideoRepository = carbonVideoRepository,
                carbonImageRepository = carbonImageRepository,
                onGoogleSignInActivated = onGoogleSignInActivated,
                activeModelHealthManager = activeModelHealthManager,
                modelCooldownRegistry = modelCooldownRegistry,
                ownerModelVaultStore = ownerModelVaultStore
            ) as T
        }
    }

    fun setDefaultNetMode(mode: NetMode) {
        viewModelScope.launch {
            preferencesRepository.setDefaultNetMode(mode)
        }
    }

    fun setWebContextBudget(budgetChars: Int) {
        viewModelScope.launch {
            preferencesRepository.setWebContextBudgetChars(budgetChars)
        }
    }

    fun clearWebCache() {
        liveNetEngine?.clearCache()
        _uiState.update {
            it.copy(
                liveNetCacheCount = 0,
                feedbackBanner = "Live Net web cache cleared."
            )
        }
    }

    fun testLiveNetConnection() {
        val engine = liveNetEngine ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isTestingLiveNet = true, liveNetTestResult = null) }
            val result = engine.testConnection()
            _uiState.update {
                it.copy(
                    isTestingLiveNet = false,
                    liveNetTestResult = result,
                    liveNetCacheCount = engine.cacheSize(),
                    feedbackBanner = result.message
                )
            }
        }
    }

    fun setConnectionMode(mode: ConnectionMode) {
        preferencesSyncUpdater { it.copy(connectionMode = mode) }
        activeModelHealthManager?.resetAllHealth()
        modelCooldownRegistry?.clearAll()
        refreshAll()
        viewModelScope.launch {
            preferencesRepository.setConnectionMode(mode)
            _uiState.update {
                it.copy(feedbackBanner = "Connection mode switched to ${mode.label}.")
            }
        }
    }

    fun saveGatewayBaseUrl(rawUrl: String) {
        val normalized = AppPreferences.normalizeGatewayUrl(rawUrl)
        if (normalized.isNotEmpty() && !AppPreferences.isValidGatewayUrl(normalized)) {
            _uiState.update {
                it.copy(feedbackBanner = "Gateway URL must use https:// (e.g., https://my-gw.workers.dev).")
            }
            return
        }
        val autoSwitchToGateway = normalized.isNotEmpty()
        preferencesSyncUpdater { current ->
            current.copy(
                gatewayBaseUrl = normalized,
                connectionMode = if (autoSwitchToGateway) ConnectionMode.SMART_GATEWAY else current.connectionMode
            )
        }
        refreshAll()
        viewModelScope.launch {
            preferencesRepository.setGatewayBaseUrl(normalized)
            if (autoSwitchToGateway) {
                preferencesRepository.setConnectionMode(ConnectionMode.SMART_GATEWAY)
            }
            _uiState.update {
                it.copy(
                    feedbackBanner = if (normalized.isEmpty()) {
                        "Gateway URL cleared."
                    } else {
                        "Gateway URL saved • Smart Gateway active."
                    }
                )
            }
        }
    }

    fun saveGatewayClientToken(rawToken: String) {
        credentialStore.saveGatewayClientToken(rawToken)
        val saved = credentialStore.getGatewayClientToken()
        val hasValidUrl = AppPreferences.isValidGatewayUrl(
            AppPreferences.effectiveGatewayBaseUrl(preferences.value)
        )
        val shouldSwitch = !saved.isNullOrBlank() && hasValidUrl
        if (shouldSwitch) {
            preferencesSyncUpdater { it.copy(connectionMode = ConnectionMode.SMART_GATEWAY) }
        }
        refreshAll()
        viewModelScope.launch {
            if (shouldSwitch) {
                preferencesRepository.setConnectionMode(ConnectionMode.SMART_GATEWAY)
            }
            _uiState.update {
                it.copy(
                    isGatewayTokenSaved = !saved.isNullOrBlank(),
                    gatewayTokenMaskedPreview = saved?.let { tok -> maskSecret(tok) },
                    feedbackBanner = if (saved.isNullOrBlank()) {
                        "Gateway token cleared."
                    } else {
                        "Gateway token encrypted and saved."
                    }
                )
            }
        }
    }

    fun setAutoFallbackToDirect(enabled: Boolean) {
        preferencesSyncUpdater { it.copy(autoFallbackToDirect = enabled) }
        viewModelScope.launch {
            preferencesRepository.setAutoFallbackToDirect(enabled)
        }
    }

    fun saveConnectAndVerifyGateway(rawUrl: String, rawToken: String) {
        if (_uiState.value.isTestingGateway) return
        val trimmedUrl = AppPreferences.normalizeGatewayUrl(rawUrl)
        if (trimmedUrl.isNotEmpty() && !AppPreferences.isValidGatewayUrl(trimmedUrl)) {
            _uiState.update {
                it.copy(feedbackBanner = "Gateway URL must use https:// (e.g., https://my-gw.workers.dev).")
            }
            return
        }
        if (rawToken.isNotBlank()) {
            credentialStore.saveGatewayClientToken(rawToken)
        }
        val savedToken = credentialStore.getGatewayClientToken()
        val effectiveUrl = if (trimmedUrl.isNotEmpty()) {
            trimmedUrl
        } else {
            AppPreferences.effectiveGatewayBaseUrl(preferences.value)
        }
        val hasValidUrl = AppPreferences.isValidGatewayUrl(effectiveUrl)
        preferencesSyncUpdater { current ->
            current.copy(
                gatewayBaseUrl = if (trimmedUrl.isNotEmpty()) trimmedUrl else current.gatewayBaseUrl,
                connectionMode = if (hasValidUrl) ConnectionMode.SMART_GATEWAY else current.connectionMode
            )
        }
        _uiState.update {
            it.copy(
                isGatewayTokenSaved = !savedToken.isNullOrBlank(),
                gatewayTokenMaskedPreview = savedToken?.let { tok -> maskSecret(tok) },
                isTestingGateway = true,
                gatewayHealthResult = null
            )
        }
        viewModelScope.launch {
            try {
                if (trimmedUrl.isNotEmpty()) {
                    preferencesRepository.setGatewayBaseUrl(trimmedUrl)
                }
                if (hasValidUrl) {
                    preferencesRepository.setConnectionMode(ConnectionMode.SMART_GATEWAY)
                }
                val gwAdapter = providerManager.smartGatewayAdapter
                val verify = if (gwAdapter != null) {
                    withTimeoutOrNull(40_000L) {
                        gwAdapter.verifyFiveStageGatewayAccess(liveProbe = true)
                    } ?: gwAdapter.publishVerificationTimeout(
                        "Smart Gateway verification timed out after 40s. Tap Re-verify Now."
                    )
                } else {
                    null
                }
                val health = withTimeoutOrNull(25_000L) {
                    providerManager.testGatewayAndSyncModels()
                } ?: GatewayHealthResult(
                    ok = false,
                    message = "Gateway health/model sync timed out.",
                    latencyMs = 25_000L
                )
                refreshAll()
                val activeCount = _uiState.value.activeFusedModelsCount
                val banner = buildString {
                    if (verify?.ok == true) {
                        append(verify.message)
                        append(" • ")
                    } else if (verify != null && verify.message.isNotBlank()) {
                        append(verify.formatFailureHeadline())
                        append(" • ")
                    }
                    append(health.message)
                    append(" • $activeCount model(s) ready")
                }
                _uiState.update {
                    it.copy(
                        isTestingGateway = false,
                        gatewayHealthResult = health,
                        gatewayVerification = verify,
                        gatewayActivationStatus = gwAdapter?.activationStatusFlow?.value ?: it.gatewayActivationStatus,
                        feedbackBanner = banner
                    )
                }
            } finally {
                _uiState.update { it.copy(isTestingGateway = false) }
            }
        }
    }

    fun reverifySmartGatewayNow() {
        testGatewayAndSyncModels()
    }

    fun retryGatewayVerification() {
        testGatewayAndSyncModels()
    }

    fun testGatewayAndSyncModels() {
        val gwAdapter = providerManager.smartGatewayAdapter
        if (_uiState.value.isTestingGateway || gwAdapter?.isVerifyingFlow?.value == true) return
        activeModelHealthManager?.clearDegradedAndDead()
        modelCooldownRegistry?.clearAll()
        _uiState.update { it.copy(isTestingGateway = true, gatewayHealthResult = null) }
        viewModelScope.launch {
            try {
                val verify = if (gwAdapter != null) {
                    withTimeoutOrNull(40_000L) {
                        gwAdapter.verifyFiveStageGatewayAccess(liveProbe = true)
                    } ?: gwAdapter.publishVerificationTimeout(
                        "Smart Gateway verification timed out after 40s. Tap Re-verify Now."
                    )
                } else {
                    null
                }
                val result = withTimeoutOrNull(25_000L) {
                    providerManager.testGatewayAndSyncModels()
                } ?: GatewayHealthResult(
                    ok = false,
                    message = "Gateway health/model sync timed out.",
                    latencyMs = 25_000L
                )
                refreshAll()
                _uiState.update {
                    it.copy(
                        isTestingGateway = false,
                        gatewayHealthResult = result,
                        gatewayVerification = verify,
                        gatewayActivationStatus = gwAdapter?.activationStatusFlow?.value ?: it.gatewayActivationStatus,
                        feedbackBanner = if (verify?.ok == true) {
                            "${verify.message} • ${result.message}"
                        } else if (verify != null) {
                            verify.formatFailureHeadline()
                        } else {
                            result.message
                        }
                    )
                }
            } finally {
                _uiState.update { it.copy(isTestingGateway = false) }
            }
        }
    }

    fun getCloudflareAccountId(): String = credentialStore.getCloudflareAccountId().orEmpty()
    fun hasCloudflareAiToken(): Boolean = !credentialStore.getCloudflareAiToken().isNullOrBlank()
    fun hasGatewayClientToken(): Boolean = credentialStore.hasGatewayClientToken()
    fun hasPaidGeminiBillingKey(): Boolean = credentialStore.hasPaidGeminiBillingKey()
    fun getByokVideoEndpoint(): String = credentialStore.getByokVideoEndpoint().orEmpty()
    fun hasByokVideoKey(): Boolean = !credentialStore.getByokVideoKey().isNullOrBlank()

    fun saveCloudflareAiCredentials(accountId: String, apiToken: String) {
        credentialStore.saveCloudflareAccountId(accountId)
        if (apiToken.isNotBlank()) credentialStore.saveCloudflareAiToken(apiToken)
        _uiState.update { it.copy(feedbackBanner = "Cloudflare Workers AI credentials saved securely.") }
    }

    fun clearCloudflareAiToken() {
        credentialStore.saveCloudflareAiToken("")
        _uiState.update { it.copy(feedbackBanner = "Cloudflare Workers AI token cleared.") }
    }

    fun saveByokVideoConfig(endpoint: String, apiKey: String) {
        credentialStore.saveByokVideoEndpoint(endpoint)
        if (apiKey.isNotBlank()) credentialStore.saveByokVideoKey(apiKey)
        _uiState.update { it.copy(feedbackBanner = "BYOK Video API configuration saved securely.") }
    }

    fun clearByokVideoKey() {
        credentialStore.saveByokVideoKey("")
        _uiState.update { it.copy(feedbackBanner = "BYOK Video API key cleared.") }
    }

    fun refreshCarbonVideoProviders() {
        val repo = carbonVideoRepository ?: return
        if (_uiState.value.isLoadingCarbonVideoProviders) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingCarbonVideoProviders = true) }
            val res = repo.fetchProviders()
            res.onSuccess { snap ->
                _uiState.update {
                    it.copy(
                        isLoadingCarbonVideoProviders = false,
                        carbonVideoProviders = snap,
                        feedbackBanner = if (snap.hasPaidVideoProvider) {
                            "Carbon Fusion: ${snap.configuredVideoProviderCount} cloud video provider(s) configured on Worker."
                        } else {
                            "Carbon Fusion: Free Director & Storyboard Mode ($0.00) active."
                        }
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoadingCarbonVideoProviders = false,
                        feedbackBanner = err.localizedMessage ?: "Failed to query /v1/video/providers."
                    )
                }
            }
        }
    }

    fun refreshCarbonImageProviders() {
        val repo = carbonImageRepository ?: return
        if (_uiState.value.isLoadingCarbonImageProviders) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingCarbonImageProviders = true) }
            val res = repo.fetchProviders()
            res.onSuccess { snap ->
                _uiState.update {
                    it.copy(
                        isLoadingCarbonImageProviders = false,
                        carbonImageProviders = snap,
                        feedbackBanner = "Carbon Fusion Image: Tier 0 Free active, ${snap.configuredPaidProviderCount} paid provider(s) configured on Worker."
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoadingCarbonImageProviders = false,
                        feedbackBanner = err.localizedMessage ?: "Failed to query /v1/image/providers."
                    )
                }
            }
        }
    }

    fun createCustomOwnerModel(
        displayName: String,
        systemDirective: String,
        preferredProviderOrder: List<String>,
        defaultThinkingMode: String = "CRITICAL"
    ) {
        val vault = ownerModelVaultStore ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            vault.createCustomModel(
                displayName = displayName,
                systemDirective = systemDirective,
                preferredProviderOrder = preferredProviderOrder,
                defaultThinkingMode = defaultThinkingMode
            ).onSuccess { created ->
                _uiState.update {
                    it.copy(
                        ownerVaultStatusMessage = "Created '${created.displayName}' and pinned to MADE BY THE OWNER • CREATOR.",
                        feedbackBanner = "Custom Owner Model '${created.displayName}' saved to Vault."
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(ownerVaultStatusMessage = err.message ?: "Failed to create custom Owner model.")
                }
            }
        }
    }

    fun deleteCustomOwnerModel(modelId: String) {
        val vault = ownerModelVaultStore ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val removed = vault.deleteCustomModel(modelId)
            _uiState.update {
                it.copy(
                    ownerVaultStatusMessage = if (removed) {
                        "Removed custom Owner model from Vault."
                    } else {
                        "Built-in Owner formulas are permanently protected."
                    }
                )
            }
        }
    }

    fun exportOwnerModelsBackup(context: Context, uri: android.net.Uri) {
        val vault = ownerModelVaultStore ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            vault.exportToUri(context.applicationContext.contentResolver, uri)
                .onSuccess { count ->
                    _uiState.update {
                        it.copy(
                            ownerVaultStatusMessage = "Exported $count Owner model(s) cleanly to JSON backup.",
                            feedbackBanner = "Exported $count Owner model(s) backup (.json)."
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            ownerVaultStatusMessage = err.message ?: "Failed to export Owner Models backup."
                        )
                    }
                }
        }
    }

    fun importOwnerModelsBackup(context: Context, uri: android.net.Uri) {
        val vault = ownerModelVaultStore ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            vault.importFromUri(context.applicationContext.contentResolver, uri)
                .onSuccess { res ->
                    val summary = "Restored ${res.restoredCount} new, updated ${res.updatedCount}, kept ${res.skippedCount} built-in (${res.totalActiveCount} total Owner models live)."
                    _uiState.update {
                        it.copy(
                            ownerVaultStatusMessage = summary,
                            feedbackBanner = summary
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            ownerVaultStatusMessage = err.message ?: "Failed to import Owner Models backup."
                        )
                    }
                }
        }
    }
}
