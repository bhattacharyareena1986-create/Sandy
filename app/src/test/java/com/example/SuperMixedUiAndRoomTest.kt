package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.database.SuperMixedDatabase
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus

import com.example.orchestration.EnsembleCoordinator
import com.example.orchestration.IntelligentRouter
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.orchestration.SuperMixedEngine
import com.example.providers.AIProviderAdapter
import com.example.providers.OpenAiCompatibleAdapter
import com.example.providers.ProviderManager
import com.example.repositories.AppPreferencesRepository
import com.example.repositories.ConversationRepository
import com.example.security.KeyCipher
import com.example.security.OwnerAuthManager
import com.example.security.SecureCredentialStore
import com.example.ui.screens.ChatScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.state.ChatViewModel
import com.example.ui.state.SettingsViewModel
import com.example.ui.theme.SuperMixedTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
class SuperMixedUiAndRoomTest {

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
    fun `room conversation repository persists searches and deletes chats`() = runBlocking {
        val repo = ConversationRepository(database.conversationDao())
        val conv = repo.createConversation("Explain Kotlin coroutines")
        repo.appendMessage(conv.id, "user", "Explain Kotlin coroutines")
        repo.appendMessage(conv.id, "assistant", "Coroutines provide structured concurrency.")

        val all = repo.observeAllConversations().first()
        assertEquals(1, all.size)
        assertEquals(2, all.first().messageCount)

        val searchMatch = repo.searchConversations("coroutines").first()
        assertEquals(1, searchMatch.size)

        val searchMiss = repo.searchConversations("quantum").first()
        assertEquals(0, searchMiss.size)

        repo.deleteConversation(conv.id)
        assertTrue(repo.observeAllConversations().first().isEmpty())
    }

