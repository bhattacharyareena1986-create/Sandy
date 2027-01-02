package com.example.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.LinearGradient
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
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
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.res.ResourcesCompat
import com.example.R
import com.example.multimodal.image.BoundedBitmapDecoder
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

private data class NormalizedBrushStroke(
    val points: List<Offset>,
    val brushFraction: Float,
    val isEraser: Boolean
)

/**
 * Interactive Touch-Brush Mask Painter Bottom Sheet (`IMG-02`).
 * Exports both a PNG mask file and an 8-bit grayscale integer mask array (0..255, width <= 256)
 * suitable for Cloudflare DreamShaper-8-LCM `/v1/image/edit` inpainting.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MaskPainterSheet(
    sourceImageFile: File,
    outputDir: File,
    initialPrompt: String,
    onDismiss: () -> Unit,
    onApplyMaskInpaint: (prompt: String, maskPngFile: File?, maskGrayscale: List<Int>?) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val previewBmp = remember(sourceImageFile.absolutePath) {
        BoundedBitmapDecoder.decodeBoundedFile(sourceImageFile, maxEdgePx = 1024)
    }
    DisposableEffect(previewBmp) {
        onDispose { previewBmp?.let { if (!it.isRecycled) it.recycle() } }
    }

    var editPrompt by remember(initialPrompt) { mutableStateOf(initialPrompt) }
    var brushSizePx by remember { mutableFloatStateOf(38f) }
    var isEraser by remember { mutableStateOf(false) }
    val strokes = remember { mutableStateListOf<NormalizedBrushStroke>() }
    var activePoints by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var canvasSize by remember { mutableStateOf(IntSize(1, 1)) }

    @OptIn(ExperimentalComposeUiApi::class)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier
            .semantics { testTagsAsResourceId = true }
            .testTag("mask_painter_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Outlined.Brush, contentDescription = null)
                    Text(
                        text = "Touch-Brush Inpaint Mask",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(
                        onClick = { if (strokes.isNotEmpty()) strokes.removeAt(strokes.lastIndex) },
                        modifier = Modifier.testTag("mask_undo_button")
                    ) {
                        Icon(Icons.Outlined.Undo, contentDescription = "Undo stroke")
                    }
                    IconButton(
                        onClick = { strokes.clear() },
                        modifier = Modifier.testTag("mask_clear_button")
                    ) {
                        Icon(Icons.Outlined.Clear, contentDescription = "Clear mask")
                    }
                }
            }

            if (previewBmp != null) {
                val aspect = (previewBmp.width.toFloat() / previewBmp.height.coerceAtLeast(1).toFloat())
                    .coerceIn(0.45f, 2.2f)
                val maskTint = MaterialTheme.colorScheme.primary
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(aspect)
                        .clip(RoundedCornerShape(12.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
                        .onSizeChanged { canvasSize = it }
                        .pointerInput(brushSizePx, isEraser) {
                            detectDragGestures(
                                onDragStart = { start ->
                                    val w = size.width.coerceAtLeast(1).toFloat()
                                    val h = size.height.coerceAtLeast(1).toFloat()
                                    activePoints = listOf(Offset((start.x / w).coerceIn(0f, 1f), (start.y / h).coerceIn(0f, 1f)))
                                },
                                onDrag = { change, _ ->
                                    change.consume()
                                    val w = size.width.coerceAtLeast(1).toFloat()
                                    val h = size.height.coerceAtLeast(1).toFloat()
                                    val pt = Offset((change.position.x / w).coerceIn(0f, 1f), (change.position.y / h).coerceIn(0f, 1f))
                                    activePoints = activePoints + pt
                                },
                                onDragEnd = {
                                    if (activePoints.isNotEmpty()) {
                                        val frac = brushSizePx / size.width.coerceAtLeast(1).toFloat()
                                        strokes.add(NormalizedBrushStroke(activePoints, frac, isEraser))
                                        activePoints = emptyList()
                                    }
                                },
                                onDragCancel = { activePoints = emptyList() }
                            )
                        }
                        .testTag("mask_painter_canvas")
                ) {
                    Image(
                        bitmap = previewBmp.asImageBitmap(),
                        contentDescription = "Source image for mask painting",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize()
                    )
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        fun drawStrokeList(pts: List<Offset>, widthFrac: Float, erase: Boolean) {
                            if (pts.isEmpty()) return
                            val path = Path().apply {
                                moveTo(pts.first().x * size.width, pts.first().y * size.height)
                                for (i in 1 until pts.size) {
                                    lineTo(pts[i].x * size.width, pts[i].y * size.height)
                                }
                            }
                            val strokeW = (widthFrac * size.width).coerceAtLeast(10f)
                            drawPath(
                                path = path,
                                color = if (erase) Color.Transparent else maskTint.copy(alpha = 0.55f),
                                style = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round)
                            )
                        }
                        strokes.forEach { s ->
                            if (!s.isEraser) drawStrokeList(s.points, s.brushFraction, false)
                        }
                        if (activePoints.isNotEmpty() && !isEraser) {
                            drawStrokeList(activePoints, brushSizePx / canvasSize.width.coerceAtLeast(1).toFloat(), false)
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = !isEraser,
                    onClick = { isEraser = false },
                    label = { Text("Paint Mask") },
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("mask_mode_paint")
                )
                FilterChip(
                    selected = isEraser,
                    onClick = { isEraser = true },
                    label = { Text("Eraser") },
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("mask_mode_erase")
                )
                Text("Size ${brushSizePx.toInt()}px", style = MaterialTheme.typography.labelSmall)
            }

            Slider(
                value = brushSizePx,
                onValueChange = { brushSizePx = it },
                valueRange = 14f..96f,
                modifier = Modifier.fillMaxWidth().testTag("mask_brush_size_slider")
            )

            OutlinedTextField(
                value = editPrompt,
                onValueChange = { editPrompt = it },
                label = { Text("Inpaint / Edit Instruction") },
                placeholder = { Text("Describe what should replace or change in the painted region...") },
                modifier = Modifier.fillMaxWidth().testTag("mask_edit_prompt_input"),
                maxLines = 3
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        onApplyMaskInpaint(editPrompt.trim().ifBlank { "Refine image cleanly" }, null, null)
                    },
                    modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("mask_apply_maskless_button")
                ) {
                    Text("Maskless Edit")
                }
                Button(
                    enabled = strokes.isNotEmpty() && previewBmp != null,
                    onClick = {
                        val bmp = previewBmp ?: return@Button
                        val (maskFile, grayArr) = exportMaskPngAndGrayscale(
                            strokes = strokes.toList(),
                            targetWidth = bmp.width,
                            targetHeight = bmp.height,
                            outputDir = outputDir
                        )
                        onApplyMaskInpaint(
                            editPrompt.trim().ifBlank { "Seamlessly inpaint the masked region" },
                            maskFile,
                            grayArr
                        )
                    },
                    modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("mask_apply_inpaint_button")
                ) {
                    Text("Apply Mask Inpaint")
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

private fun exportMaskPngAndGrayscale(
    strokes: List<NormalizedBrushStroke>,
    targetWidth: Int,
    targetHeight: Int,
    outputDir: File
): Pair<File, List<Int>> {
    outputDir.mkdirs()
    val w = targetWidth.coerceIn(128, 1024)
    val h = targetHeight.coerceIn(128, 1024)
    val maskBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(maskBmp)
    canvas.drawColor(AndroidColor.BLACK)
    val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.STROKE
        strokeCap = AndroidPaint.Cap.ROUND
        strokeJoin = AndroidPaint.Join.ROUND
    }
    strokes.forEach { stroke ->
        if (stroke.points.isEmpty()) return@forEach
        paint.color = if (stroke.isEraser) AndroidColor.BLACK else AndroidColor.WHITE
        paint.strokeWidth = (stroke.brushFraction * w).coerceAtLeast(8f)
        val p = AndroidPath().apply {
            moveTo(stroke.points.first().x * w, stroke.points.first().y * h)
            for (i in 1 until stroke.points.size) {
                lineTo(stroke.points[i].x * w, stroke.points[i].y * h)
            }
        }
        canvas.drawPath(p, paint)
    }

    val maskFile = File(outputDir, "inpaint_mask_${System.currentTimeMillis()}.png")
    FileOutputStream(maskFile).use { fos ->
        maskBmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
    }

    // Compact grayscale mask array (max 128x128 for JSON upload -> DreamShaper-8-LCM)
    val gw = 64
    val gh = 64
    val scaled = Bitmap.createScaledBitmap(maskBmp, gw, gh, true)
    val grayPixels = IntArray(gw * gh)
    scaled.getPixels(grayPixels, 0, gw, 0, 0, gw, gh)
    val grayList = grayPixels.map { AndroidColor.red(it) }
    if (!scaled.isRecycled) scaled.recycle()
    if (!maskBmp.isRecycled) maskBmp.recycle()
    return maskFile to grayList
}

enum class OutpaintTargetPreset(val label: String, val ratioW: Float, val ratioH: Float) {
    WIDE_16_9("16:9 Wide", 16f, 9f),
    VERTICAL_9_16("9:16 Vertical", 9f, 16f),
    PORTRAIT_4_5("4:5 Portrait", 4f, 5f),
    EVEN_MARGIN("Uniform Expand", 0f, 0f)
}

/**
 * Interactive Outpainting / Uncrop Canvas Dialog (`IMG-07`).
 * Expands original image boundaries into 16:9 / 9:16 / 4:5 or custom directional margins and exports
 * the padded base bitmap + inverse white-border outpaint mask for `/v1/image/edit` (`operation = "outpaint"`).
 */
