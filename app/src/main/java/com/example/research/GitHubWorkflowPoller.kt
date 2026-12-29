package com.example.research

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.Environment
import androidx.core.app.NotificationCompat
import com.example.R
import com.example.audit.APIRequestInspector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Pillar 3 — Direct GitHub Actions REST API Poller & Safe APK Artifact Downloader.
 *
 * Security & Reliability Guarantees:
 * - Official GitHub REST API headers: `Accept: application/vnd.github+json`,
 *   `X-GitHub-Api-Version: 2022-11-28`, `Authorization: Bearer <PAT>`.
 * - Strips the `Authorization` header completely when following GitHub's `302 Found` redirect
 *   to cloud blob storage (S3 / Azure Blob) so signed URLs never return HTTP 400/403 and PATs
 *   never leak to third-party hosts.
 * - Uses Zip-Slip path validation when extracting `.apk` files into app-scoped downloads dir.
 * - Exponential poll backoff: `15s -> 30s -> 45s`, capped at `20 min`, cancellable anytime.
 */
sealed class WorkflowPollResult {
    data class Success(
        val runId: Long,
        val workflowName: String,
        val apkFile: File?,
        val announcementText: String
    ) : WorkflowPollResult()

    data class Failure(
        val runId: Long,
        val workflowName: String,
        val failedStepName: String?,
        val announcementText: String
    ) : WorkflowPollResult()

    data class Timeout(val announcementText: String) : WorkflowPollResult()
    data class Error(val message: String) : WorkflowPollResult()
}

data class GitHubWorkflowRunInfo(
    val id: Long,
    val name: String,
    val status: String,
    val conclusion: String?
)

data class GitHubArtifactInfo(
    val id: Long,
    val name: String,
    val sizeInBytes: Long
)

