package com.example.workspace

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import androidx.core.content.FileProvider
import com.example.audit.APIRequestInspector
import com.example.data.models.GeneratedArtifactFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

enum class ApkBuildPhase(val label: String) {
    IDLE("Ready"),
    PUSHING_FILES("Pushing project & workflow"),
    QUEUED("Queued on GitHub Actions"),
    BUILDING("Building APK"),
    DOWNLOADING("Downloading APK artifact"),
    READY("APK Ready"),
    FAILED("Build Failed")
}

data class ApkBuildState(
    val phase: ApkBuildPhase = ApkBuildPhase.IDLE,
    val statusMessage: String = "",
    val workflowRunUrl: String? = null,
    val downloadedApkPath: String? = null,
    val savedDisplayName: String? = null,
    val errorMessage: String? = null
) {
    val isBusy: Boolean
        get() = phase in setOf(
            ApkBuildPhase.PUSHING_FILES,
            ApkBuildPhase.QUEUED,
            ApkBuildPhase.BUILDING,
            ApkBuildPhase.DOWNLOADING
        )
}

/**
 * Real GitHub Actions cloud APK builder ($0.00 public/free runner minutes).
 * Never fakes compilation: pushes generated web files + a real Gradle/WebView build workflow
 * via GitHub REST API, polls actual workflow run status, downloads the artifact ZIP, extracts
 * the .apk safely (Zip Slip protected), and exposes a FileProvider install intent.
 */
