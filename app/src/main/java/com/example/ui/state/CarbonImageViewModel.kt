package com.example.ui.state

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.example.database.MediaJobDao
import com.example.database.MediaJobEntity
import com.example.media.MediaExportHelper
import com.example.multimodal.image.BoundedBitmapDecoder
import com.example.multimodal.image.CarbonImageBlueprint
import com.example.multimodal.image.CarbonImageCostEstimate
import com.example.multimodal.image.CarbonImageProject
import com.example.multimodal.image.CarbonImageProjectStore
import com.example.multimodal.image.CarbonImageProvidersSnapshot
import com.example.multimodal.image.CarbonImageQaReport
import com.example.multimodal.image.CarbonImageReference
import com.example.multimodal.image.CarbonImageReferenceRole
import com.example.multimodal.image.CarbonImageRepository
import com.example.multimodal.image.CarbonImageRoutingMode
import com.example.multimodal.image.CarbonImageVersion
import com.example.multimodal.image.CarbonSubjectSheet
import com.example.multimodal.image.LocalImagePostEnhancer
import com.example.multimodal.image.LuminaApexXEngine
import com.example.multimodal.image.LuminaCandidateStore
import com.example.multimodal.image.SuperMixRenderCandidate
import com.example.multimodal.image.VisualThinkingMode
import com.example.data.models.ThinkingLevelOption
import com.example.fusion.CarbonOmniVaultStore
import com.example.fusion.CarbonThinkingTier
import com.example.fusion.CarbonThinkingTrace
import com.example.fusion.SubjectContinuityRecord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class PendingImagePaidApproval(
    val prompt: String,
    val provider: String,
    val modelId: String,
    val estimatedCostUsd: Double,
    val billingNotes: String,
    val retentionWarning: String?,
    val operation: String,
    val baseImageFile: File? = null,
    val maskImageFile: File? = null,
    val blueprintRawJson: String? = null
)

data class CarbonImageUiState(
    val visualThinkingMode: VisualThinkingMode = VisualThinkingMode.CRITICAL_VISUAL,
    val carbonThinkingTier: CarbonThinkingTier = CarbonThinkingTier.L3_CRITICAL_THINK,
    val routingMode: CarbonImageRoutingMode = CarbonImageRoutingMode.AUTO,
    val resolutionTier: String = "1K",
    val outputFormat: String = "png",
    val transparentBg: Boolean = false,
    val numberOfImages: Int = 1,
    val complexity: String = "medium",
    val quality: String = "high",
    val exactText: String = "",
    val enableCompareTwoEngines: Boolean = false,
    val studioPolishOverride: Boolean? = null,
    val references: List<CarbonImageReference> = emptyList(),
    val providersSnapshot: CarbonImageProvidersSnapshot? = null,
    val isPlanning: Boolean = false,
    val isGenerating: Boolean = false,
    val latestBlueprint: CarbonImageBlueprint? = null,
    val latestThinkingTrace: CarbonThinkingTrace? = null,
    val latestWarnings: List<String> = emptyList(),
    val latestQaByJobId: Map<String, CarbonImageQaReport> = emptyMap(),
    val candidatesByJobId: Map<String, List<SuperMixRenderCandidate>> = emptyMap(),
    val fusedSummaryByJobId: Map<String, String> = emptyMap(),
    val activeProjectId: String? = null,
    val pendingPaidApproval: PendingImagePaidApproval? = null,
    val statusBanner: String? = null,
    val errorBanner: String? = null,
    val neuronsQuotaFallbackBanner: String? = null
)

