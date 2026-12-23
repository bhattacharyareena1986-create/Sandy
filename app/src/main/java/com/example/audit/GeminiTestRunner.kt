package com.example.audit

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.content.FileProvider
import com.example.data.models.GeneratedArtifactFile
import com.example.database.GeminiTestReportDao
import com.example.database.GeminiTestReportEntity
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.orchestration.FreeTierGuard
import com.example.orchestration.GuardDecision
import com.example.orchestration.ModelRegistry
import com.example.providers.ProviderManager
import com.example.security.SecureCredentialStore
import com.example.workspace.GeneratedCodeValidator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

enum class GeminiQaStage(val label: String) {
    IDLE("Ready"),
    STAGE_1_STATIC_AUDIT("1/4 Static Code Audit"),
    STAGE_2_WEBVIEW_STRESS("2/4 Live WebView Console & FPS Stress Test"),
    STAGE_3_VIDEO_CAPTURE("3/4 Gameplay Canvas Video Recording"),
    STAGE_4_BUNDLE_PERSIST("4/4 Generating Report, ZIP & Saving to DB"),
    COMPLETED("Completed"),
    FAILED("Failed")
}

data class StaticAuditResult(
    val passed: Boolean,
    val issues: List<String>,
    val warnings: List<String>,
    val hasCanvas: Boolean,
    val hasViewportMeta: Boolean,
    val hasInteractiveHooks: Boolean,
    val fileCount: Int,
    val freeTierGuardVerified: Boolean = true,
    val activeFreeModelCount: Int = 0,
    val roomDbIntegrityVerified: Boolean = false
)

data class WebViewQaMetrics(
    val averageFps: Double = 0.0,
    val minFps: Double = 0.0,
    val maxFps: Double = 0.0,
    val framesSampled: Int = 0,
    val dispatchedInputs: Int = 0,
    val hasCanvas: Boolean = false,
    val consoleErrors: List<String> = emptyList(),
    val videoBytes: ByteArray? = null,
    val videoStatusNote: String = "Video recording skipped."
)

data class GeminiQaRunState(
    val isRunning: Boolean = false,
    val stage: GeminiQaStage = GeminiQaStage.IDLE,
    val progressPercent: Int = 0,
    val statusMessage: String = "",
    val latestReport: GeminiTestReportEntity? = null,
    val errorMessage: String? = null,
    val actionFeedback: String? = null
)

