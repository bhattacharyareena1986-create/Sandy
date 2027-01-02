package com.example.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Casino
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.database.StudioPresetPackEntity
import com.example.database.VisualSimilarityMatch
import com.example.media.MediaExportHelper
import com.example.multimodal.image.BokehAndRelightParams
import com.example.multimodal.image.BoundedBitmapDecoder
import com.example.multimodal.image.CarbonImageQaReport
import com.example.multimodal.image.ProTuningConfig
import com.example.multimodal.image.StructuredPromptSpec
import com.example.multimodal.image.TiledSuperResolutionEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * 3-Slot Brand Hex Color Picker Dialog (`IMG-11`).
 */
@Composable
fun BrandHexColorPickerDialog(
    initialHexSlots: List<String>,
    onDismiss: () -> Unit,
    onApply: (List<String>) -> Unit
) {
    var slot0 by remember { mutableStateOf(initialHexSlots.getOrElse(0) { "" }) }
    var slot1 by remember { mutableStateOf(initialHexSlots.getOrElse(1) { "" }) }
    var slot2 by remember { mutableStateOf(initialHexSlots.getOrElse(2) { "" }) }

    val quickSwatches = remember {
        listOf(
            "#FF007F" to 0xFFFF007F.toInt(),
            "#00F5D4" to 0xFF00F5D4.toInt(),
            "#D9381E" to 0xFFD9381E.toInt(),
            "#F4A261" to 0xFFF4A261.toInt(),
            "#1A73E8" to 0xFF1A73E8.toInt(),
            "#0F172A" to 0xFF0F172A.toInt()
        )
    }

    @OptIn(ExperimentalComposeUiApi::class)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.Palette, contentDescription = null)
                Text("Brand Palette (3 Hex Slots)")
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Enter up to 3 #RRGGBB colors injected directly into prompt & gateway metadata:", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(value = slot0, onValueChange = { slot0 = it.take(9) }, label = { Text("Primary #RRGGBB") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("brand_hex_slot_0"))
                OutlinedTextField(value = slot1, onValueChange = { slot1 = it.take(9) }, label = { Text("Secondary #RRGGBB") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("brand_hex_slot_1"))
                OutlinedTextField(value = slot2, onValueChange = { slot2 = it.take(9) }, label = { Text("Accent #RRGGBB") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("brand_hex_slot_2"))
                Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    quickSwatches.forEachIndexed { idx, (hex, argb) ->
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(Color(argb))
                                .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                                .clickable {
                                    when {
                                        slot0.isBlank() -> slot0 = hex
                                        slot1.isBlank() -> slot1 = hex
                                        else -> slot2 = hex
                                    }
                                }
                                .testTag("brand_quick_swatch_$idx")
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cleaned = listOf(slot0, slot1, slot2)
                        .map { it.trim() }
                        .filter { Regex("^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$").matches(it) }
                    onApply(cleaned)
                },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("brand_hex_apply_button")
            ) {
                Text("Apply Colors")
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { onApply(emptyList()) }, modifier = Modifier.minimumInteractiveComponentSize()) { Text("Clear") }
                TextButton(onClick = onDismiss, modifier = Modifier.minimumInteractiveComponentSize()) { Text("Cancel") }
            }
        }
    )
}