@Composable
fun OutpaintDialog(
    sourceImageFile: File,
    outputDir: File,
    initialPrompt: String,
    onDismiss: () -> Unit,
    onDispatchOutpaint: (prompt: String, expandedBaseFile: File, outpaintMaskFile: File, maskGrayscale: List<Int>) -> Unit
) {
    var preset by remember { mutableStateOf(OutpaintTargetPreset.WIDE_16_9) }
    var expandMarginPct by remember { mutableFloatStateOf(0.25f) }
    var prompt by remember(initialPrompt) { mutableStateOf("$initialPrompt, seamlessly extend surrounding scenery and lighting") }

    @OptIn(ExperimentalComposeUiApi::class)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.CropFree, contentDescription = null)
                Text("Outpaint / Uncrop Canvas")
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Select target uncrop canvas aspect or uniform margin expansion:",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutpaintTargetPreset.entries.forEach { p ->
                        FilterChip(
                            selected = preset == p,
                            onClick = { preset = p },
                            label = { Text(p.label, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("outpaint_preset_${p.name}")
                        )
                    }
                }
                Text("Extra Canvas Expansion: ${(expandMarginPct * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
                Slider(
                    value = expandMarginPct,
                    onValueChange = { expandMarginPct = it },
                    valueRange = 0.10f..0.55f,
                    modifier = Modifier.fillMaxWidth().testTag("outpaint_margin_slider")
                )
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    label = { Text("Outpaint Scene Continuation") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth().testTag("outpaint_prompt_input")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val prepared = prepareOutpaintCanvasFiles(sourceImageFile, outputDir, preset, expandMarginPct)
                    if (prepared != null) {
                        onDispatchOutpaint(prompt.trim(), prepared.first, prepared.second, prepared.third)
                    }
                },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("outpaint_confirm_button")
            ) {
                Text("Extend Frame")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.minimumInteractiveComponentSize()) {
                Text("Cancel")
            }
        }
    )
}

