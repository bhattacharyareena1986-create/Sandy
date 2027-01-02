package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.multimodal.video.AuraVoiceOption
import com.example.multimodal.video.BeatAnalysisResult
import com.example.multimodal.video.TransitionShaderType
import com.sandyos.studio.core.CameraMotion
import com.sandyos.studio.core.MotionBrushFlow
import com.sandyos.studio.core.SceneSpec
import kotlin.math.roundToInt

/**
 * Interactive Multi-Scene Storyboard Editor (`VID-01`, `VID-02`, `VID-06`, `VID-10`, `VID-11`):
 * Reorder shots, edit prompt/dialogue/speaker, configure speed ramp, camera rig, transition shader + duration,
 * and trigger 1-Tap Single-Scene Re-Render & Lossless Splice.
 */
@Composable
fun StoryboardDirectorDialog(
    scenes: List<SceneSpec>,
    rerenderingIndex: Int?,
    onUpdateScene: (Int, SceneSpec) -> Unit,
    onReorderScene: (Int, Int) -> Unit,
    onAddScene: () -> Unit,
    onRemoveScene: (Int) -> Unit,
    onRerenderScene: (Int) -> Unit,
    onOpenMotionBrushForScene: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    @OptIn(ExperimentalComposeUiApi::class)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        androidx.compose.material3.Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier
                .semantics { testTagsAsResourceId = true }
                .fillMaxWidth(0.94f)
                .padding(vertical = 16.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Storyboard Director (${scenes.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    OutlinedButton(
                        onClick = onAddScene,
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("storyboard_add_scene_btn")
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = "Add Scene")
                        Spacer(Modifier.width(4.dp))
                        Text("Shot")
                    }
                }
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                itemsIndexed(scenes, key = { idx, s -> "${idx}_${s.orderIndex}" }) { idx, scene ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        modifier = Modifier.fillMaxWidth().testTag("storyboard_scene_card_$idx")
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Shot #${idx + 1} (${scene.durationSec}s • ${"%.2f".format(scene.speedFactor)}x)",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(
                                        enabled = idx > 0,
                                        onClick = { onReorderScene(idx, idx - 1) },
                                        modifier = Modifier.minimumInteractiveComponentSize().testTag("storyboard_up_$idx")
                                    ) { Icon(Icons.Outlined.ArrowUpward, contentDescription = "Move shot up") }
                                    IconButton(
                                        enabled = idx < scenes.lastIndex,
                                        onClick = { onReorderScene(idx, idx + 1) },
                                        modifier = Modifier.minimumInteractiveComponentSize().testTag("storyboard_down_$idx")
                                    ) { Icon(Icons.Outlined.ArrowDownward, contentDescription = "Move shot down") }
                                    if (scenes.size > 1) {
                                        IconButton(
                                            onClick = { onRemoveScene(idx) },
                                            modifier = Modifier.minimumInteractiveComponentSize().testTag("storyboard_del_$idx")
                                        ) { Icon(Icons.Outlined.Delete, contentDescription = "Delete shot") }
                                    }
                                }
                            }

                            OutlinedTextField(
                                value = scene.prompt,
                                onValueChange = { onUpdateScene(idx, scene.copy(prompt = it)) },
                                label = { Text("Visual Prompt") },
                                maxLines = 2,
                                modifier = Modifier.fillMaxWidth().testTag("storyboard_prompt_$idx")
                            )
                            OutlinedTextField(
                                value = scene.narrationText,
                                onValueChange = { onUpdateScene(idx, scene.copy(narrationText = it, subtitleText = it)) },
                                label = { Text("Dialogue / Voiceover (Multi-Speaker)") },
                                maxLines = 2,
                                modifier = Modifier.fillMaxWidth().testTag("storyboard_narration_$idx")
                            )

                            Text("Speaker Voice", style = MaterialTheme.typography.labelSmall)
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                AuraVoiceOption.entries.forEach { voice ->
                                    FilterChip(
                                        selected = scene.speakerVoiceId == voice.voiceId,
                                        onClick = {
                                            onUpdateScene(
                                                idx,
                                                scene.copy(
                                                    speakerVoiceId = voice.voiceId,
                                                    narrationLanguage = voice.bcp47Language.substringBefore("-")
                                                )
                                            )
                                        },
                                        label = { Text(voice.displayName.substringBefore(" ("), style = MaterialTheme.typography.labelSmall) },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    )
                                }
                            }

                            Text("Camera Rig", style = MaterialTheme.typography.labelSmall)
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                CameraMotion.entries.forEach { cam ->
                                    FilterChip(
                                        selected = scene.cameraMotion == cam,
                                        onClick = { onUpdateScene(idx, scene.copy(cameraMotion = cam)) },
                                        label = { Text(cam.label, style = MaterialTheme.typography.labelSmall) },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    )
                                }
                            }

                            Text("Transition Out (${"%.1f".format(scene.transitionDurationSec)}s)", style = MaterialTheme.typography.labelSmall)
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                TransitionShaderType.entries.forEach { tr ->
                                    FilterChip(
                                        selected = scene.transitionShader.equals(tr.wireId, ignoreCase = true),
                                        onClick = { onUpdateScene(idx, scene.copy(transitionShader = tr.wireId)) },
                                        label = { Text(tr.label, style = MaterialTheme.typography.labelSmall) },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    )
                                }
                            }

                            Text("Duration: ${scene.durationSec}s", style = MaterialTheme.typography.labelSmall)
                            Slider(
                                value = scene.durationSec.toFloat(),
                                onValueChange = { onUpdateScene(idx, scene.copy(durationSec = it.roundToInt().coerceIn(2, 30))) },
                                valueRange = 2f..30f,
                                modifier = Modifier.fillMaxWidth()
                            )

                            Text("Speed Ramp: ${"%.2f".format(scene.speedFactor)}x", style = MaterialTheme.typography.labelSmall)
                            Slider(
                                value = scene.speedFactor,
                                onValueChange = { onUpdateScene(idx, scene.copy(speedFactor = (it * 20f).roundToInt() / 20f)) },
                                valueRange = 0.25f..4.0f,
                                modifier = Modifier.fillMaxWidth()
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedButton(
                                    onClick = { onOpenMotionBrushForScene(idx) },
                                    modifier = Modifier.minimumInteractiveComponentSize().testTag("storyboard_brush_$idx")
                                ) {
                                    Text(if (scene.motionBrush.enabled) "Brush ON" else "Motion Brush", style = MaterialTheme.typography.labelSmall)
                                }
                                Button(
                                    enabled = rerenderingIndex == null,
                                    onClick = { onRerenderScene(idx) },
                                    modifier = Modifier.minimumInteractiveComponentSize().testTag("storyboard_rerender_$idx")
                                ) {
                                    if (rerenderingIndex == idx) {
                                        CircularProgressIndicator(modifier = Modifier.padding(end = 6.dp).height(14.dp).width(14.dp), strokeWidth = 2.dp)
                                    } else {
                                        Icon(Icons.Outlined.Refresh, contentDescription = null)
                                    }
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.video_rerender_scene), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    Button(
                        onClick = onDismiss,
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("storyboard_done_btn")
                    ) {
                        Text("Apply Storyboard")
                    }
                }
            }
        }
    }
}

