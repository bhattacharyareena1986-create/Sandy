package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Assessment
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.data.models.TargetFramework
import com.example.fusion.CapabilityVerificationLevel
import com.example.fusion.CarbonFusionResearchRegistry
import com.example.fusion.EngineOperationalStatus
import com.example.fusion.ModelAccessVerificationMatrix
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.models.ModelMetadata
import com.example.models.ProviderHealthSnapshot
import com.example.models.RankedModelItem
import com.example.repositories.AppThemeMode
import com.example.repositories.CloudSyncStatus
import com.example.ui.components.ModelsAndFusionReportContent
import com.example.ui.state.ProviderUiItem
import com.example.ui.state.SettingsViewModel
import com.example.ui.theme.AnimatedStatusDot
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.SuperMixedDesign
import com.example.ui.theme.SuperMixedMotion
import com.example.ui.theme.rememberReducedMotion
import com.example.ui.theme.tactilePressScale

private enum class SettingsTab(val label: String) {
    ALL("All Sections"),
    PROVIDERS("Providers"),
    FUSION_REPORT("Models & Fusion"),
    AUDIT("Power Audit & Ranking"),
    INSPECTOR("Inspector & Recovery"),
    REGISTRY("Registry & Usage"),
    SYSTEM("Theme & Owner")
}

