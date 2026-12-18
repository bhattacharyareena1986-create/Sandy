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
import com.example.benchmark.ModelPerformanceEvaluator
import com.example.data.models.ActivityEventItem
import com.example.data.models.AttachedFileItem
import com.example.data.models.AttachmentImportState
import com.example.data.models.AttachmentSource
import com.example.data.models.ExecutionStepItem
import com.example.data.models.PipelineEvent
import com.example.data.models.PowerStop
import com.example.data.models.ProjectCreationType
import com.example.data.models.TargetFramework
import com.example.data.models.TaskState
import com.example.data.models.TaskStateMachine
import com.example.data.models.ThinkingMode
import com.example.database.ConversationEntity
import com.example.database.DeferredTaskEntity
import com.example.database.MessageEntity
import com.example.fusion.CarbonFusionResearchRegistry
import com.example.fusion.CostGovernanceManager
import com.example.fusion.CostGovernanceSnapshot
import com.example.fusion.EngineControlOverrides
import com.example.fusion.EngineOperationalStatus
import com.example.fusion.EngineRuntimeStatus
import com.example.fusion.ModelAccessVerificationMatrix
import com.example.models.HostingProvider
import com.example.models.RankedModelItem
import com.example.orchestration.IntelligentRouter
import com.example.orchestration.QuotaManager
import com.example.orchestration.SuperMixedEngine
import com.example.providers.ChatTurn
import com.example.providers.ProviderManager
import com.example.quota.QuotaCooldownInfo
import com.example.quota.QuotaRecoveryManager
import com.example.repositories.AppPreferences
import com.example.repositories.AppPreferencesRepository
import com.example.repositories.ConversationRepository
import com.example.research.DriveFileEntry
import com.example.research.GitHubImportService
import com.example.research.GoogleDriveImportService
import com.example.security.SecureCredentialStore
import com.example.workspace.FrameworkTemplateRegistry
import com.example.workspace.ProjectVersionManager
import com.example.workspace.ProjectWorkspaceManager
import com.example.workspace.ProjectWorkspaceState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    val taskState: TaskState = TaskState.DRAFT,
    val statusBanner: String? = null,
    val streamingText: String = "",
    val streamingModelLabel: String? = null,
    val activeFreeProviderCount: Int = 1,
    val selectedModelId: String = IntelligentRouter.SUPER_MIXED_ENGINE_ID,
    val thinkingMode: ThinkingMode = ThinkingMode.CRITICAL,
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
    val costGovernanceSnapshot: CostGovernanceSnapshot = CostGovernanceSnapshot()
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
    private val costGovernanceManager: CostGovernanceManager? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private val searchQueryFlow = MutableStateFlow("")
    private val activeConvIdFlow = MutableStateFlow<String?>(null)

    val preferences: StateFlow<AppPreferences> = preferencesRepository.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), AppPreferences())

    val conversations: StateFlow<List<ConversationEntity>> = searchQueryFlow
        .flatMapLatest { query -> conversationRepository.searchConversations(query) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val messages: StateFlow<List<MessageEntity>> = activeConvIdFlow
        .flatMapLatest { convId ->
            if (convId == null) flowOf(emptyList())
            else conversationRepository.observeMessages(convId)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val workspaceState: StateFlow<ProjectWorkspaceState> = workspaceManager.state

    val deferredTasks: StateFlow<List<DeferredTaskEntity>> =
        quotaRecoveryManager?.deferredTasks ?: MutableStateFlow(emptyList())

    val cooldowns: StateFlow<Map<com.example.models.HostingProvider, QuotaCooldownInfo>> =
        quotaRecoveryManager?.cooldowns ?: MutableStateFlow(emptyMap())

    private var generationJob: Job? = null

    init {
        refreshActiveProviderCount()
        _uiState.update {
            it.copy(
                isGitHubTokenSaved = !credentialStore?.getGitHubToken().isNullOrBlank(),
                isDriveConnected = !credentialStore?.getGoogleDriveToken().isNullOrBlank()
            )
        }
        viewModelScope.launch {
            preferencesRepository.preferencesFlow.collect { prefs ->
                workspaceManager.switchTargetFramework(prefs.targetFramework, clearExistingArtifacts = false)
                _uiState.update { current ->
                    current.copy(
                        selectedModelId = prefs.selectedEngineId,
                        thinkingMode = prefs.defaultThinkingMode,
                        powerStop = prefs.defaultPowerStop,
                        targetFramework = prefs.targetFramework
                    )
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
    }

    fun refreshActiveProviderCount() {
        val configured = providerManager.getConfiguredProviders()
        quotaRecoveryManager?.recomputeUnifiedAvailability(configured)
        val count = configured.size
        val runtimeStatus = engine.computeRuntimeStatus()
        _uiState.update {
            it.copy(
                activeFreeProviderCount = count,
                isUnifiedEngineAvailable = quotaRecoveryManager?.isUnifiedEngineAvailable?.value ?: (count > 0),
                engineRuntimeStatus = runtimeStatus
            )
        }
        recomputeCarbonFusionStatus()
        refreshRankedModels()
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
        val claudeFableMatrix = CarbonFusionResearchRegistry.evaluateFrontierAccess(
            modelId = CarbonFusionResearchRegistry.CLAUDE_FABLE_5_2_MODEL_ID,
            displayName = "Anthropic Claude Fable 5.2",
            provider = HostingProvider.ANTHROPIC_DIRECT,
            hasKey = hasAnthropicKey,
            probeSucceeded = if (hasAnthropicKey) null else false,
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

        val matrices = listOf(geminiCarbonMatrix, claudeFableMatrix, astraMatrix, neonMatrix, opusMatrix)
        val (overallStatus, overallDetail) = CarbonFusionResearchRegistry.computeCarbonFusionOverallStatus(
            freeHealthyProviderCount = healthyFreeCount,
            isGenerating = generating,
            lastRunFailed = lastRunFailed,
            geminiCarbonAccess = geminiCarbonMatrix,
            claudeFableAccess = claudeFableMatrix,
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
        _uiState.update { it.copy(topRankedModels = ranked) }
    }

    fun selectModelOrUnifiedEngine(modelId: String) {
        _uiState.update { it.copy(selectedModelId = modelId, errorBanner = null) }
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
        stopGeneration()
        activeConvIdFlow.value = null
        viewModelScope.launch {
            workspaceManager.loadForConversation(null)
        }
        _uiState.update {
            it.copy(
                activeConversationId = null,
                attachedBitmap = null,
                attachedImageUri = null,
                attachedFiles = emptyList(),
                activeStarterCard = null,
                taskState = TaskState.DRAFT,
                streamingText = "",
                statusBanner = null,
                executionSteps = emptyList(),
                activityEvents = emptyList(),
                lookedThroughFiles = 0,
                editedFiles = 0,
                thinkingStartedAtMs = null,
                thinkingCompletedDurationMs = null,
                errorBanner = null
            )
        }
    }

    fun selectConversation(conversationId: String) {
        stopGeneration()
        activeConvIdFlow.value = conversationId
        viewModelScope.launch {
            val existingMsgs = conversationRepository.getMessagesOnce(conversationId)
            val latestAssistant = existingMsgs.lastOrNull { it.role == "assistant" }
            workspaceManager.loadForConversation(conversationId, latestAssistant?.takeIf { !it.isError }?.content)
            val restoredSteps = ConversationRepository.decodeStepsJson(latestAssistant?.stepsJson)
            val restoredActivity = ConversationRepository.decodeActivityEventsJson(latestAssistant?.activityEventsJson)
            val restoredTaskState = latestAssistant?.terminalState
                ?.let { raw -> runCatching { TaskState.valueOf(raw) }.getOrNull() }
                ?: if (latestAssistant != null) {
                    if (latestAssistant.isError) TaskState.FAILED else TaskState.COMPLETED
                } else {
                    TaskState.DRAFT
                }
            _uiState.update {
                it.copy(
                    executionSteps = restoredSteps,
                    activityEvents = restoredActivity,
                    taskState = restoredTaskState,
                    thinkingCompletedDurationMs = latestAssistant?.latencyMs
                )
            }
        }
        _uiState.update {
            it.copy(
                activeConversationId = conversationId,
                streamingText = "",
                statusBanner = null,
                executionSteps = emptyList(),
                activityEvents = emptyList(),
                taskState = TaskState.DRAFT,
                thinkingStartedAtMs = null,
                thinkingCompletedDurationMs = null,
                errorBanner = null
            )
        }
    }

    fun deleteConversation(conversationId: String) {
        viewModelScope.launch {
            if (_uiState.value.activeConversationId == conversationId) {
                startNewConversation()
            }
            conversationRepository.deleteConversation(conversationId)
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
        val errors = workspaceState.value.runtimeConsoleErrors
        val validationErrors = workspaceState.value.codeValidation?.errors.orEmpty()
        val combined = (errors + validationErrors).distinct()
        if (combined.isEmpty()) return
        val fixPrompt = buildString {
            appendLine("Fix the following preview runtime / validation error(s) in the generated app code and return the complete updated code cleanly:")
            combined.forEach { appendLine("- $it") }
        }
        sendPrompt(overridePrompt = fixPrompt)
    }

    fun sendPrompt(overridePrompt: String? = null) {
        val currentState = _uiState.value
        if (currentState.isGenerating) return

        val text = (overridePrompt ?: currentState.promptInput).trim()
        val attachedBitmap = currentState.attachedBitmap
        val attachedUri = currentState.attachedImageUri
        val importedBlocks = currentState.importedContextAttachments
        if (text.isEmpty() && attachedBitmap == null && importedBlocks.isEmpty()) return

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

        generationJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isGenerating = true,
                    activeRequestId = requestId,
                    taskState = TaskState.QUEUED,
                    streamingText = "",
                    statusBanner = "Understand & Decompose...",
                    streamingModelLabel = null,
                    executionSteps = emptyList(),
                    activityEvents = emptyList(),
                    lookedThroughFiles = initialLookedThrough,
                    editedFiles = 0,
                    thinkingStartedAtMs = startElapsedMs,
                    thinkingCompletedDurationMs = null,
                    allModelsExhaustedRetryUntilMs = null,
                    errorBanner = null,
                    carbonFusionStatus = EngineOperationalStatus.RUNNING,
                    carbonFusionStatusDetail = "Carbon Fusion orchestration actively running."
                )
            }

            try {
                val convId = currentState.activeConversationId
                    ?: conversationRepository.createConversation(basePrompt).id.also { newId ->
                        activeConvIdFlow.value = newId
                        _uiState.update { it.copy(activeConversationId = newId) }
                    }

                val priorMessages = conversationRepository.getMessagesOnce(convId)
                val historyTurns = priorMessages
                    .filter { !it.isError && it.content.isNotBlank() }
                    .map { ChatTurn(role = it.role, text = it.content) }

                conversationRepository.appendMessage(
                    conversationId = convId,
                    role = "user",
                    content = basePrompt,
                    attachmentUri = attachedUri
                )

                val prefs = preferences.value
                val activeThinking = currentState.thinkingMode
                val activePower = currentState.powerStop
                val activeFramework = currentState.targetFramework
                val activeEngineId = currentState.selectedModelId

                engine.processPrompt(
                    prompt = effectivePromptForEngine,
                    history = historyTurns,
                    imageBitmap = attachedBitmap,
                    collaborationEnabled = prefs.multiModelCollaborationEnabled,
                    thinkingMode = activeThinking,
                    powerStop = activePower,
                    targetFramework = activeFramework,
                    workspaceFileCount = initialLookedThrough,
                    selectedModelId = activeEngineId,
                    preferredLanguage = prefs.preferredLanguage,
                    engineOverrides = currentState.engineOverrides
                ).collect { event ->
                    if (_uiState.value.activeRequestId != requestId) return@collect
                    when (event) {
                        is PipelineEvent.TaskStateChanged -> {
                            _uiState.update { current ->
                                val shouldFreeze = !TaskStateMachine.isActiveTimerRunning(event.state)
                                current.copy(
                                    taskState = event.state,
                                    statusBanner = event.detail ?: event.state.displayName,
                                    thinkingCompletedDurationMs = if (shouldFreeze && current.thinkingCompletedDurationMs == null) {
                                        (monotonicNowMs() - startElapsedMs).coerceAtLeast(0L)
                                    } else {
                                        current.thinkingCompletedDurationMs
                                    }
                                )
                            }
                        }
                        is PipelineEvent.ActivityLogged -> {
                            _uiState.update { current ->
                                current.copy(activityEvents = (current.activityEvents + event.event).takeLast(50))
                            }
                        }
                        is PipelineEvent.StageStarted -> {
                            _uiState.update {
                                it.copy(statusBanner = "${event.stage}: ${event.message}")
                            }
                        }
                        is PipelineEvent.StepUpdate -> {
                            _uiState.update { state ->
                                val mutable = state.executionSteps.toMutableList()
                                val existingIdx = mutable.indexOfFirst { it.stepId == event.stepId }
                                val item = ExecutionStepItem(
                                    stepId = event.stepId,
                                    label = event.label,
                                    status = event.status,
                                    detail = event.detail
                                )
                                if (existingIdx >= 0) {
                                    mutable[existingIdx] = item
                                } else {
                                    mutable.add(item)
                                }
                                state.copy(executionSteps = mutable)
                            }
                        }
                        is PipelineEvent.WorkspaceFileStats -> {
                            _uiState.update {
                                it.copy(
                                    lookedThroughFiles = event.lookedThroughFiles,
                                    editedFiles = event.editedFiles
                                )
                            }
                        }
                        is PipelineEvent.SilentModelCooldown -> {
                            refreshRankedModels()
                        }
                        is PipelineEvent.AllModelsExhausted -> {
                            val stoppedAt = (monotonicNowMs() - startElapsedMs).coerceAtLeast(0L)
                            _uiState.update {
                                it.copy(
                                    taskState = TaskState.WAITING_FOR_QUOTA_RESET,
                                    thinkingCompletedDurationMs = stoppedAt,
                                    allModelsExhaustedRetryUntilMs = System.currentTimeMillis() + event.retryInMs,
                                    errorBanner = null
                                )
                            }
                        }
                        is PipelineEvent.TokenChunk -> {
                            _uiState.update {
                                it.copy(streamingText = it.streamingText + event.text)
                            }
                        }
                        is PipelineEvent.ProviderFinished -> {
                            _uiState.update {
                                it.copy(
                                    streamingModelLabel = event.trace.modelId,
                                    statusBanner = "${event.trace.originCompany} (${event.trace.modelId}) • ${event.trace.status} • ${event.trace.latencyMs}ms"
                                )
                            }
                        }
                        is PipelineEvent.Completed -> {
                            val validation = event.codeValidation
                                ?: FrameworkTemplateRegistry.validateForFramework(activeFramework, event.artifacts, event.previewHtml)
                            workspaceManager.updateFromTurnOutput(
                                conversationId = convId,
                                markdownResponse = event.finalAnswerMarkdown,
                                files = event.artifacts,
                                previewHtml = event.previewHtml,
                                validation = validation,
                                summaryNote = basePrompt.take(80),
                                targetFramework = activeFramework
                            )
                            val researchNote = event.researchSummary?.let { " • Research=${it.performedLiveSearch}" }.orEmpty()
                            val succeededSubModels = event.traces
                                .filter { it.status == "SUCCESS" }
                                .map { it.modelId }
                                .distinct()
                            val subModelsNote = succeededSubModels.takeIf { it.isNotEmpty() }
                                ?.joinToString(" + ")
                                ?.let { " • Models: $it" }
                                .orEmpty()
                            val finalSteps = event.steps.ifEmpty { _uiState.value.executionSteps }
                            val finalActivity = event.activityEvents.ifEmpty { _uiState.value.activityEvents }
                            conversationRepository.appendMessage(
                                conversationId = convId,
                                role = "assistant",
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
                                activityEvents = finalActivity
                            )
                            refreshActiveProviderCount()
                            val backingModels = event.traces
                                .map { "${it.originCompany} / ${it.modelId} (${it.status})" }
                                .distinct()
                            val completedElapsed = (monotonicNowMs() - startElapsedMs).coerceAtLeast(event.totalLatencyMs)
                            _uiState.update {
                                it.copy(
                                    isGenerating = false,
                                    activeRequestId = null,
                                    taskState = event.taskState,
                                    streamingText = "",
                                    statusBanner = null,
                                    streamingModelLabel = null,
                                    executionSteps = finalSteps,
                                    activityEvents = finalActivity,
                                    lookedThroughFiles = event.lookedThroughFiles,
                                    editedFiles = event.editedFiles,
                                    thinkingCompletedDurationMs = completedElapsed,
                                    allModelsExhaustedRetryUntilMs = null,
                                    lastTurnBackingModels = backingModels
                                )
                            }
                        }
                        is PipelineEvent.Error -> {
                            val stoppedAt = (monotonicNowMs() - startElapsedMs).coerceAtLeast(0L)
                            val errState = when (event.code) {
                                "ALL_MODELS_EXHAUSTED" -> TaskState.WAITING_FOR_QUOTA_RESET
                                "BUDGET_EXCEEDED" -> TaskState.WAITING_FOR_BUDGET_APPROVAL
                                "PAID_OPT_IN_REQUIRED",
                                "OWNER_APPROVAL_REQUIRED",
                                "COMMERCIAL_PROVIDER_NOT_CONFIGURED" -> TaskState.WAITING_FOR_AUTHORIZATION
                                else -> TaskState.FAILED
                            }
                            if (event.code != "ALL_MODELS_EXHAUSTED") {
                                conversationRepository.appendMessage(
                                    conversationId = convId,
                                    role = "assistant",
                                    content = event.message,
                                    taskCategory = "Error",
                                    routingSummary = "Failed [${event.code}]",
                                    latencyMs = stoppedAt,
                                    isError = true,
                                    terminalState = errState.name,
                                    steps = _uiState.value.executionSteps,
                                    activityEvents = _uiState.value.activityEvents
                                )
                            }
                            _uiState.update {
                                it.copy(
                                    isGenerating = false,
                                    activeRequestId = null,
                                    taskState = errState,
                                    streamingText = "",
                                    statusBanner = null,
                                    streamingModelLabel = null,
                                    thinkingCompletedDurationMs = stoppedAt,
                                    errorBanner = if (event.code == "ALL_MODELS_EXHAUSTED") null else event.message
                                )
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
                val partial = _uiState.value.streamingText.trim()
                val convId = _uiState.value.activeConversationId
                val cancelledElapsed = (monotonicNowMs() - startElapsedMs).coerceAtLeast(0L)
                if (partial.isNotEmpty() && convId != null) {
                    conversationRepository.appendMessage(
                        conversationId = convId,
                        role = "assistant",
                        content = "$partial\n\n_(Generation stopped by user)_",
                        routingSummary = "Stopped by user",
                        latencyMs = cancelledElapsed,
                        isError = false,
                        terminalState = TaskState.CANCELLED.name,
                        steps = _uiState.value.executionSteps,
                        activityEvents = _uiState.value.activityEvents
                    )
                }
                _uiState.update {
                    it.copy(
                        isGenerating = false,
                        activeRequestId = null,
                        taskState = TaskState.CANCELLED,
                        streamingText = "",
                        statusBanner = null,
                        streamingModelLabel = null,
                        thinkingCompletedDurationMs = cancelledElapsed
                    )
                }
                throw e
            } catch (e: Exception) {
                val failedElapsed = (monotonicNowMs() - startElapsedMs).coerceAtLeast(0L)
                _uiState.update {
                    it.copy(
                        isGenerating = false,
                        activeRequestId = null,
                        taskState = TaskState.FAILED,
                        streamingText = "",
                        statusBanner = null,
                        streamingModelLabel = null,
                        thinkingCompletedDurationMs = failedElapsed,
                        errorBanner = e.localizedMessage ?: "Failed to generate response."
                    )
                }
            }
        }
    }

    fun stopGeneration() {
        val elapsed = _uiState.value.thinkingStartedAtMs?.let { (monotonicNowMs() - it).coerceAtLeast(0L) }
        generationJob?.cancel()
        generationJob = null
        _uiState.update {
            it.copy(
                isGenerating = false,
                activeRequestId = null,
                taskState = if (it.isGenerating) TaskState.CANCELLED else it.taskState,
                thinkingCompletedDurationMs = it.thinkingCompletedDurationMs ?: elapsed,
                statusBanner = null
            )
        }
    }

    fun regenerateLastResponse() {
        if (_uiState.value.isGenerating) return
        val currentMessages = messages.value
        val lastUserMsg = currentMessages.lastOrNull { it.role == "user" } ?: return
        val lastAssistantMsg = currentMessages.lastOrNull()
        viewModelScope.launch {
            if (lastAssistantMsg != null && lastAssistantMsg.role == "assistant") {
                conversationRepository.deleteMessage(lastAssistantMsg.id)
            }
            sendPrompt(overridePrompt = lastUserMsg.content)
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
        context.contentResolver.openInputStream(uri)?.use { stream ->
            val original = BitmapFactory.decodeStream(stream) ?: return@runCatching null
            val width = original.width
            val height = original.height
            if (width <= maxDim && height <= maxDim) return@runCatching original
            val scale = maxDim.toFloat() / maxOf(width, height).toFloat()
            val targetW = (width * scale).toInt().coerceAtLeast(1)
            val targetH = (height * scale).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(original, targetW, targetH, true).also {
                if (it != original) original.recycle()
            }
        }
    }.getOrNull()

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
        private val costGovernanceManager: CostGovernanceManager? = null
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
                costGovernanceManager = costGovernanceManager
            ) as T
        }
    }

    companion object {
        const val MAX_UPLOAD_BYTES = 2 * 1024 * 1024
        private val BLOCKED_ATTACHMENT_EXTENSIONS = setOf("exe", "apk", "dex", "jar", "so", "bin", "class", "dll")
    }
}