/**
 * Structured JSON Prompt Builder Bottom Sheet (`IMG-12`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StructuredPromptBuilderSheet(
    initialSpec: StructuredPromptSpec,
    onDismiss: () -> Unit,
    onApplySpec: (spec: StructuredPromptSpec, syncToComposerText: Boolean) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var subject by remember { mutableStateOf(initialSpec.subject) }
    var pose by remember { mutableStateOf(initialSpec.pose) }
    var lighting by remember { mutableStateOf(initialSpec.lighting) }
    var lens by remember { mutableStateOf(initialSpec.lens) }
    var cameraAngle by remember { mutableStateOf(initialSpec.cameraAngle) }
    var mood by remember { mutableStateOf(initialSpec.mood) }

    @OptIn(ExperimentalComposeUiApi::class)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier
            .semantics { testTagsAsResourceId = true }
            .testTag("structured_prompt_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Structured JSON Prompt Builder", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            OutlinedTextField(value = subject, onValueChange = { subject = it }, label = { Text("Subject") }, modifier = Modifier.fillMaxWidth().testTag("struct_subject"))
            OutlinedTextField(value = pose, onValueChange = { pose = it }, label = { Text("Pose & Action") }, modifier = Modifier.fillMaxWidth().testTag("struct_pose"))
            OutlinedTextField(value = lighting, onValueChange = { lighting = it }, label = { Text("Lighting Rig") }, modifier = Modifier.fillMaxWidth().testTag("struct_lighting"))
            OutlinedTextField(value = lens, onValueChange = { lens = it }, label = { Text("Lens (e.g. 50mm f/1.4)") }, modifier = Modifier.fillMaxWidth().testTag("struct_lens"))
            OutlinedTextField(value = cameraAngle, onValueChange = { cameraAngle = it }, label = { Text("Camera Angle") }, modifier = Modifier.fillMaxWidth().testTag("struct_angle"))
            OutlinedTextField(value = mood, onValueChange = { mood = it }, label = { Text("Mood & Atmosphere") }, modifier = Modifier.fillMaxWidth().testTag("struct_mood"))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f).minimumInteractiveComponentSize()
                ) { Text("Close") }
                Button(
                    onClick = {
                        onApplySpec(
                            StructuredPromptSpec(
                                subject = subject,
                                pose = pose,
                                lighting = lighting,
                                lens = lens,
                                cameraAngle = cameraAngle,
                                mood = mood
                            ),
                            true
                        )
                    },
                    modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("struct_apply_button")
                ) { Text("Sync to Composer") }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

/**
 * Pro Tuning Controls Bottom Sheet (`IMG-13`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProTuningBottomSheet(
    initialConfig: ProTuningConfig,
    isFluxModelSelected: Boolean,
    onDismiss: () -> Unit,
    onApply: (ProTuningConfig) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var seedText by remember { mutableStateOf(initialConfig.seed?.toString().orEmpty()) }
    var seedLocked by remember { mutableStateOf(initialConfig.seedLocked) }
    var steps by remember { mutableIntStateOf(initialConfig.steps) }
    var guidance by remember { mutableFloatStateOf(initialConfig.guidance) }
    var strength by remember { mutableFloatStateOf(initialConfig.strength) }
    var negativePrompt by remember { mutableStateOf(initialConfig.negativePrompt) }

    @OptIn(ExperimentalComposeUiApi::class)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier
            .semantics { testTagsAsResourceId = true }
            .testTag("pro_tuning_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.Tune, contentDescription = null)
                Text("Pro Image Tuning", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = seedText,
                    onValueChange = { raw -> seedText = raw.filter { it.isDigit() }.take(12) },
                    label = { Text("Seed (blank = random)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("pro_seed_input")
                )
                IconButton(
                    onClick = { seedText = Random.nextInt(100_000, 999_999_999).toString() },
                    modifier = Modifier.testTag("pro_seed_randomize")
                ) {
                    Icon(Icons.Outlined.Casino, contentDescription = "Randomize seed")
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Lock Seed Across Renders", style = MaterialTheme.typography.bodySmall)
                Switch(checked = seedLocked, onCheckedChange = { seedLocked = it }, modifier = Modifier.testTag("pro_seed_lock"))
            }

            Text("Steps: $steps", style = MaterialTheme.typography.labelMedium)
            Slider(value = steps.toFloat(), onValueChange = { steps = it.roundToInt() }, valueRange = 4f..32f, modifier = Modifier.fillMaxWidth().testTag("pro_steps_slider"))

            Text("Guidance Scale: ${String.format(java.util.Locale.US, "%.1f", guidance)}", style = MaterialTheme.typography.labelMedium)
            Slider(value = guidance, onValueChange = { guidance = it }, valueRange = 1f..15f, modifier = Modifier.fillMaxWidth().testTag("pro_guidance_slider"))

            Text("Edit / Reference Strength: ${String.format(java.util.Locale.US, "%.2f", strength)}", style = MaterialTheme.typography.labelMedium)
            Slider(value = strength, onValueChange = { strength = it }, valueRange = 0.1f..1f, modifier = Modifier.fillMaxWidth().testTag("pro_strength_slider"))

            OutlinedTextField(
                value = negativePrompt,
                onValueChange = { negativePrompt = it },
                enabled = !isFluxModelSelected,
                label = { Text(if (isFluxModelSelected) "Negative Prompt (Auto-omitted on FLUX)" else "Negative Prompt") },
                modifier = Modifier.fillMaxWidth().testTag("pro_negative_prompt_input"),
                maxLines = 2
            )

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f).minimumInteractiveComponentSize()) { Text("Cancel") }
                Button(
                    onClick = {
                        onApply(
                            ProTuningConfig(
                                seed = seedText.toLongOrNull(),
                                seedLocked = seedLocked,
                                steps = steps,
                                guidance = guidance,
                                strength = strength,
                                negativePrompt = negativePrompt
                            )
                        )
                    },
                    modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("pro_apply_button")
                ) { Text("Apply Tuning") }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

/**
 * Interactive 2.5D Bokeh & Light-Source Drag Relighting Dialog (`IMG-08`).
 */
