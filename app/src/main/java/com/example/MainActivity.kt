package com.example

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.di.AppContainer
import com.example.diagnostics.ForensicErrorStore
import com.example.repositories.AppPreferences
import com.example.repositories.AppThemeMode
import com.example.security.AuthMode
import com.example.security.GoogleSignInOutcome
import com.example.security.LocalUserSession
import com.example.security.PreviewRuntimeEnvironment
import com.example.security.PreviewUserSession
import com.example.security.configureAppCheck
import kotlinx.coroutines.CancellationException
import com.example.ui.components.BrandedStartupOverlay
import com.example.ui.components.CopyErrorButton
import com.example.ui.screens.AuthOnboardingGate
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.StudioNavigationShell
import com.example.ui.state.ChatViewModel
import com.example.ui.state.SettingsViewModel
import com.example.ui.theme.SuperMixedDesign
import com.example.ui.theme.SuperMixedMotion
import com.example.ui.theme.SuperMixedTheme
import com.example.ui.theme.rememberReducedMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class OnboardingGateState { LOADING, NEEDS_ONBOARDING, READY }

internal fun resolveOnboardingGateState(emittedName: String?): OnboardingGateState = when {
    emittedName == null -> OnboardingGateState.LOADING
    emittedName.isBlank() -> OnboardingGateState.NEEDS_ONBOARDING
    else -> OnboardingGateState.READY
}

const val ROUTE_CHAT = "chat"
const val ROUTE_SETTINGS = "settings"

class MainActivity : ComponentActivity() {
    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        com.example.crash.CrashGuard.install(this)
        ForensicErrorStore.installUncaughtExceptionHandler(this)
        super.onCreate(savedInstanceState)

        val safeModeActive = com.example.crash.CrashGuard.isSafeModeEnabled(this)

        // Mandatory Step 1: Configure Firebase App Check (skipped when user explicitly chose Safe Mode).
        if (!safeModeActive) {
            configureAppCheck(this, intent)
        }

        enableEdgeToEdge()
        val appContext = applicationContext

