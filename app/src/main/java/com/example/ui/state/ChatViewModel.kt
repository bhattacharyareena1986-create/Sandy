package com.example.ui.state

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.audit.GeminiQaRunState
import com.example.audit.GeminiTestRunner
import com.example.benchmark.ModelPerformanceEvaluator
import com.example.data.models.ActivityEventItem
import com.example.data.models.AttachedFileItem
import com.example.data.models.AttachmentImportState
import com.example.data.models.AttachmentSource
import com.example.data.models.ExecutionStepItem
import com.example.data.models.FusedModelParticipant
import com.example.data.models.FusedModelRunStatus
import com.example.data.models.PipelineEvent
import com.example.data.models.PowerStop
import com.example.data.models.ProjectCreationType
import com.example.data.models.SuperMixExecutionState
import com.example.data.models.SuperMixStage
import com.example.data.models.TargetFramework
import com.example.data.models.TaskState
import com.example.data.models.TaskStateMachine
import com.example.data.models.ThinkingMode
import com.example.database.ConversationEntity
import com.example.database.DeferredTaskEntity
import com.example.database.GeminiTestReportEntity
import com.example.database.MessageEntity
import com.example.fusion.CarbonFusionResearchRegistry
import com.example.fusion.CostGovernanceManager
import com.example.fusion.CostGovernanceSnapshot
import com.example.fusion.EngineControlOverrides
import com.example.fusion.EngineOperationalStatus
import com.example.fusion.EngineRuntimeStatus
import com.example.fusion.FrontierEngineCatalog
import com.example.fusion.ModelAccessVerificationMatrix
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.models.RankedModelItem
import com.example.orchestration.ActiveModelHealthManager
import com.example.orchestration.ActiveGenerationSnapshot
import com.example.orchestration.BackgroundGenerationRegistry
import com.example.orchestration.IntelligentRouter
import com.example.orchestration.QuotaManager
import com.example.orchestration.SuperMixedEngine
import com.example.providers.ChatTurn
import com.example.providers.ProviderManager
import com.example.quota.QuotaCooldownInfo
import com.example.quota.QuotaRecoveryManager
import com.example.network.LiveNetEngine
import com.example.network.LiveNetSource
import com.example.network.NetworkMonitor
import com.example.network.NetworkStatus
import com.example.repositories.AppPreferences
import com.example.repositories.AppPreferencesRepository
import com.example.repositories.ConversationRepository
import com.example.repositories.NetMode
import com.example.research.DriveFileEntry
import com.example.research.GitHubImportService
import com.example.research.GoogleDriveImportService
import com.example.security.SecureCredentialStore
import com.example.workspace.FrameworkTemplateRegistry
import com.example.workspace.ProjectVersionManager
import com.example.workspace.ProjectWorkspaceManager
import com.example.workspace.ProjectWorkspaceState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

data class StarterPromptCardData(
    val type: ProjectCreationType,
    val title: String,
    val subtitle: String,
    val prompt: String,
    val frameworkTarget: TargetFramework
)