@Composable
fun BokehRelightDialog(
    sourceImageFile: File,
    onDismiss: () -> Unit,
    onApply: (BokehAndRelightParams) -> Unit
) {
    var bokehRadius by remember { mutableIntStateOf(10) }
    var focalThreshold by remember { mutableFloatStateOf(0.45f) }
    var enableRelight by remember { mutableStateOf(true) }
    var lightX by remember { mutableFloatStateOf(0.35f) }
    var lightY by remember { mutableFloatStateOf(0.25f) }
    var intensity by remember { mutableFloatStateOf(0.65f) }

    val previewBmp = remember(sourceImageFile.absolutePath) {
        BoundedBitmapDecoder.decodeBoundedFile(sourceImageFile, maxEdgePx = 768)
    }
    DisposableEffect(previewBmp) {
        onDispose { previewBmp?.let { if (!it.isRecycled) it.recycle() } }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        title = { Text("Depth Bokeh & 2.5D Relighting") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (previewBmp != null) {
                    val primary = MaterialTheme.colorScheme.primary
                    val aspect = (previewBmp.width.toFloat() / previewBmp.height.coerceAtLeast(1).toFloat()).coerceIn(0.6f, 2f)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(aspect)
                            .clip(RoundedCornerShape(10.dp))
                            .pointerInput(Unit) {
                                detectDragGestures { change, _ ->
                                    change.consume()
                                    lightX = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0.05f, 0.95f)
                                    lightY = (change.position.y / size.height.coerceAtLeast(1)).coerceIn(0.05f, 0.95f)
                                }
                            }
                            .testTag("bokeh_relight_drag_pad")
                    ) {
                        Image(bitmap = previewBmp.asImageBitmap(), contentDescription = "Drag light orb", contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
                        if (enableRelight) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val cx = lightX * size.width
                                val cy = lightY * size.height
                                drawCircle(color = primary.copy(alpha = 0.25f), radius = 34f, center = Offset(cx, cy))
                                drawCircle(color = primary, radius = 12f, center = Offset(cx, cy))
                            }
                        }
                    }
                    Text("Drag orb above to aim 2.5D light source (${(lightX * 100).toInt()}%, ${(lightY * 100).toInt()}%)", style = MaterialTheme.typography.labelSmall)
                }
                Text("Aperture Bokeh Blur: ${bokehRadius}px", style = MaterialTheme.typography.labelSmall)
                Slider(value = bokehRadius.toFloat(), onValueChange = { bokehRadius = it.roundToInt() }, valueRange = 0f..18f, modifier = Modifier.fillMaxWidth())
                Text("Focal Subject Depth Threshold: ${(focalThreshold * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
                Slider(value = focalThreshold, onValueChange = { focalThreshold = it }, valueRange = 0.15f..0.85f, modifier = Modifier.fillMaxWidth())
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Enable 2.5D Relighting", style = MaterialTheme.typography.labelSmall)
                    Switch(checked = enableRelight, onCheckedChange = { enableRelight = it })
                }
                if (enableRelight) {
                    Text("Light Intensity: ${(intensity * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
                    Slider(value = intensity, onValueChange = { intensity = it }, valueRange = 0.1f..1.2f, modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onApply(
                        BokehAndRelightParams(
                            bokehRadiusPx = bokehRadius,
                            focalDepthThreshold = focalThreshold,
                            enableRelight = enableRelight,
                            lightXNorm = lightX,
                            lightYNorm = lightY,
                            lightIntensity = intensity
                        )
                    )
                },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("bokeh_relight_apply")
            ) { Text("Render Depth Pass") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.minimumInteractiveComponentSize()) { Text("Cancel") }
        }
    )
}

