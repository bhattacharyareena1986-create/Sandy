package com.sandyos.studio.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sandyos.studio.core.CameraMotion
import com.sandyos.studio.core.CharacterDNA
import com.sandyos.studio.core.ChronosEs3VfxRenderer
import com.sandyos.studio.core.ChronosVfxConfig
import com.sandyos.studio.core.CinemaLutPreset
import com.sandyos.studio.core.CloudHighlightImporter
import com.sandyos.studio.core.CloudflareNeuronBudgetGuard
import com.sandyos.studio.core.DepthEstimator
import com.sandyos.studio.core.DepthModelVariant
import com.sandyos.studio.core.DeviceCapabilityTier
import com.sandyos.studio.core.ExtractedStillResult
import com.sandyos.studio.core.NeuronBatchEstimate
import com.sandyos.studio.core.RenderMode
import com.sandyos.studio.core.SfxCue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

@Composable
fun NeuronBudgetMeterBar(
    estimate: NeuronBatchEstimate,
    activeRenderMode: RenderMode,
    onSwitchToOfflinePath2: () -> Unit,
    modifier: Modifier = Modifier
) {
    val liveSnap by CloudflareNeuronBudgetGuard.liveSnapshot.collectAsState()
    val snap = if (liveSnap != null && (liveSnap?.isServerSynced == true || liveSnap!!.usedNeurons >= estimate.snapshot.usedNeurons)) {
        liveSnap!!
    } else {
        estimate.snapshot
    }
    val progressFrac = if (snap.dailyAllowance <= 0.0) {
        0f
    } else {
        (snap.usedNeurons / snap.dailyAllowance).toFloat().coerceIn(0f, 1f)
    }
    val isLow = snap.remainingNeurons < 1_000.0 || !estimate.canAfford || snap.isAt80PercentWarning

    Surface(
        color = if (isLow || estimate.isHighCostModel) {
            MaterialTheme.colorScheme.tertiaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .border(
                width = 1.dp,
                color = if (snap.isAt80PercentWarning) {
                    MaterialTheme.colorScheme.error
                } else if (isLow) {
                    MaterialTheme.colorScheme.tertiary
                } else {
                    MaterialTheme.colorScheme.outline
                },
                shape = RoundedCornerShape(12.dp)
            )
            .testTag("neuron_budget_meter_bar")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val syncTag = if (snap.isServerSynced) "Live" else "Est"
                Text(
                    text = if (activeRenderMode == RenderMode.OFFLINE_SHADOW_PUPPET_VECTOR) {
                        "Path 2 Active: $0.00 Unlimited (${snap.remainingNeurons.toInt()}N saved)"
                    } else {
                        "CF Neurons ($syncTag): ${snap.usedNeurons.toInt()}/${snap.dailyAllowance.toInt()} (${snap.usedPercent.toInt()}%) • ${estimate.modelCostBadge}"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isLow || estimate.isHighCostModel) {
                        MaterialTheme.colorScheme.onTertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (activeRenderMode != RenderMode.OFFLINE_SHADOW_PUPPET_VECTOR && (isLow || estimate.isHighCostModel)) {
                    TextButton(
                        onClick = onSwitchToOfflinePath2,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("neuron_switch_offline_button")
                    ) {
                        Text("Use $0 Offline", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    }
                } else {
                    Text(
                        text = if (snap.resetUtcLabel.contains("UTC", ignoreCase = true)) snap.resetUtcLabel else "Reset ${snap.resetUtcLabel}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            LinearProgressIndicator(
                progress = { progressFrac },
                color = if (snap.isAt80PercentWarning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(4.dp))
            )
            val alertText = when {
                snap.isAt80PercentWarning ->
                    "Quota Warning: ${snap.usedPercent.toInt()}% daily free Neurons used (${snap.remainingNeurons.toInt()}N left, resets ${snap.resetUtcLabel})."
                activeRenderMode == RenderMode.HYBRID_NEURAL_25D && estimate.recommendationBanner != null ->
                    estimate.recommendationBanner
                else -> null
            }
            if (alertText != null) {
                Text(
                    text = alertText,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (snap.isAt80PercentWarning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onTertiaryContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun ThreePathModeSelector(
    activeMode: RenderMode,
    vfxConfig: ChronosVfxConfig,
    onSelectMode: (RenderMode) -> Unit,
    onOpenVfxAndDepthSheet: () -> Unit,
    onOpenCloudGuide: (() -> Unit)? = null,
    pinnedCharacters: List<CharacterDNA> = emptyList(),
    testTagPrefix: String = "studio",
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .testTag("${testTagPrefix}_three_path_selector"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RenderMode.entries.forEach { mode ->
            FilterChip(
                selected = activeMode == mode,
                onClick = { onSelectMode(mode) },
                label = {
                    Text(
                        text = mode.shortBadge,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1
                    )
                },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("${testTagPrefix}_mode_${mode.wireId}")
            )
        }
        FilterChip(
            selected = false,
            onClick = onOpenVfxAndDepthSheet,
            leadingIcon = {
                Icon(Icons.Outlined.Tune, contentDescription = null, modifier = Modifier.size(14.dp))
            },
            label = {
                Text(
                    text = "ES3 VFX: ${vfxConfig.lutPreset.label}",
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1
                )
            },
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("${testTagPrefix}_vfx_depth_chip")
        )
        if (pinnedCharacters.isNotEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.testTag("${testTagPrefix}_dna_count_badge")
            ) {
                Text(
                    text = "DNA x${pinnedCharacters.size}",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
        if (onOpenCloudGuide != null) {
            TextButton(
                onClick = onOpenCloudGuide,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("${testTagPrefix}_cloud_guide_button")
            ) {
                Text("Climax Guide", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun UnifiedVfxAndDepthSheet(
    vfxConfig: ChronosVfxConfig,
    onUpdateVfx: (ChronosVfxConfig) -> Unit,
    cameraMotion: CameraMotion? = null,
    onSelectCameraMotion: ((CameraMotion) -> Unit)? = null,
    sfxCue: SfxCue? = null,
    onSelectSfxCue: ((SfxCue) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val profile = remember(context) { DeviceCapabilityTier.detectProfile(context) }
    val estimator = remember(context) { DepthEstimator(context) }
    DisposableEffect(estimator) {
        onDispose { estimator.close() }
    }

    var isNeuralInstalled by remember { mutableStateOf(estimator.isNeuralModelInstalled()) }
    var isDownloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }
    var downloadMessage by remember { mutableStateOf<String?>(null) }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    @OptIn(ExperimentalComposeUiApi::class)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.background,
        modifier = Modifier
            .semantics { testTagsAsResourceId = true }
            .testTag("unified_vfx_depth_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Outlined.Layers, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column {
                    Text(
                        text = "OpenGL ES 3.0 VFX & LiteRT Depth",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${profile.tier.displayLabel} • Depth Grid ${profile.tier.depthResolutionPx}px",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline)

            Text("Cinema LUT Grade (ACES Filmic)", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CinemaLutPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = vfxConfig.lutPreset == preset,
                        onClick = { onUpdateVfx(vfxConfig.copy(lutPreset = preset)) },
                        label = { Text(preset.label, style = MaterialTheme.typography.labelSmall) },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("vfx_lut_${preset.name.lowercase()}")
                    )
                }
            }

            VfxSliderRow(
                label = "2.5D Depth Parallax",
                value = vfxConfig.parallaxStrength,
                valueRange = 0f..0.06f,
                displayValue = "${(vfxConfig.parallaxStrength * 1000).toInt()}‰",
                onValueChange = { onUpdateVfx(vfxConfig.copy(parallaxStrength = it)) }
            )
            VfxSliderRow(
                label = "Atmospheric Fog Density",
                value = vfxConfig.fogDensity,
                valueRange = 0f..0.85f,
                displayValue = "${(vfxConfig.fogDensity * 100).toInt()}%",
                onValueChange = { onUpdateVfx(vfxConfig.copy(fogDensity = it)) }
            )
            VfxSliderRow(
                label = "Storm Rain Streaks",
                value = vfxConfig.rainIntensity,
                valueRange = 0f..1f,
                displayValue = "${(vfxConfig.rainIntensity * 100).toInt()}%",
                onValueChange = { onUpdateVfx(vfxConfig.copy(rainIntensity = it)) }
            )
            VfxSliderRow(
                label = "Depth-of-Field Bokeh",
                value = vfxConfig.bokehStrength,
                valueRange = 0f..0.85f,
                displayValue = "${(vfxConfig.bokehStrength * 100).toInt()}%",
                onValueChange = { onUpdateVfx(vfxConfig.copy(bokehStrength = it)) }
            )
            VfxSliderRow(
                label = "Lantern Flicker & Emissive Eyes",
                value = vfxConfig.candleFlicker,
                valueRange = 0f..1f,
                displayValue = "${(vfxConfig.candleFlicker * 100).toInt()}%",
                onValueChange = { onUpdateVfx(vfxConfig.copy(candleFlicker = it, glowEyeMask = if (it > 0.35f) 0.85f else 0.0f)) }
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Burn ES3 Subtitles & Export .SRT", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    Text("Overlays crisp timed captions directly on MP4 + writes .srt file", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(
                    checked = vfxConfig.burnSubtitles,
                    onCheckedChange = { onUpdateVfx(vfxConfig.copy(burnSubtitles = it)) },
                    modifier = Modifier.testTag("vfx_burn_subtitles_switch")
                )
            }

            if (cameraMotion != null && onSelectCameraMotion != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                Text("2.5D Camera Rig Motion", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CameraMotion.entries.forEach { motion ->
                        FilterChip(
                            selected = cameraMotion == motion,
                            onClick = { onSelectCameraMotion(motion) },
                            label = { Text(motion.label, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        )
                    }
                }
            }

            if (sfxCue != null && onSelectSfxCue != null) {
                Text("Sidechain SFX Cue (-8 dB Ducking)", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SfxCue.entries.forEach { cue ->
                        FilterChip(
                            selected = sfxCue == cue,
                            onClick = { onSelectSfxCue(cue) },
                            label = { Text(cue.label, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline)

            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (isNeuralInstalled) {
                            "LiteRT Depth Anything V2 Installed (Active)"
                        } else {
                            "Heuristic Depth Fallback Active (Optional Neural Model)"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "App stays lean out-of-the-box with instant Heuristic Depth. Optionally download quantized INT8 Depth Anything V2 (~26 MB, HTTPS) for neural portrait/silhouette depth.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (isDownloading) {
                        LinearProgressIndicator(
                            progress = { downloadProgress },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    downloadMessage?.let { msg ->
                        Text(msg, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface)
                    }
                    OutlinedButton(
                        enabled = !isDownloading,
                        onClick = {
                            isDownloading = true
                            downloadMessage = "Downloading Depth Anything V2 Small (INT8) over HTTPS..."
                            scope.launch {
                                val res = estimator.downloadOptionalModel(DepthModelVariant.DEPTH_ANYTHING_V2_INT8) { pct ->
                                    downloadProgress = pct
                                }
                                isDownloading = false
                                isNeuralInstalled = estimator.isNeuralModelInstalled()
                                downloadMessage = res.fold(
                                    onSuccess = { "Installed ${it.name} (${it.length() / 1_048_576L} MB)." },
                                    onFailure = { it.localizedMessage ?: "Download skipped — heuristic depth remains ready." }
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("download_litert_depth_button")
                    ) {
                        Icon(Icons.Outlined.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (isNeuralInstalled) "Re-download Neural Depth INT8" else "Download Neural Depth (~26 MB)")
                    }
                }
            }

            Button(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("unified_vfx_done_button")
            ) {
                Text("Apply & Close")
            }
        }
    }
}

@Composable
private fun VfxSliderRow(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    displayValue: String,
    onValueChange: (Float) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)
            Text(displayValue, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange
        )
    }
}

@Composable
fun CloudGpuClimaxGuideDialog(
    onPickVideoClip: () -> Unit,
    onDismiss: () -> Unit
) {
    @OptIn(ExperimentalComposeUiApi::class)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        icon = { Icon(Icons.Outlined.Movie, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("Cloud GPU Climax Workflow ($0.00)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Combine Path 1/2 scenes with zero-cost AI video clips generated in external Cloud GPU notebooks:",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = "1. Run free Wan2.1, CogVideoX, or HunyuanVideo in Google Colab or HuggingFace Spaces.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "2. Save the MP4 highlight to Downloads, then tap 'Import MP4 Clip' below.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "3. In Video Studio: normalize & splice it seamlessly into any 60s chapter with matching LUT + film grain. In Image Studio: scrub any frame to extract a depth-graded Master Still.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onDismiss()
                    onPickVideoClip()
                },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("cloud_guide_import_mp4_button")
            ) {
                Text("Import MP4 Clip")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Text("Close")
            }
        }
    )
}

@Composable
fun VideoFrameScrubberDialog(
    sourceUri: Uri,
    initialVfxConfig: ChronosVfxConfig,
    outputImagesDir: File,
    outputDepthDir: File,
    onExtractedMasterStill: (ExtractedStillResult, pinAsCharacter: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val meta = remember(sourceUri) { CloudHighlightImporter.inspectClip(context, sourceUri) }
    val durationMs = (meta?.durationMs ?: 5_000L).coerceAtLeast(1_000L)

    var scrubMs by remember(sourceUri) { mutableLongStateOf(durationMs / 2L) }
    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var pinAsCharacter by remember { mutableStateOf(true) }
    var isExtracting by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    DisposableEffect(sourceUri) {
        onDispose {
            previewBitmap?.recycle()
            previewBitmap = null
        }
    }

    LaunchedEffect(sourceUri, scrubMs) {
        delay(120L)
        val bmp = CloudHighlightImporter.extractFrameThumbnail(context, sourceUri, scrubMs * 1_000L)
        if (bmp != null) {
            previewBitmap?.recycle()
            previewBitmap = bmp
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    AlertDialog(
        onDismissRequest = { if (!isExtracting) onDismiss() },
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        icon = { Icon(Icons.Outlined.PhotoCamera, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("Capture Scene as Master Still") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = previewBitmap
                    if (bmp != null && !bmp.isRecycled) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Scrubbed video frame preview",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp))
                    }
                }
                Text(
                    text = String.format(Locale.US, "Frame Timestamp: %.2fs / %.2fs", scrubMs / 1000f, durationMs / 1000f),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Slider(
                    value = scrubMs.toFloat().coerceIn(0f, durationMs.toFloat()),
                    onValueChange = { scrubMs = it.toLong() },
                    valueRange = 0f..durationMs.toFloat(),
                    modifier = Modifier.testTag("video_scrubber_slider")
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Pin to CharacterDNA Continuity",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = pinAsCharacter,
                        onCheckedChange = { pinAsCharacter = it },
                        modifier = Modifier.testTag("scrubber_pin_character_switch")
                    )
                }
                errorMsg?.let { err ->
                    Text(err, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isExtracting,
                onClick = {
                    isExtracting = true
                    errorMsg = null
                    scope.launch {
                        val stamp = System.currentTimeMillis()
                        val outImg = File(outputImagesDir, "master_still_$stamp.png")
                        val outDepth = File(outputDepthDir, "master_still_${stamp}_depth.png")
                        val estimator = DepthEstimator(context)
                        val renderer = ChronosEs3VfxRenderer()
                        val res = try {
                            CloudHighlightImporter.extractScrubbedMasterStill(
                                context = context,
                                sourceUri = sourceUri,
                                timestampUs = scrubMs * 1_000L,
                                vfxConfig = initialVfxConfig,
                                outputImageFile = outImg,
                                outputDepthFile = outDepth,
                                depthEstimator = estimator,
                                vfxRenderer = renderer
                            )
                        } finally {
                            estimator.close()
                            renderer.release()
                        }
                        isExtracting = false
                        res.onSuccess { extracted ->
                            onExtractedMasterStill(extracted, pinAsCharacter)
                        }.onFailure { err ->
                            errorMsg = err.localizedMessage ?: "Failed to extract frame."
                        }
                    }
                },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("scrubber_extract_master_still_button")
            ) {
                if (isExtracting) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                }
                Text(if (isExtracting) "Grading..." else "Extract Master Still")
            }
        },
        dismissButton = {
            TextButton(
                enabled = !isExtracting,
                onClick = onDismiss,
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Text("Cancel")
            }
        }
    )
}