    @Test
    fun `chat screen displays model dropdown power slider 2 starter chips plus menu and 2 mobile bottom tabs`() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"42 is the answer.\"}}]}\n\ndata: [DONE]\n\n")
        )

        val registry = ModelRegistry()
        val quota = QuotaManager()
        listOf(
            HostingProvider.FIREBASE_AI_LOGIC,
            HostingProvider.GROQ
        ).forEach { registry.updateProviderAvailability(it, ModelAvailabilityStatus.FREE_API_AVAILABLE) }
        val adapters: Map<HostingProvider, AIProviderAdapter> = mapOf(
            HostingProvider.FIREBASE_AI_LOGIC to OpenAiCompatibleAdapter(
                HostingProvider.FIREBASE_AI_LOGIC, { "" }, server.url("/").toString()
            ),
            HostingProvider.GROQ to OpenAiCompatibleAdapter(
                HostingProvider.GROQ, { "test_key" }, server.url("/").toString()
            )
        )
        val providerManager = ProviderManager(adapters, registry, quota, ModelUpdateManager(registry))
        providerManager.refreshConfigurationStates()

        val engine = SuperMixedEngine(
            modelRegistry = registry,
            router = IntelligentRouter(registry),
            coordinator = EnsembleCoordinator(providerManager, registry, quota),
            providerManager = providerManager,
            quotaManager = quota
        )
        val convRepo = ConversationRepository(database.conversationDao())
        val prefsRepo = AppPreferencesRepository(context)
        val viewModel = ChatViewModel(engine, convRepo, prefsRepo, providerManager)

        var settingsOpened = false
        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                ChatScreen(
                    viewModel = viewModel,
                    onOpenSettings = { settingsOpened = true }
                )
            }
        }
        composeRule.waitForIdle()

        // Top controls + clean 'Build your ideas' heading + strictly 2 quick-start chips + compact mode dropdown
        composeRule.onNodeWithTag("model_selector_pill").assertIsDisplayed()
        composeRule.onNodeWithTag("thinking_mode_selector").assertIsDisplayed()
        composeRule.onNodeWithTag("eye_preview_button").assertIsDisplayed()
        composeRule.onNodeWithText("Build your ideas").assertIsDisplayed()
        composeRule.onNodeWithTag("starter_chip_android").assertIsDisplayed()
        composeRule.onNodeWithTag("starter_chip_game").assertIsDisplayed()
        composeRule.onNodeWithTag("composer_mode_selector").assertIsDisplayed()
        composeRule.onNodeWithText("What do you want to build today?").assertIsDisplayed()

        composeRule.onNodeWithTag("composer_mode_selector").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("composer_mode_default").assertIsDisplayed()
        composeRule.onNodeWithTag("composer_mode_plan").assertIsDisplayed()
        composeRule.onNodeWithTag("composer_mode_max").assertIsDisplayed()
        composeRule.onNodeWithTag("composer_mode_default").performClick()
        composeRule.waitForIdle()

        // Clicking a starter chip opens the removable [X] starter prompt card
        composeRule.onNodeWithTag("starter_chip_game").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("starter_card_game").assertIsDisplayed()
        composeRule.onNodeWithTag("dismiss_starter_card").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("starter_card_game").assertDoesNotExist()

        // Clicking Plus (+) attachment menu shows 4 actions
        composeRule.onNodeWithTag("plus_attach_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("plus_option_upload_files").assertIsDisplayed()
        composeRule.onNodeWithTag("plus_option_google_drive").assertIsDisplayed()
        composeRule.onNodeWithTag("plus_option_github").assertIsDisplayed()
        composeRule.onNodeWithTag("plus_option_camera").assertIsDisplayed()

        // Model selector dropdown shows MADE BY THE OWNER • CREATOR + SUPER MIXED MULTI MODEL + Direct Best Free API Models + zero Paid labels
        composeRule.onNodeWithTag("model_selector_pill").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Select model to use in Chat").assertIsDisplayed()
        composeRule.onNodeWithText("DIRECT BEST FREE API MODELS ($0.00)").assertIsDisplayed()
        composeRule.onNodeWithText("MADE BY THE OWNER • CREATOR").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("OWNER BUILT").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_super_mixed").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Paid API Only", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("· Paid", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag("model_option_super_mixed").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Switch thinking mode via ThinkingMode dropdown
        composeRule.onNodeWithTag("thinking_mode_selector").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("thinking_option_super_extreme").assertIsDisplayed()
        composeRule.onNodeWithTag("thinking_option_super_extreme").performClick()
        composeRule.waitForIdle()

        // Mobile bottom NavigationBar switches strictly across 2 workspaces ONLY: Chat | Preview
        composeRule.onNodeWithTag("mobile_bottom_nav_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("mobile_nav_chat").assertIsDisplayed()
        composeRule.onNodeWithTag("mobile_nav_preview").assertIsDisplayed()
        composeRule.onNodeWithTag("mobile_nav_files").assertDoesNotExist()
        composeRule.onNodeWithTag("mobile_nav_preview").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preview_pane").assertIsDisplayed()
        composeRule.onNodeWithTag("preview_back_to_chat_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("eye_preview_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preview_pane").assertIsDisplayed()
        composeRule.onNodeWithTag("mobile_nav_chat").performClick()
        composeRule.waitForIdle()

        // Open Settings callback fires
        composeRule.onNodeWithTag("settings_button").performClick()
        composeRule.waitForIdle()
        assertTrue(settingsOpened)

        // Open History sheet
        composeRule.onNodeWithTag("history_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("new_conversation_button").assertIsDisplayed()
        composeRule.onNodeWithTag("search_conversations_input").assertIsDisplayed()

        // Send prompt via composer
        composeRule.onNodeWithTag("prompt_input").performTextInput("What is 6 * 7?")
        composeRule.onNodeWithTag("send_button").performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun `settings screen displays framework dropdown with strictly 2 options and zero paid tags`() {
        val prefs = context.getSharedPreferences("ui_test_secrets", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val credentialStore = SecureCredentialStore(prefs, PlainCipher())
        val ownerAuth = OwnerAuthManager(credentialStore)
        val registry = ModelRegistry()
        val quota = QuotaManager()
        val providerManager = ProviderManager(emptyMap(), registry, quota, ModelUpdateManager(registry))
        val settingsViewModel = SettingsViewModel(
            credentialStore = credentialStore,
            ownerAuthManager = ownerAuth,
            providerManager = providerManager,
            modelRegistry = registry,
            quotaManager = quota,
            preferencesRepository = AppPreferencesRepository(context),
            conversationRepository = ConversationRepository(database.conversationDao()),
            usageDao = database.usageDao()
        )

        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                SettingsScreen(
                    viewModel = settingsViewModel,
                    onNavigateBack = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_back_button").assertIsDisplayed()
        composeRule.onNodeWithText("Account").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasText("AI Providers & API Keys", substring = true))
        composeRule.onNodeWithText("AI Providers & API Keys", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_advanced_toggle"))
        composeRule.onNodeWithTag("settings_advanced_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Paid API Only", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("· Paid", substring = true).assertDoesNotExist()

        // Switch to Theme & Owner tab where Advanced Settings Framework dropdown resides
        composeRule.onNodeWithTag("settings_tab_system").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("framework_dropdown"))
        composeRule.onNodeWithTag("framework_dropdown").assertIsDisplayed()
        composeRule.onNodeWithTag("framework_dropdown").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("framework_option_android").assertIsDisplayed()
        composeRule.onNodeWithTag("framework_option_web_app_game").assertIsDisplayed()
    }
}
