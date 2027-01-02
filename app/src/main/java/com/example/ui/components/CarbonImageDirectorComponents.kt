package com.example.ui.components

import android.widget.Toast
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.PersonPin
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.AnnotatedString
import com.example.R
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.multimodal.image.CarbonImageBlueprint
import com.example.multimodal.image.CarbonImageProject
import com.example.multimodal.image.CarbonImageProvidersSnapshot
import com.example.multimodal.image.CarbonImageQaReport
import com.example.multimodal.image.CarbonImageReference
import com.example.multimodal.image.CarbonImageRoutingMode
import com.example.multimodal.image.CarbonSubjectSheet
import com.example.multimodal.image.VisualThinkingMode
import com.example.ui.state.PendingImagePaidApproval
import java.util.Locale

@Composable
fun CarbonImageVisualThinkingBar(
    selectedThinkingMode: VisualThinkingMode,
    providersSnapshot: CarbonImageProvidersSnapshot?,
    projectCount: Int,
    onSelectThinkingMode: (VisualThinkingMode) -> Unit,
    onOpenProjectsSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val paidCount = providersSnapshot?.configuredPaidProviderCount ?: 0

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(999.dp))
                    .clickable { expanded = true }
                    .minimumInteractiveComponentSize()
                    .testTag("carbon_image_thinking_dropdown")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = selectedThinkingMode.shortBadge,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            @OptIn(ExperimentalComposeUiApi::class)
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier.semantics { testTagsAsResourceId = true }
            ) {
                VisualThinkingMode.entries.forEach { mode ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(mode.displayLabel, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                                Text(mode.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        },
                        onClick = {
                            onSelectThinkingMode(mode)
                            expanded = false
                        },
                        modifier = Modifier.testTag("visual_mode_${mode.wireName.lowercase()}")
                    )
                }
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                color = if (paidCount > 0) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.testTag("carbon_image_tier_badge")
            ) {
                Text(
                    text = if (paidCount > 0) "Tier 0 Free + $paidCount Paid" else "Tier 0 FLUX Free ($0)",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (paidCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
            OutlinedButton(
                onClick = onOpenProjectsSheet,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier.minimumInteractiveComponentSize().testTag("carbon_image_projects_button")
            ) {
                Icon(Icons.Outlined.FolderOpen, contentDescription = "Projects", modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("Projects ($projectCount)", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
fun CarbonImageRoutingBar(
    selectedMode: CarbonImageRoutingMode,
    providersSnapshot: CarbonImageProvidersSnapshot?,
    onSelectMode: (CarbonImageRoutingMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val configuredMap = remember(providersSnapshot) {
        providersSnapshot?.providers?.associate { it.provider to it.configured }.orEmpty()
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .testTag("carbon_image_routing_bar"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CarbonImageRoutingMode.entries.forEach { mode ->
            val providerId = when (mode) {
                CarbonImageRoutingMode.GPT_IMAGE_2_6 -> "openai_gpt_image"
                CarbonImageRoutingMode.NANO_BANANA_3 -> "nano_banana_3"
                CarbonImageRoutingMode.IDEOGRAM_4_6 -> "ideogram_4_6"
                CarbonImageRoutingMode.FLUX_3_1 -> "flux_bfl"
                CarbonImageRoutingMode.RECRAFT_V4_1 -> "recraft"
                CarbonImageRoutingMode.META_MUSE_IMAGE_2 -> "meta_muse_image"
                CarbonImageRoutingMode.KLING_IMAGE_4 -> "kling_image"
                CarbonImageRoutingMode.SEEDREAM_5_5 -> "seedream"
                else -> "cloudflare_flux"
            }
            val isReady = configuredMap[providerId] ?: !mode.isPaidTier
            if (!isReady && mode.isPaidTier) return@forEach
            FilterChip(
                selected = selectedMode == mode,
                onClick = { onSelectMode(mode) },
                label = { Text(mode.displayLabel, style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("carbon_img_route_${mode.wireName}")
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CarbonImageDirectorOptionsCard(
    resolutionTier: String,
    outputFormat: String,
    transparentBg: Boolean,
    numberOfImages: Int,
    exactText: String,
    onResolutionChange: (String) -> Unit,
    onFormatChange: (String) -> Unit,
    onTransparentChange: (Boolean) -> Unit,
    onCountChange: (Int) -> Unit,
    onExactTextChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .minimumInteractiveComponentSize()
                    .testTag("carbon_image_options_toggle"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Pro Options: $resolutionTier • ${outputFormat.uppercase()} • ${if (transparentBg) "Alpha" else "Opaque"} • x$numberOfImages",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = "Toggle Pro Options"
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("1K", "2K", "4K", "8K").forEach { res ->
                            FilterChip(
                                selected = resolutionTier == res,
                                onClick = { onResolutionChange(res) },
                                label = { Text(res, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            )
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("png", "webp", "jpeg", "svg").forEach { fmt ->
                            FilterChip(
                                selected = outputFormat == fmt,
                                onClick = { onFormatChange(fmt) },
                                label = { Text(fmt.uppercase(), style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Transparent RGBA", style = MaterialTheme.typography.bodySmall)
                        Switch(checked = transparentBg, onCheckedChange = onTransparentChange)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Batch:", style = MaterialTheme.typography.bodySmall)
                        listOf(1, 2, 4).forEach { cnt ->
                            FilterChip(
                                selected = numberOfImages == cnt,
                                onClick = { onCountChange(cnt) },
                                label = { Text("x$cnt", style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            )
                        }
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.background,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp))
                    ) {
                        Box(modifier = Modifier.padding(10.dp)) {
                            if (exactText.isEmpty()) {
                                Text(
                                    "Exact verbatim headline/label text (optional, any script)...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            BasicTextField(
                                value = exactText,
                                onValueChange = onExactTextChange,
                                textStyle = TextStyle(color = MaterialTheme.colorScheme.onBackground, fontSize = 13.sp),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                modifier = Modifier.fillMaxWidth().testTag("carbon_image_exact_text_input")
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CarbonImageReferenceTray(
    references: List<CarbonImageReference>,
    onCycleRole: (String) -> Unit,
    onRemove: (String) -> Unit,
    maxReferences: Int = 10,
    modifier: Modifier = Modifier
) {
    if (references.isEmpty()) return
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .testTag("carbon_image_reference_tray"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            shape = RoundedCornerShape(999.dp),
            modifier = Modifier.testTag("carbon_image_ref_count_badge")
        ) {
            Text(
                text = "Refs ${references.size}/$maxReferences",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
        references.take(maxReferences).forEach { ref ->
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable { onCycleRole(ref.id) }
                    .minimumInteractiveComponentSize()
                    .testTag("carbon_image_ref_chip_${ref.id}")
            ) {
                Row(
                    modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val subjectTag = if (!ref.subjectId.isNullOrBlank()) " [ID]" else ""
                    Text(
                        text = "${ref.role.displayLabel}$subjectTag: ${ref.label ?: "Ref"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    IconButton(
                        onClick = { onRemove(ref.id) },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Outlined.Close, contentDescription = "Remove reference", modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
fun CarbonImageThinkingCard(
    blueprint: CarbonImageBlueprint,
    warnings: List<String>,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
            .testTag("carbon_image_thinking_card")
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .minimumInteractiveComponentSize(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Visual Director • ${blueprint.thinkingMode.displayLabel}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "${blueprint.intent} • ${blueprint.detectedLanguage} • ${blueprint.thinkEngineUsed}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(blueprint.masterPromptEn))
                        Toast.makeText(context, "Copied compiled Visual Director prompt", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy director prompt", modifier = Modifier.size(18.dp))
                }
            }

            if (warnings.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = warnings.joinToString(" • "),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                    Text("Director Plan: ${blueprint.directorPlan}", style = MaterialTheme.typography.bodySmall)
                    Text("Lighting Rig: ${blueprint.lightingRig}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (blueprint.materials.isNotEmpty()) {
                        Text("Materials: ${blueprint.materials.joinToString(", ")}", style = MaterialTheme.typography.labelSmall)
                    }
                    if (blueprint.exactTypographyTexts.isNotEmpty()) {
                        Text("Exact Text Lock: ${blueprint.exactTypographyTexts.joinToString(", ")}", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                    }
                    Text("Master Prompt: ${blueprint.masterPromptEn}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
fun CarbonImageCostApprovalDialog(
    pending: PendingImagePaidApproval,
    onConfirm: (maxCapUsd: Double) -> Unit,
    onCancel: () -> Unit
) {
    @OptIn(ExperimentalComposeUiApi::class)
    AlertDialog(
        onDismissRequest = onCancel,
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        icon = { Icon(Icons.Outlined.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("Zero-Spend Billing Guard") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Provider: ${pending.provider} (${pending.modelId})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Estimated API Cost: $${String.format(Locale.US, "%.4f", pending.estimatedCostUsd)} USD",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(pending.billingNotes, style = MaterialTheme.typography.bodySmall)
                if (!pending.retentionWarning.isNullOrBlank()) {
                    Text(
                        text = "Notice: ${pending.retentionWarning}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Text(
                    text = "Switch back to Tier 0 FLUX / Lucid Origin for $0.00 unlimited generation.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm((pending.estimatedCostUsd * 1.25).coerceAtLeast(0.05)) },
                modifier = Modifier.testTag("carbon_image_confirm_paid_button")
            ) {
                Text("Approve & Generate")
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel, modifier = Modifier.testTag("carbon_image_cancel_paid_button")) {
                Text("Cancel ($0.00)")
            }
        }
    )
}

@Composable
fun CarbonImageQaAndHandoffStrip(
    qa: CarbonImageQaReport?,
    exactText: String,
    onApplyCanvasTextOverlay: (String) -> Unit,
    onSaveSubjectSheet: () -> Unit,
    onAnimateInVideoStudio: () -> Unit,
    onInspectQa: () -> Unit = {},
    onSurgicalRefine: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (qa != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onInspectQa)
                    .minimumInteractiveComponentSize()
                    .padding(vertical = 2.dp)
                    .testTag("carbon_image_qa_summary_row"),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.Verified, contentDescription = "Inspect Vision QA", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                Text(
                    text = "Vision QA ${qa.overallScore}/100 (${qa.detectedObjects.size} boxes) • ${qa.summary}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            if (!qa.surgicalCorrectionPrompt.isNullOrBlank()) {
                OutlinedButton(
                    onClick = { onSurgicalRefine(qa.surgicalCorrectionPrompt) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("carbon_image_surgical_refine_button")
                ) {
                    Icon(Icons.Outlined.AutoFixHigh, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.image_surgical_refine_cta), style = MaterialTheme.typography.labelSmall)
                }
            }
            if ((qa.recommendAndroidCanvasOverlay || qa.nonLatinTextDetected) && exactText.isNotBlank()) {
                OutlinedButton(
                    onClick = { onApplyCanvasTextOverlay(exactText) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("carbon_image_canvas_overlay_button")
                ) {
                    Icon(Icons.Outlined.AutoFixHigh, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Apply Sharp Canvas Text Overlay", style = MaterialTheme.typography.labelSmall)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedButton(
                onClick = onAnimateInVideoStudio,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.minimumInteractiveComponentSize().testTag("carbon_image_animate_chronos_button")
            ) {
                Icon(Icons.Outlined.Movie, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.studio_animate_in_video), style = MaterialTheme.typography.labelSmall)
            }
            OutlinedButton(
                onClick = onSaveSubjectSheet,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.minimumInteractiveComponentSize().testTag("carbon_image_save_subject_button")
            ) {
                Icon(Icons.Outlined.PersonPin, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("Lock Subject Sheet", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CarbonImageProjectsSheet(
    projects: List<CarbonImageProject>,
    subjects: List<CarbonSubjectSheet>,
    onAttachSubject: (CarbonSubjectSheet) -> Unit,
    onDeleteProject: (String) -> Unit,
    onDismiss: () -> Unit
) {
    @OptIn(ExperimentalComposeUiApi::class)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.semantics { testTagsAsResourceId = true }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag("carbon_image_projects_sheet"),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.Layers, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text("Image Projects & Subject Continuity", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }

            if (subjects.isNotEmpty()) {
                Text("Saved Character / Product Subject Sheets", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    subjects.forEach { sheet ->
                        FilterChip(
                            selected = false,
                            onClick = {
                                onAttachSubject(sheet)
                                onDismiss()
                            },
                            label = { Text("Attach ${sheet.name}", style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        )
                    }
                }
            }

            if (projects.isEmpty()) {
                Text(
                    "No persistent Carbon Image Projects saved yet. Generate an image to track versions & spend.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp)
                )
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(projects, key = { it.projectId }) { proj ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(proj.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        "${proj.versions.size} version(s) • ${proj.aspectRatio} • $${String.format(Locale.US, "%.2f", proj.totalSpentUsd)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                TextButton(onClick = { onDeleteProject(proj.projectId) }) {
                                    Text("Delete", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