/**
 * Interactive Regional Motion Brush Canvas (`VID-09`): Drag directional flow vector + configure static pin zone.
 */
@Composable
fun MotionBrushDialog(
    initialFlow: MotionBrushFlow,
    onApply: (MotionBrushFlow) -> Unit,
    onDismiss: () -> Unit
) {
    var enabled by remember(initialFlow) { mutableStateOf(true) }
    var centerX by remember(initialFlow) { mutableFloatStateOf(initialFlow.centerX) }
    var centerY by remember(initialFlow) { mutableFloatStateOf(initialFlow.centerY) }
    var vectorX by remember(initialFlow) { mutableFloatStateOf(initialFlow.vectorX) }
    var vectorY by remember(initialFlow) { mutableFloatStateOf(initialFlow.vectorY) }
    var radius by remember(initialFlow) { mutableFloatStateOf(initialFlow.radius) }
    var strength by remember(initialFlow) { mutableFloatStateOf(initialFlow.strength) }
    var pinStatic by remember(initialFlow) { mutableStateOf(initialFlow.pinStaticMask) }

    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val surfaceColor = MaterialTheme.colorScheme.surfaceVariant
    val outlineColor = MaterialTheme.colorScheme.outline

    @OptIn(ExperimentalComposeUiApi::class)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        title = { Text("Motion Brush & Vector Flow", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Drag inside pad to paint directional motion vector.", style = MaterialTheme.typography.bodySmall)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(170.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(surfaceColor)
                        .border(1.dp, outlineColor, RoundedCornerShape(12.dp))
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { start ->
                                    centerX = (start.x / size.width.coerceAtLeast(1)).coerceIn(0.05f, 0.95f)
                                    centerY = (start.y / size.height.coerceAtLeast(1)).coerceIn(0.05f, 0.95f)
                                },
                                onDrag = { change, drag ->
                                    change.consume()
                                    vectorX = ((change.position.x / size.width.coerceAtLeast(1)) - centerX).coerceIn(-0.8f, 0.8f)
                                    vectorY = ((change.position.y / size.height.coerceAtLeast(1)) - centerY).coerceIn(-0.8f, 0.8f)
                                    if (vectorX == 0f && vectorY == 0f) {
                                        vectorX = (drag.x / 60f).coerceIn(-0.5f, 0.5f)
                                    }
                                }
                            )
                        }
                        .testTag("motion_brush_pad")
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val cx = centerX * size.width
                        val cy = centerY * size.height
                        val radPx = radius * minOf(size.width, size.height)
                        drawCircle(
                            color = (if (pinStatic) secondary else primary).copy(alpha = 0.24f),
                            radius = radPx,
                            center = Offset(cx, cy)
                        )
                        val tipX = (cx + vectorX * size.width * 0.45f).coerceIn(8f, size.width - 8f)
                        val tipY = (cy + vectorY * size.height * 0.45f).coerceIn(8f, size.height - 8f)
                        drawLine(color = primary, start = Offset(cx, cy), end = Offset(tipX, tipY), strokeWidth = 6f)
                        drawCircle(color = primary, radius = 10f, center = Offset(tipX, tipY))
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Enable Brush Flow", style = MaterialTheme.typography.labelMedium)
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Pin Zone Static (No Warp)", style = MaterialTheme.typography.labelMedium)
                    Switch(checked = pinStatic, onCheckedChange = { pinStatic = it })
                }
                Text("Brush Radius: ${(radius * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall)
                Slider(value = radius, onValueChange = { radius = it }, valueRange = 0.08f..0.75f, modifier = Modifier.fillMaxWidth())
                Text("Flow Strength: ${(strength * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall)
                Slider(value = strength, onValueChange = { strength = it }, valueRange = 0.05f..1.0f, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onApply(
                        MotionBrushFlow(
                            enabled = enabled,
                            centerX = centerX,
                            centerY = centerY,
                            radius = radius,
                            vectorX = vectorX,
                            vectorY = vectorY,
                            pinStaticMask = pinStatic,
                            strength = strength
                        )
                    )
                },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("motion_brush_apply")
            ) { Text("Apply Brush") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.minimumInteractiveComponentSize()) { Text("Cancel") }
        }
    )
}

