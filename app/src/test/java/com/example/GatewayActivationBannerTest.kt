package com.example

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.database.SuperMixedDatabase
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.providers.GatewayActivationStatus
import com.example.providers.GatewayActivationStatusKind
import com.example.providers.GatewayAuthCredential
import com.example.providers.ProviderManager
import com.example.providers.SmartGatewayAdapter
import com.example.repositories.AppPreferencesRepository
import com.example.repositories.ConnectionMode
import com.example.repositories.ConversationRepository
import com.example.security.AuthMode
import com.example.security.KeyCipher
import com.example.security.OwnerAuthManager
import com.example.security.SecureCredentialStore
import com.example.ui.screens.GatewayActivationStatusBanner
import com.example.ui.screens.SettingsScreen
import com.example.ui.state.SettingsViewModel
import com.example.ui.theme.SuperMixedTheme
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GatewayActivationBannerTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun adapterAgainst(
        server: MockWebServer,
        hasFirebaseSession: Boolean = true,
        clientToken: String? = null
    ): SmartGatewayAdapter = SmartGatewayAdapter(
        baseUrlProvider = { "https://sandy.bhattacharyareena1986.workers.dev" },
        clientTokenProvider = { clientToken },
        hasFirebaseSessionProvider = { hasFirebaseSession },
        authCredentialProvider = { _ ->
            if (!hasFirebaseSession && clientToken.isNullOrBlank()) {
                null
            } else {
                GatewayAuthCredential(
                    token = clientToken ?: "firebase-jwt-test",
                    authMode = if (clientToken != null) {
                        SmartGatewayAdapter.AUTH_MODE_MASTER_TOKEN
                    } else {
                        SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT
                    }
                )
            }
        },
        client = SmartGatewayAdapter.defaultGatewayClient().newBuilder()
            .addInterceptor { chain ->
                val orig = chain.request()
                val pathWithQuery = orig.url.encodedPath + (orig.url.encodedQuery?.let { "?$it" } ?: "")
                chain.proceed(orig.newBuilder().url(server.url(pathWithQuery)).build())
            }
            .build()
    )

    @Test
    fun `Case A - verifyFiveStageGatewayAccess emits ALL_ACTIVATED with exact message when all pools and Workers AI pass`() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val nonce = request.getHeader("X-Verify-Nonce").orEmpty()
                return MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{
                            "verified": true,
                            "stages_passed": 5,
                            "auth_mode": "firebase_jwt",
                            "server_nonce_echo": "$nonce",
                            "unlimited_free_access": true,
                            "workers_ai_bound": true,
                            "active_providers": ["gemini", "nvidia_nim", "groq", "openrouter"],
                            "active_provider_count": 4,
                            "configured_providers": {"gemini": true, "nvidia_nim": true, "groq": true, "openrouter": true},
                            "live_probe": [
                              {"provider": "gemini", "ok": true, "http_status": 200, "latency_ms": 80, "working_keys": 2, "total_keys": 2},
                              {"provider": "nvidia_nim", "ok": true, "http_status": 200, "latency_ms": 110, "working_keys": 1, "total_keys": 1},
                              {"provider": "groq", "ok": true, "http_status": 200, "latency_ms": 60, "working_keys": 2, "total_keys": 2},
                              {"provider": "openrouter", "ok": true, "http_status": 200, "latency_ms": 95, "working_keys": 1, "total_keys": 1}
                            ]
                        }""".trimIndent()
                    )
            }
        }
        server.start()
        try {
            val adapter = adapterAgainst(server)
            val result = adapter.verifyFiveStageGatewayAccess(liveProbe = true)
            assertTrue(result.ok)
            assertTrue(result.workersAiBound == true)

            val status = adapter.activationStatusFlow.value
            assertEquals(GatewayActivationStatusKind.ALL_ACTIVATED, status.kind)
            assertEquals("Your all API key was activated", status.headline)
            assertTrue(status.activeProviderLabels.containsAll(listOf("Gemini", "NVIDIA", "Groq", "OpenRouter", "Workers AI")))
            assertTrue(status.unavailableProviderLabels.isEmpty())
            assertTrue(status.detailLine.contains("Smart Gateway CONNECTED"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `Case B - verifyFiveStageGatewayAccess emits PARTIAL_ACTIVATED when some providers or Workers AI are offline`() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val nonce = request.getHeader("X-Verify-Nonce").orEmpty()
                return MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{
                            "verified": true,
                            "stages_passed": 5,
                            "auth_mode": "firebase_jwt",
                            "server_nonce_echo": "$nonce",
                            "unlimited_free_access": true,
                            "workers_ai_bound": true,
                            "active_providers": ["gemini", "groq", "openrouter"],
                            "active_provider_count": 3,
                            "live_probe": [
                              {"provider": "gemini", "ok": true, "http_status": 200, "latency_ms": 80, "working_keys": 1, "total_keys": 1},
                              {"provider": "nvidia_nim", "ok": false, "http_status": 401, "latency_ms": 120, "working_keys": 0, "total_keys": 1},
                              {"provider": "groq", "ok": true, "http_status": 200, "latency_ms": 60, "working_keys": 1, "total_keys": 1},
                              {"provider": "openrouter", "ok": true, "http_status": 200, "latency_ms": 95, "working_keys": 1, "total_keys": 1}
                            ]
                        }""".trimIndent()
                    )
            }
        }
        server.start()
        try {
            val adapter = adapterAgainst(server)
            val result = adapter.verifyFiveStageGatewayAccess(liveProbe = true)
            assertTrue(result.ok)

            val status = adapter.activationStatusFlow.value
            assertEquals(GatewayActivationStatusKind.PARTIAL_ACTIVATED, status.kind)
            assertEquals("Your API key was activated", status.headline)
            assertTrue(status.activeProviderLabels.contains("Groq"))
            assertTrue(status.activeProviderLabels.contains("Workers AI"))
            assertTrue(status.unavailableProviderLabels.contains("NVIDIA"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `Case C - verifyFiveStageGatewayAccess emits DISCONNECTED on HTTP 503 failure and unauthenticated state`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(503)
                .setBody(
                    """{
                        "verified": false,
                        "workers_ai_bound": false,
                        "error": {
                          "failed_stage": 4,
                          "stage_name": "LIVE_UPSTREAM_CANARY_PROBE",
                          "message": "0 upstream providers responded OK"
                        }
                    }""".trimIndent()
                )
        )
        server.start()
        try {
            val unauthAdapter = adapterAgainst(server, hasFirebaseSession = false, clientToken = null)
            assertEquals(GatewayActivationStatusKind.DISCONNECTED, unauthAdapter.activationStatusFlow.value.kind)
            assertEquals("Sign in required", unauthAdapter.activationStatusFlow.value.headline)

            val authedAdapter = adapterAgainst(server, hasFirebaseSession = true)
            val failed = authedAdapter.verifyFiveStageGatewayAccess(liveProbe = true)
            assertFalse(failed.ok)

            val status = authedAdapter.activationStatusFlow.value
            assertEquals(GatewayActivationStatusKind.DISCONNECTED, status.kind)
            assertEquals("Smart Gateway not connected", status.headline)
            assertTrue(status.detailLine.contains("0 upstream providers responded OK"))
            assertTrue(status.detailLine.contains("503"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `Case A to D Compose Banner renders accurate text, chips, and clickable Re-verify Now button`() {
        var bannerState by mutableStateOf(
            GatewayActivationStatus(
                kind = GatewayActivationStatusKind.CHECKING,
                headline = "Verifying Smart Gateway & API keys...",
                detailLine = "Testing live provider pools & Workers AI..."
            )
        )
        var isCheckingState by mutableStateOf(true)
        var reverifyClicks = 0

        composeRule.setContent {
            SuperMixedTheme(darkTheme = false) {
                GatewayActivationStatusBanner(
                    status = bannerState,
                    isChecking = isCheckingState,
                    onReverifyNow = { reverifyClicks++ }
                )
            }
        }
        composeRule.waitForIdle()

        // CASE D: CHECKING
        composeRule.onNodeWithTag("gateway_activation_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Verifying Smart Gateway & API keys...").assertIsDisplayed()
        composeRule.onNodeWithTag("gateway_activation_reverify_button").assertIsNotEnabled()

        // CASE A: ALL ACTIVATED
        isCheckingState = false
        bannerState = GatewayActivationStatus(
            kind = GatewayActivationStatusKind.ALL_ACTIVATED,
            headline = "Your all API key was activated",
            detailLine = "Smart Gateway CONNECTED • Active (5): Gemini, NVIDIA, Groq, OpenRouter, Workers AI",
            activeProviderLabels = listOf("Gemini", "NVIDIA", "Groq", "OpenRouter", "Workers AI"),
            workersAiBound = true
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Your all API key was activated").assertIsDisplayed()
        composeRule.onNodeWithText("Gemini: ACTIVE").assertIsDisplayed()
        composeRule.onNodeWithText("Workers AI: ACTIVE").assertIsDisplayed()
        composeRule.onNodeWithTag("gateway_activation_reverify_button").assertIsEnabled().performClick()
        assertEquals(1, reverifyClicks)

        // CASE B: PARTIAL ACTIVATED
        bannerState = GatewayActivationStatus(
            kind = GatewayActivationStatusKind.PARTIAL_ACTIVATED,
            headline = "Your API key was activated",
            detailLine = "Active: Gemini, Groq, OpenRouter, Workers AI • Unavailable: NVIDIA",
            activeProviderLabels = listOf("Gemini", "Groq", "OpenRouter", "Workers AI"),
            unavailableProviderLabels = listOf("NVIDIA"),
            workersAiBound = true
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Your API key was activated").assertIsDisplayed()
        composeRule.onNodeWithText("NVIDIA: OFFLINE").assertIsDisplayed()

        // CASE C: DISCONNECTED
        bannerState = GatewayActivationStatus(
            kind = GatewayActivationStatusKind.DISCONNECTED,
            headline = "Smart Gateway not connected",
            detailLine = "Gateway rejected credentials (HTTP 401)"
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Smart Gateway not connected").assertIsDisplayed()
        composeRule.onNodeWithText("Gateway rejected credentials (HTTP 401)").assertIsDisplayed()
        composeRule.onNodeWithText("Your all API key was activated").assertDoesNotExist()
        composeRule.onNodeWithText("Your API key was activated").assertDoesNotExist()
        composeRule.onNodeWithTag("gateway_activation_reverify_button").assertIsEnabled().performClick()
        assertEquals(2, reverifyClicks)
    }

    @Test
    fun `formatFailureHeadline never prints Stage question-mark or Stage 7 over 5`() {
        val preflightUnauthed = com.example.providers.GatewayVerificationResult(
            ok = false,
            failedStage = null,
            message = "Sign in with Google or configure a Gateway Client Token first."
        )
        assertEquals(
            "Sign in with Google or configure a Gateway Client Token first.",
            preflightUnauthed.formatFailureHeadline()
        )
        assertFalse(preflightUnauthed.formatFailureHeadline().contains("/5"))

        val outOfBoundsStage = com.example.providers.GatewayVerificationResult(
            ok = false,
            failedStage = 7,
            message = "Sign in with Google or configure a Gateway Client Token first."
        )
        assertFalse(outOfBoundsStage.formatFailureHeadline().contains("7/5"))

        val validStage4 = com.example.providers.GatewayVerificationResult(
            ok = false,
            failedStage = 4,
            message = "Blocked by \$0.00 Free-Only policy"
        )
        assertEquals(
            "Stage 4/5 Failed: Blocked by \$0.00 Free-Only policy",
            validStage4.formatFailureHeadline()
        )
    }

    @Test
    @Config(sdk = [36], qualifiers = "w411dp-h891dp")
    fun `SettingsScreen Re-verify Now triggers SettingsViewModel live probe and displays Your all API key was activated`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("banner_e2e_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val cipher = object : KeyCipher {
            override fun encrypt(plaintext: String): String = plaintext
            override fun decrypt(ciphertext: String): String? = ciphertext
        }
        val credentialStore = SecureCredentialStore(prefs, cipher)
        val db = Room.inMemoryDatabaseBuilder(context, SuperMixedDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val server = MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/v1/auth/verify") -> {
                        val nonce = request.getHeader("X-Verify-Nonce").orEmpty()
                        MockResponse().setResponseCode(200).setBody(
                            """{
                                "verified": true,
                                "stages_passed": 5,
                                "auth_mode": "firebase_jwt",
                                "server_nonce_echo": "$nonce",
                                "unlimited_free_access": true,
                                "workers_ai_bound": true,
                                "active_providers": ["gemini", "nvidia_nim", "groq", "openrouter"],
                                "active_provider_count": 4,
                                "live_probe": [
                                  {"provider": "gemini", "ok": true, "http_status": 200, "latency_ms": 40, "working_keys": 1, "total_keys": 1},
                                  {"provider": "nvidia_nim", "ok": true, "http_status": 200, "latency_ms": 50, "working_keys": 1, "total_keys": 1},
                                  {"provider": "groq", "ok": true, "http_status": 200, "latency_ms": 35, "working_keys": 1, "total_keys": 1},
                                  {"provider": "openrouter", "ok": true, "http_status": 200, "latency_ms": 45, "working_keys": 1, "total_keys": 1}
                                ]
                            }""".trimIndent()
                        )
                    }
                    path.startsWith("/v1/health") -> MockResponse().setResponseCode(200).setBody(
                        """{"ok":true,"free_tier_only":true,"unlimited_free_access":true,"workers_ai_bound":true,"configured_providers":{"gemini":true,"nvidia_nim":true,"groq":true,"openrouter":true}}"""
                    )
                    path.startsWith("/v1/models") -> MockResponse().setResponseCode(200).setBody("""{"object":"list","data":[]}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val adapter = adapterAgainst(server)
            val registry = ModelRegistry()
            val quota = QuotaManager()
            val pm = ProviderManager(
                adapters = emptyMap(),
                modelRegistry = registry,
                quotaManager = quota,
                modelUpdateManager = ModelUpdateManager(registry),
                smartGatewayAdapter = adapter,
                connectionModeProvider = { ConnectionMode.SMART_GATEWAY }
            )
            val vm = SettingsViewModel(
                credentialStore = credentialStore,
                ownerAuthManager = OwnerAuthManager(credentialStore),
                providerManager = pm,
                modelRegistry = registry,
                quotaManager = quota,
                preferencesRepository = AppPreferencesRepository(context),
                conversationRepository = ConversationRepository(db.conversationDao()),
                usageDao = db.usageDao()
            )
            composeRule.setContent {
                SuperMixedTheme(darkTheme = false) {
                    SettingsScreen(
                        viewModel = vm,
                        onNavigateBack = {},
                        authMode = AuthMode.GOOGLE_FIREBASE,
                        isFirebaseReady = true
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("settings_list")
                .performScrollToNode(hasTestTag("gateway_activation_reverify_button"))
            composeRule.onNodeWithTag("gateway_activation_reverify_button").assertIsDisplayed().performClick()

            composeRule.waitUntil(timeoutMillis = 15_000L) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                vm.uiState.value.gatewayActivationStatus.kind == GatewayActivationStatusKind.ALL_ACTIVATED &&
                    !vm.uiState.value.isTestingGateway
            }
            composeRule.waitForIdle()
            assertEquals(
                "Your all API key was activated",
                vm.uiState.value.gatewayActivationStatus.headline
            )
            composeRule.onNodeWithText("Your all API key was activated").assertIsDisplayed()
        } finally {
            server.shutdown()
            db.close()
        }
    }
}