class CarbonImageController(
    private val context: Context,
    private val scope: CoroutineScope,
    val repository: CarbonImageRepository,
    private val mediaJobDao: MediaJobDao,
    private val omniVaultStore: CarbonOmniVaultStore? = null
) {
    private val prefs = context.getSharedPreferences("carbon_image_prefs", Context.MODE_PRIVATE)

    private val _uiState = MutableStateFlow(
        run {
            val savedMode = VisualThinkingMode.fromWire(prefs.getString("visual_thinking_mode", null))
            val savedTierRaw = prefs.getString("carbon_thinking_tier", null)
            val tier = if (!savedTierRaw.isNullOrBlank()) CarbonThinkingTier.fromWire(savedTierRaw)
            else CarbonThinkingTier.fromLegacyVisualMode(savedMode)
            val polishOverride = when (prefs.getString("studio_polish_override", "auto")) {
                "on" -> true
                "off" -> false
                else -> null
            }
            CarbonImageUiState(
                visualThinkingMode = savedMode,
                carbonThinkingTier = tier,
                routingMode = CarbonImageRoutingMode.fromWire(prefs.getString("routing_mode", null)),
                resolutionTier = prefs.getString("resolution_tier", "1K") ?: "1K",
                outputFormat = prefs.getString("output_format", "png") ?: "png",
                transparentBg = prefs.getBoolean("transparent_bg", false),
                enableCompareTwoEngines = prefs.getBoolean("enable_compare_two_engines", false),
                studioPolishOverride = polishOverride
            )
        }
    )
    val uiState: StateFlow<CarbonImageUiState> = _uiState.asStateFlow()

    val projects: StateFlow<List<CarbonImageProject>> = repository.projectStore.projects
    val subjects: StateFlow<List<CarbonSubjectSheet>> = repository.projectStore.subjects

    init {
        refreshStoredCandidates()
    }

    fun refreshStoredCandidates() {
        scope.launch(Dispatchers.IO) {
            val loaded = LuminaCandidateStore.loadAll(context)
            if (loaded.isNotEmpty()) {
                val candMap = loaded.mapValues { it.value.candidates }
                val sumMap = loaded.mapValues { it.value.summary }
                withContext(Dispatchers.Main) {
                    _uiState.update { st ->
                        st.copy(
                            candidatesByJobId = candMap + st.candidatesByJobId,
                            fusedSummaryByJobId = sumMap + st.fusedSummaryByJobId
                        )
                    }
                }
            }
        }
    }

    fun promoteCandidate(jobId: String, candidate: SuperMixRenderCandidate) {
        val currentList = _uiState.value.candidatesByJobId[jobId].orEmpty()
        val updatedList = currentList.map { it.copy(isWinner = it.localFilePath == candidate.localFilePath) }
        val summary = _uiState.value.fusedSummaryByJobId[jobId].orEmpty()
        _uiState.update { st ->
            st.copy(
                candidatesByJobId = st.candidatesByJobId + (jobId to updatedList),
                statusBanner = "Switched to ${candidate.backendLabel} (score ${candidate.qualityScore})"
            )
        }
        scope.launch(Dispatchers.IO) {
            LuminaCandidateStore.save(context, jobId, summary, updatedList)
            val fusedSuffix = if (updatedList.size > 1) " • ${updatedList.size} fused" else ""
            mediaJobDao.markCompleted(
                id = jobId,
                outputPath = candidate.localFilePath,
                thumbnailPath = candidate.localFilePath,
                modelUsed = "${candidate.backendLabel} (${candidate.tierLabel})$fusedSuffix",
                message = "Promoted from parallel comparison (score ${candidate.qualityScore}, ${candidate.latencyMs}ms)"
            )
        }
    }

    fun refreshProviders() {
        scope.launch {
            repository.fetchProviders().onSuccess { snap ->
                _uiState.update { st ->
                    val currentRouting = st.routingMode
                    val configuredSet = snap.providers.filter { it.configured }.map { it.provider }.toSet()
                    val coercedRouting = if (currentRouting.isPaidTier && !isRoutingConfigured(currentRouting, configuredSet)) {
                        prefs.edit().putString("routing_mode", CarbonImageRoutingMode.AUTO.wireName).apply()
                        CarbonImageRoutingMode.AUTO
                    } else {
                        currentRouting
                    }
                    st.copy(providersSnapshot = snap, routingMode = coercedRouting)
                }
            }
        }
    }

    private fun isRoutingConfigured(mode: CarbonImageRoutingMode, configuredProviders: Set<String>): Boolean {
        val key = when (mode) {
            CarbonImageRoutingMode.GPT_IMAGE_2_6 -> "openai_gpt_image"
            CarbonImageRoutingMode.NANO_BANANA_3 -> "nano_banana_3"
            CarbonImageRoutingMode.IDEOGRAM_4_6 -> "ideogram_4_6"
            CarbonImageRoutingMode.FLUX_3_1 -> "flux_bfl"
            CarbonImageRoutingMode.RECRAFT_V4_1 -> "recraft"
            CarbonImageRoutingMode.META_MUSE_IMAGE_2 -> "meta_muse_image"
            CarbonImageRoutingMode.KLING_IMAGE_4 -> "kling_image"
            else -> return true
        }
        return key in configuredProviders
    }

    fun selectVisualThinkingMode(mode: VisualThinkingMode) {
        val syncedTier = CarbonThinkingTier.fromLegacyVisualMode(mode)
        prefs.edit()
            .putString("visual_thinking_mode", mode.wireName)
            .putString("carbon_thinking_tier", syncedTier.wireId)
            .apply()
        _uiState.update { it.copy(visualThinkingMode = mode, carbonThinkingTier = syncedTier) }
    }

    fun selectCarbonThinkingTier(tier: CarbonThinkingTier) {
        val syncedMode = tier.toLegacyVisualMode()
        prefs.edit()
            .putString("carbon_thinking_tier", tier.wireId)
            .putString("visual_thinking_mode", syncedMode.wireName)
            .apply()
        _uiState.update { it.copy(carbonThinkingTier = tier, visualThinkingMode = syncedMode) }
    }

    fun selectRoutingMode(mode: CarbonImageRoutingMode) {
        prefs.edit().putString("routing_mode", mode.wireName).apply()
        _uiState.update { it.copy(routingMode = mode) }
    }

    fun setResolutionTier(res: String) {
        prefs.edit().putString("resolution_tier", res).apply()
        _uiState.update { it.copy(resolutionTier = res) }
    }

    fun setOutputFormat(fmt: String) {
        prefs.edit().putString("output_format", fmt).apply()
        _uiState.update { it.copy(outputFormat = fmt) }
    }

    fun setTransparentBg(enabled: Boolean) {
        prefs.edit().putBoolean("transparent_bg", enabled).apply()
        _uiState.update { it.copy(transparentBg = enabled) }
    }

    fun setCompareTwoEngines(enabled: Boolean) {
        prefs.edit().putBoolean("enable_compare_two_engines", enabled).apply()
        _uiState.update { it.copy(enableCompareTwoEngines = enabled) }
    }

    fun setStudioPolishOverride(enabled: Boolean?) {
        val wire = when (enabled) {
            true -> "on"
            false -> "off"
            null -> "auto"
        }
        prefs.edit().putString("studio_polish_override", wire).apply()
        _uiState.update { it.copy(studioPolishOverride = enabled) }
    }

    fun setNumberOfImages(count: Int) {
        _uiState.update { it.copy(numberOfImages = count.coerceIn(1, 10)) }
    }

    fun setComplexityAndQuality(complexity: String, quality: String) {
        _uiState.update { it.copy(complexity = complexity, quality = quality) }
    }

    fun setExactText(text: String) {
        _uiState.update { it.copy(exactText = text) }
    }

    fun setActiveProject(projectId: String?) {
        _uiState.update { it.copy(activeProjectId = projectId) }
    }

    fun addReferenceFromUri(uri: Uri, role: CarbonImageReferenceRole = CarbonImageReferenceRole.SUBJECT) {
        scope.launch(Dispatchers.IO) {
            val copied = MediaExportHelper.copyUriToPrivateFile(
                context,
                uri,
                repository.projectStore.assetsDir(),
                "carbon_ref"
            ) ?: return@launch
            val b64 = repository.encodeScaledBase64(copied, 1024) ?: return@launch
            val ref = CarbonImageReference(
                localPath = copied.absolutePath,
                role = role,
                mimeType = "image/jpeg",
                label = copied.name,
                dataBase64 = b64
            )
            withContext(Dispatchers.Main) {
                _uiState.update { st ->
                    if (st.references.size >= 14) st else st.copy(references = st.references + ref)
                }
            }
        }
    }

    fun attachSubjectSheetAsReference(sheet: CarbonSubjectSheet) {
        scope.launch(Dispatchers.IO) {
            val file = File(sheet.primaryImagePath)
            if (!file.exists()) return@launch
            val b64 = repository.encodeScaledBase64(file, 1024) ?: return@launch
            val ref = CarbonImageReference(
                localPath = file.absolutePath,
                role = CarbonImageReferenceRole.SUBJECT,
                label = sheet.name,
                subjectId = sheet.subjectId,
                dataBase64 = b64
            )
            withContext(Dispatchers.Main) {
                _uiState.update { st -> st.copy(references = st.references + ref) }
            }
        }
    }

    fun cycleReferenceRole(id: String) {
        val roles = CarbonImageReferenceRole.entries
        _uiState.update { st ->
            st.copy(
                references = st.references.map { ref ->
                    if (ref.id != id) ref else ref.copy(role = roles[(roles.indexOf(ref.role) + 1) % roles.size])
                }
            )
        }
    }

    fun removeReference(id: String) {
        _uiState.update { st ->
            st.copy(references = st.references.filterNot { it.id == id })
        }
    }

    fun dismissPaidApproval() {
        _uiState.update { it.copy(pendingPaidApproval = null, isPlanning = false, isGenerating = false) }
    }

    fun clearBanners() {
        _uiState.update { it.copy(statusBanner = null, errorBanner = null, neuronsQuotaFallbackBanner = null) }
    }

    fun resetDraftSession() {
        _uiState.update {
            it.copy(
                exactText = "",
                references = emptyList(),
                activeProjectId = null,
                pendingPaidApproval = null,
                latestBlueprint = null,
                latestThinkingTrace = null,
                latestWarnings = emptyList(),
                statusBanner = null,
                errorBanner = null,
                isPlanning = false
            )
        }
    }

    fun submitCarbonGenerate(
        prompt: String,
        aspectRatio: String,
        onSubmittedClearInput: () -> Unit,
        onFallbackLocalWorker: (prompt: String, firstRefPath: String?) -> Unit
    ) {
        val clean = prompt.trim()
        if (clean.isEmpty()) return

        val stSnapshot = _uiState.value
        val autoTier = CarbonThinkingTier.resolveAutoTier(
            prompt = clean,
            hasReferences = stSnapshot.references.isNotEmpty(),
            exactText = stSnapshot.exactText.ifBlank { null }
        )
        val autoVisualMode = autoTier.toLegacyVisualMode()
        _uiState.update {
            it.copy(
                carbonThinkingTier = autoTier,
                visualThinkingMode = autoVisualMode
            )
        }
        val st = _uiState.value
        scope.launch {
            _uiState.update { it.copy(isPlanning = true, errorBanner = null, statusBanner = "Dual-Depth Visual Fusion (L1–L2 || ${autoTier.shortBadge})...") }

            val dualPlan = repository.planImageParallelFusion(
                prompt = clean,
                routingMode = st.routingMode,
                aspectRatio = aspectRatio,
                resolution = st.resolutionTier,
                outputFormat = st.outputFormat,
                background = if (st.transparentBg) "transparent" else "opaque",
                numberOfImages = st.numberOfImages,
                exactText = st.exactText.ifBlank { null },
                references = st.references
            )

            val plan = dualPlan.mergedPlan
            val resolvedTrace = plan.blueprint.thinkingTrace ?: CarbonThinkingTrace.buildLocalDeterministic(
                tier = autoTier,
                domain = "image",
                promptSummary = clean,
                hasReferences = st.references.isNotEmpty()
            )
            _uiState.update {
                it.copy(
                    latestBlueprint = plan.blueprint,
                    latestThinkingTrace = resolvedTrace,
                    latestWarnings = plan.requirementWarnings,
                    statusBanner = dualPlan.fusedBrainLabel
                )
            }

            // If gateway deep branch fell back AND user has no gateway token / wants local fallback worker,
            // seamlessly fall back to local LUMINA APEX-X WorkManager pipeline which has direct/Pollinations tiers.
            if (dualPlan.usedDeepFallback && st.routingMode == CarbonImageRoutingMode.AUTO) {
                val snap = st.providersSnapshot
                val hasConfiguredPaid = snap?.providers?.any { !it.isTier0Free && it.configured } == true
                if (!hasConfiguredPaid) {
                    _uiState.update { it.copy(isPlanning = false) }
                    onFallbackLocalWorker(clean, st.references.firstOrNull()?.localPath)
                    return@launch
                }
            }

            val selectedCost = findCostForChoice(st.routingMode, plan.recommendedProvider, plan.costMatrix)
            val requiresApproval =
                st.routingMode.isPaidTier || (selectedCost != null && !selectedCost.isFree)

            if (requiresApproval && selectedCost != null) {
                _uiState.update {
                    it.copy(
                        isPlanning = false,
                        statusBanner = null,
                        pendingPaidApproval = PendingImagePaidApproval(
                            prompt = clean,
                            provider = selectedCost.provider,
                            modelId = selectedCost.modelId,
                            estimatedCostUsd = selectedCost.estimatedCostUsd,
                            billingNotes = selectedCost.billingNotes,
                            retentionWarning = selectedCost.retentionWarning,
                            operation = "generate",
                            blueprintRawJson = plan.blueprint.rawJson
                        )
                    )
                }
                return@launch
            }

            onSubmittedClearInput()
            executeGenerate(
                prompt = clean,
                aspectRatio = aspectRatio,
                blueprintRawJson = plan.blueprint.rawJson,
                confirmPaid = false,
                maxCostUsd = null
            )
        }
    }

    fun approvePaidAndExecute(aspectRatio: String, maxCostUsd: Double) {
        val pending = _uiState.value.pendingPaidApproval ?: return
        _uiState.update { it.copy(pendingPaidApproval = null) }
        scope.launch {
            if (pending.operation == "generate") {
                executeGenerate(
                    prompt = pending.prompt,
                    aspectRatio = aspectRatio,
                    blueprintRawJson = pending.blueprintRawJson,
                    confirmPaid = true,
                    maxCostUsd = maxCostUsd
                )
            } else if (pending.baseImageFile != null) {
                executeEdit(
                    prompt = pending.prompt,
                    operation = pending.operation,
                    providerOverride = pending.provider,
                    aspectRatio = aspectRatio,
                    baseImageFile = pending.baseImageFile,
                    maskImageFile = pending.maskImageFile,
                    confirmPaid = true,
                    maxCostUsd = maxCostUsd
                )
            }
        }
    }

    private suspend fun executeGenerate(
        prompt: String,
        aspectRatio: String,
        blueprintRawJson: String?,
        confirmPaid: Boolean,
        maxCostUsd: Double?
    ) {
        val genStartMs = System.currentTimeMillis()
        val st = _uiState.value
        val jobId = UUID.randomUUID().toString()
        val pendingEntity = MediaJobEntity(
            id = jobId,
            mediaType = "IMAGE",
            engineMode = LuminaApexXEngine.ENGINE_ID,
            prompt = prompt,
            stylePreset = st.visualThinkingMode.shortBadge,
            aspectRatio = aspectRatio,
            status = "GENERATING_FRAMES",
            statusMessage = "Carbon Fusion (${st.routingMode.displayLabel})...",
            progressPercent = 45,
            modelUsed = st.routingMode.displayLabel,
            createdAtEpochMs = System.currentTimeMillis()
        )
        withContext(Dispatchers.IO) { mediaJobDao.upsertJob(pendingEntity) }
        _uiState.update {
            it.copy(
                isPlanning = false,
                isGenerating = true,
                neuronsQuotaFallbackBanner = null,
                statusBanner = "Synthesizing with ${st.routingMode.displayLabel}..."
            )
        }

        val useCompareTwo = (st.enableCompareTwoEngines || st.routingMode == CarbonImageRoutingMode.PARALLEL_COMPARE) &&
            !confirmPaid && st.numberOfImages <= 1 && !st.routingMode.isPaidTier

        val res = if (useCompareTwo) {
            val parallelRes = repository.generateFreeSuperMixParallel(
                prompt = prompt,
                blueprint = st.latestBlueprint,
                aspectRatio = aspectRatio,
                resolution = st.resolutionTier,
                outputFormat = st.outputFormat,
                background = if (st.transparentBg) "transparent" else "opaque",
                exactText = st.exactText.ifBlank { null },
                references = st.references
            )
            if (parallelRes.isSuccess) {
                parallelRes
            } else {
                repository.generateImage(
                    prompt = prompt,
                    thinkingMode = st.visualThinkingMode,
                    routingMode = st.routingMode,
                    aspectRatio = aspectRatio,
                    resolution = st.resolutionTier,
                    outputFormat = st.outputFormat,
                    background = if (st.transparentBg) "transparent" else "opaque",
                    numberOfImages = st.numberOfImages,
                    complexity = st.complexity,
                    quality = st.quality,
                    exactText = st.exactText.ifBlank { null },
                    references = st.references,
                    blueprintRawJson = blueprintRawJson,
                    confirmPaidRender = false,
                    maxApprovedCostUsd = null,
                    thinkingTier = st.carbonThinkingTier
                )
            }
        } else {
            repository.generateImage(
                prompt = prompt,
                thinkingMode = st.visualThinkingMode,
                routingMode = st.routingMode,
                aspectRatio = aspectRatio,
                resolution = st.resolutionTier,
                outputFormat = st.outputFormat,
                background = if (st.transparentBg) "transparent" else "opaque",
                numberOfImages = st.numberOfImages,
                complexity = st.complexity,
                quality = st.quality,
                exactText = st.exactText.ifBlank { null },
                references = st.references,
                blueprintRawJson = blueprintRawJson,
                confirmPaidRender = confirmPaid,
                maxApprovedCostUsd = maxCostUsd,
                thinkingTier = st.carbonThinkingTier
            )
        }

        res.onSuccess { out ->
            val primary = out.savedArtifacts.firstOrNull()
            if (primary == null) {
                withContext(Dispatchers.IO) { mediaJobDao.markFailed(jobId, "Failed", "Gateway returned 0 image artifacts.") }
                _uiState.update { it.copy(isGenerating = false, errorBanner = "Gateway returned zero image artifacts.") }
                return@onSuccess
            }

            val shouldPolish = !primary.isSvg &&
                LocalImagePostEnhancer.shouldDefaultPolish(out.modelId, st.studioPolishOverride)
            val polishOutcome = LocalImagePostEnhancer.polishIfEnabled(
                sourceFile = File(primary.localPath),
                enabled = shouldPolish,
                outputFormat = st.outputFormat
            )
            val finalLocalPath = polishOutcome.file.absolutePath
            val bounds = BoundedBitmapDecoder.readBounds(polishOutcome.file)
            val dimsSuffix = if (bounds.outWidth > 0 && bounds.outHeight > 0) " • ${bounds.outWidth}x${bounds.outHeight}" else ""
            val elapsedMs = (System.currentTimeMillis() - genStartMs).coerceAtLeast(1L)
            val latencySuffix = if (elapsedMs >= 1000L) {
                " • ${String.format(java.util.Locale.US, "%.1fs", elapsedMs / 1000.0)}"
            } else {
                " • ${elapsedMs}ms"
            }

            if (out.parallelCandidates.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    LuminaCandidateStore.save(
                        context = context,
                        jobId = jobId,
                        summary = out.fusedEngineSummary,
                        candidates = out.parallelCandidates
                    )
                }
            }
            val fusedSuffix = if (out.parallelCandidates.size > 1) " • ${out.parallelCandidates.size} fused" else ""
            val polishBadge = if (polishOutcome.applied) " • Polish" else ""
            val neuronsWarning = out.requirementWarnings.firstOrNull {
                it.contains("NEURONS", ignoreCase = true) || it.contains("00:00 UTC", ignoreCase = true)
            }

            // Record into MediaJobDao so ImageStudioScreen feed shows it seamlessly
            withContext(Dispatchers.IO) {
                mediaJobDao.markCompleted(
                    id = jobId,
                    outputPath = finalLocalPath,
                    thumbnailPath = finalLocalPath,
                    modelUsed = "${out.modelId} ($${String.format(java.util.Locale.US, "%.2f", out.estimatedCostUsd)})$dimsSuffix$latencySuffix$polishBadge$fusedSuffix",
                    message = out.blueprint?.directorPlan ?: "Carbon Fusion Image Complete"
                )
            }

            // Persist version into active or new CarbonImageProject
            val versionId = UUID.randomUUID().toString()
            val proj = repository.projectStore.createOrAppendVersion(
                projectId = _uiState.value.activeProjectId,
                title = prompt.take(56),
                aspectRatio = aspectRatio,
                version = CarbonImageVersion(
                    versionId = versionId,
                    label = "v1",
                    prompt = prompt,
                    provider = out.provider,
                    modelId = out.modelId,
                    localImagePath = finalLocalPath,
                    svgFilePath = primary.svgPath,
                    mimeType = primary.mimeType,
                    estimatedCostUsd = out.estimatedCostUsd
                )
            )
            _uiState.update {
                it.copy(
                    isGenerating = false,
                    activeProjectId = proj.projectId,
                    latestWarnings = out.requirementWarnings,
                    neuronsQuotaFallbackBanner = neuronsWarning,
                    candidatesByJobId = if (out.parallelCandidates.isNotEmpty()) {
                        it.candidatesByJobId + (jobId to out.parallelCandidates)
                    } else {
                        it.candidatesByJobId
                    },
                    fusedSummaryByJobId = if (out.fusedEngineSummary.isNotBlank()) {
                        it.fusedSummaryByJobId + (jobId to out.fusedEngineSummary)
                    } else {
                        it.fusedSummaryByJobId
                    },
                    statusBanner = "Generated via ${out.modelId}$dimsSuffix$latencySuffix$fusedSuffix ($${String.format(java.util.Locale.US, "%.2f", out.estimatedCostUsd)})."
                )
            }

            // Automated Vision QA evaluation (auto-retry disabled in NORMAL/AUTO; max 1 retry strictly in EXTREME_SUPER_POWERFUL)
            evaluateAndOptionallyRefine(
                jobId = jobId,
                projectId = proj.projectId,
                versionId = versionId,
                prompt = prompt,
                aspectRatio = aspectRatio,
                artifactFile = polishOutcome.file,
                isSvg = primary.isSvg,
                isTier0Free = out.tier == "tier_0_free",
                attempt = 0
            )
        }.onFailure { err ->
            val errMsg = err.localizedMessage ?: "Carbon Image generation failed."
            val isNeuronsCap = errMsg.contains("CLOUDFLARE_NEURONS_EXHAUSTED", ignoreCase = true) ||
                errMsg.contains("Neurons", ignoreCase = true) && errMsg.contains("00:00 UTC", ignoreCase = true)
            withContext(Dispatchers.IO) {
                mediaJobDao.markFailed(jobId, "Failed", errMsg)
            }
            _uiState.update {
                it.copy(
                    isGenerating = false,
                    statusBanner = null,
                    neuronsQuotaFallbackBanner = if (isNeuronsCap) {
                        "Cloudflare daily 10,000 Neurons free quota reached (resets at 00:00 UTC). Switched to Pollinations/BYOK fallback."
                    } else {
                        it.neuronsQuotaFallbackBanner
                    },
                    errorBanner = errMsg
                )
            }
        }
    }

    private suspend fun evaluateAndOptionallyRefine(
        jobId: String,
        projectId: String,
        versionId: String,
        prompt: String,
        aspectRatio: String,
        artifactFile: File,
        isSvg: Boolean,
        isTier0Free: Boolean,
        attempt: Int
    ) {
        val svgText = if (isSvg && artifactFile.exists()) runCatching { artifactFile.readText() }.getOrNull() else null
        val st = _uiState.value
        val qaRes = repository.evaluateImage(
            originalPrompt = prompt,
            imageFile = artifactFile,
            exactText = st.exactText.ifBlank { null },
            expectTransparent = st.transparentBg,
            svgText = svgText
        )
        qaRes.onSuccess { qa ->
            repository.projectStore.attachQaToVersion(projectId, versionId, qa.overallScore, qa.summary)
            _uiState.update { cur ->
                cur.copy(latestQaByJobId = cur.latestQaByJobId + (jobId to qa))
            }
            val allowRetryForTier = st.carbonThinkingTier.toThinkingLevelOption() == ThinkingLevelOption.EXTREME_SUPER_POWERFUL
            // Disabled in NORMAL/AUTO; strict max 1 auto-correction ONLY in EXTREME_SUPER_POWERFUL
            if (allowRetryForTier && isTier0Free && attempt < 1 && qa.overallScore < 72 && !qa.surgicalCorrectionPrompt.isNullOrBlank()) {
                val refinedRes = repository.generateImage(
                    prompt = "${prompt}. ${qa.surgicalCorrectionPrompt}",
                    thinkingMode = st.visualThinkingMode,
                    routingMode = CarbonImageRoutingMode.CF_FLUX2_KLEIN,
                    aspectRatio = aspectRatio,
                    resolution = "1K",
                    outputFormat = "png",
                    background = "opaque",
                    numberOfImages = 1
                )
                refinedRes.getOrNull()?.savedArtifacts?.firstOrNull()?.let { fixed ->
                    val fixedFile = File(fixed.localPath)
                    withContext(Dispatchers.IO) {
                        mediaJobDao.markCompleted(
                            id = jobId,
                            outputPath = fixed.localPath,
                            thumbnailPath = fixed.localPath,
                            modelUsed = "FLUX.2 Auto-Refined #${attempt + 1} ($0.00)",
                            message = "Vision QA Auto-Corrected (${qa.overallScore}/100): ${qa.summary}"
                        )
                    }
                    repository.projectStore.createOrAppendVersion(
                        projectId = projectId,
                        title = prompt.take(56),
                        aspectRatio = aspectRatio,
                        version = CarbonImageVersion(
                            versionId = UUID.randomUUID().toString(),
                            label = "fix",
                            prompt = "${prompt}. ${qa.surgicalCorrectionPrompt}",
                            provider = "cloudflare_flux",
                            modelId = "@cf/black-forest-labs/flux-2-klein-4b",
                            localImagePath = fixed.localPath,
                            mimeType = fixed.mimeType,
                            estimatedCostUsd = 0.0
                        )
                    )
                    evaluateAndOptionallyRefine(
                        jobId = jobId,
                        projectId = projectId,
                        versionId = versionId,
                        prompt = prompt,
                        aspectRatio = aspectRatio,
                        artifactFile = fixedFile,
                        isSvg = false,
                        isTier0Free = true,
                        attempt = attempt + 1
                    )
                }
            }
        }
    }

    fun triggerQuickEdit(
        job: MediaJobEntity,
        operation: String,
        editPrompt: String,
        maskFile: File? = null
    ) {
        val basePath = job.outputFilePath ?: return
        val baseFile = File(basePath)
        if (!baseFile.exists()) return
        val st = _uiState.value
        val configuredProviders = st.providersSnapshot?.providers
            ?.filter { it.configured }
            ?.map { it.provider }
            ?.toSet()
            .orEmpty()
        val provider = when (operation) {
            "bg_remove" -> when {
                "recraft" in configuredProviders -> "recraft"
                "openai_gpt_image" in configuredProviders -> "openai_gpt_image"
                else -> "cloudflare_flux"
            }
            "upscale" -> when {
                "flux_bfl" in configuredProviders -> "flux_bfl"
                "ideogram_4_6" in configuredProviders -> "ideogram_4_6"
                else -> "cloudflare_flux"
            }
            "layer_decompose" -> {
                if ("ideogram_4_6" in configuredProviders) {
                    "ideogram_4_6"
                } else {
                    _uiState.update {
                        it.copy(
                            errorBanner = "Layer decomposition requires Ideogram 4.6 (IDEOGRAM_API_KEY) configured on the Smart Gateway."
                        )
                    }
                    return
                }
            }
            "vectorize" -> {
                if (st.providersSnapshot != null && "recraft" !in configuredProviders) {
                    _uiState.update {
                        it.copy(
                            errorBanner = "SVG vectorization requires Recraft V4.1 (RECRAFT_API_TOKEN) configured on the Smart Gateway."
                        )
                    }
                    return
                }
                "recraft"
            }
            else -> st.routingMode.wireName.takeIf { it != "auto" && !it.startsWith("cf_") } ?: "cloudflare_flux"
        }
        if (provider != "cloudflare_flux") {
            _uiState.update {
                it.copy(
                    pendingPaidApproval = PendingImagePaidApproval(
                        prompt = editPrompt,
                        provider = provider,
                        modelId = provider,
                        estimatedCostUsd = if (operation == "vectorize") 0.08 else 0.12,
                        billingNotes = "Paid image operation '$operation' via $provider.",
                        retentionWarning = null,
                        operation = operation,
                        baseImageFile = baseFile,
                        maskImageFile = maskFile
                    )
                )
            }
            return
        }
        scope.launch {
            executeEdit(
                prompt = editPrompt,
                operation = operation,
                providerOverride = provider,
                aspectRatio = job.aspectRatio,
                baseImageFile = baseFile,
                maskImageFile = maskFile,
                confirmPaid = false,
                maxCostUsd = null
            )
        }
    }

    private suspend fun executeEdit(
        prompt: String,
        operation: String,
        providerOverride: String? = null,
        aspectRatio: String,
        baseImageFile: File,
        maskImageFile: File?,
        confirmPaid: Boolean,
        maxCostUsd: Double?
    ) {
        val st = _uiState.value
        _uiState.update { it.copy(isGenerating = true, statusBanner = "Running $operation...") }
        val jobId = UUID.randomUUID().toString()
        withContext(Dispatchers.IO) {
            mediaJobDao.upsertJob(
                MediaJobEntity(
                    id = jobId,
                    mediaType = "IMAGE",
                    engineMode = LuminaApexXEngine.ENGINE_ID,
                    prompt = "$operation: $prompt",
                    stylePreset = operation,
                    aspectRatio = aspectRatio,
                    status = "GENERATING_FRAMES",
                    statusMessage = "Carbon Fusion $operation...",
                    progressPercent = 50,
                    createdAtEpochMs = System.currentTimeMillis()
                )
            )
        }
        val res = repository.editImage(
            prompt = prompt,
            operation = operation,
            provider = providerOverride,
            routingMode = st.routingMode,
            baseImageFile = baseImageFile,
            maskImageFile = maskImageFile,
            outputFormat = if (operation == "vectorize") "svg" else st.outputFormat,
            resolution = st.resolutionTier,
            background = if (operation == "bg_remove" || st.transparentBg) "transparent" else "opaque",
            confirmPaidRender = confirmPaid,
            maxApprovedCostUsd = maxCostUsd
        )
        res.onSuccess { out ->
            val primary = out.savedArtifacts.firstOrNull()
            if (primary != null) {
                withContext(Dispatchers.IO) {
                    mediaJobDao.markCompleted(
                        id = jobId,
                        outputPath = primary.localPath,
                        thumbnailPath = primary.localPath,
                        modelUsed = "${out.modelId} ($operation)",
                        message = "Carbon Fusion $operation Complete"
                    )
                }
                repository.projectStore.createOrAppendVersion(
                    projectId = _uiState.value.activeProjectId,
                    title = prompt.take(48),
                    aspectRatio = aspectRatio,
                    version = CarbonImageVersion(
                        versionId = UUID.randomUUID().toString(),
                        label = operation,
                        prompt = prompt,
                        provider = out.provider,
                        modelId = out.modelId,
                        localImagePath = primary.localPath,
                        svgFilePath = primary.svgPath,
                        mimeType = primary.mimeType,
                        estimatedCostUsd = out.estimatedCostUsd
                    )
                )
            }
            _uiState.update { it.copy(isGenerating = false, statusBanner = "$operation finished cleanly.") }
        }.onFailure { err ->
            withContext(Dispatchers.IO) { mediaJobDao.markFailed(jobId, "Failed", err.localizedMessage ?: "$operation failed") }
            _uiState.update { it.copy(isGenerating = false, errorBanner = err.localizedMessage ?: "$operation failed.") }
        }
    }

    fun applyCanvasTextOverlay(job: MediaJobEntity, exactText: String) {
        val path = job.outputFilePath ?: return
        scope.launch(Dispatchers.IO) {
            val overlaid = repository.renderCrispTextOverlayBitmap(File(path), exactText)
            if (overlaid != null) {
                val newId = UUID.randomUUID().toString()
                mediaJobDao.upsertJob(
                    MediaJobEntity(
                        id = newId,
                        mediaType = "IMAGE",
                        engineMode = LuminaApexXEngine.ENGINE_ID,
                        prompt = "${job.prompt} [Canvas Typography: \"$exactText\"]",
                        stylePreset = "Canvas Text",
                        aspectRatio = job.aspectRatio,
                        status = "COMPLETED",
                        statusMessage = "Crisp Android Canvas Typography Overlay Applied",
                        progressPercent = 100,
                        outputFilePath = overlaid.absolutePath,
                        thumbnailPath = overlaid.absolutePath,
                        modelUsed = "Canvas Typography Fix ($0.00)",
                        createdAtEpochMs = System.currentTimeMillis()
                    )
                )
                withContext(Dispatchers.Main) {
                    _uiState.update { it.copy(statusBanner = "Applied sharp Canvas typography overlay cleanly.") }
                }
            }
        }
    }

    fun saveAsSubjectSheet(job: MediaJobEntity) {
        val path = job.outputFilePath ?: return
        val subjectId = "subj_${UUID.randomUUID().toString().take(8)}"
        val bp = _uiState.value.latestBlueprint
        val sheet = CarbonSubjectSheet(
            subjectId = subjectId,
            name = job.prompt.take(28).ifBlank { "Character Sheet" },
            primaryImagePath = path,
            description = job.prompt.take(120)
        )
        repository.projectStore.saveSubjectSheet(sheet)
        omniVaultStore?.upsertSubject(
            SubjectContinuityRecord(
                subjectId = subjectId,
                name = sheet.name,
                localImagePath = path,
                paletteHex = bp?.materials?.joinToString(",")?.take(48)?.ifBlank { "#1A73E8,#0F172A" } ?: "#1A73E8,#0F172A",
                lightingRig = bp?.lightingRig?.ifBlank { "Volumetric key light with crisp rim separation" } ?: "Volumetric key light with crisp rim separation",
                description = sheet.description
            )
        )
        _uiState.update { it.copy(statusBanner = "Saved Subject Sheet '${sheet.name}' (synced across LUMINA Image & CHRONOS Video).") }
    }

    fun buildL7VideoHandoff(job: MediaJobEntity): Pair<String, String> {
        val path = job.outputFilePath.orEmpty()
        val bp = _uiState.value.latestBlueprint
        val lighting = bp?.lightingRig?.takeIf { it.isNotBlank() }
        val basePrompt = job.prompt.trim()
        val handoffPrompt = if (lighting != null) {
            "L7 Omni-Fusion continuity animation — preserve subject & lighting ($lighting): $basePrompt"
        } else {
            basePrompt
        }
        if (path.isNotBlank()) {
            omniVaultStore?.upsertSubject(
                SubjectContinuityRecord(
                    subjectId = "l7_${job.id.take(8)}",
                    name = basePrompt.take(28).ifBlank { "L7 Keyframe" },
                    localImagePath = path,
                    paletteHex = "#1A73E8,#0F172A,#F8FAFC",
                    lightingRig = lighting ?: "Match source keyframe lighting",
                    description = basePrompt.take(120)
                )
            )
        }
        return handoffPrompt to path
    }

    private fun findCostForChoice(
        routingMode: CarbonImageRoutingMode,
        recommendedProvider: String?,
        matrix: List<CarbonImageCostEstimate>
    ): CarbonImageCostEstimate? {
        val targetProvider = when (routingMode) {
            CarbonImageRoutingMode.GPT_IMAGE_2_6 -> "openai_gpt_image"
            CarbonImageRoutingMode.NANO_BANANA_3 -> "nano_banana_3"
            CarbonImageRoutingMode.IDEOGRAM_4_6 -> "ideogram_4_6"
            CarbonImageRoutingMode.FLUX_3_1 -> "flux_bfl"
            CarbonImageRoutingMode.RECRAFT_V4_1 -> "recraft"
            CarbonImageRoutingMode.META_MUSE_IMAGE_2 -> "meta_muse_image"
            CarbonImageRoutingMode.KLING_IMAGE_4 -> "kling_image"
            CarbonImageRoutingMode.CF_FLUX_SCHNELL,
            CarbonImageRoutingMode.CF_FLUX2_KLEIN,
            CarbonImageRoutingMode.CF_FLUX2_DEV,
            CarbonImageRoutingMode.CF_LUCID_ORIGIN,
            CarbonImageRoutingMode.PARALLEL_COMPARE -> "cloudflare_flux"
            CarbonImageRoutingMode.AUTO -> recommendedProvider ?: "cloudflare_flux"
        }
        return matrix.firstOrNull { it.provider == targetProvider }
    }
}