/**
 * Beat-Sync Music Auto-Cut Dialog (`VID-08`): Detects real BPM & onsets from picked audio and snaps scenes to beats.
 */
@Composable
fun BeatSyncDialog(
    analysis: BeatAnalysisResult?,
    isAnalyzing: Boolean,
    onPickAudioTrack: () -> Unit,
    onSnapStoryboardToBeats: () -> Unit,
    onDismiss: () -> Unit
) {
    val barColor = MaterialTheme.colorScheme.primary
    val bgColor = MaterialTheme.colorScheme.surfaceVariant
    @OptIn(ExperimentalComposeUiApi::class)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        title = { Text("Beat-Sync Music Auto-Cut", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    enabled = !isAnalyzing,
                    onClick = onPickAudioTrack,
                    modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize().testTag("beat_sync_pick_audio")
                ) {
                    if (isAnalyzing) {
                        CircularProgressIndicator(modifier = Modifier.padding(end = 8.dp).height(16.dp).width(16.dp), strokeWidth = 2.dp)
                    }
                    Text(if (isAnalyzing) "Analyzing BPM & Onsets..." else "Select Music Track (WAV / MP3 / AAC)")
                }
                if (analysis != null) {
                    Text(
                        text = "Detected Tempo: ${analysis.estimatedBpm} BPM • ${analysis.beatTimestampsMs.size} beats (${analysis.durationMs / 1000L}s)",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("beat_sync_bpm_readout")
                    )
                    val bins = remember(analysis) { analysis.energyCurve.take(48) }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(bgColor)
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize().padding(6.dp)) {
                            val count = bins.size.coerceAtLeast(1)
                            val barW = size.width / count.toFloat()
                            bins.forEachIndexed { i, amp ->
                                val h = (amp.coerceIn(0.08f, 1f) * size.height)
                                drawRect(
                                    color = barColor,
                                    topLeft = Offset(i * barW + 1f, size.height - h),
                                    size = androidx.compose.ui.geometry.Size((barW - 2f).coerceAtLeast(1f), h)
                                )
                            }
                        }
                    }
                } else {
                    Text("Pick any background music file to analyze 20ms RMS onset beats and align storyboard cuts.", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = analysis != null,
                onClick = onSnapStoryboardToBeats,
                modifier = Modifier.minimumInteractiveComponentSize().testTag("beat_sync_snap_btn")
            ) { Text(stringResource(R.string.video_snap_to_beats)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.minimumInteractiveComponentSize()) { Text("Close") }
        }
    )
}