/**
 * Draggable Before/After Wipe Curtain Viewer (`IMG-15`).
 */
@Composable
fun BeforeAfterWipeDialog(
    beforeFile: File,
    afterFile: File,
    onDismiss: () -> Unit
) {
    var splitFraction by remember { mutableFloatStateOf(0.5f) }
    val beforeBmp = remember(beforeFile.absolutePath) { BoundedBitmapDecoder.decodeBoundedFile(beforeFile, 1024) }
    val afterBmp = remember(afterFile.absolutePath) { BoundedBitmapDecoder.decodeBoundedFile(afterFile, 1024) }
    DisposableEffect(beforeBmp, afterBmp) {
        onDispose {
            beforeBmp?.let { if (!it.isRecycled) it.recycle() }
            afterBmp?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.Compare, contentDescription = null)
                Text("Before / After Wipe Curtain")
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (beforeBmp != null && afterBmp != null) {
                    val aspect = (afterBmp.width.toFloat() / afterBmp.height.coerceAtLeast(1).toFloat()).coerceIn(0.5f, 2.0f)
                    val dividerColor = MaterialTheme.colorScheme.primary
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(aspect)
                            .clip(RoundedCornerShape(10.dp))
                            .pointerInput(Unit) {
                                detectDragGestures { change, _ ->
                                    change.consume()
                                    splitFraction = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0.05f, 0.95f)
                                }
                            }
                            .testTag("wipe_curtain_box")
                    ) {
                        Image(bitmap = afterBmp.asImageBitmap(), contentDescription = "After image", contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(splitFraction)
                                .fillMaxSize()
                                .clipToBounds()
                        ) {
                            Image(bitmap = beforeBmp.asImageBitmap(), contentDescription = "Before image", contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
                        }
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val x = size.width * splitFraction
                            drawLine(color = dividerColor, start = Offset(x, 0f), end = Offset(x, size.height), strokeWidth = 5f)
                            drawCircle(color = dividerColor, radius = 14f, center = Offset(x, size.height * 0.5f))
                        }
                    }
                    Slider(
                        value = splitFraction,
                        onValueChange = { splitFraction = it },
                        valueRange = 0.05f..0.95f,
                        modifier = Modifier.fillMaxWidth().testTag("wipe_curtain_slider")
                    )
                } else {
                    Text("Unable to decode both images for comparison.")
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss, modifier = Modifier.minimumInteractiveComponentSize()) { Text("Done") }
        }
    )
}

enum class ExportImageFormat(val label: String, val ext: String) {
    PNG_LOSSLESS("PNG Lossless", "png"),
    WEBP("WebP", "webp"),
    JPEG("JPEG", "jpg")
}

/**
 * Custom Export Sheet (`IMG-15`): Format (PNG/WebP/JPEG), Quality %, Scale (1x/2x/4x), Strip EXIF Metadata.
 */