class GitHubWorkflowPoller(
    private val apiClient: OkHttpClient = defaultApiClient(),
    private val redirectClient: OkHttpClient = defaultRedirectClient(),
    private val apiBaseUrl: String = "https://api.github.com"
) {

    /**
     * Polls latest workflow run until completion, downloads the APK artifact ZIP (stripping
     * `Authorization` header on 302 redirect), extracts the `.apk`, and returns a localized
     * voice announcement string.
     */
    suspend fun pollAndDownloadApk(
        owner: String,
        repo: String,
        authToken: String?,
        outputDir: File,
        languageTag: String = "en-IN",
        maxTimeoutMs: Long = MAX_POLL_TIMEOUT_MS,
        onStatusUpdate: (String) -> Unit = {},
        contextForNotification: Context? = null
    ): WorkflowPollResult = withContext(Dispatchers.IO) {
        val cleanToken = authToken?.trim()?.takeIf { it.isNotBlank() }
        val startedAtMs = System.currentTimeMillis()
        var attempt = 0

        try {
            while (System.currentTimeMillis() - startedAtMs < maxTimeoutMs) {
                val runs = fetchLatestRuns(owner, repo, cleanToken)
                val latest = runs.firstOrNull()
                if (latest != null) {
                    onStatusUpdate("Build '${latest.name}' (#${latest.id}): ${latest.status}")
                    if (latest.status.equals("completed", ignoreCase = true)) {
                        return@withContext when (latest.conclusion?.lowercase()) {
                            "success" -> {
                                val artifacts = fetchRunArtifacts(owner, repo, latest.id, cleanToken)
                                val apkArtifact = artifacts.firstOrNull {
                                    it.name.contains("apk", ignoreCase = true)
                                } ?: artifacts.firstOrNull()
                                val apkFile = if (apkArtifact != null) {
                                    onStatusUpdate("Downloading artifact '${apkArtifact.name}'...")
                                    downloadAndExtractApk(
                                        owner = owner,
                                        repo = repo,
                                        artifactId = apkArtifact.id,
                                        token = cleanToken,
                                        outputDir = outputDir
                                    )
                                } else null
                                val announcement = buildSuccessAnnouncement(languageTag)
                                if (contextForNotification != null) {
                                    postCompletionNotification(contextForNotification, "APK Ready", announcement)
                                }
                                WorkflowPollResult.Success(
                                    runId = latest.id,
                                    workflowName = latest.name,
                                    apkFile = apkFile,
                                    announcementText = announcement
                                )
                            }
                            "failure", "cancelled", "timed_out" -> {
                                val failedStep = fetchFailedStepName(owner, repo, latest.id, cleanToken)
                                val announcement = buildFailureAnnouncement(languageTag, failedStep)
                                if (contextForNotification != null) {
                                    postCompletionNotification(contextForNotification, "Build Failed", announcement)
                                }
                                WorkflowPollResult.Failure(
                                    runId = latest.id,
                                    workflowName = latest.name,
                                    failedStepName = failedStep,
                                    announcementText = announcement
                                )
                            }
                            else -> WorkflowPollResult.Error("Workflow ended with conclusion: ${latest.conclusion ?: "unknown"}")
                        }
                    }
                }
                val waitMs = pollBackoffMs(attempt)
                attempt++
                delay(waitMs)
            }
            WorkflowPollResult.Timeout(buildTimeoutAnnouncement(languageTag))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            WorkflowPollResult.Error(APIRequestInspector.scrubSecrets(e.localizedMessage ?: "GitHub poll error."))
        }
    }

    internal suspend fun fetchLatestRuns(
        owner: String,
        repo: String,
        token: String?
    ): List<GitHubWorkflowRunInfo> {
        val url = "${apiBaseUrl.trimEnd('/')}/repos/$owner/$repo/actions/runs?per_page=5"
        val req = buildGitHubRequest(url, token)
        executeCancellable(apiClient, req).use { resp ->
            if (!resp.isSuccessful) error("GitHub runs API HTTP ${resp.code}")
            val json = JSONObject(resp.body?.string().orEmpty())
            val arr = json.optJSONArray("workflow_runs") ?: return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    add(
                        GitHubWorkflowRunInfo(
                            id = obj.optLong("id"),
                            name = obj.optString("name", "Workflow"),
                            status = obj.optString("status", "unknown"),
                            conclusion = obj.optString("conclusion").takeIf { it.isNotBlank() && it != "null" }
                        )
                    )
                }
            }
        }
    }

    internal suspend fun fetchRunArtifacts(
        owner: String,
        repo: String,
        runId: Long,
        token: String?
    ): List<GitHubArtifactInfo> {
        val url = "${apiBaseUrl.trimEnd('/')}/repos/$owner/$repo/actions/runs/$runId/artifacts"
        val req = buildGitHubRequest(url, token)
        executeCancellable(apiClient, req).use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val json = JSONObject(resp.body?.string().orEmpty())
            val arr = json.optJSONArray("artifacts") ?: return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    if (obj.optBoolean("expired", false)) continue
                    add(
                        GitHubArtifactInfo(
                            id = obj.optLong("id"),
                            name = obj.optString("name", "artifact"),
                            sizeInBytes = obj.optLong("size_in_bytes", 0L)
                        )
                    )
                }
            }
        }
    }

    private suspend fun fetchFailedStepName(
        owner: String,
        repo: String,
        runId: Long,
        token: String?
    ): String? {
        val url = "${apiBaseUrl.trimEnd('/')}/repos/$owner/$repo/actions/runs/$runId/jobs"
        val req = buildGitHubRequest(url, token)
        return runCatching {
            executeCancellable(apiClient, req).use { resp ->
                if (!resp.isSuccessful) return@use null
                val json = JSONObject(resp.body?.string().orEmpty())
                val jobs = json.optJSONArray("jobs") ?: return@use null
                for (i in 0 until jobs.length()) {
                    val job = jobs.optJSONObject(i) ?: continue
                    val steps = job.optJSONArray("steps") ?: continue
                    for (j in 0 until steps.length()) {
                        val step = steps.optJSONObject(j) ?: continue
                        if (step.optString("conclusion").equals("failure", ignoreCase = true)) {
                            return@use step.optString("name").takeIf { it.isNotBlank() }
                        }
                    }
                }
                null
            }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
    }

    /**
     * Downloads an artifact ZIP cleanly:
     * 1. First request hits GitHub API WITH `Authorization: Bearer <PAT>` and redirects DISABLED.
     * 2. On `301/302/303/307/308`, follows the `Location` URL WITHOUT `Authorization` header
     *    so Azure/S3 presigned blob URLs never reject with HTTP 400/403 and PATs never leak!
     */
    internal suspend fun downloadAndExtractApk(
        owner: String,
        repo: String,
        artifactId: Long,
        token: String?,
        outputDir: File
    ): File? {
        outputDir.mkdirs()
        val apiUrl = "${apiBaseUrl.trimEnd('/')}/repos/$owner/$repo/actions/artifacts/$artifactId/zip"
        val initialReq = buildGitHubRequest(apiUrl, token)

        val zipFile = File(outputDir, "artifact_${artifactId}.zip")
        val downloaded = executeCancellable(redirectClient, initialReq).use { resp ->
            when {
                resp.code in 300..399 -> {
                    val location = resp.header("Location")?.trim().orEmpty()
                    if (location.isEmpty()) error("GitHub artifact redirect missing Location header.")
                    // STRICT SECURITY: NEVER send Authorization header to redirected storage host!
                    val redirectedReq = Request.Builder()
                        .url(location)
                        .get()
                        .header("User-Agent", "Sandy-Android-GitHubPoller")
                        .build()
                    executeCancellable(apiClient, redirectedReq).use { blobResp ->
                        if (!blobResp.isSuccessful) error("Artifact download failed HTTP ${blobResp.code}")
                        saveResponseBodyToFile(blobResp, zipFile)
                    }
                }
                resp.isSuccessful -> saveResponseBodyToFile(resp, zipFile)
                else -> error("GitHub artifact ZIP HTTP ${resp.code}")
            }
        }
        return try {
            extractFirstApkSafely(downloaded, outputDir)
        } finally {
            runCatching { if (downloaded.exists()) downloaded.delete() }
        }
    }

    private fun saveResponseBodyToFile(resp: Response, target: File): File {
        val body = resp.body ?: error("Empty artifact response body.")
        body.byteStream().use { input ->
            FileOutputStream(target).use { output ->
                val buffer = ByteArray(8 * 1024)
                var read = input.read(buffer)
                while (read != -1) {
                    output.write(buffer, 0, read)
                    read = input.read(buffer)
                }
            }
        }
        return target
    }

    private fun extractFirstApkSafely(zipFile: File, outputDir: File): File? {
        val canonicalDir = outputDir.canonicalFile
        ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name.endsWith(".apk", ignoreCase = true)) {
                    val safeName = File(entry.name).name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                    val outFile = File(canonicalDir, safeName).canonicalFile
                    // Zip-Slip path traversal guard
                    if (!outFile.path.startsWith(canonicalDir.path + File.separator)) {
                        error("Blocked unsafe ZIP entry path: ${entry.name}")
                    }
                    FileOutputStream(outFile).use { fos ->
                        val buffer = ByteArray(8 * 1024)
                        var read = zis.read(buffer)
                        while (read != -1) {
                            fos.write(buffer, 0, read)
                            read = zis.read(buffer)
                        }
                    }
                    return outFile
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return null
    }

    private fun buildGitHubRequest(url: String, token: String?): Request {
        val builder = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", GITHUB_API_VERSION)
            .header("User-Agent", "Sandy-Android-GitHubPoller")
        if (!token.isNullOrBlank()) {
            builder.header("Authorization", "Bearer $token")
        }
        return builder.build()
    }

    private suspend fun executeCancellable(client: OkHttpClient, req: Request): Response =
        suspendCancellableCoroutine { continuation ->
            val call: Call = client.newCall(req)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (!continuation.isActive) {
                        response.close()
                        return
                    }
                    continuation.resume(response)
                }
            })
        }

    private fun postCompletionNotification(context: Context, title: String, message: String) {
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    "GitHub Build Watcher",
                    NotificationManager.IMPORTANCE_DEFAULT
                )
                nm.createNotificationChannel(channel)
            }
            val notif = NotificationCompat.Builder(context, NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(message)
                .setAutoCancel(true)
                .build()
            nm.notify(NOTIFICATION_ID, notif)
        }
    }

    companion object {
        const val GITHUB_API_VERSION = "2022-11-28"
        const val MAX_POLL_TIMEOUT_MS = 20L * 60L * 1_000L // 20 min
        private const val NOTIFICATION_CHANNEL_ID = "github_workflow_poller_channel"
        private const val NOTIFICATION_ID = 2042

        fun pollBackoffMs(attemptIndex: Int): Long = when {
            attemptIndex <= 0 -> 15_000L
            attemptIndex == 1 -> 30_000L
            else -> 45_000L
        }

        fun resolveDownloadsDir(context: Context): File =
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(context.filesDir, "downloads")

        fun buildSuccessAnnouncement(languageTag: String): String = when {
            languageTag.startsWith("bn", ignoreCase = true) ->
                "তোমার কাজ হয়ে গেছে, নতুন APK ডাউনলোড হয়ে গেছে।"
            languageTag.startsWith("hi", ignoreCase = true) ->
                "तुम्हारा काम हो गया है, नया APK डाउनलोड हो गया है।"
            else ->
                "Your task is complete, and the new APK is ready."
        }

        fun buildFailureAnnouncement(languageTag: String, failedStep: String?): String {
            val step = failedStep?.takeIf { it.isNotBlank() }
            return when {
                languageTag.startsWith("bn", ignoreCase = true) ->
                    if (step != null) "বিল্ড ব্যর্থ হয়েছে। ধাপ: $step" else "গিটহাব বিল্ড ব্যর্থ হয়েছে।"
                languageTag.startsWith("hi", ignoreCase = true) ->
                    if (step != null) "बिल्ड फ़ेल हो गया। स्टेप: $step" else "गिटहब बिल्ड फ़ेल हो गया।"
                else ->
                    if (step != null) "GitHub build failed at step: $step." else "GitHub build failed."
            }
        }

        fun buildTimeoutAnnouncement(languageTag: String): String = when {
            languageTag.startsWith("bn", ignoreCase = true) -> "২০ মিনিট পেরিয়ে গেছে, বিল্ড পোলিং বন্ধ করা হয়েছে।"
            languageTag.startsWith("hi", ignoreCase = true) -> "20 मिनट बीत गए, बिल्ड पोलिंग रोक दी गई है।"
            else -> "GitHub build polling timed out after 20 minutes."
        }

        fun defaultApiClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15_000L, TimeUnit.MILLISECONDS)
            .readTimeout(30_000L, TimeUnit.MILLISECONDS)
            .callTimeout(60_000L, TimeUnit.MILLISECONDS)
            .build()

        fun defaultRedirectClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15_000L, TimeUnit.MILLISECONDS)
            .readTimeout(30_000L, TimeUnit.MILLISECONDS)
            .callTimeout(60_000L, TimeUnit.MILLISECONDS)
            .build()
    }
}