class GeminiTestRunner(
    private val dao: GeminiTestReportDao? = null,
    private val credentialStore: SecureCredentialStore? = null,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build(),
    private val gistApiBaseUrl: String = "https://api.github.com/",
    private val modelRegistry: ModelRegistry? = null,
    private val providerManager: ProviderManager? = null
) {
    private val _runState = MutableStateFlow(GeminiQaRunState())
    val runState: StateFlow<GeminiQaRunState> = _runState.asStateFlow()

    fun observeSavedReports(conversationId: String? = null): Flow<List<GeminiTestReportEntity>> {
        val targetDao = dao ?: return flowOf(emptyList())
        return if (conversationId.isNullOrBlank()) {
            targetDao.observeAllReports()
        } else {
            targetDao.observeReportsForConversation(conversationId)
        }
    }

    fun observeAllReports(): Flow<List<GeminiTestReportEntity>> =
        dao?.observeAllReports() ?: flowOf(emptyList())

    fun clearActionFeedback() {
        _runState.update { it.copy(actionFeedback = null, errorMessage = null) }
    }

    fun selectReport(report: GeminiTestReportEntity?) {
        _runState.update { it.copy(latestReport = report, errorMessage = null, actionFeedback = null) }
    }

    suspend fun deleteReport(report: GeminiTestReportEntity) {
        withContext(Dispatchers.IO) {
            report.zipBundlePath?.let { path -> runCatching { File(path).delete() } }
            report.videoPath?.let { path -> runCatching { File(path).delete() } }
            dao?.deleteReportById(report.id)
        }
        _runState.update { current ->
            val nextLatest = if (current.latestReport?.id == report.id) null else current.latestReport
            current.copy(latestReport = nextLatest, actionFeedback = "Deleted QA report.")
        }
    }

    fun runStaticAudit(
        files: List<GeneratedArtifactFile>,
        previewHtml: String?
    ): StaticAuditResult {
        val baseValidation = GeneratedCodeValidator.validate(files, previewHtml)
        val issues = baseValidation.errors.toMutableList()
        val warnings = baseValidation.warnings.toMutableList()

        val combinedHtml = buildString {
            if (!previewHtml.isNullOrBlank()) appendLine(previewHtml)
            files.filter {
                it.path.endsWith(".html", ignoreCase = true) ||
                    it.path.endsWith(".htm", ignoreCase = true)
            }.forEach { appendLine(it.content) }
        }
        val combinedJs = buildString {
            files.filter {
                it.path.endsWith(".js", ignoreCase = true) ||
                    it.path.endsWith(".ts", ignoreCase = true)
            }.forEach { appendLine(it.content) }
            val scriptRegex = Regex("<script[^>]*>([\\s\\S]*?)</script>", RegexOption.IGNORE_CASE)
            scriptRegex.findAll(combinedHtml).forEach { match ->
                appendLine(match.groupValues[1])
            }
        }

        val lowerHtml = combinedHtml.lowercase()
        val hasCanvas = "<canvas" in lowerHtml
        val hasViewportMeta = "name=\"viewport\"" in lowerHtml || "name='viewport'" in lowerHtml
        val hasInteractiveHooks = listOf(
            "addeventlistener", "pointerdown", "touchstart", "onclick", "onkeydown", "requestanimationframe"
        ).any { it in combinedJs.lowercase() || it in lowerHtml }

        if (combinedHtml.isBlank() && files.isEmpty()) {
            issues.add("Workspace has no HTML preview or generated source files to audit.")
        }
        if (combinedHtml.isNotBlank() && !hasViewportMeta) {
            warnings.add("Missing <meta name=\"viewport\"> tag; mobile scaling may clip.")
        }
        if (combinedHtml.isNotBlank() && !hasInteractiveHooks) {
            warnings.add("No interactive DOM/Canvas input or animation loop detected.")
        }
        if ("eval(" in combinedJs) {
            warnings.add("Detected dynamic eval() usage inside script.")
        }

        val freeTierGuardVerified = FreeTierGuard.MAX_ALLOWED_API_COST == 0.0 &&
            !FreeTierGuard.isVerifiedZeroCostPricing(HostingProvider.OPENAI_DIRECT, "paid-probe", 1.0, 2.0)
        if (!freeTierGuardVerified) {
            issues.add("FreeTierGuard $0.00 invariant check failed.")
        }
        val configuredSet = providerManager?.getConfiguredProviders()
        val directGeminiFallback = providerManager?.isDirectGeminiFallbackAvailable() == true
        val activeFreeModelCount = modelRegistry?.getAllModels()?.count { m ->
            val configured = if (configuredSet != null) {
                m.hostingProvider in configuredSet
            } else {
                m.availabilityStatus == ModelAvailabilityStatus.FREE_API_AVAILABLE
            }
            val allowGeminiFallback = m.hostingProvider == HostingProvider.GEMINI_PLATFORM_DIRECT &&
                directGeminiFallback &&
                m.inputPricePer1M == 0.0 &&
                m.outputPricePer1M == 0.0
            FreeTierGuard.validate(
                model = m,
                isProviderConfigured = configured,
                allowDirectGeminiFallback = allowGeminiFallback
            ) is GuardDecision.Allowed
        } ?: 0

        val distinctIssues = issues.distinct()
        val distinctWarnings = warnings.distinct()
        return StaticAuditResult(
            passed = distinctIssues.isEmpty(),
            issues = distinctIssues,
            warnings = distinctWarnings,
            hasCanvas = hasCanvas,
            hasViewportMeta = hasViewportMeta,
            hasInteractiveHooks = hasInteractiveHooks,
            fileCount = files.size,
            freeTierGuardVerified = freeTierGuardVerified,
            activeFreeModelCount = activeFreeModelCount,
            roomDbIntegrityVerified = false
        )
    }

    suspend fun runQaPipeline(
        context: Context,
        conversationId: String,
        projectTitle: String,
        files: List<GeneratedArtifactFile>,
        previewHtml: String?,
        webViewHarness: (suspend (html: String, onPhase: (GeminiQaStage, Int, String) -> Unit) -> WebViewQaMetrics)? = null
    ): GeminiTestReportEntity {
        val reportId = "qa_${UUID.randomUUID().toString().take(12)}"
        _runState.value = GeminiQaRunState(
            isRunning = true,
            stage = GeminiQaStage.STAGE_1_STATIC_AUDIT,
            progressPercent = 12,
            statusMessage = "Scanning HTML, CSS, JavaScript & project structure..."
        )

        val staticResult = withContext(Dispatchers.Default) {
            runStaticAudit(files, previewHtml)
        }

        val htmlToRun = previewHtml?.takeIf { it.isNotBlank() }
            ?: files.firstOrNull { it.path.endsWith(".html", ignoreCase = true) }?.content

        val webMetrics = if (!htmlToRun.isNullOrBlank()) {
            _runState.update {
                it.copy(
                    stage = GeminiQaStage.STAGE_2_WEBVIEW_STRESS,
                    progressPercent = 35,
                    statusMessage = "Running live WebView console audit, synthetic input stress & FPS monitor..."
                )
            }
            if (webViewHarness != null) {
                webViewHarness(htmlToRun) { stage, pct, msg ->
                    _runState.update {
                        it.copy(stage = stage, progressPercent = pct, statusMessage = msg)
                    }
                }
            } else {
                executeWebViewStressAndCapture(
                    context = context,
                    html = htmlToRun,
                    onPhase = { stage, pct, msg ->
                        _runState.update {
                            it.copy(stage = stage, progressPercent = pct, statusMessage = msg)
                        }
                    }
                )
            }
        } else {
            WebViewQaMetrics(
                videoStatusNote = "No HTML preview available for WebView execution / canvas capture."
            )
        }

        _runState.update {
            it.copy(
                stage = GeminiQaStage.STAGE_4_BUNDLE_PERSIST,
                progressPercent = 85,
                statusMessage = "Packaging QA Report + source ZIP bundle and saving to Room DB..."
            )
        }

        val qaDir = File(context.filesDir, QA_SUBDIR).apply { mkdirs() }
        val videoFilePath = if (webMetrics.videoBytes != null && webMetrics.videoBytes.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                val outVideo = File(qaDir, "${reportId}_gameplay.webm")
                FileOutputStream(outVideo).use { it.write(webMetrics.videoBytes) }
                outVideo.absolutePath
            }
        } else {
            null
        }

        val overallPassed = staticResult.passed && webMetrics.consoleErrors.isEmpty()
        val createdAt = System.currentTimeMillis()
        val dbReadBeforeSaveOk = if (dao != null) {
            withContext(Dispatchers.IO) {
                runCatching { dao.observeAllReports().firstOrNull() != null }.getOrDefault(false)
            }
        } else {
            false
        }
        val preliminaryAudit = staticResult.copy(roomDbIntegrityVerified = dbReadBeforeSaveOk)
        val reportMarkdown = buildReportMarkdown(
            reportId = reportId,
            projectTitle = projectTitle,
            createdAtMs = createdAt,
            overallPassed = overallPassed,
            staticResult = preliminaryAudit,
            webMetrics = webMetrics,
            files = files,
            hasVideo = videoFilePath != null,
            previewHtml = previewHtml
        )

        val zipFile = File(qaDir, "${reportId}_bundle.zip")
        val savedZipPath = withContext(Dispatchers.IO) {
            buildSourceZipBundle(
                files = files,
                previewHtml = previewHtml,
                reportMarkdown = reportMarkdown,
                outputZipFile = zipFile
            ).absolutePath
        }

        val entity = GeminiTestReportEntity(
            id = reportId,
            conversationId = conversationId,
            projectTitle = projectTitle,
            createdAtEpochMs = createdAt,
            overallPassed = overallPassed,
            staticIssuesCount = staticResult.issues.size,
            runtimeErrorsCount = webMetrics.consoleErrors.size,
            averageFps = webMetrics.averageFps,
            minFps = webMetrics.minFps,
            maxFps = webMetrics.maxFps,
            reportMarkdown = buildReportMarkdown(
                reportId = reportId,
                projectTitle = projectTitle,
                createdAtMs = createdAt,
                overallPassed = overallPassed,
                staticResult = preliminaryAudit,
                webMetrics = webMetrics,
                files = files,
                hasVideo = videoFilePath != null,
                previewHtml = previewHtml
            ),
            zipBundlePath = savedZipPath,
            videoPath = videoFilePath,
            videoStatusNote = webMetrics.videoStatusNote,
            liveLinkUrl = null
        )
        val roomRoundTripOk = withContext(Dispatchers.IO) {
            if (dao == null) {
                false
            } else {
                runCatching {
                    dao.upsertReport(entity)
                    val verified = dao.observeReportsForConversation(conversationId).firstOrNull()
                        ?.any { it.id == reportId } == true
                    if (verified && !dbReadBeforeSaveOk) {
                        val finalMarkdown = buildReportMarkdown(
                            reportId = reportId,
                            projectTitle = projectTitle,
                            createdAtMs = createdAt,
                            overallPassed = overallPassed,
                            staticResult = staticResult.copy(roomDbIntegrityVerified = true),
                            webMetrics = webMetrics,
                            files = files,
                            hasVideo = videoFilePath != null,
                            previewHtml = previewHtml
                        )
                        dao.upsertReport(entity.copy(reportMarkdown = finalMarkdown))
                    }
                    verified
                }.getOrDefault(false)
            }
        }
        val finalEntity = if (roomRoundTripOk && preliminaryAudit.roomDbIntegrityVerified) {
            entity
        } else {
            entity.copy(
                reportMarkdown = buildReportMarkdown(
                    reportId = reportId,
                    projectTitle = projectTitle,
                    createdAtMs = createdAt,
                    overallPassed = overallPassed,
                    staticResult = staticResult.copy(roomDbIntegrityVerified = roomRoundTripOk),
                    webMetrics = webMetrics,
                    files = files,
                    hasVideo = videoFilePath != null,
                    previewHtml = previewHtml
                )
            )
        }

        _runState.value = GeminiQaRunState(
            isRunning = false,
            stage = GeminiQaStage.COMPLETED,
            progressPercent = 100,
            statusMessage = if (overallPassed) {
                "QA passed • ${"%.1f".format(webMetrics.averageFps)} avg FPS • Report & ZIP saved."
            } else {
                "QA completed with ${staticResult.issues.size + webMetrics.consoleErrors.size} issue(s) • Report & ZIP saved."
            },
            latestReport = finalEntity
        )
        return finalEntity
    }

    fun buildSourceZipBundle(
        files: List<GeneratedArtifactFile>,
        previewHtml: String?,
        reportMarkdown: String,
        outputZipFile: File
    ): File {
        outputZipFile.parentFile?.mkdirs()
        val seenEntries = mutableSetOf<String>()
        ZipOutputStream(FileOutputStream(outputZipFile)).use { zos ->
            files.forEach { file ->
                val safeName = file.path
                    .trimStart('/', '\\')
                    .replace("..", "_")
                    .ifBlank { "artifact.txt" }
                if (seenEntries.add(safeName)) {
                    zos.putNextEntry(ZipEntry(safeName))
                    zos.write(file.content.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
            }
            if (!previewHtml.isNullOrBlank() && "index.html" !in seenEntries && "preview.html" !in seenEntries) {
                val htmlEntryName = if ("index.html" in seenEntries) "preview.html" else "index.html"
                seenEntries.add(htmlEntryName)
                zos.putNextEntry(ZipEntry(htmlEntryName))
                zos.write(previewHtml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            if (seenEntries.add("FORENSIC_QA_REPORT.md")) {
                zos.putNextEntry(ZipEntry("FORENSIC_QA_REPORT.md"))
                zos.write(reportMarkdown.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return outputZipFile
    }

    suspend fun downloadReport(
        context: Context,
        report: GeminiTestReportEntity
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val qaDir = File(context.filesDir, QA_SUBDIR).apply { mkdirs() }
            val reportFile = File(qaDir, "${report.id}_report.md").apply {
                writeText(report.reportMarkdown, Charsets.UTF_8)
            }
            val fileName = "SuperMixed_${report.id}_report.md"
            val savedName = saveFileToDownloadsIfSupported(
                context = context,
                sourceFile = reportFile,
                displayName = fileName,
                mimeType = "text/markdown"
            ) ?: error("Failed to save report to Downloads folder.")

            val msg = "Saved report to Downloads/SuperMixedMultiModel/$savedName"
            _runState.update { it.copy(actionFeedback = msg, errorMessage = null) }
            msg
        }.onFailure { err ->
            _runState.update { it.copy(errorMessage = err.localizedMessage ?: "Failed to download report.") }
        }
    }

    suspend fun downloadProjectZip(
        context: Context,
        report: GeminiTestReportEntity
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val qaDir = File(context.filesDir, QA_SUBDIR).apply { mkdirs() }
            val zipFile = report.zipBundlePath?.let(::File)?.takeIf { it.exists() }
                ?: buildSourceZipBundle(
                    files = emptyList(),
                    previewHtml = null,
                    reportMarkdown = report.reportMarkdown,
                    outputZipFile = File(qaDir, "${report.id}_bundle.zip")
                )
            val fileName = "SuperMixed_${report.id}_bundle.zip"
            val savedName = saveFileToDownloadsIfSupported(
                context = context,
                sourceFile = zipFile,
                displayName = fileName,
                mimeType = "application/zip"
            ) ?: error("Failed to save project ZIP to Downloads folder.")

            val msg = "Saved ZIP to Downloads/SuperMixedMultiModel/$savedName"
            _runState.update { it.copy(actionFeedback = msg, errorMessage = null) }
            msg
        }.onFailure { err ->
            _runState.update { it.copy(errorMessage = err.localizedMessage ?: "Failed to download project ZIP.") }
        }
    }

    suspend fun shareReportFiles(
        context: Context,
        report: GeminiTestReportEntity
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val qaDir = File(context.filesDir, QA_SUBDIR).apply { mkdirs() }
            val reportFile = File(qaDir, "${report.id}_report.md").apply {
                writeText(report.reportMarkdown, Charsets.UTF_8)
            }
            val zipFile = report.zipBundlePath?.let(::File)?.takeIf { it.exists() }
                ?: buildSourceZipBundle(
                    files = emptyList(),
                    previewHtml = null,
                    reportMarkdown = report.reportMarkdown,
                    outputZipFile = File(qaDir, "${report.id}_bundle.zip")
                )

            val authority = "${context.packageName}.fileprovider"
            val uris = arrayListOf<Uri>(
                FileProvider.getUriForFile(context, authority, zipFile),
                FileProvider.getUriForFile(context, authority, reportFile)
            )
            val shareIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                putExtra(Intent.EXTRA_SUBJECT, "Gemini QA Report & Bundle (${report.projectTitle})")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(shareIntent, "Share QA Report & Source ZIP").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            dispatchToMainLooper { context.startActivity(chooser) }

            val msg = "Opened Android Share Sheet for QA Report + ZIP."
            _runState.update { it.copy(actionFeedback = msg, errorMessage = null) }
            msg
        }.onFailure { err ->
            _runState.update { it.copy(errorMessage = err.localizedMessage ?: "Failed to open Share Sheet.") }
        }
    }

    suspend fun exportReportAndZip(
        context: Context,
        report: GeminiTestReportEntity
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val qaDir = File(context.filesDir, QA_SUBDIR).apply { mkdirs() }
            val reportFile = File(qaDir, "${report.id}_report.md").apply {
                writeText(report.reportMarkdown, Charsets.UTF_8)
            }
            val zipFile = report.zipBundlePath?.let(::File)?.takeIf { it.exists() }
                ?: buildSourceZipBundle(
                    files = emptyList(),
                    previewHtml = null,
                    reportMarkdown = report.reportMarkdown,
                    outputZipFile = File(qaDir, "${report.id}_bundle.zip")
                )

            val savedNames = mutableListOf<String>()
            saveFileToDownloadsIfSupported(
                context = context,
                sourceFile = zipFile,
                displayName = "SuperMixed_${report.id}_bundle.zip",
                mimeType = "application/zip"
            )?.let { savedNames.add(it) }
            saveFileToDownloadsIfSupported(
                context = context,
                sourceFile = reportFile,
                displayName = "SuperMixed_${report.id}_report.md",
                mimeType = "text/markdown"
            )?.let { savedNames.add(it) }

            val msg = if (savedNames.isNotEmpty()) {
                "Saved directly to Downloads/SuperMixedMultiModel (${savedNames.joinToString(", ")})."
            } else {
                "Saved QA Report + ZIP locally (${reportFile.name}, ${zipFile.name}). Use Share to send externally."
            }
            _runState.update { it.copy(actionFeedback = msg, errorMessage = null) }
            msg
        }.onFailure { err ->
            _runState.update { it.copy(errorMessage = err.localizedMessage ?: "Failed to export Report + ZIP.") }
        }
    }

    suspend fun exportGameplayVideo(
        context: Context,
        report: GeminiTestReportEntity
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val videoFile = report.videoPath?.let(::File)?.takeIf { it.exists() && it.length() > 0L }
                ?: error(report.videoStatusNote.ifBlank { "No recorded gameplay video available for this run." })

            val savedName = saveFileToDownloadsIfSupported(
                context = context,
                sourceFile = videoFile,
                displayName = "SuperMixed_${report.id}_gameplay.webm",
                mimeType = "video/webm"
            )

            val authority = "${context.packageName}.fileprovider"
            val uri = FileProvider.getUriForFile(context, authority, videoFile)
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "video/webm"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Gameplay Recording (${report.projectTitle})")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(shareIntent, "Save or Share Gameplay Video").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            dispatchToMainLooper { context.startActivity(chooser) }

            val msg = savedName?.let {
                "Saved gameplay video ($it) to Downloads & opened share sheet."
            } ?: "Opened Android Share Sheet for gameplay WebM video."
            _runState.update { it.copy(actionFeedback = msg, errorMessage = null) }
            msg
        }.onFailure { err ->
            _runState.update { it.copy(errorMessage = err.localizedMessage ?: "Unable to export gameplay video.") }
        }
    }

    suspend fun createOrCopyLiveLink(
        context: Context,
        report: GeminiTestReportEntity,
        previewHtml: String?,
        files: List<GeneratedArtifactFile>
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val htmlContent = previewHtml?.takeIf { it.isNotBlank() }
                ?: files.firstOrNull { it.path.endsWith(".html", ignoreCase = true) }?.content
            val pat = credentialStore?.getGitHubToken()?.trim()?.takeIf { it.isNotBlank() }

            val existingHttpUrl = report.liveLinkUrl
                ?.trim()
                ?.takeIf { it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true) }

            val (linkValue, modeNote) = if (pat != null) {
                val gistUrl = createPublicGitHubGist(
                    token = pat,
                    title = report.projectTitle,
                    htmlContent = htmlContent,
                    reportMarkdown = report.reportMarkdown,
                    files = files
                )
                gistUrl to "Published real public GitHub Gist & copied live URL to clipboard."
            } else if (existingHttpUrl != null) {
                existingHttpUrl to "Copied live URL to clipboard."
            } else {
                error("No live https:// URL available yet. Configure a GitHub token to publish a hosted Gist URL (raw report text is never copied as a link).")
            }

            runCatching {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("Super Mixed Live QA Link", linkValue))
            }.onFailure {
                dispatchToMainLooper {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("Super Mixed Live QA Link", linkValue))
                }
            }

            val storedUrl = linkValue.take(2048)
            if (storedUrl != report.liveLinkUrl) {
                val updated = report.copy(liveLinkUrl = storedUrl)
                dao?.upsertReport(updated)
                _runState.update { it.copy(latestReport = updated) }
            }
            _runState.update { it.copy(actionFeedback = modeNote, errorMessage = null) }
            modeNote
        }.onFailure { err ->
            _runState.update { it.copy(errorMessage = err.localizedMessage ?: "Failed to copy live link.") }
        }
    }

    internal fun createPublicGitHubGist(
        token: String,
        title: String,
        htmlContent: String?,
        reportMarkdown: String,
        files: List<GeneratedArtifactFile>
    ): String {
        val filesObj = JSONObject()
        if (!htmlContent.isNullOrBlank()) {
            filesObj.put("index.html", JSONObject().put("content", htmlContent))
        }
        files.take(6).forEach { file ->
            val safeFileName = file.path.substringAfterLast('/').ifBlank { "code.txt" }
            if (!filesObj.has(safeFileName) && file.content.isNotBlank()) {
                filesObj.put(safeFileName, JSONObject().put("content", file.content))
            }
        }
        filesObj.put("QA_REPORT.md", JSONObject().put("content", reportMarkdown))

        val payload = JSONObject()
            .put("description", "SUPER MIXED MULTI MODEL QA Snapshot: $title")
            .put("public", true)
            .put("files", filesObj)

        val endpoint = gistApiBaseUrl.trimEnd('/') + "/gists"
        val req = Request.Builder()
            .url(endpoint)
            .header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        client.newCall(req).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("GitHub Gist API returned HTTP ${resp.code}: ${bodyStr.take(240)}")
            }
            val htmlUrl = JSONObject(bodyStr).optString("html_url")
            if (htmlUrl.isBlank()) {
                error("GitHub Gist API succeeded but returned empty html_url.")
            }
            return htmlUrl
        }
    }

    private fun saveFileToDownloadsIfSupported(
        context: Context,
        sourceFile: File,
        displayName: String,
        mimeType: String
    ): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/SuperMixedMultiModel")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            return runCatching {
                resolver.openOutputStream(itemUri)?.use { out ->
                    FileInputStream(sourceFile).use { input ->
                        input.copyTo(out)
                    }
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(itemUri, values, null, null)
                displayName
            }.getOrNull()
        } else {
            return runCatching {
                @Suppress("DEPRECATION")
                val downloadsDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "SuperMixedMultiModel")
                downloadsDir.mkdirs()
                val destFile = File(downloadsDir, displayName)
                sourceFile.copyTo(destFile, overwrite = true)
                displayName
            }.getOrNull()
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun executeWebViewStressAndCapture(
        context: Context,
        html: String,
        onPhase: (GeminiQaStage, Int, String) -> Unit
    ): WebViewQaMetrics {
        val consoleErrors = CopyOnWriteArrayList<String>()
        val pageReady = CompletableDeferred<Unit>()
        val metricsReady = CompletableDeferred<WebViewQaMetrics>()
        val videoReady = CompletableDeferred<Pair<ByteArray?, String>>()

        var avgFps = 0.0
        var minFps = 0.0
        var maxFps = 0.0
        var framesSampled = 0
        var dispatchedInputs = 0
        var hasCanvas = false

        val bridge = object {
            @JavascriptInterface
            fun onConsoleError(message: String?) {
                if (!message.isNullOrBlank()) {
                    consoleErrors.add(message.take(300))
                }
            }

            @JavascriptInterface
            fun onStressMetrics(
                avg: Double,
                min: Double,
                max: Double,
                frames: Int,
                inputs: Int,
                canvasPresent: Boolean
            ) {
                avgFps = avg
                minFps = min
                maxFps = max
                framesSampled = frames
                dispatchedInputs = inputs
                hasCanvas = canvasPresent
                if (!metricsReady.isCompleted) {
                    metricsReady.complete(
                        WebViewQaMetrics(
                            averageFps = avg,
                            minFps = min,
                            maxFps = max,
                            framesSampled = frames,
                            dispatchedInputs = inputs,
                            hasCanvas = canvasPresent
                        )
                    )
                }
            }

            @JavascriptInterface
            fun onVideoResult(base64Payload: String?, mimeType: String?, statusNote: String?) {
                val decoded = if (!base64Payload.isNullOrBlank()) {
                    runCatching { Base64.decode(base64Payload, Base64.DEFAULT) }.getOrNull()
                } else null
                val note = statusNote?.takeIf { it.isNotBlank() }
                    ?: if (decoded != null) "Captured ${decoded.size / 1024} KB gameplay video ($mimeType)." else "Video capture unavailable."
                if (!videoReady.isCompleted) {
                    videoReady.complete(decoded to note)
                }
            }
        }

        val webViewHolder = arrayOfNulls<WebView>(1)
        try {
            withContext(Dispatchers.Main) {
                val wv = WebView(context).apply {
                    layout(0, 0, 720, 720)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.cacheMode = WebSettings.LOAD_NO_CACHE
                    addJavascriptInterface(bridge, "AndroidGeminiQaBridge")
                    webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(cm: ConsoleMessage?): Boolean {
                            if (cm?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                                consoleErrors.add("${cm.message()} (line ${cm.lineNumber()})")
                            }
                            return super.onConsoleMessage(cm)
                        }
                    }
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) {
                            if (!pageReady.isCompleted) pageReady.complete(Unit)
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: WebResourceError?
                        ) {
                            error?.description?.toString()?.let { consoleErrors.add(it) }
                        }

                        override fun onRenderProcessGone(
                            view: WebView?,
                            detail: android.webkit.RenderProcessGoneDetail?
                        ): Boolean {
                            consoleErrors.add("QA WebView renderer exited; handled safely.")
                            if (!pageReady.isCompleted) pageReady.complete(Unit)
                            return true
                        }
                    }
                }
                webViewHolder[0] = wv
                val wrapped = injectErrorHookIntoHtml(html)
                wv.loadDataWithBaseURL(null, wrapped, "text/html", "UTF-8", null)
            }

            withTimeoutOrNull(4_500L) { pageReady.await() }

            withContext(Dispatchers.Main) {
                webViewHolder[0]?.evaluateJavascript(buildStressAndFpsScript(), null)
            }
            withTimeoutOrNull(4_000L) { metricsReady.await() }

            onPhase(
                GeminiQaStage.STAGE_3_VIDEO_CAPTURE,
                62,
                if (hasCanvas) "Recording live <canvas> gameplay stream (WebM)..." else "Checking <canvas> video capture availability..."
            )
            withContext(Dispatchers.Main) {
                webViewHolder[0]?.evaluateJavascript(buildCanvasVideoCaptureScript(), null)
            }
            val (videoBytes, videoNote) = withTimeoutOrNull(5_500L) { videoReady.await() }
                ?: (null to if (hasCanvas) "WebView headless canvas video timed out." else "No <canvas> element found for gameplay recording.")

            return WebViewQaMetrics(
                averageFps = avgFps,
                minFps = minFps,
                maxFps = maxFps,
                framesSampled = framesSampled,
                dispatchedInputs = dispatchedInputs,
                hasCanvas = hasCanvas,
                consoleErrors = consoleErrors.distinct(),
                videoBytes = videoBytes,
                videoStatusNote = videoNote
            )
        } finally {
            withContext(Dispatchers.Main) {
                webViewHolder[0]?.apply {
                    stopLoading()
                    destroy()
                }
            }
        }
    }

    private fun injectErrorHookIntoHtml(html: String): String {
        val hook = """
            <script>
            (function(){
              if (window.__qaErrHooked) return;
              window.__qaErrHooked = true;
              var origErr = console.error;
              console.error = function() {
                try {
                  var msg = Array.prototype.slice.call(arguments).join(' ');
                  if (window.AndroidGeminiQaBridge) window.AndroidGeminiQaBridge.onConsoleError(String(msg));
                } catch(_) {}
                if (origErr) origErr.apply(console, arguments);
              };
              window.addEventListener('error', function(e) {
                if (window.AndroidGeminiQaBridge) {
                  window.AndroidGeminiQaBridge.onConsoleError((e.message || 'JS Error') + ' (line ' + (e.lineno || 0) + ')');
                }
              });
              window.addEventListener('unhandledrejection', function(e) {
                if (window.AndroidGeminiQaBridge) {
                  window.AndroidGeminiQaBridge.onConsoleError('Unhandled rejection: ' + (e.reason || 'unknown'));
                }
              });
            })();
            </script>
        """.trimIndent()
        return if ("<head>" in html.lowercase()) {
            html.replaceFirst("<head>", "<head>$hook", ignoreCase = true)
        } else {
            "$hook\n$html"
        }
    }

    private fun buildStressAndFpsScript(): String = """
        (function(){
          var canvas = document.querySelector('canvas');
          var target = canvas || document.body || document.documentElement;
          var hasCanvas = !!canvas;
          var timestamps = [];
          var inputs = 0;
          var keys = ['ArrowLeft', 'ArrowRight', 'Space', 'ArrowUp'];
          var start = performance.now();
          var inputTimer = setInterval(function() {
            try {
              var k = keys[inputs % keys.length];
              window.dispatchEvent(new KeyboardEvent('keydown', { key: k, code: k, bubbles: true }));
              window.dispatchEvent(new KeyboardEvent('keyup', { key: k, code: k, bubbles: true }));
              if (target) {
                var r = target.getBoundingClientRect ? target.getBoundingClientRect() : { left: 100, top: 100, width: 200, height: 200 };
                var cx = (r.left || 0) + ((r.width || 200) * 0.5);
                var cy = (r.top || 0) + ((r.height || 200) * 0.5);
                target.dispatchEvent(new MouseEvent('pointerdown', { clientX: cx, clientY: cy, bubbles: true }));
                target.dispatchEvent(new MouseEvent('click', { clientX: cx, clientY: cy, bubbles: true }));
                target.dispatchEvent(new MouseEvent('pointerup', { clientX: cx, clientY: cy, bubbles: true }));
              }
              inputs++;
            } catch(err) {
              if (window.AndroidGeminiQaBridge) window.AndroidGeminiQaBridge.onConsoleError(String(err));
            }
          }, 180);

          function tick(now) {
            timestamps.push(now);
            if (now - start < 1600) {
              requestAnimationFrame(tick);
            } else {
              clearInterval(inputTimer);
              var fpsSamples = [];
              for (var i = 1; i < timestamps.length; i++) {
                var dt = timestamps[i] - timestamps[i - 1];
                if (dt > 0.5) fpsSamples.push(1000.0 / dt);
              }
              var avg = 0, min = 0, max = 0;
              if (fpsSamples.length > 0) {
                var sum = 0;
                min = fpsSamples[0];
                max = fpsSamples[0];
                for (var j = 0; j < fpsSamples.length; j++) {
                  var f = Math.min(120, Math.max(0, fpsSamples[j]));
                  sum += f;
                  if (f < min) min = f;
                  if (f > max) max = f;
                }
                avg = sum / fpsSamples.length;
              }
              if (window.AndroidGeminiQaBridge) {
                window.AndroidGeminiQaBridge.onStressMetrics(avg, min, max, timestamps.length, inputs, hasCanvas);
              }
            }
          }
          requestAnimationFrame(tick);
        })();
    """.trimIndent()

    private fun buildCanvasVideoCaptureScript(): String = """
        (function(){
          var canvas = document.querySelector('canvas');
          if (!canvas) {
            if (window.AndroidGeminiQaBridge) window.AndroidGeminiQaBridge.onVideoResult(null, null, 'No <canvas> element found on preview page.');
            return;
          }
          if (typeof canvas.captureStream !== 'function' || typeof MediaRecorder === 'undefined') {
            if (window.AndroidGeminiQaBridge) window.AndroidGeminiQaBridge.onVideoResult(null, null, 'Canvas.captureStream or MediaRecorder is unsupported in this WebView.');
            return;
          }
          try {
            var mime = MediaRecorder.isTypeSupported('video/webm;codecs=vp8') ? 'video/webm;codecs=vp8'
                     : (MediaRecorder.isTypeSupported('video/webm') ? 'video/webm' : '');
            if (!mime) {
              window.AndroidGeminiQaBridge.onVideoResult(null, null, 'No supported video/webm MediaRecorder codec available in WebView.');
              return;
            }
            var stream = canvas.captureStream(30);
            var recorder = new MediaRecorder(stream, { mimeType: mime });
            var chunks = [];
            recorder.ondataavailable = function(ev) {
              if (ev.data && ev.data.size > 0) chunks.push(ev.data);
            };
            recorder.onstop = function() {
              try {
                var blob = new Blob(chunks, { type: mime });
                if (blob.size === 0) {
                  window.AndroidGeminiQaBridge.onVideoResult(null, null, 'Recorded WebM stream was empty (0 bytes).');
                  return;
                }
                var reader = new FileReader();
                reader.onloadend = function() {
                  var res = reader.result || '';
                  var idx = res.indexOf('base64,');
                  var b64 = idx >= 0 ? res.substring(idx + 7) : res;
                  window.AndroidGeminiQaBridge.onVideoResult(b64, mime, 'Captured ' + Math.round(blob.size / 1024) + ' KB real <canvas> WebM gameplay video.');
                };
                reader.readAsDataURL(blob);
              } catch (ex) {
                window.AndroidGeminiQaBridge.onVideoResult(null, null, 'Video encode error: ' + ex);
              }
            };
            recorder.start(250);
            setTimeout(function() {
              if (recorder.state !== 'inactive') recorder.stop();
            }, 2600);
          } catch (e) {
            window.AndroidGeminiQaBridge.onVideoResult(null, null, 'MediaRecorder failed: ' + e);
          }
        })();
    """.trimIndent()

    internal fun buildReportMarkdown(
        reportId: String,
        projectTitle: String,
        createdAtMs: Long,
        overallPassed: Boolean,
        staticResult: StaticAuditResult,
        webMetrics: WebViewQaMetrics,
        files: List<GeneratedArtifactFile>,
        hasVideo: Boolean,
        previewHtml: String? = null
    ): String {
        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).format(Date(createdAtMs))
        return buildString {
            appendLine("# GEMINI TEST — FORENSIC QA REPORT")
            appendLine("- **Report ID:** `$reportId`")
            appendLine("- **Project:** $projectTitle")
            appendLine("- **Timestamp:** $dateStr")
            appendLine("- **Overall Verdict:** ${if (overallPassed) "PASS" else "ISSUES DETECTED"}")
            appendLine()
            appendLine("## 1. Static Code Audit")
            appendLine("- **Status:** ${if (staticResult.passed) "PASSED" else "FAILED (${staticResult.issues.size} error(s))"}")
            appendLine("- **FreeTierGuard (\$0.00):** ${if (staticResult.freeTierGuardVerified) "PASSED" else "FAILED"}")
            appendLine("- **Room DB Read/Write Integrity:** ${if (staticResult.roomDbIntegrityVerified) "PASSED" else "UNVERIFIED (no DAO)"}")
            appendLine("- **Active Free Models Available:** ${staticResult.activeFreeModelCount}")
            appendLine("- **Files Audited:** ${staticResult.fileCount}")
            appendLine("- **HTML5 Canvas Detected:** ${staticResult.hasCanvas}")
            appendLine("- **Responsive Viewport Meta:** ${staticResult.hasViewportMeta}")
            appendLine("- **Interactive Event/Loop Hooks:** ${staticResult.hasInteractiveHooks}")
            if (staticResult.issues.isNotEmpty()) {
                appendLine("- **Errors:**")
                staticResult.issues.forEach { appendLine("  - $it") }
            }
            if (staticResult.warnings.isNotEmpty()) {
                appendLine("- **Warnings:**")
                staticResult.warnings.forEach { appendLine("  - $it") }
            }
            appendLine()
            appendLine("## 2. Live WebView Runtime, Input Stress & FPS")
            appendLine("- **Frames Sampled:** ${webMetrics.framesSampled}")
            appendLine("- **Average FPS:** ${"%.1f".format(webMetrics.averageFps)} (min ${"%.1f".format(webMetrics.minFps)} / max ${"%.1f".format(webMetrics.maxFps)})")
            appendLine("- **Synthetic Stress Inputs Dispatched:** ${webMetrics.dispatchedInputs}")
            appendLine("- **Runtime Console Errors (${webMetrics.consoleErrors.size}):**")
            if (webMetrics.consoleErrors.isEmpty()) {
                appendLine("  - None detected.")
            } else {
                webMetrics.consoleErrors.forEach { appendLine("  - $it") }
            }
            appendLine()
            appendLine("## 3. Canvas Gameplay Video Capture")
            appendLine("- **Video File Recorded:** ${if (hasVideo) "Yes (.webm)" else "No"}")
            appendLine("- **Status Note:** ${webMetrics.videoStatusNote}")
            appendLine()
            appendLine("## 4. Bundled Source Files")
            if (files.isEmpty()) {
                if (!previewHtml.isNullOrBlank()) {
                    appendLine("- Preview HTML snapshot bundled as `index.html` (${previewHtml.length} chars)")
                } else {
                    appendLine("- No HTML preview available to bundle")
                }
            } else {
                files.forEach { f ->
                    appendLine("- `${f.path}` (${f.content.length} chars)")
                }
            }
        }
    }

    private fun dispatchToMainLooper(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runCatching(action)
        } else {
            Handler(Looper.getMainLooper()).post {
                runCatching(action)
            }
        }
    }

    companion object {
        private const val QA_SUBDIR = "gemini_qa"
    }
}
