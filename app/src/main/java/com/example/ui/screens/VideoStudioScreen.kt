package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.database.MediaJobDao
import com.example.database.VideoHistoryDao
import com.example.di.AppContainer
import com.example.fusion.CarbonThinkingTier
import com.example.media.ChronosVideoWorker
import com.example.multimodal.video.CarbonReferenceRole
import com.example.multimodal.video.CarbonReferenceType
import com.example.multimodal.video.CarbonVideoRepository
import com.example.multimodal.video.ChronosApexVEngine
import com.example.multimodal.video.ChronosGenre
import com.example.ui.components.BeatSyncDialog
import com.example.ui.components.CarbonCostApprovalDialog
import com.example.ui.components.CarbonInspectableTraceCard
import com.example.ui.components.CarbonJobActionStrip
import com.example.ui.components.CarbonReferenceTray
import com.example.ui.components.CarbonThinkingGlassCard
import com.example.ui.components.CinematicGenerationLoaderCard
import com.example.ui.components.ColorGradingAndLottieDialog
import com.example.ui.components.EnhancerMode
import com.example.ui.components.KaraokeSubtitleWatermarkDialog
import com.example.ui.components.MagicEnhanceButton
import com.example.ui.components.MotionBrushDialog
import com.example.ui.components.SharedPresetPacksDialog
import com.example.ui.components.StarterTemplateGrid
import com.example.ui.components.StoryboardDirectorDialog
import com.example.ui.components.ThreeTrackAudioMixerDialog
import com.example.ui.components.UnifiedSixSlotModelSelector
import com.example.ui.components.VIDEO_STARTERS
import com.example.ui.components.VideoExportProfileDialog
import com.example.ui.components.VideoPlayerCard
import com.example.ui.components.VoiceInputButton
import com.example.ui.state.CarbonVideoController
import com.example.ui.state.CarbonVideoUiState
import com.sandyos.studio.core.AspectRatioPreset
import com.sandyos.studio.core.CameraMotion
import com.sandyos.studio.core.ChapteredVideoPipeline
import com.sandyos.studio.core.CharacterDNA
import com.sandyos.studio.core.CinemaLutPreset
import com.sandyos.studio.core.CloudflareNeuronBudgetGuard
import com.sandyos.studio.core.LottieOverlayChoice
import com.sandyos.studio.core.ProjectDNA
import com.sandyos.studio.core.RenderMode
import com.sandyos.studio.core.SceneSpec
import com.sandyos.studio.core.SfxCue
import com.sandyos.studio.core.StudioHandoffPayload
import com.sandyos.studio.core.UnifiedStudioSessionBus
import com.sandyos.studio.ui.CloudGpuClimaxGuideDialog
import com.sandyos.studio.ui.NeuronBudgetMeterBar
import com.sandyos.studio.ui.ThreePathModeSelector
import com.sandyos.studio.ui.UnifiedVfxAndDepthSheet
import com.sandyos.studio.ui.VideoFrameScrubberDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

private val VIDEO_DURATIONS = listOf(
    5 to "5s",
    10 to "10s",
    15 to "15s",
    30 to "30s",
    60 to "1 min",
    120 to "2 min",
    180 to "3 min",
    240 to "4 min",
    300 to "5 min",
    360 to "6 min",
    420 to "7 min",
    480 to "8 min",
    540 to "9 min",
    600 to "10 min"
)

private val VIDEO_RESOLUTIONS = listOf("480p", "720p", "1080p", "4k")

