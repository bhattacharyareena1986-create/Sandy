package com.example.ui.state

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.example.data.models.ThinkingLevelOption
import com.example.database.MediaJobDao
import com.example.database.MediaJobEntity
import com.example.database.VideoHistoryDao
import com.example.database.VideoHistoryEntity
import com.example.media.ChronosVideoWorker
import com.example.multimodal.video.CarbonCostEstimate
import com.example.multimodal.video.CarbonExecutionMode
import com.example.multimodal.video.CarbonJobStatus
import com.example.multimodal.video.CarbonProviderInfo
import com.example.multimodal.video.CarbonProvidersSnapshot
import com.example.multimodal.video.CarbonReferenceMedia
import com.example.multimodal.video.CarbonReferenceRole
import com.example.multimodal.video.CarbonReferenceType
import com.example.multimodal.video.CarbonVideoJob
import com.example.multimodal.video.CarbonVideoPlanResult
import com.example.multimodal.video.CarbonVideoQaReport
import com.example.multimodal.video.CarbonVideoRepository
import com.example.multimodal.video.ChronosApexVEngine
import com.example.multimodal.video.ChronosGenre
import com.example.multimodal.video.ChronosSuperMixedFusionDirector
import com.example.fusion.CarbonThinkingTier
import com.example.fusion.CarbonThinkingTrace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class CarbonVideoUiState(
    val providersSnapshot: CarbonProvidersSnapshot? = null,
    val isLoadingProviders: Boolean = false,
    val selectedProviderMode: String = PROVIDER_AUTO,
    val freeCinemaEngineEnabled: Boolean = false,
    val carbonThinkingTier: CarbonThinkingTier = CarbonThinkingTier.L3_CRITICAL_THINK,
    val latestThinkingTrace: CarbonThinkingTrace? = null,
    val isPlanning: Boolean = false,
    val activePlan: CarbonVideoPlanResult? = null,
    val pendingApprovalRequest: PendingPaidApprovalRequest? = null,
    val references: List<CarbonReferenceMedia> = emptyList(),
    val statusNotice: String? = null,
    val errorBanner: String? = null,
    val isPollingJobId: String? = null,
    val auditingJobId: String? = null,
    val cancellingJobId: String? = null
) {
    companion object {
        const val PROVIDER_AUTO = "auto"
        const val PROVIDER_FREE_STORYBOARD = "free_storyboard"
    }
}

data class PendingPaidApprovalRequest(
    val actionKind: ApprovalActionKind,
    val prompt: String,
    val plan: CarbonVideoPlanResult,
    val chosenProvider: String,
    val costEstimate: CarbonCostEstimate,
    val targetDurationSec: Int,
    val aspectRatio: String,
    val resolution: String,
    val includeAudio: Boolean,
    val references: List<CarbonReferenceMedia>,
    val sourceJobId: String? = null,
    val editInstruction: String? = null
)

enum class ApprovalActionKind {
    NEW_RENDER,
    PROMOTE_DRAFT,
    EDIT_CLIP
}

