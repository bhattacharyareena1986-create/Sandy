package com.example.di

import android.content.Context
import com.example.R
import com.example.audit.APIRequestInspector
import com.example.audit.CapabilityExecutionVerifier
import com.example.audit.GeminiTestRunner
import com.example.audit.ModelCapabilityManager
import com.example.audit.ModelPowerAuditEngine
import com.example.audit.ModelVerificationRunner
import com.example.benchmark.ModelBenchmarkEngine
import com.example.benchmark.ModelPerformanceEvaluator
import com.example.database.SuperMixedDatabase
import com.example.database.UsageRecordEntity
import com.example.fusion.ApiKeyVaultRouter
import com.example.fusion.ContextManagementEngine
import com.example.fusion.CostGovernanceManager
import com.example.fusion.ToolExecutionEngine
import com.example.models.HostingProvider
import com.example.orchestration.ActiveModelHealthManager
import com.example.orchestration.BackgroundGenerationRegistry
import com.example.orchestration.EnsembleCoordinator
import com.example.orchestration.IntelligentRouter
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.orchestration.SuperMixedEngine
import com.example.providers.AIProviderAdapter
import com.example.providers.AnthropicClaudeAdapter
import com.example.providers.FirebaseGeminiAdapter
import com.example.providers.GeminiPlatformAdapter
import com.example.providers.OpenAiCompatibleAdapter
import com.example.providers.OpenAiResponsesAdapter
import com.example.providers.ProviderDiscoveryService
import com.example.providers.ProviderManager
import com.example.quota.DeferredModelExecutionQueue
import com.example.quota.ModelCooldownRegistry
import com.example.quota.QuotaRecoveryManager
import com.example.quota.QuotaRecoveryRuntimeBridge
import com.example.quota.WorkManagerQuotaResetScheduler
import com.example.repositories.AppPreferencesRepository
import com.example.repositories.ConversationRepository
import com.example.repositories.FirestoreSyncRepository
import com.example.repositories.UserMemoryRepository
import com.example.repositories.WorkspaceBackupManager
import com.example.research.GitHubImportService
import com.example.research.GoogleDriveImportService
import com.example.research.SuperMixedResearchEngine
import com.example.security.GoogleAuthManager
import com.example.security.OwnerAuthManager
import com.example.security.SecureCredentialStore
import com.example.workspace.ProjectVersionManager
import com.example.workspace.ProjectWorkspaceManager
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Manual dependency injection container wiring all V3 engines, stores, Cloud Vault,
 * Carbon Fusion Cost Governance, Context Engine, Tool Engine, and commercial/free adapters.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    private val ioExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        android.util.Log.e("AppContainer", "Uncaught IO coroutine error absorbed safely", throwable)
        com.example.crash.CrashGuard.recordCaughtException(appContext, "AppContainer.ioScope", throwable, launchRecovery = false)
    }
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + ioExceptionHandler)
    val applicationScope: CoroutineScope
        get() = ioScope
    val backgroundGenerationRegistry: BackgroundGenerationRegistry by lazy {
        BackgroundGenerationRegistry()
    }

    val isSafeModeActive: Boolean
        get() = com.example.crash.CrashGuard.isSafeModeEnabled(appContext)

    val database: SuperMixedDatabase by lazy { SuperMixedDatabase.getInstance(appContext) }
    val studioVaultDatabase: com.example.database.StudioVaultDatabase by lazy {
        com.example.database.StudioVaultDatabase.getInstance(appContext)
    }
    val studioVaultRepository: com.example.database.StudioVaultRepository by lazy {
        com.example.database.StudioVaultRepository(studioVaultDatabase)
    }
    val preferencesRepository: AppPreferencesRepository by lazy {
        AppPreferencesRepository(appContext)
    }
    val firestore: FirebaseFirestore? by lazy {
        FirestoreSyncRepository.resolveFirestoreInstance(appContext)
    }
    val firestoreSyncRepository: FirestoreSyncRepository by lazy {
        FirestoreSyncRepository(
            db = firestore,
            conversationDao = database.conversationDao(),
            projectVersionDao = database.projectVersionDao(),
            preferencesRepository = preferencesRepository,
            appContext = appContext
        )
    }
    val googleAuthManager: GoogleAuthManager by lazy {
        GoogleAuthManager(appContext)
    }
    val conversationRepository: ConversationRepository by lazy {
        ConversationRepository(database.conversationDao(), firestoreSyncRepository)
    }
    val userMemoryRepository: UserMemoryRepository by lazy {
        UserMemoryRepository(database.userMemoryDao())
    }
    val workspaceBackupManager: WorkspaceBackupManager by lazy {
        WorkspaceBackupManager(
            conversationDao = database.conversationDao(),
            projectVersionDao = database.projectVersionDao(),
            preferencesRepository = preferencesRepository
        )
    }

    val credentialStore: SecureCredentialStore by lazy { SecureCredentialStore(appContext) }
    val ownerAuthManager: OwnerAuthManager by lazy { OwnerAuthManager(credentialStore) }
    val ownerModelVaultStore: com.example.fusion.OwnerModelVaultStore by lazy {
        com.example.fusion.OwnerModelVaultStore(appContext)
    }
    val costGovernanceManager: CostGovernanceManager by lazy {
        CostGovernanceManager(
            prefs = runCatching {
                appContext.getSharedPreferences("carbon_fusion_cost_governance", Context.MODE_PRIVATE)
            }.getOrNull()
        )
    }
    val contextEngine: ContextManagementEngine by lazy { ContextManagementEngine() }
    val toolExecutionEngine: ToolExecutionEngine by lazy { ToolExecutionEngine() }

    val modelRegistry: ModelRegistry by lazy { ModelRegistry() }
    val activeModelHealthManager: ActiveModelHealthManager by lazy {
        ActiveModelHealthManager(modelRegistry)
    }
    val modelUpdateManager: ModelUpdateManager by lazy { ModelUpdateManager(modelRegistry) }
    val requestInspector: APIRequestInspector by lazy { APIRequestInspector() }
    val capabilityManager: ModelCapabilityManager by lazy { ModelCapabilityManager(modelRegistry) }
    val performanceEvaluator: ModelPerformanceEvaluator by lazy {
        ModelPerformanceEvaluator(modelRegistry, capabilityManager)
    }
    val researchEngine: SuperMixedResearchEngine by lazy { SuperMixedResearchEngine() }
    val networkMonitor: com.example.network.NetworkMonitor by lazy {
        com.example.network.NetworkMonitor(appContext)
    }
    val liveNetEngine: com.example.network.LiveNetEngine by lazy {
        com.example.network.LiveNetEngine(
            networkOnlineProvider = { networkMonitor.isCurrentlyOnline() }
        )
    }
    val gitHubImportService: GitHubImportService by lazy { GitHubImportService() }
    val googleDriveImportService: GoogleDriveImportService by lazy { GoogleDriveImportService() }
    val modelCooldownRegistry: ModelCooldownRegistry by lazy { ModelCooldownRegistry() }

    val quotaManager: QuotaManager by lazy {
        QuotaManager(
            usageSink = { event ->
                runCatching {
                    database.usageDao().insertRecord(
                        UsageRecordEntity(
                            providerId = event.providerId,
                            modelId = event.modelId,
                            taskCategory = event.taskCategory,
                            success = event.success,
                            httpStatus = event.httpStatus,
                            latencyMs = event.latencyMs,
                            promptTokens = event.promptTokens,
                            completionTokens = event.completionTokens,
                            timestamp = event.timestamp
                        )
                    )
                }
            }
        )
    }

    val sharedOkHttpClient: okhttp3.OkHttpClient by lazy {
        okhttp3.OkHttpClient.Builder()
            .retryOnConnectionFailure(false)
            .build()
    }

    private val adapters: Map<HostingProvider, AIProviderAdapter> by lazy {
        mapOf(
            HostingProvider.FIREBASE_AI_LOGIC to FirebaseGeminiAdapter(appContext),
            HostingProvider.OPENROUTER_FREE to OpenAiCompatibleAdapter(
                hostingProvider = HostingProvider.OPENROUTER_FREE,
                apiKeyProvider = { credentialStore.getApiKey(HostingProvider.OPENROUTER_FREE) },
                baseClient = sharedOkHttpClient
            ),
            HostingProvider.NVIDIA_NIM to OpenAiCompatibleAdapter(
                hostingProvider = HostingProvider.NVIDIA_NIM,
                apiKeyProvider = { credentialStore.getApiKey(HostingProvider.NVIDIA_NIM) },
                baseClient = sharedOkHttpClient
            ),
            HostingProvider.GROQ to OpenAiCompatibleAdapter(
                hostingProvider = HostingProvider.GROQ,
                apiKeyProvider = { credentialStore.getApiKey(HostingProvider.GROQ) },
                baseClient = sharedOkHttpClient
            ),
            HostingProvider.MISTRAL_DIRECT to OpenAiCompatibleAdapter(
                hostingProvider = HostingProvider.MISTRAL_DIRECT,
                apiKeyProvider = { credentialStore.getApiKey(HostingProvider.MISTRAL_DIRECT) },
                baseClient = sharedOkHttpClient
            ),
            HostingProvider.CEREBRAS to OpenAiCompatibleAdapter(
                hostingProvider = HostingProvider.CEREBRAS,
                apiKeyProvider = { credentialStore.getApiKey(HostingProvider.CEREBRAS) },
                baseClient = sharedOkHttpClient
            ),
            HostingProvider.OPENAI_DIRECT to OpenAiResponsesAdapter(
                apiKeyProvider = { credentialStore.getApiKey(HostingProvider.OPENAI_DIRECT) },
                baseClient = sharedOkHttpClient
            ),
            HostingProvider.ANTHROPIC_DIRECT to AnthropicClaudeAdapter(
                apiKeyProvider = { credentialStore.getApiKey(HostingProvider.ANTHROPIC_DIRECT) },
                baseClient = sharedOkHttpClient
            ),
            HostingProvider.GEMINI_PLATFORM_DIRECT to GeminiPlatformAdapter(
                apiKeyProvider = { credentialStore.getPaidGeminiKey() },
                baseClient = sharedOkHttpClient
            )
        )
    }

    @Volatile
    private var latestPreferences: com.example.repositories.AppPreferences = com.example.repositories.AppPreferences()
    @Volatile
    private var lastAutoActivatedUid: String? = null
    private val _gatewayFallbackNotice = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val gatewayFallbackNotice: kotlinx.coroutines.flow.StateFlow<String?> = _gatewayFallbackNotice

    fun clearGatewayFallbackNotice() {
        _gatewayFallbackNotice.value = null
        smartGatewayAdapter.clearFallbackBanner()
    }

    fun applyPreferencesSynchronously(
        transform: (com.example.repositories.AppPreferences) -> com.example.repositories.AppPreferences
    ): com.example.repositories.AppPreferences {
        val updated = transform(latestPreferences)
        latestPreferences = updated
        runCatching { providerManager.refreshConfigurationStates() }
        runCatching { quotaRecoveryManager.recomputeUnifiedAvailability(providerManager.getConfiguredProviders()) }
        return updated
    }

    fun currentEffectiveGatewayUrl(): String =
        com.example.repositories.AppPreferences.effectiveGatewayBaseUrl(latestPreferences)

    private val gatewayActivationMutex = Mutex()

    suspend fun activateSmartGatewayAfterSignIn(
        forceLiveProbe: Boolean = true
    ): com.example.providers.GatewayVerificationResult? = gatewayActivationMutex.withLock {
        runCatching { com.example.security.EncryptedKeyVaultManager.warmCache(credentialStore) }
        val effectiveUrl = currentEffectiveGatewayUrl()
        if (effectiveUrl.isBlank()) {
            smartGatewayAdapter.clearVerificationStatus()
            return@withLock null
        }
        runCatching { smartGatewayAdapter.warmUpConnection() }
        if (latestPreferences.connectionMode != com.example.repositories.ConnectionMode.SMART_GATEWAY) {
            applyPreferencesSynchronously {
                it.copy(connectionMode = com.example.repositories.ConnectionMode.SMART_GATEWAY)
            }
            runCatching {
                preferencesRepository.setConnectionMode(com.example.repositories.ConnectionMode.SMART_GATEWAY)
            }
        }
        val verify = withTimeoutOrNull(40_000L) {
            smartGatewayAdapter.verifyFiveStageGatewayAccess(liveProbe = forceLiveProbe)
        } ?: smartGatewayAdapter.publishVerificationTimeout(
            "Smart Gateway verification timed out after 40s. Tap Re-verify Now."
        )
        if (verify.ok) {
            runCatching { providerManager.syncGatewayModels() }
        }
        runCatching { providerManager.refreshConfigurationStates() }
        runCatching { quotaRecoveryManager.recomputeUnifiedAvailability(providerManager.getConfiguredProviders()) }
        runCatching {
            val activeCount = modelRegistry.getActiveSelectableModelCount(providerManager.getConfiguredProviders())
            com.example.diagnostics.ForensicErrorStore.updateRuntimeContext(activeModelCount = activeCount)
        }
        return@withLock verify
    }

    val smartGatewayAdapter: com.example.providers.SmartGatewayAdapter by lazy {
        com.example.providers.SmartGatewayAdapter(
            baseUrlProvider = {
                com.example.repositories.AppPreferences.effectiveGatewayBaseUrl(latestPreferences)
            },
            clientTokenProvider = { credentialStore.getGatewayClientToken() },
            client = sharedOkHttpClient.newBuilder()
                .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(180, java.util.concurrent.TimeUnit.SECONDS)
                .writeTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
                .callTimeout(210, java.util.concurrent.TimeUnit.SECONDS)
                .build(),
            authCredentialProvider = { forceRefresh ->
                val master = credentialStore.getGatewayClientToken()?.trim().orEmpty()
                if (master.isNotEmpty()) {
                    com.example.providers.GatewayAuthCredential(
                        token = master,
                        authMode = com.example.providers.SmartGatewayAdapter.AUTH_MODE_MASTER_TOKEN
                    )
                } else {
                    googleAuthManager.getFreshFirebaseIdToken(forceRefresh)?.let { jwt ->
                        com.example.providers.GatewayAuthCredential(
                            token = jwt,
                            authMode = com.example.providers.SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT
                        )
                    }
                }
            },
            hasFirebaseSessionProvider = { googleAuthManager.currentUser != null }
        )
    }

    val providerManager: ProviderManager by lazy {
        ProviderManager(
            adapters = adapters,
            modelRegistry = modelRegistry,
            quotaManager = quotaManager,
            modelUpdateManager = modelUpdateManager,
            smartGatewayAdapter = smartGatewayAdapter,
            connectionModeProvider = { latestPreferences.connectionMode },
            autoFallbackToDirectProvider = { latestPreferences.autoFallbackToDirect },
            onGatewayFallbackNotice = { notice -> _gatewayFallbackNotice.value = notice }
        )
    }

    val discoveryService: ProviderDiscoveryService by lazy {
        ProviderDiscoveryService(providerManager, modelRegistry, modelUpdateManager)
    }

    val deferredQueue: DeferredModelExecutionQueue by lazy {
        DeferredModelExecutionQueue(database.deferredTaskDao())
    }

    val quotaRecoveryManager: QuotaRecoveryManager by lazy {
        QuotaRecoveryManager(
            modelRegistry = modelRegistry,
            quotaManager = quotaManager,
            deferredQueue = deferredQueue,
            scheduler = WorkManagerQuotaResetScheduler(appContext)
        )
    }

    val capabilityVerifier: CapabilityExecutionVerifier by lazy {
        CapabilityExecutionVerifier(
            providerManager = providerManager,
            capabilityManager = capabilityManager,
            requestInspector = requestInspector
        )
    }

    val powerAuditEngine: ModelPowerAuditEngine by lazy {
        ModelPowerAuditEngine(modelRegistry, capabilityVerifier)
    }

    val benchmarkEngine: ModelBenchmarkEngine by lazy {
        ModelBenchmarkEngine(
            modelRegistry = modelRegistry,
            providerManager = providerManager,
            evaluator = performanceEvaluator,
            capabilityManager = capabilityManager,
            requestInspector = requestInspector
        )
    }

    val projectVersionManager: ProjectVersionManager by lazy {
        ProjectVersionManager(
            dao = database.projectVersionDao(),
            onVersionSaved = { version -> firestoreSyncRepository.pushProjectVersion(version) }
        )
    }

    val workspaceManager: ProjectWorkspaceManager by lazy {
        ProjectWorkspaceManager(projectVersionManager)
    }

    val router: IntelligentRouter by lazy {
        IntelligentRouter(
            modelRegistry = modelRegistry,
            modelCooldownRegistry = modelCooldownRegistry,
            ownerModelLookup = { modelId -> ownerModelVaultStore.findModel(modelId) }
        )
    }
    val coordinator: EnsembleCoordinator by lazy {
        EnsembleCoordinator(
            providerManager = providerManager,
            modelRegistry = modelRegistry,
            quotaManager = quotaManager,
            researchEngine = researchEngine,
            requestInspector = requestInspector,
            quotaRecoveryManager = quotaRecoveryManager,
            modelCooldownRegistry = modelCooldownRegistry,
            costGovernanceManager = costGovernanceManager,
            contextEngine = contextEngine,
            activeModelHealthManager = activeModelHealthManager
        )
    }

    val apiKeyVaultRouter: ApiKeyVaultRouter by lazy {
        ApiKeyVaultRouter(
            modelRegistry = modelRegistry,
            credentialStore = credentialStore,
            quotaManager = quotaManager,
            cooldownRegistry = modelCooldownRegistry
        )
    }

    val superMixedEngine: SuperMixedEngine by lazy {
        SuperMixedEngine(
            modelRegistry = modelRegistry,
            router = router,
            coordinator = coordinator,
            providerManager = providerManager,
            quotaManager = quotaManager,
            apiKeyVaultRouter = apiKeyVaultRouter,
            costGovernanceManager = costGovernanceManager,
            contextEngine = contextEngine,
            userMemoryRepository = userMemoryRepository,
            ownerModelVaultStore = ownerModelVaultStore
        )
    }

    val geminiTestRunner: GeminiTestRunner by lazy {
        GeminiTestRunner(
            dao = database.geminiTestReportDao(),
            credentialStore = credentialStore,
            modelRegistry = modelRegistry,
            providerManager = providerManager
        )
    }

    val modelVerificationRunner: ModelVerificationRunner by lazy {
        ModelVerificationRunner(
            modelRegistry = modelRegistry,
            providerManager = providerManager,
            prefs = appContext.getSharedPreferences(ModelVerificationRunner.PREFS_NAME, Context.MODE_PRIVATE)
        )
    }

    val carbonVideoJobStore: com.example.multimodal.video.CarbonVideoJobStore by lazy {
        com.example.multimodal.video.CarbonVideoJobStore(appContext)
    }

    val carbonVideoRepository: com.example.multimodal.video.CarbonVideoRepository by lazy {
        com.example.multimodal.video.CarbonVideoRepository(
            context = appContext,
            gatewayBaseUrlProvider = {
                com.example.repositories.AppPreferences.effectiveGatewayBaseUrl(latestPreferences)
            },
            authCredentialProvider = { forceRefresh ->
                smartGatewayAdapter.resolveCredential(forceRefresh)
            },
            jobStore = carbonVideoJobStore
        )
    }

    val carbonImageProjectStore: com.example.multimodal.image.CarbonImageProjectStore by lazy {
        com.example.multimodal.image.CarbonImageProjectStore(appContext)
    }

    val carbonImageRepository: com.example.multimodal.image.CarbonImageRepository by lazy {
        com.example.multimodal.image.CarbonImageRepository(
            context = appContext,
            gatewayBaseUrlProvider = {
                com.example.repositories.AppPreferences.effectiveGatewayBaseUrl(latestPreferences)
            },
            authCredentialProvider = { forceRefresh ->
                smartGatewayAdapter.resolveCredential(forceRefresh)?.token
            },
            projectStore = carbonImageProjectStore
        )
    }

    val carbonOmniVaultStore: com.example.fusion.CarbonOmniVaultStore by lazy {
        com.example.fusion.CarbonOmniVaultStore(appContext)
    }

    val carbonFusionRepository: com.example.fusion.CarbonFusionRepository by lazy {
        com.example.fusion.CarbonFusionRepository(
            context = appContext,
            gatewayBaseUrlProvider = {
                com.example.repositories.AppPreferences.effectiveGatewayBaseUrl(latestPreferences)
            },
            authCredentialProvider = { forceRefresh ->
                smartGatewayAdapter.resolveCredential(forceRefresh)
            },
            vaultStore = carbonOmniVaultStore
        )
    }

    val qaAuditRepository: com.example.multimodal.testing.QaAuditRepository by lazy {
        com.example.multimodal.testing.QaAuditRepository(
            context = appContext,
            gatewayBaseUrlProvider = {
                com.example.repositories.AppPreferences.effectiveGatewayBaseUrl(latestPreferences)
            },
            authCredentialProvider = { forceRefresh ->
                smartGatewayAdapter.resolveCredential(forceRefresh)
            },
            credentialStore = credentialStore
        )
    }

    init {
        runCatching { credentialStore.seedFromBuildConfigIfEmpty() }
            .onFailure { android.util.Log.w("AppContainer", "BuildConfig key auto-seed skipped", it) }
        runCatching { providerManager.refreshConfigurationStates() }
            .onFailure { android.util.Log.e("AppContainer", "refreshConfigurationStates failed", it) }
        QuotaRecoveryRuntimeBridge.providerManager = providerManager
        QuotaRecoveryRuntimeBridge.quotaRecoveryManager = quotaRecoveryManager
        runCatching { quotaRecoveryManager.recomputeUnifiedAvailability(providerManager.getConfiguredProviders()) }
        runCatching { powerAuditEngine.refreshStaticSnapshot() }
        ioScope.launch {
            runCatching {
                val videoScenesDir = java.io.File(appContext.cacheDir, "video_scenes")
                if (videoScenesDir.exists()) {
                    videoScenesDir.deleteRecursively()
                }
                appContext.cacheDir.listFiles()?.forEach { f ->
                    if (f.name.startsWith("cf_clean_ref_") || (f.isFile && f.name.endsWith(".tmp"))) {
                        f.delete()
                    }
                }
            }.onFailure { android.util.Log.w("AppContainer", "Temp render cache cleanup skipped", it) }
        }
        ioScope.launch {
            runCatching {
                preferencesRepository.preferencesFlow.collect { prefs ->
                    val modeChanged = latestPreferences.connectionMode != prefs.connectionMode ||
                        latestPreferences.gatewayBaseUrl != prefs.gatewayBaseUrl
                    latestPreferences = prefs
                    if (modeChanged) {
                        runCatching { providerManager.refreshConfigurationStates() }
                        runCatching { quotaRecoveryManager.recomputeUnifiedAvailability(providerManager.getConfiguredProviders()) }
                    }
                }
            }.onFailure { android.util.Log.e("AppContainer", "preferencesFlow observer failed", it) }
        }
        ioScope.launch {
            runCatching {
                googleAuthManager.authStateFlow().collect { user ->
                    if (user == null) {
                        lastAutoActivatedUid = null
                        if (credentialStore.hasGatewayClientToken() && currentEffectiveGatewayUrl().isNotBlank()) {
                            runCatching { activateSmartGatewayAfterSignIn(forceLiveProbe = true) }
                        } else {
                            smartGatewayAdapter.clearVerificationStatus()
                        }
                    } else if (lastAutoActivatedUid != user.uid && currentEffectiveGatewayUrl().isNotBlank()) {
                        lastAutoActivatedUid = user.uid
                        runCatching { activateSmartGatewayAfterSignIn(forceLiveProbe = true) }
                            .onFailure { android.util.Log.w("AppContainer", "Auto gateway activation skipped", it) }
                    } else {
                        smartGatewayAdapter.refreshActivationStatusSnapshot()
                    }
                }
            }.onFailure { android.util.Log.w("AppContainer", "authStateFlow observer skipped", it) }
        }
        ioScope.launch {
            runCatching { deferredQueue.refreshFromStorage() }
                .onFailure { android.util.Log.e("AppContainer", "deferredQueue refresh failed", it) }
            runCatching {
                val rows = database.usageDao().getAggregatedUsageByProvider()
                rows.forEach { row ->
                    quotaManager.seedPersistedCounts(
                        providerId = row.providerId,
                        total = row.totalRequests,
                        successes = row.successfulRequests,
                        failures = row.failedRequests,
                        rateLimits = row.rateLimitErrors,
                        avgLatencyMs = row.avgLatencyMs.toLong(),
                        totalTokens = row.totalTokens
                    )
                }
            }.onFailure { android.util.Log.e("AppContainer", "usage seeding failed", it) }
            runCatching {
                if (activeModelHealthManager.shouldRefreshOpenRouterDiscovery()) {
                    activeModelHealthManager.discoverOpenRouterFreeModels()
                    val byokKeys = buildMap<com.example.models.HostingProvider, String> {
                        credentialStore.getApiKey(com.example.models.HostingProvider.GROQ)?.let { put(com.example.models.HostingProvider.GROQ, it) }
                        credentialStore.getApiKey(com.example.models.HostingProvider.NVIDIA_NIM)?.let { put(com.example.models.HostingProvider.NVIDIA_NIM, it) }
                        credentialStore.getApiKey(com.example.models.HostingProvider.MISTRAL_DIRECT)?.let { put(com.example.models.HostingProvider.MISTRAL_DIRECT, it) }
                        credentialStore.getApiKey(com.example.models.HostingProvider.CEREBRAS)?.let { put(com.example.models.HostingProvider.CEREBRAS, it) }
                        credentialStore.getApiKey(com.example.models.HostingProvider.GEMINI_PLATFORM_DIRECT)?.let { put(com.example.models.HostingProvider.GEMINI_PLATFORM_DIRECT, it) }
                    }
                    if (byokKeys.isNotEmpty()) {
                        activeModelHealthManager.discoverByokProviderModels(byokKeys)
                    }
                    if (providerManager.isSmartGatewayActive()) {
                        providerManager.syncGatewayModels()
                    }
                    providerManager.refreshConfigurationStates()
                }
            }.onFailure { android.util.Log.w("AppContainer", "Live multi-provider discovery skipped", it) }
        }
    }

    fun releaseTransientMemory() {
        runCatching { coordinator.releaseTransientBuffers() }
    }

    companion object {
        @Volatile
        private var instance: AppContainer? = null

        fun getInitializedInstanceOrNull(): AppContainer? = instance

        fun getInstance(context: Context): AppContainer {
            return instance ?: synchronized(this) {
                instance ?: AppContainer(context.applicationContext).also { instance = it }
            }
        }
    }
}