data class ChatUiState(
    val activeConversationId: String? = null,
    val promptInput: String = "",
    val searchQuery: String = "",
    val attachedBitmap: Bitmap? = null,
    val attachedImageUri: String? = null,
    val attachedFiles: List<AttachedFileItem> = emptyList(),
    val isImportingGitHub: Boolean = false,
    val isGitHubTokenSaved: Boolean = false,
    val isDriveConnected: Boolean = false,
    val isLoadingDrive: Boolean = false,
    val driveFiles: List<DriveFileEntry> = emptyList(),
    val driveStatusMessage: String? = null,
    val activeStarterCard: StarterPromptCardData? = null,
    val isGenerating: Boolean = false,
    val activeRequestId: String? = null,
    val activeAssistantMessageId: String? = null,
    val taskState: TaskState = TaskState.DRAFT,
    val statusBanner: String? = null,
    val streamingText: String = "",
    val streamingThinkingText: String = "",
    val streamingModelLabel: String? = null,
    val activeFreeProviderCount: Int = 1,
    val selectedModelId: String = IntelligentRouter.SUPER_MIXED_ENGINE_ID,
    val thinkingMode: ThinkingMode = ThinkingMode.NORMAL,
    val thinkingLevelOverride: com.example.data.models.ThinkingLevelOption = com.example.data.models.ThinkingLevelOption.AUTO_3_GEAR,
    val powerStop: PowerStop = PowerStop.DEFAULT,
    val targetFramework: TargetFramework = TargetFramework.WEB_APP_GAME,
    val topRankedModels: List<RankedModelItem> = emptyList(),
    val isUnifiedEngineAvailable: Boolean = true,
    val executionSteps: List<ExecutionStepItem> = emptyList(),
    val activityEvents: List<ActivityEventItem> = emptyList(),
    val lookedThroughFiles: Int = 0,
    val editedFiles: Int = 0,
    val thinkingStartedAtMs: Long? = null,
    val thinkingCompletedDurationMs: Long? = null,
    val allModelsExhaustedRetryUntilMs: Long? = null,
    val errorBanner: String? = null,
    val engineRuntimeStatus: EngineRuntimeStatus = EngineRuntimeStatus(),
    val engineOverrides: EngineControlOverrides = EngineControlOverrides(),
    val lastTurnBackingModels: List<String> = emptyList(),
    val carbonFusionStatus: EngineOperationalStatus = EngineOperationalStatus.READY,
    val carbonFusionStatusDetail: String = "",
    val frontierAccessMatrices: List<ModelAccessVerificationMatrix> = emptyList(),
    val costGovernanceSnapshot: CostGovernanceSnapshot = CostGovernanceSnapshot(),
    val superMixExecutionState: SuperMixExecutionState = SuperMixExecutionState(),
    val activeFusedModels: List<FusedModelParticipant> = emptyList(),
    val networkStatus: NetworkStatus = NetworkStatus.ONLINE_WIFI,
    val netMode: NetMode = NetMode.AUTO,
    val isLiveNetFetching: Boolean = false,
    val liveNetStatusNote: String? = null,
    val sourcesByMessageId: Map<String, List<LiveNetSource>> = emptyMap(),
    val latencyByMessageId: Map<String, Long> = emptyMap(),
    val activeSkillPreset: com.example.ui.components.SkillPreset? = null,
    val ownerModels: List<com.example.fusion.OwnerModelDefinition> = emptyList(),
    val isOmniAutoMode: Boolean = false,
    val isDeepResearchEnabled: Boolean = false,
    val deepResearchProgress: com.example.research.DeepResearchProgress? = null,
    val deepResearchByMessageId: Map<String, com.example.research.DeepResearchReport> = emptyMap()
) {
    val importedContextAttachments: List<String>
        get() = attachedFiles.filter { it.state == AttachmentImportState.READY }.map { it.contextBlock }

    val importedAttachmentLabel: String?
        get() = when (val readyCount = attachedFiles.count { it.state == AttachmentImportState.READY }) {
            0 -> null
            1 -> attachedFiles.first { it.state == AttachmentImportState.READY }.displayName
            else -> "$readyCount attachments ready"
        }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(
    private val engine: SuperMixedEngine,
    private val conversationRepository: ConversationRepository,
    private val preferencesRepository: AppPreferencesRepository,
    private val providerManager: ProviderManager,
    private val quotaManager: QuotaManager? = null,
    private val performanceEvaluator: ModelPerformanceEvaluator? = null,
    private val quotaRecoveryManager: QuotaRecoveryManager? = null,
    private val workspaceManager: ProjectWorkspaceManager = ProjectWorkspaceManager(ProjectVersionManager(null)),
    private val gitHubImportService: GitHubImportService = GitHubImportService(),
    private val googleDriveImportService: GoogleDriveImportService = GoogleDriveImportService(),
    private val credentialStore: SecureCredentialStore? = null,
    private val costGovernanceManager: CostGovernanceManager? = null,
    private val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val generationRegistry: BackgroundGenerationRegistry = BackgroundGenerationRegistry(),
    private val geminiTestRunner: GeminiTestRunner? = null,
    private val networkMonitor: NetworkMonitor? = null,
    private val liveNetEngine: LiveNetEngine? = null,
    private val ownerModelVaultStore: com.example.fusion.OwnerModelVaultStore? = null,
    private val activeModelHealthManager: ActiveModelHealthManager? = null,
    private val modelCooldownRegistry: com.example.quota.ModelCooldownRegistry? = null,
    private val carbonImageRepository: com.example.multimodal.image.CarbonImageRepository? = null,
    private val carbonVideoRepository: com.example.multimodal.video.CarbonVideoRepository? = null,
    private val applicationContext: Context? = null,
    private val mediaJobDao: com.example.database.MediaJobDao? = null,
    private val videoHistoryDao: com.example.database.VideoHistoryDao? = null,
    private val deepResearchEngine: com.example.research.SuperMixedResearchEngine = com.example.research.SuperMixedResearchEngine()
) : ViewModel() {

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private val searchQueryFlow = MutableStateFlow("")
    private val activeConvIdFlow = MutableStateFlow<String?>(null)

    val preferences: StateFlow<AppPreferences> = preferencesRepository.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), AppPreferences())

    val providerTelemetry: StateFlow<com.example.providers.ProviderTelemetrySnapshot> =
        providerManager.smartGatewayAdapter?.telemetryFlow
            ?: MutableStateFlow(com.example.providers.ProviderTelemetrySnapshot())

    val conversations: StateFlow<List<ConversationEntity>> = searchQueryFlow
        .flatMapLatest { query ->
            conversationRepository.searchConversations(query).catch { err ->
                if (err is IllegalStateException && err.message?.contains("closed", ignoreCase = true) == true) {
                    emit(emptyList())
                } else {
                    throw err
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val messages: StateFlow<List<MessageEntity>> = activeConvIdFlow
        .flatMapLatest { convId ->
            if (convId == null) flowOf(emptyList())
            else conversationRepository.observeMessages(convId).catch { err ->
                if (err is IllegalStateException && err.message?.contains("closed", ignoreCase = true) == true) {
                    emit(emptyList())
                } else {
                    throw err
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val workspaceState: StateFlow<ProjectWorkspaceState> = workspaceManager.state

    val deferredTasks: StateFlow<List<DeferredTaskEntity>> =
        quotaRecoveryManager?.deferredTasks ?: MutableStateFlow(emptyList())

    val cooldowns: StateFlow<Map<com.example.models.HostingProvider, QuotaCooldownInfo>> =
        quotaRecoveryManager?.cooldowns ?: MutableStateFlow(emptyMap())

    private val _superMixExecutionState = MutableStateFlow(SuperMixExecutionState())
    val superMixExecutionState: StateFlow<SuperMixExecutionState> = _superMixExecutionState.asStateFlow()

    val qaRunState: StateFlow<GeminiQaRunState> =
        geminiTestRunner?.runState ?: MutableStateFlow(GeminiQaRunState())

    val savedQaReports: StateFlow<List<GeminiTestReportEntity>> = activeConvIdFlow
        .flatMapLatest { convId ->
            (geminiTestRunner?.observeSavedReports(convId) ?: flowOf(emptyList())).catch { err ->
                if (err is IllegalStateException && err.message?.contains("closed", ignoreCase = true) == true) {
                    emit(emptyList())
                } else {
                    throw err
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    private var generationJob: Job? = null
    private var lastDeletedSnapshot: Pair<ConversationEntity, List<MessageEntity>>? = null

    init {
        refreshActiveProviderCount()
        _uiState.update {
            it.copy(
                isGitHubTokenSaved = !credentialStore?.getGitHubToken().isNullOrBlank(),
                isDriveConnected = !credentialStore?.getGoogleDriveToken().isNullOrBlank()
            )
        }
        generationRegistry.getLatestActiveSnapshot()?.let { activeSnap ->
            rebindToSnapshot(activeSnap)
        }
        viewModelScope.launch {
            var lastGatewaySig: String? = null
            preferencesRepository.preferencesFlow.collect { prefs ->
                workspaceManager.switchTargetFramework(prefs.targetFramework, clearExistingArtifacts = false)
                _uiState.update { current ->
                    current.copy(
                        selectedModelId = prefs.selectedEngineId,
                        thinkingMode = prefs.defaultThinkingMode,
                        powerStop = prefs.defaultPowerStop,
                        targetFramework = prefs.targetFramework,
                        netMode = prefs.defaultNetMode
                    )
                }
                val sig = "${prefs.connectionMode.name}|${prefs.gatewayBaseUrl}"
                if (lastGatewaySig != null && lastGatewaySig != sig) {
                    refreshActiveProviderCount()
                }
                lastGatewaySig = sig
            }
        }
        providerManager.smartGatewayAdapter?.let { gw ->
            viewModelScope.launch {
                gw.verificationFlow.collect { vRes ->
                    if (vRes != null) {
                        refreshActiveProviderCount()
                    }
                }
            }
        }
        viewModelScope.launch {
            providerManager.configurationRevision.collect { rev ->
                if (rev > 0) {
                    refreshActiveProviderCount()
                }
            }
        }
        networkMonitor?.let { nm ->
            viewModelScope.launch {
                nm.status.collect { status ->
                    _uiState.update { it.copy(networkStatus = status) }
                }
            }
        }
        quotaRecoveryManager?.let { qrm ->
            viewModelScope.launch {
                qrm.isUnifiedEngineAvailable.collect { available ->
                    _uiState.update { it.copy(isUnifiedEngineAvailable = available) }
                    refreshRankedModels()
                    recomputeCarbonFusionStatus()
                }
            }
        }
        costGovernanceManager?.let { cgm ->
            viewModelScope.launch {
                cgm.snapshot.collect { snap ->
                    _uiState.update { it.copy(costGovernanceSnapshot = snap) }
                    recomputeCarbonFusionStatus()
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

    private fun rebindToSnapshot(snap: ActiveGenerationSnapshot) {
        activeConvIdFlow.value = snap.conversationId
        _superMixExecutionState.value = snap.superMixExecutionState
        _uiState.update {
            it.copy(
                activeConversationId = snap.conversationId,
                isGenerating = snap.isGenerating,
                activeRequestId = snap.requestId,
                activeAssistantMessageId = snap.assistantMessageId,
                taskState = snap.taskState,
                streamingText = snap.streamingText,
                streamingThinkingText = snap.streamingThinkingText,
                statusBanner = snap.statusBanner,
                streamingModelLabel = snap.streamingModelLabel,
                executionSteps = snap.executionSteps,
                activityEvents = snap.activityEvents,
                lookedThroughFiles = snap.lookedThroughFiles,
                editedFiles = snap.editedFiles,
                thinkingStartedAtMs = snap.thinkingStartedAtMs,
                thinkingCompletedDurationMs = snap.thinkingCompletedDurationMs,
                superMixExecutionState = snap.superMixExecutionState,
                activeFusedModels = snap.activeFusedModels.ifEmpty { it.activeFusedModels },
                errorBanner = null
            )
        }
    }

    fun refreshActiveProviderCount() {
        val configured = providerManager.getConfiguredProviders()
        quotaRecoveryManager?.recomputeUnifiedAvailability(configured)
        val count = configured.size
        val runtimeStatus = engine.computeRuntimeStatus()
        val fusedModels = buildActiveFusedParticipants(configured)
        _uiState.update {
            it.copy(
                activeFreeProviderCount = count,
                isUnifiedEngineAvailable = quotaRecoveryManager?.isUnifiedEngineAvailable?.value ?: (count > 0),
                engineRuntimeStatus = runtimeStatus,
                activeFusedModels = fusedModels
            )
        }
        recomputeCarbonFusionStatus()
        refreshRankedModels()
        val liveSelectableCount = _uiState.value.topRankedModels.count { it.isSelectable }
        com.example.diagnostics.ForensicErrorStore.updateRuntimeContext(activeModelCount = liveSelectableCount)
    }

    fun isProviderActiveOnGateway(provider: HostingProvider): Boolean =
        providerManager.isSmartGatewayActive() && providerManager.isProviderConfirmedOnGateway(provider)

    fun hasLocalByokKey(provider: HostingProvider): Boolean {
        val store = credentialStore ?: return false
        return if (provider == HostingProvider.GEMINI_PLATFORM_DIRECT || provider == HostingProvider.FIREBASE_AI_LOGIC) {
            !store.getApiKey(HostingProvider.GEMINI_PLATFORM_DIRECT).isNullOrBlank()
        } else {
            !store.getApiKey(provider).isNullOrBlank()
        }
    }

    /**
     * Saves a user-provided Google AI Studio Gemini API key from the inline Quick Unlock banner,
     * activates Direct Gemini REST models immediately, and returns the count of active selectable models.
     */
    fun saveQuickGeminiApiKey(rawKey: String): Int =
        saveSmartProviderKey(HostingProvider.GEMINI_PLATFORM_DIRECT, rawKey)

    /**
     * Saves a prefix-detected API key into encrypted storage for [provider], refreshes the
     * active model pool immediately, and returns the count of active selectable models.
     */
    fun saveSmartProviderKey(provider: HostingProvider, rawKey: String): Int {
        val clean = rawKey.trim()
        if (clean.isBlank()) return 0
        val store = credentialStore ?: return 0
        if (provider == HostingProvider.GEMINI_PLATFORM_DIRECT || provider == HostingProvider.FIREBASE_AI_LOGIC) {
            store.saveGeminiApiKey(clean)
        } else {
            store.saveApiKey(provider, clean)
        }
        providerManager.refreshConfigurationStates()
        refreshActiveProviderCount()
        val activeModels = _uiState.value.topRankedModels.count { it.isSelectable }
            .coerceAtLeast(if (_uiState.value.activeFreeProviderCount > 0) 1 else 0)
        _uiState.update { it.copy(errorBanner = null) }
        return activeModels
    }

    /**
     * Decrypts a `.smmvault` backup with [pin], restores all provider keys into encrypted storage,
     * and refreshes the live model pool immediately.
     */
    fun restoreEncryptedVault(vaultJson: String, pin: String): Result<Int> {
        val store = credentialStore
            ?: return Result.failure(IllegalStateException("Credential store unavailable."))
        return com.example.security.EncryptedKeyVaultManager.restoreIntoStore(store, vaultJson, pin)
            .onSuccess {
                providerManager.refreshConfigurationStates()
                refreshActiveProviderCount()
                _uiState.update { it.copy(errorBanner = null) }
            }
    }

    private fun recomputeCarbonFusionStatus(
        isGeneratingOverride: Boolean? = null,
        lastRunFailed: Boolean = false
    ) {
        val current = _uiState.value
        val generating = isGeneratingOverride ?: current.isGenerating
        val configuredFree = providerManager.getConfiguredProviders()
        val healthMap = quotaManager?.healthSnapshots?.value.orEmpty()
        val nowMs = System.currentTimeMillis()
        val healthyFreeCount = configuredFree.count { provider ->
            val snap = healthMap[provider]
            snap == null || (
                snap.cooldownUntilEpochMs <= nowMs &&
                    snap.status == com.example.models.ModelAvailabilityStatus.FREE_API_AVAILABLE
                )
        }
        val govSnap = costGovernanceManager?.snapshot?.value ?: current.costGovernanceSnapshot
        val paidAllowed = govSnap.policy.paidApiExecutionEnabled &&
            govSnap.policy.ownerApprovedPaidSession &&
            govSnap.policy.globalSpendLimitUsd > 0.0 &&
            govSnap.policy.sessionSpendLimitUsd > 0.0 &&
            !govSnap.isBudgetLockedOut

        val hasOpenAiKey = providerManager.getAdapter(HostingProvider.OPENAI_DIRECT)?.isConfigured() == true ||
            !credentialStore?.getApiKey(HostingProvider.OPENAI_DIRECT).isNullOrBlank()
        val hasGeminiPlatformKey = providerManager.getAdapter(HostingProvider.GEMINI_PLATFORM_DIRECT)?.isConfigured() == true ||
            !credentialStore?.getPaidGeminiKey().isNullOrBlank()
        val hasAnthropicKey = providerManager.getAdapter(HostingProvider.ANTHROPIC_DIRECT)?.isConfigured() == true ||
            !credentialStore?.getApiKey(HostingProvider.ANTHROPIC_DIRECT).isNullOrBlank()

        val geminiCarbonMatrix = CarbonFusionResearchRegistry.evaluateFrontierAccess(
            modelId = CarbonFusionResearchRegistry.GEMINI_4_CARBON_MODEL_ID,
            displayName = "Google Gemini 4 Carbon",
            provider = HostingProvider.GEMINI_PLATFORM_DIRECT,
            hasKey = hasGeminiPlatformKey,
            probeSucceeded = if (hasGeminiPlatformKey) null else false,
            probeHttpCode = null,
            lastInferenceOk = false,
            paidExecutionAllowed = paidAllowed
        )
        val astraMatrix = CarbonFusionResearchRegistry.evaluateFrontierAccess(
            modelId = CarbonFusionResearchRegistry.GPT_6_3_ASTRA_MODEL_ID,
            displayName = "OpenAI GPT-6.3 Astra",
            provider = HostingProvider.OPENAI_DIRECT,
            hasKey = hasOpenAiKey,
            probeSucceeded = if (hasOpenAiKey) null else false,
            probeHttpCode = null,
            lastInferenceOk = false,
            paidExecutionAllowed = paidAllowed
        )
        val neonMatrix = CarbonFusionResearchRegistry.evaluateFrontierAccess(
            modelId = CarbonFusionResearchRegistry.GEMINI_4_NEON_MODEL_ID,
            displayName = "Google Gemini 4 Neon",
            provider = HostingProvider.GEMINI_PLATFORM_DIRECT,
            hasKey = hasGeminiPlatformKey,
            probeSucceeded = if (hasGeminiPlatformKey) null else false,
            probeHttpCode = null,
            lastInferenceOk = false,
            paidExecutionAllowed = paidAllowed
        )
        val opusMatrix = CarbonFusionResearchRegistry.evaluateFrontierAccess(
            modelId = CarbonFusionResearchRegistry.CLAUDE_OPUS_5_5_MODEL_ID,
            displayName = "Anthropic Claude Opus 5.5",
            provider = HostingProvider.ANTHROPIC_DIRECT,
            hasKey = hasAnthropicKey,
            probeSucceeded = if (hasAnthropicKey) null else false,
            probeHttpCode = null,
            lastInferenceOk = false,
            paidExecutionAllowed = paidAllowed
        )

        val matrices = listOf(geminiCarbonMatrix, astraMatrix, neonMatrix, opusMatrix)
        val (overallStatus, overallDetail) = CarbonFusionResearchRegistry.computeCarbonFusionOverallStatus(
            freeHealthyProviderCount = healthyFreeCount,
            isGenerating = generating,
            lastRunFailed = lastRunFailed,
            geminiCarbonAccess = geminiCarbonMatrix,
            frontierMatrices = matrices
        )
        _uiState.update {
            it.copy(
                frontierAccessMatrices = matrices,
                carbonFusionStatus = overallStatus,
                carbonFusionStatusDetail = overallDetail
            )
        }
    }

    fun refreshRankedModels() {
        val configured = providerManager.getConfiguredProviders()
        val health = quotaManager?.healthSnapshots?.value.orEmpty()
        val ranked = performanceEvaluator?.getTopRankedIndividualModels(
            configuredProviders = configured,
            healthMap = health,
            limit = 50
        ) ?: run {
            val registryModels = engine.getRegistryModels()
                .filter { it.isStrictlyZeroCost && it.isPromotedStable && !it.isRetired }
                .sortedWith(
                    compareByDescending<com.example.models.ModelMetadata> {
                        it.hostingProvider in configured &&
                            it.availabilityStatus == com.example.models.ModelAvailabilityStatus.FREE_API_AVAILABLE
                    }.thenByDescending { it.capabilityProfile.weightedRankingScore }
                )
            registryModels.mapIndexed { idx, model ->
                RankedModelItem(
                    rank = idx + 1,
                    model = model,
                    weightedScore = model.capabilityProfile.weightedRankingScore,
                    availability = model.availabilityStatus.toModelAvailability(),
                    isSelectable = model.hostingProvider in configured &&
                        model.availabilityStatus == com.example.models.ModelAvailabilityStatus.FREE_API_AVAILABLE,
                    verifiedCapabilityCount = 0
                )
            }
        }
        val fusedModels = buildActiveFusedParticipants(configured)
        _uiState.update { it.copy(topRankedModels = ranked, activeFusedModels = fusedModels) }
    }

    private fun buildActiveFusedParticipants(
        configured: Set<HostingProvider> = providerManager.getConfiguredProviders()
    ): List<FusedModelParticipant> {
        val healthMap = quotaManager?.healthSnapshots?.value.orEmpty()
        val nowMs = System.currentTimeMillis()
        return engine.getRegistryModels()
            .filter { model ->
                model.isStrictlyZeroCost &&
                    model.isPromotedStable &&
                    !model.isRetired &&
                    model.hostingProvider in configured &&
                    model.availabilityStatus == ModelAvailabilityStatus.FREE_API_AVAILABLE &&
                    (healthMap[model.hostingProvider]?.cooldownUntilEpochMs ?: 0L) <= nowMs
            }
            .sortedByDescending { it.capabilityProfile.weightedRankingScore }
            .map { model ->
                FusedModelParticipant(
                    internalId = model.internalId,
                    modelName = model.modelName,
                    officialModelId = model.officialModelId,
                    providerDisplayName = model.hostingProvider.displayName,
                    providerShortBadge = shortProviderBadge(model.hostingProvider),
                    status = FusedModelRunStatus.ACTIVE
                )
            }
    }

    private fun shortProviderBadge(provider: HostingProvider): String = when (provider) {
        HostingProvider.FIREBASE_AI_LOGIC -> "GEMINI"
        HostingProvider.NVIDIA_NIM -> "NVIDIA"
        HostingProvider.OPENROUTER_FREE -> "OPENROUTER"
        HostingProvider.GROQ -> "GROQ"
        HostingProvider.MISTRAL_DIRECT -> "MISTRAL"
        HostingProvider.CEREBRAS -> "CEREBRAS"
        else -> provider.id.uppercase()
    }

    private fun updateSuperMixState(state: SuperMixExecutionState) {
        _superMixExecutionState.value = state
        _uiState.update { it.copy(superMixExecutionState = state) }
    }

    fun setOmniAutoMode(enabled: Boolean) {
        if (enabled) {
            activeModelHealthManager?.clearDegradedAndDead()
            modelCooldownRegistry?.clearAll()
        }
        _uiState.update { it.copy(isOmniAutoMode = enabled, errorBanner = null) }
    }

    fun setDeepResearchEnabled(enabled: Boolean) {
        _uiState.update { it.copy(isDeepResearchEnabled = enabled, errorBanner = null) }
    }

    fun toggleDeepResearch() {
        _uiState.update { it.copy(isDeepResearchEnabled = !it.isDeepResearchEnabled, errorBanner = null) }
    }

    fun setVoicePresetId(voiceId: String) {
        viewModelScope.launch {
            preferencesRepository.setVoicePresetId(voiceId)
        }
    }

    /**
     * Seamless multi-model failover turn from Live Voice / Camera / Screen Share modal.
     * Decodes any throttled 640px JPEG frame via BoundedBitmapDecoder and routes through
     * the active SUPER MIXED pool without hanging or dropping the frame.
     */
    fun sendLiveVoiceMultimodalTurn(prompt: String, frameJpegBase64: String?) {
        val cleaned = prompt.trim()
        if (cleaned.isEmpty()) return
        val hasFrame = !frameJpegBase64.isNullOrBlank()
        if (hasFrame) {
            val frameBitmap = com.example.voice.LiveFrameEncoder.decodeJpegBase64ToBitmap(frameJpegBase64)
            if (frameBitmap != null) {
                attachCapturedBitmap(frameBitmap)
            }
        }
        val currentState = _uiState.value
        val availableModels = currentState.topRankedModels.map { it.model }
            .ifEmpty { com.example.research.UnifiedActiveModelRouter.defaultCatalog() }
        val configuredVisionId = com.example.research.UnifiedActiveModelRouter
            .selectDefaultVisionModel(availableModels = availableModels)
            ?.internalId
        val route = com.example.research.UnifiedActiveModelRouter.resolveRoute(
            selectedModelId = currentState.selectedModelId,
            mode = if (hasFrame) {
                com.example.research.LiveInteractionMode.SCREEN_VIEW
            } else {
                com.example.research.LiveInteractionMode.VOICE
            },
            requiresVisionFrame = hasFrame,
            configuredVisionFallbackId = configuredVisionId,
            availableModels = availableModels
        )
        updatePromptInput(cleaned)
        sendPrompt(
            overridePrompt = cleaned,
            forcedEngineId = if (route.usedVisionFallback) route.effectiveEngineId else null
        )
    }

    fun selectModelOrUnifiedEngine(modelId: String) {
        if (com.example.fusion.FrontierEngineCatalog.isCompoundEngineId(modelId)) {
            activeModelHealthManager?.clearDegradedAndDead()
            modelCooldownRegistry?.clearAll()
        } else {
            activeModelHealthManager?.clearModelHealth(modelId)
            modelCooldownRegistry?.clearModel(modelId)
        }
        refreshActiveProviderCount()
        _uiState.update {
            it.copy(
                selectedModelId = modelId,
                isOmniAutoMode = modelId == "carbon_fusion_omni_auto",
                errorBanner = null,
                allModelsExhaustedRetryUntilMs = null
            )
        }
        viewModelScope.launch {
            preferencesRepository.setSelectedEngineId(modelId)
        }
    }

    fun selectThinkingMode(mode: ThinkingMode) {
        _uiState.update { it.copy(thinkingMode = mode) }
        viewModelScope.launch {
            preferencesRepository.setDefaultThinkingMode(mode)
        }
    }

    fun selectPowerStop(stop: PowerStop) {
        _uiState.update { it.copy(powerStop = stop) }
        viewModelScope.launch {
            preferencesRepository.setDefaultPowerStop(stop)
        }
    }

    fun toggleEngineModule(moduleId: String) {
        _uiState.update { current ->
            val disabled = current.engineOverrides.disabledModuleIds.toMutableSet()
            if (!disabled.add(moduleId)) {
                disabled.remove(moduleId)
            }
            current.copy(
                engineOverrides = current.engineOverrides.copy(disabledModuleIds = disabled)
            )
        }
    }

    fun setAstraPersistentMode(enabled: Boolean) {
        _uiState.update { current ->
            current.copy(
                engineOverrides = current.engineOverrides.copy(astraPersistentMode = enabled)
            )
        }
    }

    fun setUseMaxEffortCeiling(enabled: Boolean) {
        _uiState.update { current ->
            current.copy(
                engineOverrides = current.engineOverrides.copy(useMaxEffortCeiling = enabled)
            )
        }
    }

    fun selectProjectStarter(type: ProjectCreationType) {
        val card = when (type) {
            ProjectCreationType.ANDROID_APP -> StarterPromptCardData(
                type = ProjectCreationType.ANDROID_APP,
                title = "Build an Android app",
                subtitle = "Native Kotlin + Jetpack Compose Material 3 project with manifest, screen state & build validation.",
                prompt = "Build a complete native Android Kotlin + Jetpack Compose app with Material 3 UI, navigation, and clean MVVM state for ",
                frameworkTarget = TargetFramework.ANDROID
            )
            ProjectCreationType.GAME -> StarterPromptCardData(
                type = ProjectCreationType.GAME,
                title = "Create a game",
                subtitle = "Interactive HTML5 Canvas / JavaScript game with game loop, controls, score & instant Live Preview.",
                prompt = "Create a complete interactive 2D HTML5 Canvas game with responsive touch controls, HUD score, audio cues, and restart loop for ",
                frameworkTarget = TargetFramework.WEB_APP_GAME
            )
        }
        _uiState.update {
            it.copy(
                activeStarterCard = card,
                promptInput = card.prompt,
                errorBanner = null
            )
        }
    }

    fun selectStarterChip(title: String, prompt: String) {
        val inferredType = if ("game" in title.lowercase()) {
            ProjectCreationType.GAME
        } else {
            ProjectCreationType.ANDROID_APP
        }
        val card = StarterPromptCardData(
            type = inferredType,
            title = title,
            subtitle = if (inferredType == ProjectCreationType.GAME) {
                "Interactive HTML5 Canvas / JS game with responsive touch controls & Live Preview."
            } else {
                "Native Android Kotlin + Jetpack Compose Material 3 app structure."
            },
            prompt = prompt,
            frameworkTarget = if (inferredType == ProjectCreationType.GAME) TargetFramework.WEB_APP_GAME else TargetFramework.ANDROID
        )
        _uiState.update {
            it.copy(
                activeStarterCard = card,
                promptInput = prompt,
                errorBanner = null
            )
        }
    }

    fun dismissStarterCard() {
        _uiState.update { it.copy(activeStarterCard = null) }
    }

    fun updatePromptInput(value: String) {
        _uiState.update { it.copy(promptInput = value, errorBanner = null) }
    }

    fun updateSearchQuery(query: String) {
        searchQueryFlow.value = query
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun attachImageFromUri(context: Context, uri: Uri) {
        viewModelScope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                decodeScaledBitmap(context, uri, maxDim = 1024)
            }
            if (bitmap != null) {
                val name = resolveDisplayName(context, uri) ?: "selected_image.jpg"
                val imgItem = AttachedFileItem(
                    id = UUID.randomUUID().toString(),
                    displayName = name,
                    source = AttachmentSource.CAMERA,
                    mimeType = context.contentResolver.getType(uri) ?: "image/jpeg",
                    sizeBytes = resolveFileSize(context, uri),
                    state = AttachmentImportState.READY,
                    contentPreview = "${bitmap.width}x${bitmap.height} image attached",
                    contextBlock = ""
                )
                _uiState.update { current ->
                    val filtered = current.attachedFiles.filterNot { it.source == AttachmentSource.CAMERA }
                    current.copy(
                        attachedBitmap = bitmap,
                        attachedImageUri = uri.toString(),
                        attachedFiles = filtered + imgItem,
                        errorBanner = null
                    )
                }
            } else {
                _uiState.update {
                    it.copy(errorBanner = "Unable to decode selected image.")
                }
            }
        }
    }

    fun attachCapturedBitmap(bitmap: Bitmap?) {
        if (bitmap == null) return
        val imgItem = AttachedFileItem(
            id = UUID.randomUUID().toString(),
            displayName = "camera_capture.jpg",
            source = AttachmentSource.CAMERA,
            mimeType = "image/jpeg",
            sizeBytes = bitmap.allocationByteCount.toLong(),
            state = AttachmentImportState.READY,
            contentPreview = "${bitmap.width}x${bitmap.height} photo",
            contextBlock = ""
        )
        _uiState.update { current ->
            val filtered = current.attachedFiles.filterNot { it.source == AttachmentSource.CAMERA }
            current.copy(
                attachedBitmap = bitmap,
                attachedImageUri = "camera_capture",
                attachedFiles = filtered + imgItem,
                errorBanner = null
            )
        }
    }

    fun attachLocalFile(context: Context, uri: Uri) {
        viewModelScope.launch {
            val mime = context.contentResolver.getType(uri).orEmpty().ifBlank { "text/plain" }
            if (mime.startsWith("image/")) {
                attachImageFromUri(context, uri)
                return@launch
            }
            val validationResult = withContext(Dispatchers.IO) {
                runCatching {
                    val displayName = resolveDisplayName(context, uri) ?: "uploaded_file.txt"
                    val ext = displayName.substringAfterLast('.', "").lowercase()
                    if (ext in BLOCKED_ATTACHMENT_EXTENSIONS) {
                        error("Blocked unsafe binary/executable file '$displayName'.")
                    }
                    val reportedSize = resolveFileSize(context, uri)
                    if (reportedSize > MAX_UPLOAD_BYTES) {
                        error("File '$displayName' (${reportedSize / 1024} KB) exceeds the 2 MB upload limit.")
                    }
                    val bytes = context.contentResolver.openInputStream(uri)?.use { stream ->
                        stream.readBytes()
                    } ?: ByteArray(0)
                    if (bytes.isEmpty()) {
                        error("Selected file '$displayName' is empty.")
                    }
                    if (bytes.size > MAX_UPLOAD_BYTES) {
                        error("File '$displayName' exceeds the 2 MB upload limit.")
                    }
                    if (bytes.any { it == 0.toByte() }) {
                        error("Selected file '$displayName' appears to be a corrupted or binary archive.")
                    }
                    val text = String(bytes, Charsets.UTF_8)
                    val clipped = if (text.length > 24_000) text.take(24_000) + "\n...(truncated)" else text
                    Triple(displayName, bytes.size.toLong(), clipped)
                }
            }
            validationResult.fold(
                onSuccess = { (name, size, text) ->
                    val alreadyAttached = _uiState.value.attachedFiles.any {
                        it.displayName == name && it.source == AttachmentSource.LOCAL_FILE && it.sizeBytes == size
                    }
                    if (alreadyAttached) {
                        _uiState.update { it.copy(errorBanner = "Duplicate attachment skipped: '$name' is already attached.") }
                        return@fold
                    }
                    val block = "[ATTACHED FILE: $name]\n```\n$text\n```"
                    val item = AttachedFileItem(
                        id = UUID.randomUUID().toString(),
                        displayName = name,
                        source = AttachmentSource.LOCAL_FILE,
                        mimeType = mime,
                        sizeBytes = size,
                        state = AttachmentImportState.READY,
                        contentPreview = text.take(120),
                        contextBlock = block
                    )
                    _uiState.update { current ->
                        current.copy(
                            attachedFiles = current.attachedFiles + item,
                            lookedThroughFiles = current.lookedThroughFiles + 1,
                            errorBanner = null
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update { it.copy(errorBanner = err.localizedMessage ?: "Failed to read file.") }
                }
            )
        }
    }

    fun importFromGitHubRepo(
        rawUrlOrSlug: String,
        tokenOverride: String? = null,
        saveTokenToKeystore: Boolean = false
    ) {
        if (rawUrlOrSlug.isBlank()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isImportingGitHub = true, errorBanner = null) }
            val explicitToken = tokenOverride?.trim()?.takeIf { it.isNotBlank() }
            if (saveTokenToKeystore && explicitToken != null) {
                credentialStore?.saveGitHubToken(explicitToken)
            }
            val effectiveToken = explicitToken ?: credentialStore?.getGitHubToken()
            val result = gitHubImportService.importPublicRepository(rawUrlOrSlug, effectiveToken)
            result.fold(
                onSuccess = { summary ->
                    val name = "GitHub: ${summary.owner}/${summary.repo}"
                    val alreadyExists = _uiState.value.attachedFiles.any {
                        it.source == AttachmentSource.GITHUB_REPO && it.displayName == name
                    }
                    val item = AttachedFileItem(
                        id = UUID.randomUUID().toString(),
                        displayName = name,
                        source = AttachmentSource.GITHUB_REPO,
                        mimeType = "text/plain",
                        sizeBytes = summary.totalBytesRead.coerceAtLeast(summary.contextPromptText.length.toLong()),
                        state = AttachmentImportState.READY,
                        contentPreview = summary.description.ifBlank { "${summary.topLevelFiles.size} top-level entries" },
                        contextBlock = summary.contextPromptText
                    )
                    _uiState.update { current ->
                        val updatedFiles = if (alreadyExists) {
                            current.attachedFiles.map { if (it.displayName == name && it.source == AttachmentSource.GITHUB_REPO) item else it }
                        } else {
                            current.attachedFiles + item
                        }
                        current.copy(
                            isImportingGitHub = false,
                            isGitHubTokenSaved = !credentialStore?.getGitHubToken().isNullOrBlank(),
                            attachedFiles = updatedFiles,
                            lookedThroughFiles = current.lookedThroughFiles + summary.topLevelFiles.size.coerceAtLeast(1)
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isImportingGitHub = false,
                            isGitHubTokenSaved = !credentialStore?.getGitHubToken().isNullOrBlank(),
                            errorBanner = err.localizedMessage ?: "Failed to import GitHub repository."
                        )
                    }
                }
            )
        }
    }

    fun clearGitHubToken() {
        credentialStore?.clearGitHubToken()
        _uiState.update { it.copy(isGitHubTokenSaved = false) }
    }

    fun connectAndListDriveFiles(accessTokenOverride: String? = null) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingDrive = true, driveStatusMessage = null, errorBanner = null) }
            val provided = accessTokenOverride?.trim()?.takeIf { it.isNotBlank() }
            if (provided != null) {
                credentialStore?.saveGoogleDriveToken(provided)
            }
            val token = provided ?: credentialStore?.getGoogleDriveToken().orEmpty()
            val result = googleDriveImportService.listRecentFiles(token)
            result.fold(
                onSuccess = { entries ->
                    _uiState.update {
                        it.copy(
                            isLoadingDrive = false,
                            isDriveConnected = true,
                            driveFiles = entries,
                            driveStatusMessage = if (entries.isEmpty()) "Connected to Google Drive (no non-folder files found)." else "Loaded ${entries.size} Drive file(s)."
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isLoadingDrive = false,
                            isDriveConnected = token.isNotBlank() && !(err.localizedMessage ?: "").contains("401"),
                            driveStatusMessage = err.localizedMessage ?: "Google Drive authorization required."
                        )
                    }
                }
            )
        }
    }

    fun importDriveFile(entry: DriveFileEntry) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingDrive = true, driveStatusMessage = "Importing ${entry.name}...") }
            val token = credentialStore?.getGoogleDriveToken().orEmpty()
            val result = googleDriveImportService.importFile(token, entry)
            result.fold(
                onSuccess = { imported ->
                    val alreadyExists = _uiState.value.attachedFiles.any {
                        it.source == AttachmentSource.GOOGLE_DRIVE && it.displayName == imported.fileName
                    }
                    if (alreadyExists) {
                        _uiState.update {
                            it.copy(
                                isLoadingDrive = false,
                                driveStatusMessage = "Duplicate skipped: '${imported.fileName}' is already attached."
                            )
                        }
                        return@fold
                    }
                    val item = AttachedFileItem(
                        id = UUID.randomUUID().toString(),
                        displayName = imported.fileName,
                        source = AttachmentSource.GOOGLE_DRIVE,
                        mimeType = imported.mimeType,
                        sizeBytes = imported.sizeBytes,
                        state = AttachmentImportState.READY,
                        contentPreview = imported.content.take(120),
                        contextBlock = imported.contextPromptText
                    )
                    _uiState.update { current ->
                        current.copy(
                            isLoadingDrive = false,
                            attachedFiles = current.attachedFiles + item,
                            lookedThroughFiles = current.lookedThroughFiles + 1,
                            driveStatusMessage = "Attached '${imported.fileName}' from Google Drive."
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isLoadingDrive = false,
                            driveStatusMessage = err.localizedMessage ?: "Failed to import '${entry.name}'."
                        )
                    }
                }
            )
        }
    }

    fun disconnectGoogleDrive() {
        credentialStore?.clearGoogleDriveToken()
        _uiState.update {
            it.copy(
                isDriveConnected = false,
                driveFiles = emptyList(),
                driveStatusMessage = "Disconnected Google Drive OAuth token."
            )
        }
    }

    fun removeAttachedFile(attachmentId: String) {
        _uiState.update { current ->
            val target = current.attachedFiles.find { it.id == attachmentId }
            val remaining = current.attachedFiles.filterNot { it.id == attachmentId }
            val clearImg = target?.source == AttachmentSource.CAMERA
            current.copy(
                attachedFiles = remaining,
                attachedBitmap = if (clearImg) null else current.attachedBitmap,
                attachedImageUri = if (clearImg) null else current.attachedImageUri
            )
        }
    }

    fun clearAttachedImage() {
        _uiState.update { current ->
            current.copy(
                attachedBitmap = null,
                attachedImageUri = null,
                attachedFiles = current.attachedFiles.filterNot { it.source == AttachmentSource.CAMERA }
            )
        }
    }

    fun clearImportedAttachments() {
        _uiState.update {
            it.copy(
                attachedFiles = it.attachedFiles.filter { f -> f.source == AttachmentSource.CAMERA }
            )
        }
    }

    fun clearExhaustionCountdown() {
        _uiState.update { it.copy(allModelsExhaustedRetryUntilMs = null) }
    }

    fun startNewConversation() {
        // Detach UI to a clean draft without cancelling any background generations in other threads.
        activeConvIdFlow.value = null
        viewModelScope.launch {
            workspaceManager.loadForConversation(null)
        }
        val resetMix = SuperMixExecutionState()
        _superMixExecutionState.value = resetMix
        _uiState.update {
            it.copy(
                activeConversationId = null,
                isGenerating = false,
                activeRequestId = null,
                activeAssistantMessageId = null,
                attachedBitmap = null,
                attachedImageUri = null,
                attachedFiles = emptyList(),
                activeStarterCard = null,
                taskState = TaskState.DRAFT,
                streamingText = "",
                streamingThinkingText = "",
                statusBanner = null,
                streamingModelLabel = null,
                executionSteps = emptyList(),
                activityEvents = emptyList(),
                lookedThroughFiles = 0,
                editedFiles = 0,
                thinkingStartedAtMs = null,
                thinkingCompletedDurationMs = null,
                errorBanner = null,
                superMixExecutionState = resetMix
            )
        }
    }

    fun selectConversation(conversationId: String) {
        activeConvIdFlow.value = conversationId
        val activeSnap = generationRegistry.getSnapshot(conversationId)
        if (activeSnap != null && activeSnap.isGenerating) {
            rebindToSnapshot(activeSnap)
            viewModelScope.launch {
                if (workspaceState.value.conversationId != conversationId) {
                    val existingMsgs = conversationRepository.getMessagesOnce(conversationId)
                    val latestCompleted = existingMsgs.lastOrNull { it.role == "assistant" && !it.isError && it.terminalState != "IN_PROGRESS" }
                    workspaceManager.loadForConversation(conversationId, latestCompleted?.content)
                }
            }
            return
        }

        viewModelScope.launch {
            val existingMsgs = conversationRepository.getMessagesOnce(conversationId)
            val latestAssistant = existingMsgs.lastOrNull { it.role == "assistant" }
            workspaceManager.loadForConversation(conversationId, latestAssistant?.takeIf { !it.isError }?.content)
            val restoredSteps = ConversationRepository.decodeStepsJson(latestAssistant?.stepsJson)
            val restoredActivity = ConversationRepository.decodeActivityEventsJson(latestAssistant?.activityEventsJson)
            val restoredTaskState = when (latestAssistant?.terminalState) {
                "IN_PROGRESS" -> TaskState.RUNNING
                null -> if (latestAssistant != null) {
                    if (latestAssistant.isError) TaskState.FAILED else TaskState.COMPLETED
                } else {
                    TaskState.DRAFT
                }
                else -> runCatching { TaskState.valueOf(latestAssistant.terminalState) }
                    .getOrElse { if (latestAssistant.isError) TaskState.FAILED else TaskState.COMPLETED }
            }
            _uiState.update {
                it.copy(
                    isGenerating = false,
                    activeRequestId = null,
                    activeAssistantMessageId = null,
                    executionSteps = restoredSteps,
                    activityEvents = restoredActivity,
                    taskState = restoredTaskState,
                    thinkingCompletedDurationMs = latestAssistant?.latencyMs
                )
            }
        }
        val resetMix = SuperMixExecutionState()
        _superMixExecutionState.value = resetMix
        _uiState.update {
            it.copy(
                activeConversationId = conversationId,
                isGenerating = false,
                activeRequestId = null,
                activeAssistantMessageId = null,
                streamingText = "",
                streamingThinkingText = "",
                statusBanner = null,
                streamingModelLabel = null,
                executionSteps = emptyList(),
                activityEvents = emptyList(),
                taskState = TaskState.DRAFT,
                thinkingStartedAtMs = null,
                thinkingCompletedDurationMs = null,
                errorBanner = null,
                superMixExecutionState = resetMix
            )
        }
    }

    fun deleteConversation(conversationId: String) {
        viewModelScope.launch {
            deleteConversationWithUndo(conversationId)
        }
    }

    suspend fun deleteConversationWithUndo(conversationId: String): ConversationEntity? {
        val snapshot = conversationRepository.getConversationSnapshot(conversationId) ?: return null
        lastDeletedSnapshot = snapshot
        generationRegistry.cancel(conversationId)
        if (_uiState.value.activeConversationId == conversationId) {
            startNewConversation()
        }
        conversationRepository.deleteConversation(conversationId)
        return snapshot.first
    }

    fun undoLastDeletedConversation() {
        val snapshot = lastDeletedSnapshot ?: return
        lastDeletedSnapshot = null
        viewModelScope.launch {
            conversationRepository.restoreConversationSnapshot(snapshot.first, snapshot.second)
        }
    }

    fun clearActiveConversation() {
        val convId = _uiState.value.activeConversationId ?: return
        stopGeneration()
        viewModelScope.launch {
            conversationRepository.clearConversationMessages(convId)
            workspaceManager.loadForConversation(convId, null)
        }
    }

    fun selectWorkspaceFile(path: String) {
        workspaceManager.selectFile(path)
    }

    fun updateWorkspaceFileContent(path: String, newContent: String) {
        workspaceManager.updateFileContent(path, newContent)
    }

    fun refreshPreview() {
        workspaceManager.triggerRefresh()
    }

    fun reportPreviewConsoleError(errorMsg: String) {
        workspaceManager.recordRuntimeError(errorMsg)
    }

    fun clearPreviewConsoleErrors() {
        workspaceManager.clearRuntimeErrors()
    }

    fun rollbackWorkspaceVersion(versionId: String) {
        workspaceManager.rollbackToVersion(versionId)
    }

    fun autoFixPreviewError() {
        val ws = workspaceState.value
        val errors = ws.runtimeConsoleErrors
        val validationErrors = ws.codeValidation?.errors.orEmpty()
        val combined = (errors + validationErrors).distinct()
        if (combined.isEmpty()) return

        // Identify only the failing file so we send minimal context + exact stack trace
        val failingFile = ws.files.firstOrNull { file ->
            combined.any { err -> err.contains(file.path, ignoreCase = true) }
        } ?: ws.files.firstOrNull { it.path == ws.selectedFilePath }
            ?: ws.files.firstOrNull { it.language.lowercase() in setOf("js", "javascript", "html", "htm") }

        val fixPrompt = buildString {
            appendLine("Fix the following live preview runtime / validation error(s).")
            appendLine("ERRORS:")
            combined.forEach { appendLine("- $it") }
            if (failingFile != null) {
                appendLine()
                appendLine("FAILING FILE ONLY (${failingFile.path}):")
                appendLine("```${failingFile.language}")
                appendLine("// ${failingFile.path}")
                appendLine(failingFile.content.take(12_000))
                appendLine("```")
                appendLine()
                appendLine("Return ONLY a minimal surgical patch using:")
                appendLine("// ${failingFile.path}")
                appendLine("<<<<<<< SEARCH")
                appendLine("...exact broken lines...")
                appendLine("=======")
                appendLine("...fixed lines...")
                appendLine(">>>>>>> REPLACE")
            } else if (!ws.previewHtml.isNullOrBlank()) {
                appendLine()
                appendLine("FAILING HTML PREVIEW:")
                appendLine("```html")
                appendLine(ws.previewHtml.take(12_000))
                appendLine("```")
                appendLine("Return a minimal surgical SEARCH/REPLACE patch or corrected index.html.")
            }
        }
        sendPrompt(overridePrompt = fixPrompt)
    }

    fun selectSkillPreset(preset: com.example.ui.components.SkillPreset?) {
        _uiState.update { current ->
            val next = if (current.activeSkillPreset == preset) null else preset
            current.copy(activeSkillPreset = next)
        }
    }

    fun setSystemInstructions(instructions: String) {
        viewModelScope.launch {
            preferencesRepository.setSystemInstructions(instructions)
        }
    }

    fun setStudioTemperature(temperature: Double) {
        viewModelScope.launch {
            preferencesRepository.setStudioTemperature(temperature)
        }
    }

    fun setStudioMaxOutputTokens(maxTokens: Int) {
        viewModelScope.launch {
            preferencesRepository.setStudioMaxOutputTokens(maxTokens)
        }
    }

    fun setStudioReasoningEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setStudioReasoningEnabled(enabled)
        }
    }

    fun setStudioJsonOutputMode(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setStudioJsonOutputMode(enabled)
        }
    }

    fun setGeminiSafetyThreshold(thresholdRaw: String) {
        viewModelScope.launch {
            preferencesRepository.setGeminiSafetyThreshold(thresholdRaw)
        }
    }

    fun dismissGatewayFallbackBanner() {
        providerManager.smartGatewayAdapter?.clearFallbackBanner()
    }

    fun selectThinkingLevelOverride(option: com.example.data.models.ThinkingLevelOption) {
        _uiState.update {
            it.copy(
                thinkingLevelOverride = option,
                thinkingMode = option.thinkingMode,
                powerStop = option.powerStop
            )
        }
    }

    fun animateInlineImageToVideo(
        imagePath: String,
        prompt: String,
        aspectRatio: String = "16:9"
    ) {
        val cleanPrompt = prompt.trim().ifBlank { "Animate scene smoothly with cinematic motion" }
        sendPrompt(
            overridePrompt = "Animate this image into a video: $cleanPrompt",
            skipUserMessageInsert = false,
            forcedInlineReferenceImagePath = imagePath,
            forcedAspectRatio = aspectRatio,
            forcedExecutionMode = com.example.orchestration.ExecutionMode.INLINE_VIDEO_GEN
        )
    }

    fun sendPrompt(
        overridePrompt: String? = null,
        skipUserMessageInsert: Boolean = false,
        forcedInlineReferenceImagePath: String? = null,
        forcedAspectRatio: String? = null,
        forcedExecutionMode: com.example.orchestration.ExecutionMode? = null,
        forcedEngineId: String? = null
    ) {
        val currentState = _uiState.value
        if (currentState.isGenerating) return

        val text = (overridePrompt ?: currentState.promptInput).trim()
        val attachedBitmap = currentState.attachedBitmap
        val attachedUri = currentState.attachedImageUri
        val importedBlocks = currentState.importedContextAttachments
        if (text.isEmpty() && attachedBitmap == null && importedBlocks.isEmpty()) return

        if (networkMonitor != null && !networkMonitor.isCurrentlyOnline()) {
            _uiState.update {
                it.copy(
                    errorBanner = "Offline Mode — connect to Wi-Fi or cellular to run AI models. Local history, preview, and Settings remain available."
                )
            }
            return
        }

        val basePrompt = text.ifEmpty { "Please analyze the attached file(s) / image in detail." }
        val contextPrefix = if (importedBlocks.isNotEmpty()) {
            importedBlocks.joinToString("\n\n") + "\n\n"
        } else ""
        val effectivePromptForEngine = "$contextPrefix$basePrompt"
        val requestId = UUID.randomUUID().toString()
        val startElapsedMs = monotonicNowMs()
        val initialLookedThrough = workspaceState.value.files.size + importedBlocks.size

        if (overridePrompt == null) {
            _uiState.update {
                it.copy(
                    promptInput = "",
                    attachedBitmap = null,
                    attachedImageUri = null,
                    attachedFiles = emptyList(),
                    activeStarterCard = null
                )
            }
        }

        val activeEngineId = forcedEngineId?.takeIf { it.isNotBlank() } ?: currentState.selectedModelId
        val isCompoundSelected = FrontierEngineCatalog.isCompoundEngineId(activeEngineId)
        val pinnedEngineLabel = if (isCompoundSelected) {
            FrontierEngineCatalog.displayLabelFor(activeEngineId)
        } else {
            currentState.topRankedModels.find { it.model.internalId == activeEngineId }?.model?.modelName
                ?: activeEngineId
        }
        val initialParticipants = if (isCompoundSelected) buildActiveFusedParticipants() else emptyList()
        val initialSuperMixState = SuperMixExecutionState(
            isRunning = true,
            activeEngineName = pinnedEngineLabel,
            fusedModelNames = initialParticipants.map { it.modelName },
            participants = initialParticipants,
            completedProposers = 0,
            totalProposers = initialParticipants.size,
            currentStage = SuperMixStage.INITIALIZING,
            progressPercent = 5,
            elapsedMillis = 0L,
            remainingStepsSummary = if (isCompoundSelected) {
                "Initializing ${initialParticipants.size.coerceAtLeast(1)} active free model(s)..."
            } else {
                "Initializing $pinnedEngineLabel..."
            }
        )

        generationJob = appScope.launch {
            val selfJob = coroutineContext[Job]
            _superMixExecutionState.value = initialSuperMixState
            _uiState.update {
                it.copy(
                    isGenerating = true,
                    activeRequestId = requestId,
                    activeAssistantMessageId = null,
                    taskState = TaskState.QUEUED,
                    streamingText = "",
                    streamingThinkingText = "",
                    statusBanner = initialSuperMixState.remainingStepsSummary,
                    streamingModelLabel = pinnedEngineLabel,
                    executionSteps = emptyList(),
                    activityEvents = emptyList(),
                    lookedThroughFiles = initialLookedThrough,
                    editedFiles = 0,
                    thinkingStartedAtMs = startElapsedMs,
                    thinkingCompletedDurationMs = null,
                    allModelsExhaustedRetryUntilMs = null,
                    errorBanner = null,
                    carbonFusionStatus = EngineOperationalStatus.RUNNING,
                    carbonFusionStatusDetail = "Carbon Fusion orchestration actively running.",
                    activeFusedModels = if (initialParticipants.isNotEmpty()) initialParticipants else it.activeFusedModels,
                    superMixExecutionState = initialSuperMixState
                )
            }

            val prefs = preferences.value
            val activeThinking = currentState.thinkingMode
            val activePower = currentState.powerStop
            val activeFramework = currentState.targetFramework

            var resolvedConvId: String? = null
            var assistantMessageId: String? = null
            var assistantCreatedAt = 0L

            val snapshotLock = Any()
            var latestStreamText = ""
            var latestThinkingText = ""
            var latestModelLabel = pinnedEngineLabel
            var latestSteps = emptyList<ExecutionStepItem>()
            var latestActivity = emptyList<ActivityEventItem>()
            var isDirtyForDb = false
            val isFinished = java.util.concurrent.atomic.AtomicBoolean(false)

            var tickerJob: Job? = null

            fun isViewingThisConversation(): Boolean =
                resolvedConvId != null && activeConvIdFlow.value == resolvedConvId

            try {
                val convId = withContext(NonCancellable) {
                    val cId = currentState.activeConversationId
                        ?: conversationRepository.createConversation(basePrompt).id.also { newId ->
                            if (activeConvIdFlow.value == null) {
                                activeConvIdFlow.value = newId
                                _uiState.update { it.copy(activeConversationId = newId) }
                            }
                        }
                    resolvedConvId = cId

                    val priorMessages = conversationRepository.getMessagesOnce(cId)
                    val historyTurns = priorMessages
                        .filter { !it.isError && it.content.isNotBlank() && it.terminalState != "IN_PROGRESS" }
                        .map { ChatTurn(role = it.role, text = it.content) }
                    val recentContextPairs = priorMessages
                        .filter { !it.isError && it.content.isNotBlank() && it.terminalState != "IN_PROGRESS" }
                        .takeLast(6)
                        .map { it.role to it.content }
                    val priorInlineImagePath = priorMessages
                        .asReversed()
                        .firstNotNullOfOrNull { msg ->
                            com.example.multimodal.InlineMediaArtifactCodec
                                .decodeMediaArtifacts(msg.artifactsJson)
                                .lastOrNull {
                                    it.kind == com.example.multimodal.InlineMediaKind.IMAGE &&
                                        java.io.File(it.filePath).exists()
                                }
                                ?.filePath
                        }

                    val lastUserTimestamp = if (skipUserMessageInsert) {
                        priorMessages.lastOrNull { it.role == "user" }?.timestamp ?: System.currentTimeMillis()
                    } else {
                        conversationRepository.appendMessage(
                            conversationId = cId,
                            role = "user",
                            content = basePrompt,
                            attachmentUri = attachedUri
                        ).timestamp
                    }

                    val aId = UUID.randomUUID().toString()
                    val aCreatedAt = maxOf(System.currentTimeMillis(), lastUserTimestamp + 1L)
                    assistantMessageId = aId
                    assistantCreatedAt = aCreatedAt

                    conversationRepository.upsertAssistantProgress(
                        conversationId = cId,
                        messageId = aId,
                        createdAtTimestamp = aCreatedAt,
                        content = "",
                        taskCategory = null,
                        routingSummary = initialSuperMixState.remainingStepsSummary,
                        latencyMs = 0L,
                        isError = false,
                        thinkingMode = activeThinking.displayName,
                        modelDisplayName = pinnedEngineLabel,
                        terminalState = "IN_PROGRESS",
                        syncToCloud = false
                    )
                    listOf(cId, historyTurns, aId, recentContextPairs, priorInlineImagePath)
                }

                @Suppress("UNCHECKED_CAST")
                val targetConvId = convId[0] as String
                @Suppress("UNCHECKED_CAST")
                val historyTurns = convId[1] as List<ChatTurn>
                val aId = convId[2] as String
                @Suppress("UNCHECKED_CAST")
                val recentContextPairs = convId[3] as List<Pair<String, String>>
                val priorInlineImagePath = convId[4] as String?

                if (selfJob != null) {
                    generationRegistry.register(
                        conversationId = targetConvId,
                        job = selfJob,
                        snapshot = ActiveGenerationSnapshot(
                            conversationId = targetConvId,
                            requestId = requestId,
                            assistantMessageId = aId,
                            isGenerating = true,
                            taskState = TaskState.QUEUED,
                            streamingText = "",
                            streamingThinkingText = "",
                            statusBanner = initialSuperMixState.remainingStepsSummary,
                            streamingModelLabel = pinnedEngineLabel,
                            lookedThroughFiles = initialLookedThrough,
                            thinkingStartedAtMs = startElapsedMs,
                            superMixExecutionState = initialSuperMixState,
                            activeFusedModels = initialParticipants
                        )
                    )
                }

                if (isViewingThisConversation()) {
                    _uiState.update { it.copy(activeAssistantMessageId = aId) }
                }

                tickerJob = launch {
                    while (isActive && !isFinished.get()) {
                        delay(500L)
                        if (isFinished.get()) break
                        val elapsed = (monotonicNowMs() - startElapsedMs).coerceAtLeast(0L)
                        var textSnap = ""
                        var labelSnap = pinnedEngineLabel
                        var stepsSnap = emptyList<ExecutionStepItem>()
                        var actSnap = emptyList<ActivityEventItem>()
                        var shouldFlush = false
                        synchronized(snapshotLock) {
                            if (isDirtyForDb) {
                                shouldFlush = true
                                isDirtyForDb = false
                            }
                            textSnap = latestStreamText
                            labelSnap = latestModelLabel
                            stepsSnap = latestSteps
                            actSnap = latestActivity
                        }

                        generationRegistry.updateSnapshot(targetConvId) { snap ->
                            if (snap.requestId != requestId) snap
                            else snap.copy(
                                superMixExecutionState = snap.superMixExecutionState.copy(elapsedMillis = elapsed)
                            )
                        }

                        if (isViewingThisConversation()) {
                            _uiState.update { current ->
                                if (!current.isGenerating || current.activeRequestId != requestId) {
                                    current
                                } else {
                                    val updatedMix = current.superMixExecutionState.copy(elapsedMillis = elapsed)
                                    _superMixExecutionState.value = updatedMix
                                    current.copy(superMixExecutionState = updatedMix)
                                }
                            }
                        }

                        if (shouldFlush) {
                            runCatching {
                                conversationRepository.upsertAssistantProgress(
                                    conversationId = targetConvId,
                                    messageId = aId,
                                    createdAtTimestamp = assistantCreatedAt,
                                    content = textSnap,
                                    latencyMs = elapsed,
                                    isError = false,
                                    thinkingMode = activeThinking.displayName,
                                    modelDisplayName = labelSnap,
                                    terminalState = "IN_PROGRESS",
                                    steps = stepsSnap,
                                    activityEvents = actSnap,
                                    syncToCloud = false
                                )
                            }
                        }
                    }
                }

                val runDeepResearchForTurn = currentState.isDeepResearchEnabled && forcedExecutionMode == null
                val activeNetMode = currentState.netMode
                val deepReport = if (runDeepResearchForTurn) {
                    val report = runCatching {
                        deepResearchEngine.runDeepResearch(
                            prompt = basePrompt,
                            onProgress = { progress ->
                                _uiState.update { cur ->
                                    if (cur.activeRequestId != requestId) cur
                                    else cur.copy(
                                        deepResearchProgress = progress,
                                        isLiveNetFetching = progress.stage.stepNumber <= 3,
                                        liveNetStatusNote = progress.label
                                    )
                                }
                            },
                            fetchPageBodies = true
                        )
                    }.getOrNull()
                    if (report != null) {
                        _uiState.update { cur ->
                            if (cur.activeRequestId != requestId) cur
                            else cur.copy(
                                isLiveNetFetching = false,
                                liveNetStatusNote = report.statusNote,
                                deepResearchByMessageId = cur.deepResearchByMessageId + (aId to report),
                                sourcesByMessageId = if (report.sources.isNotEmpty()) {
                                    cur.sourcesByMessageId + (aId to report.toLiveNetSources())
                                } else {
                                    cur.sourcesByMessageId
                                }
                            )
                        }
                    }
                    report
                } else {
                    null
                }

                val groundedResult = if (!runDeepResearchForTurn && liveNetEngine != null && liveNetEngine.shouldTriggerLiveNet(basePrompt, activeNetMode)) {
                    _uiState.update {
                        if (it.activeRequestId != requestId) it
                        else it.copy(isLiveNetFetching = true, liveNetStatusNote = "Checking $0.00 live web sources...")
                    }
                    val fetched = runCatching {
                        liveNetEngine.fetchGrounding(
                            prompt = basePrompt,
                            mode = activeNetMode,
                            budgetChars = prefs.webContextBudgetChars
                        )
                    }.getOrNull()
                    _uiState.update { current ->
                        if (current.activeRequestId != requestId) current
                        else current.copy(
                            isLiveNetFetching = false,
                            liveNetStatusNote = fetched?.statusNote,
                            sourcesByMessageId = if (fetched != null && fetched.sources.isNotEmpty()) {
                                current.sourcesByMessageId + (aId to fetched.sources)
                            } else {
                                current.sourcesByMessageId
                            },
                            latencyByMessageId = if (fetched != null && fetched.totalLatencyMs > 0L) {
                                current.latencyByMessageId + (aId to fetched.totalLatencyMs)
                            } else {
                                current.latencyByMessageId
                            }
                        )
                    }
                    fetched
                } else {
                    null
                }
                val groundedPrompt = when {
                    deepReport != null -> deepReport.evidencePromptBlock
                    !groundedResult?.contextBlock.isNullOrBlank() ->
                        "${groundedResult?.contextBlock}\n\nUSER PROMPT:\n$effectivePromptForEngine"
                    else -> effectivePromptForEngine
                }

                val fastClassification = com.example.orchestration.TaskClassifier.classify(
                    prompt = basePrompt,
                    hasImageAttachment = attachedBitmap != null
                )
                val resolvedExecMode = forcedExecutionMode
                    ?: com.example.orchestration.FastPathIntentClassifier.classify(basePrompt, fastClassification)
                val allowsInlineOmniMedia = isCompoundSelected ||
                    currentState.isOmniAutoMode ||
                    activeEngineId == "carbon_fusion_omni_auto" ||
                    activeEngineId == com.example.fusion.FrontierEngineId.SUPER_MIXED
                val canRunInlineImage = carbonImageRepository != null && applicationContext != null
                val canRunInlineVideo = applicationContext != null && credentialStore != null
                val shouldRunInlineMedia = (forcedExecutionMode != null || allowsInlineOmniMedia) && (
                    (resolvedExecMode == com.example.orchestration.ExecutionMode.INLINE_IMAGE_GEN && canRunInlineImage) ||
                        (resolvedExecMode == com.example.orchestration.ExecutionMode.INLINE_VIDEO_GEN && canRunInlineVideo) ||
                        (resolvedExecMode == com.example.orchestration.ExecutionMode.HYBRID_TEXT_PLUS_MEDIA && (canRunInlineImage || canRunInlineVideo))
                    )
                val shouldCarryOverPriorInlineImage = attachedBitmap != null ||
                    forcedInlineReferenceImagePath != null ||
                    com.example.orchestration.FastPathIntentClassifier.isMediaFollowUpReference(basePrompt)

                if (shouldRunInlineMedia) {
                    val handledInline = runInlineMultimodalPipeline(
                        executionMode = resolvedExecMode,
                        basePrompt = basePrompt,
                        groundedPrompt = groundedPrompt,
                        recentContextPairs = recentContextPairs,
                        priorInlineImagePath = forcedInlineReferenceImagePath
                            ?: priorInlineImagePath.takeIf { shouldCarryOverPriorInlineImage },
                        attachedBitmap = attachedBitmap,
                        forcedAspectRatio = forcedAspectRatio,
                        targetConvId = targetConvId,
                        assistantMessageId = aId,
                        assistantCreatedAt = assistantCreatedAt,
                        requestId = requestId,
                        startElapsedMs = startElapsedMs,
                        pinnedEngineLabel = pinnedEngineLabel,
                        activeThinking = activeThinking,
                        activePower = activePower,
                        activeFramework = activeFramework,
                        historyTurns = historyTurns,
                        prefs = prefs,
                        currentState = currentState,
                        snapshotLock = snapshotLock,
                        updateLatestText = { txt -> latestStreamText = txt; isDirtyForDb = true },
                        finishFlag = isFinished,
                        cancelTicker = { tickerJob?.cancel() },
                        isViewingThisConversation = ::isViewingThisConversation
                    )
                    if (handledInline) {
                        return@launch
                    }
                }

                val studioControls = com.example.providers.StudioRequestControls(
                    temperature = prefs.studioTemperature,
                    maxOutputTokens = prefs.studioMaxOutputTokens,
                    reasoningEnabled = prefs.studioReasoningEnabled,
                    jsonOutputMode = prefs.studioJsonOutputMode,
                    customSystemInstructions = prefs.systemInstructions,
                    presetSystemDirective = currentState.activeSkillPreset?.systemDirective.orEmpty(),
                    geminiSafetyThreshold = prefs.geminiSafetyThreshold
                )
                engine.processPrompt(
                    prompt = groundedPrompt,
                    history = historyTurns,
                    imageBitmap = attachedBitmap,
                    collaborationEnabled = prefs.multiModelCollaborationEnabled,
                    thinkingMode = activeThinking,
                    powerStop = activePower,
                    targetFramework = activeFramework,
                    workspaceFileCount = initialLookedThrough,
                    selectedModelId = activeEngineId,
                    preferredLanguage = prefs.preferredLanguage,
                    engineOverrides = currentState.engineOverrides,
                    studioControls = studioControls,
                    thinkingLevelOverride = currentState.thinkingLevelOverride
                ).collect { event ->
                    when (event) {
                        is PipelineEvent.TaskStateChanged -> {
                            val currentSnap = generationRegistry.getSnapshot(targetConvId)
                            val frozenDuration = if (!TaskStateMachine.isActiveTimerRunning(event.state) && currentSnap?.thinkingCompletedDurationMs == null) {
                                (monotonicNowMs() - startElapsedMs).coerceAtLeast(0L)
                            } else {
                                currentSnap?.thinkingCompletedDurationMs
                            }
                            generationRegistry.updateSnapshot(targetConvId) { snap ->
                                snap.copy(
                                    taskState = event.state,
                                    statusBanner = event.detail ?: event.state.displayName,
                                    thinkingCompletedDurationMs = frozenDuration
                                )
                            }
                            if (isViewingThisConversation()) {
                                _uiState.update { current ->
                                    if (current.activeRequestId != requestId) current
                                    else current.copy(
                                        taskState = event.state,
                                        statusBanner = event.detail ?: event.state.displayName,
                                        thinkingCompletedDurationMs = frozenDuration ?: current.thinkingCompletedDurationMs
                                    )
                                }
                            }
                        }
                        is PipelineEvent.SuperMixProgress -> {
                            val liveElapsed = maxOf(
                                event.state.elapsedMillis,
                                (monotonicNowMs() - startElapsedMs).coerceAtLeast(0L)
                            )
                            val stabilizedState = if (event.state.currentStage == SuperMixStage.COMPLETED) {
                                event.state.copy(
                                    isRunning = true,
                                    activeEngineName = if (isCompoundSelected) pinnedEngineLabel else event.state.activeEngineName,
                                    currentStage = SuperMixStage.EXTRACTING_PREVIEW,
                                    progressPercent = 98,
                                    elapsedMillis = liveElapsed,
                                    remainingStepsSummary = "Finalizing Live Preview & saving workspace"
                                )
                            } else {
                                event.state.copy(
                                    activeEngineName = if (isCompoundSelected) pinnedEngineLabel else event.state.activeEngineName,
                                    elapsedMillis = liveElapsed
                                )
                            }
                            val nextLabel = if (isCompoundSelected) pinnedEngineLabel else stabilizedState.activeEngineName
                            synchronized(snapshotLock) {
                                latestModelLabel = nextLabel
                            }
                            generationRegistry.updateSnapshot(targetConvId) { snap ->
                                snap.copy(
                                    superMixExecutionState = stabilizedState,
                                    streamingModelLabel = nextLabel,
                                    statusBanner = stabilizedState.remainingStepsSummary.ifBlank { snap.statusBanner }
                                )
                            }
                            if (isViewingThisConversation()) {
                                _superMixExecutionState.value = stabilizedState
                                _uiState.update { current ->
                                    if (current.activeRequestId != requestId) current
                                    else current.copy(
                                        superMixExecutionState = stabilizedState,
                                        streamingModelLabel = nextLabel,
                                        statusBanner = stabilizedState.remainingStepsSummary.ifBlank { current.statusBanner }
                                    )
                                }
                            }
                        }
                        is PipelineEvent.ActivityLogged -> {
                            var updatedActivity = emptyList<ActivityEventItem>()
                            synchronized(snapshotLock) {
                                updatedActivity = (latestActivity + event.event).takeLast(50)
                                latestActivity = updatedActivity
                                isDirtyForDb = true
                            }
                            generationRegistry.updateSnapshot(targetConvId) { snap ->
                                snap.copy(activityEvents = updatedActivity)
                            }
                            if (isViewingThisConversation()) {
                                _uiState.update { current ->
                                    if (current.activeRequestId != requestId) current
                                    else current.copy(activityEvents = updatedActivity)
                                }
                            }
                        }
                        is PipelineEvent.StageStarted -> {
                            val isEscalationStage = event.stage.equals("ESCALATION", ignoreCase = true)
                            if (isEscalationStage) {
                                synchronized(snapshotLock) {
                                    latestStreamText = ""
                                    isDirtyForDb = true
                                }
                            }
                            val currentSnap = generationRegistry.getSnapshot(targetConvId)
                            val msg = if (isCompoundSelected) {
                                currentSnap?.superMixExecutionState?.remainingStepsSummary.orEmpty().ifBlank { event.message }
                            } else {
                                "${event.stage}: ${event.message}"
                            }
                            generationRegistry.updateSnapshot(targetConvId) { snap ->
                                snap.copy(
                                    statusBanner = msg,
                                    streamingText = if (isEscalationStage) "" else snap.streamingText
                                )
                            }
                            if (isViewingThisConversation()) {
                                _uiState.update { current ->
                                    if (current.activeRequestId != requestId) current
                                    else current.copy(
                                        statusBanner = msg,
                                        streamingText = if (isEscalationStage) "" else current.streamingText
                                    )
                                }
                            }
                        }
                        is PipelineEvent.StepUpdate -> {
                            var updatedSteps = emptyList<ExecutionStepItem>()
                            synchronized(snapshotLock) {
                                val mutable = latestSteps.toMutableList()
                                val existingIdx = mutable.indexOfFirst { it.stepId == event.stepId }
                                val item = ExecutionStepItem(
                                    stepId = event.stepId,
                                    label = event.label,
                                    status = event.status,
                                    detail = event.detail
                                )
                                if (existingIdx >= 0) mutable[existingIdx] = item else mutable.add(item)
                                updatedSteps = mutable
                                latestSteps = updatedSteps
                                isDirtyForDb = true
                            }
                            generationRegistry.updateSnapshot(targetConvId) { snap ->
                                snap.copy(executionSteps = updatedSteps)
                            }
                            if (isViewingThisConversation()) {
                                _uiState.update { state ->
                                    if (state.activeRequestId != requestId) state
                                    else state.copy(executionSteps = updatedSteps)
                                }
                            }
                        }
                        is PipelineEvent.WorkspaceFileStats -> {
                            generationRegistry.updateSnapshot(targetConvId) { snap ->
                                snap.copy(
                                    lookedThroughFiles = event.lookedThroughFiles,
                                    editedFiles = event.editedFiles
                                )
                            }
                            if (isViewingThisConversation()) {
                                _uiState.update {
                                    if (it.activeRequestId != requestId) it
                                    else it.copy(
                                        lookedThroughFiles = event.lookedThroughFiles,
                                        editedFiles = event.editedFiles
                                    )
                                }
                            }
                        }
                        is PipelineEvent.SilentModelCooldown -> {
                            refreshRankedModels()
                        }
                        is PipelineEvent.AllModelsExhausted -> {
                            val stoppedAt = (monotonicNowMs() - startElapsedMs).coerceAtLeast(0L)
                            val prevMix = generationRegistry.getSnapshot(targetConvId)?.superMixExecutionState ?: initialSuperMixState
                            val exhaustedMix = prevMix.copy(
                                isRunning = false,
                                currentStage = SuperMixStage.FAILED,
                                elapsedMillis = stoppedAt,
                                remainingStepsSummary = event.message
                            )
                            generationRegistry.updateSnapshot(targetConvId) { snap ->
                                snap.copy(
                                    taskState = TaskState.WAITING_FOR_QUOTA_RESET,
                                    thinkingCompletedDurationMs = stoppedAt,
                                    superMixExecutionState = exhaustedMix
                                )
                            }
                            if (isViewingThisConversation()) {
                                _superMixExecutionState.value = exhaustedMix
                                _uiState.update {
                                    if (it.activeRequestId != requestId) it
                                    else it.copy(
                                        taskState = TaskState.WAITING_FOR_QUOTA_RESET,
                                        thinkingCompletedDurationMs = stoppedAt,
                                        allModelsExhaustedRetryUntilMs = System.currentTimeMillis() + event.retryInMs,
                                        errorBanner = null,
                                        superMixExecutionState = exhaustedMix
                                    )
                                }
                            }
                        }
                        is PipelineEvent.ThinkingChunk -> {
                            var updatedThinking = ""
                            synchronized(snapshotLock) {
                                latestThinkingText = (latestThinkingText + event.text).takeLast(12_000)
                                updatedThinking = latestThinkingText
                            }
                            generationRegistry.updateSnapshot(targetConvId) { snap ->
                                snap.copy(streamingThinkingText = updatedThinking)
                            }
                            if (isViewingThisConversation()) {
                                _uiState.update {
                                    if (it.activeRequestId != requestId) it
                                    else it.copy(streamingThinkingText = updatedThinking)
                                }
                            }
                        }
                        is PipelineEvent.TokenChunk -> {
                            var updatedText = ""
                            synchronized(snapshotLock) {
                                latestStreamText += event.text
                                updatedText = latestStreamText
                                isDirtyForDb = true
                            }
                            generationRegistry.updateSnapshot(targetConvId) { snap ->
                                snap.copy(streamingText = updatedText)
                            }
                            if (isViewingThisConversation()) {
                                _uiState.update {
                                    if (it.activeRequestId != requestId) it
                                    else it.copy(streamingText = updatedText)
                                }
                            }
                        }
                        is PipelineEvent.ProviderFinished -> {
                            val label = if (isCompoundSelected) {
                                pinnedEngineLabel
                            } else {
                                event.trace.modelId
                            }
                            val banner = if (isCompoundSelected) {
                                generationRegistry.getSnapshot(targetConvId)?.superMixExecutionState?.remainingStepsSummary
                            } else {
                                "${event.trace.originCompany} (${event.trace.modelId}) • ${event.trace.status} • ${event.trace.latencyMs}ms"
                            }
                            synchronized(snapshotLock) {
                                latestModelLabel = label
                                isDirtyForDb = true
                            }
                            generationRegistry.updateSnapshot(targetConvId) { snap ->
                                snap.copy(
                                    streamingModelLabel = label,
                                    statusBanner = banner?.ifBlank { snap.statusBanner } ?: snap.statusBanner
                                )
                            }
                            if (isViewingThisConversation()) {
                                _uiState.update { current ->
                                    if (current.activeRequestId != requestId) current
                                    else current.copy(
                                        streamingModelLabel = label,
                                        statusBanner = banner?.ifBlank { current.statusBanner } ?: current.statusBanner
                                    )
                                }
                            }
                        }
                        is PipelineEvent.Completed -> {
                            isFinished.set(true)
                            tickerJob?.cancel()
                            val prevMix = generationRegistry.getSnapshot(targetConvId)?.superMixExecutionState ?: initialSuperMixState
                            val extractingState = prevMix.copy(
                                isRunning = true,
                                currentStage = SuperMixStage.EXTRACTING_PREVIEW,
                                progressPercent = 98,
                                elapsedMillis = (monotonicNowMs() - startElapsedMs).coerceAtLeast(0L),
                                remainingStepsSummary = "Finalizing Live Preview & saving workspace"
                            )
                            if (isViewingThisConversation()) {
                                updateSuperMixState(extractingState)
                            }

                            val validation = event.codeValidation
                                ?: FrameworkTemplateRegistry.validateForFramework(activeFramework, event.artifacts, event.previewHtml)
                            val researchNote = event.researchSummary?.let { " • Research=${it.performedLiveSearch}" }.orEmpty()
                            val succeededSubModels = event.traces
                                .filter { it.status == "SUCCESS" }
                                .map { it.modelId }
                                .distinct()
                            val subModelsNote = succeededSubModels.takeIf { it.isNotEmpty() }
                                ?.joinToString(" + ")
                                ?.let { " • Models: $it" }
                                .orEmpty()
                            val (snapSteps, snapActivity) = synchronized(snapshotLock) {
                                latestSteps to latestActivity
                            }
                            val finalSteps = event.steps.ifEmpty { snapSteps }
                            val finalActivity = event.activityEvents.ifEmpty { snapActivity }
                            val finalLatencyMs = (monotonicNowMs() - startElapsedMs).coerceAtLeast(0L)
                            val primarySuccessTrace = event.traces.lastOrNull { it.status == "SUCCESS" }
                            if (!providerManager.isSmartGatewayActive() && primarySuccessTrace != null) {
                                providerManager.smartGatewayAdapter?.recordDirectTelemetry(
                                    providerName = primarySuccessTrace.providerId.name,
                                    modelName = primarySuccessTrace.modelId,
                                    latencyMs = if (primarySuccessTrace.latencyMs > 0L) primarySuccessTrace.latencyMs else finalLatencyMs,
                                    promptTokens = com.example.providers.SmartGatewayAdapter.estimateTokens(basePrompt),
                                    completionTokens = com.example.providers.SmartGatewayAdapter.estimateTokens(event.finalAnswerMarkdown),
                                    fallbackBanner = null
                                )
                            }

                            withContext(NonCancellable) {
                                workspaceManager.updateFromTurnOutput(
                                    conversationId = targetConvId,
                                    markdownResponse = event.finalAnswerMarkdown,
                                    files = event.artifacts,
                                    previewHtml = event.previewHtml,
                                    validation = validation,
                                    summaryNote = basePrompt.take(80),
                                    targetFramework = activeFramework
                                )
                                conversationRepository.upsertAssistantProgress(
                                    conversationId = targetConvId,
                                    messageId = aId,
                                    createdAtTimestamp = assistantCreatedAt,
                                    content = event.finalAnswerMarkdown,
                                    taskCategory = event.taskCategory.displayName,
                                    routingSummary = "${event.thinkingMode.displayName} • ${event.powerStop.displayName} • ${event.ensembleMode} • ${event.totalLatencyMs}ms$researchNote$subModelsNote",
                                    latencyMs = event.totalLatencyMs,
                                    isError = false,
                                    thinkingMode = event.thinkingMode.displayName,
                                    ensembleMode = event.ensembleMode,
                                    traces = event.traces,
                                    artifacts = event.artifacts,
                                    previewHtml = event.previewHtml,
                                    modelDisplayName = event.modelDisplayName,
                                    terminalState = event.taskState.name,
                                    steps = finalSteps,
                                    activityEvents = finalActivity,
                                    syncToCloud = true
                                )
                                generationRegistry.complete(targetConvId, requestId)
                            }

                            refreshActiveProviderCount()
                            val backingModels = event.traces
                                .map { "${it.originCompany} / ${it.modelId} (${it.status})" }
                                .distinct()
                            val completedElapsed = (monotonicNowMs() - startElapsedMs).coerceAtLeast(event.totalLatencyMs)
                            val finishedMixState = extractingState.copy(
                                isRunning = false,
                                activeEngineName = if (isCompoundSelected) pinnedEngineLabel else event.modelDisplayName,
                                currentStage = SuperMixStage.COMPLETED,
                                progressPercent = 100,
                                elapsedMillis = completedElapsed,
                                remainingStepsSummary = "Completed"
                            )
                            if (isViewingThisConversation()) {
                                _superMixExecutionState.value = finishedMixState
                                _uiState.update {
                                    it.copy(
                                        isGenerating = false,
                                        activeRequestId = null,
                                        activeAssistantMessageId = null,
                                        taskState = event.taskState,
                                        streamingText = "",
                                        streamingThinkingText = "",
                                        statusBanner = null,
                                        streamingModelLabel = null,
                                        executionSteps = finalSteps,
                                        activityEvents = finalActivity,
                                        lookedThroughFiles = event.lookedThroughFiles,
                                        editedFiles = event.editedFiles,
                                        thinkingCompletedDurationMs = completedElapsed,
                                        allModelsExhaustedRetryUntilMs = null,
                                        lastTurnBackingModels = backingModels,
                                        superMixExecutionState = finishedMixState,
                                        deepResearchProgress = null,
                                        isLiveNetFetching = false
                                    )
                                }
                            }
                        }
                        is PipelineEvent.Error -> {
                            isFinished.set(true)
                            tickerJob?.cancel()
                            val stoppedAt = (monotonicNowMs() - startElapsedMs).coerceAtLeast(0L)
                            val errState = when (event.code) {
                                "ALL_MODELS_EXHAUSTED" -> TaskState.WAITING_FOR_QUOTA_RESET
                                "BUDGET_EXCEEDED" -> TaskState.WAITING_FOR_BUDGET_APPROVAL
                                "PAID_OPT_IN_REQUIRED",
                                "OWNER_APPROVAL_REQUIRED",
                                "COMMERCIAL_PROVIDER_NOT_CONFIGURED" -> TaskState.WAITING_FOR_AUTHORIZATION
                                else -> TaskState.FAILED
                            }
                            val (partialText, snapSteps, snapActivity) = synchronized(snapshotLock) {
                                Triple(latestStreamText.trim(), latestSteps, latestActivity)
                            }
                            withContext(NonCancellable) {
                                if (event.code == "ALL_MODELS_EXHAUSTED" && partialText.isBlank()) {
                                    conversationRepository.deleteMessage(aId)
                                } else {
                                    val contentToSave = if (partialText.isNotBlank()) {
                                        "$partialText\n\n**Error:** ${event.message}"
                                    } else {
                                        event.message
                                    }
                                    conversationRepository.upsertAssistantProgress(
                                        conversationId = targetConvId,
                                        messageId = aId,
                                        createdAtTimestamp = assistantCreatedAt,
                                        content = contentToSave,
                                        taskCategory = "Error",
                                        routingSummary = "Failed [${event.code}]",
                                        latencyMs = stoppedAt,
                                        isError = true,
                                        thinkingMode = activeThinking.displayName,
                                        modelDisplayName = latestModelLabel,
                                        terminalState = errState.name,
                                        steps = snapSteps,
                                        activityEvents = snapActivity,
                                        syncToCloud = true
                                    )
                                }
                                generationRegistry.complete(targetConvId, requestId)
                            }
                            val prevMix = generationRegistry.getSnapshot(targetConvId)?.superMixExecutionState ?: initialSuperMixState
                            val failedMix = prevMix.copy(
                                isRunning = false,
                                currentStage = SuperMixStage.FAILED,
                                elapsedMillis = stoppedAt,
                                remainingStepsSummary = event.message
                            )
                            if (isViewingThisConversation()) {
                                _superMixExecutionState.value = failedMix
                                _uiState.update {
                                    it.copy(
                                        isGenerating = false,
                                        activeRequestId = null,
                                        activeAssistantMessageId = null,
                                        taskState = errState,
                                        streamingText = "",
                                        streamingThinkingText = "",
                                        statusBanner = null,
                                        streamingModelLabel = null,
                                        thinkingCompletedDurationMs = stoppedAt,
                                        errorBanner = if (event.code == "ALL_MODELS_EXHAUSTED") null else event.message,
                                        superMixExecutionState = failedMix,
                                        deepResearchProgress = null,
                                        isLiveNetFetching = false
                                    )
                                }
                            }
                            recomputeCarbonFusionStatus(
                                isGeneratingOverride = false,
                                lastRunFailed = errState == TaskState.FAILED
                            )
                            refreshRankedModels()
                        }
                    }
                }
            } catch (e: CancellationException) {
                isFinished.set(true)
                tickerJob?.cancel()
                val (partial, snapSteps, snapActivity) = synchronized(snapshotLock) {
                    Triple(latestStreamText.trim(), latestSteps, latestActivity)
                }
                val convId = resolvedConvId
                val aId = assistantMessageId
                val cancelledElapsed = (monotonicNowMs() - startElapsedMs).coerceAtLeast(0L)
                withContext(NonCancellable) {
                    if (convId != null && aId != null) {
                        if (partial.isNotEmpty()) {
                            conversationRepository.upsertAssistantProgress(
                                conversationId = convId,
                                messageId = aId,
                                createdAtTimestamp = assistantCreatedAt,
                                content = "$partial\n\n_(Generation stopped by user)_",
                                routingSummary = "Stopped by user",
                                latencyMs = cancelledElapsed,
                                isError = false,
                                thinkingMode = activeThinking.displayName,
                                modelDisplayName = latestModelLabel,
                                terminalState = TaskState.CANCELLED.name,
                                steps = snapSteps,
                                activityEvents = snapActivity,
                                syncToCloud = true
                            )
                        } else {
                            conversationRepository.deleteMessage(aId)
                        }
                    }
                    if (convId != null) {
                        generationRegistry.complete(convId, requestId)
                    }
                }
                if (convId != null && isViewingThisConversation()) {
                    val cancelledMix = _uiState.value.superMixExecutionState.copy(
                        isRunning = false,
                        currentStage = SuperMixStage.FAILED,
                        elapsedMillis = cancelledElapsed,
                        remainingStepsSummary = "Stopped by user"
                    )
                    _superMixExecutionState.value = cancelledMix
                    _uiState.update {
                        it.copy(
                            isGenerating = false,
                            activeRequestId = null,
                            activeAssistantMessageId = null,
                            taskState = TaskState.CANCELLED,
                            streamingText = "",
                            streamingThinkingText = "",
                            statusBanner = null,
                            streamingModelLabel = null,
                            thinkingCompletedDurationMs = cancelledElapsed,
                            superMixExecutionState = cancelledMix
                        )
                    }
                }
                throw e
            } catch (e: Exception) {
                isFinished.set(true)
                tickerJob?.cancel()
                val failedElapsed = (monotonicNowMs() - startElapsedMs).coerceAtLeast(0L)
                val (partial, snapSteps, snapActivity) = synchronized(snapshotLock) {
                    Triple(latestStreamText.trim(), latestSteps, latestActivity)
                }
                val convId = resolvedConvId
                val aId = assistantMessageId
                val errMsg = e.localizedMessage ?: "Failed to generate response."
                withContext(NonCancellable) {
                    if (convId != null && aId != null) {
                        conversationRepository.upsertAssistantProgress(
                            conversationId = convId,
                            messageId = aId,
                            createdAtTimestamp = assistantCreatedAt,
                            content = if (partial.isNotBlank()) "$partial\n\n**Error:** $errMsg" else errMsg,
                            taskCategory = "Error",
                            routingSummary = "Failed",
                            latencyMs = failedElapsed,
                            isError = true,
                            thinkingMode = activeThinking.displayName,
                            modelDisplayName = latestModelLabel,
                            terminalState = TaskState.FAILED.name,
                            steps = snapSteps,
                            activityEvents = snapActivity,
                            syncToCloud = true
                        )
                    }
                    if (convId != null) {
                        generationRegistry.complete(convId, requestId)
                    }
                }
                if (convId == null || isViewingThisConversation()) {
                    val failedMix = _uiState.value.superMixExecutionState.copy(
                        isRunning = false,
                        currentStage = SuperMixStage.FAILED,
                        elapsedMillis = failedElapsed,
                        remainingStepsSummary = errMsg
                    )
                    _superMixExecutionState.value = failedMix
                    _uiState.update {
                        it.copy(
                            isGenerating = false,
                            activeRequestId = null,
                            activeAssistantMessageId = null,
                            taskState = TaskState.FAILED,
                            streamingText = "",
                            streamingThinkingText = "",
                            statusBanner = null,
                            streamingModelLabel = null,
                            thinkingCompletedDurationMs = failedElapsed,
                            errorBanner = errMsg,
                            superMixExecutionState = failedMix
                        )
                    }
                }
            } finally {
                isFinished.set(true)
                tickerJob?.cancel()
                if (_uiState.value.activeRequestId == requestId) {
                    _uiState.update {
                        it.copy(
                            isGenerating = false,
                            activeRequestId = null,
                            activeAssistantMessageId = null,
                            isLiveNetFetching = false,
                            deepResearchProgress = null
                        )
                    }
                }
            }
        }
    }

    fun stopGeneration() {
        val elapsed = _uiState.value.thinkingStartedAtMs?.let { (monotonicNowMs() - it).coerceAtLeast(0L) } ?: 0L
        val activeConvId = _uiState.value.activeConversationId
        if (activeConvId != null) {
            generationRegistry.cancel(activeConvId)
        }
        generationJob?.cancel()
        generationJob = null
        val stoppedMix = _uiState.value.superMixExecutionState.copy(
            isRunning = false,
            currentStage = SuperMixStage.FAILED,
            elapsedMillis = elapsed,
            remainingStepsSummary = "Stopped by user"
        )
        _superMixExecutionState.value = stoppedMix
        _uiState.update {
            it.copy(
                isGenerating = false,
                activeRequestId = null,
                activeAssistantMessageId = null,
                taskState = if (it.isGenerating) TaskState.CANCELLED else it.taskState,
                thinkingCompletedDurationMs = it.thinkingCompletedDurationMs ?: elapsed,
                streamingThinkingText = "",
                statusBanner = null,
                superMixExecutionState = stoppedMix
            )
        }
        recomputeCarbonFusionStatus(isGeneratingOverride = false)
    }

    fun runGeminiTest(context: Context) {
        val runner = geminiTestRunner ?: return
        if (runner.runState.value.isRunning) return
        val ws = workspaceState.value
        val convId = _uiState.value.activeConversationId ?: "preview_session"
        val title = conversations.value.firstOrNull { it.id == convId }?.title
            ?: ws.files.firstOrNull()?.path
            ?: "Live Preview Project"
        val appContext = context.applicationContext
        appScope.launch {
            runner.runQaPipeline(
                context = appContext,
                conversationId = convId,
                projectTitle = title,
                files = ws.files,
                previewHtml = ws.previewHtml
            )
        }
    }

    fun selectQaReport(report: GeminiTestReportEntity?) {
        geminiTestRunner?.selectReport(report)
    }

    fun deleteQaReport(report: GeminiTestReportEntity) {
        appScope.launch {
            geminiTestRunner?.deleteReport(report)
        }
    }

    fun downloadQaReport(context: Context, report: GeminiTestReportEntity) {
        val runner = geminiTestRunner ?: return
        val appContext = context.applicationContext
        appScope.launch {
            runner.downloadReport(appContext, report)
        }
    }

    fun downloadQaProjectZip(context: Context, report: GeminiTestReportEntity) {
        val runner = geminiTestRunner ?: return
        val appContext = context.applicationContext
        appScope.launch {
            runner.downloadProjectZip(appContext, report)
        }
    }

    fun shareQaFiles(context: Context, report: GeminiTestReportEntity) {
        val runner = geminiTestRunner ?: return
        val appContext = context.applicationContext
        appScope.launch {
            runner.shareReportFiles(appContext, report)
        }
    }

    fun exportQaReportAndZip(context: Context, report: GeminiTestReportEntity) {
        val runner = geminiTestRunner ?: return
        val appContext = context.applicationContext
        appScope.launch {
            runner.exportReportAndZip(appContext, report)
        }
    }

    fun exportQaGameplayVideo(context: Context, report: GeminiTestReportEntity) {
        val runner = geminiTestRunner ?: return
        val appContext = context.applicationContext
        appScope.launch {
            runner.exportGameplayVideo(appContext, report)
        }
    }

    fun copyQaLiveLink(context: Context, report: GeminiTestReportEntity) {
        val runner = geminiTestRunner ?: return
        val ws = workspaceState.value
        val appContext = context.applicationContext
        appScope.launch {
            runner.createOrCopyLiveLink(
                context = appContext,
                report = report,
                previewHtml = ws.previewHtml,
                files = ws.files
            )
        }
    }

    fun clearQaFeedback() {
        geminiTestRunner?.clearActionFeedback()
    }

    fun regenerateLastResponse() {
        if (_uiState.value.isGenerating) return
        val currentMessages = messages.value
        val lastUserMsg = currentMessages.lastOrNull { it.role == "user" } ?: return
        val lastAssistantMsg = currentMessages.lastOrNull()
        activeModelHealthManager?.clearDegradedAndDead()
        modelCooldownRegistry?.clearAll()
        _uiState.update { it.copy(errorBanner = null, allModelsExhaustedRetryUntilMs = null) }
        viewModelScope.launch {
            if (lastAssistantMsg != null && lastAssistantMsg.role == "assistant") {
                conversationRepository.deleteMessage(lastAssistantMsg.id)
            }
            sendPrompt(overridePrompt = lastUserMsg.content, skipUserMessageInsert = true)
        }
    }

    fun dismissErrorBanner() {
        _uiState.update { it.copy(errorBanner = null) }
    }

    private fun monotonicNowMs(): Long = runCatching { SystemClock.elapsedRealtime() }.getOrElse { System.nanoTime() / 1_000_000L }

    private fun resolveDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment
    }

    private fun resolveFileSize(context: Context, uri: Uri): Long {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else 0L
            }
        }.getOrNull() ?: 0L
    }

    private fun decodeScaledBitmap(context: Context, uri: Uri, maxDim: Int): Bitmap? = runCatching {
        val safeMax = maxDim.coerceAtLeast(1)
        val sampled = com.example.multimodal.image.BoundedBitmapDecoder.decodeBoundedStream(
            openStream = {
                context.contentResolver.openInputStream(uri)
                    ?: throw java.io.FileNotFoundException("Unable to open image stream for $uri")
            },
            maxEdgePx = safeMax
        ) ?: return@runCatching null
        val width = sampled.width
        val height = sampled.height
        if (width <= safeMax && height <= safeMax) return@runCatching sampled
        val scale = safeMax.toFloat() / maxOf(width, height).toFloat()
        val targetW = (width * scale).toInt().coerceAtLeast(1)
        val targetH = (height * scale).toInt().coerceAtLeast(1)
        Bitmap.createScaledBitmap(sampled, targetW, targetH, true).also {
            if (it !== sampled) sampled.recycle()
        }
    }.getOrNull()

    private suspend fun runInlineMultimodalPipeline(
        executionMode: com.example.orchestration.ExecutionMode,
        basePrompt: String,
        groundedPrompt: String,
        recentContextPairs: List<Pair<String, String>>,
        priorInlineImagePath: String?,
        attachedBitmap: Bitmap?,
        forcedAspectRatio: String?,
        targetConvId: String,
        assistantMessageId: String,
        assistantCreatedAt: Long,
        requestId: String,
        startElapsedMs: Long,
        pinnedEngineLabel: String,
        activeThinking: ThinkingMode,
        activePower: PowerStop,
        activeFramework: TargetFramework,
        historyTurns: List<ChatTurn>,
        prefs: AppPreferences,
        currentState: ChatUiState,
        snapshotLock: Any,
        updateLatestText: (String) -> Unit,
        finishFlag: java.util.concurrent.atomic.AtomicBoolean,
        cancelTicker: () -> Unit,
        isViewingThisConversation: () -> Boolean
    ): Boolean {
        val ctx = applicationContext ?: return false
        val expandedMediaPrompt = com.example.orchestration.FastPathIntentClassifier.buildContextualMediaPrompt(
            userPrompt = basePrompt,
            recentMessages = recentContextPairs
        )
        val wantsVideoMedia = executionMode == com.example.orchestration.ExecutionMode.INLINE_VIDEO_GEN || (
            executionMode == com.example.orchestration.ExecutionMode.HYBRID_TEXT_PLUS_MEDIA &&
                Regex(
                    "\\b(?:video|reel|short|clip|movie|cinema|animation|motion\\s+clip|timelapse|trailer)\\b|ভিডিও|এনিমেশন|वीडियो|एनीमेशन",
                    RegexOption.IGNORE_CASE
                ).containsMatchIn(basePrompt)
            )
        val chosenAspect = forcedAspectRatio ?: when {
            Regex("\\b(9:16|portrait|vertical|reel|short|story)\\b", RegexOption.IGNORE_CASE).containsMatchIn(basePrompt) -> "9:16"
            Regex("\\b(16:9|landscape|widescreen|cinematic|wallpaper|banner)\\b", RegexOption.IGNORE_CASE).containsMatchIn(basePrompt) -> "16:9"
            wantsVideoMedia -> "16:9"
            else -> "1:1"
        }

        val initialMix = SuperMixExecutionState(
            isRunning = true,
            activeEngineName = pinnedEngineLabel,
            currentStage = SuperMixStage.PARALLEL_THINKING,
            progressPercent = 18,
            elapsedMillis = (monotonicNowMs() - startElapsedMs).coerceAtLeast(0L),
            remainingStepsSummary = if (wantsVideoMedia) {
                "Directing inline video via Chronos Apex-V ($0.00 tier)..."
            } else {
                "Rendering inline image via Lumina Apex-X ($0.00 tier)..."
            },
            topologyLabel = com.example.orchestration.ExecutionTopology.INLINE_OMNI_MEDIA.label,
            activePoolSummary = if (wantsVideoMedia) "Chronos Video" else "Lumina Image"
        )
        if (isViewingThisConversation()) {
            updateSuperMixState(initialMix)
            _uiState.update {
                if (it.activeRequestId != requestId) it
                else it.copy(
                    taskState = TaskState.RUNNING,
                    statusBanner = initialMix.remainingStepsSummary
                )
            }
        }

        val tempRefFile: File? = attachedBitmap?.let { bmp ->
            runCatching {
                val f = File(ctx.cacheDir, "inline_ref_${System.currentTimeMillis()}.jpg")
                FileOutputStream(f).use { out ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
                }
                f
            }.getOrNull()
        }
        val effectiveRefImagePath = tempRefFile?.absolutePath ?: priorInlineImagePath

        try {
            val inlineMediaList = mutableListOf<com.example.multimodal.InlineMediaArtifact>()
            var mediaNarrative = ""

            val textJobResult: PipelineEvent.Completed? = if (executionMode == com.example.orchestration.ExecutionMode.HYBRID_TEXT_PLUS_MEDIA) {
                var completedText: PipelineEvent.Completed? = null
                supervisorScope {
                    val studioControls = com.example.providers.StudioRequestControls(
                        temperature = prefs.studioTemperature,
                        maxOutputTokens = prefs.studioMaxOutputTokens,
                        reasoningEnabled = prefs.studioReasoningEnabled,
                        jsonOutputMode = prefs.studioJsonOutputMode,
                        customSystemInstructions = prefs.systemInstructions,
                        presetSystemDirective = currentState.activeSkillPreset?.systemDirective.orEmpty(),
                        geminiSafetyThreshold = prefs.geminiSafetyThreshold
                    )
                    val textAsync = async<PipelineEvent.Completed?> {
                        val events = engine.processPrompt(
                            prompt = groundedPrompt,
                            history = historyTurns,
                            imageBitmap = attachedBitmap,
                            collaborationEnabled = false,
                            thinkingMode = activeThinking,
                            powerStop = PowerStop.DEFAULT,
                            targetFramework = activeFramework,
                            workspaceFileCount = 0,
                            selectedModelId = IntelligentRouter.SUPER_MIXED_ENGINE_ID,
                            preferredLanguage = prefs.preferredLanguage,
                            engineOverrides = currentState.engineOverrides,
                            studioControls = studioControls,
                            thinkingLevelOverride = com.example.data.models.ThinkingLevelOption.NORMAL
                        ).toList()
                        events.filterIsInstance<PipelineEvent.Completed>().firstOrNull()
                    }
                    val mediaPair = generateSingleInlineMedia(
                        wantsVideo = wantsVideoMedia,
                        expandedPrompt = expandedMediaPrompt,
                        aspectRatio = chosenAspect,
                        referenceImagePath = effectiveRefImagePath,
                        referenceBitmap = attachedBitmap,
                        requestId = requestId,
                        startElapsedMs = startElapsedMs,
                        pinnedEngineLabel = pinnedEngineLabel,
                        isViewingThisConversation = isViewingThisConversation
                    )
                    completedText = textAsync.await()
                    mediaPair.first?.let { inlineMediaList.add(it) }
                    mediaNarrative = mediaPair.second
                }
                completedText
            } else {
                val mediaPair = generateSingleInlineMedia(
                    wantsVideo = wantsVideoMedia,
                    expandedPrompt = expandedMediaPrompt,
                    aspectRatio = chosenAspect,
                    referenceImagePath = effectiveRefImagePath,
                    referenceBitmap = attachedBitmap,
                    requestId = requestId,
                    startElapsedMs = startElapsedMs,
                    pinnedEngineLabel = pinnedEngineLabel,
                    isViewingThisConversation = isViewingThisConversation
                )
                mediaPair.first?.let { inlineMediaList.add(it) }
                mediaNarrative = mediaPair.second
                null
            }

            if (inlineMediaList.isEmpty() && textJobResult == null) {
                throw IllegalStateException(
                    mediaNarrative.ifBlank { "Inline media generation did not return an output." }
                )
            }

            finishFlag.set(true)
            cancelTicker()

            val elapsed = (monotonicNowMs() - startElapsedMs).coerceAtLeast(1L)
            val finalMarkdown = buildString {
                val txt = textJobResult?.finalAnswerMarkdown?.trim().orEmpty()
                if (txt.isNotBlank()) {
                    append(txt)
                    if (mediaNarrative.isNotBlank()) {
                        append("\n\n---\n\n")
                        append(mediaNarrative)
                    }
                } else {
                    append(mediaNarrative.ifBlank { "Generated inline media." })
                }
            }
            val codeArtifacts = textJobResult?.artifacts.orEmpty()
            val encodedArtifactsJson = com.example.multimodal.InlineMediaArtifactCodec.encodeCombinedJson(
                codeFiles = codeArtifacts,
                mediaArtifacts = inlineMediaList
            )
            synchronized(snapshotLock) {
                updateLatestText(finalMarkdown)
            }

            val finalModelBadge = inlineMediaList.firstOrNull()?.modelBadge ?: pinnedEngineLabel
            withContext(NonCancellable) {
                if (codeArtifacts.isNotEmpty() || !textJobResult?.previewHtml.isNullOrBlank()) {
                    val validation = textJobResult?.codeValidation
                        ?: FrameworkTemplateRegistry.validateForFramework(
                            activeFramework,
                            codeArtifacts,
                            textJobResult?.previewHtml
                        )
                    workspaceManager.updateFromTurnOutput(
                        conversationId = targetConvId,
                        markdownResponse = finalMarkdown,
                        files = codeArtifacts,
                        previewHtml = textJobResult?.previewHtml,
                        validation = validation,
                        summaryNote = basePrompt.take(80),
                        targetFramework = activeFramework
                    )
                }
                conversationRepository.upsertAssistantProgress(
                    conversationId = targetConvId,
                    messageId = assistantMessageId,
                    createdAtTimestamp = assistantCreatedAt,
                    content = finalMarkdown,
                    taskCategory = if (wantsVideoMedia) "Inline Video" else "Inline Image",
                    routingSummary = "OMNI INLINE • $finalModelBadge • ${elapsed}ms",
                    latencyMs = elapsed,
                    isError = false,
                    thinkingMode = activeThinking.displayName,
                    ensembleMode = "INLINE_OMNI_MEDIA",
                    traces = textJobResult?.traces.orEmpty(),
                    artifacts = codeArtifacts,
                    rawArtifactsJson = encodedArtifactsJson,
                    previewHtml = textJobResult?.previewHtml,
                    modelDisplayName = pinnedEngineLabel,
                    terminalState = TaskState.COMPLETED.name,
                    syncToCloud = true
                )
                generationRegistry.complete(targetConvId, requestId)
            }

            val finishedMixState = SuperMixExecutionState(
                isRunning = false,
                activeEngineName = pinnedEngineLabel,
                currentStage = SuperMixStage.COMPLETED,
                progressPercent = 100,
                elapsedMillis = elapsed,
                remainingStepsSummary = "Completed",
                topologyLabel = com.example.orchestration.ExecutionTopology.INLINE_OMNI_MEDIA.label,
                activePoolSummary = finalModelBadge
            )
            if (isViewingThisConversation()) {
                _superMixExecutionState.value = finishedMixState
                _uiState.update {
                    it.copy(
                        isGenerating = false,
                        activeRequestId = null,
                        activeAssistantMessageId = null,
                        taskState = TaskState.COMPLETED,
                        streamingText = "",
                        streamingThinkingText = "",
                        statusBanner = null,
                        streamingModelLabel = null,
                        thinkingCompletedDurationMs = elapsed,
                        allModelsExhaustedRetryUntilMs = null,
                        superMixExecutionState = finishedMixState,
                        latencyByMessageId = it.latencyByMessageId + (assistantMessageId to elapsed)
                    )
                }
            }
            return true
        } finally {
            runCatching { tempRefFile?.delete() }
        }
    }

    private suspend fun generateSingleInlineMedia(
        wantsVideo: Boolean,
        expandedPrompt: String,
        aspectRatio: String,
        referenceImagePath: String?,
        referenceBitmap: Bitmap?,
        requestId: String,
        startElapsedMs: Long,
        pinnedEngineLabel: String,
        isViewingThisConversation: () -> Boolean
    ): Pair<com.example.multimodal.InlineMediaArtifact?, String> {
        val ctx = applicationContext ?: return null to "Application context unavailable."
        if (!wantsVideo) {
            val imgRepo = carbonImageRepository ?: return null to "Image repository unavailable."
            val refs = withContext(Dispatchers.IO) {
                buildList {
                    if (referenceBitmap != null) {
                        val b64 = com.example.multimodal.image.BoundedBitmapDecoder.encodeBitmapToBoundedJpegBase64(
                            bitmap = referenceBitmap,
                            maxEdgePx = com.example.multimodal.image.BoundedBitmapDecoder.DEFAULT_REF_MAX_EDGE_PX,
                            quality = com.example.multimodal.image.BoundedBitmapDecoder.DEFAULT_REF_JPEG_QUALITY,
                            maxBytes = com.example.multimodal.image.BoundedBitmapDecoder.DEFAULT_REF_MAX_BYTES
                        )
                        if (!b64.isNullOrBlank()) {
                            add(
                                com.example.multimodal.image.CarbonImageReference(
                                    localPath = referenceImagePath.orEmpty(),
                                    role = com.example.multimodal.image.CarbonImageReferenceRole.SUBJECT,
                                    mimeType = "image/jpeg",
                                    dataBase64 = b64
                                )
                            )
                        }
                    } else if (!referenceImagePath.isNullOrBlank()) {
                        val refFile = File(referenceImagePath)
                        if (refFile.exists() && refFile.length() > 0L) {
                            val b64 = com.example.multimodal.image.BoundedBitmapDecoder.encodeBoundedReferenceJpegBase64(
                                file = refFile,
                                maxEdgePx = com.example.multimodal.image.BoundedBitmapDecoder.DEFAULT_REF_MAX_EDGE_PX,
                                quality = com.example.multimodal.image.BoundedBitmapDecoder.DEFAULT_REF_JPEG_QUALITY,
                                maxBytes = com.example.multimodal.image.BoundedBitmapDecoder.DEFAULT_REF_MAX_BYTES
                            )
                            if (!b64.isNullOrBlank()) {
                                add(
                                    com.example.multimodal.image.CarbonImageReference(
                                        localPath = refFile.absolutePath,
                                        role = com.example.multimodal.image.CarbonImageReferenceRole.SUBJECT,
                                        mimeType = "image/jpeg",
                                        dataBase64 = b64
                                    )
                                )
                            }
                        }
                    }
                }
            }
            val planResult = runCatching {
                imgRepo.planImageParallelFusion(
                    prompt = expandedPrompt,
                    routingMode = com.example.multimodal.image.CarbonImageRoutingMode.AUTO,
                    aspectRatio = aspectRatio,
                    resolution = "1K",
                    outputFormat = "png",
                    background = "opaque",
                    numberOfImages = 1,
                    references = refs
                )
            }.getOrNull()

            if (isViewingThisConversation()) {
                val stageState = SuperMixExecutionState(
                    isRunning = true,
                    activeEngineName = pinnedEngineLabel,
                    currentStage = SuperMixStage.DEEP_SYNTHESIS,
                    progressPercent = 58,
                    elapsedMillis = (monotonicNowMs() - startElapsedMs).coerceAtLeast(0L),
                    remainingStepsSummary = "Generating image via ${planResult?.fusedBrainLabel ?: "Lumina Apex-X"}...",
                    topologyLabel = com.example.orchestration.ExecutionTopology.INLINE_OMNI_MEDIA.label,
                    activePoolSummary = "Lumina Image"
                )
                updateSuperMixState(stageState)
            }

            val genRes = imgRepo.generateFreeSuperMixParallel(
                prompt = expandedPrompt,
                blueprint = planResult?.mergedPlan?.blueprint,
                aspectRatio = aspectRatio,
                resolution = "1K",
                outputFormat = "png",
                background = "opaque",
                references = refs
            ).recoverCatching {
                imgRepo.generateImage(
                    prompt = expandedPrompt,
                    thinkingMode = com.example.multimodal.image.VisualThinkingMode.HIGH_VISUAL,
                    routingMode = com.example.multimodal.image.CarbonImageRoutingMode.AUTO,
                    aspectRatio = aspectRatio,
                    resolution = "1K",
                    outputFormat = "png",
                    background = "opaque",
                    numberOfImages = 1,
                    references = refs,
                    confirmPaidRender = false
                ).getOrThrow()
            }

            val ok = genRes.getOrElse { err ->
                return null to (err.localizedMessage ?: "Inline image generation failed.")
            }
            val primary = ok.savedArtifacts.firstOrNull()
                ?: return null to "Image generator returned zero image artifacts."
            val winner = ok.parallelCandidates.firstOrNull()
            val badge = ok.fusedEngineSummary?.ifBlank { null }
                ?: winner?.backendLabel?.ifBlank { null }
                ?: ok.modelId
            val artifact = com.example.multimodal.InlineMediaArtifact(
                kind = com.example.multimodal.InlineMediaKind.IMAGE,
                filePath = primary.localPath,
                mimeType = primary.mimeType,
                prompt = expandedPrompt,
                modelBadge = badge,
                aspectRatio = aspectRatio,
                width = winner?.width ?: 0,
                height = winner?.height ?: 0
            )
            val summary = "Generated image for **${expandedPrompt.take(90)}** via `$badge` ($0.00 tier)."
            return artifact to summary
        } else {
            val credStore = credentialStore ?: return null to "Credentials store unavailable for video generation."
            val chronosEngine = com.example.multimodal.video.ChronosApexVEngine(
                context = ctx,
                credentialStore = credStore,
                gatewayBaseUrlProvider = { AppPreferences.effectiveGatewayBaseUrl(preferences.value) },
                authCredentialProvider = { forceRefresh ->
                    providerManager.smartGatewayAdapter?.resolveCredential(forceRefresh)
                }
            )
            val chronosRes = chronosEngine.generate(
                rawPrompt = expandedPrompt,
                aspectRatio = aspectRatio,
                durationSeconds = 8,
                referenceImagePath = referenceImagePath,
                thinkingLevel = _uiState.value.thinkingLevelOverride,
                genre = com.example.multimodal.video.ChronosGenre.AUTO,
                voiceoverMuted = false,
                autoAdaptiveThinking = true
            ) { stage, pct, msg ->
                if (isViewingThisConversation()) {
                    val stageEnum = when {
                        pct >= 85 -> SuperMixStage.EXTRACTING_PREVIEW
                        pct >= 30 -> SuperMixStage.DEEP_SYNTHESIS
                        else -> SuperMixStage.PARALLEL_THINKING
                    }
                    updateSuperMixState(
                        SuperMixExecutionState(
                            isRunning = true,
                            activeEngineName = pinnedEngineLabel,
                            currentStage = stageEnum,
                            progressPercent = pct.coerceIn(10, 96),
                            elapsedMillis = (monotonicNowMs() - startElapsedMs).coerceAtLeast(0L),
                            remainingStepsSummary = "$stage: $msg",
                            topologyLabel = com.example.orchestration.ExecutionTopology.INLINE_OMNI_MEDIA.label,
                            activePoolSummary = "Chronos Video"
                        )
                    )
                    _uiState.update {
                        if (it.activeRequestId != requestId) it
                        else it.copy(statusBanner = msg)
                    }
                }
            }

            val result = chronosRes.getOrElse { err ->
                return null to (err.localizedMessage ?: "Inline video generation failed.")
            }
            val valid = com.example.multimodal.video.StoryboardMp4Renderer.validateMp4Integrity(result.file)
            if (!valid.isValid) {
                return null to "Rendered MP4 failed integrity check (${valid.reason ?: "corrupt"})."
            }
            val vidId = "inline_vid_${System.currentTimeMillis()}"
            runCatching {
                videoHistoryDao?.upsert(
                    com.example.database.VideoHistoryEntity(
                        id = vidId,
                        title = result.plan.title.ifBlank { expandedPrompt.take(48) },
                        prompt = expandedPrompt,
                        genre = "INLINE",
                        aspectRatio = aspectRatio,
                        targetDurationMs = 8_000L,
                        actualDurationMs = 8_000L,
                        filePath = result.file.absolutePath,
                        modelBadge = result.backendLabel,
                        chaptersCount = result.plan.scenes.size.coerceAtLeast(1)
                    )
                )
            }
            val artifact = com.example.multimodal.InlineMediaArtifact(
                kind = com.example.multimodal.InlineMediaKind.VIDEO,
                filePath = result.file.absolutePath,
                mimeType = "video/mp4",
                prompt = expandedPrompt,
                modelBadge = result.provenanceChip.ifBlank { result.backendLabel },
                aspectRatio = aspectRatio,
                durationSec = 8
            )
            val fallbackNote = result.fallbackBannerMessage?.takeIf { it.isNotBlank() }?.let { "\n\n_$it" }.orEmpty()
            val summary = "Generated **${result.plan.title.ifBlank { "Video Sequence" }}** via `${result.backendLabel}` ($0.00 tier).$fallbackNote"
            return artifact to summary
        }
    }

    class Factory(
        private val engine: SuperMixedEngine,
        private val conversationRepository: ConversationRepository,
        private val preferencesRepository: AppPreferencesRepository,
        private val providerManager: ProviderManager,
        private val quotaManager: QuotaManager? = null,
        private val performanceEvaluator: ModelPerformanceEvaluator? = null,
        private val quotaRecoveryManager: QuotaRecoveryManager? = null,
        private val workspaceManager: ProjectWorkspaceManager = ProjectWorkspaceManager(ProjectVersionManager(null)),
        private val gitHubImportService: GitHubImportService = GitHubImportService(),
        private val googleDriveImportService: GoogleDriveImportService = GoogleDriveImportService(),
        private val credentialStore: SecureCredentialStore? = null,
        private val costGovernanceManager: CostGovernanceManager? = null,
        private val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        private val generationRegistry: BackgroundGenerationRegistry = BackgroundGenerationRegistry(),
        private val geminiTestRunner: GeminiTestRunner? = null,
        private val networkMonitor: NetworkMonitor? = null,
        private val liveNetEngine: LiveNetEngine? = null,
        private val ownerModelVaultStore: com.example.fusion.OwnerModelVaultStore? = null,
        private val activeModelHealthManager: ActiveModelHealthManager? = null,
        private val modelCooldownRegistry: com.example.quota.ModelCooldownRegistry? = null,
        private val carbonImageRepository: com.example.multimodal.image.CarbonImageRepository? = null,
        private val carbonVideoRepository: com.example.multimodal.video.CarbonVideoRepository? = null,
        private val applicationContext: Context? = null,
        private val mediaJobDao: com.example.database.MediaJobDao? = null,
        private val videoHistoryDao: com.example.database.VideoHistoryDao? = null,
        private val deepResearchEngine: com.example.research.SuperMixedResearchEngine = com.example.research.SuperMixedResearchEngine()
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ChatViewModel(
                engine = engine,
                conversationRepository = conversationRepository,
                preferencesRepository = preferencesRepository,
                providerManager = providerManager,
                quotaManager = quotaManager,
                performanceEvaluator = performanceEvaluator,
                quotaRecoveryManager = quotaRecoveryManager,
                workspaceManager = workspaceManager,
                gitHubImportService = gitHubImportService,
                googleDriveImportService = googleDriveImportService,
                credentialStore = credentialStore,
                costGovernanceManager = costGovernanceManager,
                appScope = appScope,
                generationRegistry = generationRegistry,
                geminiTestRunner = geminiTestRunner,
                networkMonitor = networkMonitor,
                liveNetEngine = liveNetEngine,
                ownerModelVaultStore = ownerModelVaultStore,
                activeModelHealthManager = activeModelHealthManager,
                modelCooldownRegistry = modelCooldownRegistry,
                carbonImageRepository = carbonImageRepository,
                carbonVideoRepository = carbonVideoRepository,
                applicationContext = applicationContext,
                mediaJobDao = mediaJobDao,
                videoHistoryDao = videoHistoryDao,
                deepResearchEngine = deepResearchEngine
            ) as T
        }
    }

    fun setNetMode(mode: NetMode) {
        _uiState.update { it.copy(netMode = mode) }
        viewModelScope.launch {
            preferencesRepository.setDefaultNetMode(mode)
        }
    }

    fun cycleNetMode() {
        val next = when (_uiState.value.netMode) {
            NetMode.OFF -> NetMode.AUTO
            NetMode.AUTO -> NetMode.LIVE
            NetMode.LIVE -> NetMode.OFF
        }
        setNetMode(next)
    }

    companion object {
        const val MAX_UPLOAD_BYTES = 2 * 1024 * 1024
        private val BLOCKED_ATTACHMENT_EXTENSIONS = setOf("exe", "apk", "dex", "jar", "so", "bin", "class", "dll")
    }
}