/**
 * Mode 3: CHRONOS APEX-V + Carbon Fusion Video Intelligence Studio.
 *  - Auto routes via 4D Director Brain -> Zero-Spend Cost Approval Sheet -> Configured Cloud Video APIs
 *    or honestly defaults to Free Director & Storyboard Mode ($0.00) with 10s–10 min Storyboard-to-Cinema MP4.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VideoStudioScreen(
    mediaJobDao: MediaJobDao,
    hasByokVideoKey: Boolean,
    videoHistoryDao: VideoHistoryDao? = null,
    carbonVideoRepository: CarbonVideoRepository? = null,
    initialHandoffPrompt: String? = null,
    initialHandoffImagePath: String? = null,
    onConsumeHandoff: () -> Unit = {},
    initialHandoffPayload: StudioHandoffPayload? = null,
    onConsumeHandoffPayload: () -> Unit = {},
    resetTrigger: Int = 0,
    isSignedInWithGoogle: Boolean = false,
    hasGatewayCredential: Boolean? = null,
    isFirebaseReady: Boolean = false,
    isAuthBusy: Boolean = false,
    onSignInWithGoogle: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    onCaptureSceneAsMasterStill: ((StudioHandoffPayload) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val jobs by mediaJobDao.observeJobsByType("VIDEO").collectAsStateWithLifecycle(initialValue = emptyList())
    val savedHistory by (videoHistoryDao?.observeAllVideos() ?: kotlinx.coroutines.flow.flowOf(emptyList()))
        .collectAsStateWithLifecycle(initialValue = emptyList())
    var showSavedLibrary by remember { mutableStateOf(false) }

    val resolvedRepo = remember(carbonVideoRepository, context) {
        carbonVideoRepository ?: runCatching { AppContainer.getInstance(context).carbonVideoRepository }.getOrNull()
    }
    val carbonController = remember(resolvedRepo, mediaJobDao, videoHistoryDao) {
        resolvedRepo?.let {
            CarbonVideoController(
                context = context.applicationContext,
                scope = scope,
                repository = it,
                mediaJobDao = mediaJobDao,
                videoHistoryDao = videoHistoryDao
            )
        }
    }

    LaunchedEffect(carbonController) {
        carbonController?.refreshProviders()
        carbonController?.syncLiveQuota()
    }

    val carbonState by (carbonController?.uiState ?: remember {
        kotlinx.coroutines.flow.MutableStateFlow(CarbonVideoUiState())
    }).collectAsStateWithLifecycle()
    val carbonJobs by (carbonController?.carbonJobs ?: remember {
        kotlinx.coroutines.flow.MutableStateFlow(emptyList())
    }).collectAsStateWithLifecycle()

    val sharedRenderMode by UnifiedStudioSessionBus.sharedRenderMode.collectAsStateWithLifecycle()
    val sharedVfxConfig by UnifiedStudioSessionBus.sharedVfxConfig.collectAsStateWithLifecycle()
    val pinnedCharacters by UnifiedStudioSessionBus.pinnedCharacters.collectAsStateWithLifecycle()

    val videoPrefs = remember(context) {
        context.getSharedPreferences("chronos_studio_prefs", android.content.Context.MODE_PRIVATE)
    }
    var prompt by remember { mutableStateOf("") }
    var handoffStillPath by remember { mutableStateOf<String?>(null) }
    var handoffDepthMapPath by remember { mutableStateOf<String?>(null) }
    var selectedCameraMotion by remember { mutableStateOf(CameraMotion.DOLLY_IN) }
    var selectedSfxCue by remember { mutableStateOf(SfxCue.NONE) }

    LaunchedEffect(initialHandoffPrompt, initialHandoffImagePath) {
        if (!initialHandoffPrompt.isNullOrBlank() || !initialHandoffImagePath.isNullOrBlank()) {
            if (!initialHandoffPrompt.isNullOrBlank()) {
                prompt = initialHandoffPrompt
            }
            if (!initialHandoffImagePath.isNullOrBlank()) {
                handoffStillPath = initialHandoffImagePath
                val handoffFile = File(initialHandoffImagePath)
                if (handoffFile.exists()) {
                    carbonController?.addReferenceUri(
                        android.net.Uri.fromFile(handoffFile),
                        CarbonReferenceType.IMAGE,
                        CarbonReferenceRole.FIRST_FRAME
                    )
                }
            }
            onConsumeHandoff()
        }
    }
    LaunchedEffect(initialHandoffPayload) {
        val payload = initialHandoffPayload ?: return@LaunchedEffect
        if (payload.prompt.isNotBlank()) prompt = payload.prompt
        if (!payload.imagePath.isNullOrBlank()) {
            handoffStillPath = payload.imagePath
        }
        if (!payload.depthMapPath.isNullOrBlank()) {
            handoffDepthMapPath = payload.depthMapPath
        }
        UnifiedStudioSessionBus.updateVfxConfig(payload.vfxConfig)
        UnifiedStudioSessionBus.updateRenderMode(payload.renderMode)
        payload.characterSheets.forEach { UnifiedStudioSessionBus.pinCharacter(it) }
        onConsumeHandoffPayload()
    }
    LaunchedEffect(resetTrigger) {
        if (resetTrigger > 0) {
            prompt = ""
            handoffStillPath = null
            handoffDepthMapPath = null
            showSavedLibrary = false
            carbonController?.resetDraftSession()
        }
    }

    var aspectRatio by remember(videoPrefs) {
        mutableStateOf(videoPrefs.getString("aspect_ratio", "16:9")?.takeIf { it.isNotBlank() } ?: "16:9")
    }
    var durationSec by remember(videoPrefs) {
        mutableIntStateOf(videoPrefs.getInt("duration_sec", 30).coerceIn(5, 600))
    }
    var resolutionTier by remember(videoPrefs) {
        mutableStateOf(videoPrefs.getString("resolution_tier", "720p")?.takeIf { it.isNotBlank() } ?: "720p")
    }
    var selectedGenre by remember(videoPrefs) {
        val saved = videoPrefs.getString("selected_genre", null)
        mutableStateOf(ChronosGenre.entries.firstOrNull { it.name == saved } ?: ChronosGenre.AUTO)
    }
    var voiceoverMuted by remember(videoPrefs) {
        val savedAudioPref = videoPrefs.getString("audio_mode_preference", null)
        mutableStateOf(
            when (savedAudioPref) {
                "SCENIC_AMBIENT", "MUTED" -> true
                "NARRATED" -> false
                else -> videoPrefs.getBoolean("voiceover_muted", false)
            }
        )
    }
    var selectedPowerTierWire by remember(videoPrefs) {
        mutableStateOf(videoPrefs.getString("selected_power_tier", "AUTO") ?: "AUTO")
    }
    var localFreeCinemaToggle by remember(videoPrefs) {
        mutableStateOf(videoPrefs.getBoolean("free_cinema_engine_enabled", false))
    }
    val effectiveFreeCinemaEnabled = carbonController?.let { carbonState.freeCinemaEngineEnabled } ?: localFreeCinemaToggle

    val resolvedGatewayReady = hasGatewayCredential ?: (
        isSignedInWithGoogle || runCatching {
            AppContainer.getInstance(context).smartGatewayAdapter.hasAnyGatewayCredential()
        }.getOrDefault(false)
    )
    val configuredCloudProviders = remember(carbonState.providersSnapshot) {
        carbonState.providersSnapshot?.providers.orEmpty().filter { it.configured }
    }
    val showSignInCta = !resolvedGatewayReady && !hasByokVideoKey &&
        configuredCloudProviders.isEmpty() && carbonVideoRepository == null

    LaunchedEffect(configuredCloudProviders) {
        val currentMode = carbonState.selectedProviderMode
        if (currentMode != CarbonVideoUiState.PROVIDER_AUTO &&
            currentMode != CarbonVideoUiState.PROVIDER_FREE_STORYBOARD &&
            configuredCloudProviders.none { it.provider == currentMode }
        ) {
            carbonController?.selectProviderMode(CarbonVideoUiState.PROVIDER_AUTO)
        }
    }

    var showVideoSettingsSheet by remember { mutableStateOf(false) }
    var showAttachMenu by remember { mutableStateOf(false) }
    var showUnifiedVfxSheet by remember { mutableStateOf(false) }
    var showCloudGuideDialog by remember { mutableStateOf(false) }
    var showPresetPacksDialog by remember { mutableStateOf(false) }
    var showStoryboardDialog by remember { mutableStateOf(false) }
    var showAudioMixerDialog by remember { mutableStateOf(false) }
    var showBeatSyncDialog by remember { mutableStateOf(false) }
    var motionBrushTargetIndex by remember { mutableStateOf<Int?>(null) }
    var showCaptionsDialog by remember { mutableStateOf(false) }
    var showGradeLottieDialog by remember { mutableStateOf(false) }
    var showExportProfileDialog by remember { mutableStateOf(false) }
    var scrubberTarget by remember { mutableStateOf<Pair<android.net.Uri, String>?>(null) }

    LaunchedEffect(
        prompt,
        aspectRatio,
        durationSec,
        resolutionTier,
        selectedCameraMotion,
        carbonState.storyboardScenes,
        carbonState.audioMixSettings,
        carbonState.subtitleWatermarkConfig,
        carbonState.lottieOverlayChoice,
        carbonState.videoExportProfile
    ) {
        delay(750L)
        carbonController?.saveDraftSnapshot(
            prompt = prompt,
            aspectRatio = aspectRatio,
            durationSec = durationSec,
            resolutionTier = resolutionTier,
            cameraMotion = selectedCameraMotion
        )
    }

    val audioBeatPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            carbonController?.runBeatSyncAnalysis(uri)
        }
    }

    val imageRefPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            carbonController?.addReferenceUri(uri, CarbonReferenceType.IMAGE, CarbonReferenceRole.GENERAL)
        }
    }

    val videoRefPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            carbonController?.addReferenceUri(uri, CarbonReferenceType.VIDEO, CarbonReferenceRole.PREVIOUS_VIDEO)
        }
    }

    val notifPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    fun requestNotifPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            if (!granted) notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun launchChapteredHybridRender(cleanPrompt: String, clipUri: String?) {
        val jobId = UUID.randomUUID().toString()
        val aspectPreset = AspectRatioPreset.fromLabel(aspectRatio)
        val sceneCount = (durationSec / 8).coerceIn(1, 60)
        val perSceneDur = (durationSec / sceneCount).coerceAtLeast(1)
        val splitParts = cleanPrompt.split(Regex("""\.\s+|;\s+|\n+"""))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val autoSfx = if (selectedSfxCue != SfxCue.NONE) {
            selectedSfxCue
        } else {
            val l = cleanPrompt.lowercase()
            when {
                "rain" in l || "storm" in l || "বৃষ্টি" in l -> SfxCue.RAIN_HEAVY
                "thunder" in l -> SfxCue.THUNDER
                "wind" in l -> SfxCue.WIND_HOWL
                "ghost" in l || "horror" in l || "ভূত" in l -> SfxCue.WHISPER_DRONE
                else -> SfxCue.NONE
            }
        }
        val customScenes = carbonState.storyboardScenes
        val firstRefStill = handoffStillPath ?: carbonState.references.firstOrNull { it.type == CarbonReferenceType.IMAGE }?.localUri
        val scenes = if (customScenes.isNotEmpty()) {
            customScenes.mapIndexed { idx, s ->
                s.copy(
                    orderIndex = idx,
                    stillImageUri = s.stillImageUri ?: if (idx == 0) firstRefStill else null,
                    depthMapUri = s.depthMapUri ?: if (idx == 0) handoffDepthMapPath else null,
                    importedClipUri = s.importedClipUri ?: if (idx == customScenes.lastIndex) clipUri else null
                )
            }
        } else {
            (0 until sceneCount).map { idx ->
                val partText = splitParts.getOrNull(idx % splitParts.size.coerceAtLeast(1)) ?: cleanPrompt
                val isLast = idx == sceneCount - 1
                val dur = if (isLast) (durationSec - perSceneDur * (sceneCount - 1)).coerceAtLeast(1) else perSceneDur
                SceneSpec(
                    orderIndex = idx,
                    prompt = partText,
                    durationSec = dur,
                    cameraMotion = selectedCameraMotion,
                    narrationText = if (!voiceoverMuted && idx == 0) partText.take(180) else "",
                    subtitleText = if (sharedVfxConfig.burnSubtitles) partText.take(96) else "",
                    sfxCue = autoSfx,
                    depthMapUri = if (idx == 0) handoffDepthMapPath else null,
                    stillImageUri = if (idx == 0) firstRefStill else null,
                    importedClipUri = if (isLast) clipUri else null,
                    speakerVoiceId = carbonState.audioMixSettings.speakerVoiceId
                )
            }
        }
        val effectiveRatioLabel = carbonState.videoExportProfile.aspectRatio.ifBlank { aspectRatio }
        val resolvedAspectPreset = AspectRatioPreset.fromLabel(effectiveRatioLabel)
        val dna = ProjectDNA(
            projectId = "chap_${jobId.take(8)}",
            title = cleanPrompt.take(48),
            aspectRatio = resolvedAspectPreset,
            stylePreset = selectedGenre.name,
            characterSheets = pinnedCharacters,
            vfxConfig = sharedVfxConfig,
            renderMode = sharedRenderMode,
            scenes = scenes,
            audioMix = carbonState.audioMixSettings,
            subtitleConfig = carbonState.subtitleWatermarkConfig,
            lottieOverlay = carbonState.lottieOverlayChoice,
            exportFps = carbonState.videoExportProfile.fps,
            hdrExport = carbonState.videoExportProfile.hdrMode,
            targetBitrateBps = carbonState.videoExportProfile.bitrateTier.targetBps
        )
        val modelBadge = when (sharedRenderMode) {
            RenderMode.OFFLINE_SHADOW_PUPPET_VECTOR -> "Chronos Cinema • Path 2 Shadow ($0.00)"
            RenderMode.CLOUD_GPU_CLIP_HYBRID -> "Chronos Cinema • Path 3 Climax Hybrid ($0.00)"
            RenderMode.HYBRID_NEURAL_25D -> "Chronos Cinema • Path 1 2.5D ES3 ($0.00)"
        }
        prompt = ""
        carbonController?.clearReferences()
        carbonController?.clearDraftAfterSubmit()
        scope.launch(Dispatchers.IO) {
            mediaJobDao.upsertJob(
                com.example.database.MediaJobEntity(
                    id = jobId,
                    mediaType = "VIDEO",
                    engineMode = ChronosApexVEngine.ENGINE_ID,
                    prompt = cleanPrompt,
                    stylePreset = resolutionTier,
                    aspectRatio = effectiveRatioLabel,
                    durationSeconds = scenes.sumOf { it.durationSec }.coerceAtLeast(durationSec),
                    status = "RENDERING_MP4",
                    statusMessage = "Starting ${dna.renderMode.shortBadge} (${dna.exportFps}fps)...",
                    progressPercent = 5,
                    modelUsed = modelBadge
                )
            )
            val res = ChapteredVideoPipeline.renderProjectToMp4(
                context = context,
                projectDna = dna,
                requestedResolution = resolutionTier,
                useForegroundService = true,
                exportToGallery = false,
                repository = resolvedRepo
            ) { pct, msg ->
                scope.launch(Dispatchers.IO) {
                    mediaJobDao.updateProgress(jobId, "RENDERING_MP4", msg, pct)
                }
            }
            res.onSuccess { out ->
                mediaJobDao.markCompleted(
                    id = jobId,
                    outputPath = out.outputMp4File.absolutePath,
                    thumbnailPath = handoffStillPath,
                    modelUsed = modelBadge,
                    message = "Completed ${out.chaptersCompleted} chapter(s) + SRT (${out.srtFile.name})"
                )
                videoHistoryDao?.upsert(
                    com.example.database.VideoHistoryEntity(
                        id = jobId,
                        title = dna.title,
                        prompt = cleanPrompt,
                        genre = selectedGenre.displayLabel,
                        aspectRatio = effectiveRatioLabel,
                        targetDurationMs = durationSec * 1_000L,
                        actualDurationMs = out.durationSec * 1_000L,
                        filePath = out.outputMp4File.absolutePath,
                        modelBadge = modelBadge,
                        chaptersCount = out.chaptersCompleted
                    )
                )
            }.onFailure { err ->
                mediaJobDao.markFailed(jobId, "Failed", err.localizedMessage ?: "Chaptered cinema render failed.")
            }
        }
    }

    fun submitVideoJob() {
        val clean = prompt.trim().ifBlank {
            carbonState.storyboardScenes.firstOrNull()?.prompt.orEmpty()
        }
        if (clean.isEmpty()) return
        requestNotifPermissionIfNeeded()

        val attachedVideoRef = carbonState.references.firstOrNull { it.type == CarbonReferenceType.VIDEO }?.localUri
        val hasProOverrides =
            carbonState.storyboardScenes.isNotEmpty() ||
                carbonState.lottieOverlayChoice != LottieOverlayChoice.NONE ||
                carbonState.subtitleWatermarkConfig.watermarkText.isNotBlank() ||
                carbonState.subtitleWatermarkConfig.showReelsSafeZoneGuide ||
                carbonState.audioMixSettings.foleyPrompt.isNotBlank() ||
                carbonState.audioMixSettings.bgmPrompt.isNotBlank() ||
                carbonState.audioMixSettings.reverbWet > 0.12f ||
                carbonState.audioMixSettings.pitchFactor != 1.0f ||
                carbonState.videoExportProfile.hdrMode
        val shouldUseChapteredEngine =
            sharedRenderMode == RenderMode.OFFLINE_SHADOW_PUPPET_VECTOR ||
                (sharedRenderMode == RenderMode.CLOUD_GPU_CLIP_HYBRID && !attachedVideoRef.isNullOrBlank()) ||
                (handoffDepthMapPath != null && effectiveFreeCinemaEnabled) ||
                hasProOverrides
        if (shouldUseChapteredEngine) {
            launchChapteredHybridRender(clean, attachedVideoRef)
            return
        }

        val autoTier = if (selectedPowerTierWire == "AUTO") {
            CarbonThinkingTier.resolveAutoTier(
                prompt = clean,
                hasReferences = carbonState.references.isNotEmpty(),
                durationSec = durationSec,
                isVideo = true
            )
        } else {
            CarbonThinkingTier.fromWire(selectedPowerTierWire)
        }
        val chosenThinking = autoTier.toThinkingLevelOption()
        val ctrl = carbonController
        if (ctrl != null) {
            ctrl.clearDraftAfterSubmit()
            ctrl.submitGenerate(
                prompt = clean,
                durationSec = durationSec,
                aspectRatio = aspectRatio,
                resolution = resolutionTier,
                includeAudio = !voiceoverMuted,
                thinkingLevel = chosenThinking,
                genre = selectedGenre,
                voiceoverMuted = voiceoverMuted,
                onSubmittedToFreeWorker = {
                    prompt = ""
                    ctrl.clearReferences()
                }
            )
        } else {
            val jobId = java.util.UUID.randomUUID().toString()
            val entity = com.example.database.MediaJobEntity(
                id = jobId,
                mediaType = "VIDEO",
                engineMode = ChronosApexVEngine.ENGINE_ID,
                prompt = clean,
                stylePreset = selectedGenre.name,
                aspectRatio = aspectRatio,
                durationSeconds = durationSec,
                status = "DEEP_THINKING",
                statusMessage = "STORYBOARD & DIRECTOR PLAN (FREE MODE): directing storyboard...",
                progressPercent = 3,
                modelUsed = ChronosApexVEngine.DISPLAY_NAME
            )
            prompt = ""
            scope.launch(Dispatchers.IO) {
                mediaJobDao.upsertJob(entity)
                ChronosVideoWorker.enqueue(
                    context = context,
                    jobId = jobId,
                    thinkingLevel = chosenThinking,
                    voiceoverMuted = voiceoverMuted,
                    carbonThinkingTier = autoTier,
                    preferFreeCinemaEngine = effectiveFreeCinemaEnabled
                )
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .imePadding()
            .navigationBarsPadding()
            .testTag("video_studio_screen")
    ) {
        val durationLabel = remember(durationSec) {
            VIDEO_DURATIONS.find { it.first == durationSec }?.second ?: "${durationSec}s"
        }
        val engineHeaderLabel = if (effectiveFreeCinemaEnabled || carbonState.selectedProviderMode == CarbonVideoUiState.PROVIDER_FREE_STORYBOARD) {
            stringResource(R.string.video_tier_on_device_cinema)
        } else {
            "Super-Mix Auto"
        }
        // Single Slim Top Header: Title + compact status badge + Video Settings button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = ChronosApexVEngine.DISPLAY_NAME,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier.testTag("video_active_status_pill")
                ) {
                    Text(
                        text = buildString {
                            append("$engineHeaderLabel • $durationLabel • $resolutionTier")
                            if (voiceoverMuted) append(" • Muted")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
            IconButton(
                onClick = { showVideoSettingsSheet = true },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("video_settings_button")
            ) {
                Icon(
                    imageVector = Icons.Outlined.Tune,
                    contentDescription = "Video Settings",
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }

        val videoNeuronEstimate = remember(jobs.size, durationSec, carbonState.references.size) {
            CloudflareNeuronBudgetGuard.evaluateRequest(
                context = context,
                modelId = "@cf/black-forest-labs/flux-1-schnell",
                sceneCount = (durationSec / 8).coerceIn(1, 30),
                hasReferenceImage = carbonState.references.isNotEmpty()
            )
        }
        ThreePathModeSelector(
            activeMode = sharedRenderMode,
            vfxConfig = sharedVfxConfig,
            onSelectMode = { mode ->
                UnifiedStudioSessionBus.updateRenderMode(mode)
                if (mode == RenderMode.OFFLINE_SHADOW_PUPPET_VECTOR) {
                    localFreeCinemaToggle = true
                    videoPrefs.edit().putBoolean("free_cinema_engine_enabled", true).apply()
                    carbonController?.setFreeCinemaEngineEnabled(true)
                }
            },
            onOpenVfxAndDepthSheet = { showUnifiedVfxSheet = true },
            onOpenCloudGuide = { showCloudGuideDialog = true },
            pinnedCharacters = pinnedCharacters,
            testTagPrefix = "video"
        )

        // Clean 2-tab pill row: Jobs (N) & Saved Library (N) + compact Neuron pill
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (videoHistoryDao != null) {
                FilterChip(
                    selected = !showSavedLibrary,
                    onClick = { showSavedLibrary = false },
                    label = { Text("Jobs (${jobs.size})", style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("video_tab_jobs")
                )
                FilterChip(
                    selected = showSavedLibrary,
                    onClick = { showSavedLibrary = true },
                    label = { Text("Saved Library (${savedHistory.size})", style = MaterialTheme.typography.labelSmall, maxLines = 1) },
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("video_tab_library")
                )
            }
            Spacer(Modifier.weight(1f))
            Surface(
                color = if (videoNeuronEstimate.snapshot.isExhausted) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.testTag("video_neuron_meter_pill")
            ) {
                Text(
                    text = if (sharedRenderMode == RenderMode.OFFLINE_SHADOW_PUPPET_VECTOR) {
                        "$0 Offline (${videoNeuronEstimate.snapshot.remainingNeurons.toInt()}N)"
                    } else {
                        "${videoNeuronEstimate.snapshot.remainingNeurons.toInt()}N left • est ~${videoNeuronEstimate.estimatedNeurons.toInt()}N"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }

        // Video Pro Studio Strip: Preset Packs, Storyboard, 3-Track Audio, Beat-Sync, Motion Brush, Captions, Grade+Lottie, Export Profile
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .testTag("video_pro_tools_strip"),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = false,
                onClick = { showPresetPacksDialog = true },
                label = { Text(stringResource(R.string.studio_preset_packs_title), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("video_preset_packs_chip")
            )
            FilterChip(
                selected = carbonState.storyboardScenes.isNotEmpty(),
                onClick = {
                    carbonController?.ensureStoryboardInitialized(
                        prompt = prompt,
                        totalSec = durationSec,
                        cameraMotion = selectedCameraMotion,
                        sfxCue = selectedSfxCue,
                        stillUri = handoffStillPath ?: carbonState.references.firstOrNull { it.type == CarbonReferenceType.IMAGE }?.localUri,
                        depthUri = handoffDepthMapPath
                    )
                    showStoryboardDialog = true
                },
                label = {
                    val countSuffix = if (carbonState.storyboardScenes.isNotEmpty()) " (${carbonState.storyboardScenes.size})" else ""
                    Text("${stringResource(R.string.video_tool_storyboard)}$countSuffix", style = MaterialTheme.typography.labelSmall)
                },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("video_storyboard_chip")
            )
            FilterChip(
                selected = carbonState.audioMixSettings.foleyPrompt.isNotBlank() || carbonState.audioMixSettings.bgmPrompt.isNotBlank(),
                onClick = { showAudioMixerDialog = true },
                label = { Text(stringResource(R.string.video_tool_audio_mix), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("video_audio_mix_chip")
            )
            FilterChip(
                selected = carbonState.beatAnalysis != null,
                onClick = { showBeatSyncDialog = true },
                label = {
                    val bpmSuffix = carbonState.beatAnalysis?.let { " (${it.estimatedBpm} BPM)" }.orEmpty()
                    Text("${stringResource(R.string.video_tool_beat_sync)}$bpmSuffix", style = MaterialTheme.typography.labelSmall)
                },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("video_beat_sync_chip")
            )
            FilterChip(
                selected = carbonState.storyboardScenes.any { it.motionBrush.enabled },
                onClick = {
                    carbonController?.ensureStoryboardInitialized(
                        prompt = prompt,
                        totalSec = durationSec,
                        cameraMotion = selectedCameraMotion,
                        sfxCue = selectedSfxCue,
                        stillUri = handoffStillPath ?: carbonState.references.firstOrNull { it.type == CarbonReferenceType.IMAGE }?.localUri,
                        depthUri = handoffDepthMapPath
                    )
                    motionBrushTargetIndex = 0
                },
                label = { Text(stringResource(R.string.video_tool_motion_brush), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("video_motion_brush_chip")
            )
            FilterChip(
                selected = carbonState.subtitleWatermarkConfig.watermarkText.isNotBlank() || carbonState.alignedCaptions.isNotEmpty(),
                onClick = { showCaptionsDialog = true },
                label = { Text(stringResource(R.string.video_tool_captions), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("video_captions_chip")
            )
            FilterChip(
                selected = carbonState.lottieOverlayChoice != LottieOverlayChoice.NONE || sharedVfxConfig.exposure != 0f || sharedVfxConfig.shakeIntensity > 0f,
                onClick = { showGradeLottieDialog = true },
                label = { Text(stringResource(R.string.video_tool_grade_lottie), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("video_grade_lottie_chip")
            )
            FilterChip(
                selected = carbonState.videoExportProfile.hdrMode || carbonState.videoExportProfile.fps != 30,
                onClick = { showExportProfileDialog = true },
                label = { Text(stringResource(R.string.video_tool_export_profile), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("video_export_profile_chip")
            )
        }

        // SYS-02: Resume saved studio draft banner
        carbonState.pendingDraftBanner?.let { draft ->
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .testTag("video_resume_draft_banner")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.studio_resume_draft_banner),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Text(
                            text = draft.prompt,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    TextButton(
                        onClick = {
                            carbonController?.consumePendingDraft()?.let { (restoredPrompt, cfg) ->
                                prompt = restoredPrompt
                                cfg?.optString("aspect_ratio")?.takeIf { it.isNotBlank() }?.let { aspectRatio = it }
                                cfg?.optInt("duration_sec")?.takeIf { it in 5..600 }?.let { durationSec = it }
                                cfg?.optString("resolution_tier")?.takeIf { it.isNotBlank() }?.let { resolutionTier = it }
                                cfg?.optString("camera_motion")?.takeIf { it.isNotBlank() }?.let { selectedCameraMotion = CameraMotion.fromWire(it) }
                            }
                        },
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("video_resume_draft_btn")
                    ) { Text(stringResource(R.string.studio_resume_draft_action)) }
                    TextButton(
                        onClick = { carbonController?.discardPendingDraft() },
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("video_discard_draft_btn")
                    ) { Text(stringResource(R.string.studio_discard_draft_action)) }
                }
            }
        }

        carbonState.statusNotice?.let { noticeText ->
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp)
                    .testTag("video_status_notice_banner")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = noticeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = { carbonController?.dismissNotice() },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) { Text("OK", style = MaterialTheme.typography.labelSmall) }
                }
            }
        }

        carbonState.errorBanner?.let { errText ->
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .testTag("carbon_error_banner")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = errText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = { carbonController?.dismissNotice() },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Text("Dismiss")
                    }
                }
            }
        }

        if (showSavedLibrary && videoHistoryDao != null) {
            if (savedHistory.isEmpty()) {
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No saved videos yet. Completed MP4 renders appear here automatically.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth().testTag("video_saved_library_list"),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    items(savedHistory, key = { it.id }) { item ->
                        val mp4 = File(item.filePath)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            VideoEngineTierBadge(
                                isOnDeviceCinema = isOnDeviceCinemaBadge(item.modelBadge, null)
                            )
                            if (mp4.exists() && mp4.length() > 10_000L) {
                                VideoPlayerCard(
                                    videoFile = mp4,
                                    title = item.title.ifBlank { item.prompt },
                                    modelBadge = "${item.genre} • ${item.modelBadge}",
                                    aspectRatio = item.aspectRatio
                                )
                            } else {
                                Surface(
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "Video file unavailable or incomplete. Delete and regenerate.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.padding(12.dp)
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val durSec = (item.actualDurationMs / 1_000L).coerceAtLeast(1L)
                                val chapterTag = if (item.chaptersCount > 1) " • ${item.chaptersCount} chapters" else ""
                                Text(
                                    text = "${durSec}s$chapterTag",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    if (mp4.exists() && mp4.length() > 10_000L) {
                                        TextButton(
                                            onClick = { carbonController?.extractLastFrameAndAttachContinuity(mp4) },
                                            modifier = Modifier.minimumInteractiveComponentSize().testTag("video_library_continue_last_frame_button")
                                        ) {
                                            Text(stringResource(R.string.video_continue_last_frame), style = MaterialTheme.typography.labelSmall)
                                        }
                                        TextButton(
                                            onClick = { carbonController?.exportVideoToMovies(mp4, item.title.ifBlank { item.prompt }) },
                                            modifier = Modifier.minimumInteractiveComponentSize().testTag("video_library_save_movies_button")
                                        ) {
                                            Text(stringResource(R.string.video_save_movies), style = MaterialTheme.typography.labelSmall)
                                        }
                                        TextButton(
                                            onClick = {
                                                scrubberTarget = android.net.Uri.fromFile(mp4) to (item.prompt.ifBlank { item.title })
                                            },
                                            modifier = Modifier.minimumInteractiveComponentSize().testTag("video_library_capture_still_button")
                                        ) {
                                            Text("Master Still", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                    TextButton(
                                        onClick = {
                                            scope.launch(Dispatchers.IO) {
                                                videoHistoryDao.deleteById(item.id)
                                                resolvedRepo?.jobStore?.deleteByAnyId(item.id)
                                                runCatching { if (mp4.exists()) mp4.delete() }
                                            }
                                        },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Text("Delete", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else if (jobs.isEmpty() && carbonState.activePlan == null) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                contentAlignment = Alignment.TopCenter
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (showSignInCta) {
                        VideoSignInCtaCard(
                            isFirebaseReady = isFirebaseReady,
                            isAuthBusy = isAuthBusy,
                            onSignInWithGoogle = {
                                if (isFirebaseReady && onSignInWithGoogle != null) {
                                    onSignInWithGoogle.invoke()
                                } else {
                                    onOpenSettings?.invoke()
                                }
                            },
                            onOpenSettings = onOpenSettings
                        )
                    }
                    Icon(
                        imageVector = Icons.Outlined.Movie,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(34.dp)
                    )
                    Text(
                        text = "CARBON FUSION • ${ChronosApexVEngine.DISPLAY_NAME}",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = "Unified Parallel Director & Cinema Fusion • $0.00 Auto",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    StarterTemplateGrid(
                        templates = VIDEO_STARTERS,
                        onSelect = { starter -> prompt = starter },
                        testTagPrefix = "video_starter"
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (showSignInCta) {
                    item(key = "video_signin_cta_top") {
                        VideoSignInCtaCard(
                            isFirebaseReady = isFirebaseReady,
                            isAuthBusy = isAuthBusy,
                            onSignInWithGoogle = {
                                if (isFirebaseReady && onSignInWithGoogle != null) {
                                    onSignInWithGoogle.invoke()
                                } else {
                                    onOpenSettings?.invoke()
                                }
                            },
                            onOpenSettings = onOpenSettings
                        )
                    }
                }
                carbonState.activePlan?.let { activePlan ->
                    item(key = "active_carbon_director_plan") {
                        CarbonThinkingGlassCard(plan = activePlan)
                    }
                }

                carbonState.latestThinkingTrace?.let { trace ->
                    item(key = "active_carbon_thinking_trace") {
                        CarbonInspectableTraceCard(trace = trace)
                    }
                }

                items(jobs, key = { it.id }) { job ->
                    val linkedCarbonJob = carbonJobs.firstOrNull { it.localJobId == job.id || it.jobId == job.id }
                    val isOnDeviceTier = isOnDeviceCinemaBadge(job.modelUsed, linkedCarbonJob)
                    if (job.isActive && job.status != "AWAITING_UPSCALE") {
                        val ratioFloat = when (job.aspectRatio) {
                            "9:16" -> 9f / 16f
                            "1:1" -> 1f
                            else -> 16f / 9f
                        }
                        val activeCancelId = linkedCarbonJob?.jobId ?: job.id
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            VideoEngineTierBadge(isOnDeviceCinema = isOnDeviceTier)
                            CinematicGenerationLoaderCard(
                                title = job.statusMessage.ifBlank { job.status },
                                prompt = job.prompt,
                                progressPercent = job.progressPercent,
                                aspectRatioFloat = ratioFloat,
                                subtitle = "Rendering in background • Safe to switch tabs",
                                testTag = "video_job_progress_card",
                                jobKey = job.id
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                OutlinedButton(
                                    enabled = carbonState.cancellingJobId != activeCancelId,
                                    onClick = {
                                        if (carbonController != null) {
                                            carbonController.cancelJob(activeCancelId)
                                        } else {
                                            runCatching {
                                                androidx.work.WorkManager.getInstance(context)
                                                    .cancelUniqueWork("video_job_$activeCancelId")
                                            }
                                            scope.launch(Dispatchers.IO) {
                                                mediaJobDao.markFailed(activeCancelId, "Cancelled by user", "Cancelled by user.")
                                            }
                                        }
                                    },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("video_cancel_generation_button")
                                ) {
                                    Text(
                                        text = if (carbonState.cancellingJobId == activeCancelId) {
                                            "Cancelling..."
                                        } else {
                                            stringResource(R.string.video_cancel_generation)
                                        },
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                }
                            }
                        }
                    } else if ((job.status == "COMPLETED" || job.status == "AWAITING_UPSCALE") && !job.outputFilePath.isNullOrBlank()) {
                        val mp4 = File(job.outputFilePath)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            VideoEngineTierBadge(isOnDeviceCinema = isOnDeviceTier)
                            if (mp4.exists() && mp4.length() > 10_000L) {
                                VideoPlayerCard(
                                    videoFile = mp4,
                                    title = job.prompt,
                                    modelBadge = job.modelUsed.ifBlank { ChronosApexVEngine.DISPLAY_NAME },
                                    aspectRatio = job.aspectRatio
                                )
                            } else if (job.status == "COMPLETED") {
                                Surface(
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        val missingMsg = "Rendered MP4 was missing or corrupt. Please retry."
                                        Text(
                                            text = missingMsg,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                        com.example.ui.components.CopyErrorLogButton(
                                            screenTag = "VideoStudio",
                                            module = "MP4_INTEGRITY",
                                            summary = "$missingMsg (path=${job.outputFilePath}, bytes=${mp4.length()})",
                                            providerOrModel = job.modelUsed.ifBlank { null },
                                            testTag = "video_missing_mp4_copy_error_log_button"
                                        )
                                    }
                                }
                            }

                            if (linkedCarbonJob != null) {
                                CarbonJobActionStrip(
                                    job = linkedCarbonJob,
                                    isAuditing = carbonState.auditingJobId == linkedCarbonJob.jobId,
                                    onPromoteDraft = {
                                        carbonController?.requestPromoteDraftApproval(linkedCarbonJob, targetResolution = "1080p")
                                    },
                                    onRunQaAudit = {
                                        carbonController?.runQaAudit(linkedCarbonJob)
                                    },
                                    onSubmitEdit = { instruction ->
                                        carbonController?.requestEditVideoApproval(linkedCarbonJob, instruction)
                                    },
                                    onContinueNextShot = {
                                        prompt = "Continue seamlessly from previous scene: ${linkedCarbonJob.prompt.take(90)}"
                                        Toast.makeText(context, "Loaded next-shot continuation prompt", Toast.LENGTH_SHORT).show()
                                    },
                                    onCancelJob = { carbonController?.cancelJob(linkedCarbonJob.jobId) }
                                )
                            }

                            if (mp4.exists() && mp4.length() > 10_000L) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)
                                ) {
                                    OutlinedButton(
                                        onClick = { carbonController?.extractLastFrameAndAttachContinuity(mp4) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("video_continue_last_frame_button")
                                    ) {
                                        Text(stringResource(R.string.video_continue_last_frame), style = MaterialTheme.typography.labelSmall)
                                    }
                                    OutlinedButton(
                                        onClick = { carbonController?.exportVideoToMovies(mp4, job.prompt) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("video_save_movies_button")
                                    ) {
                                        Text(stringResource(R.string.video_save_movies), style = MaterialTheme.typography.labelSmall)
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            scrubberTarget = android.net.Uri.fromFile(mp4) to job.prompt
                                        },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("video_capture_master_still_button")
                                    ) {
                                        Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(R.string.studio_capture_master_still), style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }

                            if (job.statusMessage.contains(ChronosVideoWorker.SINGLE_KEYFRAME_BANNER_MARKER, ignoreCase = true)) {
                                Surface(
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth().testTag("video_single_keyframe_banner")
                                ) {
                                    Text(
                                        text = "Free tier rate-limited to 1 keyframe — animated with multi-angle crop-pan & color shifts. Add a free Cloudflare Workers AI token in Settings for multi-scene HD visuals.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                    )
                                }
                            }
                        }
                    } else if (job.status == "AWAITING_UPSCALE" && linkedCarbonJob != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = job.statusMessage.ifBlank { "Draft Ready for Final Approval" },
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = job.prompt,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                            CarbonJobActionStrip(
                                job = linkedCarbonJob,
                                isAuditing = carbonState.auditingJobId == linkedCarbonJob.jobId,
                                onPromoteDraft = {
                                    carbonController?.requestPromoteDraftApproval(linkedCarbonJob, targetResolution = "1080p")
                                },
                                onRunQaAudit = { carbonController?.runQaAudit(linkedCarbonJob) },
                                onSubmitEdit = { instruction -> carbonController?.requestEditVideoApproval(linkedCarbonJob, instruction) },
                                onContinueNextShot = {
                                    prompt = "Continue seamlessly from previous scene: ${linkedCarbonJob.prompt.take(90)}"
                                },
                                onCancelJob = { carbonController?.cancelJob(linkedCarbonJob.jobId) }
                            )
                        }
                    } else {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(job.prompt, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val vidErr = job.errorMessage ?: "Video generation failed."
                                Text(
                                    text = vidErr,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                                com.example.ui.components.CopyErrorLogButton(
                                    screenTag = "VideoStudio",
                                    module = "CHRONOS_APEX_V",
                                    summary = "$vidErr (duration=${job.durationSeconds}s, aspect=${job.aspectRatio})",
                                    providerOrModel = job.modelUsed.ifBlank { null },
                                    testTag = "video_copy_error_log_button"
                                )
                            }
                        }
                    }
                }
            }
        }

        CarbonReferenceTray(
            references = carbonState.references,
            onCycleRole = { ref ->
                val roles = CarbonReferenceRole.entries
                val next = roles[(roles.indexOf(ref.role) + 1) % roles.size]
                carbonController?.updateReferenceRole(ref.id, next)
            },
            onRemove = { id -> carbonController?.removeReference(id) }
        )

        // Compact quick row: Free Cinema Engine (Unlimited) opt-in toggle + Plan ($0.00) action
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = effectiveFreeCinemaEnabled,
                onClick = {
                    val next = !effectiveFreeCinemaEnabled
                    localFreeCinemaToggle = next
                    videoPrefs.edit().putBoolean("free_cinema_engine_enabled", next).apply()
                    carbonController?.setFreeCinemaEngineEnabled(next)
                },
                label = {
                    Text(
                        text = stringResource(R.string.video_free_cinema_toggle),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                modifier = Modifier
                    .weight(1f, fill = false)
                    .minimumInteractiveComponentSize()
                    .testTag("video_free_cinema_toggle")
            )
            Spacer(Modifier.width(8.dp))
            OutlinedButton(
                onClick = {
                    carbonController?.planOnly(
                        prompt = prompt,
                        durationSec = durationSec.coerceIn(3, 45),
                        aspectRatio = aspectRatio,
                        resolution = resolutionTier,
                        includeAudio = !voiceoverMuted
                    )
                },
                enabled = prompt.isNotBlank() && !carbonState.isPlanning,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.minimumInteractiveComponentSize().testTag("video_plan_director_button")
            ) {
                if (carbonState.isPlanning) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(15.dp))
                }
                Spacer(Modifier.width(4.dp))
                Text("Plan ($0.00)", style = MaterialTheme.typography.labelSmall)
            }
        }

        // Unlimited Prompt Composer
        Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(28.dp))
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    Box {
                        IconButton(
                            onClick = { showAttachMenu = true },
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("video_attach_ref_button")
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = "Attach reference media")
                        }
                        @OptIn(ExperimentalComposeUiApi::class)
                        DropdownMenu(
                            expanded = showAttachMenu,
                            onDismissRequest = { showAttachMenu = false },
                            modifier = Modifier.semantics { testTagsAsResourceId = true }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Attach Image Reference") },
                                onClick = {
                                    showAttachMenu = false
                                    imageRefPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Attach Previous / Ref Video") },
                                onClick = {
                                    showAttachMenu = false
                                    videoRefPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                                }
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 44.dp, max = 160.dp)
                            .padding(vertical = 12.dp, horizontal = 4.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (prompt.isEmpty()) {
                            Text(
                                "Describe your video...",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        BasicTextField(
                            value = prompt,
                            onValueChange = { prompt = it },
                            textStyle = TextStyle(color = MaterialTheme.colorScheme.onBackground, fontSize = 16.sp),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier.fillMaxWidth().testTag("video_prompt_input")
                        )
                    }
                    MagicEnhanceButton(
                        currentPrompt = prompt,
                        mode = EnhancerMode.VIDEO,
                        onEnhanced = { prompt = it },
                        testTag = "video_magic_enhance"
                    )
                    VoiceInputButton(
                        onTranscript = { spoken -> prompt = if (prompt.isBlank()) spoken else "$prompt $spoken" },
                        testTag = "video_mic_button"
                    )
                    IconButton(
                        onClick = { submitVideoJob() },
                        colors = IconButtonDefaults.iconButtonColors(
                            containerColor = if (prompt.isNotBlank()) MaterialTheme.colorScheme.primary else Color.Transparent,
                            contentColor = if (prompt.isNotBlank()) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                        ),
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("video_generate_button")
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Generate video")
                    }
                }
            }
        }
    }

    carbonState.pendingApprovalRequest?.let { pending ->
        CarbonCostApprovalDialog(
            pending = pending,
            onApproveDraft = {
                carbonController?.confirmPaidApproval(
                    renderDraftFirst = true,
                    maxApprovedCostUsd = pending.costEstimate.draftCostUsd + 0.01,
                    onClearedInput = {
                        prompt = ""
                        carbonController.clearReferences()
                    }
                )
            },
            onApproveFinal = {
                carbonController?.confirmPaidApproval(
                    renderDraftFirst = false,
                    maxApprovedCostUsd = pending.costEstimate.finalCostUsd + 0.01,
                    onClearedInput = {
                        prompt = ""
                        carbonController.clearReferences()
                    }
                )
            },
            onStayFreeStoryboard = {
                carbonController?.dismissApprovalDialog()
                carbonController?.selectProviderMode(com.example.ui.state.CarbonVideoUiState.PROVIDER_FREE_STORYBOARD)
                submitVideoJob()
            },
            onDismiss = { carbonController?.dismissApprovalDialog() }
        )
    }

    if (showVideoSettingsSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        @OptIn(ExperimentalComposeUiApi::class)
        ModalBottomSheet(
            onDismissRequest = { showVideoSettingsSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.background,
            modifier = Modifier
                .semantics { testTagsAsResourceId = true }
                .testTag("video_settings_sheet")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "Video Settings",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )

                Text(
                    text = if (configuredCloudProviders.isNotEmpty()) {
                        "Parallel Dual-Director runs automatically — ${configuredCloudProviders.size} cloud API(s) gated by Zero-Spend approval."
                    } else {
                        "Parallel Dual-Director + $0.00 Storyboard-to-Cinema MP4 run automatically."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outline)

                UnifiedSixSlotModelSelector(
                    dropdown = carbonState.videoSixSlotDropdown,
                    selectedSlotId = carbonState.selectedSlotId,
                    freeOnlyMode = carbonState.freeOnlyMode,
                    rescueBanner = carbonState.rescueBanner,
                    executionTrace = carbonState.latestExecutionTrace,
                    testTagPrefix = "video",
                    onSelectSlot = { slot -> carbonController?.selectUnifiedSlot(slot) },
                    onToggleFreeOnly = { enabled -> carbonController?.setFreeOnlyMode(enabled) }
                )

                Text("Thinking Tier (L1–L7)", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = selectedPowerTierWire == "AUTO",
                        onClick = {
                            selectedPowerTierWire = "AUTO"
                            videoPrefs.edit().putString("selected_power_tier", "AUTO").apply()
                        },
                        label = { Text("Auto") },
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("video_tier_auto")
                    )
                    CarbonThinkingTier.entries.forEach { tier ->
                        FilterChip(
                            selected = selectedPowerTierWire == tier.wireId,
                            onClick = {
                                selectedPowerTierWire = tier.wireId
                                videoPrefs.edit().putString("selected_power_tier", tier.wireId).apply()
                                carbonController?.selectCarbonThinkingTier(tier)
                            },
                            label = { Text(tier.code) },
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("video_tier_${tier.code.lowercase()}")
                        )
                    }
                }

                Text("Resolution Tier", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    VIDEO_RESOLUTIONS.forEach { res ->
                        FilterChip(
                            selected = resolutionTier == res,
                            onClick = {
                                resolutionTier = res
                                videoPrefs.edit().putString("resolution_tier", res).apply()
                            },
                            label = { Text(res.uppercase()) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("video_res_${res.lowercase()}")
                        )
                    }
                }

                Text("Aspect Ratio", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("16:9" to "Landscape (16:9)", "9:16" to "Portrait (9:16)", "1:1" to "Square (1:1)").forEach { (ratio, label) ->
                        FilterChip(
                            selected = aspectRatio == ratio,
                            onClick = {
                                aspectRatio = ratio
                                videoPrefs.edit().putString("aspect_ratio", ratio).apply()
                            },
                            label = { Text(label) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("video_aspect_${ratio.replace(":", "_")}")
                        )
                    }
                }

                Text("Visual Style", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ChronosGenre.entries.forEach { genre ->
                        FilterChip(
                            selected = selectedGenre == genre,
                            onClick = {
                                selectedGenre = genre
                                videoPrefs.edit().putString("selected_genre", genre.name).apply()
                            },
                            label = { Text(genre.displayLabel) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("video_genre_${genre.name.lowercase()}")
                        )
                    }
                }

                Text("Duration", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    VIDEO_DURATIONS.forEach { (sec, label) ->
                        FilterChip(
                            selected = durationSec == sec,
                            onClick = {
                                durationSec = sec
                                videoPrefs.edit().putInt("duration_sec", sec).apply()
                            },
                            label = { Text(label) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("video_dur_$sec")
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outline)

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = stringResource(R.string.video_free_cinema_toggle),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = stringResource(R.string.video_free_cinema_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = effectiveFreeCinemaEnabled,
                        onCheckedChange = { checked ->
                            localFreeCinemaToggle = checked
                            videoPrefs.edit().putBoolean("free_cinema_engine_enabled", checked).apply()
                            carbonController?.setFreeCinemaEngineEnabled(checked)
                        },
                        modifier = Modifier.testTag("video_free_cinema_settings_switch")
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = "Voiceover Mute / Ambient Only",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = "Skip spoken narration and render clean silent audio.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = voiceoverMuted,
                        onCheckedChange = { checked ->
                            voiceoverMuted = checked
                            videoPrefs.edit()
                                .putBoolean("voiceover_muted", checked)
                                .putString("audio_mode_preference", if (checked) "SCENIC_AMBIENT" else "NARRATED")
                                .apply()
                        },
                        modifier = Modifier.testTag("video_voiceover_mute_switch")
                    )
                }

                Spacer(Modifier.height(4.dp))
                Button(
                    onClick = { showVideoSettingsSheet = false },
                    modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize().testTag("video_settings_done")
                ) {
                    Text("Done", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    if (showUnifiedVfxSheet) {
        UnifiedVfxAndDepthSheet(
            vfxConfig = sharedVfxConfig,
            onUpdateVfx = { UnifiedStudioSessionBus.updateVfxConfig(it) },
            cameraMotion = selectedCameraMotion,
            onSelectCameraMotion = { selectedCameraMotion = it },
            sfxCue = selectedSfxCue,
            onSelectSfxCue = { selectedSfxCue = it },
            onDismiss = { showUnifiedVfxSheet = false }
        )
    }

    if (showCloudGuideDialog) {
        CloudGpuClimaxGuideDialog(
            onPickVideoClip = {
                UnifiedStudioSessionBus.updateRenderMode(RenderMode.CLOUD_GPU_CLIP_HYBRID)
                videoRefPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
            },
            onDismiss = { showCloudGuideDialog = false }
        )
    }

    scrubberTarget?.let { (clipUri, clipPrompt) ->
        VideoFrameScrubberDialog(
            sourceUri = clipUri,
            initialVfxConfig = sharedVfxConfig,
            outputImagesDir = com.example.media.MediaExportHelper.imagesDir(context),
            outputDepthDir = File(context.filesDir, "depth_cache").apply { mkdirs() },
            onExtractedMasterStill = { extracted, pinChar ->
                val newImgId = UUID.randomUUID().toString()
                val titlePrompt = clipPrompt.ifBlank { "Master Scene Still" }
                scope.launch(Dispatchers.IO) {
                    mediaJobDao.upsertJob(
                        com.example.database.MediaJobEntity(
                            id = newImgId,
                            mediaType = "IMAGE",
                            engineMode = com.example.multimodal.image.LuminaApexXEngine.ENGINE_ID,
                            prompt = titlePrompt,
                            stylePreset = sharedVfxConfig.lutPreset.label,
                            aspectRatio = aspectRatio,
                            status = "COMPLETED",
                            statusMessage = "Captured from Video Studio • Depth & ES3 Graded Master Still",
                            progressPercent = 100,
                            outputFilePath = extracted.imageFile.absolutePath,
                            thumbnailPath = extracted.imageFile.absolutePath,
                            modelUsed = "Master Still Capture + Depth ($0.00)",
                            createdAtEpochMs = System.currentTimeMillis()
                        )
                    )
                }
                val charDna = CharacterDNA(
                    characterId = "master_${newImgId.take(8)}",
                    name = titlePrompt.take(24),
                    promptAnchor = titlePrompt,
                    referenceImageUri = extracted.imageFile.absolutePath
                )
                if (pinChar) {
                    UnifiedStudioSessionBus.pinCharacter(charDna)
                }
                val payload = StudioHandoffPayload(
                    prompt = titlePrompt,
                    imagePath = extracted.imageFile.absolutePath,
                    depthMapPath = extracted.depthFile?.absolutePath,
                    vfxConfig = sharedVfxConfig,
                    characterSheets = if (pinChar) (pinnedCharacters + charDna).distinctBy { it.characterId } else pinnedCharacters,
                    renderMode = sharedRenderMode,
                    pinAsCharacterSheet = pinChar
                )
                scrubberTarget = null
                onCaptureSceneAsMasterStill?.invoke(payload)
            },
            onDismiss = { scrubberTarget = null }
        )
    }

    if (showPresetPacksDialog) {
        SharedPresetPacksDialog(
            packs = carbonState.presetPacks,
            currentPromptPrefix = prompt.take(120),
            currentNegativePrompt = "",
            currentBrandHexCsv = carbonState.subtitleWatermarkConfig.highlightColorHex,
            onApplyPack = { pack ->
                if (pack.promptPrefix.isNotBlank()) {
                    prompt = if (prompt.isBlank()) pack.promptPrefix else "${pack.promptPrefix}, $prompt"
                }
                val mappedLut = CinemaLutPreset.entries.firstOrNull {
                    it.name.equals(pack.lutPreset, ignoreCase = true) || pack.lutPreset in it.name
                } ?: sharedVfxConfig.lutPreset
                val mappedCam = CameraMotion.fromWire(pack.cameraRig)
                selectedCameraMotion = mappedCam
                UnifiedStudioSessionBus.updateVfxConfig(sharedVfxConfig.copy(lutPreset = mappedLut))
                if (pack.characterSeedNote.isNotBlank()) {
                    UnifiedStudioSessionBus.pinCharacter(
                        CharacterDNA(
                            name = pack.name.take(24),
                            promptAnchor = pack.characterSeedNote,
                            paletteHex = pack.brandHexCsv.ifBlank { "#1A73E8,#0F172A,#E2E8F0" }
                        )
                    )
                }
                showPresetPacksDialog = false
            },
            onSaveNewPack = { name, category, desc ->
                carbonController?.saveCurrentAsPresetPack(
                    name = name,
                    category = category,
                    description = desc,
                    currentPromptPrefix = prompt.take(140),
                    currentCameraMotion = selectedCameraMotion,
                    currentLut = sharedVfxConfig.lutPreset
                )
            },
            onDeletePack = { id -> carbonController?.deletePresetPack(id) },
            onImportJson = { raw -> carbonController?.importPresetPacksJson(raw) },
            onRequestExportJson = { carbonController?.exportPresetPacksJson() ?: "{}" },
            onDismiss = { showPresetPacksDialog = false }
        )
    }

    if (showStoryboardDialog) {
        StoryboardDirectorDialog(
            scenes = carbonState.storyboardScenes,
            rerenderingIndex = carbonState.isRerenderingSceneIdx,
            onUpdateScene = { idx, updated -> carbonController?.updateStoryboardScene(idx, updated) },
            onReorderScene = { from, to -> carbonController?.reorderStoryboardScene(from, to) },
            onAddScene = { carbonController?.addStoryboardScene() },
            onRemoveScene = { idx -> carbonController?.removeStoryboardScene(idx) },
            onRerenderScene = { idx ->
                carbonController?.rerenderSingleScene(
                    sceneIndex = idx,
                    promptTitle = prompt.take(48),
                    resolution = resolutionTier,
                    vfxConfig = sharedVfxConfig,
                    renderMode = sharedRenderMode,
                    genre = selectedGenre,
                    characterSheets = pinnedCharacters
                )
            },
            onOpenMotionBrushForScene = { idx -> motionBrushTargetIndex = idx },
            onDismiss = { showStoryboardDialog = false }
        )
    }

    motionBrushTargetIndex?.let { targetIdx ->
        val sceneBrush = carbonState.storyboardScenes.getOrNull(targetIdx)?.motionBrush
            ?: com.sandyos.studio.core.MotionBrushFlow()
        MotionBrushDialog(
            initialFlow = sceneBrush,
            onApply = { updatedBrush ->
                val cur = carbonState.storyboardScenes.getOrNull(targetIdx)
                if (cur != null) {
                    carbonController?.updateStoryboardScene(targetIdx, cur.copy(motionBrush = updatedBrush))
                }
                motionBrushTargetIndex = null
            },
            onDismiss = { motionBrushTargetIndex = null }
        )
    }

    if (showAudioMixerDialog) {
        ThreeTrackAudioMixerDialog(
            mix = carbonState.audioMixSettings,
            isGeneratingAudio = carbonState.isFoleyGenerating,
            lastResult = carbonState.lastFoleyResult,
            onUpdateMix = { carbonController?.updateAudioMix(it) },
            onGenerateFoleyOrBgm = { mode, audioPrompt ->
                carbonController?.generateFoleyOrBgm(mode = mode, prompt = audioPrompt, durationSec = durationSec.coerceIn(4, 15))
            },
            onDismiss = { showAudioMixerDialog = false }
        )
    }

    if (showBeatSyncDialog) {
        BeatSyncDialog(
            analysis = carbonState.beatAnalysis,
            isAnalyzing = carbonState.isAnalyzingBeats,
            onPickAudioTrack = { audioBeatPicker.launch(arrayOf("audio/*")) },
            onSnapStoryboardToBeats = {
                carbonController?.snapStoryboardToBeats(
                    defaultPrompt = prompt,
                    defaultCam = selectedCameraMotion,
                    defaultCue = selectedSfxCue
                )
                showBeatSyncDialog = false
                showStoryboardDialog = true
            },
            onDismiss = { showBeatSyncDialog = false }
        )
    }

    if (showCaptionsDialog) {
        KaraokeSubtitleWatermarkDialog(
            config = carbonState.subtitleWatermarkConfig,
            isAligning = carbonState.isAligningCaptions,
            alignedWordCount = carbonState.alignedCaptions.sumOf { it.words.size },
            onUpdateConfig = { carbonController?.updateSubtitleConfig(it) },
            onRunAiAlign = { carbonController?.runKaraokeCaptionAlign(prompt) },
            onDismiss = { showCaptionsDialog = false }
        )
    }

    if (showGradeLottieDialog) {
        ColorGradingAndLottieDialog(
            vfxConfig = sharedVfxConfig,
            lottieChoice = carbonState.lottieOverlayChoice,
            onUpdateVfx = { UnifiedStudioSessionBus.updateVfxConfig(it) },
            onSelectLottie = { carbonController?.selectLottieOverlay(it) },
            onDismiss = { showGradeLottieDialog = false }
        )
    }

    if (showExportProfileDialog) {
        val latestMp4 = remember(jobs, savedHistory) {
            jobs.firstOrNull { it.status == "COMPLETED" && !it.outputFilePath.isNullOrBlank() }?.outputFilePath
                ?.let { File(it) }?.takeIf { it.exists() && it.length() > 10_000L }
                ?: savedHistory.firstOrNull()?.filePath?.let { File(it) }?.takeIf { it.exists() && it.length() > 10_000L }
        }
        VideoExportProfileDialog(
            profile = carbonState.videoExportProfile,
            isLowRamDevice = carbonState.isLowRamDevice,
            hasCompletedMp4 = latestMp4 != null,
            onUpdateProfile = { prof ->
                carbonController?.updateVideoExportProfile(prof)
                aspectRatio = prof.aspectRatio
                videoPrefs.edit().putString("aspect_ratio", prof.aspectRatio).apply()
            },
            onExportLatestToMovies = {
                latestMp4?.let { carbonController?.exportVideoToMovies(it, prompt.ifBlank { "SandyVideo" }) }
            },
            onDismiss = { showExportProfileDialog = false }
        )
    }
}

@Composable
private fun VideoSignInCtaCard(
    isFirebaseReady: Boolean,
    isAuthBusy: Boolean,
    onSignInWithGoogle: () -> Unit,
    onOpenSettings: (() -> Unit)?
) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
            .testTag("video_signin_cta_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                Text(
                    text = "Unlock $0.00 Cloud AI Keyframes",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Text(
                    text = if (isFirebaseReady) {
                        "Sign in with Google for Gateway storyboard keyframes & 4D planning."
                    } else {
                        "Sign in or add a Gateway Token in Settings for cloud keyframes."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            OutlinedButton(
                enabled = !isAuthBusy,
                onClick = onSignInWithGoogle,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("video_signin_cta_button")
            ) {
                Text(
                    text = when {
                        isAuthBusy -> "Signing in..."
                        isFirebaseReady -> "Sign in with Google"
                        onOpenSettings != null -> "Connect"
                        else -> "Sign in with Google"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

private fun isOnDeviceCinemaBadge(
    modelUsed: String,
    carbonJob: com.example.multimodal.video.CarbonVideoJob?
): Boolean {
    if (carbonJob?.mode == com.example.multimodal.video.CarbonExecutionMode.FREE_DIRECTOR_STORYBOARD_MODE) {
        return true
    }
    return modelUsed.contains("STORYBOARD", ignoreCase = true) ||
        modelUsed.contains("Chronos Cinema", ignoreCase = true) ||
        modelUsed.contains("FREE MODE", ignoreCase = true) ||
        modelUsed.contains("Chronos Apex-V", ignoreCase = true) && !modelUsed.contains("huggingface", ignoreCase = true) &&
        !modelUsed.contains("kling", ignoreCase = true) &&
        !modelUsed.contains("veo", ignoreCase = true) &&
        !modelUsed.contains("gemini", ignoreCase = true) &&
        !modelUsed.contains("Neural Video", ignoreCase = true)
}

@Composable
private fun VideoEngineTierBadge(
    isOnDeviceCinema: Boolean,
    modifier: Modifier = Modifier
) {
    Surface(
        color = if (isOnDeviceCinema) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.primaryContainer
        },
        shape = RoundedCornerShape(999.dp),
        modifier = modifier.testTag("video_engine_tier_badge")
    ) {
        Text(
            text = if (isOnDeviceCinema) {
                stringResource(R.string.video_tier_on_device_cinema)
            } else {
                stringResource(R.string.video_tier_neural_cloud)
            },
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = if (isOnDeviceCinema) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onPrimaryContainer
            },
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}
