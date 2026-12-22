package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.database.SuperMixedDatabase
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.providers.OpenAiCompatibleAdapter
import com.example.providers.ProviderException
import com.example.providers.ProviderManager
import com.example.providers.ProviderRequest
import com.example.repositories.AppPreferencesRepository
import com.example.repositories.ConversationRepository
import com.example.security.KeyCipher
import com.example.security.OwnerAuthManager
import com.example.security.PreviewRuntimeEnvironment
import com.example.security.PreviewUserSession
import com.example.security.SecureCredentialStore
import com.example.ui.screens.SettingsScreen
import com.example.ui.state.SettingsViewModel
import com.example.ui.theme.SuperMixedTheme
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
class PreviewAuthAndProvidersTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: SuperMixedDatabase
    private lateinit var server: MockWebServer

    private class PlainCipher : KeyCipher {
        override fun encrypt(plaintext: String): String = plaintext
        override fun decrypt(ciphertext: String): String? = ciphertext
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, SuperMixedDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        database.close()
        server.shutdown()
    }

    @Test
    fun `preview runtime detector bypasses auth strictly on debug emulator and enforces Google Sign-In on physical or release Android`() {
        val emulatorDetected = PreviewRuntimeEnvironment.isRunningOnAndroidEmulator(
            fingerprint = "google/sdk_gphone64_x86_64/emu64xa:15/AP31/123:userdebug/dev-keys",
            model = "sdk_gphone64_x86_64",
            manufacturer = "Google",
            brand = "google",
            device = "emu64xa",
            hardware = "ranchu",
            product = "sdk_gphone64_x86_64"
        )
        assertTrue(emulatorDetected)
        assertTrue(PreviewRuntimeEnvironment.shouldBypassGoogleAuthInPreview(isEmulator = true, isDebugBuild = true))

        val physicalDetected = PreviewRuntimeEnvironment.isNativeAndroidRuntime(
            fingerprint = "google/oriole/oriole:15/AP2A/123:user/release-keys",
            model = "Pixel 9 Pro",
            manufacturer = "Google",
            brand = "google",
            device = "caiman",
            hardware = "caiman",
            product = "caiman"
        )
        assertTrue(physicalDetected)
        assertFalse(PreviewRuntimeEnvironment.shouldBypassGoogleAuthInPreview(isEmulator = false, isDebugBuild = true))
        assertFalse(PreviewRuntimeEnvironment.shouldBypassGoogleAuthInPreview(isEmulator = true, isDebugBuild = false))
        assertFalse(PreviewRuntimeEnvironment.shouldBypassGoogleAuthInPreview(isEmulator = false, isDebugBuild = false))

        val session = PreviewUserSession()
        assertEquals("preview-local-user", session.uid)
        assertEquals("Preview Mode", session.displayName)
        assertEquals("preview@local.dev", session.email)
        assertTrue(session.isPreviewSession)
    }

    @Test
    fun `settings screen shows preview notice when isPreviewSession is true and cloud sync controls on native auth`() {
        val prefs = context.getSharedPreferences("preview_settings_test", Context.MODE_PRIVATE).apply {
            edit().clear().commit()
        }
        val store = SecureCredentialStore(prefs, PlainCipher())
        val registry = ModelRegistry()
        val quota = QuotaManager()
        val pm = ProviderManager(emptyMap(), registry, quota, ModelUpdateManager(registry))
        val vm = SettingsViewModel(
            credentialStore = store,
            ownerAuthManager = OwnerAuthManager(store),
            providerManager = pm,
            modelRegistry = registry,
            quotaManager = quota,
            preferencesRepository = AppPreferencesRepository(context),
            conversationRepository = ConversationRepository(database.conversationDao()),
            usageDao = database.usageDao()
        )

        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                SettingsScreen(
                    viewModel = vm,
                    onNavigateBack = {},
                    isPreviewSession = true
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_advanced_toggle"))
        composeRule.onNodeWithTag("settings_advanced_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_tab_system").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("preview_session_notice"))
        composeRule.onNodeWithTag("preview_session_notice").assertIsDisplayed()
        composeRule.onNodeWithText("Preview Mode (preview@local.dev)").assertIsDisplayed()
        composeRule.onNodeWithTag("sign_out_button").assertDoesNotExist()
    }

    @Test
    fun `multi provider registry removes deprecated groq llamas wires nvidia nim and verifies endpoints`() = runBlocking {
        val registry = ModelRegistry()
        val groqModels = registry.getModelsByProvider(HostingProvider.GROQ)
        assertFalse(groqModels.any { it.officialModelId == "llama-3.3-70b-versatile" })
        assertFalse(groqModels.any { it.officialModelId == "llama-3.1-8b-instant" })
        assertTrue(groqModels.any { it.officialModelId == "openai/gpt-oss-120b" })
        assertTrue(groqModels.any { it.officialModelId == "openai/gpt-oss-20b" })
        assertTrue(groqModels.any { it.officialModelId == "qwen/qwen3.8-27b" })

        assertEquals("https://integrate.api.nvidia.com/v1/", HostingProvider.NVIDIA_NIM.defaultBaseUrl)
        val nimModels = registry.getModelsByProvider(HostingProvider.NVIDIA_NIM)
        assertTrue(nimModels.any { it.officialModelId == "moonshotai/kimi-k3.1-pro" })
        assertTrue(nimModels.any { it.officialModelId == "qwen/qwen4-35b-a3b" })
        val kimiModel = registry.getModelById("nvidia_nim_kimi_k3_1_pro")
        assertNotNull(kimiModel)

        val nimAdapter = OpenAiCompatibleAdapter(
            hostingProvider = HostingProvider.NVIDIA_NIM,
            apiKeyProvider = { "nvapi-test-token-12345" },
            baseUrl = server.url("/").toString()
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":"chatcmpl-nim","model":"moonshotai/kimi-k3.1-pro","choices":[{"message":{"content":"NIM OK"}}],"usage":{"prompt_tokens":12,"completion_tokens":3}}""")
        )
        val result = nimAdapter.generateChat(ProviderRequest(model = kimiModel!!, prompt = "Ping"))
        assertEquals("NIM OK", result.text)
        val req = server.takeRequest()
        assertEquals("/chat/completions", req.path)
        assertEquals("Bearer nvapi-test-token-12345", req.getHeader("Authorization"))
        assertEquals("moonshotai/kimi-k3.1-pro", JSONObject(req.body.readUtf8()).getString("model"))

        // Verify 401 surfaces explicit ProviderException cleanly instead of hanging
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"Invalid NVIDIA key"}}"""))
        val err = runCatching {
            nimAdapter.generateChat(ProviderRequest(model = kimiModel, prompt = "Ping"))
        }.exceptionOrNull() as? ProviderException
        assertNotNull(err)
        assertEquals(401, err?.httpCode)
        assertTrue(err?.isAuthFailure == true)
    }
}