        setContent {
            // Initialize local DI container off the blocking critical draw path; never wait on network providers.
            var initFailure by remember { mutableStateOf<String?>(null) }
            val appContainer by produceState<AppContainer?>(initialValue = null) {
                value = withContext(Dispatchers.IO) {
                    try {
                        AppContainer.getInstance(appContext)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        val report = com.example.crash.CrashGuard.recordCaughtException(
                            context = appContext,
                            stage = "AppContainer.getInstance",
                            throwable = t,
                            launchRecovery = true
                        )
                        initFailure = report
                        null
                    }
                }
            }

            val container = appContainer
            val preferencesFlow = remember(container) { container?.preferencesRepository?.preferencesFlow }
            val preferences by (preferencesFlow?.collectAsStateWithLifecycle(initialValue = AppPreferences())
                ?: remember { mutableStateOf(AppPreferences()) })

            val useDarkTheme = when (preferences.themeMode) {
                AppThemeMode.DARK -> true
                AppThemeMode.LIGHT -> false
                AppThemeMode.SYSTEM -> isSystemInDarkTheme()
            }

            val view = LocalView.current
            if (!view.isInEditMode) {
                SideEffect {
                    val controller = WindowCompat.getInsetsController(window, view)
                    controller.isAppearanceLightStatusBars = !useDarkTheme
                    controller.isAppearanceLightNavigationBars = !useDarkTheme
                }
            }

            var startupSplashFinished by rememberSaveable { mutableStateOf(false) }
            var pendingCrashReport by remember {
                mutableStateOf(ForensicErrorStore.readPendingCrashReport(appContext))
            }

            SuperMixedTheme(darkTheme = useDarkTheme) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .semantics { testTagsAsResourceId = true }
                ) {
                    if (container != null) {
                        val currentUser by container.googleAuthManager.authStateFlow()
                            .collectAsStateWithLifecycle(initialValue = container.googleAuthManager.currentUser)
                        val initialLocalSession = remember(container) {
                            container.preferencesRepository.readCachedLocalSession()
                        }
                        val localSession by container.preferencesRepository.localSessionFlow
                            .collectAsStateWithLifecycle(initialValue = initialLocalSession)
                        val bypassAuthInPreview = remember {
                            PreviewRuntimeEnvironment.shouldBypassGoogleAuthInPreview() || safeModeActive
                        }

                        val user = currentUser
                        if (user != null) {
                            val uid = user.uid
                            val cachedOnboardedName = remember(container, uid) {
                                container.preferencesRepository.readCachedOnboardedNameForUid(uid)
                            }
                            val onboardedStateFlow = remember(container, uid) {
                                container.preferencesRepository.onboardedNameForUidFlow(uid)
                                    .map { name -> name ?: "" }
                            }
                            val onboardedName by onboardedStateFlow
                                .collectAsStateWithLifecycle(initialValue = cachedOnboardedName)

                            when (resolveOnboardingGateState(onboardedName)) {
                                OnboardingGateState.LOADING -> {
                                    Box(modifier = Modifier.fillMaxSize())
                                }
                                OnboardingGateState.NEEDS_ONBOARDING -> {
                                    AuthOnboardingGate(
                                        currentUser = user,
                                        googleAuthManager = container.googleAuthManager,
                                        firestoreSyncRepository = container.firestoreSyncRepository,
                                        preferences = preferences,
                                        onContinueInLocalMode = {
                                            container.preferencesRepository.clearCloudAndFallbackToLocal()
                                        },
                                        onGoogleSignInActivated = {
                                            container.activateSmartGatewayAfterSignIn()
                                        },
                                        onOnboardingComplete = { completedUid, name, email ->
                                            container.preferencesRepository.setUserProfileForUid(completedUid, name, email)
                                        }
                                    )
                                }
                                OnboardingGateState.READY -> {
                                    key(uid) {
                                        SuperMixedAppRoot(
                                            currentUserId = uid,
                                            appContainer = container,
                                            authMode = AuthMode.GOOGLE_FIREBASE,
                                            isPreviewSession = false
                                        )
                                    }
                                }
                            }
                        } else if (localSession.isLocalActive) {
                            key(localSession.userId) {
                                SuperMixedAppRoot(
                                    currentUserId = localSession.userId,
                                    appContainer = container,
                                    authMode = AuthMode.LOCAL_OFFLINE,
                                    isPreviewSession = false
                                )
                            }
                        } else if (bypassAuthInPreview) {
                            val previewSession = remember {
                                if (safeModeActive) {
                                    PreviewUserSession(
                                        uid = "safe-mode-local-user",
                                        displayName = "Safe Mode",
                                        email = "local@safe.mode"
                                    )
                                } else {
                                    PreviewUserSession()
                                }
                            }
                            LaunchedEffect(previewSession.uid) {
                                runCatching {
                                    container.preferencesRepository.enterLocalMode(previewSession.displayName)
                                }
                            }
                            key(previewSession.uid) {
                                SuperMixedAppRoot(
                                    currentUserId = previewSession.uid,
                                    appContainer = container,
                                    authMode = AuthMode.LOCAL_OFFLINE,
                                    isPreviewSession = true
                                )
                            }
                        } else {
                            AuthOnboardingGate(
                                currentUser = null,
                                googleAuthManager = container.googleAuthManager,
                                firestoreSyncRepository = container.firestoreSyncRepository,
                                preferences = preferences,
                                onContinueInLocalMode = {
                                    container.preferencesRepository.enterLocalMode()
                                },
                                onGoogleSignInActivated = {
                                    container.activateSmartGatewayAfterSignIn()
                                },
                                onOnboardingComplete = { uid, name, email ->
                                    container.preferencesRepository.setUserProfileForUid(uid, name, email)
                                }
                            )
                        }
                    }

                    val crashReportToShow = pendingCrashReport
                    if (crashReportToShow != null && (startupSplashFinished || initFailure != null)) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(14.dp),
                            shadowElevation = 4.dp,
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .statusBarsPadding()
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                                .testTag("crash_recovery_banner")
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Recovered from a previous error",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                    Text(
                                        text = "Tap to copy the redacted crash report.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.8f)
                                    )
                                }
                                CopyErrorButton(
                                    rawReport = crashReportToShow,
                                    label = "Copy Crash Log",
                                    testTag = "copy_crash_recovery_log_button"
                                )
                                IconButton(
                                    onClick = {
                                        ForensicErrorStore.clearPendingCrashReport(appContext)
                                        pendingCrashReport = null
                                    },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("dismiss_crash_recovery_banner_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = "Dismiss crash recovery notice",
                                        tint = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }

                    if (!startupSplashFinished && initFailure == null) {
                        BrandedStartupOverlay(
                            isAppInitialized = container != null,
                            onRevealComplete = { startupSplashFinished = true }
                        )
                    }
                }
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        ) {
            runCatching {
                coil.Coil.imageLoader(applicationContext).memoryCache?.clear()
            }
            runCatching {
                AppContainer.getInitializedInstanceOrNull()?.releaseTransientMemory()
            }
        }
    }
}

