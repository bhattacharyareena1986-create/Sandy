package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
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
import com.example.database.MediaJobEntity
import com.example.database.VideoHistoryDao
import com.example.media.ChronosVideoWorker
import com.example.media.MediaExportHelper
import com.example.multimodal.video.ChronosApexVEngine
import com.example.multimodal.video.ChronosGenre
import com.example.data.models.ThinkingLevelOption
import com.example.repositories.ThinkingLevelMode
import com.example.repositories.ThinkingLevelPreferences
import com.example.ui.components.CinematicGenerationLoaderCard
import com.example.ui.components.EnhancerMode
import com.example.ui.components.MagicEnhanceButton
import com.example.ui.components.StarterTemplateGrid
import com.example.ui.components.ThinkingLevelDropdown
import com.example.ui.components.VIDEO_STARTERS
import com.example.ui.components.VideoPlayerCard
import com.example.ui.components.VoiceInputButton
import kotlinx.coroutines.Dispatchers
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

/**
 * Mode 3: CHRONOS APEX-V Video Generation Studio.
 * Single unified flagship cinema super-model automatically routing:
 *  - <= 15s + BYOK Video key -> True Neural Video Clip (Path A)
 *  - $0.00 Free Mode & 1–10 min -> Storyboard-to-Cinema MP4 (Path B)
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VideoStudioScreen(
    mediaJobDao: MediaJobDao,
    hasByokVideoKey: Boolean,
    videoHistoryDao: VideoHistoryDao? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val jobs by mediaJobDao.observeJobsByType("VIDEO").collectAsStateWithLifecycle(initialValue = emptyList())
    val savedHistory by (videoHistoryDao?.observeAllVideos() ?: kotlinx.coroutines.flow.flowOf(emptyList()))
        .collectAsStateWithLifecycle(initialValue = emptyList())
    var showSavedLibrary by remember { mutableStateOf(false) }

    val videoPrefs = remember(context) {
        context.getSharedPreferences("chronos_studio_prefs", android.content.Context.MODE_PRIVATE)
    }
    var prompt by remember { mutableStateOf("") }
    var aspectRatio by remember(videoPrefs) {
        mutableStateOf(videoPrefs.getString("aspect_ratio", "16:9")?.takeIf { it.isNotBlank() } ?: "16:9")
    }
    var durationSec by remember(videoPrefs) {
        mutableIntStateOf(videoPrefs.getInt("duration_sec", 30).coerceIn(5, 600))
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
    var thinkingLevel by remember(context) {
        mutableStateOf(ThinkingLevelPreferences.load(context, ThinkingLevelMode.VIDEO))
    }
    var referencePath by remember { mutableStateOf<String?>(null) }
    var showVideoSettingsSheet by remember { mutableStateOf(false) }

    val refPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                val copied = MediaExportHelper.copyUriToPrivateFile(
                    context,
                    uri,
                    MediaExportHelper.imagesDir(context),
                    "vid_ref"
                )
                withContext(Dispatchers.Main) { referencePath = copied?.absolutePath }
            }
        }
    }

    val notifPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    fun submitVideoJob() {
        val clean = prompt.trim()
        if (clean.isEmpty()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            if (!granted) notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val jobId = UUID.randomUUID().toString()
        val entity = MediaJobEntity(
            id = jobId,
            mediaType = "VIDEO",
            engineMode = ChronosApexVEngine.ENGINE_ID,
            prompt = clean,
            stylePreset = selectedGenre.name,
            aspectRatio = aspectRatio,
            durationSeconds = durationSec,
            status = "DEEP_THINKING",
            statusMessage = "Chronos Deep Thinking: directing storyboard...",
            progressPercent = 3,
            referenceImagePath = referencePath,
            modelUsed = ChronosApexVEngine.DISPLAY_NAME
        )
        prompt = ""
        referencePath = null
        val chosenLevel = thinkingLevel
        val muted = voiceoverMuted
        scope.launch(Dispatchers.IO) {
            mediaJobDao.upsertJob(entity)
            ChronosVideoWorker.enqueue(context, jobId, chosenLevel, voiceoverMuted = muted)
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
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            ThinkingLevelDropdown(
                selected = thinkingLevel,
                onSelect = {
                    thinkingLevel = it
                    ThinkingLevelPreferences.save(context, ThinkingLevelMode.VIDEO, it)
                },
                testTag = "video_thinking_dropdown"
            )
            Text(
                text = ChronosApexVEngine.DISPLAY_NAME,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (videoHistoryDao != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp),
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
        } else if (jobs.isEmpty()) {
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp),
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
                        modifier = Modifier.size(40.dp)
                    )
                    Text(
                        text = ChronosApexVEngine.DISPLAY_NAME,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "Deep-Thinking Film Director + Storyboard-to-Cinema MP4 (10s–10 min, $0.00) or BYOK Neural Clips (≤15s).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    StarterTemplateGrid(
                        templates = VIDEO_STARTERS,
                        onSelect = { starter ->
                            prompt = starter
                        },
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
                items(jobs, key = { it.id }) { job ->
                    if (job.isActive) {
                        val ratioFloat = when (job.aspectRatio) {
                            "9:16" -> 9f / 16f
                            "1:1" -> 1f
                            else -> 16f / 9f
                        }
                        CinematicGenerationLoaderCard(
                            title = job.statusMessage.ifBlank { job.status },
                            prompt = job.prompt,
                            progressPercent = job.progressPercent,
                            aspectRatioFloat = ratioFloat,
                            subtitle = "Rendering in background • Safe to switch tabs",
                            testTag = "video_job_progress_card",
                            jobKey = job.id
                        )
                    } else if (job.status == "COMPLETED" && !job.outputFilePath.isNullOrBlank()) {
                        val mp4 = File(job.outputFilePath)
                        if (mp4.exists() && mp4.length() > 10_000L) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                VideoPlayerCard(
                                    videoFile = mp4,
                                    title = job.prompt,
                                    modelBadge = job.modelUsed.ifBlank { ChronosApexVEngine.DISPLAY_NAME },
                                    aspectRatio = job.aspectRatio
                                )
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
                        } else {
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

        // Sleek single settings pill opening ModalBottomSheet (replaces 3 stacked chip rows)
        val durationLabel = remember(durationSec) {
            VIDEO_DURATIONS.find { it.first == durationSec }?.second ?: "${durationSec}s"
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(999.dp),
                onClick = { showVideoSettingsSheet = true },
                modifier = Modifier
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(999.dp))
                    .minimumInteractiveComponentSize()
                    .testTag("video_settings_pill")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Tune,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = buildString {
                            append("$aspectRatio • $durationLabel • ${selectedGenre.displayLabel}")
                            if (voiceoverMuted) append(" • Muted")
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Icon(
                        imageVector = Icons.Outlined.KeyboardArrowDown,
                        contentDescription = "Open video settings",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            if (referencePath != null) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(999.dp),
                    onClick = { referencePath = null },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text(
                        text = "Ref attached ×",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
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
                    IconButton(
                        onClick = { refPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = "Attach reference image")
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
                    text = if (durationSec <= 15 && hasByokVideoKey) {
                        "Auto-route: BYOK Neural Video Clip (with Free Cinema MP4 fallback)"
                    } else {
                        "Auto-route: $0.00 Free AI Storyboard-to-Cinema MP4"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outline)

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
                            modifier = Modifier.minimumInteractiveComponentSize()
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
                            modifier = Modifier.minimumInteractiveComponentSize()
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
