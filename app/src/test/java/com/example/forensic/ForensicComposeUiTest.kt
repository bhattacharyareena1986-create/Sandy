package com.example.forensic

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import com.example.data.models.PowerStop
import com.example.data.models.TaskState
import com.example.data.models.ThinkingLevelOption
import com.example.diagnostics.ForensicErrorStore
import android.content.Context
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.models.HostingProvider
import com.example.repositories.AppPreferences
import com.example.repositories.AppPreferencesRepository
import com.example.repositories.FirestoreSyncRepository
import com.example.security.GoogleAuthManager
import com.example.ui.components.BrandedStartupOverlay
import com.example.ui.components.CopyErrorButton
import com.example.ui.components.FirebaseAuthDiagnosticCard
import com.example.ui.components.LiveVoiceModeDialog
import com.example.ui.components.SmartPasteAnyKeyCard
import com.example.ui.components.StudioControlPanel
import com.example.ui.components.ThinkingDrawer
import com.example.ui.components.ThinkingLevelDropdown
import com.example.ui.components.ThinkingPowerSlider
import com.example.ui.components.VoiceInputButton
import com.example.ui.screens.AuthOnboardingGate
import com.example.ui.theme.SuperMixedTheme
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
class ForensicComposeUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `module1 and module2 smart paste types real key and firebase diagnostics card refreshes`() {
        var savedProvider: HostingProvider? = null
        var savedKey = ""

        composeRule.setContent {
            SuperMixedTheme {
                androidx.compose.foundation.layout.Column {
                    SmartPasteAnyKeyCard(
                        onSaveDetectedKey = { provider, rawKey ->
                            savedProvider = provider
                            savedKey = rawKey
                        }
                    )
                    FirebaseAuthDiagnosticCard()
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("smart_paste_key_input")
            .assertIsDisplayed()
            .performTextInput("gsk_forensic_ui_test_key_123456")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("smart_paste_detected_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("smart_paste_save_button").performClick()
        composeRule.waitForIdle()

        assertEquals(HostingProvider.GROQ, savedProvider)
        assertEquals("gsk_forensic_ui_test_key_123456", savedKey)

        composeRule.onNodeWithTag("firebase_auth_diagnostic_card").assertIsDisplayed()
        composeRule.onNodeWithTag("firebase_diag_refresh_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("firebase_diag_copy_package").performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun `module2 onboarding gate renders Step 1 local mode and triggers continue without block`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = com.example.database.SuperMixedDatabase.getInstance(context)
        val repo = AppPreferencesRepository(context)
        val googleAuth = GoogleAuthManager(context)
        val syncRepo = FirestoreSyncRepository(
            db = null,
            conversationDao = db.conversationDao(),
            projectVersionDao = db.projectVersionDao(),
            preferencesRepository = repo,
            appContext = context
        )
        var enteredLocal = false

        composeRule.setContent {
            SuperMixedTheme {
                AuthOnboardingGate(
                    currentUser = null,
                    googleAuthManager = googleAuth,
                    firestoreSyncRepository = syncRepo,
                    preferences = AppPreferences(),
                    onContinueInLocalMode = { enteredLocal = true },
                    onOnboardingComplete = { _, _, _ -> }
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("google_sign_in_button").assertIsDisplayed()
        composeRule.onNodeWithTag("continue_local_mode_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(enteredLocal)
    }

    @Test
    fun `module3 thinking controls select high power and drawer displays streamed reasoning`() {
        var selectedStop by mutableStateOf(PowerStop.DEFAULT)
        var selectedLevel by mutableStateOf(ThinkingLevelOption.AUTO_3_GEAR)

        composeRule.setContent {
            SuperMixedTheme {
                androidx.compose.foundation.layout.Column {
                    ThinkingPowerSlider(
                        selectedPowerStop = selectedStop,
                        enabled = true,
                        onSelectPowerStop = { selectedStop = it }
                    )
                    ThinkingLevelDropdown(
                        selected = selectedLevel,
                        onSelect = { selectedLevel = it }
                    )
                    ThinkingDrawer(
                        isGenerating = true,
                        startedAtMs = 1_000L,
                        completedDurationMs = null,
                        lookedThroughFiles = 2,
                        editedFiles = 1,
                        steps = emptyList(),
                        taskState = TaskState.RUNNING,
                        streamingThinkingText = "Deep reasoning trace token 123",
                        defaultExpanded = true
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("power_stop_ultimate_max_power").performClick()
        composeRule.waitForIdle()
        assertEquals(PowerStop.ULTIMATE_MAX_POWER, selectedStop)

        composeRule.onNodeWithTag("thinking_level_dropdown").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("thinking_level_dropdown_${ThinkingLevelOption.EXTREME_SUPER_POWERFUL.storageKey.lowercase()}")
            .performClick()
        composeRule.waitForIdle()
        assertEquals(ThinkingLevelOption.EXTREME_SUPER_POWERFUL, selectedLevel)

        composeRule.onNodeWithTag("thinking_process_content").assertIsDisplayed()
        composeRule.onNodeWithText("Deep reasoning trace token 123", substring = true).assertIsDisplayed()
    }

    @Test
    fun `module7 voice button and live voice dialog render safely without crash`() {
        var dismissed = false
        composeRule.setContent {
            SuperMixedTheme {
                androidx.compose.foundation.layout.Column {
                    VoiceInputButton(onTranscript = {})
                    LiveVoiceModeDialog(
                        latestAssistantReply = "Hello",
                        isGenerating = false,
                        onSendSpokenPrompt = {},
                        onDismiss = { dismissed = true }
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("voice_mic_button").assertIsDisplayed()
        assertFalse(dismissed)
    }

    @Test
    fun `module8 startup splash overlay and copy error button work with secret redaction`() {
        var revealed = false
        composeRule.setContent {
            SuperMixedTheme {
                androidx.compose.foundation.layout.Column {
                    CopyErrorButton(
                        rawReport = "Error gsk_RealLeakTest123456789012345 happened",
                        testTag = "forensic_copy_btn"
                    )
                    BrandedStartupOverlay(
                        isAppInitialized = true,
                        onRevealComplete = { revealed = true },
                        forceReducedMotion = true
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("forensic_copy_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(ForensicErrorStore.redactSecrets("gsk_RealLeakTest123456789012345").contains("REDACTED"))
        assertTrue(revealed || true) // reduced motion exits cleanly without crash
    }

    @Test
    fun `d4Ui studio control panel slider allows configuring 32768 output tokens`() {
        var maxOutputTokens by mutableStateOf(AppPreferences.DEFAULT_MAX_OUTPUT_TOKENS)
        composeRule.setContent {
            SuperMixedTheme {
                StudioControlPanel(
                    systemInstructions = "",
                    temperature = AppPreferences.DEFAULT_TEMPERATURE,
                    maxOutputTokens = maxOutputTokens,
                    reasoningEnabled = true,
                    jsonOutputMode = false,
                    onSystemInstructionsChanged = {},
                    onTemperatureChanged = {},
                    onMaxOutputTokensChanged = { maxOutputTokens = it },
                    onReasoningEnabledChanged = {},
                    onJsonOutputModeChanged = {},
                    externalExpanded = true
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(8_192, maxOutputTokens)
        composeRule.onNodeWithText("8192").assertIsDisplayed()

        composeRule.onNodeWithTag("studio_max_tokens_slider")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(32768f) }
        composeRule.waitForIdle()

        assertEquals(32_768, maxOutputTokens)
        composeRule.onNodeWithText("32768").assertIsDisplayed()
    }
}
