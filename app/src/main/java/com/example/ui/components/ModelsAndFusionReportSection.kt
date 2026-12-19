package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.fusion.FormulaFusionRegistry
import com.example.fusion.FrontierEngineId
import com.example.ui.state.FormulaFusionReportUiItem
import com.example.ui.state.FreeModelDirectoryUiItem
import com.example.ui.state.ProviderUiItem
import com.example.ui.state.SettingsUiState
import com.example.ui.theme.AnimatedStatusDot
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.SuperMixedDesign

/**
 * Dynamic Settings Section: "Models & Fusion Report"
 * Renders live API provider health, real Test Active APIs trigger, expandable
 * Formula & Super-Mix (+ sub-models & failover order) cards, and complete individual
 * free models directory directly from live ViewModel state (zero hardcoded mocks).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelsAndFusionReportContent(
    uiState: SettingsUiState,
    onTestActiveApis: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = SuperMixedDesign.tokens
    val expandedFormulas = remember {
        mutableStateMapOf(
            FrontierEngineId.CARBON_4 to true,
            FrontierEngineId.SUPER_MIXED to true
        )
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. API Provider Connection Health Card
        Surface(
            color = tokens.colors.elevatedBackground,
            shape = RoundedCornerShape(tokens.radii.md),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, tokens.colors.border, RoundedCornerShape(tokens.radii.md))
                .testTag("fusion_report_provider_health_card")
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "API Provider Connection Health",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = tokens.colors.primaryText
                        )
                        Text(
                            text = "Live status read from Keystore & Firebase App Check (no raw keys displayed).",
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.colors.secondaryText
                        )
                    }
                    Button(
                        onClick = onTestActiveApis,
                        enabled = !uiState.isTestingActiveApis,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("test_active_apis_button")
                    ) {
                        if (uiState.isTestingActiveApis) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(6.dp))
                            Text("Test Active APIs")
                        }
                    }
                }

                uiState.activeApiTestSummary?.let { summary ->
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("active_api_test_summary")
                    ) {
                        Text(
                            text = summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }

                FormulaFusionRegistry.primaryFreeProviders.forEach { targetProvider ->
                    val item: ProviderUiItem? = uiState.providers.find { it.provider == targetProvider }
                    val isConfigured = item?.isConfigured ?: !targetProvider.requiresUserApiKey
                    val modelCount = uiState.registryModels.count {
                        it.hostingProvider == targetProvider && it.isStrictlyZeroCost && !it.isRetired
                    }
                    val statusLabel = when {
                        !targetProvider.requiresUserApiKey -> "Built-in App Check"
                        isConfigured -> "Connected (Key Detected)"
                        else -> "Not Configured"
                    }
                    val statusColor = if (isConfigured) tokens.colors.success else tokens.colors.secondaryText

                    Surface(
                        color = tokens.colors.surfaceBackground,
                        shape = RoundedCornerShape(tokens.radii.sm),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, tokens.colors.divider, RoundedCornerShape(tokens.radii.sm))
                            .testTag("fusion_provider_health_${targetProvider.id}")
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    AnimatedStatusDot(
                                        color = statusColor,
                                        isPulsing = item?.isTesting == true,
                                        accessibilityLabel = "${targetProvider.displayName} $statusLabel"
                                    )
                                    Text(
                                        text = targetProvider.displayName,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Surface(
                                    color = tokens.colors.elevatedBackground,
                                    shape = RoundedCornerShape(tokens.radii.pill),
                                    modifier = Modifier.border(
                                        1.dp,
                                        statusColor.copy(alpha = 0.45f),
                                        RoundedCornerShape(tokens.radii.pill)
                                    )
                                ) {
                                    Text(
                                        text = statusLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = statusColor,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Text(
                                text = "Endpoint: ${targetProvider.defaultBaseUrl} • Active Free Models: $modelCount",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                color = tokens.colors.secondaryText
                            )
                            item?.lastTestResult?.let { res ->
                                Text(
                                    text = res.message,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (res.success) tokens.colors.success else tokens.colors.error
                                )
                            }
                        }
                    }
                }
            }
        }

        // 2. Formula & Super-Mix Fusion Breakdown Cards
        Text(
            text = "Formula & Super-Mix Fusion Breakdown",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = tokens.colors.primaryAccent
        )
        uiState.fusionReportProfiles.forEach { profile ->
            val isExpanded = expandedFormulas[profile.formulaId] ?: false
            FormulaFusionCard(
                profile = profile,
                isExpanded = isExpanded,
                onToggleExpand = { expandedFormulas[profile.formulaId] = !isExpanded }
            )
        }

        // 3. Complete Individual Free Models Directory
        Surface(
            color = tokens.colors.elevatedBackground,
            shape = RoundedCornerShape(tokens.radii.md),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, tokens.colors.border, RoundedCornerShape(tokens.radii.md))
                .testTag("fusion_report_directory_card")
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Complete Individual Free Models Directory (${uiState.freeModelDirectory.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = tokens.colors.primaryText
                )
                uiState.freeModelDirectory.forEachIndexed { idx, entry ->
                    FreeModelDirectoryRow(entry = entry)
                    if (idx < uiState.freeModelDirectory.lastIndex) {
                        HorizontalDivider(color = tokens.colors.divider)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FormulaFusionCard(
    profile: FormulaFusionReportUiItem,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit
) {
    val tokens = SuperMixedDesign.tokens
    val activeSubCount = profile.subModels.count { it.isConfiguredAndHealthy }
    val titleText = if (profile.formulaId == FrontierEngineId.SUPER_MIXED) {
        profile.displayName
    } else {
        "#${profile.rank} ${profile.displayName}"
    }

    Surface(
        color = tokens.colors.elevatedBackground,
        shape = RoundedCornerShape(tokens.radii.md),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, tokens.colors.border, RoundedCornerShape(tokens.radii.md))
            .clip(RoundedCornerShape(tokens.radii.md))
            .clickable(onClick = onToggleExpand)
            .testTag("fusion_formula_card_${profile.formulaId}")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = titleText,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = tokens.colors.primaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Surface(
                        color = tokens.colors.surfaceBackground,
                        shape = RoundedCornerShape(tokens.radii.pill),
                        modifier = Modifier.border(
                            1.dp,
                            tokens.colors.primaryAccent.copy(alpha = 0.45f),
                            RoundedCornerShape(tokens.radii.pill)
                        )
                    ) {
                        Text(
                            text = profile.badgeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.colors.primaryAccent,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                        )
                    }
                }
                Icon(
                    imageVector = if (isExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = if (isExpanded) "Collapse ${profile.displayName}" else "Expand ${profile.displayName}",
                    tint = tokens.colors.secondaryText
                )
            }
            Text(
                text = "Role: ${profile.roleSummary} • $activeSubCount/${profile.subModels.size} sub-models active",
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.secondaryText
            )

            AnimatedVisibility(visible = isExpanded) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "+ Active Fusion Sub-Models & APIs:",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.primaryAccent
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        profile.subModels.forEach { sub ->
                            val chipColor = if (sub.isConfiguredAndHealthy) tokens.colors.success else tokens.colors.secondaryText
                            Surface(
                                color = tokens.colors.surfaceBackground,
                                shape = RoundedCornerShape(tokens.radii.pill),
                                modifier = Modifier
                                    .border(
                                        1.dp,
                                        chipColor.copy(alpha = 0.4f),
                                        RoundedCornerShape(tokens.radii.pill)
                                    )
                                    .testTag("formula_${profile.formulaId}_sub_${sub.internalModelId}")
                            ) {
                                Text(
                                    text = "+ [${sub.providerShortLabel}] ${sub.label}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = chipColor,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                    if (profile.failoverChainLabels.isNotEmpty()) {
                        Text(
                            text = "Failover Chain Order: ${profile.failoverChainLabels.joinToString(" -> ")}",
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.colors.secondaryText
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FreeModelDirectoryRow(entry: FreeModelDirectoryUiItem) {
    val tokens = SuperMixedDesign.tokens
    val statusColor = if (entry.isActive) tokens.colors.success else tokens.colors.secondaryText
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("directory_model_${entry.internalId}"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = entry.modelName,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Surface(
                    color = tokens.colors.surfaceBackground,
                    shape = RoundedCornerShape(tokens.radii.pill),
                    modifier = Modifier.border(
                        1.dp,
                        tokens.colors.primaryAccent.copy(alpha = 0.35f),
                        RoundedCornerShape(tokens.radii.pill)
                    )
                ) {
                    Text(
                        text = entry.providerShortBadge,
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.colors.primaryAccent,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                    )
                }
            }
            Text(
                text = "${entry.officialModelId} • ${entry.contextLabel} • ${entry.primaryStrength}",
                style = MaterialTheme.typography.labelSmall,
                color = tokens.colors.secondaryText
            )
        }
        Surface(
            color = tokens.colors.surfaceBackground,
            shape = RoundedCornerShape(tokens.radii.pill),
            modifier = Modifier.border(
                1.dp,
                statusColor.copy(alpha = 0.45f),
                RoundedCornerShape(tokens.radii.pill)
            )
        ) {
            Text(
                text = entry.statusLabel,
                style = MaterialTheme.typography.labelSmall,
                color = statusColor,
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
            )
        }
    }
}
