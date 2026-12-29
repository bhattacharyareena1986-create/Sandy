package com.example

import com.example.audio.ProactiveVoiceController
import com.example.audio.ProactiveVoiceState
import com.example.automation.ExecutionBackend
import com.example.automation.PromptTaskQueueManager
import com.example.automation.QueuedPromptStatus
import com.example.automation.ScopedAgentSafetyGuard
import com.example.research.GitHubWorkflowPoller
import com.example.research.WorkflowPollResult
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ThreePillarUpgradeTest {

    private lateinit var apiServer: MockWebServer
    private lateinit var blobServer: MockWebServer

    @Before
    fun setUp() {
        apiServer = MockWebServer().apply { start() }
        blobServer = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        apiServer.shutdown()
        blobServer.shutdown()
    }

    @Test
    fun `ProactiveVoiceController enforces max 2 nudges, pause phrases, 250ms tail guard, and markdown stripping`() {
        val controller = ProactiveVoiceController(silenceTimeoutMs = 15_000L)
        assertTrue(controller.snapshot.value.proactiveCheckInEnabled)
        assertEquals(250L, ProactiveVoiceController.POST_SPEECH_TAIL_GUARD_MS)

        // Bengali auto-detection + check-in
        controller.onAssistantSpeechStarted("নমস্কার, কেমন আছো?")
        assertEquals("Auto: BN", controller.snapshot.value.languageBadge)
        controller.onAssistantSpeechEnded()
        assertEquals(ProactiveVoiceState.LISTENING, controller.snapshot.value.state)

        // Strictly max 2 consecutive nudges
        val nudge1 = controller.triggerProactiveCheckInIfAllowed()
        assertNotNull(nudge1)
        assertTrue(nudge1!!.contains("তুমি"))
        assertEquals(1, controller.snapshot.value.consecutiveNudges)

        controller.onAssistantSpeechEnded(wasProactiveCheckIn = true)
        val nudge2 = controller.triggerProactiveCheckInIfAllowed()
        assertNotNull(nudge2)
        assertEquals(2, controller.snapshot.value.consecutiveNudges)

        controller.onAssistantSpeechEnded(wasProactiveCheckIn = true)
        val nudge3 = controller.triggerProactiveCheckInIfAllowed()
        assertNull("3rd nudge must be suppressed by max-2 anti-spam guard", nudge3)
        assertEquals(ProactiveVoiceState.LISTENING, controller.snapshot.value.state)

        // Pause phrases across EN / BN / Banglish / HI / Hinglish
        assertTrue(controller.onUserSpeechDetected("wait"))
        assertEquals(ProactiveVoiceState.PAUSED_BY_USER, controller.snapshot.value.state)
        assertTrue(ProactiveVoiceController.isPausePhrase("chup thako"))
        assertTrue(ProactiveVoiceController.isPausePhrase("একটু থামো"))
        assertTrue(ProactiveVoiceController.isPausePhrase("ruko"))
        assertFalse(ProactiveVoiceController.isPausePhrase("Explain Kotlin coroutines"))

        // Markdown stripping & sentence chunking
        val chunks = controller.prepareSpeechChunks("# Heading\n**Bold** answer with `code` and https://example.com link. Second sentence!")
        val joined = chunks.joinToString(" ")
        assertFalse(joined.contains("**"))
        assertFalse(joined.contains("#"))
        assertFalse(joined.contains("https://"))
        assertTrue(joined.contains("Bold answer"))
    }

    @Test
    fun `ScopedAgentSafetyGuard enforces hard package allowlist and sensitive screen detection`() {
        val chromeOnly = setOf("com.android.chrome")
        assertTrue(ScopedAgentSafetyGuard.isPackageAllowed("com.android.chrome", chromeOnly))
        assertFalse(ScopedAgentSafetyGuard.isPackageAllowed("com.whatsapp", chromeOnly))
        assertFalse(ScopedAgentSafetyGuard.isPackageAllowed("", chromeOnly))
        assertFalse(ScopedAgentSafetyGuard.isPackageAllowed(null, chromeOnly))
        assertFalse(ScopedAgentSafetyGuard.isPackageAllowed("com.android.chrome", emptySet()))

        assertTrue(ScopedAgentSafetyGuard.containsSensitiveText(listOf("Sign in to Google Account")))
        assertTrue(ScopedAgentSafetyGuard.containsSensitiveText(listOf("Enter OTP verification code")))
        assertTrue(ScopedAgentSafetyGuard.containsSensitiveText(listOf("I'm not a robot CAPTCHA")))
        assertTrue(ScopedAgentSafetyGuard.containsSensitiveText(listOf("Confirm payment CVV")))
        assertFalse(ScopedAgentSafetyGuard.containsSensitiveText(listOf("Ask anything", "Send prompt")))

        assertTrue(ScopedAgentSafetyGuard.sensitiveScreenAnnouncement("bn-IN").contains("লগইন"))
        assertTrue(ScopedAgentSafetyGuard.sensitiveScreenAnnouncement("hi-IN").contains("लॉगिन"))
        assertTrue(ScopedAgentSafetyGuard.sensitiveScreenAnnouncement("en-IN").contains("login"))
    }

    @Test
    fun `PromptTaskQueueManager executes sequential Direct API prompts and checks text stability`() = runBlocking {
        val seenPrompts = mutableListOf<String>()
        val manager = PromptTaskQueueManager(
            directApiRunner = { p ->
                seenPrompts.add(p)
                Result.success("Done: $p")
            },
            dispatcher = kotlinx.coroutines.Dispatchers.IO
        )
        manager.enqueueAll(listOf("Prompt 1", "Prompt 2", "Prompt 3"))
        manager.startQueue(ExecutionBackend.DIRECT_API)

        val deadline = System.currentTimeMillis() + 5_000L
        while (manager.snapshot.value.isRunning && System.currentTimeMillis() < deadline) {
            kotlinx.coroutines.delay(50L)
        }
        assertFalse("Queue should have finished within 5s", manager.snapshot.value.isRunning)
        assertEquals(listOf("Prompt 1", "Prompt 2", "Prompt 3"), seenPrompts)
        assertTrue(manager.snapshot.value.items.all { it.status == QueuedPromptStatus.COMPLETED })

        assertFalse(PromptTaskQueueManager.isTextStable("a", "b", 5_000L))
        assertFalse(PromptTaskQueueManager.isTextStable("same", "same", 1_000L))
        assertTrue(PromptTaskQueueManager.isTextStable("same", "same", 2_500L))
    }

    @Test
    fun `GitHubWorkflowPoller strips Authorization header on 302 redirect and extracts APK safely`() = runBlocking {
        // Build minimal in-memory ZIP containing app-debug.apk
        val zipBytes = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(ZipEntry("nested/app-debug.apk"))
                zos.write("FAKE_APK_BYTES".toByteArray())
                zos.closeEntry()
            }
            baos.toByteArray()
        }

        // Mock GitHub API responses: runs -> artifacts -> 302 redirect to blobServer
        apiServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"workflow_runs":[{"id":991,"name":"Android CI","status":"completed","conclusion":"success"}]}"""
            )
        )
        apiServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"artifacts":[{"id":555,"name":"app-debug-apk","size_in_bytes":100,"expired":false}]}"""
            )
        )
        val blobUrl = blobServer.url("/presigned/artifact.zip").toString()
        apiServer.enqueue(
            MockResponse().setResponseCode(302).addHeader("Location", blobUrl)
        )
        blobServer.enqueue(
            MockResponse().setResponseCode(200).setBody(okio.Buffer().write(zipBytes))
        )

        val tempDir: File = Files.createTempDirectory("gh_poller_test").toFile()
        try {
            val poller = GitHubWorkflowPoller(apiBaseUrl = apiServer.url("/").toString())
            val res = poller.pollAndDownloadApk(
                owner = "owner",
                repo = "repo",
                authToken = "ghp_secret_test_token",
                outputDir = tempDir,
                languageTag = "bn-IN",
                maxTimeoutMs = 10_000L
            )
            assertTrue("Expected Success, got $res", res is WorkflowPollResult.Success)
            val success = res as WorkflowPollResult.Success
            assertNotNull(success.apkFile)
            assertTrue(success.apkFile!!.exists())
            assertEquals("app-debug.apk", success.apkFile.name)
            assertTrue(success.announcementText.contains("APK"))

            // Verify API requests carried official headers & Bearer token
            val req1 = apiServer.takeRequest()
            assertEquals("application/vnd.github+json", req1.getHeader("Accept"))
            assertEquals("2022-11-28", req1.getHeader("X-GitHub-Api-Version"))
            assertEquals("Bearer ghp_secret_test_token", req1.getHeader("Authorization"))

            val req2 = apiServer.takeRequest()
            assertTrue(req2.path!!.contains("/artifacts"))

            val req3 = apiServer.takeRequest()
            assertTrue(req3.path!!.contains("/artifacts/555/zip"))
            assertEquals("Bearer ghp_secret_test_token", req3.getHeader("Authorization"))

            // CRITICAL SECURITY VERIFICATION: redirected blob request MUST NOT carry Authorization header!
            val blobReq = blobServer.takeRequest()
            assertNull("Authorization header leaked on 302 redirect!", blobReq.getHeader("Authorization"))

            // Backoff verification: 15s -> 30s -> 45s
            assertEquals(15_000L, GitHubWorkflowPoller.pollBackoffMs(0))
            assertEquals(30_000L, GitHubWorkflowPoller.pollBackoffMs(1))
            assertEquals(45_000L, GitHubWorkflowPoller.pollBackoffMs(2))
            assertEquals(45_000L, GitHubWorkflowPoller.pollBackoffMs(5))

            // Multilingual announcements
            assertTrue(GitHubWorkflowPoller.buildSuccessAnnouncement("bn-IN").contains("তোমার কাজ"))
            assertTrue(GitHubWorkflowPoller.buildSuccessAnnouncement("hi-IN").contains("तुम्हारा काम"))
            assertTrue(GitHubWorkflowPoller.buildSuccessAnnouncement("en-IN").contains("complete"))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
