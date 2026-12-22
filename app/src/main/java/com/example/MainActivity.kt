package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.di.AppContainer
import com.example.repositories.AppPreferences
import com.example.repositories.AppThemeMode
import com.example.security.AuthMode
import com.example.security.LocalUserSession
import com.example.security.PreviewRuntimeEnvironment
import com.example.security.PreviewUserSession
import com.example.security.configureAppCheck
import com.example.ui.components.BrandedStartupOverlay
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
import kotlinx.coroutines.withContext

const val ROUTE_CHAT = "chat"
const val ROUTE_SETTINGS = "settings"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        com.example.crash.CrashGuard.install(this)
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

            SuperMixedTheme(darkTheme = useDarkTheme) {
                Box(modifier = Modifier.fillMaxSize()) {
                    if (container != null) {
                        val currentUser by container.googleAuthManager.authStateFlow()
                            .collectAsStateWithLifecycle(initialValue = container.googleAuthManager.currentUser)
                        val localSession by container.preferencesRepository.localSessionFlow
                            .collectAsStateWithLifecycle(initialValue = LocalUserSession())
                        val bypassAuthInPreview = remember {
                            PreviewRuntimeEnvironment.shouldBypassGoogleAuthInPreview() || safeModeActive
                        }

                        val user = currentUser
                        if (user != null) {
                            val uid = user.uid
                            val onboardedName by container.preferencesRepository
                                .onboardedNameForUidFlow(uid)
                                .collectAsStateWithLifecycle(initialValue = null)

                            if (onboardedName.isNullOrBlank()) {
                                AuthOnboardingGate(
                                    currentUser = user,
                                    googleAuthManager = container.googleAuthManager,
                                    firestoreSyncRepository = container.firestoreSyncRepository,
                                    preferences = preferences,
                                    onContinueInLocalMode = {
                                        container.preferencesRepository.clearCloudAndFallbackToLocal()
                                    },
                                    onOnboardingComplete = { completedUid, name, email ->
                                        container.preferencesRepository.setUserProfileForUid(completedUid, name, email)
                                    }
                                )
                            } else {
                                key(uid) {
                                    SuperMixedAppRoot(
                                        currentUserId = uid,
                                        appContainer = container,
                                        authMode = AuthMode.GOOGLE_FIREBASE,
                                        isPreviewSession = false
                                    )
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
                                onOnboardingComplete = { uid, name, email ->
                                    container.preferencesRepository.setUserProfileForUid(uid, name, email)
                                }
                            )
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

    // Sync Cloud Vault automatically ONLY in real Google-authenticated sessions (never Local Mode or Safe Mode)
    LaunchedEffect(currentUserId, authMode, isPreviewSession) {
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
                liveNetEngine = appContainer.liveNetEngine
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
                workspaceBackupManager = appContainer.workspaceBackupManager
            )
        }
    )

    val navController = rememberNavController()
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
                hasByokVideoKey = appContainer.credentialStore.hasByokVideoConfig(),
                onOpenSettings = {
                    settingsViewModel.refreshAll()
                    navController.navigate(ROUTE_SETTINGS)
                }
            )
        }
        composable(ROUTE_SETTINGS) {
            SettingsScreen(
                viewModel = settingsViewModel,
                onNavigateBack = {
                    chatViewModel.refreshActiveProviderCount()
                    navController.popBackStack()
                },
                onSignOutRequested = {
                    settingsViewModel.signOut(context)
                },
                authMode = authMode,
                isPreviewSession = isPreviewSession
            )
        }
    }
}
