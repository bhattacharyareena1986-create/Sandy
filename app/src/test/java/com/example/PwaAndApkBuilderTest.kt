package com.example

import com.example.audit.GeminiTestRunner
import com.example.data.models.GeneratedArtifactFile
import com.example.database.GeminiTestReportEntity
import com.example.workspace.GitHubApkBuilderService
import com.example.workspace.PwaBundleExporter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PwaAndApkBuilderTest {

    @Test
    fun `pwa exporter creates valid installable bundle and strips path traversal entries`() {
        val tempZip = File.createTempFile("test_pwa_", ".zip")
        try {
            val files = listOf(
                GeneratedArtifactFile(path = "app.js", language = "js", content = "console.log('ok');"),
                GeneratedArtifactFile(path = "../evil.js", language = "js", content = "alert(1);")
            )
            val result = PwaBundleExporter.buildPwaZip(
                appTitle = "Neon Arcade",
                previewHtml = "<html><head><title>Neon Arcade</title></head><body><canvas></canvas></body></html>",
                files = files,
                outputZipFile = tempZip
            )
            assertTrue("Expected buildPwaZip success: ${result.exceptionOrNull()}", result.isSuccess)

            ZipFile(tempZip).use { zf ->
                val names = zf.entries().toList().map { it.name }.toSet()
                assertTrue(names.contains("index.html"))
                assertTrue(names.contains("manifest.json"))
                assertTrue(names.contains("icon.svg"))
                assertTrue(names.contains("sw.js"))
                assertTrue(names.contains("app.js"))
                assertFalse("Path traversal entry must be stripped", names.any { it.contains("..") })

                val indexHtml = zf.getInputStream(zf.getEntry("index.html")).bufferedReader().readText()
                assertTrue(indexHtml.contains("manifest.json"))
                assertTrue(indexHtml.contains("serviceWorker.register('./sw.js')"))

                val manifest = zf.getInputStream(zf.getEntry("manifest.json")).bufferedReader().readText()
                assertTrue(manifest.contains("\"display\": \"standalone\""))
            }
        } finally {
            tempZip.delete()
        }
    }

    @Test
    fun `github apk builder validates repo slugs strictly and builds workflow yaml`() {
        assertEquals("octocat/my-app", GitHubApkBuilderService.normalizeAndValidateRepoSlug("octocat/my-app"))
        assertEquals(
            "octocat/my-app",
            GitHubApkBuilderService.normalizeAndValidateRepoSlug("https://github.com/octocat/my-app.git")
        )
        assertNull(GitHubApkBuilderService.normalizeAndValidateRepoSlug("../secret/repo"))
        assertNull(GitHubApkBuilderService.normalizeAndValidateRepoSlug("https://evil.com/octocat/repo"))
        assertNull(GitHubApkBuilderService.normalizeAndValidateRepoSlug("not-a-repo"))

        val yaml = GitHubApkBuilderService.buildWebViewApkWorkflowYaml("Space Shooter")
        assertTrue(yaml.contains("workflow_dispatch:"))
        assertTrue(yaml.contains("actions/upload-artifact@v4"))
        assertTrue(yaml.contains("gradle assembleDebug"))
        assertNotNull(yaml)
    }

    @Test
    fun `copy live link refuses raw markdown or data uri when no https url or github token exists`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val runner = GeminiTestRunner(dao = null, credentialStore = null)
        val report = GeminiTestReportEntity(
            id = "qa_no_url_1",
            conversationId = "conv_1",
            projectTitle = "Local Game",
            createdAtEpochMs = 1L,
            overallPassed = true,
            staticIssuesCount = 0,
            runtimeErrorsCount = 0,
            averageFps = 60.0,
            minFps = 58.0,
            maxFps = 60.0,
            reportMarkdown = "# GEMINI TEST REPORT\nRaw markdown should NEVER be copied as a link",
            zipBundlePath = null,
            videoPath = null,
            videoStatusNote = "",
            liveLinkUrl = "data:text/html;charset=utf-8,%3Chtml%3E"
        )
        val res = runner.createOrCopyLiveLink(
            context = context,
            report = report,
            previewHtml = "<html><body>hi</body></html>",
            files = emptyList()
        )
        assertTrue("Expected failure when no real http(s) URL or GitHub token exists", res.isFailure)
        assertTrue(
            res.exceptionOrNull()?.message.orEmpty().contains("No live https:// URL", ignoreCase = true)
        )
    }
}
