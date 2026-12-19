package com.example.ui.components

import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.models.ActivityEventItem
import com.example.data.models.ExecutionStepItem
import com.example.data.models.StepStatus
import com.example.data.models.TaskState
import com.example.data.models.TaskStateMachine
import com.example.ui.theme.AnimatedStatusDot
import com.example.ui.theme.SuperMixedDesign
import com.example.ui.theme.SuperMixedMotion
import com.example.ui.theme.rememberReducedMotion
import kotlinx.coroutines.delay

/**
 * Expandable Thinking & Step-Progress Drawer driven strictly by real backend execution events.
 * Displays live monotonic elapsed duration ("Thinking..." / "Thought for Xm Ys"), real workspace file
 * counters ("Looked through X files", "Edited Y files"), real ActivityEventItem logs, and
 * "Working through steps" checklist with DONE/RUNNING/PENDING/FAILED/SKIPPED/BLOCKED states.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ThinkingDrawer(
    isGenerating: Boolean,
    startedAtMs: Long?,
    completedDurationMs: Long?,
    lookedThroughFiles: Int,
    editedFiles: Int,
    steps: List<ExecutionStepItem>,
    taskState: TaskState = TaskState.DRAFT,
    activityEvents: List<ActivityEventItem> = emptyList(),
    conversationKey: String? = null,
    streamingThinkingText: String = "",
    modifier: Modifier = Modifier
) {
    val tokens = SuperMixedDesign.tokens
    val reducedMotion = rememberReducedMotion()
    var expanded by rememberSaveable(conversationKey) { mutableStateOf(isGenerating) }
    val timerRunning = isGenerating && startedAtMs != null && TaskStateMachine.isActiveTimerRunning(taskState)
    var nowMs by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }

    LaunchedEffect(isGenerating) {
        if (isGenerating) {
            expanded = true
        }
    }

    LaunchedEffect(timerRunning, startedAtMs) {
        if (timerRunning && startedAtMs != null) {
            while (true) {
                nowMs = SystemClock.elapsedRealtime()
                delay(1_000L)
            }
        }
    }

    val displayDurationMs = when {
        timerRunning && startedAtMs != null -> (nowMs - startedAtMs).coerceAtLeast(0L)
        completedDurationMs != null -> completedDurationMs.coerceAtLeast(0L)
        else -> 0L
    }

    val headerLabel = when {
        isGenerating && taskState == TaskState.WAITING_FOR_QUOTA_RESET ->
            "Paused (Rate Limited) • ${formatElapsedDuration(displayDurationMs)}"
        isGenerating && taskState == TaskState.WAITING_FOR_USER ->
            "Waiting for User • ${formatElapsedDuration(displayDurationMs)}"
        isGenerating ->
            "Thinking... (${formatElapsedDuration(displayDurationMs)})"
        taskState == TaskState.PARTIALLY_COMPLETED ->
            "Thought for ${formatElapsedDuration(displayDurationMs)} • Partially Completed"
        taskState == TaskState.FAILED ->
            "Stopped after ${formatElapsedDuration(displayDurationMs)} • Failed"
        taskState == TaskState.CANCELLED ->
            "Cancelled after ${formatElapsedDuration(displayDurationMs)}"
        else ->
            "Thought for ${formatElapsedDuration(displayDurationMs)}"
    }

    val borderColor by animateColorAsState(
        targetValue = if (isGenerating) tokens.colors.primaryAccent.copy(alpha = 0.6f) else tokens.colors.border,
        animationSpec = tween(durationMillis = tokens.motion.standardDurationMs),
        label = "thinking_drawer_border"
    )

    Surface(
        color = tokens.colors.surfaceBackground,
        shape = RoundedCornerShape(tokens.radii.md),
        modifier = modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = borderColor,
                shape = RoundedCornerShape(tokens.radii.md)
            )
            .testTag("thinking_drawer")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(tokens.radii.md))
                    .clickable { expanded = !expanded }
                    .padding(horizontal = tokens.spacing.md, vertical = 10.dp)
                    .testTag("thinking_drawer_toggle"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(tokens.spacing.sm),
                    modifier = Modifier.weight(1f)
                ) {
                    if (isGenerating && TaskStateMachine.isActiveTimerRunning(taskState)) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(tokens.icons.sm),
                            strokeWidth = 2.dp,
                            color = tokens.colors.primaryAccent
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Psychology,
                            contentDescription = null,
                            tint = if (taskState == TaskState.FAILED || taskState == TaskState.CANCELLED) {
                                tokens.colors.error
                            } else {
                                tokens.colors.primaryAccent
                            },
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    AnimatedStatusDot(
                        color = taskStateStatusColor(taskState),
                        isPulsing = isGenerating && TaskStateMachine.isActiveTimerRunning(taskState),
                        accessibilityLabel = accessibleTaskStateLabel(taskState),
                        dotSize = 7.dp
                    )
                    Text(
                        text = headerLabel,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.primaryText,
                        modifier = Modifier.testTag("thinking_drawer_header_text")
                    )
                }

                Icon(
                    imageVector = if (expanded) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                    contentDescription = if (expanded) "Collapse thinking steps" else "Expand thinking steps",
                    tint = tokens.colors.secondaryText
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = SuperMixedMotion.panelEnter(tokens.motion, reducedMotion),
                exit = SuperMixedMotion.panelExit(tokens.motion, reducedMotion)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(tokens.colors.secondaryBackground)
                        .padding(horizontal = tokens.spacing.md, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(tokens.spacing.sm)
                ) {
                    HorizontalDivider(color = tokens.colors.divider)

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(tokens.spacing.md),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.testTag("counter_looked_through_files")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Description,
                                contentDescription = null,
                                tint = tokens.colors.primaryAccent,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "Looked through $lookedThroughFiles files",
                                style = MaterialTheme.typography.labelMedium,
                                color = tokens.colors.secondaryText
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.testTag("counter_edited_files")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.EditNote,
                                contentDescription = null,
                                tint = tokens.colors.success,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "Edited $editedFiles files",
                                style = MaterialTheme.typography.labelMedium,
                                color = tokens.colors.secondaryText
                            )
                        }
                    }

                    if (streamingThinkingText.isNotBlank()) {
                        var thinkingProcessExpanded by rememberSaveable(conversationKey) { mutableStateOf(true) }
                        HorizontalDivider(color = tokens.colors.divider)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(tokens.radii.sm))
                                .clickable { thinkingProcessExpanded = !thinkingProcessExpanded }
                                .padding(vertical = 4.dp)
                                .testTag("thinking_process_toggle"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Thinking Process",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = tokens.colors.primaryText
                            )
                            Icon(
                                imageVector = if (thinkingProcessExpanded) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                                contentDescription = if (thinkingProcessExpanded) "Collapse thinking process" else "Expand thinking process",
                                tint = tokens.colors.secondaryText,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        if (thinkingProcessExpanded) {
                            val scrollState = rememberScrollState()
                            LaunchedEffect(streamingThinkingText.length) {
                                scrollState.scrollTo(scrollState.maxValue)
                            }
                            Surface(
                                color = tokens.colors.elevatedBackground,
                                shape = RoundedCornerShape(tokens.radii.sm),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 200.dp)
                                    .border(1.dp, tokens.colors.divider, RoundedCornerShape(tokens.radii.sm))
                                    .testTag("thinking_process_content")
                            ) {
                                Text(
                                    text = streamingThinkingText.trim(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.colors.secondaryText,
                                    modifier = Modifier
                                        .verticalScroll(scrollState)
                                        .padding(8.dp)
                                )
                            }
                        }
                    }

                    if (steps.isNotEmpty()) {
                        Text(
                            text = "Working through steps",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = tokens.colors.primaryText
                        )
                        steps.forEach { step ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(tokens.spacing.sm),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("execution_step_${step.stepId}")
                            ) {
                                AnimatedContent(
                                    targetState = step.status,
                                    transitionSpec = {
                                        fadeIn(tween(tokens.motion.microDurationMs)) togetherWith
                                            fadeOut(tween(tokens.motion.microDurationMs))
                                    },
                                    label = "step_status_icon_${step.stepId}"
                                ) { status ->
                                    when (status) {
                                        StepStatus.DONE -> Icon(
                                            imageVector = Icons.Filled.CheckCircle,
                                            contentDescription = "Step completed",
                                            tint = tokens.colors.success,
                                            modifier = Modifier.size(tokens.icons.sm)
                                        )
                                        StepStatus.RUNNING -> CircularProgressIndicator(
                                            modifier = Modifier.size(tokens.icons.sm),
                                            strokeWidth = 2.dp,
                                            color = tokens.colors.primaryAccent
                                        )
                                        StepStatus.PENDING -> Icon(
                                            imageVector = Icons.Outlined.RadioButtonUnchecked,
                                            contentDescription = "Step pending",
                                            tint = tokens.colors.mutedText,
                                            modifier = Modifier.size(tokens.icons.sm)
                                        )
                                        StepStatus.FAILED -> Icon(
                                            imageVector = Icons.Outlined.ErrorOutline,
                                            contentDescription = "Step failed",
                                            tint = tokens.colors.error,
                                            modifier = Modifier.size(tokens.icons.sm)
                                        )
                                        StepStatus.SKIPPED -> Icon(
                                            imageVector = Icons.Outlined.SkipNext,
                                            contentDescription = "Step skipped",
                                            tint = tokens.colors.mutedText,
                                            modifier = Modifier.size(tokens.icons.sm)
                                        )
                                        StepStatus.BLOCKED -> Icon(
                                            imageVector = Icons.Outlined.Block,
                                            contentDescription = "Step blocked",
                                            tint = tokens.colors.warning,
                                            modifier = Modifier.size(tokens.icons.sm)
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = step.label,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (step.status == StepStatus.RUNNING) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (step.status == StepStatus.SKIPPED) tokens.colors.secondaryText else tokens.colors.primaryText
                                    )
                                    if (!step.detail.isNullOrBlank()) {
                                        Text(
                                            text = step.detail,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = tokens.colors.secondaryText
                                        )
                                    }
                                }
                                Spacer(Modifier.size(2.dp))
                            }
                        }
                    }

                    if (activityEvents.isNotEmpty()) {
                        HorizontalDivider(color = tokens.colors.divider)
                        Text(
                            text = "Real Activity Log (${activityEvents.size})",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = tokens.colors.primaryText
                        )
                        activityEvents.takeLast(8).forEach { ev ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("activity_event_${ev.id}"),
                                verticalArrangement = Arrangement.spacedBy(1.dp)
                            ) {
                                Text(
                                    text = "[${ev.kind.label}] ${ev.title}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = tokens.colors.primaryAccent
                                )
                                if (!ev.detail.isNullOrBlank()) {
                                    Text(
                                        text = ev.detail,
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
    }
}

fun formatElapsedDuration(durationMs: Long): String {
    val totalSeconds = (durationMs / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "${minutes}m ${seconds}s"
}

fun formatClockDuration(durationMs: Long): String {
    val totalSeconds = (durationMs / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "%02d:%02d".format(minutes, seconds)
}