private fun prepareOutpaintCanvasFiles(
    sourceFile: File,
    outputDir: File,
    preset: OutpaintTargetPreset,
    marginPct: Float
): Triple<File, File, List<Int>>? {
    val src = BoundedBitmapDecoder.decodeBoundedFile(sourceFile, maxEdgePx = 768) ?: return null
    try {
        val sw = src.width
        val sh = src.height
        val pad = (maxOf(sw, sh) * marginPct * 0.5f).roundToInt().coerceAtLeast(32)
        val (outW, outH) = when (preset) {
            OutpaintTargetPreset.EVEN_MARGIN -> (sw + pad * 2) to (sh + pad * 2)
            else -> {
                val baseW = sw + pad
                val targetH = (baseW * (preset.ratioH / preset.ratioW)).roundToInt().coerceAtLeast(sh + 32)
                if (targetH >= sh) {
                    baseW to targetH
                } else {
                    val baseH = sh + pad
                    val targetW = (baseH * (preset.ratioW / preset.ratioH)).roundToInt().coerceAtLeast(sw + 32)
                    targetW to baseH
                }
            }
        }
        val finalW = ((outW + 15) / 16 * 16).coerceIn(sw, 1280)
        val finalH = ((outH + 15) / 16 * 16).coerceIn(sh, 1280)
        val offsetX = ((finalW - sw) / 2f).coerceAtLeast(0f)
        val offsetY = ((finalH - sh) / 2f).coerceAtLeast(0f)

        val paddedBmp = Bitmap.createBitmap(finalW, finalH, Bitmap.Config.ARGB_8888)
        val paddedCanvas = AndroidCanvas(paddedBmp)
        paddedCanvas.drawColor(AndroidColor.rgb(24, 24, 28))
        paddedCanvas.drawBitmap(src, offsetX, offsetY, null)

        val maskBmp = Bitmap.createBitmap(finalW, finalH, Bitmap.Config.ARGB_8888)
        val maskCanvas = AndroidCanvas(maskBmp)
        maskCanvas.drawColor(AndroidColor.WHITE) // white = regions to outpaint
        val keepPaint = AndroidPaint().apply { color = AndroidColor.BLACK }
        maskCanvas.drawRect(offsetX, offsetY, offsetX + sw, offsetY + sh, keepPaint)

        outputDir.mkdirs()
        val ts = System.currentTimeMillis()
        val baseOut = File(outputDir, "outpaint_base_$ts.png")
        val maskOut = File(outputDir, "outpaint_mask_$ts.png")
        FileOutputStream(baseOut).use { paddedBmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
        FileOutputStream(maskOut).use { maskBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }

        val scaledMask = Bitmap.createScaledBitmap(maskBmp, 64, 64, true)
        val px = IntArray(64 * 64)
        scaledMask.getPixels(px, 0, 64, 0, 0, 64, 64)
        val gray = px.map { AndroidColor.red(it) }
        if (!scaledMask.isRecycled) scaledMask.recycle()
        if (!paddedBmp.isRecycled) paddedBmp.recycle()
        if (!maskBmp.isRecycled) maskBmp.recycle()
        return Triple(baseOut, maskOut, gray)
    } finally {
        if (!src.isRecycled) src.recycle()
    }
}

enum class PosterFontOption(val label: String, val fontResId: Int) {
    MONTSERRAT("Montserrat", R.font.montserrat),
    PLAYFAIR("Playfair Display", R.font.playfair_display),
    BEBAS("Bebas Neue", R.font.bebas_neue),
    BENGALI("বাংলা (Noto Sans)", R.font.noto_sans_bengali),
    HINDI("हिन्दी (Devanagari)", R.font.noto_sans_devanagari)
}

/**
 * Interactive Native Canvas Poster Typography Overlay Editor (`IMG-10`).
 * Supports Bengali, Hindi, and English static TTF fonts with drag placement, scale, rotation,
 * color swatches, gradient fill, outline stroke, drop shadow, and arc curve rendering.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PosterTypographyEditorDialog(
    sourceImageFile: File,
    outputDir: File,
    initialText: String,
    onDismiss: () -> Unit,
    onSavedOverlay: (File) -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val previewBmp = remember(sourceImageFile.absolutePath) {
        BoundedBitmapDecoder.decodeBoundedFile(sourceImageFile, maxEdgePx = 1024)
    }
    DisposableEffect(previewBmp) {
        onDispose { previewBmp?.let { if (!it.isRecycled) it.recycle() } }
    }

    var text by remember(initialText) { mutableStateOf(initialText.ifBlank { "অদম্য • APEX STUDIO" }) }
    var selectedFont by remember { mutableStateOf(PosterFontOption.BENGALI) }
    var xNorm by remember { mutableFloatStateOf(0.5f) }
    var yNorm by remember { mutableFloatStateOf(0.18f) }
    var scale by remember { mutableFloatStateOf(1.0f) }
    var rotationDeg by remember { mutableFloatStateOf(0f) }
    var arcCurve by remember { mutableFloatStateOf(0f) }
    var useGradient by remember { mutableStateOf(true) }
    var strokeEnabled by remember { mutableStateOf(true) }
    var shadowEnabled by remember { mutableStateOf(true) }
    var selectedColorInt by remember { mutableStateOf(0xFFFFFFFF.toInt()) }

    val colorSwatches = remember {
        listOf(
            0xFFFFFFFF.toInt(),
            0xFFFFD54F.toInt(),
            0xFFFF5252.toInt(),
            0xFF40C4FF.toInt(),
            0xFF69F0AE.toInt(),
            0xFF111111.toInt()
        )
    }

    @OptIn(ExperimentalComposeUiApi::class)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier
            .semantics { testTagsAsResourceId = true }
            .testTag("poster_typography_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.TextFields, contentDescription = null)
                Text("Poster Typography Studio (BN / HI / EN)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }

            if (previewBmp != null) {
                val aspect = (previewBmp.width.toFloat() / previewBmp.height.coerceAtLeast(1).toFloat()).coerceIn(0.45f, 2.2f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(aspect)
                        .clip(RoundedCornerShape(12.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
                        .pointerInput(Unit) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                val w = size.width.coerceAtLeast(1).toFloat()
                                val h = size.height.coerceAtLeast(1).toFloat()
                                xNorm = (xNorm + dragAmount.x / w).coerceIn(0.08f, 0.92f)
                                yNorm = (yNorm + dragAmount.y / h).coerceIn(0.08f, 0.92f)
                            }
                        }
                        .testTag("poster_typography_drag_canvas")
                ) {
                    val liveComposite = remember(
                        previewBmp, text, selectedFont, xNorm, yNorm, scale, rotationDeg, arcCurve, useGradient, strokeEnabled, shadowEnabled, selectedColorInt
                    ) {
                        renderPosterTextComposite(
                            context = context,
                            src = previewBmp,
                            text = text,
                            fontOption = selectedFont,
                            xNorm = xNorm,
                            yNorm = yNorm,
                            scale = scale,
                            rotationDeg = rotationDeg,
                            arcCurve = arcCurve,
                            colorInt = selectedColorInt,
                            useGradient = useGradient,
                            strokeEnabled = strokeEnabled,
                            shadowEnabled = shadowEnabled
                        )
                    }
                    DisposableEffect(liveComposite) {
                        onDispose { if (!liveComposite.isRecycled && liveComposite !== previewBmp) liveComposite.recycle() }
                    }
                    Image(
                        bitmap = liveComposite.asImageBitmap(),
                        contentDescription = "Poster typography live preview — drag text to position",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("Headline / Poster Text (Bengali, Hindi, English)") },
                modifier = Modifier.fillMaxWidth().testTag("poster_text_input"),
                maxLines = 2
            )

            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                PosterFontOption.entries.forEach { fontOpt ->
                    FilterChip(
                        selected = selectedFont == fontOpt,
                        onClick = { selectedFont = fontOpt },
                        label = { Text(fontOpt.label, style = MaterialTheme.typography.labelSmall) },
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("poster_font_${fontOpt.name}")
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Fill:", style = MaterialTheme.typography.labelSmall)
                colorSwatches.forEachIndexed { idx, argb ->
                    Box(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(Color(argb))
                            .border(
                                width = if (selectedColorInt == argb) 3.dp else 1.dp,
                                color = if (selectedColorInt == argb) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                shape = CircleShape
                            )
                            .clickable { selectedColorInt = argb }
                            .testTag("poster_color_swatch_$idx")
                    )
                }
            }

            Text("Scale: ${String.format(java.util.Locale.US, "%.2fx", scale)} • Rotation: ${rotationDeg.toInt()}° • Arc: ${arcCurve.toInt()}", style = MaterialTheme.typography.labelSmall)
            Slider(value = scale, onValueChange = { scale = it }, valueRange = 0.5f..2.2f, modifier = Modifier.fillMaxWidth())
            Slider(value = rotationDeg, onValueChange = { rotationDeg = it }, valueRange = -45f..45f, modifier = Modifier.fillMaxWidth())
            Slider(value = arcCurve, onValueChange = { arcCurve = it }, valueRange = -120f..120f, modifier = Modifier.fillMaxWidth())

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Gradient", style = MaterialTheme.typography.labelSmall)
                    Spacer(Modifier.width(4.dp))
                    Switch(checked = useGradient, onCheckedChange = { useGradient = it })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Stroke", style = MaterialTheme.typography.labelSmall)
                    Spacer(Modifier.width(4.dp))
                    Switch(checked = strokeEnabled, onCheckedChange = { strokeEnabled = it })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Shadow", style = MaterialTheme.typography.labelSmall)
                    Spacer(Modifier.width(4.dp))
                    Switch(checked = shadowEnabled, onCheckedChange = { shadowEnabled = it })
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f).minimumInteractiveComponentSize()
                ) {
                    Text("Cancel")
                }
                Button(
                    enabled = text.isNotBlank() && previewBmp != null,
                    onClick = {
                        val fullSrc = BoundedBitmapDecoder.decodeBoundedFile(sourceImageFile, maxEdgePx = 2048) ?: previewBmp ?: return@Button
                        val rendered = renderPosterTextComposite(
                            context = context,
                            src = fullSrc,
                            text = text,
                            fontOption = selectedFont,
                            xNorm = xNorm,
                            yNorm = yNorm,
                            scale = scale,
                            rotationDeg = rotationDeg,
                            arcCurve = arcCurve,
                            colorInt = selectedColorInt,
                            useGradient = useGradient,
                            strokeEnabled = strokeEnabled,
                            shadowEnabled = shadowEnabled
                        )
                        outputDir.mkdirs()
                        val outFile = File(outputDir, "poster_typo_${System.currentTimeMillis()}.png")
                        FileOutputStream(outFile).use { rendered.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        if (rendered !== fullSrc && !rendered.isRecycled) rendered.recycle()
                        if (fullSrc !== previewBmp && !fullSrc.isRecycled) fullSrc.recycle()
                        onSavedOverlay(outFile)
                    },
                    modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("poster_save_button")
                ) {
                    Text("Bake Typography")
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

private fun renderPosterTextComposite(
    context: android.content.Context,
    src: Bitmap,
    text: String,
    fontOption: PosterFontOption,
    xNorm: Float,
    yNorm: Float,
    scale: Float,
    rotationDeg: Float,
    arcCurve: Float,
    colorInt: Int,
    useGradient: Boolean,
    strokeEnabled: Boolean,
    shadowEnabled: Boolean
): Bitmap {
    val out = src.copy(Bitmap.Config.ARGB_8888, true) ?: return src
    if (text.isBlank()) return out
    val canvas = AndroidCanvas(out)
    val typeface = runCatching { ResourcesCompat.getFont(context, fontOption.fontResId) }.getOrNull()
        ?: Typeface.DEFAULT_BOLD
    val baseSize = (out.width / 11f * scale).coerceIn(22f, 220f)
    val cx = out.width * xNorm
    val cy = out.height * yNorm

    val fillPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        this.typeface = typeface
        textSize = baseSize
        textAlign = AndroidPaint.Align.CENTER
        color = colorInt
        if (useGradient) {
            shader = LinearGradient(
                cx - out.width * 0.25f,
                cy - baseSize,
                cx + out.width * 0.25f,
                cy + baseSize,
                colorInt,
                AndroidColor.rgb(
                    (AndroidColor.red(colorInt) * 0.7f + 85f).roundToInt().coerceIn(0, 255),
                    (AndroidColor.green(colorInt) * 0.7f + 35f).roundToInt().coerceIn(0, 255),
                    (AndroidColor.blue(colorInt) * 0.7f + 115f).roundToInt().coerceIn(0, 255)
                ),
                Shader.TileMode.CLAMP
            )
        }
        if (shadowEnabled) {
            setShadowLayer(baseSize * 0.14f, 0f, baseSize * 0.08f, AndroidColor.argb(210, 0, 0, 0))
        }
    }

    val strokePaint = if (strokeEnabled) {
        AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            textSize = baseSize
            textAlign = AndroidPaint.Align.CENTER
            style = AndroidPaint.Style.STROKE
            strokeWidth = (baseSize * 0.09f).coerceIn(2f, 14f)
            color = if (AndroidColor.red(colorInt) + AndroidColor.green(colorInt) < 200) AndroidColor.WHITE else AndroidColor.BLACK
        }
    } else null

    canvas.save()
    canvas.rotate(rotationDeg, cx, cy)
    if (kotlin.math.abs(arcCurve) < 8f) {
        strokePaint?.let { canvas.drawText(text, cx, cy, it) }
        canvas.drawText(text, cx, cy, fillPaint)
    } else {
        val radius = (out.width * 0.65f / (kotlin.math.abs(arcCurve) / 60f)).coerceIn(out.width * 0.22f, out.width * 3f)
        val arcPath = AndroidPath()
        val rect = if (arcCurve > 0f) {
            RectF(cx - radius, cy, cx + radius, cy + radius * 2f)
        } else {
            RectF(cx - radius, cy - radius * 2f, cx + radius, cy)
        }
        val startAngle = if (arcCurve > 0f) -145f else 145f
        val sweep = if (arcCurve > 0f) 110f else -110f
        arcPath.addArc(rect, startAngle, sweep)
        strokePaint?.let { canvas.drawTextOnPath(text, arcPath, 0f, 0f, it) }
        canvas.drawTextOnPath(text, arcPath, 0f, 0f, fillPaint)
    }
    canvas.restore()
    return out
}
