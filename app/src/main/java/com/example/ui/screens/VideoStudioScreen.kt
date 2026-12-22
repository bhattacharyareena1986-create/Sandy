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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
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
import com.example.media.ChronosVideoWorker
import com.example.media.MediaExportHelper
import com.example.multimodal.video.ChronosApexVEngine
import com.example.multimodal.video.ChronosGenre
import com.example.data.models.ThinkingLevelOption
import com.example.repositories.ThinkingLevelMode
import com.example.repositories.ThinkingLevelPreferences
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
@Composable
fun VideoStudioScreen(
    mediaJobDao: MediaJobDao,
    hasByokVideoKey: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val jobs by mediaJobDao.observeJobsByType("VIDEO").collectAsStateWithLifecycle(initialValue = emptyList())

    var prompt by remember { mutableStateOf("") }
    var aspectRatio by remember { mutableStateOf("16:9") }
    var durationSec by remember { mutableIntStateOf(30) }
    var selectedGenre by remember { mutableStateOf(ChronosGenre.AUTO) }
    var thinkingLevel by remember(context) {
        mutableStateOf(ThinkingLevelPreferences.load(context, ThinkingLevelMode.VIDEO))
    }
    var referencePath by remember { mutableStateOf<String?>(null) }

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
        scope.launch(Dispatchers.IO) {
            mediaJobDao.upsertJob(entity)
            ChronosVideoWorker.enqueue(context, jobId, chosenLevel)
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

        if (jobs.isEmpty()) {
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
                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(18.dp))
                                .testTag("video_job_progress_card")
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = job.statusMessage.ifBlank { job.status },
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${job.progressPercent}%",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Text(
                                    text = job.prompt,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                LinearProgressIndicator(
                                    progress = { (job.progressPercent.coerceIn(0, 100)) / 100f },
                                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(999.dp))
                                )
                                Text(
                                    text = "Running in background • Safe to minimize app or switch tabs",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else if (job.status == "COMPLETED" && !job.outputFilePath.isNullOrBlank()) {
                        val mp4 = File(job.outputFilePath)
                        if (mp4.exists()) {
                            VideoPlayerCard(
                                videoFile = mp4,
                                title = job.prompt,
                                modelBadge = job.modelUsed.ifBlank { ChronosApexVEngine.DISPLAY_NAME },
                                aspectRatio = job.aspectRatio
                            )
                        }
                    } else {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(job.prompt, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    text = job.errorMessage ?: "Video generation failed.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }
        }

        // Honest automatic routing indicator
        val routeHint = if (durationSec <= 15 && hasByokVideoKey) {
            "Auto-route: BYOK Neural Video Clip (with Free Cinema MP4 fallback)"
        } else {
            "Auto-route: $0.00 Free AI Storyboard-to-Cinema MP4 (Director + FLUX + Voiceover + H.264)"
        }
        Text(
            text = routeHint,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
        )

        // Aspect Ratio & Format chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = aspectRatio == "16:9",
                onClick = { aspectRatio = "16:9" },
                label = { Text("Landscape (16:9)", style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.minimumInteractiveComponentSize()
            )
            FilterChip(
                selected = aspectRatio == "9:16",
                onClick = { aspectRatio = "9:16" },
                label = { Text("Portrait (9:16)", style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.minimumInteractiveComponentSize()
            )
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(8.dp)
            ) {
                Text(
                    "Video (MP4)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)
                )
            }
        }

        // Genre / Anime / 3D / VFX chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ChronosGenre.entries.forEach { genre ->
                FilterChip(
                    selected = selectedGenre == genre,
                    onClick = { selectedGenre = genre },
                    label = { Text(genre.displayLabel, style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("video_genre_${genre.name.lowercase()}")
                )
            }
        }

        // Exact Duration / Timing Selector (5s -> 10 min)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            VIDEO_DURATIONS.forEach { (sec, label) ->
                FilterChip(
                    selected = durationSec == sec,
                    onClick = { durationSec = sec },
                    label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.minimumInteractiveComponentSize()
                )
            }
        }

        if (referencePath != null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Reference image attached", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                TextButton(onClick = { referencePath = null }) { Text("Remove") }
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
}