@Composable
fun CustomImageExportDialog(
    sourceFile: File,
    onDismiss: () -> Unit,
    onExportedMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var format by remember { mutableStateOf(ExportImageFormat.PNG_LOSSLESS) }
    var quality by remember { mutableIntStateOf(92) }
    var scale by remember { mutableIntStateOf(1) }
    var stripExif by remember { mutableStateOf(true) }
    var exporting by remember { mutableStateOf(false) }

    @OptIn(ExperimentalComposeUiApi::class)
    AlertDialog(
        onDismissRequest = { if (!exporting) onDismiss() },
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.Download, contentDescription = null)
                Text("Custom Image Export")
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Format:", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ExportImageFormat.entries.forEach { fmt ->
                        FilterChip(
                            selected = format == fmt,
                            onClick = { format = fmt },
                            label = { Text(fmt.label, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("export_fmt_${fmt.ext}")
                        )
                    }
                }
                if (format != ExportImageFormat.PNG_LOSSLESS) {
                    Text("Compression Quality: $quality%", style = MaterialTheme.typography.labelSmall)
                    Slider(value = quality.toFloat(), onValueChange = { quality = it.roundToInt() }, valueRange = 50f..100f)
                }
                Text("Resolution Scale:", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1, 2, 4).forEach { factor ->
                        FilterChip(
                            selected = scale == factor,
                            onClick = { scale = factor },
                            label = { Text("${factor}x") },
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("export_scale_${factor}x")
                        )
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Strip EXIF / Camera Metadata", style = MaterialTheme.typography.bodySmall)
                    Switch(checked = stripExif, onCheckedChange = { stripExif = it }, modifier = Modifier.testTag("export_strip_exif"))
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !exporting,
                onClick = {
                    exporting = true
                    scope.launch {
                        val msg = exportImageWithOptions(context, sourceFile, format, quality, scale, stripExif)
                        exporting = false
                        onExportedMessage(msg)
                        onDismiss()
                    }
                },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("export_confirm_button")
            ) {
                Text(if (exporting) "Exporting..." else "Export to Gallery")
            }
        },
        dismissButton = {
            TextButton(enabled = !exporting, onClick = onDismiss, modifier = Modifier.minimumInteractiveComponentSize()) { Text("Cancel") }
        }
    )
}

private suspend fun exportImageWithOptions(
    context: Context,
    sourceFile: File,
    format: ExportImageFormat,
    quality: Int,
    scale: Int,
    @Suppress("UNUSED_PARAMETER") stripExif: Boolean
): String = withContext(Dispatchers.IO) {
    runCatching {
        val workingFile = if (scale > 1) {
            TiledSuperResolutionEngine.upscaleImageFile(
                context = context,
                sourceFile = sourceFile,
                outputDir = File(context.cacheDir, "export_tmp"),
                requestedScale = scale
            ).getOrNull()?.outputFile ?: sourceFile
        } else {
            sourceFile
        }
        val bmp = BoundedBitmapDecoder.decodeBoundedFile(workingFile, maxEdgePx = 4096)
            ?: error("Could not decode image for export.")
        val tempDir = File(context.cacheDir, "export_tmp").apply { mkdirs() }
        val encodedFile = File(tempDir, "sandy_export_${System.currentTimeMillis()}.${format.ext}")
        // Fresh Bitmap.compress writes clean encoded pixels with zero EXIF headers (satisfies stripExif cleanly).
        FileOutputStream(encodedFile).use { fos ->
            val compressFormat = when (format) {
                ExportImageFormat.PNG_LOSSLESS -> Bitmap.CompressFormat.PNG
                ExportImageFormat.JPEG -> Bitmap.CompressFormat.JPEG
                ExportImageFormat.WEBP -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
            }
            bmp.compress(compressFormat, quality.coerceIn(50, 100), fos)
        }
        if (!bmp.isRecycled) bmp.recycle()
        val uri = MediaExportHelper.saveImageFileToGallery(context, encodedFile).getOrThrow()
        "Exported ${format.label} (${scale}x${if (stripExif) ", EXIF stripped" else ""}) -> $uri"
    }.getOrElse { err ->
        "Export failed: ${err.message ?: "unknown error"}"
    }
}

