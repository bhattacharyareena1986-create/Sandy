package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.models.TaskState
import com.example.database.MessageEntity
import com.example.repositories.ConversationRepository
import com.example.ui.theme.AnimatedStatusDot
import com.example.ui.theme.SuperMixedDesign
import com.example.ui.theme.SuperMixedMotion
import com.example.ui.theme.rememberReducedMotion

@Composable
fun MessageBubble(
    message: MessageEntity,
    isLastAssistantMessage: Boolean,
    showRoutingBadge: Boolean,
    onRegenerate: () -> Unit,
    onOpenPreview: (() -> Unit)? = null,
    onAnimateToVideo: ((imagePath: String, prompt: String, aspectRatio: String) -> Unit)? = null,
    onOpenImageStudio: ((prompt: String) -> Unit)? = null,
    onOpenVideoStudio: ((prompt: String, imagePath: String?) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val tokens = SuperMixedDesign.tokens
    val reducedMotion = rememberReducedMotion()
    val isUser = message.role == "user"
    val clipboard = LocalClipboardManager.current
    var showProofPanel by remember(message.id) { mutableStateOf(false) }
    val traces = remember(message.tracesJson) { ConversationRepository.decodeTracesJson(message.tracesJson) }
    val steps = remember(message.stepsJson) { ConversationRepository.decodeStepsJson(message.stepsJson) }
    val activityEvents = remember(message.activityEventsJson) {
        ConversationRepository.decodeActivityEventsJson(message.activityEventsJson)
    }

    val isPersistedInProgress = message.terminalState == "IN_PROGRESS"
    val terminalTaskState = remember(message.terminalState, message.isError) {
        when (message.terminalState) {
            "IN_PROGRESS" -> TaskState.RUNNING
            null -> if (message.isError) TaskState.FAILED else TaskState.COMPLETED
            else -> runCatching { TaskState.valueOf(message.terminalState) }
                .getOrElse { if (message.isError) TaskState.FAILED else TaskState.COMPLETED }
        }
    }
    val hasPreviewArtifact = remember(message.previewHtml, message.artifactsJson) {
        !message.previewHtml.isNullOrBlank() ||
            com.example.workspace.ProjectVersionManager.decodeFilesJson(message.artifactsJson).isNotEmpty()
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
    ) {
        if (isUser) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(topStart = 18.dp, topEnd = 6.dp, bottomStart = 18.dp, bottomEnd = 18.dp),
                modifier = Modifier
                    .widthIn(max = 320.dp)
                    .border(
                        width = 1.dp,
                        color = tokens.colors.primaryAccent.copy(alpha = 0.30f),
                        shape = RoundedCornerShape(topStart = 18.dp, topEnd = 6.dp, bottomStart = 18.dp, bottomEnd = 18.dp)
                    )
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    if (!message.attachmentUri.isNullOrBlank()) {
                        Text(
                            text = "Image attached",
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.colors.primaryAccent,
                            modifier = Modifier.padding(bottom = 4.dp)
                        )
                    }
                    Text(
                        text = message.content,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        } else {
            val containerColor = if (message.isError) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                tokens.colors.surfaceBackground
            }
            val borderColor = if (message.isError) {
                tokens.colors.error.copy(alpha = 0.45f)
            } else {
                tokens.colors.border
            }
            val statusDotColor = taskStateStatusColor(terminalTaskState)
            val statusLabel = if (isPersistedInProgress) {
                "In Progress • Saved"
            } else {
                accessibleTaskStateLabel(terminalTaskState)
            }
            val headerModelName = message.modelDisplayName?.takeIf { it.isNotBlank() }
                ?: if (message.isError) "Engine Notice" else "SUPER MIXED MULTI MODEL"

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(tokens.radii.lg))
                    .background(containerColor)
                    .border(1.dp, borderColor, RoundedCornerShape(tokens.radii.lg))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(tokens.spacing.sm)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        if (message.isError) {
                            Icon(
                                imageVector = Icons.Outlined.ErrorOutline,
                                contentDescription = "Error indicator",
                                tint = tokens.colors.error,
                                modifier = Modifier.size(tokens.icons.md)
                            )
                        } else {
                            Image(
                                painter = painterResource(id = R.drawable.img_super_mixed_logo),
                                contentDescription = "Model emblem",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(CircleShape)
                            )
                        }
                        AnimatedStatusDot(
                            color = statusDotColor,
                            isPulsing = isPersistedInProgress,
                            accessibilityLabel = "Response status: $statusLabel",
                            modifier = Modifier.testTag("message_status_dot_${message.id}")
                        )
                        Text(
                            text = headerModelName,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = if (message.isError) tokens.colors.error else tokens.colors.primaryAccent,
                            modifier = Modifier.testTag("message_model_header_${message.id}")
                        )
                    }
                    Surface(
                        color = tokens.colors.elevatedBackground,
                        shape = RoundedCornerShape(tokens.radii.pill),
                        modifier = Modifier
                            .border(
                                width = 1.dp,
                                color = statusDotColor.copy(alpha = 0.35f),
                                shape = RoundedCornerShape(tokens.radii.pill)
                            )
                            .testTag("message_status_pill_${message.id}")
                    ) {
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (terminalTaskState == TaskState.FAILED || terminalTaskState == TaskState.CANCELLED) {
                                tokens.colors.error
                            } else {
                                tokens.colors.secondaryText
                            },
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }

                val distinctParticipantTraces = remember(traces) { traces.distinctBy { it.modelId } }
                if (!message.isError && (distinctParticipantTraces.size >= 2 || headerModelName == "SUPER MIXED MULTI MODEL") && distinctParticipantTraces.isNotEmpty()) {
                    var fusedExpanded by remember(message.id) { mutableStateOf(false) }
                    val succeededCount = distinctParticipantTraces.count { it.status == "SUCCESS" }
                    Surface(
                        color = tokens.colors.elevatedBackground,
                        shape = RoundedCornerShape(tokens.radii.pill),
                        modifier = Modifier
                            .border(1.dp, tokens.colors.border, RoundedCornerShape(tokens.radii.pill))
                            .clip(RoundedCornerShape(tokens.radii.pill))
                            .minimumInteractiveComponentSize()
                            .clickable { fusedExpanded = !fusedExpanded }
                            .testTag("message_fused_models_chip_${message.id}")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Fused Models ($succeededCount/${distinctParticipantTraces.size} Done)",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = tokens.colors.primaryText
                            )
                            Icon(
                                imageVector = if (fusedExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                contentDescription = if (fusedExpanded) "Hide fused models" else "Show fused models",
                                tint = tokens.colors.secondaryText,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                    AnimatedVisibility(
                        visible = fusedExpanded,
                        enter = SuperMixedMotion.panelEnter(tokens.motion, reducedMotion),
                        exit = SuperMixedMotion.panelExit(tokens.motion, reducedMotion)
                    ) {
                        Surface(
                            color = tokens.colors.secondaryBackground,
                            shape = RoundedCornerShape(tokens.radii.sm),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, tokens.colors.divider, RoundedCornerShape(tokens.radii.sm))
                        ) {
                            Column(
                                modifier = Modifier.padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                distinctParticipantTraces.forEach { trace ->
                                    val badgeStatus = if (trace.status == "SUCCESS") "Done" else "Skipped"
                                    val badgeColor = if (trace.status == "SUCCESS") tokens.colors.success else tokens.colors.secondaryText
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "${trace.providerId.name} • ${trace.modelId}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = tokens.colors.primaryText,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = badgeStatus,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = badgeColor
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                val displayMarkdown = if (isPersistedInProgress && message.content.isBlank()) {
                    "Background generation saved — response is initializing or waiting to resume..."
                } else {
                    message.content
                }
                MarkdownMessageContent(markdown = displayMarkdown)

                if (!message.artifactsJson.isNullOrBlank()) {
                    InlineMediaAttachmentList(
                        artifactsJson = message.artifactsJson,
                        onAnimateToVideo = onAnimateToVideo,
                        onOpenImageStudio = onOpenImageStudio,
                        onOpenVideoStudio = onOpenVideoStudio
                    )
                }

                if (showRoutingBadge && !message.routingSummary.isNullOrBlank()) {
                    Surface(
                        color = tokens.colors.elevatedBackground,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = message.routingSummary,
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.colors.secondaryText,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                // Collapsible Multi-Model Execution, Steps & Activity Proof
                if ((traces.isNotEmpty() || steps.isNotEmpty() || activityEvents.isNotEmpty()) && !message.isError) {
                    Surface(
                        color = tokens.colors.secondaryBackground,
                        shape = RoundedCornerShape(tokens.radii.sm),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, tokens.colors.divider, RoundedCornerShape(tokens.radii.sm))
                            .clip(RoundedCornerShape(tokens.radii.sm))
                            .clickable { showProofPanel = !showProofPanel }
                            .testTag("proof_toggle_${message.id}")
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Verified,
                                        contentDescription = null,
                                        tint = tokens.colors.success,
                                        modifier = Modifier.size(tokens.icons.sm)
                                    )
                                    Text(
                                        text = "Execution Proof (${traces.size} pass${if (traces.size == 1) "" else "es"}, ${steps.size} steps)",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = tokens.colors.primaryText
                                    )
                                }
                                Icon(
                                    imageVector = if (showProofPanel) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                    contentDescription = if (showProofPanel) "Collapse proof" else "Expand proof",
                                    tint = tokens.colors.secondaryText,
                                    modifier = Modifier.size(18.dp)
                                )
                            }

                            AnimatedVisibility(
                                visible = showProofPanel,
                                enter = SuperMixedMotion.panelEnter(tokens.motion, reducedMotion),
                                exit = SuperMixedMotion.panelExit(tokens.motion, reducedMotion)
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    traces.forEach { trace ->
                                        Text(
                                            text = "[${trace.stage}] ${trace.originCompany} (${trace.modelId}) • ${trace.status} • ${trace.latencyMs}ms • ${trace.appliedReasoningConfig}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (trace.status == "SUCCESS") tokens.colors.secondaryText else tokens.colors.error
                                        )
                                    }
                                    if (steps.isNotEmpty()) {
                                        Text(
                                            text = "Steps (${steps.size}):",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = tokens.colors.primaryText
                                        )
                                        steps.forEach { step ->
                                            Text(
                                                text = "• [${step.status.label}] ${step.label}${step.detail?.let { " — $it" }.orEmpty()}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = tokens.colors.secondaryText
                                            )
                                        }
                                    }
                                    if (activityEvents.isNotEmpty()) {
                                        Text(
                                            text = "Activity Events (${activityEvents.size}):",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = tokens.colors.primaryText
                                        )
                                        activityEvents.forEach { ev ->
                                            Text(
                                                text = "• [${ev.kind.label}] ${ev.title}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = tokens.colors.secondaryText
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (hasPreviewArtifact && onOpenPreview != null) {
                        IconButton(
                            onClick = onOpenPreview,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("message_open_preview_${message.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Visibility,
                                contentDescription = "Open in Preview",
                                tint = tokens.colors.primaryAccent,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.size(4.dp))
                    }
                    IconButton(
                        onClick = { clipboard.setText(AnnotatedString(message.content)) },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("copy_response_button_${message.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ContentCopy,
                            contentDescription = "Copy response",
                            tint = tokens.colors.secondaryText,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    if (isLastAssistantMessage) {
                        Spacer(modifier = Modifier.size(4.dp))
                        IconButton(
                            onClick = onRegenerate,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("regenerate_response_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Refresh,
                                contentDescription = "Regenerate response",
                                tint = tokens.colors.secondaryText,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