@Composable
fun SuperMixedAppRoot(
    currentUserId: String,
    appContainer: AppContainer,
    authMode: AuthMode = AuthMode.LOCAL_OFFLINE,
    isPreviewSession: Boolean = false
) {
    val context = LocalContext.current
    val tokens = SuperMixedDesign.tokens
    val reducedMotion = rememberReducedMotion()

    // Sync runtime forensic context + Cloud Vault automatically ONLY in real Google-authenticated sessions
    LaunchedEffect(currentUserId, authMode, isPreviewSession) {
        val activeModelCount = appContainer.modelRegistry.getActiveSelectableModelCount(
            appContainer.providerManager.getConfiguredProviders()
        )
        ForensicErrorStore.updateRuntimeContext(
            authMode = authMode.name,
            activeModelCount = activeModelCount
        )
        if (authMode == AuthMode.GOOGLE_FIREBASE && !isPreviewSession && !appContainer.isSafeModeActive) {
            runCatching {
                appContainer.firestoreSyncRepository.syncWithCloudVault(currentUserId)
            }
        }
    }

    val chatViewModel: ChatViewModel = viewModel(
        key = "chat_$currentUserId",
        factory = remember(currentUserId, appContainer) {
            ChatViewModel.Factory(
                engine = appContainer.superMixedEngine,
                conversationRepository = appContainer.conversationRepository,
                preferencesRepository = appContainer.preferencesRepository,
                providerManager = appContainer.providerManager,
                quotaManager = appContainer.quotaManager,
                performanceEvaluator = appContainer.performanceEvaluator,
                quotaRecoveryManager = appContainer.quotaRecoveryManager,
                workspaceManager = appContainer.workspaceManager,
                gitHubImportService = appContainer.gitHubImportService,
                googleDriveImportService = appContainer.googleDriveImportService,
                credentialStore = appContainer.credentialStore,
                costGovernanceManager = appContainer.costGovernanceManager,
                appScope = appContainer.applicationScope,
                generationRegistry = appContainer.backgroundGenerationRegistry,
                geminiTestRunner = appContainer.geminiTestRunner,
                networkMonitor = appContainer.networkMonitor,
                liveNetEngine = appContainer.liveNetEngine,
                ownerModelVaultStore = appContainer.ownerModelVaultStore,
                activeModelHealthManager = appContainer.activeModelHealthManager,
                modelCooldownRegistry = appContainer.modelCooldownRegistry,
                carbonImageRepository = appContainer.carbonImageRepository,
                carbonVideoRepository = appContainer.carbonVideoRepository,
                applicationContext = context.applicationContext,
                mediaJobDao = appContainer.database.mediaJobDao(),
                videoHistoryDao = appContainer.database.videoHistoryDao()
            )
        }
    )

    val settingsViewModel: SettingsViewModel = viewModel(
        key = "settings_$currentUserId",
        factory = remember(currentUserId, appContainer) {
            SettingsViewModel.Factory(
                credentialStore = appContainer.credentialStore,
                ownerAuthManager = appContainer.ownerAuthManager,
                providerManager = appContainer.providerManager,
                modelRegistry = appContainer.modelRegistry,
                quotaManager = appContainer.quotaManager,
                preferencesRepository = appContainer.preferencesRepository,
                conversationRepository = appContainer.conversationRepository,
                usageDao = appContainer.database.usageDao(),
                powerAuditEngine = appContainer.powerAuditEngine,
                benchmarkEngine = appContainer.benchmarkEngine,
                performanceEvaluator = appContainer.performanceEvaluator,
                requestInspector = appContainer.requestInspector,
                quotaRecoveryManager = appContainer.quotaRecoveryManager,
                firestoreSyncRepository = appContainer.firestoreSyncRepository,
                googleAuthManager = appContainer.googleAuthManager,
                workspaceManager = appContainer.workspaceManager,
                costGovernanceManager = appContainer.costGovernanceManager,
                toolExecutionEngine = appContainer.toolExecutionEngine,
                geminiTestRunner = appContainer.geminiTestRunner,
                modelVerificationRunner = appContainer.modelVerificationRunner,
                networkMonitor = appContainer.networkMonitor,
                liveNetEngine = appContainer.liveNetEngine,
                workspaceBackupManager = appContainer.workspaceBackupManager,
                preferencesSyncUpdater = { transform -> appContainer.applyPreferencesSynchronously(transform) },
                carbonVideoRepository = appContainer.carbonVideoRepository,
                carbonImageRepository = appContainer.carbonImageRepository,
                onGoogleSignInActivated = {
                    appContainer.activateSmartGatewayAfterSignIn(forceLiveProbe = true)
                },
                activeModelHealthManager = appContainer.activeModelHealthManager,
                modelCooldownRegistry = appContainer.modelCooldownRegistry,
                ownerModelVaultStore = appContainer.ownerModelVaultStore
            )
        }
    )

    val navController = rememberNavController()
    val uiScope = rememberCoroutineScope()
    var pendingSettingsSectionKey by remember { mutableStateOf<String?>(null) }
    val liveFirebaseUser by appContainer.googleAuthManager.authStateFlow()
        .collectAsStateWithLifecycle(initialValue = appContainer.googleAuthManager.currentUser)
    val localSession by appContainer.preferencesRepository.localSessionFlow
        .collectAsStateWithLifecycle(initialValue = LocalUserSession())
    val isFirebaseReady = remember(context) {
        appContainer.googleAuthManager.checkFirebaseReadiness(context).isReady
    }
    var isAuthBusy by remember { mutableStateOf(false) }

    val accountDisplayName = if (authMode == AuthMode.GOOGLE_FIREBASE && liveFirebaseUser != null) {
        liveFirebaseUser?.displayName?.takeIf { it.isNotBlank() } ?: localSession.displayName
    } else {
        localSession.displayName.ifBlank { "Local Creator" }
    }
    val accountEmail = if (authMode == AuthMode.GOOGLE_FIREBASE) liveFirebaseUser?.email else null
    val accountPhotoUrl = if (authMode == AuthMode.GOOGLE_FIREBASE) liveFirebaseUser?.photoUrl?.toString() else null

    val handleGoogleSignIn: () -> Unit = {
        if (!isAuthBusy) {
            isAuthBusy = true
            uiScope.launch {
                val outcome = try {
                    appContainer.googleAuthManager.signInInteractive(context)
                } finally {
                    isAuthBusy = false
                }
                when (outcome) {
                    is GoogleSignInOutcome.Success -> {
                        val u = outcome.user
                        appContainer.preferencesRepository.setUserProfileForUid(
                            u.uid,
                            u.displayName ?: "Google User",
                            u.email.orEmpty()
                        )
                        uiScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching { appContainer.activateSmartGatewayAfterSignIn() }
                        }
                        Toast.makeText(context, "Signed in as ${u.displayName ?: u.email}", Toast.LENGTH_SHORT).show()
                    }
                    is GoogleSignInOutcome.Cancelled -> {
                        Toast.makeText(context, GoogleSignInOutcome.Cancelled.USER_MESSAGE, Toast.LENGTH_SHORT).show()
                    }
                    is GoogleSignInOutcome.Error -> {
                        Toast.makeText(context, outcome.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    val handleEditLocalName: (String) -> Unit = { newName ->
        uiScope.launch {
            appContainer.preferencesRepository.updateLocalDisplayName(newName)
        }
    }

    val handleSignOut: () -> Unit = {
        settingsViewModel.signOut(context)
    }

    NavHost(
        navController = navController,
        startDestination = ROUTE_CHAT,
        enterTransition = {
            SuperMixedMotion.workspaceSwitch(toPreview = true, motion = tokens.motion, reducedMotion = reducedMotion).targetContentEnter
        },
        exitTransition = {
            SuperMixedMotion.workspaceSwitch(toPreview = true, motion = tokens.motion, reducedMotion = reducedMotion).initialContentExit
        },
        popEnterTransition = {
            SuperMixedMotion.workspaceSwitch(toPreview = false, motion = tokens.motion, reducedMotion = reducedMotion).targetContentEnter
        },
        popExitTransition = {
            SuperMixedMotion.workspaceSwitch(toPreview = false, motion = tokens.motion, reducedMotion = reducedMotion).initialContentExit
        }
    ) {
        composable(ROUTE_CHAT) {
            StudioNavigationShell(
                chatViewModel = chatViewModel,
                mediaJobDao = appContainer.database.mediaJobDao(),
                videoHistoryDao = appContainer.database.videoHistoryDao(),
                hasByokVideoKey = appContainer.credentialStore.hasByokVideoConfig(),
                onOpenSettings = {
                    pendingSettingsSectionKey = null
                    settingsViewModel.refreshAll()
                    navController.navigate(ROUTE_SETTINGS)
                },
                onOpenOwnerVault = {
                    pendingSettingsSectionKey = "section_owner"
                    settingsViewModel.refreshAll()
                    navController.navigate(ROUTE_SETTINGS)
                },
                userDisplayName = accountDisplayName,
                userEmail = accountEmail,
                userPhotoUrl = accountPhotoUrl,
                authMode = authMode,
                isFirebaseReady = isFirebaseReady,
                isAuthBusy = isAuthBusy,
                onEditLocalName = handleEditLocalName,
                onSignInWithGoogle = handleGoogleSignIn,
                onSignOut = handleSignOut
            )
        }
        composable(ROUTE_SETTINGS) {
            SettingsScreen(
                viewModel = settingsViewModel,
                onNavigateBack = {
                    pendingSettingsSectionKey = null
                    chatViewModel.refreshActiveProviderCount()
                    navController.popBackStack()
                },
                onSignOutRequested = handleSignOut,
                authMode = authMode,
                isPreviewSession = isPreviewSession,
                userDisplayName = accountDisplayName,
                userEmail = accountEmail,
                userPhotoUrl = accountPhotoUrl,
                isFirebaseReady = isFirebaseReady,
                isAuthBusy = isAuthBusy,
                onEditLocalName = handleEditLocalName,
                onSignInWithGoogle = handleGoogleSignIn,
                scrollToSectionKey = pendingSettingsSectionKey,
                onConsumeScrollToSection = { pendingSettingsSectionKey = null }
            )
        }
    }
}