class GitHubApkBuilderService(
    private val apiBaseUrl: String = "https://api.github.com",
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
) {
    private val _state = MutableStateFlow(ApkBuildState())
    val state: StateFlow<ApkBuildState> = _state.asStateFlow()

    suspend fun pushAndBuildApk(
        context: Context,
        token: String,
        repoSlug: String,
        appTitle: String,
        previewHtml: String?,
        files: List<GeneratedArtifactFile>,
        branch: String = "main",
        maxPollAttempts: Int = 24,
        pollIntervalMs: Long = 10_000L
    ): Result<ApkBuildState> = withContext(Dispatchers.IO) {
        val cleanToken = token.trim()
        if (cleanToken.isEmpty()) {
            val err = "GitHub Personal Access Token is required (repo + workflow scopes)."
            _state.value = ApkBuildState(phase = ApkBuildPhase.FAILED, errorMessage = err, statusMessage = err)
            return@withContext Result.failure(IllegalArgumentException(err))
        }
        val cleanRepo = normalizeAndValidateRepoSlug(repoSlug)
            ?: run {
                val err = "Enter a valid repository slug like owner/my-app."
                _state.value = ApkBuildState(phase = ApkBuildPhase.FAILED, errorMessage = err, statusMessage = err)
                return@withContext Result.failure(IllegalArgumentException(err))
            }
        val htmlContent = previewHtml?.takeIf { it.isNotBlank() }
            ?: files.firstOrNull { it.path.endsWith(".html", ignoreCase = true) }?.content
        if (htmlContent.isNullOrBlank()) {
            val err = "Generate an HTML/web app first before pushing to GitHub Actions APK builder."
            _state.value = ApkBuildState(phase = ApkBuildPhase.FAILED, errorMessage = err, statusMessage = err)
            return@withContext Result.failure(IllegalStateException(err))
        }

        runCatching {
            _state.value = ApkBuildState(
                phase = ApkBuildPhase.PUSHING_FILES,
                statusMessage = "Uploading www/index.html & build-apk.yml to $cleanRepo..."
            )

            putRepoFile(
                token = cleanToken,
                repo = cleanRepo,
                path = "www/index.html",
                contentBytes = htmlContent.toByteArray(Charsets.UTF_8),
                message = "chore: update web app source from Super Mixed",
                branch = branch
            )

            files.take(12).forEach { file ->
                val safeRel = PwaBundleExporter.sanitizeEntryPath(file.path) ?: return@forEach
                if (!safeRel.equals("index.html", ignoreCase = true) && file.content.isNotBlank()) {
                    putRepoFile(
                        token = cleanToken,
                        repo = cleanRepo,
                        path = "www/$safeRel",
                        contentBytes = file.content.toByteArray(Charsets.UTF_8),
                        message = "chore: add www/$safeRel",
                        branch = branch
                    )
                }
            }

            putRepoFile(
                token = cleanToken,
                repo = cleanRepo,
                path = WORKFLOW_PATH,
                contentBytes = buildWebViewApkWorkflowYaml(appTitle).toByteArray(Charsets.UTF_8),
                message = "ci: add Android WebView debug APK build workflow",
                branch = branch
            )

            val dispatchStartedAtMs = System.currentTimeMillis() - 5_000L
            triggerWorkflowDispatch(cleanToken, cleanRepo, branch)
            _state.value = ApkBuildState(
                phase = ApkBuildPhase.QUEUED,
                statusMessage = "Workflow triggered on $cleanRepo. Waiting for GitHub runner..."
            )

            var runId: Long? = null
            var runUrl: String? = null
            var completedSuccess = false
            var transientPollFailures = 0

            for (attempt in 1..maxPollAttempts) {
                delay(pollIntervalMs)
                val latest = try {
                    fetchLatestWorkflowRun(cleanToken, cleanRepo, dispatchStartedAtMs).also {
                        transientPollFailures = 0
                    }
                } catch (io: java.io.IOException) {
                    transientPollFailures++
                    if (transientPollFailures > 3) throw io
                    _state.value = ApkBuildState(
                        phase = ApkBuildPhase.QUEUED,
                        statusMessage = "Transient network blip while polling CI ($transientPollFailures/3); retrying...",
                        workflowRunUrl = runUrl
                    )
                    null
                }
                if (latest != null) {
                    runId = latest.id
                    runUrl = latest.htmlUrl
                    when {
                        latest.status == "completed" && latest.conclusion == "success" -> {
                            completedSuccess = true
                            break
                        }
                        latest.status == "completed" -> {
                            error("GitHub Actions run finished with conclusion '${latest.conclusion ?: "unknown"}'.")
                        }
                        latest.status == "in_progress" -> {
                            _state.value = ApkBuildState(
                                phase = ApkBuildPhase.BUILDING,
                                statusMessage = "Building APK on GitHub Actions (poll $attempt/$maxPollAttempts)...",
                                workflowRunUrl = runUrl
                            )
                        }
                        else -> {
                            _state.value = ApkBuildState(
                                phase = ApkBuildPhase.QUEUED,
                                statusMessage = "Queued on GitHub Actions (poll $attempt/$maxPollAttempts)...",
                                workflowRunUrl = runUrl
                            )
                        }
                    }
                }
            }

            if (!completedSuccess || runId == null) {
                val msg = "Build is still running on GitHub Actions. Check progress in your repository Actions tab."
                val out = ApkBuildState(
                    phase = ApkBuildPhase.QUEUED,
                    statusMessage = msg,
                    workflowRunUrl = runUrl
                )
                _state.value = out
                return@runCatching out
            }

            _state.value = ApkBuildState(
                phase = ApkBuildPhase.DOWNLOADING,
                statusMessage = "Downloading compiled APK artifact...",
                workflowRunUrl = runUrl
            )
            val artifactUrl = fetchApkArtifactDownloadUrl(cleanToken, cleanRepo, runId)
                ?: error("Workflow succeeded, but no APK artifact was attached.")
            val apkFile = downloadAndExtractApk(context, cleanToken, artifactUrl, cleanRepo)
            val displayName = "${cleanRepo.substringAfter('/')}_debug.apk"
            val saved = saveApkToDownloads(context, apkFile, displayName)

            val done = ApkBuildState(
                phase = ApkBuildPhase.READY,
                statusMessage = if (saved) {
                    "APK ready & saved to Downloads/SuperMixedMultiModel/$displayName"
                } else {
                    "APK downloaded & ready to install."
                },
                workflowRunUrl = runUrl,
                downloadedApkPath = apkFile.absolutePath,
                savedDisplayName = displayName
            )
            _state.value = done
            done
        }.onFailure { err ->
            val safeMsg = APIRequestInspector.scrubSecrets(err.localizedMessage ?: "GitHub APK build failed.")
            _state.value = ApkBuildState(
                phase = ApkBuildPhase.FAILED,
                statusMessage = safeMsg,
                errorMessage = safeMsg
            )
        }
    }

    internal fun putRepoFile(
        token: String,
        repo: String,
        path: String,
        contentBytes: ByteArray,
        message: String,
        branch: String
    ) {
        val base = apiBaseUrl.trimEnd('/')
        val getReq = Request.Builder()
            .url("$base/repos/$repo/contents/$path?ref=$branch")
            .header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .get()
            .build()
        val existingSha = client.newCall(getReq).execute().use { resp ->
            when {
                resp.isSuccessful ->
                    JSONObject(resp.body?.string().orEmpty()).optString("sha").takeIf { it.isNotBlank() }
                resp.code == 404 -> null
                else -> error("Failed checking existing file '$path' on GitHub (HTTP ${resp.code}).")
            }
        }

        val encoded = Base64.encodeToString(contentBytes, Base64.NO_WRAP)
        val payload = JSONObject().apply {
            put("message", message)
            put("content", encoded)
            put("branch", branch)
            if (existingSha != null) put("sha", existingSha)
        }
        val putReq = Request.Builder()
            .url("$base/repos/$repo/contents/$path")
            .header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .put(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        client.newCall(putReq).execute().use { resp ->
            if (!resp.isSuccessful) {
                val body = resp.body?.string().orEmpty().take(240)
                error("Failed uploading $path (HTTP ${resp.code}): $body")
            }
        }
    }

    private fun triggerWorkflowDispatch(token: String, repo: String, branch: String) {
        val base = apiBaseUrl.trimEnd('/')
        val payload = JSONObject().put("ref", branch)
        val req = Request.Builder()
            .url("$base/repos/$repo/actions/workflows/$WORKFLOW_FILE/dispatches")
            .header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                error("Could not dispatch GitHub workflow (HTTP ${resp.code}). Verify 'workflow' token scope.")
            }
        }
    }

    internal data class WorkflowRunSummary(
        val id: Long,
        val status: String,
        val conclusion: String?,
        val htmlUrl: String?,
        val event: String = "",
        val createdAtMs: Long = 0L
    )

    internal fun parseIsoTimestampMs(rawIso: String): Long {
        val clean = rawIso.trim()
        if (clean.isEmpty()) return 0L
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX"
        )
        for (pattern in patterns) {
            runCatching {
                val fmt = java.text.SimpleDateFormat(pattern, java.util.Locale.US).apply {
                    timeZone = java.util.TimeZone.getTimeZone("UTC")
                }
                val parsed = fmt.parse(clean)
                if (parsed != null) return parsed.time
            }
        }
        return 0L
    }

    internal fun selectMatchingWorkflowRun(
        responseBody: String,
        minCreatedAtMs: Long
    ): WorkflowRunSummary? {
        val runs = runCatching {
            JSONObject(responseBody).optJSONArray("workflow_runs")
        }.getOrNull() ?: return null
        for (i in 0 until runs.length()) {
            val item = runs.optJSONObject(i) ?: continue
            val event = item.optString("event")
            val createdAtMs = parseIsoTimestampMs(item.optString("created_at"))
            if (event == "workflow_dispatch" && createdAtMs >= minCreatedAtMs) {
                return WorkflowRunSummary(
                    id = item.optLong("id", 0L),
                    status = item.optString("status"),
                    conclusion = item.optString("conclusion").takeIf { it.isNotBlank() && it != "null" },
                    htmlUrl = item.optString("html_url").takeIf { it.startsWith("https://") },
                    event = event,
                    createdAtMs = createdAtMs
                )
            }
        }
        return null
    }

    private fun fetchLatestWorkflowRun(
        token: String,
        repo: String,
        minCreatedAtMs: Long
    ): WorkflowRunSummary? {
        val base = apiBaseUrl.trimEnd('/')
        val req = Request.Builder()
            .url("$base/repos/$repo/actions/workflows/$WORKFLOW_FILE/runs?event=workflow_dispatch&per_page=10")
            .header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            return selectMatchingWorkflowRun(resp.body?.string().orEmpty(), minCreatedAtMs)
        }
    }

    private fun fetchApkArtifactDownloadUrl(token: String, repo: String, runId: Long): String? {
        val base = apiBaseUrl.trimEnd('/')
        val req = Request.Builder()
            .url("$base/repos/$repo/actions/runs/$runId/artifacts")
            .header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val artifacts = JSONObject(resp.body?.string().orEmpty()).optJSONArray("artifacts") ?: return null
            for (i in 0 until artifacts.length()) {
                val obj = artifacts.getJSONObject(i)
                val url = obj.optString("archive_download_url")
                if (url.startsWith("https://")) {
                    return url
                }
            }
            return null
        }
    }

    private fun downloadAndExtractApk(
        context: Context,
        token: String,
        artifactZipUrl: String,
        repo: String
    ): File {
        val outDir = File(context.cacheDir, "apk_builds").apply { mkdirs() }
        val safeRepoName = repo.substringAfter('/').replace(Regex("[^A-Za-z0-9_.-]"), "_")
        val destApk = File(outDir, "${safeRepoName}_debug.apk")
        val req = Request.Builder()
            .url(artifactZipUrl)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                error("Failed downloading APK artifact (HTTP ${resp.code}).")
            }
            val bodyStream = resp.body?.byteStream() ?: error("Artifact response body was empty.")
            val maxApkBytes = 250L * 1024L * 1024L
            try {
                ZipInputStream(bodyStream).use { zis ->
                    var found = false
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val safeName = entry.name.substringAfterLast('/')
                        if (!entry.isDirectory && safeName.endsWith(".apk", ignoreCase = true) && !entry.name.contains("..")) {
                            val canonicalOut = destApk.canonicalPath
                            if (!canonicalOut.startsWith(outDir.canonicalPath + File.separator)) {
                                error("Blocked unsafe archive entry.")
                            }
                            var totalWritten = 0L
                            FileOutputStream(destApk).use { out ->
                                val buf = ByteArray(16 * 1024)
                                while (true) {
                                    val read = zis.read(buf)
                                    if (read < 0) break
                                    totalWritten += read
                                    if (totalWritten > maxApkBytes) {
                                        error("Extracted APK exceeded safety limit of 250 MB.")
                                    }
                                    out.write(buf, 0, read)
                                }
                            }
                            found = true
                            break
                        }
                        entry = zis.nextEntry
                    }
                    if (!found) {
                        error("Artifact archive did not contain a .apk file.")
                    }
                }
            } catch (t: Throwable) {
                runCatching { destApk.delete() }
                throw t
            }
        }
        return destApk
    }

    private fun saveApkToDownloads(context: Context, sourceApk: File, displayName: String): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/SuperMixedMultiModel")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
            return runCatching {
                val outStream = resolver.openOutputStream(uri)
                    ?: error("Unable to open MediaStore output stream.")
                outStream.use { out ->
                    FileInputStream(sourceApk).use { input -> input.copyTo(out) }
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                true
            }.onFailure {
                runCatching { resolver.delete(uri, null, null) }
            }.getOrDefault(false)
        } else {
            runCatching {
                @Suppress("DEPRECATION")
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "SuperMixedMultiModel"
                ).apply { mkdirs() }
                sourceApk.copyTo(File(dir, displayName), overwrite = true)
                true
            }.getOrDefault(false)
        }
    }

    companion object {
        const val WORKFLOW_FILE = "build-apk.yml"
        const val WORKFLOW_PATH = ".github/workflows/$WORKFLOW_FILE"
        private val REPO_SLUG_REGEX = Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")

        fun normalizeAndValidateRepoSlug(raw: String): String? {
            val cleaned = raw.trim()
                .removePrefix("https://github.com/")
                .removePrefix("http://github.com/")
                .removeSuffix(".git")
                .trim('/')
            return cleaned.takeIf { REPO_SLUG_REGEX.matches(it) }
        }

        fun createInstallApkIntent(context: Context, apkFile: File): Intent {
            val authority = "${context.packageName}.fileprovider"
            val apkUri = FileProvider.getUriForFile(context, authority, apkFile)
            return Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        fun buildWebViewApkWorkflowYaml(appTitle: String): String {
            val safeTitle = appTitle.trim().replace(Regex("[^A-Za-z0-9 _-]"), "").take(30).ifBlank { "Super Mixed App" }
            return """
                name: Build Android APK ($safeTitle)

                on:
                  workflow_dispatch:

                jobs:
                  build-apk:
                    runs-on: ubuntu-latest
                    steps:
                      - name: Checkout repository
                        uses: actions/checkout@v7

                      - name: Setup Java 17
                        uses: actions/setup-java@v6
                        with:
                          distribution: temurin
                          java-version: '17'

                      - name: Setup Gradle
                        uses: gradle/actions/setup-gradle@v6
                        with:
                          gradle-version: '8.11.1'
                          cache-disabled: true

                      - name: Scaffold WebView Android Wrapper
                        run: |
                          set -euo pipefail
                          mkdir -p android-wrapper/app/src/main/java/com/supermixed/webapp
                          mkdir -p android-wrapper/app/src/main/assets/www
                          cp -r www/* android-wrapper/app/src/main/assets/www/
                          cat > android-wrapper/settings.gradle.kts <<'EOF'
                          pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
                          dependencyResolutionManagement { repositories { google(); mavenCentral() } }
                          rootProject.name = "WebAppWrapper"
                          include(":app")
                          EOF
                          cat > android-wrapper/build.gradle.kts <<'EOF'
                          plugins {
                              id("com.android.application") version "8.7.3" apply false
                              id("org.jetbrains.kotlin.android") version "2.0.21" apply false
                          }
                          EOF
                          cat > android-wrapper/app/build.gradle.kts <<'EOF'
                          plugins {
                              id("com.android.application")
                              id("org.jetbrains.kotlin.android")
                          }
                          android {
                              namespace = "com.supermixed.webapp"
                              compileSdk = 35
                              defaultConfig {
                                  applicationId = "com.supermixed.webapp"
                                  minSdk = 24
                                  targetSdk = 35
                                  versionCode = 1
                                  versionName = "1.0"
                              }
                          }
                          dependencies {
                              implementation("androidx.core:core-ktx:1.15.0")
                          }
                          EOF
                          cat > android-wrapper/app/src/main/AndroidManifest.xml <<'EOF'
                          <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                              <uses-permission android:name="android.permission.INTERNET" />
                              <application android:label="$safeTitle" android:theme="@android:style/Theme.DeviceDefault.NoActionBar">
                                  <activity android:name=".MainActivity" android:exported="true">
                                      <intent-filter>
                                          <action android:name="android.intent.action.MAIN" />
                                          <category android:name="android.intent.category.LAUNCHER" />
                                      </intent-filter>
                                  </activity>
                              </application>
                          </manifest>
                          EOF
                          cat > android-wrapper/app/src/main/java/com/supermixed/webapp/MainActivity.kt <<'EOF'
                          package com.supermixed.webapp
                          import android.annotation.SuppressLint
                          import android.app.Activity
                          import android.os.Bundle
                          import android.webkit.WebChromeClient
                          import android.webkit.WebView
                          import android.webkit.WebViewClient

                          class MainActivity : Activity() {
                              private var webView: WebView? = null
                              @SuppressLint("SetJavaScriptEnabled")
                              override fun onCreate(savedInstanceState: Bundle?) {
                                  super.onCreate(savedInstanceState)
                                  val wv = WebView(this)
                                  wv.settings.javaScriptEnabled = true
                                  wv.settings.domStorageEnabled = true
                                  wv.webChromeClient = WebChromeClient()
                                  wv.webViewClient = WebViewClient()
                                  wv.loadUrl("file:///android_asset/www/index.html")
                                  webView = wv
                                  setContentView(wv)
                              }
                              @Deprecated("Deprecated in Java")
                              override fun onBackPressed() {
                                  val wv = webView
                                  if (wv != null && wv.canGoBack()) wv.goBack() else super.onBackPressed()
                              }
                              override fun onDestroy() {
                                  webView?.apply {
                                      stopLoading()
                                      loadUrl("about:blank")
                                      destroy()
                                  }
                                  webView = null
                                  super.onDestroy()
                              }
                          }
                          EOF

                      - name: Build Debug APK
                        working-directory: android-wrapper
                        run: |
                          set -euo pipefail
                          gradle assembleDebug

                      - name: Upload Debug APK
                        uses: actions/upload-artifact@v7
                        with:
                          name: app-debug-apk
                          path: android-wrapper/app/build/outputs/apk/debug/*.apk
                          retention-days: 1

                      - name: Write Build Summary
                        run: |
                          set -euo pipefail
                          APK_PATH="android-wrapper/app/build/outputs/apk/debug/app-debug.apk"
                          {
                            echo "## $safeTitle — Debug APK Build Complete"
                            echo ""
                            echo "- Artifact: \`app-debug-apk\` (retention: 1 day)"
                            echo "- Gradle: \`8.11.1\` (cache disabled)"
                            if [ -f "${'$'}APK_PATH" ]; then
                              echo "- Size: \`$(du -h "${'$'}APK_PATH" | cut -f1)\`"
                            fi
                          } >> "${'$'}GITHUB_STEP_SUMMARY"
            """.trimIndent()
        }
    }
}
