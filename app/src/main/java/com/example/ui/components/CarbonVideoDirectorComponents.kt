package com.example.ui.components

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.HighQuality
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.multimodal.video.CarbonExecutionMode
import com.example.multimodal.video.CarbonJobStatus
import com.example.multimodal.video.CarbonProvidersSnapshot
import com.example.multimodal.video.CarbonReferenceMedia
import com.example.multimodal.video.CarbonReferenceRole
import com.example.multimodal.video.CarbonVideoJob
import com.example.multimodal.video.CarbonVideoPlanResult
import com.example.ui.state.CarbonVideoUiState
import com.example.ui.state.PendingPaidApprovalRequest
import java.util.Locale

@Composable
fun CarbonModeAndProviderBar(
    selectedMode: String,
    providersSnapshot: CarbonProvidersSnapshot?,
    onSelectMode: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val configuredProviders = providersSnapshot?.providers?.filter { it.configured }.orEmpty()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag("carbon_mode_provider_bar"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        FilterChip(
            selected = selectedMode == CarbonVideoUiState.PROVIDER_AUTO,
            onClick = { onSelectMode(CarbonVideoUiState.PROVIDER_AUTO) },
            leadingIcon = {
                Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
            },
            label = { Text("Auto Carbon Fusion", style = MaterialTheme.typography.labelSmall) },
            modifier = Modifier.minimumInteractiveComponentSize().testTag("carbon_mode_auto")
        )
        FilterChip(
            selected = selectedMode == CarbonVideoUiState.PROVIDER_FREE_STORYBOARD,
            onClick = { onSelectMode(CarbonVideoUiState.PROVIDER_FREE_STORYBOARD) },
            leadingIcon = {
                Icon(Icons.Outlined.Movie, contentDescription = null, modifier = Modifier.size(16.dp))
            },
            label = { Text("Free Director ($0.00)", style = MaterialTheme.typography.labelSmall) },
            modifier = Modifier.minimumInteractiveComponentSize().testTag("carbon_mode_free")
        )
        configuredProviders.forEach { p ->
            FilterChip(
                selected = selectedMode == p.provider,
                onClick = { onSelectMode(p.provider) },
                label = { Text(p.displayName, style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("carbon_provider_chip_${p.provider}")
            )
        }
        Surface(
            color = if (configuredProviders.isNotEmpty()) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
            shape = RoundedCornerShape(999.dp),
            modifier = Modifier.testTag("carbon_gateway_video_status_badge")
        ) {
            Text(
                text = if (configuredProviders.isNotEmpty()) {
                    "${configuredProviders.size} Cloud Video Ready"
                } else {
                    "Free Director & Storyboard Mode"
                },
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (configuredProviders.isNotEmpty()) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CarbonReferenceTray(
    references: List<CarbonReferenceMedia>,
    onCycleRole: (CarbonReferenceMedia) -> Unit,
    onRemove: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (references.isEmpty()) return
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag("carbon_reference_tray"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        references.forEach { ref ->
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
            ) {
                Row(
                    modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .clickable { onCycleRole(ref) }
                            .minimumInteractiveComponentSize()
                            .padding(vertical = 2.dp)
                    ) {
                        Text(
                            text = "${ref.type.wireName.uppercase()} • ${ref.role.displayLabel}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        val infoLine = buildString {
                            append(ref.label?.take(18) ?: "ref")
                            if (ref.durationSec != null) append(" (${ref.durationSec}s)")
                        }
                        Text(
                            text = infoLine,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = { onRemove(ref.id) },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Remove reference",
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CarbonThinkingGlassCard(
    plan: CarbonVideoPlanResult,
    modifier: Modifier = Modifier
) {
    var expanded by remember(plan.blueprint.title) { mutableStateOf(true) }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
            .testTag("carbon_thinking_glass_card")
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { expanded = !expanded }
                    .minimumInteractiveComponentSize(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "4D Video Director Brain • ${plan.blueprint.intent}",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "${plan.blueprint.title} (${plan.blueprint.shots.size} shots, ${plan.blueprint.targetDurationSec}s, ${plan.mode.badgeLabel})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = if (expanded) "Collapse director plan" else "Expand director plan"
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = plan.zeroSpendNotice,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline)

                    Text(
                        text = "Continuity Bible",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    val cb = plan.blueprint.continuityBible
                    Text(
                        text = "Lighting: ${cb.environmentLighting} • Lens: ${cb.lensAndFilmLook} • Palette: ${cb.colorPalette}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Text(
                        text = "Shot-by-Shot Timeline",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    plan.blueprint.shots.forEach { shot ->
                        Surface(
                            color = MaterialTheme.colorScheme.background,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "Shot ${shot.shotId} (${shot.durationSec}s) • ${shot.cameraMovement}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = shot.subjectAction,
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    text = "Physics: ${shot.physicsConstraints}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    Text(
                        text = "1-Tap Compiled Prompts (Paste into External Video AI Apps Free)",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        plan.blueprint.compiledPrompts.asDisplayPairs().forEach { (label, compiledText) ->
                            OutlinedButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(compiledText))
                                    Toast.makeText(context, "Copied $label prompt", Toast.LENGTH_SHORT).show()
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("copy_compiled_${label.lowercase().replace(" ", "_")}")
                            ) {
                                Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(label, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CarbonCostApprovalDialog(
    pending: PendingPaidApprovalRequest,
    onApproveDraft: () -> Unit,
    onApproveFinal: () -> Unit,
    onStayFreeStoryboard: () -> Unit,
    onDismiss: () -> Unit
) {
    val est = pending.costEstimate
    @OptIn(ExperimentalComposeUiApi::class)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        icon = { Icon(Icons.Outlined.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = {
            Text(
                text = "Zero-Spend Cost Approval",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Provider: ${pending.chosenProvider} (${est.modelId}) • ${pending.targetDurationSec}s ${pending.aspectRatio}",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold
                )
                if (est.supportsDraftFirst && est.draftResolution != null) {
                    Text(
                        text = "Draft (${est.draftResolution}): ~$${String.format(Locale.US, "%.3f", est.draftCostUsd)} USD",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Text(
                    text = "Final (${est.finalResolution}): ~$${String.format(Locale.US, "%.3f", est.finalCostUsd)} USD",
                    style = MaterialTheme.typography.bodySmall
                )
                if (est.notes.isNotBlank()) {
                    Text(
                        text = est.notes,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                est.billingWarnings.forEach { warn ->
                    Text(
                        text = "• $warn",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.End) {
                if (est.supportsDraftFirst) {
                    Button(
                        onClick = onApproveDraft,
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("carbon_approve_draft_btn")
                    ) {
                        Text("Generate Draft ($${String.format(Locale.US, "%.2f", est.draftCostUsd)})")
                    }
                }
                OutlinedButton(
                    onClick = onApproveFinal,
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("carbon_approve_final_btn")
                ) {
                    Text("Render Final ($${String.format(Locale.US, "%.2f", est.finalCostUsd)})")
                }
                TextButton(
                    onClick = onStayFreeStoryboard,
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("carbon_stay_free_btn")
                ) {
                    Text("Stay in Free Storyboard ($0.00)")
                }
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CarbonJobActionStrip(
    job: CarbonVideoJob,
    isAuditing: Boolean,
    onPromoteDraft: () -> Unit,
    onRunQaAudit: () -> Unit,
    onSubmitEdit: (String) -> Unit,
    onContinueNextShot: () -> Unit,
    onCancelJob: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var editDraft by remember(job.jobId) { mutableStateOf("") }
    val supportsEdit = job.mode == CarbonExecutionMode.LIVE_VIDEO_RENDER &&
        (job.provider == "gemini_omni" || job.provider == "meta_muse")

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
            .testTag("carbon_job_action_strip_${job.localJobId}")
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text(
                        text = job.mode.badgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
                Text(
                    text = if (job.estimatedCostUsd > 0.0) {
                        "${job.resolution} • ~$${String.format(Locale.US, "%.2f", job.estimatedCostUsd)}"
                    } else {
                        "${job.resolution} • $0.00 Free"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (job.status == CarbonJobStatus.CONTENT_BLOCKED && job.blockReasons.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().testTag("carbon_content_blocked_banner")
                ) {
                    Text(
                        text = "Blocked by Safety Filter: ${job.blockReasons.joinToString("; ")}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            job.qaReport?.let { qa ->
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().testTag("carbon_qa_report_badge")
                ) {
                    Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Outlined.VerifiedUser, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                            Text(
                                text = "Carbon QA ${qa.overallScore}/100 • Flicker: ${qa.flickerRisk}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        qa.findings.take(2).forEach { f ->
                            Text("• $f", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (!job.status.isTerminal) {
                    OutlinedButton(
                        onClick = onCancelJob,
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("carbon_cancel_job_button")
                    ) {
                        Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Cancel Job")
                    }
                }
                if (job.status == CarbonJobStatus.AWAITING_UPSCALE_APPROVAL) {
                    Button(
                        onClick = onPromoteDraft,
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("carbon_promote_draft_button")
                    ) {
                        Icon(Icons.Outlined.HighQuality, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Promote Draft -> 1080p")
                    }
                }
                if (job.status == CarbonJobStatus.COMPLETED) {
                    OutlinedButton(
                        onClick = onRunQaAudit,
                        enabled = !isAuditing,
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("carbon_audit_quality_button")
                    ) {
                        if (isAuditing) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Outlined.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                        Spacer(Modifier.width(4.dp))
                        Text(if (isAuditing) "Auditing..." else "Audit Quality")
                    }
                    OutlinedButton(
                        onClick = onContinueNextShot,
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("carbon_continue_next_shot_button")
                    ) {
                        Text("Continue Next Shot")
                    }
                }
            }

            if (supportsEdit && job.status == CarbonJobStatus.COMPLETED) {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(22.dp))
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        BasicTextField(
                            value = editDraft,
                            onValueChange = { editDraft = it },
                            textStyle = TextStyle(color = MaterialTheme.colorScheme.onBackground, fontSize = 14.sp),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            decorationBox = { inner ->
                                if (editDraft.isEmpty()) {
                                    Text(
                                        "Edit this video (e.g. add golden dust)...",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                inner()
                            },
                            modifier = Modifier.weight(1f).testTag("carbon_edit_video_input")
                        )
                        IconButton(
                            onClick = {
                                val text = editDraft.trim()
                                if (text.isNotEmpty()) {
                                    editDraft = ""
                                    onSubmitEdit(text)
                                }
                            },
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("carbon_edit_video_send")
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Apply video edit", tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }
}
