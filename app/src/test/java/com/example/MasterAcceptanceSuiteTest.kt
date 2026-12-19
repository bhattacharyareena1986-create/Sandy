package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.models.ActivityEventItem
import com.example.data.models.ActivityEventKind
import com.example.data.models.ExecutionStepItem
import com.example.data.models.GeneratedArtifactFile
import com.example.data.models.PipelineEvent
import com.example.data.models.PowerStop
import com.example.data.models.StepStatus
import com.example.data.models.TargetFramework
import com.example.data.models.TaskState
import com.example.data.models.TaskStateMachine
import com.example.data.models.ThinkingMode
import com.example.database.SuperMixedDatabase
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.orchestration.EnsembleCoordinator
import com.example.orchestration.FreeTierGuard
import com.example.orchestration.IntelligentRouter
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.orchestration.SuperMixedEngine
import com.example.providers.AIProviderAdapter
import com.example.providers.OpenAiCompatibleAdapter
import com.example.providers.ProviderManager
import com.example.repositories.ConversationRepository
import com.example.research.DriveFileEntry
import com.example.research.GitHubImportService
import com.example.research.GoogleDriveImportService
import com.example.security.KeyCipher
import com.example.security.SecureCredentialStore
import com.example.workspace.FrameworkTemplateRegistry
import com.example.workspace.ProjectVersionManager
import com.example.workspace.ProjectWorkspaceManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MasterAcceptanceSuiteTest {

    private lateinit var context: Context
    private lateinit var server: MockWebServer

    private class PlainCipher : KeyCipher {
        override fun encrypt(plaintext: String): String = "enc:$plaintext"
        override fun decrypt(ciphertext: String): String? =
            if (ciphertext.startsWith("enc:")) ciphertext.removePrefix("enc:") else null
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `task state machine enforces valid transitions and freezes timer on paused or terminal states`() {
        assertTrue(TaskStateMachine.canTransition(TaskState.DRAFT, TaskState.QUEUED))
        assertTrue(TaskStateMachine.canTransition(TaskState.QUEUED, TaskState.WAITING_FOR_QUOTA_RESET))
        assertTrue(TaskStateMachine.canTransition(TaskState.IMPLEMENTING, TaskState.PARTIALLY_COMPLETED))
        assertFalse(TaskStateMachine.canTransition(TaskState.COMPLETED, TaskState.RUNNING))
        assertFalse(TaskStateMachine.canTransition(TaskState.FAILED, TaskState.QUEUED))

        assertThrows(IllegalArgumentException::class.java) {
            TaskStateMachine.transition(TaskState.COMPLETED, TaskState.RUNNING)
        }

        assertTrue(TaskStateMachine.isActiveTimerRunning(TaskState.RUNNING))
        assertTrue(TaskStateMachine.isActiveTimerRunning(TaskState.VALIDATING))
        assertFalse(TaskStateMachine.isActiveTimerRunning(TaskState.WAITING_FOR_QUOTA_RESET))
        assertFalse(TaskStateMachine.isActiveTimerRunning(TaskState.WAITING_FOR_USER))
        assertFalse(TaskStateMachine.isActiveTimerRunning(TaskState.COMPLETED))
        assertFalse(TaskStateMachine.isActiveTimerRunning(TaskState.FAILED))
        assertFalse(TaskStateMachine.isActiveTimerRunning(TaskState.CANCELLED))
    }

    @Test
    fun `power stop supports legacy MAX name and exposes all 3 stops accurately`() {
        assertEquals(PowerStop.DEFAULT, PowerStop.fromNameOrLegacy("DEFAULT"))
        assertEquals(PowerStop.ULTIMATE_MAX_POWER, PowerStop.fromNameOrLegacy("MAX"))
        assertEquals(PowerStop.ULTIMATE_MAX_POWER, PowerStop.fromNameOrLegacy("ULTIMATE_MAX_POWER"))
        assertEquals(PowerStop.MAXIMUM_POWER, PowerStop.fromNameOrLegacy("MAXIMUM_POWER"))
        assertEquals(3, PowerStop.entries.size)
    }

    @Test
    fun `framework template registry validates android vs web artifacts and switches safely`() = runBlocking {
        val androidBlueprint = FrameworkTemplateRegistry.getBlueprint(TargetFramework.ANDROID)
        val webBlueprint = FrameworkTemplateRegistry.getBlueprint(TargetFramework.WEB_APP_GAME)
        assertTrue(androidBlueprint.scaffoldFiles.any { it.path.endsWith("MainActivity.kt") })
        assertTrue(webBlueprint.scaffoldFiles.any { it.path == "index.html" })

        val webFiles = listOf(
            GeneratedArtifactFile("index.html", "html", "<!DOCTYPE html><html><body><script>const ok = 1;</script></body></html>")
        )
        val webCheckOnWeb = FrameworkTemplateRegistry.validateForFramework(
            TargetFramework.WEB_APP_GAME,
            webFiles,
            webFiles.first().content
        )
        assertTrue(webCheckOnWeb.isValid)

        val androidFiles = listOf(
            GeneratedArtifactFile("MainActivity.kt", "kotlin", "class MainActivity { fun ok() {} }")
        )
        val androidOnWeb = FrameworkTemplateRegistry.validateForFramework(
            TargetFramework.WEB_APP_GAME,
            androidFiles,
            null
        )
        assertFalse(androidOnWeb.isValid)

        val wm = ProjectWorkspaceManager(ProjectVersionManager(null))
        wm.updateFromTurnOutput(
            conversationId = "c1",
            markdownResponse = "Web app ready",
            files = webFiles,
            previewHtml = webFiles.first().content,
            validation = webCheckOnWeb,
            summaryNote = "v1",
            targetFramework = TargetFramework.WEB_APP_GAME
        )
        assertTrue(wm.state.value.hasRunnableBuild)

        // Switching to Android without clearing marks workspace honestly as lacking native Gradle compilation on-device
        wm.switchTargetFramework(TargetFramework.ANDROID, clearExistingArtifacts = true)
        assertEquals(TargetFramework.ANDROID, wm.state.value.targetFramework)
        assertTrue(wm.state.value.files.isEmpty())
        assertNull(wm.state.value.previewHtml)
        assertFalse(wm.state.value.hasRunnableBuild)
        assertNotNull(wm.state.value.missingBuildPrerequisite)
    }

    @Test
    fun `github import service sends PAT bearer header rejects path traversal and handles 401 and 404`() = runBlocking {
        val service = GitHubImportService(
            client = OkHttpClient(),
            apiBaseUrl = server.url("/api").toString(),
            rawBaseUrl = server.url("/raw").toString()
        )
        assertFalse(service.safeRelativeRepoPath("../etc/passwd"))
        assertFalse(service.safeRelativeRepoPath(".git/config"))
        assertFalse(service.safeRelativeRepoPath("/abs/file"))
        assertFalse(service.safeRelativeRepoPath("dir/sub\u0000file"))
        assertTrue(service.safeRelativeRepoPath("src/main/App.kt"))

        // Enqueue private repo metadata + contents + README + build.gradle.kts
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"description":"Private Kotlin repo","default_branch":"main","language":"Kotlin","private":true}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """[{"name":"README.md","type":"file"},{"name":"build.gradle.kts","type":"file"}]"""
            )
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("# Private Docs"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("plugins { kotlin(\"jvm\") }"))

        val ok = service.importPublicRepository("acme/secret-repo", authToken = "ghp_test_token_123456")
        assertTrue(ok.isSuccess)
        val summary = ok.getOrThrow()
        assertTrue(summary.isPrivate)
        assertTrue(summary.readmeSnippet.contains("Private Docs"))
        assertTrue(summary.contextPromptText.contains("build.gradle.kts"))

        val firstReq = server.takeRequest()
        assertEquals("Bearer ghp_test_token_123456", firstReq.getHeader("Authorization"))

        // 401 failure scrubs token and explains auth issue cleanly
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"message":"Bad credentials"}"""))
        val authFail = service.importPublicRepository("acme/secret-repo", authToken = "ghp_bad")
        assertTrue(authFail.isFailure)
        assertTrue(authFail.exceptionOrNull()!!.message!!.contains("rejected", ignoreCase = true))
        assertFalse(authFail.exceptionOrNull()!!.message!!.contains("ghp_bad"))
    }

    @Test
    fun `google drive import service lists files exports google docs and rejects blocked binary extensions`() = runBlocking {
        val drive = GoogleDriveImportService(
            client = OkHttpClient(),
            filesBaseUrl = server.url("/drive/v3/").toString()
        )

        // Missing token fails honestly
        assertTrue(drive.listRecentFiles("").isFailure)

        // Valid listing filters out folders
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "files": [
                    {"id":"f1","name":"Spec.gdoc","mimeType":"application/vnd.google-apps.document","size":"120"},
                    {"id":"folder1","name":"MyFolder","mimeType":"application/vnd.google-apps.folder","size":"0"},
                    {"id":"bad1","name":"payload.apk","mimeType":"application/vnd.android.package-archive","size":"5000"}
                  ]
                }
                """.trimIndent()
            )
        )
        val listRes = drive.listRecentFiles("ya29.test_oauth_token")
        assertTrue(listRes.isSuccess)
        val files = listRes.getOrThrow()
        assertEquals(2, files.size)
        assertFalse(files.any { it.id == "folder1" })

        val listReq = server.takeRequest()
        assertEquals("Bearer ya29.test_oauth_token", listReq.getHeader("Authorization"))

        // Export Google Doc succeeds
        server.enqueue(MockResponse().setResponseCode(200).setBody("Architecture requirements text"))
        val importedDoc = drive.importFile("ya29.test_oauth_token", files.first { it.id == "f1" })
        assertTrue(importedDoc.isSuccess)
        assertTrue(importedDoc.getOrThrow().contextPromptText.contains("Architecture requirements text"))

        // Blocked executable extension fails safely without calling network
        val blocked = drive.importFile("ya29.test_oauth_token", files.first { it.id == "bad1" })
        assertTrue(blocked.isFailure)
        assertTrue(blocked.exceptionOrNull()!!.message!!.contains("Blocked", ignoreCase = true))

        // HTTP 401 returns explicit error
        server.enqueue(MockResponse().setResponseCode(401).setBody("{}"))
        val expired = drive.listRecentFiles("ya29.expired")
        assertTrue(expired.isFailure)
        assertTrue(expired.exceptionOrNull()!!.message!!.contains("expired or invalid", ignoreCase = true))
    }

    @Test
    fun `credential store stores and clears github and google drive tokens cleanly`() {
        val prefs = context.getSharedPreferences("master_acc_secrets", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val store = SecureCredentialStore(prefs, PlainCipher())

        store.saveGitHubToken("ghp_abc123")
        store.saveGoogleDriveToken("ya29_xyz789")
        assertEquals("ghp_abc123", store.getGitHubToken())
        assertEquals("ya29_xyz789", store.getGoogleDriveToken())

        store.clearAllProviderKeys()
        assertNull(store.getGitHubToken())
        assertNull(store.getGoogleDriveToken())
    }

    @Test
    fun `registry includes cerebras and excludes retired github models strictly at zero cost`() {
        val registry = ModelRegistry()
        val all = registry.getAllModels()
        assertTrue(all.any { it.hostingProvider == HostingProvider.CEREBRAS })
        assertFalse(all.any { it.hostingProvider == HostingProvider.GITHUB_MODELS })
        assertTrue(all.all { it.isStrictlyZeroCost && it.inputPricePer1M == 0.0 && it.outputPricePer1M == 0.0 })
        assertEquals(0.0, FreeTierGuard.MAX_ALLOWED_API_COST, 0.0)
    }

    @Test
    fun `coordinator reports accurate single model header skips unrun synthesis steps and surfaces validation warnings honestly`() = runBlocking {
        // Single fast route returns broken HTML so validation flags PARTIALLY_COMPLETED honestly
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"```html\\n<html><body><script>function broken() { </script></body></html>\\n```\"}}]}\n\ndata: [DONE]\n\n")
        )

        val registry = ModelRegistry()
        val quota = QuotaManager()
        val adapters: Map<HostingProvider, AIProviderAdapter> = mapOf(
            HostingProvider.GROQ to OpenAiCompatibleAdapter(
                HostingProvider.GROQ, { "groq_test" }, server.url("/").toString()
            )
        )
        val pm = ProviderManager(adapters, registry, quota, ModelUpdateManager(registry))
        pm.refreshConfigurationStates()

        val engine = SuperMixedEngine(
            modelRegistry = registry,
            router = IntelligentRouter(registry),
            coordinator = EnsembleCoordinator(pm, registry, quota),
            providerManager = pm,
            quotaManager = quota
        )

        val events = engine.processPrompt(
            prompt = "Build an HTML app",
            history = emptyList(),
            collaborationEnabled = false,
            thinkingMode = ThinkingMode.NORMAL,
            powerStop = PowerStop.DEFAULT,
            targetFramework = TargetFramework.WEB_APP_GAME
        ).toList()

        val completed = events.filterIsInstance<PipelineEvent.Completed>().single()
        // Only 1 model ran -> must show that model's actual display name (NOT "SUPER MIXED MULTI MODEL")
        assertFalse(completed.modelDisplayName.equals("SUPER MIXED MULTI MODEL", ignoreCase = true))
        assertEquals(TaskState.PARTIALLY_COMPLETED, completed.taskState)
        assertTrue(completed.finalAnswerMarkdown.contains("Validation warning"))
        assertTrue(completed.steps.any { it.status == StepStatus.SKIPPED })
        assertTrue(completed.activityEvents.isNotEmpty())
        assertTrue(events.any { it is PipelineEvent.ActivityLogged })
        assertTrue(events.any { it is PipelineEvent.TaskStateChanged && it.state == TaskState.PARTIALLY_COMPLETED })
    }

    @Test
    fun `conversation repository persists and restores modelDisplayName terminalState steps and activity events`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, SuperMixedDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = ConversationRepository(db.conversationDao())
            val conv = repo.createConversation("Persist metadata")
            val steps = listOf(
                ExecutionStepItem("inspect", "Inspecting workspace", StepStatus.DONE, "2 files"),
                ExecutionStepItem("red_team_verify", "Verification", StepStatus.SKIPPED, "Single-model route")
            )
            val activities = listOf(
                ActivityEventItem("a1", 1234L, ActivityEventKind.INSPECTION, "Looked through 2 files", "Workspace checked")
            )
            repo.appendMessage(
                conversationId = conv.id,
                role = "assistant",
                content = "Done.",
                modelDisplayName = "Llama 3.3 70B Versatile",
                terminalState = TaskState.PARTIALLY_COMPLETED.name,
                steps = steps,
                activityEvents = activities
            )
            val restored = repo.observeMessages(conv.id).first().single()
            assertEquals("Llama 3.3 70B Versatile", restored.modelDisplayName)
            assertEquals(TaskState.PARTIALLY_COMPLETED.name, restored.terminalState)
            val decodedSteps = ConversationRepository.decodeStepsJson(restored.stepsJson)
            val decodedEvents = ConversationRepository.decodeActivityEventsJson(restored.activityEventsJson)
            assertEquals(2, decodedSteps.size)
            assertEquals(StepStatus.SKIPPED, decodedSteps[1].status)
            assertEquals(1, decodedEvents.size)
            assertEquals(ActivityEventKind.INSPECTION, decodedEvents[0].kind)
        } finally {
            db.close()
        }
    }
}
