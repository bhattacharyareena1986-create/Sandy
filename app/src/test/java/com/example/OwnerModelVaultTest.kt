package com.example

import android.content.Context
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.data.models.PipelineEvent
import com.example.data.models.PowerStop
import com.example.data.models.TargetFramework
import com.example.data.models.ThinkingMode
import com.example.fusion.Fable52Blueprints
import com.example.fusion.FrontierEngineCatalog
import com.example.fusion.FrontierEngineId
import com.example.fusion.OwnerModelDefinition
import com.example.fusion.OwnerModelVaultStore
import com.example.models.HostingProvider
import com.example.multimodal.testing.GameTestingScreen
import com.example.orchestration.EnsembleCoordinator
import com.example.orchestration.IntelligentRouter
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.orchestration.SuperMixedEngine
import com.example.providers.AIProviderAdapter
import com.example.providers.OpenAiCompatibleAdapter
import com.example.providers.ProviderManager
import com.example.quota.ModelCooldownRegistry
import com.example.ui.screens.OwnerSettingsCard
import com.example.ui.theme.SuperMixedTheme
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
class OwnerModelVaultTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var vaultFile: File
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        vaultFile = File(context.filesDir, "test_owner_models_vault_${System.nanoTime()}.json")
        if (vaultFile.exists()) vaultFile.delete()
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        if (vaultFile.exists()) vaultFile.delete()
        server.shutdown()
    }

    @Test
    fun `vault seeds all 6 core Owner formulas creates custom model exports and restores cleanly without losing Fable 5_2`() {
        val store = OwnerModelVaultStore(vaultFile)
        val initial = store.getAllModels()
        assertEquals(6, initial.size)
        val seededIds = initial.map { it.id }.toSet()
        assertTrue(FrontierEngineId.CARBON_4 in seededIds)
        assertTrue(FrontierEngineId.NEON_4 in seededIds)
        assertTrue(FrontierEngineId.ASTRA_6_3 in seededIds)
        assertTrue(FrontierEngineId.OPUS_5_5 in seededIds)
        assertTrue(FrontierEngineId.FABLE_5_2 in seededIds)
        assertTrue(FrontierEngineId.SUPER_MIXED in seededIds)

        // Built-in Owner models cannot be deleted
        assertFalse(store.deleteCustomModel(FrontierEngineId.FABLE_5_2))

        // Create custom Owner model and verify persistence across new store instance
        val created = store.createCustomModel(
            displayName = "Aurora Game Architect",
            systemDirective = "Synthesize deterministic 60 FPS ECS loops with mobile thermal budgets.",
            preferredProviderOrder = listOf("GROQ", "NVIDIA_NIM", "FIREBASE_AI_LOGIC"),
            defaultThinkingMode = "CRITICAL"
        ).getOrThrow()
        assertTrue(created.id.startsWith("owner-custom-"))
        assertFalse(created.isBuiltIn)

        val reloadedStore = OwnerModelVaultStore(vaultFile)
        assertNotNull(reloadedStore.findModel(created.id))
        assertEquals(7, reloadedStore.getAllModels().size)

        // Export JSON backup, delete custom model, then restore cleanly from backup JSON
        val backupJson = reloadedStore.exportToJsonString()
        assertTrue(backupJson.contains("Aurora Game Architect"))
        assertTrue(backupJson.contains(FrontierEngineId.FABLE_5_2))

        assertTrue(reloadedStore.deleteCustomModel(created.id))
        assertEquals(6, reloadedStore.getAllModels().size)

        val restoreSummary = reloadedStore.importFromJson(backupJson).getOrThrow()
        assertEquals(7, restoreSummary.totalInBackup)
        assertEquals(1, restoreSummary.restoredCount)
        assertEquals(7, restoreSummary.totalActiveCount)
        assertNotNull(reloadedStore.findModel(created.id))
        assertNotNull(reloadedStore.findModel(FrontierEngineId.FABLE_5_2))
    }

    @Test
    fun `Fable 5_2 and custom Owner model route through SuperMixedEngine with directives intact`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"Fable 5.2 Owner output.\"}}]}\n\ndata: [DONE]\n\n")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"Custom Owner Model output.\"}}]}\n\ndata: [DONE]\n\n")
        )

        val vault = OwnerModelVaultStore(vaultFile)
        val custom = vault.createCustomModel(
            displayName = "Owner Synth Prime",
            systemDirective = "Always emit reproducible verification steps.",
            preferredProviderOrder = listOf("GROQ"),
            defaultThinkingMode = "HIGH"
        ).getOrThrow()

        val registry = ModelRegistry()
        val quota = QuotaManager()
        val cooldowns = ModelCooldownRegistry()
        val adapters: Map<HostingProvider, AIProviderAdapter> = mapOf(
            HostingProvider.GROQ to OpenAiCompatibleAdapter(
                HostingProvider.GROQ, { "test_free_key" }, server.url("/").toString()
            )
        )
        val providerManager = ProviderManager(adapters, registry, quota, ModelUpdateManager(registry))
        providerManager.refreshConfigurationStates()

        val router = IntelligentRouter(
            modelRegistry = registry,
            modelCooldownRegistry = cooldowns,
            ownerModelLookup = { id -> vault.findModel(id) }
        )
        assertTrue(router.isCompoundEngine(FrontierEngineId.FABLE_5_2))
        assertTrue(router.isCompoundEngine(custom.id))

        val engine = SuperMixedEngine(
            modelRegistry = registry,
            router = router,
            coordinator = EnsembleCoordinator(providerManager, registry, quota),
            providerManager = providerManager,
            quotaManager = quota,
            ownerModelVaultStore = vault
        )

        assertTrue(Fable52Blueprints.stageSummaryForPowerStop(PowerStop.DEFAULT).contains("Narrative Polish"))

        val fableEvents = engine.processPrompt(
            prompt = "Polish boss fight intro dialogue",
            history = emptyList(),
            collaborationEnabled = false,
            thinkingMode = ThinkingMode.NORMAL,
            powerStop = PowerStop.DEFAULT,
            targetFramework = TargetFramework.WEB_APP_GAME,
            selectedModelId = FrontierEngineId.FABLE_5_2
        ).toList()
        val fableClassifier = fableEvents.filterIsInstance<PipelineEvent.StageStarted>().first { it.stage == "CLASSIFIER" }
        assertTrue(fableClassifier.message.contains("Fable 5.2"))
        assertTrue(fableEvents.filterIsInstance<PipelineEvent.Completed>().single().finalAnswerMarkdown.contains("Fable 5.2 Owner output"))

        val customEvents = engine.processPrompt(
            prompt = "Run custom owner directive",
            history = emptyList(),
            collaborationEnabled = false,
            thinkingMode = ThinkingMode.NORMAL,
            powerStop = PowerStop.DEFAULT,
            targetFramework = TargetFramework.WEB_APP_GAME,
            selectedModelId = custom.id
        ).toList()
        val customClassifier = customEvents.filterIsInstance<PipelineEvent.StageStarted>().first { it.stage == "CLASSIFIER" }
        assertTrue(customClassifier.message.contains("Owner Synth Prime"))
        assertTrue(customEvents.filterIsInstance<PipelineEvent.Completed>().single().finalAnswerMarkdown.contains("Custom Owner Model output"))
    }

    @Test
    fun `OwnerSettingsCard exposes Vault actions and GameTestingScreen renders unified Owner selector`() {
        val sampleModels = OwnerModelVaultStore.defaultBuiltInOwnerModels() + OwnerModelDefinition(
            id = "owner-custom-demo",
            displayName = "Demo Owner Custom",
            systemDirective = "Custom system directive",
            isBuiltIn = false
        )
        var createdName: String? = null

        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                androidx.compose.foundation.layout.Column(
                    modifier = androidx.compose.ui.Modifier
                        .verticalScroll(rememberScrollState())
                ) {
                    OwnerSettingsCard(
                        isPasscodeConfigured = false,
                        isUnlocked = true,
                        statusMessage = null,
                        onSetupPasscode = {},
                        onUnlock = {},
                        onLock = {},
                        onChangePasscode = { _, _ -> },
                        onResetAndWipeKeys = {},
                        ownerModels = sampleModels,
                        onExportOwnerModels = {},
                        onImportOwnerModels = {},
                        onCreateCustomOwnerModel = { name, _, _, _ -> createdName = name },
                        onDeleteCustomOwnerModel = {}
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("owner_models_vault_card").assertIsDisplayed()
        composeRule.onNodeWithTag("export_owner_models_button").assertIsDisplayed()
        composeRule.onNodeWithTag("import_owner_models_button").assertIsDisplayed()
        composeRule.onNodeWithTag("create_custom_owner_model_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("custom_owner_name_input").performTextInput("Kairabh Boss Tuner")
        composeRule.onNodeWithTag("custom_owner_directive_input").performTextInput("Tune boss pacing and frame pacing cleanly.")
        composeRule.onNodeWithTag("confirm_create_custom_owner_button").performClick()
        composeRule.waitForIdle()
        assertEquals("Kairabh Boss Tuner", createdName)
    }

    @Test
    fun `GameTestingScreen unified selector exposes MADE BY THE OWNER CREATOR and Fable 5_2`() {
        val sampleModels = OwnerModelVaultStore.defaultBuiltInOwnerModels()
        composeRule.setContent {
            SuperMixedTheme(darkTheme = true) {
                GameTestingScreen(
                    resetTrigger = 0,
                    onOpenSettings = {},
                    ownerModels = sampleModels,
                    onOpenOwnerVault = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("model_selector_pill").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("owner_section_header").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_fable_5_2_compound").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_carbon_4_compound").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("model_option_super_mixed").performScrollTo().assertIsDisplayed()
    }
}
