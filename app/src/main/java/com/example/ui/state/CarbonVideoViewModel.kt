package com.example.ui.state

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.example.data.models.ThinkingLevelOption
import com.example.database.MediaJobDao
import com.example.database.MediaJobEntity
import com.example.database.StudioDraftEntity
import com.example.database.StudioPresetPackEntity
import com.example.database.StudioVaultRepository
import com.example.database.VideoHistoryDao
import com.example.database.VideoHistoryEntity
import com.example.di.AppContainer
import com.example.media.ChronosVideoWorker
import com.example.media.MediaExportHelper
import com.example.multimodal.video.AlignedCaptionSegment
import com.example.multimodal.video.BeatAnalysisResult
import com.example.multimodal.video.BeatSyncAutoCutEngine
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
import com.example.multimodal.video.FoleyAndBgmEngine
import com.example.multimodal.video.KaraokeCaptionAligner
import com.example.multimodal.video.MediaFrameExtractorCompat
import com.example.multimodal.video.SfxGenerationResult
import com.example.multimodal.video.VideoExportProfile
import com.example.fusion.CarbonThinkingTier
import com.example.fusion.CarbonThinkingTrace
import com.sandyos.studio.core.AspectRatioPreset
import com.sandyos.studio.core.AudioMixSettings
import com.sandyos.studio.core.CameraMotion
import com.sandyos.studio.core.ChapteredVideoPipeline
import com.sandyos.studio.core.CharacterDNA
import com.sandyos.studio.core.ChronosVfxConfig
import com.sandyos.studio.core.CinemaLutPreset
import com.sandyos.studio.core.DeviceCapabilityTier
import com.sandyos.studio.core.HardwareTier
import com.sandyos.studio.core.LottieOverlayChoice
import com.sandyos.studio.core.ProjectDNA
import com.sandyos.studio.core.RenderMode
import com.example.fusion.ExecutionTraceSummary
import com.example.fusion.UnifiedDropdownSlot
import com.example.fusion.UnifiedStudioDropdown
import com.sandyos.studio.core.SceneSpec
import com.sandyos.studio.core.SfxCue
import com.sandyos.studio.core.SubtitleWatermarkConfig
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
import org.json.JSONArray
import org.json.JSONObject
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
    val cancellingJobId: String? = null,
    val storyboardScenes: List<SceneSpec> = emptyList(),
    val audioMixSettings: AudioMixSettings = AudioMixSettings(),
    val subtitleWatermarkConfig: SubtitleWatermarkConfig = SubtitleWatermarkConfig(),
    val lottieOverlayChoice: LottieOverlayChoice = LottieOverlayChoice.NONE,
    val videoExportProfile: VideoExportProfile = VideoExportProfile(),
    val beatAnalysis: BeatAnalysisResult? = null,
    val alignedCaptions: List<AlignedCaptionSegment> = emptyList(),
    val lastFoleyResult: SfxGenerationResult? = null,
    val isFoleyGenerating: Boolean = false,
    val isAnalyzingBeats: Boolean = false,
    val isAligningCaptions: Boolean = false,
    val isRerenderingSceneIdx: Int? = null,
    val pendingDraftBanner: StudioDraftEntity? = null,
    val presetPacks: List<StudioPresetPackEntity> = emptyList(),
    val isLowRamDevice: Boolean = false,
    val selectedSlotId: String = "chronos_supermix",
    val freeOnlyMode: Boolean = false,
    val videoSixSlotDropdown: UnifiedStudioDropdown = UnifiedStudioDropdown.defaultVideoFreeDropdown(),
    val rescueBanner: String? = null,
    val latestExecutionTrace: ExecutionTraceSummary? = null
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
    private val videoHistoryDao: VideoHistoryDao?,
    private val studioVaultRepository: StudioVaultRepository? = runCatching {
        AppContainer.getInstance(context).studioVaultRepository
    }.getOrNull()
) {
    private val prefs = context.getSharedPreferences("carbon_video_prefs", Context.MODE_PRIVATE)
    private val initialFreeCinemaEnabled = prefs.getBoolean("free_cinema_engine_enabled", false)
    private val detectedLowRam = runCatching {
        DeviceCapabilityTier.detectProfile(context).tier == HardwareTier.ENTRY_LOW_RAM
    }.getOrDefault(false)
    private val _uiState = MutableStateFlow(
        CarbonVideoUiState(
            selectedProviderMode = if (initialFreeCinemaEnabled) CarbonVideoUiState.PROVIDER_FREE_STORYBOARD else CarbonVideoUiState.PROVIDER_AUTO,
            freeCinemaEngineEnabled = initialFreeCinemaEnabled,
            carbonThinkingTier = CarbonThinkingTier.fromWire(prefs.getString("carbon_thinking_tier", null)),
            isLowRamDevice = detectedLowRam,
            videoExportProfile = VideoExportProfile(lowRamAutoCapped = detectedLowRam),
            selectedSlotId = prefs.getString("selected_slot_id", "chronos_supermix") ?: "chronos_supermix",
            freeOnlyMode = prefs.getBoolean("free_only_mode", initialFreeCinemaEnabled)
        )
    )
    val uiState: StateFlow<CarbonVideoUiState> = _uiState.asStateFlow()
    val carbonJobs: StateFlow<List<CarbonVideoJob>> = repository.jobStore.jobsFlow

    private val activePolls = mutableMapOf<String, Job>()

    init {
        initializeStudioVault()
    }

    private fun initializeStudioVault() {
        val vault = studioVaultRepository ?: return
        scope.launch(Dispatchers.IO) {
            runCatching { vault.ensureSeededPresetPacks() }
            runCatching {
                val draft = vault.loadLatestDraft(StudioVaultRepository.STUDIO_VIDEO)
                if (draft != null && draft.prompt.isNotBlank()) {
                    _uiState.update { it.copy(pendingDraftBanner = draft) }
                }
            }
            launch {
                vault.presetPackDao.observeAll().collect { packs ->
                    _uiState.update { it.copy(presetPacks = packs) }
                }
            }
        }
    }

    fun syncLiveQuota() {
        scope.launch {
            repository.fetchQuota()
        }
    }

    fun saveDraftSnapshot(
        prompt: String,
        aspectRatio: String,
        durationSec: Int,
        resolutionTier: String,
        cameraMotion: CameraMotion
    ) {
        val vault = studioVaultRepository ?: return
        val st = _uiState.value
        if (prompt.isBlank() && st.storyboardScenes.isEmpty()) return
        val cfg = JSONObject().apply {
            put("aspect_ratio", aspectRatio)
            put("duration_sec", durationSec)
            put("resolution_tier", resolutionTier)
            put("camera_motion", cameraMotion.wireName)
            put("audio_mix", st.audioMixSettings.toJson())
            put("subtitle_config", st.subtitleWatermarkConfig.toJson())
            put("lottie_overlay", st.lottieOverlayChoice.wireId)
            put("export_aspect", st.videoExportProfile.aspectRatio)
            put("export_fps", st.videoExportProfile.fps)
            put("export_bitrate", st.videoExportProfile.bitrateTier.name)
            put("export_hdr", st.videoExportProfile.hdrMode)
            put("scenes", JSONArray().apply { st.storyboardScenes.forEach { put(it.toJson()) } })
        }.toString()
        scope.launch(Dispatchers.IO) {
            runCatching { vault.saveLatestDraft(StudioVaultRepository.STUDIO_VIDEO, prompt, cfg) }
        }
    }

    fun consumePendingDraft(): Pair<String, JSONObject?>? {
        val draft = _uiState.value.pendingDraftBanner ?: return null
        val cfg = runCatching { JSONObject(draft.configJson) }.getOrNull()
        cfg?.let { obj ->
            val sceneArr = obj.optJSONArray("scenes")
            val parsedScenes = buildList {
                if (sceneArr != null) {
                    for (i in 0 until sceneArr.length()) {
                        sceneArr.optJSONObject(i)?.let { add(SceneSpec.fromJson(it)) }
                    }
                }
            }
            val bitrateTier = com.example.multimodal.video.VideoBitrateTier.entries.firstOrNull {
                it.name == obj.optString("export_bitrate")
            } ?: com.example.multimodal.video.VideoBitrateTier.MEDIUM
            _uiState.update { st ->
                st.copy(
                    audioMixSettings = AudioMixSettings.fromJson(obj.optJSONObject("audio_mix")),
                    subtitleWatermarkConfig = SubtitleWatermarkConfig.fromJson(obj.optJSONObject("subtitle_config")),
                    lottieOverlayChoice = LottieOverlayChoice.fromWire(obj.optString("lottie_overlay")),
                    videoExportProfile = st.videoExportProfile.copy(
                        aspectRatio = obj.optString("export_aspect", st.videoExportProfile.aspectRatio),
                        fps = obj.optInt("export_fps", st.videoExportProfile.fps).coerceIn(24, 60),
                        bitrateTier = bitrateTier,
                        hdrMode = obj.optBoolean("export_hdr", false)
                    ),
                    storyboardScenes = parsedScenes,
                    pendingDraftBanner = null,
                    statusNotice = "Resumed saved Video Studio draft."
                )
            }
        } ?: _uiState.update { it.copy(pendingDraftBanner = null) }
        return draft.prompt to cfg
    }

    fun discardPendingDraft() {
        _uiState.update { it.copy(pendingDraftBanner = null) }
        val vault = studioVaultRepository ?: return
        scope.launch(Dispatchers.IO) {
            runCatching { vault.clearLatestDraft(StudioVaultRepository.STUDIO_VIDEO) }
        }
    }

    fun clearDraftAfterSubmit() {
        _uiState.update { it.copy(pendingDraftBanner = null) }
        val vault = studioVaultRepository ?: return
        scope.launch(Dispatchers.IO) {
            runCatching { vault.clearLatestDraft(StudioVaultRepository.STUDIO_VIDEO) }
        }
    }

    fun saveCurrentAsPresetPack(
        name: String,
        category: String,
        description: String,
        currentPromptPrefix: String,
        currentCameraMotion: CameraMotion,
        currentLut: CinemaLutPreset
    ) {
        val vault = studioVaultRepository ?: return
        val pack = StudioPresetPackEntity(
            id = "user_${UUID.randomUUID().toString().take(8)}",
            name = name,
            category = category,
            description = description,
            promptPrefix = currentPromptPrefix,
            negativePrompt = "",
            brandHexCsv = _uiState.value.subtitleWatermarkConfig.highlightColorHex,
            lutPreset = currentLut.name,
            cameraRig = currentCameraMotion.name,
            characterSeedNote = "",
            isBuiltIn = false,
            createdAtEpochMs = System.currentTimeMillis()
        )
        scope.launch(Dispatchers.IO) {
            runCatching { vault.savePresetPack(pack) }
            withContext(Dispatchers.Main) {
                _uiState.update { it.copy(statusNotice = "Saved Shared Preset Pack '$name'.") }
            }
        }
    }

    fun deletePresetPack(id: String) {
        val vault = studioVaultRepository ?: return
        scope.launch(Dispatchers.IO) { runCatching { vault.deleteUserPresetPack(id) } }
    }

    suspend fun exportPresetPacksJson(): String = withContext(Dispatchers.IO) {
        studioVaultRepository?.exportPresetPacksJson() ?: "{}"
    }

    fun importPresetPacksJson(rawJson: String) {
        val vault = studioVaultRepository ?: return
        scope.launch(Dispatchers.IO) {
            val count = runCatching { vault.importPresetPacksJson(rawJson) }.getOrDefault(0)
            withContext(Dispatchers.Main) {
                _uiState.update { it.copy(statusNotice = "Imported $count preset pack(s).") }
            }
        }
    }

    fun ensureStoryboardInitialized(
        prompt: String,
        totalSec: Int,
        cameraMotion: CameraMotion,
        sfxCue: SfxCue,
        stillUri: String?,
        depthUri: String?
    ): List<SceneSpec> {
        val current = _uiState.value.storyboardScenes
        if (current.isNotEmpty()) return current
        val planShots = _uiState.value.activePlan?.blueprint?.shots.orEmpty()
        val voiceId = _uiState.value.audioMixSettings.speakerVoiceId
        val created = if (planShots.isNotEmpty()) {
            planShots.mapIndexed { idx, s ->
                SceneSpec(
                    orderIndex = idx,
                    prompt = s.subjectAction.ifBlank { prompt.ifBlank { "Cinematic Scene ${idx + 1}" } },
                    durationSec = s.durationSec.coerceIn(2, 30),
                    cameraMotion = CameraMotion.fromWire(s.cameraMovement),
                    narrationText = s.dialogueWithSpeaker,
                    subtitleText = s.dialogueWithSpeaker,
                    sfxCue = sfxCue,
                    stillImageUri = if (idx == 0) stillUri else null,
                    depthMapUri = if (idx == 0) depthUri else null,
                    transitionShader = com.example.multimodal.video.TransitionShaderType.fromWire(s.transitionToNext).wireId,
                    transitionDurationSec = s.transitionDurationSec,
                    speedFactor = s.speedFactor,
                    speakerVoiceId = voiceId
                )
            }
        } else {
            val clean = prompt.trim().ifBlank { "Dramatic cinematic sequence with volumetric lighting" }
            val parts = clean.split(Regex("""\.\s+|;\s+|\n+""")).map { it.trim() }.filter { it.isNotEmpty() }
            val count = (totalSec / 8).coerceIn(2, 8)
            val perDur = (totalSec / count).coerceIn(2, 30)
            List(count) { idx ->
                val text = parts.getOrElse(idx) { clean }
                SceneSpec(
                    orderIndex = idx,
                    prompt = text,
                    durationSec = perDur,
                    cameraMotion = cameraMotion,
                    narrationText = text.take(160),
                    subtitleText = text.take(96),
                    sfxCue = sfxCue,
                    stillImageUri = if (idx == 0) stillUri else null,
                    depthMapUri = if (idx == 0) depthUri else null,
                    speakerVoiceId = voiceId
                )
            }
        }
        _uiState.update { it.copy(storyboardScenes = created) }
        return created
    }

    fun updateStoryboardScene(index: Int, updated: SceneSpec) {
        _uiState.update { st ->
            if (index !in st.storyboardScenes.indices) return@update st
            val next = st.storyboardScenes.toMutableList()
            next[index] = updated.copy(orderIndex = index)
            st.copy(storyboardScenes = next)
        }
    }

    fun reorderStoryboardScene(fromIndex: Int, toIndex: Int) {
        _uiState.update { st ->
            if (fromIndex !in st.storyboardScenes.indices || toIndex !in st.storyboardScenes.indices || fromIndex == toIndex) {
                return@update st
            }
            val list = st.storyboardScenes.toMutableList()
            val item = list.removeAt(fromIndex)
            list.add(toIndex, item)
            val normalized = list.mapIndexed { idx, s -> s.copy(orderIndex = idx) }
            st.copy(storyboardScenes = normalized)
        }
    }

    fun addStoryboardScene() {
        _uiState.update { st ->
            val nextIdx = st.storyboardScenes.size
            val last = st.storyboardScenes.lastOrNull()
            val newScene = SceneSpec(
                orderIndex = nextIdx,
                prompt = last?.prompt ?: "Continue cinematic shot",
                durationSec = 6,
                cameraMotion = last?.cameraMotion ?: CameraMotion.DOLLY_IN,
                speakerVoiceId = st.audioMixSettings.speakerVoiceId
            )
            st.copy(storyboardScenes = st.storyboardScenes + newScene)
        }
    }

    fun removeStoryboardScene(index: Int) {
        _uiState.update { st ->
            if (st.storyboardScenes.size <= 1 || index !in st.storyboardScenes.indices) return@update st
            val list = st.storyboardScenes.filterIndexed { i, _ -> i != index }
                .mapIndexed { idx, s -> s.copy(orderIndex = idx) }
            st.copy(storyboardScenes = list)
        }
    }

    fun clearStoryboard() {
        _uiState.update { it.copy(storyboardScenes = emptyList(), alignedCaptions = emptyList()) }
    }

    fun updateAudioMix(settings: AudioMixSettings) {
        _uiState.update { it.copy(audioMixSettings = settings) }
    }

    fun generateFoleyOrBgm(mode: String, prompt: String, durationSec: Int = 6) {
        val clean = prompt.trim()
        if (clean.isEmpty() || _uiState.value.isFoleyGenerating) return
        scope.launch {
            _uiState.update { it.copy(isFoleyGenerating = true, errorBanner = null) }
            val res = FoleyAndBgmEngine.generateOrFetchStem(
                context = context,
                repository = repository,
                prompt = clean,
                mode = mode,
                durationSec = durationSec.coerceIn(3, 20),
                bpm = _uiState.value.beatAnalysis?.estimatedBpm ?: 116
            )
            res.onSuccess { stem ->
                _uiState.update {
                    it.copy(
                        isFoleyGenerating = false,
                        lastFoleyResult = stem,
                        statusNotice = "${stem.mode.uppercase()} stem ready (${"%.1f".format(stem.integratedLufs)} LUFS • ${stem.source})."
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isFoleyGenerating = false, errorBanner = err.localizedMessage ?: "Audio stem synthesis failed.")
                }
            }
        }
    }

    fun runBeatSyncAnalysis(audioUri: Uri) {
        if (_uiState.value.isAnalyzingBeats) return
        scope.launch {
            _uiState.update { it.copy(isAnalyzingBeats = true, errorBanner = null) }
            val res = BeatSyncAutoCutEngine.analyzeAudioUri(context, audioUri)
            res.onSuccess { analysis ->
                _uiState.update {
                    it.copy(
                        isAnalyzingBeats = false,
                        beatAnalysis = analysis,
                        statusNotice = "Detected ${analysis.estimatedBpm} BPM (${analysis.beatTimestampsMs.size} beats)."
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isAnalyzingBeats = false, errorBanner = err.localizedMessage ?: "Beat analysis failed.")
                }
            }
        }
    }

    fun snapStoryboardToBeats(defaultPrompt: String, defaultCam: CameraMotion, defaultCue: SfxCue) {
        val analysis = _uiState.value.beatAnalysis ?: return
        val existing = ensureStoryboardInitialized(
            prompt = defaultPrompt,
            totalSec = (analysis.durationMs / 1_000L).toInt().coerceIn(8, 60),
            cameraMotion = defaultCam,
            sfxCue = defaultCue,
            stillUri = _uiState.value.references.firstOrNull { it.type == CarbonReferenceType.IMAGE }?.localUri,
            depthUri = null
        )
        val snapped = BeatSyncAutoCutEngine.snapScenesToBeats(existing, analysis, beatsPerCut = 4)
        _uiState.update {
            it.copy(
                storyboardScenes = snapped,
                statusNotice = "Snapped ${snapped.size} scenes cleanly to ${analysis.estimatedBpm} BPM grid."
            )
        }
    }

    fun updateSubtitleConfig(config: SubtitleWatermarkConfig) {
        _uiState.update { it.copy(subtitleWatermarkConfig = config) }
    }

    fun runKaraokeCaptionAlign(fallbackPrompt: String) {
        if (_uiState.value.isAligningCaptions) return
        scope.launch {
            _uiState.update { it.copy(isAligningCaptions = true, errorBanner = null) }
            val scenes = _uiState.value.storyboardScenes.ifEmpty {
                listOf(SceneSpec(orderIndex = 0, prompt = fallbackPrompt.ifBlank { "Cinematic Scene" }, narrationText = fallbackPrompt, subtitleText = fallbackPrompt))
            }
            val segments = mutableListOf<AlignedCaptionSegment>()
            var cursorMs = 0L
            for (scene in scenes) {
                val durMs = ((scene.durationSec.coerceIn(1, 120) * 1_000L) / scene.speedFactor.coerceIn(0.25f, 4.0f)).toLong().coerceAtLeast(400L)
                val captionText = scene.subtitleText.ifBlank { scene.narrationText.ifBlank { scene.prompt } }.trim()
                val seg = KaraokeCaptionAligner.alignSegment(
                    repository = repository,
                    transcript = captionText,
                    audioFile = null,
                    startMs = cursorMs,
                    durationMs = durMs,
                    languageTag = scene.narrationLanguage
                )
                segments.add(seg)
                cursorMs += durMs
            }
            val totalWords = segments.sumOf { it.words.size }
            _uiState.update {
                it.copy(
                    isAligningCaptions = false,
                    alignedCaptions = segments,
                    statusNotice = "Synced $totalWords word-level Karaoke caption timings."
                )
            }
        }
    }

    fun selectLottieOverlay(choice: LottieOverlayChoice) {
        _uiState.update { it.copy(lottieOverlayChoice = choice) }
    }

    fun updateVideoExportProfile(profile: VideoExportProfile) {
        val cappedFps = if (_uiState.value.isLowRamDevice) profile.fps.coerceAtMost(30) else profile.fps
        _uiState.update {
            it.copy(videoExportProfile = profile.copy(fps = cappedFps, lowRamAutoCapped = _uiState.value.isLowRamDevice))
        }
    }

    fun extractLastFrameAndAttachContinuity(mp4File: File) {
        scope.launch {
            val outPng = File(MediaExportHelper.imagesDir(context), "last_frame_${System.currentTimeMillis()}.png")
            val res = MediaFrameExtractorCompat.extractLastFrameToFile(context, mp4File, outPng)
            res.onSuccess { png ->
                addReferenceUri(Uri.fromFile(png), CarbonReferenceType.IMAGE, CarbonReferenceRole.FIRST_FRAME)
                _uiState.update {
                    it.copy(statusNotice = "Attached final frame (${png.name}) as Next-Scene First Frame!")
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(errorBanner = err.localizedMessage ?: "Failed to extract last frame.")
                }
            }
        }
    }

    fun rerenderSingleScene(
        sceneIndex: Int,
        promptTitle: String,
        resolution: String,
        vfxConfig: ChronosVfxConfig,
        renderMode: RenderMode,
        genre: ChronosGenre,
        characterSheets: List<CharacterDNA>
    ) {
        val scenes = _uiState.value.storyboardScenes
        if (sceneIndex !in scenes.indices || _uiState.value.isRerenderingSceneIdx != null) return
        val st = _uiState.value
        val projectDna = ProjectDNA(
            projectId = "rerender_${UUID.randomUUID().toString().take(8)}",
            title = promptTitle.ifBlank { scenes.first().prompt.take(48) },
            aspectRatio = AspectRatioPreset.fromLabel(st.videoExportProfile.aspectRatio),
            stylePreset = genre.name,
            characterSheets = characterSheets,
            vfxConfig = vfxConfig,
            renderMode = renderMode,
            scenes = scenes,
            audioMix = st.audioMixSettings,
            subtitleConfig = st.subtitleWatermarkConfig,
            lottieOverlay = st.lottieOverlayChoice,
            exportFps = st.videoExportProfile.fps,
            hdrExport = st.videoExportProfile.hdrMode,
            targetBitrateBps = st.videoExportProfile.bitrateTier.targetBps
        )
        val jobId = UUID.randomUUID().toString()
        scope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isRerenderingSceneIdx = sceneIndex, errorBanner = null) }
            mediaJobDao.upsertJob(
                MediaJobEntity(
                    id = jobId,
                    mediaType = "VIDEO",
                    engineMode = ChronosApexVEngine.ENGINE_ID,
                    prompt = projectDna.title,
                    stylePreset = resolution,
                    aspectRatio = st.videoExportProfile.aspectRatio,
                    durationSeconds = scenes.sumOf { it.durationSec }.coerceAtLeast(1),
                    status = "RENDERING_MP4",
                    statusMessage = "Re-rendering Scene #${sceneIndex + 1} & splicing...",
                    progressPercent = 12,
                    modelUsed = "Chronos Scene Splice ($0.00)"
                )
            )
            val res = ChapteredVideoPipeline.rerenderSingleSceneAndSplice(
                context = context,
                projectDna = projectDna,
                sceneIndex = sceneIndex,
                requestedResolution = resolution,
                repository = repository
            ) { pct, msg ->
                scope.launch(Dispatchers.IO) {
                    mediaJobDao.updateProgress(jobId, "RENDERING_MP4", msg, pct)
                }
            }
            res.onSuccess { out ->
                mediaJobDao.markCompleted(
                    id = jobId,
                    outputPath = out.outputMp4File.absolutePath,
                    thumbnailPath = null,
                    modelUsed = "Chronos Scene Splice ($0.00)",
                    message = "Spliced Scene #${sceneIndex + 1} losslessly (${out.durationSec}s)"
                )
                videoHistoryDao?.upsert(
                    VideoHistoryEntity(
                        id = jobId,
                        title = projectDna.title,
                        prompt = projectDna.title,
                        genre = genre.displayLabel,
                        aspectRatio = st.videoExportProfile.aspectRatio,
                        targetDurationMs = out.durationSec * 1_000L,
                        actualDurationMs = out.durationSec * 1_000L,
                        filePath = out.outputMp4File.absolutePath,
                        modelBadge = "Chronos Scene Splice ($0.00)",
                        chaptersCount = out.chaptersCompleted
                    )
                )
                _uiState.update {
                    it.copy(
                        isRerenderingSceneIdx = null,
                        statusNotice = "Scene #${sceneIndex + 1} spliced cleanly into ${out.outputMp4File.name}."
                    )
                }
            }.onFailure { err ->
                mediaJobDao.markFailed(jobId, "Failed", err.localizedMessage ?: "Single-scene splice failed.")
                _uiState.update {
                    it.copy(
                        isRerenderingSceneIdx = null,
                        errorBanner = err.localizedMessage ?: "Single-scene splice failed."
                    )
                }
            }
        }
    }

    fun exportVideoToMovies(mp4File: File, titleHint: String) {
        scope.launch(Dispatchers.IO) {
            val cleanBase = titleHint.replace(Regex("[^A-Za-z0-9_-]"), "_").take(24).ifBlank { "SandyStudio" }
            val res = MediaExportHelper.saveVideoFileToGallery(
                context = context,
                sourceFile = mp4File,
                displayName = "${cleanBase}_${System.currentTimeMillis()}.mp4"
            )
            res.onSuccess {
                _uiState.update { it.copy(statusNotice = "Saved MP4 to Movies/Sandy Gallery!") }
            }.onFailure { err ->
                _uiState.update { it.copy(errorBanner = err.localizedMessage ?: "Gallery export failed.") }
            }
        }
    }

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
            runCatching {
                AppContainer.getInstance(context).carbonFusionRepository.fetchCapabilityRegistry()
            }.getOrNull()?.onSuccess { reg ->
                reg.videoDropdown?.let { dd ->
                    _uiState.update { it.copy(videoSixSlotDropdown = dd) }
                }
            }
        }
    }

    fun selectUnifiedSlot(slot: UnifiedDropdownSlot) {
        val isFreeLocal = slot.isFree && slot.slotNumber != 1
        val providerMode = when {
            isFreeLocal -> CarbonVideoUiState.PROVIDER_FREE_STORYBOARD
            slot.slotNumber == 1 -> CarbonVideoUiState.PROVIDER_AUTO
            else -> slot.provider
        }
        prefs.edit()
            .putString("selected_slot_id", slot.slotId)
            .putBoolean("free_cinema_engine_enabled", isFreeLocal)
            .apply()
        _uiState.update {
            it.copy(
                selectedSlotId = slot.slotId,
                selectedProviderMode = providerMode,
                freeCinemaEngineEnabled = isFreeLocal,
                rescueBanner = null,
                errorBanner = null
            )
        }
    }

    fun setFreeOnlyMode(enabled: Boolean) {
        prefs.edit()
            .putBoolean("free_only_mode", enabled)
            .putBoolean("free_cinema_engine_enabled", enabled)
            .apply()
        _uiState.update {
            it.copy(
                freeOnlyMode = enabled,
                freeCinemaEngineEnabled = enabled,
                selectedProviderMode = if (enabled) CarbonVideoUiState.PROVIDER_FREE_STORYBOARD else CarbonVideoUiState.PROVIDER_AUTO,
                selectedSlotId = if (enabled) "chronos_cinema_1080p" else "chronos_supermix",
                errorBanner = null
            )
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
