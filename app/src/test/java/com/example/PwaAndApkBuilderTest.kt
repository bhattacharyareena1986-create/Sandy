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
                assertTrue(names.contains("vercel.json"))
                assertTrue(names.contains("sw.js"))
                assertTrue(names.contains("app.js"))
                assertFalse("Path traversal entry must be stripped", names.any { it.contains("..") })

                val indexHtml = zf.getInputStream(zf.getEntry("index.html")).bufferedReader().readText()
                assertTrue(indexHtml.contains("manifest.json"))
                assertTrue(indexHtml.contains("serviceWorker.register('./sw.js')"))
                assertTrue(indexHtml.contains("viewport-fit=cover"))
                assertTrue(indexHtml.contains("100dvh"))
                assertTrue(indexHtml.contains("sm-pwa-runtime-shield"))
                assertTrue(indexHtml.contains("AndroidPreviewBridge"))
                assertTrue(indexHtml.contains("webglcontextlost"))
                assertTrue(indexHtml.contains("Reload Game"))

                val manifestText = zf.getInputStream(zf.getEntry("manifest.json")).bufferedReader().readText()
                val manifestJson = org.json.JSONObject(manifestText)
                assertEquals("standalone", manifestJson.getString("display"))
                assertEquals("/", manifestJson.getString("start_url"))
                assertEquals("/", manifestJson.getString("scope"))
                assertEquals("/icon.svg", manifestJson.getJSONArray("icons").getJSONObject(0).getString("src"))

                val vercelText = zf.getInputStream(zf.getEntry("vercel.json")).bufferedReader().readText()
                val vercelJson = org.json.JSONObject(vercelText)
                assertEquals(".", vercelJson.getString("outputDirectory"))
                val rewriteSource = vercelJson.getJSONArray("rewrites").getJSONObject(0).getString("source")
                assertTrue(rewriteSource.contains("wasm"))
                assertTrue(rewriteSource.contains("glb"))
                assertTrue(vercelText.contains("no-cache, no-store, must-revalidate"))
                assertTrue(vercelText.contains("/sw.js"))

                val swJs = zf.getInputStream(zf.getEntry("sw.js")).bufferedReader().readText()
                assertTrue(swJs.contains("event.request.mode === 'navigate'"))
                assertFalse("sw.js precache list must never include vercel.json", swJs.contains("vercel.json"))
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
        assertTrue(yaml.contains("actions/checkout@v7"))
        assertTrue(yaml.contains("actions/setup-java@v6"))
        assertTrue(yaml.contains("gradle/actions/setup-gradle@v6"))
        assertTrue(yaml.contains("gradle-version: '8.11.1'"))
        assertTrue(yaml.contains("cache-disabled: true"))
        assertTrue(yaml.contains("actions/upload-artifact@v7"))
        assertTrue(yaml.contains("retention-days: 1"))
        assertTrue(yaml.contains("set -euo pipefail"))
        assertTrue(yaml.contains("GITHUB_STEP_SUMMARY"))
        assertFalse("Generated workflow must not use legacy @v4 actions", yaml.contains("@v4"))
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
