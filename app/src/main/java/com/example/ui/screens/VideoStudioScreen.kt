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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import com.example.ui.components.CarbonCostApprovalDialog
import com.example.ui.components.CarbonInspectableTraceCard
import com.example.ui.components.CarbonJobActionStrip
import com.example.ui.components.CarbonReferenceTray
import com.example.ui.components.CarbonThinkingGlassCard
import com.example.ui.components.CinematicGenerationLoaderCard
import com.example.ui.components.EnhancerMode
import com.example.ui.components.MagicEnhanceButton
import com.example.ui.components.StarterTemplateGrid
import com.example.ui.components.VIDEO_STARTERS
import com.example.ui.components.VideoPlayerCard
import com.example.ui.components.VoiceInputButton
import com.example.ui.state.CarbonVideoController
import com.example.ui.state.CarbonVideoUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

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
    resetTrigger: Int = 0,
    isSignedInWithGoogle: Boolean = false,
    hasGatewayCredential: Boolean? = null,
    isFirebaseReady: Boolean = false,
    isAuthBusy: Boolean = false,
    onSignInWithGoogle: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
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
    }

    val carbonState by (carbonController?.uiState ?: remember {
        kotlinx.coroutines.flow.MutableStateFlow(CarbonVideoUiState())
    }).collectAsStateWithLifecycle()
    val carbonJobs by (carbonController?.carbonJobs ?: remember {
        kotlinx.coroutines.flow.MutableStateFlow(emptyList())
    }).collectAsStateWithLifecycle()

    val videoPrefs = remember(context) {
        context.getSharedPreferences("chronos_studio_prefs", android.content.Context.MODE_PRIVATE)
    }
    var prompt by remember { mutableStateOf("") }
    LaunchedEffect(initialHandoffPrompt, initialHandoffImagePath) {
        if (!initialHandoffPrompt.isNullOrBlank() || !initialHandoffImagePath.isNullOrBlank()) {
            if (!initialHandoffPrompt.isNullOrBlank()) {
                prompt = initialHandoffPrompt
            }
            if (!initialHandoffImagePath.isNullOrBlank()) {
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
    LaunchedEffect(resetTrigger) {
        if (resetTrigger > 0) {
            prompt = ""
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

    fun submitVideoJob() {
        val clean = prompt.trim()
        if (clean.isEmpty()) return
        requestNotifPermissionIfNeeded()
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
                    carbonThinkingTier = autoTier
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
        val engineHeaderLabel = if (carbonState.selectedProviderMode == CarbonVideoUiState.PROVIDER_FREE_STORYBOARD) {
            "Free Director"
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

        // Clean 2-tab pill row: Jobs (N) & Saved Library (N)
        if (videoHistoryDao != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = !showSavedLibrary,
                    onClick = { showSavedLibrary = false },
                    label = { Text("Jobs (${jobs.size})", style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("video_tab_jobs")
                )
                FilterChip(
                    selected = showSavedLibrary,
                    onClick = { showSavedLibrary = true },
                    label = { Text("Saved Library (${savedHistory.size})", style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("video_tab_library")
                )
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
        } else if (jobs.isEmpty() && carbonState.activePlan == null) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Movie,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(38.dp)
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
                    if (job.isActive && job.status != "AWAITING_UPSCALE") {
                        val ratioFloat = when (job.aspectRatio) {
                            "9:16" -> 9f / 16f
                            "1:1" -> 1f
                            else -> 16f / 9f
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            CinematicGenerationLoaderCard(
                                title = job.statusMessage.ifBlank { job.status },
                                prompt = job.prompt,
                                progressPercent = job.progressPercent,
                                aspectRatioFloat = ratioFloat,
                                subtitle = "Rendering in background • Safe to switch tabs",
                                testTag = "video_job_progress_card",
                                jobKey = job.id
                            )
                            if (linkedCarbonJob != null && !linkedCarbonJob.status.isTerminal) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    TextButton(
                                        enabled = carbonState.cancellingJobId != linkedCarbonJob.jobId,
                                        onClick = { carbonController?.cancelJob(linkedCarbonJob.jobId) },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("video_cancel_active_job_button")
                                    ) {
                                        Text(
                                            text = if (carbonState.cancellingJobId == linkedCarbonJob.jobId) "Cancelling..." else "Cancel Render",
                                            color = MaterialTheme.colorScheme.error,
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                    }
                                }
                            }
                        }
                    } else if ((job.status == "COMPLETED" || job.status == "AWAITING_UPSCALE") && !job.outputFilePath.isNullOrBlank()) {
                        val mp4 = File(job.outputFilePath)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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

        // Compact right-aligned Plan 4D Director Free action (Video Settings live in the slim top header)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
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
                        DropdownMenu(
                            expanded = showAttachMenu,
                            onDismissRequest = { showAttachMenu = false }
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
        ModalBottomSheet(
            onDismissRequest = { showVideoSettingsSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.background,
            modifier = Modifier.testTag("video_settings_sheet")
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

                Text("Engine Mode", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = carbonState.selectedProviderMode == CarbonVideoUiState.PROVIDER_AUTO,
                        onClick = { carbonController?.selectProviderMode(CarbonVideoUiState.PROVIDER_AUTO) },
                        label = { Text("Auto Carbon Fusion") },
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("video_engine_auto")
                    )
                    FilterChip(
                        selected = carbonState.selectedProviderMode == CarbonVideoUiState.PROVIDER_FREE_STORYBOARD,
                        onClick = { carbonController?.selectProviderMode(CarbonVideoUiState.PROVIDER_FREE_STORYBOARD) },
                        label = { Text("Free Director ($0.00)") },
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("video_engine_free")
                    )
                }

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
