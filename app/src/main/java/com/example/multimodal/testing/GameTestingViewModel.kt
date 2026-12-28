package com.example.multimodal.testing

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.Settings
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.di.AppContainer
import com.example.fusion.FrontierEngineCatalog
import com.example.fusion.FrontierEngineId
import com.example.multimodal.testing.recorder.DeviceTelemetryCollector
import com.example.multimodal.testing.recorder.LiveTelemetryPillState
import com.example.multimodal.testing.recorder.QaAccessibilityService
import com.example.multimodal.testing.recorder.TestRecorderService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

data class GameTestingUiState(
    val selectedModel: QaModelChoice = QaModelChoice.SUPER_MIXED,
    val selectedModelId: String = FrontierEngineId.SUPER_MIXED,
    val selectedModelLabel: String = "SUPER MIXED MULTI MODEL",
    val selectedThinking: QaThinkingBudget = QaThinkingBudget.MEDIUM,
    val attachments: List<QaAttachment> = emptyList(),
    val isExtractingAttachments: Boolean = false,
    val userInstruction: String = "",
    val isRecording: Boolean = false,
    val livePill: LiveTelemetryPillState = LiveTelemetryPillState(),
    val recordingSession: QaRecordingSessionResult? = null,
    val extractedFrameCount: Int = 0,
    val isAuditing: Boolean = false,
    val auditStageMessage: String = "",
    val auditResult: QaAuditResult? = null,
    val seekRequestMs: Pair<Long, Int>? = null,
    val errorMessage: String? = null,
    val infoMessage: String? = null,
    val gitHubOwner: String = GitHubRepoConfig.DEFAULT_OWNER,
    val gitHubRepo: String = GitHubRepoConfig.DEFAULT_REPO,
    val gitHubBaseBranch: String = "main",
    val hasGitHubToken: Boolean = false,
    val autoFixState: AutoFixState = AutoFixState(),
    val isStartingAutoFix: Boolean = false,
    val isAccessibilityEnabled: Boolean = false,
    val canDrawOverlay: Boolean = false
)

class GameTestingViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val container: AppContainer by lazy { AppContainer.getInstance(appContext) }
    private val repository: QaAuditRepository by lazy { container.qaAuditRepository }

    private val _uiState = MutableStateFlow(GameTestingUiState())
    val uiState: StateFlow<GameTestingUiState> = _uiState.asStateFlow()

    private var seekNonce = 0
    private var autoAuditPendingOnStop = false
    private var lastHandledSessionPath: String? = null
    private var autoFixObserverJob: Job? = null

    init {
        val repoConfig = repository.loadGitHubRepoConfig()
        val savedAutoFix = repository.loadPersistedAutoFixState()
        _uiState.update {
            it.copy(
                gitHubOwner = repoConfig.owner,
                gitHubRepo = repoConfig.repo,
                gitHubBaseBranch = repoConfig.baseBranch,
                hasGitHubToken = repository.hasGitHubToken(),
                autoFixState = savedAutoFix
            )
        }
        refreshPermissionsSnapshot()

        viewModelScope.launch {
            TestRecorderService.isRecordingFlow.collect { active ->
                _uiState.update { it.copy(isRecording = active) }
            }
        }
        viewModelScope.launch {
            TestRecorderService.livePillFlow.collect { pill ->
                _uiState.update { it.copy(livePill = pill) }
            }
        }
        viewModelScope.launch {
            TestRecorderService.lastErrorFlow.collect { err ->
                if (!err.isNullOrBlank()) {
                    _uiState.update { it.copy(errorMessage = err) }
                }
            }
        }
        viewModelScope.launch {
            TestRecorderService.latestSessionResultFlow.collect { session ->
                if (session != null && session.mp4FilePath != lastHandledSessionPath) {
                    lastHandledSessionPath = session.mp4FilePath
                    _uiState.update {
                        it.copy(
                            recordingSession = session,
                            errorMessage = null,
                            infoMessage = "Saved QA recording (${session.durationMs / 1000}s) to Movies/SuperMixedAI/QA_Tests."
                        )
                    }
                    if (autoAuditPendingOnStop) {
                        autoAuditPendingOnStop = false
                        runAuditForSession(session)
                    }
                }
            }
        }

        if (savedAutoFix.phase == AutoFixPhase.RUNNING || savedAutoFix.phase == AutoFixPhase.WAITING_CI) {
            startAutoFixLiveSyncLoop()
        }
    }

    fun refreshPermissionsSnapshot() {
        _uiState.update {
            it.copy(
                isAccessibilityEnabled = QaAccessibilityService.isAccessibilityServiceEnabled(appContext),
                canDrawOverlay = Settings.canDrawOverlays(appContext),
                hasGitHubToken = repository.hasGitHubToken()
            )
        }
    }

    fun selectModel(model: QaModelChoice) {
        val mappedId = when (model) {
            QaModelChoice.CARBON_4 -> FrontierEngineId.CARBON_4
            QaModelChoice.NEON_4 -> FrontierEngineId.NEON_4
            QaModelChoice.SUPER_MIXED -> FrontierEngineId.SUPER_MIXED
        }
        _uiState.update {
            it.copy(
                selectedModel = model,
                selectedModelId = mappedId,
                selectedModelLabel = model.displayName
            )
        }
    }

    fun selectModelId(modelId: String) {
        val normalized = FrontierEngineCatalog.normalizeEngineId(modelId)
        val ownerModel = runCatching { container.ownerModelVaultStore.findModel(normalized) }.getOrNull()
        val frontierDesc = FrontierEngineCatalog.findEngine(normalized)
        val regModel = runCatching { container.modelRegistry.getModelById(modelId) }.getOrNull()
        val resolvedLabel = ownerModel?.displayName
            ?: frontierDesc?.displayName
            ?: regModel?.modelName
            ?: modelId
        val mappedChoice = when (normalized) {
            FrontierEngineId.CARBON_4 -> QaModelChoice.CARBON_4
            FrontierEngineId.NEON_4 -> QaModelChoice.NEON_4
            else -> QaModelChoice.SUPER_MIXED
        }
        _uiState.update {
            it.copy(
                selectedModel = mappedChoice,
                selectedModelId = modelId.ifBlank { FrontierEngineId.SUPER_MIXED },
                selectedModelLabel = resolvedLabel
            )
        }
    }

    private fun resolveWireModel(state: GameTestingUiState): Pair<String, String> {
        val normalized = FrontierEngineCatalog.normalizeEngineId(state.selectedModelId)
        val ownerModel = runCatching { container.ownerModelVaultStore.findModel(normalized) }.getOrNull()
        val frontierDesc = FrontierEngineCatalog.findEngine(normalized)
        val wireId = when {
            frontierDesc != null -> frontierDesc.displayName
            ownerModel != null -> ownerModel.displayName
            state.selectedModelId.isNotBlank() && state.selectedModelId != FrontierEngineId.SUPER_MIXED -> state.selectedModelId
            else -> state.selectedModel.wireId
        }
        val label = state.selectedModelLabel.ifBlank { wireId }
        return wireId to label
    }

    fun selectThinking(budget: QaThinkingBudget) {
        _uiState.update { it.copy(selectedThinking = budget) }
    }

    fun updateInstruction(text: String) {
        _uiState.update { it.copy(userInstruction = text) }
    }

    fun dismissBannerMessages() {
        _uiState.update { it.copy(errorMessage = null, infoMessage = null) }
    }

    fun attachDocuments(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isExtractingAttachments = true, errorMessage = null) }
            try {
                val added = mutableListOf<QaAttachment>()
                for (uri in uris) {
                    val existing = _uiState.value.attachments.any { it.uriString == uri.toString() }
                    if (existing) continue
                    val extracted = BoundedAttachmentExtractor.extractFromUri(appContext, uri)
                    if (extracted != null) {
                        added.add(extracted)
                    }
                }
                if (added.isNotEmpty()) {
                    _uiState.update {
                        it.copy(
                            attachments = (it.attachments + added).take(16),
                            infoMessage = "Attached ${added.size} file(s) using bounded streaming extraction."
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(errorMessage = "Attachment extraction failed: ${t.message ?: "unreadable file"}")
                }
            } finally {
                _uiState.update { it.copy(isExtractingAttachments = false) }
            }
        }
    }

    fun removeAttachment(id: String) {
        _uiState.update { state ->
            state.copy(attachments = state.attachments.filterNot { it.id == id })
        }
    }

    fun startLiveRecording(context: Context, resultCode: Int, data: Intent) {
        autoAuditPendingOnStop = true
        _uiState.update {
            it.copy(
                errorMessage = null,
                infoMessage = "Recording started — switch to your target game or app now."
            )
        }
        TestRecorderService.startRecording(context, resultCode, data)
    }

    fun stopLiveRecordingAndAudit(context: Context) {
        autoAuditPendingOnStop = true
        TestRecorderService.stopRecording(context)
    }

    fun runStaticAndMediaAudit() {
        val recorded = _uiState.value.recordingSession
        if (recorded != null) {
            runAuditForSession(recorded)
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isAuditing = true,
                    auditStageMessage = "Collecting frames & bounded snippets...",
                    errorMessage = null
                )
            }
            try {
                val frames = mutableListOf<QaKeyFrame>()
                val state = _uiState.value
                val attachedVideo = state.attachments.firstOrNull { it.category == "VIDEO" }
                if (attachedVideo != null) {
                    frames += QaKeyFrameExtractor.extractKeyFrames(
                        context = appContext,
                        videoPathOrUri = attachedVideo.uriString,
                        timelineEvents = emptyList(),
                        maxFrames = 14
                    )
                }
                val attachedImages = state.attachments.filter { it.category == "IMAGE" }.take(6)
                for (img in attachedImages) {
                    if (frames.size >= 16) break
                    decodeDownscaledImageBase64(Uri.parse(img.uriString))?.let { b64 ->
                        frames.add(
                            QaKeyFrame(
                                timestampMs = 0L,
                                reason = "attached_image:${img.fileName}",
                                mimeType = "image/jpeg",
                                dataBase64 = b64
                            )
                        )
                    }
                }

                if (frames.isEmpty() && state.attachments.isEmpty() && state.userInstruction.isBlank()) {
                    _uiState.update {
                        it.copy(
                            isAuditing = false,
                            errorMessage = "Attach a video, screenshot, ZIP/APK, log file, or enter a QA instruction first."
                        )
                    }
                    return@launch
                }

                val (wireModelId, displayModelLabel) = resolveWireModel(state)
                _uiState.update {
                    it.copy(
                        extractedFrameCount = frames.size,
                        auditStageMessage = "Running $displayModelLabel (${state.selectedThinking.label})..."
                    )
                }

                val result = repository.runQaAudit(
                    modelWireId = wireModelId,
                    thinking = state.selectedThinking,
                    userPrompt = state.userInstruction,
                    frames = frames,
                    timelineJson = "",
                    telemetryJson = "",
                    attachments = state.attachments,
                    fallbackDisplayName = displayModelLabel
                ).getOrThrow()

                _uiState.update {
                    it.copy(
                        isAuditing = false,
                        auditStageMessage = "",
                        auditResult = result,
                        infoMessage = "Forensic audit complete (${result.overallStatus}, ${result.verifiedBugs.size} finding(s))."
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isAuditing = false,
                        auditStageMessage = "",
                        errorMessage = t.message ?: "Static QA audit failed."
                    )
                }
            }
        }
    }

    private fun runAuditForSession(session: QaRecordingSessionResult) {
        viewModelScope.launch {
            val state = _uiState.value
            _uiState.update {
                it.copy(
                    isAuditing = true,
                    auditStageMessage = "Extracting key frames around errors & touches...",
                    errorMessage = null
                )
            }
            try {
                val frames = QaKeyFrameExtractor.extractKeyFrames(
                    context = appContext,
                    videoPathOrUri = session.mp4FilePath,
                    timelineEvents = session.timelineEvents,
                    maxFrames = 14
                )
                val (wireModelId, displayModelLabel) = resolveWireModel(state)
                _uiState.update {
                    it.copy(
                        extractedFrameCount = frames.size,
                        auditStageMessage = "Auditing ${frames.size} frame(s) + telemetry via $displayModelLabel..."
                    )
                }

                val result = repository.runQaAudit(
                    modelWireId = wireModelId,
                    thinking = state.selectedThinking,
                    userPrompt = state.userInstruction.ifBlank {
                        "Inspect recorded device session, touch interactions, frame stalls, and HTTP/crash markers."
                    },
                    frames = frames,
                    timelineJson = session.timelineJson,
                    telemetryJson = session.telemetryJson,
                    attachments = state.attachments,
                    fallbackDisplayName = displayModelLabel
                ).getOrThrow()

                _uiState.update {
                    it.copy(
                        isAuditing = false,
                        auditStageMessage = "",
                        auditResult = result,
                        infoMessage = "Live session audit complete (${result.overallStatus}, ${result.verifiedBugs.size} finding(s))."
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isAuditing = false,
                        auditStageMessage = "",
                        errorMessage = t.message ?: "Recorded session audit failed."
                    )
                }
            }
        }
    }

    fun seekToBug(bug: QaAuditBug) {
        seekNonce += 1
        _uiState.update {
            it.copy(seekRequestMs = bug.timestampMs.coerceAtLeast(0L) to seekNonce)
        }
    }

    fun updateGitHubConfig(owner: String, repo: String, baseBranch: String) {
        repository.saveGitHubRepoConfig(owner, repo, baseBranch)
        _uiState.update {
            it.copy(
                gitHubOwner = owner,
                gitHubRepo = repo,
                gitHubBaseBranch = baseBranch
            )
        }
    }

    fun saveGitHubSettings(owner: String, repo: String, baseBranch: String, newPat: String) {
        val cleanOwner = owner.trim().ifEmpty { GitHubRepoConfig.DEFAULT_OWNER }
        val cleanRepo = repo.trim().ifEmpty { GitHubRepoConfig.DEFAULT_REPO }
        val cleanBranch = baseBranch.trim().ifEmpty { "main" }
        repository.saveGitHubRepoConfig(cleanOwner, cleanRepo, cleanBranch)
        if (newPat.isNotBlank()) {
            repository.saveGitHubToken(newPat.trim())
        }
        _uiState.update {
            it.copy(
                gitHubOwner = cleanOwner,
                gitHubRepo = cleanRepo,
                gitHubBaseBranch = cleanBranch,
                hasGitHubToken = repository.hasGitHubToken(),
                infoMessage = "Saved GitHub Auto-Fix settings securely in Hardware Keystore."
            )
        }
    }

    fun clearGitHubPat() {
        repository.clearGitHubToken()
        _uiState.update {
            it.copy(
                hasGitHubToken = false,
                infoMessage = "Cleared saved GitHub PAT from device Keystore."
            )
        }
    }

    fun startBoundedAutoFix(context: Context) {
        val state = _uiState.value
        val audit = state.auditResult ?: run {
            _uiState.update { it.copy(errorMessage = "Run a QA audit before launching GitHub Auto-Fix.") }
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(isStartingAutoFix = true, errorMessage = null)
            }
            try {
                repository.saveGitHubRepoConfig(state.gitHubOwner, state.gitHubRepo, state.gitHubBaseBranch)
                val (wireModelId, _) = resolveWireModel(state)
                val started = repository.startAutoFix(
                    owner = state.gitHubOwner,
                    repo = state.gitHubRepo,
                    baseBranch = state.gitHubBaseBranch,
                    modelWireId = wireModelId,
                    auditResult = audit
                ).getOrThrow()

                _uiState.update {
                    it.copy(
                        isStartingAutoFix = false,
                        autoFixState = started,
                        infoMessage = started.statusMessage
                    )
                }
                AutoFixMonitorWorker.enqueue(context)
                startAutoFixLiveSyncLoop()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isStartingAutoFix = false,
                        errorMessage = t.message ?: "Failed to launch GitHub Auto-Fix."
                    )
                }
            }
        }
    }

    fun stopAutoFix(context: Context) {
        autoFixObserverJob?.cancel()
        AutoFixMonitorWorker.cancel(context)
        val stopped = AutoFixStateMachine.stopByUser(_uiState.value.autoFixState)
        repository.savePersistedAutoFixState(stopped)
        _uiState.update {
            it.copy(
                autoFixState = stopped,
                infoMessage = stopped.statusMessage
            )
        }
    }

    fun resetLabSession(context: Context) {
        autoFixObserverJob?.cancel()
        if (_uiState.value.isRecording) {
            TestRecorderService.stopRecording(context)
        }
        TestRecorderService.clearLatestSession()
        lastHandledSessionPath = null
        val repoCfg = repository.loadGitHubRepoConfig()
        val idleAutoFix = AutoFixState(
            owner = repoCfg.owner,
            repo = repoCfg.repo,
            baseBranch = repoCfg.baseBranch
        )
        repository.savePersistedAutoFixState(idleAutoFix)
        _uiState.value = GameTestingUiState(
            gitHubOwner = repoCfg.owner,
            gitHubRepo = repoCfg.repo,
            gitHubBaseBranch = repoCfg.baseBranch,
            hasGitHubToken = repository.hasGitHubToken(),
            isAccessibilityEnabled = QaAccessibilityService.isAccessibilityServiceEnabled(appContext),
            canDrawOverlay = Settings.canDrawOverlays(appContext)
        )
    }

    private fun startAutoFixLiveSyncLoop() {
        autoFixObserverJob?.cancel()
        autoFixObserverJob = viewModelScope.launch {
            while (isActive) {
                val persisted = repository.loadPersistedAutoFixState()
                _uiState.update { it.copy(autoFixState = persisted) }
                if (persisted.phase == AutoFixPhase.PASSED ||
                    persisted.phase == AutoFixPhase.STOPPED_MAX_CYCLES ||
                    persisted.phase == AutoFixPhase.STOPPED_BY_USER ||
                    persisted.phase == AutoFixPhase.FAILED ||
                    persisted.phase == AutoFixPhase.IDLE
                ) {
                    break
                }
                delay(4_000L)
            }
        }
    }

    private suspend fun decodeDownscaledImageBase64(uri: Uri): String? = withContext(Dispatchers.IO) {
        var rawBitmap: Bitmap? = null
        var scaled: Bitmap? = null
        try {
            val bytes = appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: return@withContext null
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            var sample = 1
            while (opts.outWidth / sample > 1280 || opts.outHeight / sample > 1280) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            rawBitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
                ?: return@withContext null
            val maxEdge = maxOf(rawBitmap.width, rawBitmap.height).coerceAtLeast(1)
            val target = if (maxEdge > 720) {
                val ratio = 720f / maxEdge.toFloat()
                Bitmap.createScaledBitmap(
                    rawBitmap,
                    (rawBitmap.width * ratio).toInt().coerceAtLeast(64),
                    (rawBitmap.height * ratio).toInt().coerceAtLeast(64),
                    true
                ).also { scaled = it }
            } else {
                rawBitmap
            }
            val baos = ByteArrayOutputStream(24 * 1024)
            target.compress(Bitmap.CompressFormat.JPEG, 78, baos)
            Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        } catch (_: Throwable) {
            null
        } finally {
            if (scaled != null && scaled !== rawBitmap) runCatching { scaled?.recycle() }
            if (rawBitmap != null && !rawBitmap.isRecycled) runCatching { rawBitmap.recycle() }
        }
    }
}