/**
 * Moondream 3.1 Vision QA + Pointing Bounding Overlay + 1-Tap Surgical Refine Dialog (`IMG-03`).
 */
@Composable
fun VisionQaInspectorDialog(
    imageFile: File,
    report: CarbonImageQaReport,
    onDismiss: () -> Unit,
    onSurgicalRefine: (correctionPrompt: String) -> Unit
) {
    val bmp = remember(imageFile.absolutePath) { BoundedBitmapDecoder.decodeBoundedFile(imageFile, 900) }
    DisposableEffect(bmp) { onDispose { bmp?.let { if (!it.isRecycled) it.recycle() } } }
    val boxColor = MaterialTheme.colorScheme.secondary

    @OptIn(ExperimentalComposeUiApi::class)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        title = { Text("Vision QA: ${report.overallScore}/100") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (bmp != null) {
                    val aspect = (bmp.width.toFloat() / bmp.height.coerceAtLeast(1).toFloat()).coerceIn(0.5f, 2f)
                    Box(modifier = Modifier.fillMaxWidth().aspectRatio(aspect).clip(RoundedCornerShape(10.dp))) {
                        Image(bitmap = bmp.asImageBitmap(), contentDescription = "Vision QA audited frame", contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            report.detectedObjects.forEach { obj ->
                                val left = obj.xMin * size.width
                                val top = obj.yMin * size.height
                                val w = ((obj.xMax - obj.xMin) * size.width).coerceAtLeast(12f)
                                val h = ((obj.yMax - obj.yMin) * size.height).coerceAtLeast(12f)
                                drawRect(color = boxColor, topLeft = Offset(left, top), size = Size(w, h), style = Stroke(width = 3f))
                                drawCircle(color = boxColor, radius = 7f, center = Offset(obj.centerX * size.width, obj.centerY * size.height))
                            }
                        }
                    }
                }
                Text(report.summary, style = MaterialTheme.typography.bodySmall)
                Text(
                    "Clarity ${report.subjectClarity} • Anatomy ${report.anatomyAccuracy} • Text ${report.typographyAccuracy} • Lighting ${report.compositionLighting}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (report.detectedObjects.isNotEmpty()) {
                    Text("Detected Objects: ${report.detectedObjects.joinToString { it.label }}", style = MaterialTheme.typography.labelSmall)
                }
                if (report.defects.isNotEmpty()) {
                    Text("Defects: ${report.defects.joinToString("; ")}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
                report.surgicalCorrectionPrompt?.let { corr ->
                    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(8.dp)) {
                        Text("Surgical Fix: $corr", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(8.dp))
                    }
                }
            }
        },
        confirmButton = {
            val fix = report.surgicalCorrectionPrompt
            if (!fix.isNullOrBlank()) {
                Button(
                    onClick = { onSurgicalRefine(fix) },
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("qa_surgical_refine_button")
                ) {
                    Icon(Icons.Outlined.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("1-Tap Surgical Refine")
                }
            } else {
                Button(onClick = onDismiss, modifier = Modifier.minimumInteractiveComponentSize()) { Text("OK") }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.minimumInteractiveComponentSize()) { Text("Close") }
        }
    )
}

/**
 * EmbeddingGemma-2 Semantic Vault Search Dialog (`IMG-05`).
 */
