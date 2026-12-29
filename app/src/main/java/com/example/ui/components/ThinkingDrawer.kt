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
    modifier: Modifier = Modifier,
    defaultExpanded: Boolean = isGenerating
) {
    val tokens = SuperMixedDesign.tokens
    val reducedMotion = rememberReducedMotion()
    var expanded by rememberSaveable(conversationKey) { mutableStateOf(defaultExpanded) }
    val timerRunning = isGenerating && startedAtMs != null && TaskStateMachine.isActiveTimerRunning(taskState)
    var nowMs by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }

    LaunchedEffect(isGenerating, defaultExpanded) {
        if (isGenerating && defaultExpanded) {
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

/**
 * One-Tap Prompt & Skill Preset profiles injected silently as system directives
 * so the user's visible chat bubble stays clean and focused.
 */
enum class SkillPreset(
    val label: String,
    val badge: String,
    val systemDirective: String
) {
    GAME_BUILDER(
        label = "Game Builder",
        badge = "60 FPS",
        systemDirective = "SKILL PRESET [GAME BUILDER]: Build responsive, self-contained HTML5 Canvas/WebGL games with 60 FPS requestAnimationFrame loops, mobile touch controls, crisp collision/physics, clean restart state, audio mute toggle, and zero external CDN dependencies."
    ),
    BUG_AUDITOR(
        label = "Bug Auditor",
        badge = "PATCH",
        systemDirective = "SKILL PRESET [BUG AUDITOR]: Diagnose root causes rigorously. Cite exact failing lines/symbols, check edge cases and null safety, and prefer minimal surgical <<<<<<< SEARCH / ======= / >>>>>>> REPLACE patch blocks that preserve working code."
    ),
    UI_DESIGNER(
        label = "UI Designer",
        badge = "M3",
        systemDirective = "SKILL PRESET [UI DESIGNER]: Craft refined, modern Material 3 / CSS Grid interfaces with clear typographic hierarchy, balanced spacing, high contrast, responsive mobile-first layouts, and 48dp touch targets."
    ),
    CODE_EXPLAINER(
        label = "Code Explainer",
        badge = "GUIDE",
        systemDirective = "SKILL PRESET [CODE EXPLAINER]: Explain architecture, data flow, and algorithms step by step in clear plain language with concise inline examples and zero fluff."
    )
}

@Composable
fun StudioControlPanel(
    systemInstructions: String,
    temperature: Double,
    maxOutputTokens: Int,
    reasoningEnabled: Boolean,
    jsonOutputMode: Boolean,
    onSystemInstructionsChanged: (String) -> Unit,
    onTemperatureChanged: (Double) -> Unit,
    onMaxOutputTokensChanged: (Int) -> Unit,
    onReasoningEnabledChanged: (Boolean) -> Unit,
    onJsonOutputModeChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    externalExpanded: Boolean? = null,
    geminiSafetyThreshold: String = com.example.fusion.reliability.ApiSafetyConfig.DEFAULT_THRESHOLD.name,
    onGeminiSafetyThresholdChanged: ((String) -> Unit)? = null
) {
    val tokens = SuperMixedDesign.tokens
    var internalExpanded by rememberSaveable { mutableStateOf(false) }
    val expanded = externalExpanded ?: internalExpanded
    var draftInstructions by remember(systemInstructions) { mutableStateOf(systemInstructions) }

    if (externalExpanded == false) return

    Surface(
        color = tokens.colors.surfaceBackground,
        shape = RoundedCornerShape(tokens.radii.md),
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, tokens.colors.border, RoundedCornerShape(tokens.radii.md))
            .testTag("studio_control_panel")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (externalExpanded == null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .clickable { internalExpanded = !internalExpanded }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("studio_control_panel_toggle"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "AI Studio Controls • T=${"%.1f".format(temperature)} • ${maxOutputTokens} tok" +
                            (if (jsonOutputMode) " • JSON" else "") +
                            (if (!reasoningEnabled) " • No Think" else ""),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.primaryAccent
                    )
                    Icon(
                        imageVector = if (expanded) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                        contentDescription = if (expanded) "Collapse AI Studio controls" else "Expand AI Studio controls",
                        tint = tokens.colors.secondaryText,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(tokens.colors.secondaryBackground)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (externalExpanded == null) {
                        HorizontalDivider(color = tokens.colors.divider)
                    }
                    androidx.compose.material3.OutlinedTextField(
                        value = draftInstructions,
                        onValueChange = {
                            draftInstructions = it
                            onSystemInstructionsChanged(it)
                        },
                        label = { Text("System Instructions (Persistent)") },
                        placeholder = { Text("e.g., Always write clean TypeScript or preserve existing game physics...") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("studio_system_instructions_input")
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Temperature", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium)
                            Text(
                                text = "%.1f".format(temperature),
                                style = MaterialTheme.typography.labelSmall,
                                color = tokens.colors.primaryAccent
                            )
                        }
                        androidx.compose.material3.Slider(
                            value = temperature.toFloat().coerceIn(0f, 1.5f),
                            onValueChange = { onTemperatureChanged(((it * 10f).toInt() / 10.0)) },
                            valueRange = 0f..1.5f,
                            steps = 14,
                            modifier = Modifier.testTag("studio_temperature_slider")
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Max Output Tokens", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium)
                            Text(
                                text = "$maxOutputTokens",
                                style = MaterialTheme.typography.labelSmall,
                                color = tokens.colors.primaryAccent
                            )
                        }
                        androidx.compose.material3.Slider(
                            value = maxOutputTokens.toFloat().coerceIn(256f, 32768f),
                            onValueChange = {
                                val snapped = (kotlin.math.round(it / 256f).toInt().coerceIn(1, 128)) * 256
                                onMaxOutputTokensChanged(snapped)
                            },
                            valueRange = 256f..32768f,
                            modifier = Modifier.testTag("studio_max_tokens_slider")
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Reasoning / Thinking", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)
                            Text("Disable for fastest direct output", style = MaterialTheme.typography.labelSmall, color = tokens.colors.secondaryText)
                        }
                        androidx.compose.material3.Switch(
                            checked = reasoningEnabled,
                            onCheckedChange = onReasoningEnabledChanged,
                            modifier = Modifier.testTag("studio_reasoning_switch")
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Structured JSON Output Mode", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)
                            Text("Sent only when selected model supports JSON_MODE", style = MaterialTheme.typography.labelSmall, color = tokens.colors.secondaryText)
                        }
                        androidx.compose.material3.Switch(
                            checked = jsonOutputMode,
                            onCheckedChange = onJsonOutputModeChanged,
                            modifier = Modifier.testTag("studio_json_mode_switch")
                        )
                    }
                    if (onGeminiSafetyThresholdChanged != null) {
                        val isStrict = com.example.fusion.reliability.GeminiSafetyThreshold.fromRaw(geminiSafetyThreshold) ==
                            com.example.fusion.reliability.GeminiSafetyThreshold.BLOCK_MEDIUM_AND_ABOVE
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (isStrict) "Gemini Safety: Strict" else "Gemini Safety: Balanced",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = if (isStrict) {
                                        "Blocks medium and higher risk content. Core protections stay active."
                                    } else {
                                        "Default (BLOCK_ONLY_HIGH) reduces benign false refusals while keeping core protections active."
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.colors.secondaryText
                                )
                            }
                            androidx.compose.material3.Switch(
                                checked = isStrict,
                                onCheckedChange = { checked ->
                                    val next = if (checked) {
                                        com.example.fusion.reliability.GeminiSafetyThreshold.BLOCK_MEDIUM_AND_ABOVE.name
                                    } else {
                                        com.example.fusion.reliability.GeminiSafetyThreshold.BLOCK_ONLY_HIGH.name
                                    }
                                    onGeminiSafetyThresholdChanged(next)
                                },
                                modifier = Modifier.testTag("studio_gemini_safety_threshold_switch")
                            )
                        }
                    }
                }
            }
        }
    }
}