private data class ModelInspectorSelection(
    val model: ModelMetadata,
    val rankedItem: RankedModelItem? = null
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onNavigateBack: () -> Unit,
    onSignOutRequested: () -> Unit = {},
    isPreviewSession: Boolean = false,
    modifier: Modifier = Modifier
) {
    val tokens = SuperMixedDesign.tokens
    val reducedMotion = rememberReducedMotion()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val healthMap by viewModel.healthSnapshots.collectAsStateWithLifecycle()
    val usageStats by viewModel.usageStats.collectAsStateWithLifecycle()
    val auditReports by viewModel.powerAuditReports.collectAsStateWithLifecycle()
    val benchmarkSummaries by viewModel.benchmarkSummaries.collectAsStateWithLifecycle()
    val requestRecords by viewModel.requestAuditRecords.collectAsStateWithLifecycle()
    val cooldowns by viewModel.quotaCooldowns.collectAsStateWithLifecycle()
    val deferredTasks by viewModel.deferredTasks.collectAsStateWithLifecycle()
    val cloudSyncStatus by viewModel.cloudSyncStatus.collectAsStateWithLifecycle()
    val userInfo by viewModel.userInfo.collectAsStateWithLifecycle()

    var selectedTab by remember { mutableStateOf(SettingsTab.ALL) }
    var showDeleteHistoryConfirm by remember { mutableStateOf(false) }
    var pendingFrameworkSwitch by remember { mutableStateOf<TargetFramework?>(null) }
    var inspectedSelection by remember { mutableStateOf<ModelInspectorSelection?>(null) }
    val keyDrafts = remember { mutableStateMapOf<HostingProvider, String>() }
    var paidGeminiDraft by remember { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = tokens.colors.primaryBackground,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Settings & Intelligence Core",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = tokens.colors.primaryText
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .tactilePressScale()
                            .testTag("settings_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back to chat",
                            tint = tokens.colors.primaryText
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = tokens.colors.surfaceBackground
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            AnimatedVisibility(
                visible = uiState.feedbackBanner != null,
                enter = SuperMixedMotion.panelEnter(tokens.motion, reducedMotion),
                exit = SuperMixedMotion.panelExit(tokens.motion, reducedMotion)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .widthIn(max = 820.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = uiState.feedbackBanner.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { viewModel.dismissFeedbackBanner() }) {
                            Text("OK")
                        }
                    }
                }
            }

            FlowRow(
                modifier = Modifier
                    .widthIn(max = 820.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SettingsTab.entries.forEach { tab ->
                    FilterChip(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        label = { Text(tab.label) },
                        modifier = Modifier.testTag("settings_tab_${tab.name.lowercase()}")
                    )
                }
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .widthIn(max = 820.dp)
                    .fillMaxWidth()
                    .testTag("settings_list"),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 36.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // 1. AI PROVIDER CONNECTIONS
                if (selectedTab == SettingsTab.ALL || selectedTab == SettingsTab.PROVIDERS) {
                    item(key = "section_providers") {
                        SettingsSectionCard(title = "1. AI Provider Connections ($0.00 Free-Only)") {
                            Text(
                                text = "Google Gemini runs natively via Firebase AI Logic + App Check. Optional external free-tier APIs use Android Keystore encryption locally on your device.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val keysLocked = uiState.isOwnerPasscodeConfigured && !uiState.isOwnerUnlocked
                            if (keysLocked) {
                                Surface(
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "Provider key editing is protected by Owner Settings. Unlock Owner Settings below to modify API keys.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.padding(10.dp)
                                    )
                                }
                            }
                            uiState.providers.forEach { item ->
                                ProviderConnectionCard(
                                    item = item,
                                    draftKey = keyDrafts[item.provider].orEmpty(),
                                    keysLocked = keysLocked,
                                    onDraftChange = { keyDrafts[item.provider] = it },
                                    onSaveKey = {
                                        viewModel.saveProviderKey(item.provider, keyDrafts[item.provider].orEmpty())
                                        keyDrafts[item.provider] = ""
                                    },
                                    onClearKey = { viewModel.clearProviderKey(item.provider) },
                                    onTestConnection = { viewModel.testProviderConnection(item.provider) }
                                )
                            }
                        }
                    }

                    item(key = "section_official_frontier_portals") {
                        val keysLocked = uiState.isOwnerPasscodeConfigured && !uiState.isOwnerUnlocked
                        SettingsSectionCard(title = "1B. Optional Official Frontier Portals (Android Keystore)") {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, tokens.colors.primaryAccent.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                                    .testTag("official_portal_security_notice")
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Shield,
                                        contentDescription = "Official API portal security notice",
                                        tint = tokens.colors.primaryAccent,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = "Official API Portal Security Notice: Without these optional keys, all 5 flagship compound engines run automatically on your $0.00 Free Pool. If adding commercial keys, obtain them ONLY from official portals (Google AI Studio, OpenAI Platform, Anthropic Console) and NEVER from third-party reseller sites.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = tokens.colors.primaryText
                                    )
                                }
                            }

                            uiState.officialFrontierProviders.forEach { item ->
                                ProviderConnectionCard(
                                    item = item,
                                    draftKey = keyDrafts[item.provider].orEmpty(),
                                    keysLocked = keysLocked,
                                    onDraftChange = { keyDrafts[item.provider] = it },
                                    onSaveKey = {
                                        viewModel.saveProviderKey(item.provider, keyDrafts[item.provider].orEmpty())
                                        keyDrafts[item.provider] = ""
                                    },
                                    onClearKey = { viewModel.clearProviderKey(item.provider) },
                                    onTestConnection = { viewModel.testProviderConnection(item.provider) },
                                    isOptionalFrontier = true
                                )
                            }

                            Surface(
                                color = tokens.colors.elevatedBackground,
                                shape = RoundedCornerShape(tokens.radii.md),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, tokens.colors.border, RoundedCornerShape(tokens.radii.md))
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
                                                text = "Google AI Studio Official Billing Key",
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            Text(
                                                text = uiState.paidGeminiMaskedPreview?.let { "Key saved: $it" }
                                                    ?: "Optional official portal key for Gemini 4 Neon / Carbon 4 escalation",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (uiState.paidGeminiConfigured) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        if (uiState.paidGeminiConfigured) {
                                            Icon(
                                                imageVector = Icons.Outlined.CheckCircle,
                                                contentDescription = "Configured",
                                                tint = MaterialTheme.colorScheme.secondary,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                    OutlinedTextField(
                                        value = paidGeminiDraft,
                                        onValueChange = { paidGeminiDraft = it },
                                        enabled = !keysLocked,
                                        label = { Text("Enter Google AI Studio Official Key (Optional)") },
                                        visualTransformation = PasswordVisualTransformation(),
                                        singleLine = true,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("provider_key_input_paid_gemini")
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Button(
                                            onClick = {
                                                viewModel.savePaidGeminiKey(paidGeminiDraft)
                                                paidGeminiDraft = ""
                                            },
                                            enabled = !keysLocked && paidGeminiDraft.isNotBlank(),
                                            modifier = Modifier.testTag("save_key_paid_gemini")
                                        ) {
                                            Text("Save Key")
                                        }
                                        OutlinedButton(
                                            onClick = { viewModel.testProviderConnection(HostingProvider.GEMINI_PLATFORM_DIRECT) },
                                            enabled = !uiState.isTestingPaidGemini && uiState.paidGeminiConfigured,
                                            modifier = Modifier.testTag("test_connection_gemini_platform_direct")
                                        ) {
                                            if (uiState.isTestingPaidGemini) {
                                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                            } else {
                                                Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.size(6.dp))
                                                Text("Verify Access")
                                            }
                                        }
                                        if (uiState.paidGeminiConfigured) {
                                            OutlinedButton(
                                                onClick = { viewModel.clearPaidGeminiKey() },
                                                enabled = !keysLocked,
                                                modifier = Modifier.testTag("clear_key_paid_gemini")
                                            ) {
                                                Text("Clear")
                                            }
                                        }
                                    }
                                    uiState.paidGeminiTestResult?.let { res ->
                                        Text(
                                            text = res.message,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (res.success) tokens.colors.success else tokens.colors.error
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item(key = "section_carbon_fusion_governance") {
                        val keysLocked = uiState.isOwnerPasscodeConfigured && !uiState.isOwnerUnlocked
                        val gov = uiState.costGovernanceSnapshot
                        val policy = gov.policy
                        SettingsSectionCard(title = "1C. Carbon Fusion Cost Governance & Frontier Access") {
                            Surface(
                                color = tokens.colors.elevatedBackground,
                                shape = RoundedCornerShape(tokens.radii.md),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, tokens.colors.border, RoundedCornerShape(tokens.radii.md))
                                    .testTag("cost_governance_card")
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
                                                text = "Commercial API Execution Opt-In",
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = tokens.colors.primaryText
                                            )
                                            Text(
                                                text = if (policy.paidApiExecutionEnabled) {
                                                    "Authorized up to Session $${"%.2f".format(policy.sessionSpendLimitUsd)} / Global $${"%.2f".format(policy.globalSpendLimitUsd)}"
                                                } else {
                                                    "Default $0.00 Free-Only Guard active. Commercial models remain blocked until enabled."
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (policy.paidApiExecutionEnabled) tokens.colors.warning else tokens.colors.success
                                            )
                                        }
                                        Switch(
                                            checked = policy.paidApiExecutionEnabled,
                                            onCheckedChange = { viewModel.setPaidApiExecutionEnabled(it) },
                                            enabled = !keysLocked,
                                            modifier = Modifier.testTag("paid_api_opt_in_switch")
                                        )
                                    }

                                    if (keysLocked) {
                                        Text(
                                            text = "Unlock Owner Settings below to modify paid execution policy or budget caps.",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = tokens.colors.error
                                        )
                                    }

                                    Text(
                                        text = "Session / Global Budget Caps (USD)",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = tokens.colors.primaryAccent
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        listOf(
                                            Triple(0.0, "$0.00 Lock", "budget_cap_0"),
                                            Triple(1.0, "$1.00 Cap", "budget_cap_1"),
                                            Triple(5.0, "$5.00 Cap", "budget_cap_5"),
                                            Triple(25.0, "$25.00 Cap", "budget_cap_25")
                                        ).forEach { (capUsd, label, tag) ->
                                            val isSelected = kotlin.math.abs(policy.sessionSpendLimitUsd - capUsd) < 0.01
                                            FilterChip(
                                                selected = isSelected,
                                                enabled = !keysLocked,
                                                onClick = {
                                                    viewModel.setBudgetLimits(
                                                        globalUsd = capUsd,
                                                        sessionUsd = capUsd,
                                                        perRequestUsd = if (capUsd <= 0.0) 0.0 else (capUsd / 5.0).coerceAtLeast(0.25)
                                                    )
                                                },
                                                label = { Text(label) },
                                                modifier = Modifier.testTag(tag)
                                            )
                                        }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "Spent: Session $${"%.4f".format(gov.sessionSpentUsd)} • Global $${"%.4f".format(gov.globalSpentUsd)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            color = tokens.colors.secondaryText
                                        )
                                        OutlinedButton(
                                            onClick = { viewModel.resetSessionBudget() },
                                            enabled = !keysLocked,
                                            modifier = Modifier.testTag("reset_session_spend_button")
                                        ) {
                                            Text("Reset Session")
                                        }
                                    }
                                    if (gov.budgetAlerts.isNotEmpty()) {
                                        gov.budgetAlerts.forEach { alert ->
                                            Text(
                                                text = alert,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = tokens.colors.error
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item(key = "section_1c_access_header") {
                        Text(
                            text = "5-Stage Frontier Model Access Verification",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = tokens.colors.primaryAccent
                        )
                    }

                    items(
                        items = uiState.frontierAccessMatrices,
                        key = { "frontier_matrix_${it.modelId}" }
                    ) { matrix ->
                        FrontierAccessMatrixCard(
                            matrix = matrix,
                            isProbing = matrix.modelId in uiState.probingModelIds,
                            onProbeAccess = { viewModel.probeFrontierModelAccess(matrix.modelId) }
                        )
                    }

                    item(key = "section_1c_provenance_header") {
                        Text(
                            text = "Primary-Source Capability Provenance",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = tokens.colors.primaryAccent
                        )
                    }

                    items(
                        items = uiState.capabilityEntries,
                        key = { "capability_entry_${it.id}" }
                    ) { cap ->
                        val badgeColor = when (cap.verificationLevel) {
                            CapabilityVerificationLevel.TESTED -> tokens.colors.success
                            CapabilityVerificationLevel.DOCUMENTED -> tokens.colors.primaryAccent
                            CapabilityVerificationLevel.EXPERIMENTAL -> tokens.colors.warning
                            CapabilityVerificationLevel.ACCESS_RESTRICTED,
                            CapabilityVerificationLevel.NOT_VERIFIED -> tokens.colors.warning
                            CapabilityVerificationLevel.UNAVAILABLE,
                            CapabilityVerificationLevel.NOT_SUPPORTED -> tokens.colors.error
                        }
                        Surface(
                            color = tokens.colors.elevatedBackground,
                            shape = RoundedCornerShape(tokens.radii.sm),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, tokens.colors.divider, RoundedCornerShape(tokens.radii.sm))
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
                                    Text(
                                        text = cap.title,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Surface(
                                        color = tokens.colors.surfaceBackground,
                                        shape = RoundedCornerShape(tokens.radii.pill),
                                        modifier = Modifier.border(
                                            1.dp,
                                            badgeColor.copy(alpha = 0.45f),
                                            RoundedCornerShape(tokens.radii.pill)
                                        )
                                    ) {
                                        Text(
                                            text = cap.verificationLevel.label,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = badgeColor,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = cap.evidenceNote,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.colors.secondaryText
                                )
                            }
                        }
                    }

                    item(key = "section_1c_aa_snapshot") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "Artificial Analysis Snapshot (2026-12-17 Reference)",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = tokens.colors.primaryAccent
                            )
                            Surface(
                                color = tokens.colors.elevatedBackground,
                                shape = RoundedCornerShape(tokens.radii.sm),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, tokens.colors.divider, RoundedCornerShape(tokens.radii.sm))
                                    .testTag("artificial_analysis_snapshot_card")
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "Reference leaderboard scores at documented reasoning settings (aggregate scores are context-dependent and never guarantee single-task wins).",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = tokens.colors.secondaryText
                                    )
                                    CarbonFusionResearchRegistry.artificialAnalysisSnapshot2026_12_17.forEach { rec ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "${rec.modelName} (${rec.reasoningSetting})",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = tokens.colors.primaryText
                                                )
                                                Text(
                                                    text = rec.methodologyNote,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = tokens.colors.secondaryText
                                                )
                                            }
                                            Surface(
                                                color = tokens.colors.surfaceBackground,
                                                shape = RoundedCornerShape(tokens.radii.pill),
                                                modifier = Modifier.border(
                                                    1.dp,
                                                    tokens.colors.primaryAccent.copy(alpha = 0.4f),
                                                    RoundedCornerShape(tokens.radii.pill)
                                                )
                                            ) {
                                                Text(
                                                    text = "AA ${"%.1f".format(rec.score)}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = tokens.colors.primaryAccent,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            if (uiState.toolAuditRecords.isNotEmpty()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Scoped Tool Audit Log: ${uiState.toolAuditRecords.size} event(s)",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = tokens.colors.secondaryText
                                    )
                                    TextButton(onClick = { viewModel.clearToolAuditLog() }) {
                                        Text("Clear")
                                    }
                                }
                            }
                        }
                    }
                }

                // 1D. MODELS & FUSION REPORT
                if (selectedTab == SettingsTab.ALL || selectedTab == SettingsTab.FUSION_REPORT) {
                    item(key = "section_models_and_fusion_report") {
                        SettingsSectionCard(title = "1D. Models & Fusion Report") {
                            ModelsAndFusionReportContent(
                                uiState = uiState,
                                onTestActiveApis = { viewModel.testActiveApis() }
                            )
                        }
                    }
                }

                // V3: FULL RANKED LIST (STRONGEST AVAILABLE FIRST), POWER AUDIT & BENCHMARK SUITE
                if (selectedTab == SettingsTab.ALL || selectedTab == SettingsTab.AUDIT) {
                    item(key = "section_top5_ranking") {
                        SettingsSectionCard(title = "Ranked Individual Models (Strongest to Lightest)") {
                            Text(
                                text = "Strongest available verified $0.00 models appear first. Tap any card to inspect full model metadata and verification state.",
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.colors.secondaryText
                            )
                            uiState.topRankedModels.forEach { item ->
                                val statusColor = if (item.isSelectable) tokens.colors.success else tokens.colors.warning
                                Surface(
                                    color = tokens.colors.elevatedBackground,
                                    shape = RoundedCornerShape(tokens.radii.sm),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 56.dp)
                                        .tactilePressScale()
                                        .clip(RoundedCornerShape(tokens.radii.sm))
                                        .border(1.dp, tokens.colors.border, RoundedCornerShape(tokens.radii.sm))
                                        .clickable {
                                            inspectedSelection = ModelInspectorSelection(item.model, item)
                                        }
                                        .testTag("ranked_model_card_${item.model.internalId}")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        AnimatedStatusDot(
                                            color = statusColor,
                                            isPulsing = false,
                                            accessibilityLabel = "${item.model.modelName} ${item.availability.label}"
                                        )
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text(
                                                text = "#${item.rank} ${item.model.modelName}",
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                color = tokens.colors.primaryText
                                            )
                                            Text(
                                                text = "${item.model.originCompany.displayName} • ${item.model.hostingProvider.displayName}",
                                                style = MaterialTheme.typography.bodySmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                color = tokens.colors.secondaryText
                                            )
                                        }
                                        Column(
                                            horizontalAlignment = Alignment.End,
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Surface(
                                                color = tokens.colors.surfaceBackground,
                                                shape = RoundedCornerShape(tokens.radii.pill),
                                                modifier = Modifier.border(
                                                    1.dp,
                                                    statusColor.copy(alpha = 0.4f),
                                                    RoundedCornerShape(tokens.radii.pill)
                                                )
                                            ) {
                                                Text(
                                                    text = item.availability.label,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = statusColor,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                                )
                                            }
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                                            ) {
                                                Text(
                                                    text = "Inspect",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = tokens.colors.primaryAccent
                                                )
                                                Icon(
                                                    imageVector = Icons.Outlined.Info,
                                                    contentDescription = "Inspect ${item.model.modelName} details",
                                                    tint = tokens.colors.primaryAccent,
                                                    modifier = Modifier.size(14.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item(key = "section_power_audit") {
                        SettingsSectionCard(title = "Model Power Audit & Controlled Benchmarks") {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { viewModel.runPowerAudit(runLiveMiniTests = false) },
                                    enabled = !uiState.isRunningAudit,
                                    modifier = Modifier.testTag("run_static_audit_button")
                                ) {
                                    Icon(Icons.Outlined.VerifiedUser, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.size(6.dp))
                                    Text("Static Audit")
                                }
                                Button(
                                    onClick = { viewModel.runPowerAudit(runLiveMiniTests = true) },
                                    enabled = !uiState.isRunningAudit,
                                    modifier = Modifier.testTag("run_live_audit_button")
                                ) {
                                    if (uiState.isRunningAudit) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    } else {
                                        Icon(Icons.Outlined.Assessment, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.size(6.dp))
                                        Text("Live Power Probe")
                                    }
                                }
                                OutlinedButton(
                                    onClick = { viewModel.runBenchmarkSuite(runLiveCalls = true) },
                                    enabled = !uiState.isRunningBenchmarks,
                                    modifier = Modifier.testTag("run_benchmarks_button")
                                ) {
                                    if (uiState.isRunningBenchmarks) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    } else {
                                        Icon(Icons.Outlined.Speed, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.size(6.dp))
                                        Text("Run Benchmarks")
                                    }
                                }
                                OutlinedButton(
                                    onClick = { viewModel.buildHonestSystemReport() },
                                    modifier = Modifier.testTag("generate_report_button")
                                ) {
                                    Text("View V3 Report")
                                }
                            }

                            auditReports.take(6).forEach { report ->
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = "${report.modelName} • Verified Caps: ${report.verifiedCount}",
                                            style = MaterialTheme.typography.labelLarge
                                        )
                                        Text(
                                            text = "L1: ${report.level1ConnectivityNote}",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                        Text(
                                            text = "L2: ${report.level2ReasoningConfigNote}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Text(
                                            text = "L3: ${report.level3ExecutionNote}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            val liveBench = benchmarkSummaries.filter { it.isLiveTested }
                            if (liveBench.isNotEmpty()) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
                                Text("Latest Controlled Benchmark Results", style = MaterialTheme.typography.labelLarge)
                                liveBench.forEach { b ->
                                    Text(
                                        text = "${b.modelName}: ${b.measuredAccuracyPct}% accuracy • ${b.averageLatencyMs}ms • ${b.note}",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        }
                    }
                }

                // V3: REQUEST INSPECTOR & QUOTA RECOVERY
                if (selectedTab == SettingsTab.ALL || selectedTab == SettingsTab.INSPECTOR) {
                    item(key = "section_request_inspector") {
                        SettingsSectionCard(title = "API Request Inspector (Sanitized)") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Inspect real executed backend calls, thinking parameters, and latency (secrets redacted).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { viewModel.clearRequestInspector() }) {
                                    Text("Clear")
                                }
                            }
                            if (requestRecords.isEmpty()) {
                                Text(
                                    text = "No API requests executed in this session yet.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                requestRecords.take(12).forEach { rec ->
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                text = "[${rec.thinkingMode.displayName}] ${rec.backendModelId} (${if (rec.success) "OK" else "ERR"})",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = if (rec.success) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error
                                            )
                                            Text(
                                                text = "Config: ${rec.appliedReasoningConfig} • ${rec.latencyMs}ms • Fallback=${rec.fallbackUsed}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item(key = "section_quota_recovery") {
                        SettingsSectionCard(title = "Quota Recovery & Deferred Queue (WorkManager)") {
                            Text(
                                text = "Active Cooldowns: ${cooldowns.size} • Deferred Tasks: ${deferredTasks.size}",
                                style = MaterialTheme.typography.labelLarge
                            )
                            if (cooldowns.isEmpty() && deferredTasks.isEmpty()) {
                                Text(
                                    text = "All active providers healthy. WorkManager automatically probes rate-limited providers when reset windows elapse.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            } else {
                                cooldowns.values.forEach { cd ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(cd.provider.displayName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                            Text(
                                                text = "${cd.exhaustionType.label} • Attempt ${cd.retryAttempt}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.error
                                            )
                                        }
                                        OutlinedButton(onClick = { viewModel.triggerQuotaRecoveryProbe(cd.provider) }) {
                                            Text("Probe Now")
                                        }
                                    }
                                }
                                deferredTasks.forEach { task ->
                                    Text(
                                        text = "Queued [${task.status}]: ${task.prompt.take(60)} (${task.blockedProviderId})",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                if (deferredTasks.isNotEmpty()) {
                                    TextButton(onClick = { viewModel.clearFinishedDeferredTasks() }) {
                                        Text("Clear Finished Tasks")
                                    }
                                }
                            }
                        }
                    }
                }

                // 2, 3, 4, 5, 6, 7: AVAILABILITY, REGISTRY, HEALTH, USAGE, PRIVACY, HISTORY
                if (selectedTab == SettingsTab.ALL || selectedTab == SettingsTab.REGISTRY) {
                    item(key = "section_availability") {
                        SettingsSectionCard(title = "2. Free Model Availability") {
                            uiState.registryModels.forEach { model ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = model.modelName,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = "${model.originCompany.displayName} via ${model.hostingProvider.displayName}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    StatusBadge(status = model.availabilityStatus)
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                            }
                        }
                    }

                    item(key = "section_registry") {
                        SettingsSectionCard(title = "3. Model Registry Status & Version Check") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Origin company & hosting provider are tracked independently.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedButton(
                                    onClick = { viewModel.checkCatalogUpdates() },
                                    enabled = !uiState.isCheckingCatalogs,
                                    modifier = Modifier.testTag("check_catalog_button")
                                ) {
                                    if (uiState.isCheckingCatalogs) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    } else {
                                        Icon(Icons.Outlined.CloudSync, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.size(6.dp))
                                        Text("Verify Catalogs")
                                    }
                                }
                            }
                            uiState.catalogReports.values.forEach { report ->
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "${report.providerId}: ${report.statusMessage}",
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.padding(8.dp)
                                    )
                                }
                            }
                            uiState.registryModels.filter { it.isStrictlyZeroCost }.forEach { model ->
                                val matchedRanked = uiState.topRankedModels.find { it.model.internalId == model.internalId }
                                Surface(
                                    color = tokens.colors.elevatedBackground,
                                    shape = RoundedCornerShape(tokens.radii.sm),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .tactilePressScale()
                                        .clip(RoundedCornerShape(tokens.radii.sm))
                                        .border(1.dp, tokens.colors.border, RoundedCornerShape(tokens.radii.sm))
                                        .clickable {
                                            inspectedSelection = ModelInspectorSelection(model, matchedRanked)
                                        }
                                        .testTag("registry_model_card_${model.internalId}")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text(
                                                text = model.modelName,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.Bold,
                                                color = tokens.colors.primaryText
                                            )
                                            Text(
                                                text = "${model.originCompany.displayName} • ${model.hostingProvider.displayName}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = tokens.colors.secondaryText
                                            )
                                            Text(
                                                text = "$0.00 Free Tier Verified • Verified: ${model.lastVerifiedTimestamp}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = tokens.colors.secondaryAccent
                                            )
                                        }
                                        Icon(
                                            imageVector = Icons.Outlined.Info,
                                            contentDescription = "Inspect ${model.modelName}",
                                            tint = tokens.colors.primaryAccent,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item(key = "section_health") {
                        SettingsSectionCard(title = "4. Engine Health & Spend Guard") {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Outlined.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                                Text(
                                    text = "MAX_ALLOWED_API_COST = $0.00 (Commercial Fallback Disabled)",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                            healthMap.values.forEach { snap ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(snap.provider.displayName, style = MaterialTheme.typography.bodyMedium)
                                        Text(
                                            text = "Avg latency: ${snap.averageLatencyMs}ms • Failures: ${snap.consecutiveFailures}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    StatusBadge(status = snap.status)
                                }
                            }
                        }
                    }

                    item(key = "section_usage") {
                        SettingsSectionCard(title = "5. Usage & Quota Dashboard") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Real request counters tracked locally; quota displays provider headers only when exposed.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { viewModel.clearUsageStats() }) {
                                    Text("Reset Counters")
                                }
                            }
                            usageStats.forEach { stat ->
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(stat.providerName, style = MaterialTheme.typography.labelLarge)
                                            StatusBadge(status = stat.connectionStatus)
                                        }
                                        Text(
                                            text = "Requests: ${stat.totalRequests} • OK: ${stat.successfulRequests} • Failed: ${stat.failedRequests} • 429s: ${stat.rateLimitErrors}",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                        Text(
                                            text = "Avg Time: ${stat.averageLatencyMs}ms • Tokens (reported): ${stat.estimatedTotalTokens}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = stat.quotaInformation,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item(key = "section_privacy") {
                        SettingsSectionCard(title = "6. Privacy & Collaboration Controls") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Multi-Model Collaboration", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "For complex tasks, compare >=2 connected free models and synthesize one answer.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = prefs.multiModelCollaborationEnabled,
                                    onCheckedChange = viewModel::setMultiModelCollaboration
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Show Routing Metadata Badge", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "Display which free model(s) handled a response beneath the message bubble.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = prefs.showRoutingMetadataBadge,
                                    onCheckedChange = viewModel::setShowRoutingBadge
                                )
                            }
                            Text(
                                text = "Privacy & Vault Guarantee: Conversations and workspace versions persist locally in Room SQLite and sync privately to your personal Cloud Firestore Vault (/users/{uid}). No hidden third-party analytics, and prompts go only to active free providers or Firebase AI Logic.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    item(key = "section_history") {
                        SettingsSectionCard(title = "7. Conversation History Storage") {
                            Text(
                                text = "All chats and project version snapshots are stored locally in Room SQLite and backed up to your Google Cloud Vault.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            OutlinedButton(
                                onClick = { showDeleteHistoryConfirm = true },
                                modifier = Modifier.testTag("clear_all_history_button")
                            ) {
                                Icon(Icons.Outlined.DeleteSweep, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                Spacer(Modifier.size(8.dp))
                                Text("Delete All Local Conversations", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }

                // 8, 9, 10, 11, 12: ACCOUNT SYNC, THEME, LANGUAGE, ADVANCED FRAMEWORK, APP INFO, OWNER SETTINGS
                if (selectedTab == SettingsTab.ALL || selectedTab == SettingsTab.SYSTEM) {
                    item(key = "section_cloud_vault") {
                        SettingsSectionCard(title = "Google Account & Cloud Vault Sync") {
                            if (isPreviewSession) {
                                Text(
                                    text = "Preview Mode (preview@local.dev)",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "Google Sign-In & Cloud Vault auto-sync are bypassed in Emulator Preview so every workspace screen, formula, and provider runs locally. Real Google Sign-In remains mandatory on physical/release Android builds.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.testTag("preview_session_notice")
                                )
                            } else {
                                val displayName = userInfo.first ?: "Signed-in User"
                                val email = userInfo.second ?: "Google Account"
                                Text(
                                    text = "$displayName ($email)",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                val statusText = when (val st = cloudSyncStatus) {
                                    CloudSyncStatus.Idle -> "Cloud Vault standby (auto-syncs on changes)."
                                    CloudSyncStatus.Syncing -> "Syncing conversations, versions, and settings..."
                                    is CloudSyncStatus.Synced -> "Synced ${st.syncedConversations} conversation(s) with Cloud Firestore."
                                    is CloudSyncStatus.Error -> "Sync warning: ${st.message}"
                                }
                                Text(
                                    text = statusText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (cloudSyncStatus is CloudSyncStatus.Error) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.secondary
                                    }
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = { viewModel.syncCloudVaultNow() },
                                        enabled = cloudSyncStatus !is CloudSyncStatus.Syncing,
                                        modifier = Modifier.testTag("sync_cloud_vault_button")
                                    ) {
                                        Icon(Icons.Outlined.CloudSync, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.size(6.dp))
                                        Text("Sync Now")
                                    }
                                    OutlinedButton(
                                        onClick = onSignOutRequested,
                                        modifier = Modifier.testTag("sign_out_button")
                                    ) {
                                        Text("Sign Out", color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    }

                    item(key = "section_theme") {
                        SettingsSectionCard(title = "8. Theme") {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                AppThemeMode.entries.forEach { mode ->
                                    FilterChip(
                                        selected = prefs.themeMode == mode,
                                        onClick = { viewModel.setThemeMode(mode) },
                                        label = { Text(mode.label) },
                                        modifier = Modifier.testTag("theme_chip_${mode.name.lowercase()}")
                                    )
                                }
                            }
                        }
                    }

                    item(key = "section_language") {
                        SettingsSectionCard(title = "9. Language") {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf("Auto-Detect", "English", "বাংলা (Bengali)").forEach { lang ->
                                    FilterChip(
                                        selected = prefs.preferredLanguage == lang,
                                        onClick = { viewModel.setPreferredLanguage(lang) },
                                        label = { Text(lang) }
                                    )
                                }
                            }
                        }
                    }

                    item(key = "section_advanced_settings") {
                        SettingsSectionCard(title = "10. Advanced Settings — Framework") {
                            var frameworkExpanded by remember { mutableStateOf(false) }
                            Text(
                                text = "Choose your default target code framework for generated projects.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            ExposedDropdownMenuBox(
                                expanded = frameworkExpanded,
                                onExpandedChange = { frameworkExpanded = !frameworkExpanded },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                OutlinedTextField(
                                    value = prefs.targetFramework.label,
                                    onValueChange = {},
                                    readOnly = true,
                                    label = { Text("Framework") },
                                    trailingIcon = {
                                        ExposedDropdownMenuDefaults.TrailingIcon(expanded = frameworkExpanded)
                                    },
                                    modifier = Modifier
                                        .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                        .fillMaxWidth()
                                        .testTag("framework_dropdown")
                                )
                                ExposedDropdownMenu(
                                    expanded = frameworkExpanded,
                                    onDismissRequest = { frameworkExpanded = false }
                                ) {
                                    // STRICTLY 2 Framework Options: Android | Web App / Game
                                    TargetFramework.entries.forEach { fw ->
                                        DropdownMenuItem(
                                            text = { Text(fw.label) },
                                            onClick = {
                                                frameworkExpanded = false
                                                if (fw != prefs.targetFramework && uiState.hasActiveWorkspaceFiles) {
                                                    pendingFrameworkSwitch = fw
                                                } else {
                                                    viewModel.setTargetFramework(fw, clearExistingWorkspace = false)
                                                }
                                            },
                                            modifier = Modifier.testTag("framework_option_${fw.name.lowercase()}")
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item(key = "section_app_info") {
                        SettingsSectionCard(title = "11. Application Information") {
                            Text(
                                text = "SUPER MIXED MULTI MODEL • v${BuildConfig.VERSION_NAME}",
                                style = MaterialTheme.typography.labelLarge
                            )
                            Text(
                                text = "Architecture: Unified Multi-Model Orchestration Engine. Independent models from multiple AI origin companies are coordinated via separate adapters and synthesized into one coherent response—model weights are not merged.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "Cost Policy: Strictly $0.00 (Free API Tiers & Open Endpoints Only).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }

                    item(key = "section_owner") {
                        OwnerSettingsCard(
                            isPasscodeConfigured = uiState.isOwnerPasscodeConfigured,
                            isUnlocked = uiState.isOwnerUnlocked,
                            statusMessage = uiState.ownerStatusMessage,
                            onSetupPasscode = viewModel::setupOwnerPasscode,
                            onUnlock = viewModel::unlockOwnerSettings,
                            onLock = viewModel::lockOwnerSettings,
                            onChangePasscode = viewModel::changeOwnerPasscode,
                            onResetAndWipeKeys = viewModel::resetOwnerCredentialAndKeys
                        )
                    }
                }
            }
        }
    }

    uiState.honestReportMarkdown?.let { report ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissHonestReport() },
            title = { Text("Honest V3 Diagnostic Report") },
            text = {
                Text(
                    text = report,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState())
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(report))
                        viewModel.dismissHonestReport()
                    }
                ) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.size(4.dp))
                    Text("Copy & Close")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissHonestReport() }) {
                    Text("Close")
                }
            }
        )
    }

    if (showDeleteHistoryConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteHistoryConfirm = false },
            title = { Text("Delete All Conversations?") },
            text = { Text("This permanently deletes all locally saved conversations and messages from Room storage.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.clearAllConversations()
                        showDeleteHistoryConfirm = false
                    }
                ) {
                    Text("Delete All", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteHistoryConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    pendingFrameworkSwitch?.let { targetFw ->
        AlertDialog(
            onDismissRequest = { pendingFrameworkSwitch = null },
            title = { Text("Switch Framework to ${targetFw.label}?") },
            text = {
                Text(
                    "Your current Preview workspace already contains generated files/preview output. Switching frameworks will clear the current active preview workspace while keeping saved history versions intact.",
                    modifier = Modifier.testTag("framework_switch_warning_dialog")
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.setTargetFramework(targetFw, clearExistingWorkspace = true)
                        pendingFrameworkSwitch = null
                    },
                    modifier = Modifier.testTag("framework_switch_confirm_button")
                ) {
                    Text("Switch & Clear Preview", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingFrameworkSwitch = null }) {
                    Text("Cancel")
                }
            }
        )
    }
    inspectedSelection?.let { selection ->
        val providerItem = uiState.providers.find { it.provider == selection.model.hostingProvider }
        val healthSnap = healthMap[selection.model.hostingProvider]
        ModelDetailInspectorDialog(
            selection = selection,
            providerItem = providerItem,
            healthSnapshot = healthSnap,
            onDismiss = { inspectedSelection = null }
        )
    }
}

@Composable
private fun ModelDetailInspectorDialog(
    selection: ModelInspectorSelection,
    providerItem: ProviderUiItem?,
    healthSnapshot: ProviderHealthSnapshot?,
    onDismiss: () -> Unit
) {
    val tokens = SuperMixedDesign.tokens
    val model = selection.model
    val ranked = selection.rankedItem
    val isConfigured = providerItem?.isConfigured ?: false
    val connectionStateLabel = when {
        !isConfigured && model.hostingProvider.requiresUserApiKey -> "Not configured (API key required)"
        ranked?.isSelectable == true || (isConfigured && model.availabilityStatus == ModelAvailabilityStatus.FREE_API_AVAILABLE) ->
            "Connected & Ready"
        model.availabilityStatus == ModelAvailabilityStatus.RATE_LIMIT_REACHED -> "Rate Limited (cooling down)"
        else -> model.availabilityStatus.label
    }
    val capabilitiesText = buildString {
        append(model.supportedModalities.joinToString(", ") { it.label })
        append(" • Context: ${model.contextWindow} tokens")
        append(" • Native Thinking: ${if (model.supportsNativeThinking) "Yes" else "Prompt-guided"}")
        append(" • Modes: ${model.supportedThinkingModes.joinToString(", ") { it.displayName }}")
        ranked?.let { append(" • Verified Audit Capabilities: ${it.verifiedCapabilityCount}") }
    }
    val availabilityLabel = ranked?.availability?.label ?: model.availabilityStatus.label
    val quotaText = buildString {
        append(model.rateLimits)
        healthSnapshot?.quotaSummary?.takeIf { it.isNotBlank() }?.let {
            append(" • Live Provider Quota: $it")
        }
    }
    val verificationText = buildString {
        append(model.lastVerifiedTimestamp)
        val bench = ranked?.liveBenchmarkAccuracyPct
        if (bench != null) {
            append(" • Live Benchmark: $bench%")
        } else {
            append(" • Live Benchmark: Not executed yet")
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = tokens.colors.surfaceBackground,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = model.modelName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = tokens.colors.primaryText
                )
                Text(
                    text = "${model.originCompany.displayName} • ${model.hostingProvider.displayName} • $0.00 Free Tier",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.colors.primaryAccent
                )
            }
        },
        text = {
            val detailRows = remember(model, ranked, providerItem, healthSnapshot) {
                listOf(
                    Triple("Model Developer", model.originCompany.displayName, false),
                    Triple("API Host", model.hostingProvider.displayName, false),
                    Triple("Official Model ID", model.officialModelId, true),
                    Triple("Display Name", model.modelName, false),
                    Triple("Connection State", connectionStateLabel, false),
                    Triple("Supported Capabilities", capabilitiesText, false),
                    Triple("Availability", availabilityLabel, false),
                    Triple("Quota State", quotaText, false),
                    Triple("Last Verification", verificationText, false)
                )
            }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .testTag("model_detail_dialog"),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(detailRows, key = { it.first }) { (label, value, monospace) ->
                    InspectorDetailRow(label = label, value = value, monospace = monospace)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("model_detail_close_button")
            ) {
                Text("Close", color = tokens.colors.primaryAccent)
            }
        }
    )
}

@Composable
private fun InspectorDetailRow(
    label: String,
    value: String,
    monospace: Boolean = false
) {
    val tokens = SuperMixedDesign.tokens
    Surface(
        color = tokens.colors.elevatedBackground,
        shape = RoundedCornerShape(tokens.radii.sm),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, tokens.colors.divider, RoundedCornerShape(tokens.radii.sm))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = tokens.colors.primaryAccent
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = if (monospace) JetBrainsMonoFontFamily else MaterialTheme.typography.bodySmall.fontFamily,
                color = tokens.colors.primaryText
            )
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    val tokens = SuperMixedDesign.tokens
    Surface(
        color = tokens.colors.surfaceBackground,
        shape = RoundedCornerShape(tokens.radii.lg),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, tokens.colors.border, RoundedCornerShape(tokens.radii.lg))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = tokens.colors.primaryText
            )
            content()
        }
    }
}

@Composable
private fun ProviderConnectionCard(
    item: ProviderUiItem,
    draftKey: String,
    keysLocked: Boolean,
    onDraftChange: (String) -> Unit,
    onSaveKey: () -> Unit,
    onClearKey: () -> Unit,
    onTestConnection: () -> Unit,
    isOptionalFrontier: Boolean = false
) {
    val tokens = SuperMixedDesign.tokens
    Surface(
        color = tokens.colors.elevatedBackground,
        shape = RoundedCornerShape(tokens.radii.md),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, tokens.colors.border, RoundedCornerShape(tokens.radii.md))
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
                        text = item.provider.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (item.provider.requiresUserApiKey) {
                            item.maskedKeyPreview?.let { "Key saved: $it" }
                                ?: if (isOptionalFrontier) {
                                    "Optional official portal key (Android Keystore encrypted)"
                                } else {
                                    "Not configured (BYOK free tier)"
                                }
                        } else {
                            "Built-in App Check attestation (no API key required)"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (item.isConfigured) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (item.isConfigured) {
                    Icon(
                        imageVector = Icons.Outlined.CheckCircle,
                        contentDescription = "Configured",
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            if (item.provider.requiresUserApiKey) {
                OutlinedTextField(
                    value = draftKey,
                    onValueChange = onDraftChange,
                    enabled = !keysLocked,
                    label = {
                        Text(
                            if (isOptionalFrontier) {
                                "Enter ${item.provider.displayName} Official Key"
                            } else {
                                "Enter ${item.provider.displayName} Free API Key"
                            }
                        )
                    },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("provider_key_input_${item.provider.id}")
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onSaveKey,
                        enabled = !keysLocked && draftKey.isNotBlank(),
                        modifier = Modifier.testTag("save_key_${item.provider.id}")
                    ) {
                        Text("Save Key")
                    }
                    if (item.isConfigured) {
                        OutlinedButton(
                            onClick = onClearKey,
                            enabled = !keysLocked
                        ) {
                            Text("Clear")
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onTestConnection,
                    enabled = !item.isTesting && item.isConfigured,
                    modifier = Modifier.testTag("test_connection_${item.provider.id}")
                ) {
                    if (item.isTesting) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(if (isOptionalFrontier) "Verify Access" else "Test Connection")
                    }
                }
            }

            item.lastTestResult?.let { res ->
                Text(
                    text = res.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (res.success) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FrontierAccessMatrixCard(
    matrix: ModelAccessVerificationMatrix,
    isProbing: Boolean,
    onProbeAccess: () -> Unit
) {
    val tokens = SuperMixedDesign.tokens
    val statusColor = when (matrix.operationalStatus) {
        EngineOperationalStatus.READY -> tokens.colors.success
        EngineOperationalStatus.LIMITED,
        EngineOperationalStatus.PARTIALLY_AVAILABLE -> tokens.colors.warning
        EngineOperationalStatus.NOT_CONFIGURED -> tokens.colors.secondaryText
        else -> tokens.colors.error
    }
    Surface(
        color = tokens.colors.elevatedBackground,
        shape = RoundedCornerShape(tokens.radii.md),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, tokens.colors.border, RoundedCornerShape(tokens.radii.md))
            .testTag("model_access_card_${matrix.modelId}")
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
                        text = matrix.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.primaryText
                    )
                    Text(
                        text = "${matrix.modelId} • ${matrix.hostingProvider.displayName}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFontFamily,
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
                        text = matrix.operationalStatus.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            Text(
                text = matrix.statusDetail,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.secondaryText
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(
                    "1. Env" to matrix.codingEnvironmentSupported,
                    "2. Key" to matrix.runtimeProviderConfigured,
                    "3. Auth" to matrix.credentialsAccepted,
                    "4. Model" to matrix.modelAccountAuthorized,
                    "5. Live" to matrix.lastInferenceSucceeded
                ).forEach { (stage, ok) ->
                    val chipColor = if (ok) tokens.colors.success else tokens.colors.secondaryText
                    Surface(
                        color = tokens.colors.surfaceBackground,
                        shape = RoundedCornerShape(tokens.radii.pill),
                        modifier = Modifier.border(
                            1.dp,
                            chipColor.copy(alpha = 0.4f),
                            RoundedCornerShape(tokens.radii.pill)
                        )
                    ) {
                        Text(
                            text = if (ok) "$stage: YES" else "$stage: NO",
                            style = MaterialTheme.typography.labelSmall,
                            color = chipColor,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            OutlinedButton(
                onClick = onProbeAccess,
                enabled = !isProbing && matrix.runtimeProviderConfigured,
                modifier = Modifier.testTag("probe_model_${matrix.modelId}")
            ) {
                if (isProbing) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("Probe Model Access")
                }
            }
        }
    }
}

@Composable
private fun StatusBadge(status: ModelAvailabilityStatus) {
    val bgColor = when (status) {
        ModelAvailabilityStatus.FREE_API_AVAILABLE -> MaterialTheme.colorScheme.secondaryContainer
        ModelAvailabilityStatus.NOT_CONFIGURED -> MaterialTheme.colorScheme.surfaceVariant
        ModelAvailabilityStatus.PAID_API_ONLY,
        ModelAvailabilityStatus.RATE_LIMIT_REACHED,
        ModelAvailabilityStatus.FREE_API_UNAVAILABLE,
        ModelAvailabilityStatus.TEMPORARILY_UNAVAILABLE -> MaterialTheme.colorScheme.errorContainer
    }
    val textColor = when (status) {
        ModelAvailabilityStatus.FREE_API_AVAILABLE -> MaterialTheme.colorScheme.onSecondaryContainer
        ModelAvailabilityStatus.NOT_CONFIGURED -> MaterialTheme.colorScheme.onSurfaceVariant
        ModelAvailabilityStatus.PAID_API_ONLY,
        ModelAvailabilityStatus.RATE_LIMIT_REACHED,
        ModelAvailabilityStatus.FREE_API_UNAVAILABLE,
        ModelAvailabilityStatus.TEMPORARILY_UNAVAILABLE -> MaterialTheme.colorScheme.error
    }
    Surface(
        color = bgColor,
        shape = RoundedCornerShape(999.dp)
    ) {
        Text(
            text = status.label,
            style = MaterialTheme.typography.labelSmall,
            color = textColor,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}
