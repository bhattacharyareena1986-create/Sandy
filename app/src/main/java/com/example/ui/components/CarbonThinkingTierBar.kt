package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.fusion.CarbonEngineType
import com.example.fusion.CarbonThinkingTier
import com.example.fusion.CarbonThinkingTrace
import com.example.fusion.UnifiedEngineRegistryEntry

/**
 * Symmetric 7-Tier Thinking Selector Strip shared across LUMINA Image Studio & CHRONOS Video Studio.
 */
@Composable
fun CarbonThinkingTierSelectorStrip(
    selectedTier: CarbonThinkingTier,
    domain: String,
    onSelectTier: (CarbonThinkingTier) -> Unit,
    modifier: Modifier = Modifier
) {
    val stageNote = remember(selectedTier, domain) {
        if (domain.equals("video", ignoreCase = true)) selectedTier.videoStageNote else selectedTier.imageStageNote
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .testTag("carbon_thinking_tier_bar"),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CarbonThinkingTier.entries.forEach { tier ->
                val isSelected = tier == selectedTier
                FilterChip(
                    selected = isSelected,
                    onClick = { onSelectTier(tier) },
                    leadingIcon = if (tier == CarbonThinkingTier.L7_OMNI_FUSION) {
                        {
                            Icon(
                                imageVector = Icons.Outlined.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    } else null,
                    label = {
                        Text(
                            text = tier.shortBadge,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                        )
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("carbon_tier_chip_${tier.code.lowercase()}")
                )
            }
        }
        Text(
            text = "${selectedTier.code} (${selectedTier.displayName}): $stageNote",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .padding(horizontal = 4.dp)
                .testTag("carbon_thinking_tier_summary")
        )
    }
}

/**
 * Inspectable Planning Trace Card showing ONLY genuinely executed director stages,
 * L4 competing plans & red-team defect checks, L5 0-100 QA rubric, L6 refinement cap,
 * and L7 Cross-Modal Story Bible. Never fabricates hidden chain-of-thought.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CarbonInspectableTraceCard(
    trace: CarbonThinkingTrace?,
    modifier: Modifier = Modifier
) {
    if (trace == null) return
    var expanded by remember(trace.tier, trace.domain, trace.executedStages.size) { mutableStateOf(false) }

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
            .testTag("carbon_inspectable_trace_card")
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { expanded = !expanded }
                    .minimumInteractiveComponentSize()
                    .testTag("carbon_trace_toggle_button"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Psychology,
                        contentDescription = "Inspectable Thinking Trace",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Inspectable Trace • ${trace.tier.shortBadge}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = buildString {
                                append("${trace.executedStages.size} executed stage(s)")
                                if (trace.qaRubricScore != null) append(" • QA ${trace.qaRubricScore}/100")
                                if (trace.maxRefinementLoops > 0) append(" • Max ${trace.maxRefinementLoops} refine loops")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = if (expanded) "Collapse planning trace" else "Expand planning trace",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                    Text(
                        text = "Executed Pipeline Stages",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        trace.executedStages.forEach { stage ->
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(999.dp)
                            ) {
                                Text(
                                    text = stage.replace('_', ' '),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }

                    if (trace.competingPlans.isNotEmpty()) {
                        Text(
                            text = "L4 Competing Director Plans",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        trace.competingPlans.forEach { plan ->
                            Surface(
                                color = MaterialTheme.colorScheme.background,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(
                                        width = if (plan.selected) 1.5.dp else 1.dp,
                                        color = if (plan.selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                        shape = RoundedCornerShape(10.dp)
                                    )
                            ) {
                                Column(
                                    modifier = Modifier.padding(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (plan.selected) {
                                            Icon(
                                                imageVector = Icons.Outlined.CheckCircle,
                                                contentDescription = "Selected plan",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Spacer(Modifier.width(4.dp))
                                        }
                                        Text(
                                            text = if (plan.selected) "${plan.title} (Selected)" else plan.title,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = if (plan.selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                    if (plan.approachSummary.isNotBlank()) {
                                        Text(
                                            text = plan.approachSummary,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                    if (plan.tradeOffs.isNotBlank()) {
                                        Text(
                                            text = "Trade-off: ${plan.tradeOffs}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (trace.redTeamChecks.isNotEmpty()) {
                        Text(
                            text = "L4 Red-Team Defect Audit",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        trace.redTeamChecks.forEach { check ->
                            Text(
                                text = "• $check",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    trace.qaRubricScore?.let { score ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Verified,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "L5 QA Rubric Score: $score/100" +
                                    if (trace.maxRefinementLoops > 0) " • L6 Refinement Cap: ${trace.maxRefinementLoops}" else "",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    trace.crossModalBible?.let { bible ->
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth().testTag("carbon_l7_cross_modal_bible")
                        ) {
                            Column(
                                modifier = Modifier.padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "L7 Cross-Modal Story Bible (${bible.storylineId})",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "Palette: ${bible.paletteHex} • Rig: ${bible.lightingRig}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                if (bible.keyframeHandoffPrompt.isNotBlank()) {
                                    Text(
                                        text = "Handoff: ${bible.keyframeHandoffPrompt}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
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

fun formatTriCoreEngineBadge(
    engine: CarbonEngineType,
    registryEntry: UnifiedEngineRegistryEntry?
): String {
    if (registryEntry != null && registryEntry.detail.isNotBlank()) {
        val stateLabel = when (registryEntry.healthState.uppercase()) {
            "READY" -> "Live Ready"
            "DEGRADED" -> "Partial"
            "OFFLINE" -> "Local Fallback"
            else -> registryEntry.healthState
        }
        return if (registryEntry.activePaidProviderCount > 0) {
            "$stateLabel • Free + ${registryEntry.activePaidProviderCount} Cloud"
        } else {
            "$stateLabel • Tier 0 Free"
        }
    }
    return when (engine) {
        CarbonEngineType.OMNI_AUTO -> "Tri-Core Router"
        CarbonEngineType.CORE_SUPER_MIXED -> "Free Pool Ready"
        CarbonEngineType.IMAGE_LUMINA_APEX_X -> "Tier 0 FLUX Free"
        CarbonEngineType.VIDEO_CHRONOS_APEX_V -> "Free Director"
    }
}
