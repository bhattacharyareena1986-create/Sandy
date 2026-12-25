package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.models.PowerStop
import com.example.data.models.TargetFramework
import com.example.data.models.ThinkingMode
import com.example.database.ConversationEntity
import com.example.database.MessageEntity
import com.example.database.ProjectVersionEntity
import com.example.database.SuperMixedDatabase
import com.example.diagnostics.ForensicErrorStore
import com.example.repositories.AppPreferences
import com.example.repositories.AppPreferencesRepository
import com.example.repositories.AppThemeMode
import com.example.repositories.FirestoreSyncRepository
import com.example.repositories.NetMode
import com.example.repositories.WorkspaceBackupManager
import com.example.security.AuthMode
import com.example.security.FirebaseAuthPreflight
import com.example.security.FirebaseReadiness
import com.example.security.GoogleAuthCoordinator
import com.example.security.GoogleAuthManager
import com.example.security.GoogleSignInOutcome
import com.example.ui.screens.AuthOnboardingGate
import com.example.ui.theme.SuperMixedTheme
import com.google.android.gms.common.ConnectionResult
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocalFirstAuthAndBackupTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var sourceDb: SuperMixedDatabase
    private lateinit var targetDb: SuperMixedDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        sourceDb = Room.inMemoryDatabaseBuilder(context, SuperMixedDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        targetDb = Room.inMemoryDatabaseBuilder(context, SuperMixedDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        sourceDb.close()
        targetDb.close()
    }

    // --- FirebaseAuthPreflight tests ---

    @Test
    fun preflight_returnsMissingConfigWhenFirebaseAppMissingOrPlaceholder() {
        val noApp = FirebaseAuthPreflight.evaluateReadiness(
            hasFirebaseApp = false,
            apiKey = null,
            projectId = null,
            applicationId = null,
            webClientId = null
        )
        assertTrue(noApp is FirebaseReadiness.MissingConfig)
        assertFalse(noApp.isReady)

        val placeholder = FirebaseAuthPreflight.evaluateReadiness(
            hasFirebaseApp = true,
            apiKey = "test-api-key",
            projectId = "remixed-project-id",
            applicationId = "1:123:android:abc",
            webClientId = "123.apps.googleusercontent.com"
        )
        assertTrue(placeholder is FirebaseReadiness.MissingConfig)
    }

    @Test
    fun preflight_returnsMissingWebClientIdWhenAbsentOrMalformed() {
        val absent = FirebaseAuthPreflight.evaluateReadiness(
            hasFirebaseApp = true,
            apiKey = "valid-key-value",
            projectId = "prod-project-123",
            applicationId = "1:123456:android:abcdef",
            webClientId = null
        )
        assertTrue(absent is FirebaseReadiness.MissingWebClientId)

        val wrongSuffix = FirebaseAuthPreflight.evaluateReadiness(
            hasFirebaseApp = true,
            apiKey = "valid-key-value",
            projectId = "prod-project-123",
            applicationId = "1:123456:android:abcdef",
            webClientId = "not-a-valid-client-id"
        )
        assertTrue(wrongSuffix is FirebaseReadiness.MissingWebClientId)
    }

    @Test
    fun preflight_returnsReadyWhenValidAndCheckStatusNeverThrows() {
        val ready = FirebaseAuthPreflight.evaluateReadiness(
            hasFirebaseApp = true,
            apiKey = "valid-key-value",
            projectId = "prod-project-123",
            applicationId = "1:123456:android:abcdef",
            webClientId = "123456-abc.apps.googleusercontent.com"
        )
        assertTrue(ready is FirebaseReadiness.Ready)
        assertEquals("123456-abc.apps.googleusercontent.com", (ready as FirebaseReadiness.Ready).webClientId)

        // Must never crash on uninitialized Robolectric context
        val runtimeResult = FirebaseAuthPreflight.checkStatus(context)
        assertNotNull(runtimeResult)
    }

    // --- GoogleAuthCoordinator exception mapping tests ---

    @Test
    fun coordinator_mapsAllGetCredentialExceptionSubclassesCleanly() {
        val cancelled = GoogleAuthCoordinator.mapCredentialException(
            GetCredentialCancellationException("user dismissed")
        )
        assertTrue(cancelled is GoogleSignInOutcome.Cancelled)
        assertTrue(GoogleSignInOutcome.Cancelled.USER_MESSAGE.contains("Local Mode"))

        val noCred = GoogleAuthCoordinator.mapCredentialException(
            NoCredentialException("no accounts")
        ) as GoogleSignInOutcome.Error
        assertEquals("NO_CREDENTIAL", noCred.code)
        assertTrue(noCred.message.contains("Local Mode"))

        val providerMissing = GoogleAuthCoordinator.mapCredentialException(
            GetCredentialProviderConfigurationException("missing provider"),
            playServicesStatusProvider = { ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED }
        ) as GoogleSignInOutcome.Error
        assertEquals("PROVIDER_CONFIG", providerMissing.code)
        assertTrue(providerMissing.message.contains("update", ignoreCase = true))

        val unsupported = GoogleAuthCoordinator.mapCredentialException(
            GetCredentialUnsupportedException("unsupported")
        ) as GoogleSignInOutcome.Error
        assertEquals("UNSUPPORTED", unsupported.code)
        assertTrue(unsupported.message.contains("Local Mode"))

        val tokenParse = GoogleAuthCoordinator.mapCredentialException(
            GoogleIdTokenParsingException(IllegalArgumentException("bad token"))
        ) as GoogleSignInOutcome.Error
        assertEquals("TOKEN_PARSE_ERROR", tokenParse.code)
        assertTrue(tokenParse.message.contains("SHA-1"))

        val devError = GoogleAuthCoordinator.mapCredentialException(
            IllegalStateException("ApiException: 10 DEVELOPER_ERROR")
        ) as GoogleSignInOutcome.Error
        assertEquals("DEVELOPER_ERROR_10", devError.code)
        assertTrue(devError.message.contains("SHA-1"))

        val devConsole28444 = GoogleAuthCoordinator.mapCredentialException(
            IllegalStateException("28444: Developer console is not set up correctly")
        ) as GoogleSignInOutcome.Error
        assertEquals("DEV_CONSOLE_MISMATCH_28444", devConsole28444.code)
        assertTrue(devConsole28444.message.contains("com.sandyos.supermixed.app"))

        val visibilityError = GoogleAuthCoordinator.mapCredentialException(
            SecurityException("Unknown calling package name 'com.sandyos.supermixed.app'")
        ) as GoogleSignInOutcome.Error
        assertEquals("PLAY_SERVICES_VISIBILITY_ERROR", visibilityError.code)
        assertTrue(visibilityError.message.contains("com.google.android.gms"))

        val tooLarge = GoogleAuthCoordinator.mapCredentialException(
            android.os.TransactionTooLargeException("binder limit exceeded")
        ) as GoogleSignInOutcome.Error
        assertEquals("TRANSACTION_TOO_LARGE", tooLarge.code)

        val interrupted = GoogleAuthCoordinator.mapCredentialException(
            androidx.credentials.exceptions.GetCredentialInterruptedException("interrupted")
        ) as GoogleSignInOutcome.Error
        assertEquals("INTERRUPTED", interrupted.code)
    }

    @Test
    fun preflight_diagnosticsAndManualClientIdFallbackWorkGracefully() {
        val missingReadiness = FirebaseAuthPreflight.evaluateReadiness(
            hasFirebaseApp = false,
            apiKey = null,
            projectId = null,
            applicationId = null,
            webClientId = null
        )
        assertFalse(missingReadiness.isReady)

        val diag = FirebaseAuthPreflight.getDiagnostics(context)
        assertEquals(context.packageName, diag.packageName)
        assertTrue(diag.sha1.isNotBlank())
        assertTrue(diag.sha256.isNotBlank())
        assertTrue(diag.remediationHint.isNotBlank())

        val (manualId, source) = FirebaseAuthPreflight.resolveWebClientIdWithSource(
            context = context,
            manualFallbackOverride = "123456-abcdef.apps.googleusercontent.com",
            checkResource = false
        )
        assertEquals("123456-abcdef.apps.googleusercontent.com", manualId)
        assertEquals("BuildConfig.MANUAL_GOOGLE_WEB_CLIENT_ID", source)

        val (badManualId, badSource) = FirebaseAuthPreflight.resolveWebClientIdWithSource(
            context = context,
            manualFallbackOverride = "not-a-valid-client-id",
            checkResource = false
        )
        assertEquals(null, badManualId)
        assertEquals("Missing", badSource)
    }

    @Test
    fun preflight_resourceFallbackInitializesAndLogsMissingResources() {
        var capturedOptions: FirebaseOptions? = null
        val fallbackApp = FirebaseAuthPreflight.ensureFirebaseInitializedWithLookup(
            appContext = context,
            getAppsFn = { emptyList() },
            defaultInitFn = { null },
            optionsInitFn = { ctx, opts ->
                capturedOptions = opts
                FirebaseApp.initializeApp(ctx, opts, "test_fallback_app_${System.nanoTime()}")
            },
            resourceReader = { _, key ->
                when (key) {
                    "google_app_id" -> "1:348151557212:android:86d6d876745eead0c90a99"
                    "google_api_key" -> "test-firebase-client-key-value"
                    "project_id" -> "sandeep-8cde3"
                    "gcm_defaultSenderId" -> "348151557212"
                    "google_storage_bucket" -> "sandeep-8cde3.firebasestorage.app"
                    else -> null
                }
            }
        )
        assertNotNull("Expected FirebaseApp initialized from resource fallback", fallbackApp)
        assertEquals("sandeep-8cde3", capturedOptions?.projectId)
        assertEquals("1:348151557212:android:86d6d876745eead0c90a99", capturedOptions?.applicationId)
        fallbackApp?.delete()

        val missingApp = FirebaseAuthPreflight.ensureFirebaseInitializedWithLookup(
            appContext = context,
            getAppsFn = { emptyList() },
            defaultInitFn = { null },
            optionsInitFn = { _, _ -> null },
            resourceReader = { _, _ -> null }
        )
        assertEquals(null, missingApp)
        val logged = ForensicErrorStore.recordsFlow.value.any {
            it.module == "FirebaseAuthPreflight:Resources" && it.summary.contains("google_app_id")
        }
        assertTrue("Expected missing Firebase resource diagnostic in ForensicErrorStore", logged)
    }

    @Test
    fun preflight_inspectFirebaseResourcesReportsExactMissingKeysWithoutSecrets() {
        val secretSentinel = "fake-secret-value-never-printed"
        val (missing, summary) = FirebaseAuthPreflight.inspectFirebaseResourcesWithLookup { key ->
            when (key) {
                "google_app_id" -> "1:348151557212:android:86d6d876745eead0c90a99"
                "google_api_key" -> secretSentinel
                "project_id" -> null
                "gcm_defaultSenderId" -> "placeholder_sender"
                else -> null
            }
        }
        assertEquals(listOf("project_id"), missing)
        assertTrue(summary.contains("google_app_id=OK"))
        assertTrue(summary.contains("google_api_key=OK"))
        assertTrue(summary.contains("project_id=MISSING"))
        assertTrue(summary.contains("gcm_defaultSenderId=PLACEHOLDER"))
        assertFalse("Summary must never expose raw secret values", summary.contains(secretSentinel))
    }

    // --- Local Mode persistence & 1-tap onboarding tests ---

    @Test
    fun localSession_persistsStableLocalIdAndFallbackFromCloud() = runBlocking {
        val repo = AppPreferencesRepository(context)
        repo.clearOnboardedSession()

        val firstLocal = repo.enterLocalMode("Builder")
        assertEquals(AuthMode.LOCAL_OFFLINE, firstLocal.authMode)
        assertTrue(firstLocal.userId.startsWith("local_"))

        val loaded = repo.localSessionFlow.first()
        assertTrue(loaded.isLocalActive)
        assertEquals(firstLocal.userId, loaded.userId)

        // Switching to Google then signing out falls back safely to the same local userId
        repo.setUserProfileForUid("google_uid_42", "Real User", "user@example.com")
        val fallback = repo.clearCloudAndFallbackToLocal()
        assertEquals(AuthMode.LOCAL_OFFLINE, fallback.authMode)
        assertEquals(firstLocal.userId, fallback.userId)
    }

    @Test
    fun onboarding_oneTapLocalModeTriggersCallbackWithoutSoftLock() {
        val enteredLocal = AtomicBoolean(false)
        val prefsRepo = AppPreferencesRepository(context)
        val syncRepo = FirestoreSyncRepository(
            db = null,
            conversationDao = sourceDb.conversationDao(),
            projectVersionDao = sourceDb.projectVersionDao(),
            preferencesRepository = prefsRepo
        )
        val authMgr = GoogleAuthManager(context)

        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                AuthOnboardingGate(
                    currentUser = null,
                    googleAuthManager = authMgr,
                    firestoreSyncRepository = syncRepo,
                    preferences = AppPreferences(),
                    onContinueInLocalMode = { enteredLocal.set(true) },
                    onOnboardingComplete = { _, _, _ -> }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("continue_local_mode_button").assertIsDisplayed()
        composeRule.onNodeWithTag("google_sign_in_button").assertIsDisplayed()
        composeRule.onNodeWithTag("continue_local_mode_button").performClick()
        composeRule.waitForIdle()

        assertTrue("1-tap Local Mode button should enter workspace immediately", enteredLocal.get())
    }

    // --- WorkspaceBackupManager JSON round-trip & validation tests ---

    @Test
    fun backup_jsonRoundTripPreservesConversationsMessagesVersionsAndCascadeSafety() = runBlocking {
        val conv = ConversationEntity(
            id = "conv_1",
            title = "Arcade Game Build",
            createdAt = 100L,
            updatedAt = 200L,
            lastMessagePreview = "Added particle trails",
            messageCount = 2
        )
        val msgUser = MessageEntity(
            id = "m_1",
            conversationId = "conv_1",
            role = "user",
            content = "Build a neon pong game",
            timestamp = 110L
        )
        val msgAssistant = MessageEntity(
            id = "m_2",
            conversationId = "conv_1",
            role = "assistant",
            content = "Done! Live HTML preview ready.",
            timestamp = 150L,
            previewHtml = "<html><body><h1>Pong</h1></body></html>",
            modelDisplayName = "Super Mixed Engine"
        )
        val version = ProjectVersionEntity(
            id = "v_1",
            conversationId = "conv_1",
            versionNumber = 1,
            summary = "Initial Pong build",
            filesJson = """[{"path":"index.html","content":"<h1>Pong</h1>"}]""",
            previewHtml = "<html><body><h1>Pong</h1></body></html>",
            createdAtEpochMs = 155L
        )
        val prefs = AppPreferences(
            themeMode = AppThemeMode.LIGHT,
            preferredLanguage = "English",
            defaultThinkingMode = ThinkingMode.SUPER_EXTREME,
            defaultPowerStop = PowerStop.ULTIMATE_MAX_POWER,
            targetFramework = TargetFramework.ANDROID,
            defaultNetMode = NetMode.LIVE,
            webContextBudgetChars = 9_000
        )

        val json = WorkspaceBackupManager.exportToJsonString(
            conversations = listOf(conv),
            messages = listOf(msgUser, msgAssistant),
            projectVersions = listOf(version),
            preferences = prefs,
            displayName = "Test Builder"
        )

        val prefsRepo = AppPreferencesRepository(context)
        val mgr = WorkspaceBackupManager(
            conversationDao = targetDb.conversationDao(),
            projectVersionDao = targetDb.projectVersionDao(),
            preferencesRepository = prefsRepo
        )
        val summary = mgr.importFromJsonString(json)
        assertEquals(1, summary.conversationsCount)
        assertEquals(2, summary.messagesCount)
        assertEquals(1, summary.projectVersionsCount)
        assertTrue(summary.preferencesIncluded)

        // Re-import updated conversation title -> must NOT wipe existing child messages
        val updatedJson = WorkspaceBackupManager.exportToJsonString(
            conversations = listOf(conv.copy(title = "Arcade Game Build v2")),
            messages = emptyList(),
            projectVersions = emptyList()
        )
        mgr.importFromJsonString(updatedJson)

        val restoredConv = targetDb.conversationDao().getConversationById("conv_1")
        assertEquals("Arcade Game Build v2", restoredConv?.title)
        val restoredMsgs = targetDb.conversationDao().getMessagesForConversationOnce("conv_1")
        assertEquals(2, restoredMsgs.size)
        assertEquals("<html><body><h1>Pong</h1></body></html>", restoredMsgs[1].previewHtml)
        val restoredVersions = targetDb.projectVersionDao().getVersionsForConversationOnce("conv_1")
        assertEquals(1, restoredVersions.size)
        assertEquals(AppThemeMode.LIGHT, prefsRepo.preferencesFlow.first().themeMode)
        assertEquals(NetMode.LIVE, prefsRepo.preferencesFlow.first().defaultNetMode)
    }

    @Test(expected = IllegalArgumentException::class)
    fun backup_rejectsCorruptJson() {
        WorkspaceBackupManager.parseAndValidateBackupJson("{not valid json")
    }

    @Test(expected = IllegalArgumentException::class)
    fun backup_rejectsUnsupportedSchemaVersion() {
        WorkspaceBackupManager.parseAndValidateBackupJson(
            """{"format":"super_mixed_workspace_backup","schemaVersion":99,"conversations":[],"messages":[]}"""
        )
    }
}