class CarbonVideoController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val repository: CarbonVideoRepository,
    private val mediaJobDao: MediaJobDao,
    private val videoHistoryDao: VideoHistoryDao?
) {
    private val prefs = context.getSharedPreferences("carbon_video_prefs", Context.MODE_PRIVATE)
    private val initialFreeCinemaEnabled = prefs.getBoolean("free_cinema_engine_enabled", false)
    private val _uiState = MutableStateFlow(
        CarbonVideoUiState(
            selectedProviderMode = if (initialFreeCinemaEnabled) CarbonVideoUiState.PROVIDER_FREE_STORYBOARD else CarbonVideoUiState.PROVIDER_AUTO,
            freeCinemaEngineEnabled = initialFreeCinemaEnabled,
            carbonThinkingTier = CarbonThinkingTier.fromWire(prefs.getString("carbon_thinking_tier", null))
        )
    )
    val uiState: StateFlow<CarbonVideoUiState> = _uiState.asStateFlow()
    val carbonJobs: StateFlow<List<CarbonVideoJob>> = repository.jobStore.jobsFlow

    private val activePolls = mutableMapOf<String, Job>()

    fun refreshProviders() {
        if (_uiState.value.isLoadingProviders) return
        scope.launch {
            _uiState.update { it.copy(isLoadingProviders = true) }
            val res = repository.fetchProviders()
            res.onSuccess { snap ->
                _uiState.update {
                    it.copy(
                        providersSnapshot = snap,
                        isLoadingProviders = false
                    )
                }
            }.onFailure {
                _uiState.update { it.copy(isLoadingProviders = false) }
            }
        }
    }

    fun selectProviderMode(mode: String) {
        val isFree = mode == CarbonVideoUiState.PROVIDER_FREE_STORYBOARD
        prefs.edit().putBoolean("free_cinema_engine_enabled", isFree).apply()
        _uiState.update {
            it.copy(
                selectedProviderMode = mode,
                freeCinemaEngineEnabled = isFree,
                errorBanner = null
            )
        }
    }

    fun setFreeCinemaEngineEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("free_cinema_engine_enabled", enabled).apply()
        _uiState.update {
            it.copy(
                freeCinemaEngineEnabled = enabled,
                selectedProviderMode = if (enabled) CarbonVideoUiState.PROVIDER_FREE_STORYBOARD else CarbonVideoUiState.PROVIDER_AUTO,
                errorBanner = null
            )
        }
    }

    fun selectCarbonThinkingTier(tier: CarbonThinkingTier) {
        prefs.edit().putString("carbon_thinking_tier", tier.wireId).apply()
        _uiState.update { it.copy(carbonThinkingTier = tier) }
    }

    fun cancelJob(jobId: String) {
        if (_uiState.value.cancellingJobId == jobId) return
        // Immediately lock cancellation in JobStore + stop polling + cancel WorkManager before async network call
        repository.jobStore.markCancelled(jobId)
        activePolls.remove(jobId)?.cancel()
        runCatching {
            androidx.work.WorkManager.getInstance(context).cancelUniqueWork("video_job_$jobId")
        }
        scope.launch {
            _uiState.update { it.copy(cancellingJobId = jobId, errorBanner = null) }
            mediaJobDao.markFailed(jobId, "Cancelled by user", "Cancelled by user.")
            val res = repository.cancelVideoJob(jobId)
            res.onSuccess { cancelled ->
                syncCarbonJobIntoRoom(cancelled)
                _uiState.update {
                    it.copy(
                        cancellingJobId = null,
                        isPollingJobId = if (it.isPollingJobId == jobId) null else it.isPollingJobId,
                        statusNotice = "Cancelled video job ${cancelled.jobId.take(12)}."
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        cancellingJobId = null,
                        errorBanner = err.localizedMessage ?: "Failed to cancel video job."
                    )
                }
            }
        }
    }

    fun dismissNotice() {
        _uiState.update { it.copy(statusNotice = null, errorBanner = null) }
    }

    fun dismissApprovalDialog() {
        _uiState.update { it.copy(pendingApprovalRequest = null) }
    }

    fun addReferenceUri(uri: Uri, type: CarbonReferenceType, defaultRole: CarbonReferenceRole = CarbonReferenceRole.GENERAL) {
        scope.launch(Dispatchers.IO) {
            val mime = context.contentResolver.getType(uri)
            val label = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull() ?: "${type.wireName}_${_uiState.value.references.size + 1}"

            var width: Int? = null
            var height: Int? = null
            var durationSec: Int? = null
            var hasRotation = false

            if (type == CarbonReferenceType.VIDEO || type == CarbonReferenceType.AUDIO) {
                runCatching {
                    val mmr = MediaMetadataRetriever()
                    try {
                        mmr.setDataSource(context, uri)
                        val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                        if (durMs != null && durMs > 0L) durationSec = (durMs / 1000L).toInt().coerceAtLeast(1)
                        width = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                        height = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                        val rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                        hasRotation = rot != 0
                    } finally {
                        mmr.release()
                    }
                }
            }

            // Capture local file copy for first-frame / Storyboard fallback when image
            var localPath = uri.toString()
            var base64Thumb: String? = null
            if (type == CarbonReferenceType.IMAGE) {
                val copied = com.example.media.MediaExportHelper.copyUriToPrivateFile(
                    context,
                    uri,
                    com.example.media.MediaExportHelper.imagesDir(context),
                    "carbon_ref"
                )
                if (copied != null) {
                    localPath = copied.absolutePath
                    runCatching {
                        val raw = copied.readBytes()
                        if (raw.size <= 320_000) {
                            base64Thumb = android.util.Base64.encodeToString(raw, android.util.Base64.NO_WRAP)
                        }
                    }
                }
            }

            val ref = CarbonReferenceMedia(
                localUri = localPath,
                type = type,
                role = defaultRole,
                mimeType = mime,
                label = label,
                dataBase64 = base64Thumb,
                durationSec = durationSec,
                width = width,
                height = height,
                hasRotationMetadata = hasRotation
            )
            withContext(Dispatchers.Main) {
                _uiState.update { state ->
                    state.copy(references = (state.references + ref).take(16))
                }
            }
        }
    }

    fun updateReferenceRole(refId: String, newRole: CarbonReferenceRole) {
        _uiState.update { state ->
            state.copy(
                references = state.references.map {
                    if (it.id == refId) it.copy(role = newRole) else it
                }
            )
        }
    }

    fun removeReference(refId: String) {
        _uiState.update { state ->
            state.copy(references = state.references.filterNot { it.id == refId })
        }
    }

    fun clearReferences() {
        _uiState.update { it.copy(references = emptyList()) }
    }

    fun resetDraftSession() {
        _uiState.update {
            it.copy(
                references = emptyList(),
                activePlan = null,
                latestThinkingTrace = null,
                pendingApprovalRequest = null,
                statusNotice = null,
                errorBanner = null,
                isPlanning = false
            )
        }
    }

    fun planOnly(
        prompt: String,
        durationSec: Int,
        aspectRatio: String,
        resolution: String,
        includeAudio: Boolean
    ) {
        val clean = prompt.trim()
        if (clean.isEmpty() || _uiState.value.isPlanning) return
        val mode = _uiState.value.selectedProviderMode
        val freeForced = mode == CarbonVideoUiState.PROVIDER_FREE_STORYBOARD || durationSec > 60
        val preferred = if (mode != CarbonVideoUiState.PROVIDER_AUTO && mode != CarbonVideoUiState.PROVIDER_FREE_STORYBOARD) mode else null
        val autoTier = CarbonThinkingTier.resolveAutoTier(
            prompt = clean,
            hasReferences = _uiState.value.references.isNotEmpty(),
            durationSec = durationSec,
            isVideo = true
        )

        scope.launch {
            _uiState.update { it.copy(isPlanning = true, carbonThinkingTier = autoTier, errorBanner = null) }
            val dualPlan = repository.planVideoDualFusion(
                prompt = clean,
                preferredProvider = preferred,
                durationSec = durationSec,
                aspectRatio = aspectRatio,
                resolution = resolution,
                includeAudio = includeAudio,
                freePlanMode = freeForced,
                references = _uiState.value.references,
                deepTier = autoTier
            )
            val planRes = dualPlan.mergedPlan
            val resolvedTrace = planRes.blueprint.thinkingTrace ?: CarbonThinkingTrace.buildLocalDeterministic(
                tier = autoTier,
                domain = "video",
                promptSummary = clean,
                hasReferences = _uiState.value.references.isNotEmpty()
            )
            _uiState.update {
                it.copy(
                    isPlanning = false,
                    activePlan = planRes,
                    latestThinkingTrace = resolvedTrace,
                    statusNotice = "${dualPlan.fusedDirectorLabel} • ${planRes.zeroSpendNotice}"
                )
            }
        }
    }

    fun submitGenerate(
        prompt: String,
        durationSec: Int,
        aspectRatio: String,
        resolution: String,
        includeAudio: Boolean,
        thinkingLevel: ThinkingLevelOption,
        genre: ChronosGenre,
        voiceoverMuted: Boolean,
        onSubmittedToFreeWorker: () -> Unit
    ) {
        val clean = prompt.trim()
        if (clean.isEmpty()) return
        val autoTier = CarbonThinkingTier.resolveAutoTier(
            prompt = clean,
            hasReferences = _uiState.value.references.isNotEmpty(),
            durationSec = durationSec,
            isVideo = true
        )
        val effectiveThinkingLevel = autoTier.toThinkingLevelOption()
        _uiState.update { it.copy(carbonThinkingTier = autoTier) }

        val mode = _uiState.value.selectedProviderMode
        val snap = _uiState.value.providersSnapshot
        val forceFreeMode =
            _uiState.value.freeCinemaEngineEnabled ||
                mode == CarbonVideoUiState.PROVIDER_FREE_STORYBOARD ||
                durationSec > 60 ||
                (snap != null && !snap.hasPaidVideoProvider)

        if (forceFreeMode) {
            dispatchLocalStoryboardAndPlan(
                prompt = clean,
                durationSec = durationSec,
                aspectRatio = aspectRatio,
                resolution = resolution,
                includeAudio = includeAudio,
                thinkingLevel = effectiveThinkingLevel,
                genre = genre,
                voiceoverMuted = voiceoverMuted,
                refs = _uiState.value.references
            )
            onSubmittedToFreeWorker()
            return
        }

        val preferred = if (mode != CarbonVideoUiState.PROVIDER_AUTO) mode else null
        scope.launch {
            _uiState.update { it.copy(isPlanning = true, errorBanner = null) }
            val dualPlan = repository.planVideoDualFusion(
                prompt = clean,
                preferredProvider = preferred,
                durationSec = durationSec.coerceIn(3, 60),
                aspectRatio = aspectRatio,
                resolution = resolution,
                includeAudio = includeAudio,
                freePlanMode = false,
                references = _uiState.value.references,
                deepTier = autoTier
            )
            val plan = dualPlan.mergedPlan
            val resolvedTrace = plan.blueprint.thinkingTrace ?: CarbonThinkingTrace.buildLocalDeterministic(
                tier = autoTier,
                domain = "video",
                promptSummary = clean,
                hasReferences = _uiState.value.references.isNotEmpty()
            )
            if (!plan.hasPaidVideoProvider || plan.mode == CarbonExecutionMode.FREE_DIRECTOR_STORYBOARD_MODE || plan.recommendedProvider == null) {
                _uiState.update {
                    it.copy(
                        isPlanning = false,
                        activePlan = plan,
                        latestThinkingTrace = resolvedTrace,
                        statusNotice = "${dualPlan.fusedDirectorLabel} • ${plan.zeroSpendNotice}"
                    )
                }
                dispatchLocalStoryboardAndPlan(
                    prompt = clean,
                    durationSec = durationSec,
                    aspectRatio = aspectRatio,
                    resolution = resolution,
                    includeAudio = includeAudio,
                    thinkingLevel = effectiveThinkingLevel,
                    genre = genre,
                    voiceoverMuted = voiceoverMuted,
                    refs = _uiState.value.references,
                    precomputedPlan = plan
                )
                onSubmittedToFreeWorker()
            } else {
                val chosen = preferred ?: plan.recommendedProvider
                val cost = plan.costFor(chosen)
                if (cost == null) {
                    _uiState.update {
                        it.copy(isPlanning = false, activePlan = plan, errorBanner = "No cost estimate returned for $chosen.")
                    }
                } else {
                    // CRITICAL ZERO-SPEND GUARD: Show itemized cost approval sheet BEFORE any paid API dispatch!
                    _uiState.update {
                        it.copy(
                            isPlanning = false,
                            activePlan = plan,
                            pendingApprovalRequest = PendingPaidApprovalRequest(
                                actionKind = ApprovalActionKind.NEW_RENDER,
                                prompt = clean,
                                plan = plan,
                                chosenProvider = chosen,
                                costEstimate = cost,
                                targetDurationSec = plan.blueprint.targetDurationSec,
                                aspectRatio = plan.blueprint.aspectRatio,
                                resolution = resolution,
                                includeAudio = includeAudio,
                                references = _uiState.value.references
                            )
                        )
                    }
                }
            }
        }
    }

    fun confirmPaidApproval(renderDraftFirst: Boolean, maxApprovedCostUsd: Double, onClearedInput: () -> Unit) {
        val pending = _uiState.value.pendingApprovalRequest ?: return
        _uiState.update { it.copy(pendingApprovalRequest = null, errorBanner = null) }

        when (pending.actionKind) {
            ApprovalActionKind.NEW_RENDER -> {
                scope.launch {
                    val renderStage = if (renderDraftFirst && pending.costEstimate.supportsDraftFirst) "DRAFT" else "FINAL"
                    val expectedCost = if (renderStage == "DRAFT") {
                        pending.costEstimate.draftCostUsd
                    } else {
                        pending.costEstimate.finalCostUsd
                    }
                    val localId = UUID.randomUUID().toString()
                    val res = repository.createVideoJob(
                        prompt = pending.prompt,
                        provider = pending.chosenProvider,
                        durationSec = pending.targetDurationSec,
                        aspectRatio = pending.aspectRatio,
                        resolution = pending.resolution,
                        includeAudio = pending.includeAudio,
                        freePlanMode = false,
                        renderStage = renderStage,
                        confirmPaidRender = true,
                        maxApprovedCostUsd = maxApprovedCostUsd,
                        estimatedExpectedCostUsd = expectedCost,
                        blueprint = pending.plan.blueprint,
                        references = pending.references,
                        localJobId = localId,
                        thinkingTier = _uiState.value.carbonThinkingTier
                    )
                    res.onSuccess { job ->
                        onClearedInput()
                        syncCarbonJobIntoRoom(job)
                        startPollingCarbonJob(job.jobId)
                    }.onFailure { err ->
                        _uiState.update {
                            it.copy(errorBanner = err.localizedMessage ?: "Paid video dispatch blocked.")
                        }
                    }
                }
            }
            ApprovalActionKind.PROMOTE_DRAFT -> {
                val jobId = pending.sourceJobId ?: return
                scope.launch {
                    val res = repository.promoteDraft(
                        jobId = jobId,
                        targetResolution = pending.resolution,
                        confirmPaidRender = true,
                        maxApprovedCostUsd = maxApprovedCostUsd,
                        expectedCostUsd = pending.costEstimate.finalCostUsd
                    )
                    res.onSuccess { promoted ->
                        syncCarbonJobIntoRoom(promoted)
                        startPollingCarbonJob(promoted.jobId)
                    }.onFailure { err ->
                        _uiState.update {
                            it.copy(errorBanner = err.localizedMessage ?: "Draft promotion failed.")
                        }
                    }
                }
            }
            ApprovalActionKind.EDIT_CLIP -> {
                val jobId = pending.sourceJobId ?: return
                val instruction = pending.editInstruction ?: return
                scope.launch {
                    val res = repository.editVideo(
                        jobId = jobId,
                        editInstruction = instruction,
                        confirmPaidRender = true,
                        maxApprovedCostUsd = maxApprovedCostUsd,
                        expectedCostUsd = pending.costEstimate.draftCostUsd
                    )
                    res.onSuccess { edited ->
                        syncCarbonJobIntoRoom(edited)
                        startPollingCarbonJob(edited.jobId)
                    }.onFailure { err ->
                        _uiState.update {
                            it.copy(errorBanner = err.localizedMessage ?: "Conversational edit failed.")
                        }
                    }
                }
            }
        }
    }

    fun requestPromoteDraftApproval(job: CarbonVideoJob, targetResolution: String = "1080p") {
        val dur = job.durationSec.coerceIn(3, 60)
        val rate = if (targetResolution == "4k") 0.35 else 0.14
        val estCost = Math.round(rate * dur * 1000.0) / 1000.0
        val dummyPlan = CarbonVideoPlanResult(
            mode = CarbonExecutionMode.LIVE_VIDEO_RENDER,
            freeDirectorModeAvailable = true,
            hasPaidVideoProvider = true,
            blueprint = job.blueprint ?: buildMinimalBlueprint(job),
            recommendedProvider = job.provider,
            rankedProviders = emptyList(),
            costMatrix = emptyList(),
            zeroSpendNotice = "Kling 2-step promotion from 480p draft (${job.draftId ?: "draft"}) to $targetResolution is billed separately."
        )
        _uiState.update {
            it.copy(
                pendingApprovalRequest = PendingPaidApprovalRequest(
                    actionKind = ApprovalActionKind.PROMOTE_DRAFT,
                    prompt = job.prompt,
                    plan = dummyPlan,
                    chosenProvider = job.provider,
                    costEstimate = CarbonCostEstimate(
                        provider = job.provider,
                        modelId = job.modelId,
                        draftResolution = job.resolution,
                        finalResolution = targetResolution,
                        draftRatePerSecUsd = 0.0,
                        finalRatePerSecUsd = rate,
                        draftCostUsd = estCost,
                        finalCostUsd = estCost,
                        supportsDraftFirst = false,
                        notes = "2-step Draft-to-Final promotion using draft_id=${job.draftId}",
                        billingWarnings = listOf(
                            "480p draft conversion is billed separately from initial draft generation."
                        )
                    ),
                    targetDurationSec = dur,
                    aspectRatio = job.aspectRatio,
                    resolution = targetResolution,
                    includeAudio = true,
                    references = emptyList(),
                    sourceJobId = job.jobId
                )
            )
        }
    }

    fun requestEditVideoApproval(job: CarbonVideoJob, instruction: String) {
        val clean = instruction.trim()
        if (clean.isEmpty()) return
        val dur = job.durationSec.coerceIn(3, 30)
        val estCost = Math.round(0.08 * dur * 1000.0) / 1000.0
        val dummyPlan = CarbonVideoPlanResult(
            mode = CarbonExecutionMode.LIVE_VIDEO_RENDER,
            freeDirectorModeAvailable = true,
            hasPaidVideoProvider = true,
            blueprint = job.blueprint ?: buildMinimalBlueprint(job),
            recommendedProvider = job.provider,
            rankedProviders = emptyList(),
            costMatrix = emptyList(),
            zeroSpendNotice = "Stateful conversational edit / continuation requires paid render approval."
        )
        _uiState.update {
            it.copy(
                pendingApprovalRequest = PendingPaidApprovalRequest(
                    actionKind = ApprovalActionKind.EDIT_CLIP,
                    prompt = "${job.prompt} -> $clean",
                    plan = dummyPlan,
                    chosenProvider = job.provider,
                    costEstimate = CarbonCostEstimate(
                        provider = job.provider,
                        modelId = job.modelId,
                        draftResolution = job.resolution,
                        finalResolution = job.resolution,
                        draftRatePerSecUsd = 0.08,
                        finalRatePerSecUsd = 0.08,
                        draftCostUsd = estCost,
                        finalCostUsd = estCost,
                        supportsDraftFirst = false,
                        notes = "Stateful continuation / edit using ${if (!job.interactionId.isNullOrBlank()) "previous_interaction_id" else "previous_video"}",
                        billingWarnings = emptyList()
                    ),
                    targetDurationSec = dur,
                    aspectRatio = job.aspectRatio,
                    resolution = job.resolution,
                    includeAudio = true,
                    references = emptyList(),
                    sourceJobId = job.jobId,
                    editInstruction = clean
                )
            )
        }
    }

    fun runQaAudit(job: CarbonVideoJob) {
        if (_uiState.value.auditingJobId != null) return
        scope.launch {
            _uiState.update { it.copy(auditingJobId = job.jobId, errorBanner = null) }
            val sampledFrames = withContext(Dispatchers.IO) {
                sampleFramesBase64(job.localFilePath)
            }
            val res = repository.auditVideo(
                jobId = job.jobId,
                originalPrompt = job.prompt.ifBlank { job.blueprint?.title ?: "Video" },
                durationSec = job.durationSec,
                sampledFramesBase64 = sampledFrames
            )
            res.onSuccess { report ->
                _uiState.update {
                    it.copy(
                        auditingJobId = null,
                        statusNotice = "QA Score ${report.overallScore}/100 (${report.flickerRisk} flicker risk)"
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        auditingJobId = null,
                        errorBanner = err.localizedMessage ?: "QA Audit failed."
                    )
                }
            }
        }
    }

    fun startPollingCarbonJob(jobId: String) {
        if (activePolls[jobId]?.isActive == true) return
        activePolls[jobId] = scope.launch {
            _uiState.update { it.copy(isPollingJobId = jobId) }
            val delays = listOf(2_000L, 3_000L, 5_000L, 8_000L, 10_000L)
            var attempt = 0
            try {
                while (attempt < 48) {
                    if (repository.jobStore.isCancelled(jobId)) break
                    val pollRes = repository.pollJob(jobId)
                    val job = pollRes.getOrNull()
                    if (repository.jobStore.isCancelled(jobId) || job?.status == CarbonJobStatus.CANCELLED) {
                        job?.let { syncCarbonJobIntoRoom(it.copy(status = CarbonJobStatus.CANCELLED)) }
                        break
                    }
                    if (job != null) {
                        syncCarbonJobIntoRoom(job)
                        if (job.status == CarbonJobStatus.COMPLETED && job.localFilePath.isNullOrBlank() &&
                            (!job.videoUrl.isNullOrBlank() || !job.downloadProxyPath.isNullOrBlank())
                        ) {
                            val dl = repository.downloadVideoToLocal(job)
                            if (repository.jobStore.isCancelled(jobId)) break
                            dl.onSuccess { file ->
                                val refreshed = repository.jobStore.findByAnyId(job.jobId) ?: job.copy(localFilePath = file.absolutePath)
                                syncCarbonJobIntoRoom(refreshed)
                                _uiState.update {
                                    it.copy(statusNotice = "${refreshed.provider} clip ready & saved locally!")
                                }
                            }.onFailure { err ->
                                _uiState.update {
                                    it.copy(errorBanner = err.localizedMessage ?: "Video download failed.")
                                }
                            }
                            break
                        }
                        if (job.status.isTerminal || job.status == CarbonJobStatus.AWAITING_UPSCALE_APPROVAL) {
                            break
                        }
                    }
                    val waitMs = delays[attempt.coerceAtMost(delays.lastIndex)]
                    delay(waitMs)
                    attempt += 1
                }
            } finally {
                _uiState.update { if (it.isPollingJobId == jobId) it.copy(isPollingJobId = null) else it }
                activePolls.remove(jobId)
            }
        }
    }

    private fun dispatchLocalStoryboardAndPlan(
        prompt: String,
        durationSec: Int,
        aspectRatio: String,
        resolution: String,
        includeAudio: Boolean,
        thinkingLevel: ThinkingLevelOption,
        genre: ChronosGenre,
        voiceoverMuted: Boolean,
        refs: List<CarbonReferenceMedia>,
        precomputedPlan: CarbonVideoPlanResult? = null
    ) {
        val jobId = UUID.randomUUID().toString()
        val firstImgRef = refs.firstOrNull { it.type == CarbonReferenceType.IMAGE }?.localUri
        val entity = MediaJobEntity(
            id = jobId,
            mediaType = "VIDEO",
            engineMode = ChronosApexVEngine.ENGINE_ID,
            prompt = prompt,
            stylePreset = genre.name,
            aspectRatio = aspectRatio,
            durationSeconds = durationSec,
            status = "DEEP_THINKING",
            statusMessage = "STORYBOARD & DIRECTOR PLAN (FREE MODE): directing ${durationSec}s...",
            progressPercent = 3,
            referenceImagePath = firstImgRef,
            modelUsed = "CARBON STORYBOARD (FREE MODE)"
        )
        scope.launch(Dispatchers.IO) {
            mediaJobDao.upsertJob(entity)
            val activeTier = _uiState.value.carbonThinkingTier
            val planResult = precomputedPlan ?: repository.planVideoDualFusion(
                prompt = prompt,
                durationSec = durationSec.coerceIn(3, ChronosSuperMixedFusionDirector.MAX_DURATION_SEC),
                aspectRatio = aspectRatio,
                resolution = resolution,
                includeAudio = includeAudio,
                freePlanMode = true,
                references = refs,
                deepTier = activeTier
            ).mergedPlan

            val fallbackTrace = planResult.blueprint.thinkingTrace ?: CarbonThinkingTrace.buildLocalDeterministic(
                tier = activeTier,
                domain = "video",
                promptSummary = prompt,
                hasReferences = refs.isNotEmpty()
            )
            repository.jobStore.upsert(
                CarbonVideoJob(
                    jobId = jobId,
                    localJobId = jobId,
                    prompt = prompt,
                    provider = "carbon_storyboard",
                    modelId = "4d-director-blueprint-v1",
                    mode = CarbonExecutionMode.FREE_DIRECTOR_STORYBOARD_MODE,
                    status = CarbonJobStatus.PLANNING,
                    estimatedCostUsd = 0.0,
                    resolution = resolution,
                    durationSec = durationSec,
                    aspectRatio = aspectRatio,
                    blueprint = planResult.blueprint,
                    thinkingTier = activeTier
                )
            )
            withContext(Dispatchers.Main) {
                _uiState.update {
                    it.copy(
                        activePlan = planResult,
                        latestThinkingTrace = fallbackTrace,
                        statusNotice = planResult.zeroSpendNotice
                    )
                }
            }
            if (repository.jobStore.isCancelled(jobId)) return@launch
            ChronosVideoWorker.enqueue(
                context = context,
                jobId = jobId,
                thinkingLevel = thinkingLevel,
                voiceoverMuted = voiceoverMuted,
                carbonThinkingTier = activeTier,
                preferFreeCinemaEngine = _uiState.value.freeCinemaEngineEnabled
            )
        }
    }

    private suspend fun syncCarbonJobIntoRoom(job: CarbonVideoJob) {
        val mappedStatus = when (job.status) {
            CarbonJobStatus.COMPLETED -> "COMPLETED"
            CarbonJobStatus.FAILED, CarbonJobStatus.CANCELLED, CarbonJobStatus.CONTENT_BLOCKED -> "FAILED"
            CarbonJobStatus.AWAITING_UPSCALE_APPROVAL -> "AWAITING_UPSCALE"
            else -> "RENDERING_MP4"
        }
        val pct = when (job.status) {
            CarbonJobStatus.PLANNING -> 15
            CarbonJobStatus.QUEUED -> 25
            CarbonJobStatus.RENDERING_DRAFT -> 48
            CarbonJobStatus.AWAITING_UPSCALE_APPROVAL -> 60
            CarbonJobStatus.RENDERING_FINAL -> 75
            CarbonJobStatus.AUDITING -> 92
            CarbonJobStatus.COMPLETED -> 100
            else -> 100
        }
        val badge = if (job.mode == CarbonExecutionMode.FREE_DIRECTOR_STORYBOARD_MODE) {
            "STORYBOARD & DIRECTOR PLAN (FREE MODE)"
        } else {
            "${job.provider.uppercase()} • ${job.modelId}"
        }
        val errMsg = when {
            job.status == CarbonJobStatus.CONTENT_BLOCKED ->
                job.blockReasons.joinToString("; ").ifBlank { "Blocked by upstream safety policy." }
            job.status == CarbonJobStatus.CANCELLED ->
                job.errorMessage ?: "Cancelled by user."
            job.status == CarbonJobStatus.FAILED -> job.errorMessage ?: "Video render failed."
            else -> null
        }

        val existing = mediaJobDao.getJobById(job.localJobId)
        val statusMsg = when (job.status) {
            CarbonJobStatus.AWAITING_UPSCALE_APPROVAL -> "480p Draft ready (draft_id=${job.draftId}) — approve final 1080p render"
            CarbonJobStatus.COMPLETED -> "${job.blueprint?.title ?: job.prompt.take(40)} • ${job.resolution} (${job.durationSec}s)"
            CarbonJobStatus.CONTENT_BLOCKED -> "Blocked by content filter"
            CarbonJobStatus.CANCELLED -> "Cancelled by user"
            CarbonJobStatus.FAILED -> errMsg ?: "Render failed"
            else -> "${job.provider} • ${job.status.wireName} (${job.resolution})"
        }
        mediaJobDao.upsertJob(
            MediaJobEntity(
                id = job.localJobId,
                mediaType = "VIDEO",
                engineMode = "CARBON_FUSION_VIDEO",
                prompt = job.prompt.ifBlank { job.blueprint?.title ?: "Carbon Fusion Video" },
                stylePreset = job.resolution,
                aspectRatio = job.aspectRatio,
                durationSeconds = job.durationSec,
                status = mappedStatus,
                statusMessage = statusMsg,
                progressPercent = pct,
                outputFilePath = job.localFilePath ?: existing?.outputFilePath,
                modelUsed = badge,
                errorMessage = errMsg,
                createdAtEpochMs = existing?.createdAtEpochMs ?: System.currentTimeMillis()
            )
        )

        val localPath = job.localFilePath
        if (job.status == CarbonJobStatus.COMPLETED && !localPath.isNullOrBlank()) {
            videoHistoryDao?.upsert(
                VideoHistoryEntity(
                    id = job.localJobId,
                    title = job.blueprint?.title ?: job.prompt.take(48),
                    prompt = job.prompt,
                    genre = job.resolution,
                    aspectRatio = job.aspectRatio,
                    targetDurationMs = job.durationSec * 1_000L,
                    actualDurationMs = job.durationSec * 1_000L,
                    filePath = localPath,
                    modelBadge = badge,
                    chaptersCount = job.blueprint?.shots?.size ?: 1
                )
            )
        }
    }

    private fun sampleFramesBase64(filePath: String?): List<String> {
        if (filePath.isNullOrBlank()) return emptyList()
        val f = File(filePath)
        if (!f.exists() || f.length() < 10_000L) return emptyList()
        val mmr = MediaMetadataRetriever()
        return runCatching {
            mmr.setDataSource(f.absolutePath)
            val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 4_000L
            listOf(durMs / 5, durMs / 2, (durMs * 4) / 5).mapNotNull { ts ->
                val bmp = mmr.getFrameAtTime(ts * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return@mapNotNull null
                val baos = java.io.ByteArrayOutputStream()
                val scaled = android.graphics.Bitmap.createScaledBitmap(bmp, 320, 180, true)
                scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 70, baos)
                if (scaled !== bmp) scaled.recycle()
                bmp.recycle()
                android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP)
            }
        }.getOrDefault(emptyList()).also {
            runCatching { mmr.release() }
        }
    }

    private fun buildMinimalBlueprint(job: CarbonVideoJob) = CarbonDirectorBlueprintCompat.minimal(job)
}

private object CarbonDirectorBlueprintCompat {
    fun minimal(job: CarbonVideoJob) = com.example.multimodal.video.CarbonDirectorBlueprint(
        title = job.prompt.take(48).ifBlank { "Carbon Sequence" },
        intent = "TEXT_TO_VIDEO",
        aspectRatio = job.aspectRatio,
        targetDurationSec = job.durationSec,
        resolutionTier = job.resolution,
        includeAudio = true,
        continuityBible = com.example.multimodal.video.CarbonContinuityBible(emptyList(), emptyList(), "", "", ""),
        shots = emptyList(),
        compiledPrompts = com.example.multimodal.video.CarbonCompiledPrompts(),
        plannerProvider = job.provider,
        plannerModel = job.modelId,
        plannerMode = "DETERMINISTIC_BLUEPRINT"
    )
}