@Composable
fun SemanticVaultSearchDialog(
    query: String,
    isSearching: Boolean,
    results: List<VisualSimilarityMatch>,
    onQueryChange: (String) -> Unit,
    onRunSearch: () -> Unit,
    onSelectMatch: (VisualSimilarityMatch) -> Unit,
    onDismiss: () -> Unit
) {
    @OptIn(ExperimentalComposeUiApi::class)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.Search, contentDescription = null)
                Text("Semantic Image Search (768-dim)")
            }
        },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        label = { Text("Describe scene, mood, or object") },
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("semantic_search_input")
                    )
                    Button(
                        enabled = !isSearching && query.isNotBlank(),
                        onClick = onRunSearch,
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("semantic_search_go")
                    ) { Text(if (isSearching) "..." else "Go") }
                }
                if (results.isEmpty()) {
                    Text("No indexed matches yet. Generate or search images to populate EmbeddingGemma-2 vault.", style = MaterialTheme.typography.bodySmall)
                } else {
                    results.forEach { match ->
                        Card(
                            onClick = { onSelectMatch(match) },
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier.fillMaxWidth().testTag("semantic_match_${match.entity.jobId}")
                        ) {
                            Row(modifier = Modifier.padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text(match.entity.prompt, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                Spacer(Modifier.width(8.dp))
                                Text("${(match.similarity * 100).toInt()}%", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.minimumInteractiveComponentSize()) { Text("Close") }
        }
    )
}

/**
 * Shared Style & Character Preset Packs Dialog (`SYS-03`).
 */
@Composable
fun SharedPresetPacksDialog(
    packs: List<StudioPresetPackEntity>,
    currentPromptPrefix: String,
    currentNegativePrompt: String,
    currentBrandHexCsv: String,
    onApplyPack: (StudioPresetPackEntity) -> Unit,
    onSaveNewPack: (name: String, category: String, description: String) -> Unit,
    onDeletePack: (String) -> Unit,
    onImportJson: (String) -> Unit,
    onRequestExportJson: suspend () -> String,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var newName by remember { mutableStateOf("") }
    var newCategory by remember { mutableStateOf("HYBRID") }
    var importJsonText by remember { mutableStateOf("") }
    var exportedJson by remember { mutableStateOf<String?>(null) }

    @OptIn(ExperimentalComposeUiApi::class)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        title = { Text("Shared Preset Packs (Image & Video)") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                packs.forEach { pack ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        modifier = Modifier.fillMaxWidth().testTag("preset_pack_card_${pack.id}")
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("${pack.name} (${pack.category})", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                                    Text(pack.description.ifBlank { pack.promptPrefix }, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                if (!pack.isBuiltIn) {
                                    IconButton(onClick = { onDeletePack(pack.id) }) {
                                        Icon(Icons.Outlined.Delete, contentDescription = "Delete preset pack")
                                    }
                                }
                            }
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                Button(
                                    onClick = { onApplyPack(pack) },
                                    modifier = Modifier.minimumInteractiveComponentSize().testTag("apply_pack_${pack.id}")
                                ) { Text("Apply Pack") }
                            }
                        }
                    }
                }

                HorizontalDivider()
                Text("Save Current Look as Shared Pack", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                OutlinedTextField(value = newName, onValueChange = { newName = it }, label = { Text("Pack Name") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("new_pack_name"))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("STYLE", "CHARACTER", "HYBRID").forEach { cat ->
                        FilterChip(
                            selected = newCategory == cat,
                            onClick = { newCategory = cat },
                            label = { Text(cat, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        )
                    }
                }
                Button(
                    enabled = newName.isNotBlank(),
                    onClick = {
                        onSaveNewPack(newName.trim(), newCategory, "Saved from Studio • Hex: $currentBrandHexCsv")
                        newName = ""
                    },
                    modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize().testTag("save_new_pack_button")
                ) { Text("Save Preset Pack") }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { scope.launch { exportedJson = onRequestExportJson() } },
                        modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("export_packs_json")
                    ) { Text("Export JSON") }
                }
                exportedJson?.let { json ->
                    OutlinedTextField(value = json, onValueChange = {}, readOnly = true, label = { Text("Exported Packs JSON") }, maxLines = 4, modifier = Modifier.fillMaxWidth())
                }
                OutlinedTextField(
                    value = importJsonText,
                    onValueChange = { importJsonText = it },
                    label = { Text("Paste Preset Pack JSON to Import") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
                if (importJsonText.isNotBlank()) {
                    Button(
                        onClick = {
                            onImportJson(importJsonText)
                            importJsonText = ""
                        },
                        modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize()
                    ) { Text("Import JSON Packs") }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.minimumInteractiveComponentSize()) { Text("Done") }
        }
    )
}
