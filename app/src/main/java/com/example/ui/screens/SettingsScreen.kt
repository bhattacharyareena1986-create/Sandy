package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.height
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Assessment
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Shield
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
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.audit.GeminiQaStage
import com.example.data.models.TargetFramework
import com.example.di.AppContainer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.models.ModelMetadata
import com.example.models.ProviderHealthSnapshot
import com.example.models.RankedModelItem
import com.example.repositories.AppPreferences
import com.example.repositories.AppThemeMode
import com.example.repositories.CloudSyncStatus
import com.example.repositories.ConnectionMode
import androidx.compose.ui.graphics.Color
import com.example.providers.GatewayActivationStatus
import com.example.providers.GatewayActivationStatusKind
import com.example.security.AuthMode
import com.example.ui.components.AccountProfileCard
import com.example.ui.components.FirebaseAuthDiagnosticCard
import com.example.ui.components.ModelsAndFusionReportContent
import com.example.ui.state.ProviderUiItem
import com.example.ui.state.SettingsViewModel
import com.example.ui.state.SuperMixedProviderGroupUi
import com.example.ui.theme.AnimatedStatusDot
import com.example.ui.theme.GatewayActivationBlue
import com.example.ui.theme.GatewayActivationBlueBorderLight
import com.example.ui.theme.GatewayActivationBlueContainerDark
import com.example.ui.theme.GatewayActivationBlueContainerLight
import com.example.ui.theme.GatewayActivationBlueSubtextDark
import com.example.ui.theme.GatewayActivationBlueTextDark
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
    authMode: AuthMode = AuthMode.LOCAL_OFFLINE,
    isPreviewSession: Boolean = false,
    userDisplayName: String = "Local Creator",
    userEmail: String? = null,
    userPhotoUrl: String? = null,
    isFirebaseReady: Boolean = false,
    isAuthBusy: Boolean = false,
    onEditLocalName: ((String) -> Unit)? = null,
    onSignInWithGoogle: () -> Unit = {},
    scrollToSectionKey: String? = null,
    onConsumeScrollToSection: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val tokens = SuperMixedDesign.tokens
    val reducedMotion = rememberReducedMotion()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val healthMap by viewModel.healthSnapshots.collectAsStateWithLifecycle()
    val usageStats by viewModel.usageStats.collectAsStateWithLifecycle()
    val auditReports by viewModel.powerAuditReports.collectAsStateWithLifecycle()
    val requestRecords by viewModel.requestAuditRecords.collectAsStateWithLifecycle()
    val cooldowns by viewModel.quotaCooldowns.collectAsStateWithLifecycle()
    val deferredTasks by viewModel.deferredTasks.collectAsStateWithLifecycle()
    val cloudSyncStatus by viewModel.cloudSyncStatus.collectAsStateWithLifecycle()
    val userInfo by viewModel.userInfo.collectAsStateWithLifecycle()

    var selectedTab by remember { mutableStateOf(SettingsTab.ALL) }
    var showAdvancedDiagnostics by remember { mutableStateOf(false) }
    var showDeleteHistoryConfirm by remember { mutableStateOf(false) }
    var showClearMemoriesConfirm by remember { mutableStateOf(false) }
    var pendingFrameworkSwitch by remember { mutableStateOf<TargetFramework?>(null) }
    var inspectedSelection by remember { mutableStateOf<ModelInspectorSelection?>(null) }
    val keyDrafts = remember { mutableStateMapOf<HostingProvider, String>() }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val userMemoryRepository = remember(context) { AppContainer.getInstance(context).userMemoryRepository }
    val savedMemories by userMemoryRepository.observeMemories().collectAsStateWithLifecycle(initialValue = emptyList())

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            viewModel.exportWorkspaceBackup(context, uri)
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importWorkspaceBackup(context, uri)
        }
    }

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

            AnimatedVisibility(visible = showAdvancedDiagnostics) {
                FlowRow(
                    modifier = Modifier
                        .widthIn(max = 820.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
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
            }

            val listState = rememberLazyListState()
            LaunchedEffect(scrollToSectionKey) {
                if (scrollToSectionKey == "section_owner") {
                    listState.animateScrollToItem(3)
                    onConsumeScrollToSection()
                }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .widthIn(max = 820.dp)
                    .fillMaxWidth()
                    .testTag("settings_list"),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 36.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // SECTION 1: ACCOUNT
                item(key = "section_account_profile") {
                    SettingsSectionCard(title = "Account") {
                        val verifiedBadge = uiState.gatewayVerification
                            ?.takeIf { it.ok && it.verified && it.stagesPassed >= 5 }
                            ?.message
                        AccountProfileCard(
                            displayName = userInfo.first?.takeIf { it.isNotBlank() } ?: userDisplayName,
                            email = userInfo.second?.takeIf { it.isNotBlank() } ?: userEmail,
                            photoUrl = userPhotoUrl,
                            authMode = authMode,
                            isFirebaseReady = isFirebaseReady,
                            isBusy = isAuthBusy,
                            compact = false,
                            onEditLocalName = onEditLocalName,
                            onSignInWithGoogle = onSignInWithGoogle,
                            onSignOut = onSignOutRequested,
                            gatewayVerificationBadge = verifiedBadge
                        )
                        FirebaseAuthDiagnosticCard(
                            refreshTrigger = Pair(authMode, userInfo)
                        )
                    }
                }

                // SECTION 2: AI PROVIDERS & API KEYS (compact collapsible rows with honest status)
                item(key = "section_providers_compact") {
                    val keysLocked = uiState.isOwnerPasscodeConfigured && !uiState.isOwnerUnlocked
                    val connectedCount = uiState.providers.count { it.isConfigured }
                    SettingsSectionCard(title = "AI Providers & API Keys ($connectedCount/${uiState.providers.size} ready)") {
                        GatewayActivationStatusBanner(
                            status = uiState.gatewayActivationStatus,
                            isChecking = uiState.isTestingGateway ||
                                uiState.gatewayActivationStatus.kind == GatewayActivationStatusKind.CHECKING,
                            onReverifyNow = { viewModel.reverifySmartGatewayNow() }
                        )
                        Text(
                            text = "Tap any provider to configure or test your key. Keys stay encrypted on device via Android Keystore.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (keysLocked) {
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Provider key editing is protected by Owner Settings. Unlock in Owner Settings & Vault below to edit keys.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }
                        com.example.ui.components.SmartPasteAnyKeyCard(
                            enabled = !keysLocked,
                            onSaveDetectedKey = { provider, rawKey ->
                                val activeCount = viewModel.saveSmartProviderKey(provider, rawKey)
                                val label = com.example.security.ApiKeyPrefixDetector.friendlyLabel(provider)
                                android.widget.Toast.makeText(
                                    context,
                                    "Saved to $label • $activeCount Models Active",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }
                        )
                        com.example.ui.components.EncryptedKeyVaultControls(
                            enabled = !keysLocked,
                            onExportVault = { pin -> viewModel.exportEncryptedVault(pin) },
                            onRestoreVault = { vaultJson, pin -> viewModel.restoreEncryptedVault(vaultJson, pin) }
                        )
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
                                onTestConnection = { viewModel.testProviderConnection(item.provider) },
                                collapsible = true
                            )
                        }
                        var videoByokExpanded by remember { mutableStateOf(false) }
                        var quickVideoEndpoint by remember { mutableStateOf(viewModel.getByokVideoEndpoint()) }
                        var quickVideoKey by remember { mutableStateOf("") }
                        val hasQuickVideoByok = viewModel.hasByokVideoKey()
                        val videoStatusBg = if (hasQuickVideoByok) Color(0xFFE6F4EA) else Color(0xFFFEF7E0)
                        val videoStatusFg = if (hasQuickVideoByok) Color(0xFF137333) else Color(0xFFB06000)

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
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { videoByokExpanded = !videoByokExpanded }
                                        .minimumInteractiveComponentSize()
                                        .testTag("quick_byok_video_row"),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "BYOK Neural Video",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = "Hugging Face Wan 2.1, fal.ai, Replicate, or Custom",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Surface(color = videoStatusBg, shape = RoundedCornerShape(999.dp)) {
                                            Text(
                                                text = if (hasQuickVideoByok) "Connected" else "Optional",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = videoStatusFg,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                            )
                                        }
                                        Icon(
                                            imageVector = if (videoByokExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                            contentDescription = if (videoByokExpanded) "Collapse" else "Expand",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                AnimatedVisibility(visible = videoByokExpanded) {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        val presets = remember {
                                            listOf(
                                                "Hugging Face (Wan 2.1 / LTX-Video)" to "https://router.huggingface.co/fal-ai/fal-ai/wan/v2.1/text-to-video",
                                                "fal.ai" to "https://queue.fal.run/fal-ai/wan/v2.1/text-to-video",
                                                "Replicate" to "https://api.replicate.com/v1/predictions",
                                                "Custom OpenAI-Compatible" to "https://api.example.com/v1/video/generations"
                                            )
                                        }
                                        FlowRow(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            presets.forEach { (label, url) ->
                                                FilterChip(
                                                    selected = quickVideoEndpoint.trim().equals(url, ignoreCase = true),
                                                    onClick = { quickVideoEndpoint = url },
                                                    label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                                                    modifier = Modifier.minimumInteractiveComponentSize()
                                                )
                                            }
                                        }
                                        OutlinedTextField(
                                            value = quickVideoEndpoint,
                                            onValueChange = { quickVideoEndpoint = it },
                                            enabled = !keysLocked,
                                            label = { Text("Neural Video HTTPS Endpoint") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth().testTag("quick_byok_video_endpoint_input")
                                        )
                                        OutlinedTextField(
                                            value = quickVideoKey,
                                            onValueChange = { quickVideoKey = it },
                                            enabled = !keysLocked,
                                            label = { Text(if (hasQuickVideoByok) "API Key (Saved — replace)" else "API Key") },
                                            singleLine = true,
                                            visualTransformation = PasswordVisualTransformation(),
                                            modifier = Modifier.fillMaxWidth().testTag("quick_byok_video_key_input")
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Button(
                                                onClick = {
                                                    viewModel.saveByokVideoConfig(quickVideoEndpoint, quickVideoKey)
                                                    quickVideoKey = ""
                                                },
                                                enabled = !keysLocked && quickVideoEndpoint.isNotBlank(),
                                                modifier = Modifier.testTag("quick_byok_video_save")
                                            ) {
                                                Text("Save")
                                            }
                                            if (hasQuickVideoByok) {
                                                OutlinedButton(
                                                    onClick = { viewModel.clearByokVideoKey() },
                                                    enabled = !keysLocked
                                                ) {
                                                    Text("Clear Key")
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        Surface(
                            color = tokens.colors.elevatedBackground,
                            shape = RoundedCornerShape(tokens.radii.md),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, tokens.colors.border, RoundedCornerShape(tokens.radii.md))
                                .testTag("carbon_video_providers_status_card")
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
                                            text = "Carbon Fusion Video Providers (Cloudflare Gateway)",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = "Read-only status from /v1/video/providers. Keys stay on Cloudflare Secrets, never in APK.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = { viewModel.refreshCarbonVideoProviders() },
                                        enabled = !uiState.isLoadingCarbonVideoProviders,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.minimumInteractiveComponentSize().testTag("carbon_video_providers_refresh")
                                    ) {
                                        Text(if (uiState.isLoadingCarbonVideoProviders) "Checking..." else "Refresh", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                                val snap = uiState.carbonVideoProviders
                                if (snap == null) {
                                    Text(
                                        text = "Tap Refresh to check configured optional secrets (OPENAI_API_KEY [Sora 2], GEMINI_VEO_API_KEY / VEO_API_KEY [Veo 3.1], SEEDANCE_API_KEY / BYTEPLUS_API_KEY, GEMINI_OMNI_API_KEY, KLING_API_KEY, META_MUSE_API_KEY, DASHSCOPE_API_KEY, RUNWAY_API_KEY). Free 4D Director + Storyboard Mode ($0.00) is always available.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    Text(
                                        text = if (snap.hasPaidVideoProvider) {
                                            "${snap.configuredVideoProviderCount} paid video provider(s) active on Worker + Free Storyboard fallback ready."
                                        } else {
                                            "0 paid video secrets set — Free 4D Director & Storyboard Mode ($0.00) active."
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (snap.hasPaidVideoProvider) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        snap.providers.forEach { p ->
                                            Surface(
                                                color = if (p.configured) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                                shape = RoundedCornerShape(999.dp)
                                            ) {
                                                Text(
                                                    text = "${p.displayName}: ${if (p.configured) "READY" else "Not Set"}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (p.configured) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        Surface(
                            color = tokens.colors.elevatedBackground,
                            shape = RoundedCornerShape(tokens.radii.md),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, tokens.colors.border, RoundedCornerShape(tokens.radii.md))
                                .testTag("carbon_image_providers_status_card")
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
                                            text = "Carbon Fusion Image Providers (Cloudflare Gateway)",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = "Read-only status from /v1/image/providers. Tier 0 FLUX Free is active by default; paid keys stay on Cloudflare Secrets.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = { viewModel.refreshCarbonImageProviders() },
                                        enabled = !uiState.isLoadingCarbonImageProviders,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.minimumInteractiveComponentSize().testTag("carbon_image_providers_refresh")
                                    ) {
                                        Text(if (uiState.isLoadingCarbonImageProviders) "Checking..." else "Refresh", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                                val imgSnap = uiState.carbonImageProviders
                                if (imgSnap == null) {
                                    Text(
                                        text = "Tap Refresh to check Tier 0 FLUX + optional Cloudflare Secrets (OPENAI_API_KEY, GEMINI_NANO_BANANA_KEY, IDEOGRAM_API_KEY, BFL_API_KEY, RECRAFT_API_TOKEN, META_MUSE_API_KEY, KLING_API_KEY).",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    Text(
                                        text = if (imgSnap.configuredPaidProviderCount > 0) {
                                            "Tier 0 FLUX Free Active + ${imgSnap.configuredPaidProviderCount} paid image provider(s) ready."
                                        } else {
                                            "Tier 0 Cloudflare Workers AI FLUX Free ($0.00) active by default."
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        imgSnap.providers.forEach { p ->
                                            Surface(
                                                color = if (p.configured) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                                shape = RoundedCornerShape(999.dp)
                                            ) {
                                                Text(
                                                    text = "${p.displayName}: ${if (p.configured) "READY" else "Not Set"}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (p.configured) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // SECTION 3: APPEARANCE & VOICE
                item(key = "section_appearance_quick") {
                    SettingsSectionCard(title = "Appearance & Voice") {
                        Text("Theme", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AppThemeMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = prefs.themeMode == mode,
                                    onClick = { viewModel.setThemeMode(mode) },
                                    label = { Text(mode.label) },
                                    modifier = Modifier.minimumInteractiveComponentSize().testTag("theme_chip_${mode.name.lowercase()}")
                                )
                            }
                        }
                        HorizontalDivider(color = tokens.colors.divider)
                        Text("Voice & Response Language", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("Auto-Detect", "English", "বাংলা (Bengali)").forEach { lang ->
                                FilterChip(
                                    selected = prefs.preferredLanguage == lang,
                                    onClick = { viewModel.setPreferredLanguage(lang) },
                                    label = { Text(lang) },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                )
                            }
                        }
                        Text(
                            text = "Read-Aloud playback speed (1.0x–2.0x) can be adjusted live from the Playground Read-Aloud bar.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // SECTION 3B: OWNER SETTINGS & MODEL VAULT (Always accessible for Backup/Restore & Custom Owner Models)
                item(key = "section_owner") {
                    OwnerSettingsCard(
                        isPasscodeConfigured = uiState.isOwnerPasscodeConfigured,
                        isUnlocked = uiState.isOwnerUnlocked,
                        statusMessage = uiState.ownerStatusMessage,
                        onSetupPasscode = viewModel::setupOwnerPasscode,
                        onUnlock = viewModel::unlockOwnerSettings,
                        onLock = viewModel::lockOwnerSettings,
                        onChangePasscode = viewModel::changeOwnerPasscode,
                        onResetAndWipeKeys = viewModel::resetOwnerCredentialAndKeys,
                        ownerModels = uiState.ownerModels,
                        ownerVaultStatusMessage = uiState.ownerVaultStatusMessage,
                        onExportOwnerModels = { uri -> viewModel.exportOwnerModelsBackup(context, uri) },
                        onImportOwnerModels = { uri -> viewModel.importOwnerModelsBackup(context, uri) },
                        onCreateCustomOwnerModel = viewModel::createCustomOwnerModel,
                        onDeleteCustomOwnerModel = viewModel::deleteCustomOwnerModel
                    )
                }

                // SECTION 4: COLLAPSED ADVANCED & DIAGNOSTICS (preserves 100% of existing tools)
                item(key = "section_advanced_toggle") {
                    Surface(
                        color = tokens.colors.surfaceBackground,
                        shape = RoundedCornerShape(tokens.radii.lg),
                        onClick = { showAdvancedDiagnostics = !showAdvancedDiagnostics },
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, tokens.colors.border, RoundedCornerShape(tokens.radii.lg))
                            .minimumInteractiveComponentSize()
                            .testTag("settings_advanced_toggle")
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "Advanced & Diagnostics",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = tokens.colors.primaryText
                                )
                                Text(
                                    text = "Verify All Models, QA Test, Smart Proxy, Memory Bank, Model Registry & BYOK presets",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.colors.secondaryText,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Icon(
                                imageVector = if (showAdvancedDiagnostics) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                contentDescription = if (showAdvancedDiagnostics) "Collapse advanced" else "Expand advanced",
                                tint = tokens.colors.primaryAccent
                            )
                        }
                    }
                }

                if (showAdvancedDiagnostics && (selectedTab == SettingsTab.ALL || selectedTab == SettingsTab.PROVIDERS || selectedTab == SettingsTab.FUSION_REPORT)) {
                    item(key = "section_super_mixed_active_fused") {
                        SuperMixedActiveFusedModelsCard(
                            activeCount = uiState.activeFusedModelsCount,
                            groups = uiState.activeFusedProviderGroups,
                            isRefreshing = uiState.isRefreshingFusedModels,
                            onRefresh = { viewModel.refreshActiveFusedModels() }
                        )
                    }
                }

                // VERIFY ALL MODELS — HONEST LIVE DIAGNOSTIC RUNNER
                if (showAdvancedDiagnostics && (selectedTab == SettingsTab.ALL || selectedTab == SettingsTab.PROVIDERS || selectedTab == SettingsTab.AUDIT)) {
                    item(key = "section_verify_all_models") {
                        val verSummary = uiState.modelVerificationSummary
                        val verDateFmt = remember { SimpleDateFormat("MMM dd, HH:mm:ss", Locale.US) }
                        SettingsSectionCard(title = "Verify All Models — Live Truth Table") {
                            Text(
                                text = "Pings every registered \$0.00 model individually (max 3 concurrent, 15s timeout), logs exact HTTP status, latency, and server-returned JSON model ID to catch spoofing/redirects. Persisted across restarts.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Button(
                                    onClick = { viewModel.verifyAllModels() },
                                    enabled = !uiState.isVerifyingAllModels,
                                    modifier = Modifier.testTag("settings_verify_all_models_button")
                                ) {
                                    if (uiState.isVerifyingAllModels) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.onPrimary
                                        )
                                        Spacer(Modifier.size(8.dp))
                                        Text("Verifying...")
                                    } else {
                                        Icon(
                                            imageVector = Icons.Outlined.VerifiedUser,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(Modifier.size(6.dp))
                                        Text("Verify All Models")
                                    }
                                }
                                verSummary.lastRunEpochMs?.let { ts ->
                                    Text(
                                        text = "Last: ${verDateFmt.format(Date(ts))}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = tokens.colors.secondaryText
                                    )
                                }
                            }
                            uiState.verificationProgressText?.let { prog ->
                                Text(
                                    text = prog,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.colors.primaryAccent,
                                    fontFamily = JetBrainsMonoFontFamily
                                )
                            }
                            if (verSummary.total > 0) {
                                Surface(
                                    color = tokens.colors.elevatedBackground,
                                    shape = RoundedCornerShape(tokens.radii.md),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .border(1.dp, tokens.colors.border, RoundedCornerShape(tokens.radii.md))
                                ) {
                                    Column(
                                        modifier = Modifier.padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = "Responded: ${verSummary.responded} | No Key: ${verSummary.noApiKey} | Failed/Skipped: ${verSummary.failedOrSkipped}" +
                                                if (verSummary.mismatches > 0) " | MISMATCH: ${verSummary.mismatches}" else "",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = if (verSummary.mismatches > 0) tokens.colors.warning else tokens.colors.primaryText
                                        )
                                        if (verSummary.openRouterFreeRemaining != null || verSummary.openRouterFreeLimit != null) {
                                            Text(
                                                text = "OpenRouter free_model_daily_requests: ${verSummary.openRouterFreeRemaining ?: "?"} remaining" +
                                                    (verSummary.openRouterFreeLimit?.let { " / $it limit" } ?: ""),
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                color = tokens.colors.primaryAccent
                                            )
                                        }
                                        HorizontalDivider(color = tokens.colors.border.copy(alpha = 0.5f))
                                        verSummary.entries.forEach { entry ->
                                            val diagStatus = com.example.audit.ModelVerificationSummary.diagnosticLabelFor(entry)
                                            val statusColor = when {
                                                entry.modelMismatchDetected -> tokens.colors.warning
                                                entry.responseReceived -> tokens.colors.success
                                                entry.httpStatus == "NO_API_KEY" -> tokens.colors.secondaryText
                                                else -> tokens.colors.error
                                            }
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(vertical = 3.dp)
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(
                                                        text = entry.displayName,
                                                        style = MaterialTheme.typography.labelMedium,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = tokens.colors.primaryText,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                    Text(
                                                        text = if (entry.latencyMillis > 0L) "$diagStatus • ${entry.latencyMillis}ms" else diagStatus,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontFamily = JetBrainsMonoFontFamily,
                                                        fontWeight = FontWeight.Bold,
                                                        color = statusColor
                                                    )
                                                }
                                                Text(
                                                    text = "${entry.modelId} • ${entry.provider}" +
                                                        (entry.actualModelReturned?.let { " → returned: $it" }
                                                            ?: if (entry.responseReceived) " → model ID not echoed" else ""),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    color = tokens.colors.secondaryText,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                entry.errorReason?.let { reason ->
                                                    Text(
                                                        text = reason,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = if (entry.modelMismatchDetected) tokens.colors.warning else tokens.colors.error,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis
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

                // GEMINI TEST — AUTONOMOUS QA SUITE
                if (showAdvancedDiagnostics && (selectedTab == SettingsTab.ALL || selectedTab == SettingsTab.PROVIDERS || selectedTab == SettingsTab.AUDIT)) {
                    item(key = "section_gemini_test") {
                        val qaState = uiState.qaState
                        val activeReport = qaState.latestReport ?: uiState.savedQaReports.firstOrNull()
                        val dateFmt = remember { SimpleDateFormat("MMM dd, HH:mm:ss", Locale.US) }
                        SettingsSectionCard(title = "Gemini Test — Autonomous QA Suite") {
                            Text(
                                text = "Autonomous 4-stage engine verification: Static Code Audit • WebView Console & FPS Stress • Gameplay Video • Source ZIP & Link.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            // Rainbow Run Test Button
                            Box(
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .tactilePressScale(enabled = !qaState.isRunning)
                                    .clip(RoundedCornerShape(tokens.radii.pill))
                                    .background(tokens.colors.rainbowTestGradient)
                                    .clickable(enabled = !qaState.isRunning) { viewModel.runGeminiTest(context) }
                                    .padding(horizontal = 16.dp, vertical = 10.dp)
                                    .testTag("settings_run_gemini_test_button")
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (qaState.isRunning) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = tokens.colors.rainbowContentColor
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Outlined.PlayArrow,
                                            contentDescription = null,
                                            tint = tokens.colors.rainbowContentColor,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Text(
                                        text = if (qaState.isRunning) "Running 4-Stage QA..." else "Run Full QA Test",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = tokens.colors.rainbowContentColor
                                    )
                                }
                            }

                            // Live Progress Card
                            if (qaState.isRunning || qaState.stage != GeminiQaStage.IDLE) {
                                Surface(
                                    color = tokens.colors.elevatedBackground,
                                    shape = RoundedCornerShape(tokens.radii.md),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .border(1.dp, tokens.colors.border, RoundedCornerShape(tokens.radii.md))
                                        .testTag("settings_qa_progress_card")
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
                                            Text(
                                                text = qaState.stage.label,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.Bold,
                                                color = tokens.colors.primaryAccent
                                            )
                                            Text(
                                                text = "${qaState.progressPercent}%",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = tokens.colors.primaryText
                                            )
                                        }
                                        LinearProgressIndicator(
                                            progress = { (qaState.progressPercent / 100f).coerceIn(0f, 1f) },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(6.dp)
                                                .clip(RoundedCornerShape(tokens.radii.pill)),
                                            color = tokens.colors.primaryAccent,
                                            trackColor = tokens.colors.surfaceBackground
                                        )
                                        if (qaState.statusMessage.isNotBlank()) {
                                            Text(
                                                text = qaState.statusMessage,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = tokens.colors.secondaryText
                                            )
                                        }
                                    }
                                }
                            }

                            // Feedback Banner
                            qaState.actionFeedback?.let { feedback ->
                                Surface(
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    shape = RoundedCornerShape(tokens.radii.sm),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = feedback,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextButton(onClick = { viewModel.clearQaFeedback() }) {
                                            Text("OK")
                                        }
                                    }
                                }
                            }

                            // Latest Report Details & Direct Actions
                            if (activeReport != null) {
                                val verdictColor = if (activeReport.overallPassed) tokens.colors.success else tokens.colors.error
                                Surface(
                                    color = tokens.colors.elevatedBackground,
                                    shape = RoundedCornerShape(tokens.radii.md),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .border(1.dp, verdictColor.copy(alpha = 0.45f), RoundedCornerShape(tokens.radii.md))
                                        .testTag("settings_qa_report_card")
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
                                                    text = activeReport.projectTitle,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = tokens.colors.primaryText
                                                )
                                                Text(
                                                    text = dateFmt.format(Date(activeReport.createdAtEpochMs)),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = tokens.colors.secondaryText
                                                )
                                            }
                                            Surface(
                                                color = tokens.colors.surfaceBackground,
                                                shape = RoundedCornerShape(tokens.radii.pill),
                                                modifier = Modifier.border(
                                                    1.dp,
                                                    verdictColor.copy(alpha = 0.55f),
                                                    RoundedCornerShape(tokens.radii.pill)
                                                )
                                            ) {
                                                Text(
                                                    text = if (activeReport.overallPassed) "PASS" else "ISSUES DETECTED",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = verdictColor,
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                                )
                                            }
                                        }

                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Surface(
                                                color = tokens.colors.surfaceBackground,
                                                shape = RoundedCornerShape(tokens.radii.pill),
                                                modifier = Modifier.border(1.dp, tokens.colors.divider, RoundedCornerShape(tokens.radii.pill))
                                            ) {
                                                Text(
                                                    text = "Avg FPS: ${"%.1f".format(activeReport.averageFps)}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = tokens.colors.primaryAccent,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                )
                                            }
                                            Surface(
                                                color = tokens.colors.surfaceBackground,
                                                shape = RoundedCornerShape(tokens.radii.pill),
                                                modifier = Modifier.border(1.dp, tokens.colors.divider, RoundedCornerShape(tokens.radii.pill))
                                            ) {
                                                Text(
                                                    text = "Issues: ${activeReport.staticIssuesCount}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (activeReport.staticIssuesCount == 0) tokens.colors.success else tokens.colors.error,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                )
                                            }
                                            Surface(
                                                color = tokens.colors.surfaceBackground,
                                                shape = RoundedCornerShape(tokens.radii.pill),
                                                modifier = Modifier.border(1.dp, tokens.colors.divider, RoundedCornerShape(tokens.radii.pill))
                                            ) {
                                                Text(
                                                    text = "Errors: ${activeReport.runtimeErrorsCount}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (activeReport.runtimeErrorsCount == 0) tokens.colors.success else tokens.colors.error,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                )
                                            }
                                        }

                                        // Direct Download and Share Actions
                                        FlowRow(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Button(
                                                onClick = { viewModel.downloadQaReport(context, activeReport) },
                                                modifier = Modifier.testTag("settings_qa_download_report_button")
                                            ) {
                                                Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.size(6.dp))
                                                Text("Download Report (.md)")
                                            }
                                            Button(
                                                onClick = { viewModel.downloadQaProjectZip(context, activeReport) },
                                                modifier = Modifier.testTag("settings_qa_download_zip_button")
                                            ) {
                                                Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.size(6.dp))
                                                Text("Download Project (.zip)")
                                            }
                                            OutlinedButton(
                                                onClick = { viewModel.shareQaFiles(context, activeReport) },
                                                modifier = Modifier.testTag("settings_qa_share_files_button")
                                            ) {
                                                Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.size(6.dp))
                                                Text("Share Files")
                                            }
                                            val hasRealUrl = activeReport.liveLinkUrl?.let {
                                                it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
                                            } == true
                                            OutlinedButton(
                                                onClick = { viewModel.copyQaLiveLink(context, activeReport) },
                                                enabled = hasRealUrl || uiState.isGitHubTokenSaved,
                                                modifier = Modifier.testTag("settings_qa_copy_link_button")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Outlined.Link,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Spacer(Modifier.size(6.dp))
                                                Text(if (hasRealUrl) "Copy Live Link" else "Publish & Copy Gist URL")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // SMART CLOUDFLARE GATEWAY (provider cards live once in top AI Providers & API Keys section)
                if (showAdvancedDiagnostics && (selectedTab == SettingsTab.ALL || selectedTab == SettingsTab.PROVIDERS)) {

                    item(key = "section_smart_gateway") {
                        var gatewayUrlDraft by remember(prefs.gatewayBaseUrl) { mutableStateOf(prefs.gatewayBaseUrl) }
                        var gatewayTokenDraft by remember { mutableStateOf("") }
                        SettingsSectionCard(title = "Smart Proxy Server (Cloudflare • \$0.00 Free Tier)") {
                            Text(
                                text = "Route requests through your self-hosted Cloudflare Worker for server-side key pooling and instant failover, or use Direct Mode with local Android Keystore keys.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                ConnectionMode.entries.forEach { mode ->
                                    FilterChip(
                                        selected = prefs.connectionMode == mode,
                                        onClick = { viewModel.setConnectionMode(mode) },
                                        label = { Text(mode.label) },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("gateway_mode_${mode.name.lowercase()}")
                                    )
                                }
                            }
                            OutlinedTextField(
                                value = gatewayUrlDraft,
                                onValueChange = { gatewayUrlDraft = it },
                                label = { Text("Gateway Base URL (https://...)") },
                                placeholder = { Text("https://sandy.bhattacharyareena1986.workers.dev") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("gateway_url_input")
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                OutlinedButton(
                                    onClick = { viewModel.saveGatewayBaseUrl(gatewayUrlDraft) },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("gateway_save_url_button")
                                ) {
                                    Text("Save URL")
                                }
                                if (prefs.gatewayBaseUrl.isNotBlank()) {
                                    Text(
                                        text = "Saved: ${prefs.gatewayBaseUrl}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .align(Alignment.CenterVertically)
                                            .weight(1f)
                                    )
                                }
                            }
                            OutlinedTextField(
                                value = gatewayTokenDraft,
                                onValueChange = { gatewayTokenDraft = it },
                                label = { Text("Gateway Client Token (Encrypted)") },
                                placeholder = {
                                    Text(
                                        if (uiState.isGatewayTokenSaved) {
                                            "Saved (${uiState.gatewayTokenMaskedPreview ?: "••••"}) — paste to replace"
                                        } else {
                                            "Matches GATEWAY_CLIENT_TOKEN Wrangler secret"
                                        }
                                    )
                                },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("gateway_token_input")
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Button(
                                    onClick = {
                                        viewModel.saveGatewayClientToken(gatewayTokenDraft)
                                        gatewayTokenDraft = ""
                                    },
                                    enabled = gatewayTokenDraft.isNotBlank(),
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("gateway_save_token_button")
                                ) {
                                    Text("Save Token")
                                }
                                if (uiState.isGatewayTokenSaved) {
                                    OutlinedButton(
                                        onClick = { viewModel.saveGatewayClientToken("") },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("gateway_clear_token_button")
                                    ) {
                                        Text("Clear")
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Auto-Fallback to Direct Mode",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "Switch to local API keys automatically on Worker Error 1027, 5xx, DNS error, or timeout.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = prefs.autoFallbackToDirect,
                                    onCheckedChange = { viewModel.setAutoFallbackToDirect(it) },
                                    modifier = Modifier.testTag("gateway_auto_fallback_switch")
                                )
                            }
                            val effectiveGwUrl = AppPreferences.effectiveGatewayBaseUrl(prefs)
                            uiState.gatewayVerification?.let { vRes ->
                                Surface(
                                    color = if (vRes.ok) {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.errorContainer
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("gateway_section_verification_badge")
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = if (vRes.ok) {
                                                vRes.message
                                            } else {
                                                vRes.formatFailureHeadline()
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (vRes.ok) {
                                                MaterialTheme.colorScheme.onSecondaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onErrorContainer
                                            }
                                        )
                                        if (vRes.liveProbeResults.isNotEmpty()) {
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                vRes.liveProbeResults.forEach { probe ->
                                                    Surface(
                                                        color = if (probe.ok) {
                                                            MaterialTheme.colorScheme.primaryContainer
                                                        } else {
                                                            MaterialTheme.colorScheme.errorContainer
                                                        },
                                                        shape = RoundedCornerShape(6.dp),
                                                        modifier = Modifier.testTag("gateway_live_probe_${probe.provider}")
                                                    ) {
                                                        Text(
                                                            text = if (probe.ok) {
                                                                "${probe.provider}: ${probe.workingKeys}/${probe.totalKeys} OK (${probe.latencyMs}ms)"
                                                            } else {
                                                                "${probe.provider}: FAIL HTTP ${probe.httpStatus}"
                                                            },
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = if (probe.ok) {
                                                                MaterialTheme.colorScheme.onPrimaryContainer
                                                            } else {
                                                                MaterialTheme.colorScheme.onErrorContainer
                                                            },
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        if (!vRes.ok) {
                                            OutlinedButton(
                                                onClick = { viewModel.retryGatewayVerification() },
                                                enabled = !uiState.isTestingGateway,
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("gateway_retry_verify_button")
                                            ) {
                                                Text("Retry Verify")
                                            }
                                        }
                                    }
                                }
                            }
                            if (prefs.gatewayBaseUrl.isBlank() && effectiveGwUrl.isNotBlank()) {
                                Text(
                                    text = "Using default build gateway: $effectiveGwUrl",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Button(
                                onClick = {
                                    viewModel.saveConnectAndVerifyGateway(gatewayUrlDraft, gatewayTokenDraft)
                                    gatewayTokenDraft = ""
                                },
                                enabled = !uiState.isTestingGateway,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .testTag("gateway_save_connect_verify_button")
                            ) {
                                if (uiState.isTestingGateway) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                    Spacer(modifier = Modifier.size(8.dp))
                                }
                                Text(
                                    text = if (uiState.isTestingGateway) {
                                        "Connecting & Verifying..."
                                    } else {
                                        "Save, Connect & Verify All Models"
                                    }
                                )
                            }
                            OutlinedButton(
                                onClick = { viewModel.testGatewayAndSyncModels() },
                                enabled = !uiState.isTestingGateway,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .testTag("gateway_test_sync_button")
                            ) {
                                Text(
                                    text = if (uiState.isTestingGateway) "Testing & Syncing..." else "Test Connection & Sync Models"
                                )
                            }

                            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                            var cfAccountDraft by remember { mutableStateOf(viewModel.getCloudflareAccountId()) }
                            var cfTokenDraft by remember { mutableStateOf("") }
                            var paidGeminiDraft by remember { mutableStateOf("") }
                            var videoEndpointDraft by remember { mutableStateOf(viewModel.getByokVideoEndpoint()) }
                            var videoKeyDraft by remember { mutableStateOf("") }
                            val hasProxyReady = AppPreferences.isValidGatewayUrl(effectiveGwUrl) &&
                                (viewModel.hasGatewayClientToken() || authMode == AuthMode.GOOGLE_FIREBASE)
                            val hasPaidGemini = viewModel.hasPaidGeminiBillingKey()
                            val hasVideoByok = viewModel.hasByokVideoKey() && videoEndpointDraft.isNotBlank()

                            Text(
                                text = "Lumina & Chronos Multimodal Settings",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Powers LUMINA APEX-X (Images) and CHRONOS APEX-V (Video). Free Cloud Mode uses $0.00 Cloudflare Workers AI; optional BYOK keys unlock Nano Banana 3 and Neural Video Clips.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Surface(
                                    color = if (hasProxyReady) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                    shape = RoundedCornerShape(999.dp)
                                ) {
                                    Text(
                                        text = if (hasProxyReady) "Proxy: Free Cloud ($0.00)" else "Proxy: Not Set",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (hasProxyReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                    )
                                }
                                Surface(
                                    color = if (hasPaidGemini) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                    shape = RoundedCornerShape(999.dp)
                                ) {
                                    Text(
                                        text = if (hasPaidGemini) "Nano Banana 3: Active (BYOK)" else "Images: Free Cloud Mode ($0.00)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (hasPaidGemini) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                    )
                                }
                            }

                            OutlinedTextField(
                                value = cfAccountDraft,
                                onValueChange = { cfAccountDraft = it },
                                label = { Text("Cloudflare Account ID (optional direct $0.00 fallback)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("cf_account_id_input")
                            )
                            OutlinedTextField(
                                value = cfTokenDraft,
                                onValueChange = { cfTokenDraft = it },
                                label = { Text(if (viewModel.hasCloudflareAiToken()) "Workers AI Token (Saved — enter to replace)" else "Workers AI API Token") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth().testTag("cf_ai_token_input")
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        viewModel.saveCloudflareAiCredentials(cfAccountDraft, cfTokenDraft)
                                        cfTokenDraft = ""
                                    },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Text("Save Workers AI")
                                }
                                if (viewModel.hasCloudflareAiToken()) {
                                    OutlinedButton(
                                        onClick = { viewModel.clearCloudflareAiToken() },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) { Text("Clear") }
                                }
                            }

                            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                            Text(
                                text = "Optional BYOK Gemini Key (Nano Banana 3 / Veo)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            OutlinedTextField(
                                value = paidGeminiDraft,
                                onValueChange = { paidGeminiDraft = it },
                                label = { Text(if (hasPaidGemini) "Paid Gemini Key (Active BYOK — replace)" else "Paid Gemini API Key (optional)") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth().testTag("lumina_paid_gemini_key_input")
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        if (paidGeminiDraft.isNotBlank()) {
                                            viewModel.savePaidGeminiKey(paidGeminiDraft)
                                            paidGeminiDraft = ""
                                        }
                                    },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) { Text("Save Gemini BYOK") }
                                if (hasPaidGemini) {
                                    OutlinedButton(
                                        onClick = { viewModel.clearPaidGeminiKey() },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) { Text("Clear") }
                                }
                            }

                            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Optional Neural Video Key",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Surface(
                                    color = if (hasVideoByok) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                    shape = RoundedCornerShape(999.dp)
                                ) {
                                    Text(
                                        text = if (hasVideoByok) "Active (BYOK)" else "Free Cloud Mode ($0.00)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (hasVideoByok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                            Text(
                                text = "Quick Endpoint Presets",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val videoPresets = remember {
                                listOf(
                                    "Hugging Face (Wan 2.1 / LTX-Video)" to "https://router.huggingface.co/fal-ai/fal-ai/wan/v2.1/text-to-video",
                                    "fal.ai" to "https://queue.fal.run/fal-ai/wan/v2.1/text-to-video",
                                    "Replicate" to "https://api.replicate.com/v1/predictions",
                                    "Custom OpenAI-Compatible" to "https://api.example.com/v1/video/generations"
                                )
                            }
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                videoPresets.forEach { (label, presetUrl) ->
                                    FilterChip(
                                        selected = videoEndpointDraft.trim().equals(presetUrl, ignoreCase = true),
                                        onClick = { videoEndpointDraft = presetUrl },
                                        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    )
                                }
                            }
                            OutlinedTextField(
                                value = videoEndpointDraft,
                                onValueChange = { videoEndpointDraft = it },
                                label = { Text("Neural Video HTTPS Endpoint (HF / fal.ai / Replicate / Custom)") },
                                placeholder = { Text("https://api.example.com/v1/video/generations") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("byok_video_endpoint_input")
                            )
                            OutlinedTextField(
                                value = videoKeyDraft,
                                onValueChange = { videoKeyDraft = it },
                                label = { Text(if (viewModel.hasByokVideoKey()) "Neural Video API Key (Saved — replace)" else "Neural Video API Key") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth().testTag("byok_video_key_input")
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        viewModel.saveByokVideoConfig(videoEndpointDraft, videoKeyDraft)
                                        videoKeyDraft = ""
                                    },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Text("Save Video BYOK")
                                }
                                if (viewModel.hasByokVideoKey()) {
                                    OutlinedButton(
                                        onClick = { viewModel.clearByokVideoKey() },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) { Text("Clear") }
                                }
                            }
                            uiState.gatewayHealthResult?.let { health ->
                                Surface(
                                    color = if (health.ok) {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.errorContainer
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = health.message,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Medium,
                                            color = if (health.ok) {
                                                MaterialTheme.colorScheme.onSecondaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onErrorContainer
                                            }
                                        )
                                        if (health.configuredProviders.isNotEmpty()) {
                                            val summary = health.configuredProviders.entries.joinToString(" • ") { (k, v) ->
                                                "${k.uppercase()}: ${if (v) "ON" else "OFF"}"
                                            }
                                            Text(
                                                text = summary,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                color = if (health.ok) {
                                                    MaterialTheme.colorScheme.onSecondaryContainer
                                                } else {
                                                    MaterialTheme.colorScheme.onErrorContainer
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item(key = "section_optional_paid_byok") {
                        var showOptionalPaidByok by remember { mutableStateOf(false) }
                        var paidGeminiDraft by remember { mutableStateOf("") }
                        val keysLocked = uiState.isOwnerPasscodeConfigured && !uiState.isOwnerUnlocked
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
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .minimumInteractiveComponentSize()
                                        .clip(RoundedCornerShape(tokens.radii.sm))
                                        .clickable { showOptionalPaidByok = !showOptionalPaidByok }
                                        .padding(vertical = 4.dp)
                                        .testTag("optional_paid_byok_toggle"),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Optional Paid / BYOK",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = tokens.colors.primaryText
                                        )
                                        Text(
                                            text = "Strictly optional: configure your own official OpenAI, Anthropic, or Google AI Studio keys (Keystore-encrypted).",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = tokens.colors.secondaryText
                                        )
                                    }
                                    Icon(
                                        imageVector = if (showOptionalPaidByok) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                        contentDescription = if (showOptionalPaidByok) "Collapse Optional Paid BYOK" else "Expand Optional Paid BYOK",
                                        tint = tokens.colors.secondaryText
                                    )
                                }

                                AnimatedVisibility(visible = showOptionalPaidByok) {
                                    Column(
                                        modifier = Modifier.testTag("optional_paid_byok_content"),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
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
                                                Text(
                                                    text = "Google AI Studio (Official Billing Key)",
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                                Text(
                                                    text = uiState.paidGeminiMaskedPreview?.let { "Key saved: $it" }
                                                        ?: "Not configured (optional)",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = tokens.colors.secondaryText
                                                )
                                                OutlinedTextField(
                                                    value = paidGeminiDraft,
                                                    onValueChange = { paidGeminiDraft = it },
                                                    enabled = !keysLocked,
                                                    label = { Text("Enter Official Google AI Studio Key") },
                                                    visualTransformation = PasswordVisualTransformation(),
                                                    singleLine = true,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .testTag("paid_gemini_key_input")
                                                )
                                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    Button(
                                                        onClick = {
                                                            viewModel.savePaidGeminiKey(paidGeminiDraft)
                                                            paidGeminiDraft = ""
                                                        },
                                                        enabled = !keysLocked && paidGeminiDraft.isNotBlank()
                                                    ) {
                                                        Text("Save Key")
                                                    }
                                                    if (uiState.paidGeminiConfigured) {
                                                        OutlinedButton(
                                                            onClick = { viewModel.clearPaidGeminiKey() },
                                                            enabled = !keysLocked
                                                        ) {
                                                            Text("Clear")
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                }

                // 2. MODELS & FUSION REPORT
                if (showAdvancedDiagnostics && (selectedTab == SettingsTab.ALL || selectedTab == SettingsTab.FUSION_REPORT)) {
                    item(key = "section_models_and_fusion_report") {
                        SettingsSectionCard(title = "2. Models & Fusion Report") {
                            ModelsAndFusionReportContent(
                                uiState = uiState,
                                onTestActiveApis = { viewModel.testActiveApis() }
                            )
                        }
                    }
                }

                // 3 & 4: RANKED INDIVIDUAL MODELS (STRONGEST AVAILABLE FIRST) & MODEL POWER AUDIT
                if (showAdvancedDiagnostics && (selectedTab == SettingsTab.ALL || selectedTab == SettingsTab.AUDIT)) {
                    item(key = "section_top5_ranking") {
                        SettingsSectionCard(title = "3. Ranked Individual Models (Strongest to Lightest)") {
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
                        SettingsSectionCard(title = "4. Model Power Audit") {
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
                        }
                    }
                }

                // 5 & 6: REQUEST INSPECTOR & QUOTA RECOVERY
                if (showAdvancedDiagnostics && (selectedTab == SettingsTab.ALL || selectedTab == SettingsTab.INSPECTOR)) {
                    item(key = "section_request_inspector") {
                        SettingsSectionCard(title = "5. API Request Inspector (Sanitized)") {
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
                        SettingsSectionCard(title = "6. Quota Recovery & Deferred Queue (WorkManager)") {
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

                // 7, 8, 9, 10, 11, 12: AVAILABILITY, REGISTRY, HEALTH, USAGE, PRIVACY, HISTORY
                if (showAdvancedDiagnostics && (selectedTab == SettingsTab.ALL || selectedTab == SettingsTab.REGISTRY)) {
                    item(key = "section_availability") {
                        SettingsSectionCard(title = "7. Free Model Availability") {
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
                        SettingsSectionCard(title = "8. Model Registry Status & Version Check") {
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
                        SettingsSectionCard(title = "9. Engine Health & Spend Guard") {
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
                        SettingsSectionCard(title = "10. Usage & Quota Dashboard") {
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
                        SettingsSectionCard(title = "11. Privacy & Collaboration Controls") {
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
                        SettingsSectionCard(title = "12. Conversation History Storage") {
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

                    item(key = "section_personal_memory_bank") {
                        SettingsSectionCard(
                            title = "Personal Memory Bank",
                            modifier = Modifier.testTag("settings_memory_bank_card")
                        ) {
                            Text(
                                text = "Saved facts (like your name, preferred language, and style) help Playground personalize replies across sessions. API keys and secrets are never stored here.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (savedMemories.isEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "No saved memories yet. Say your name or language preference in Playground (e.g. \"My name is Sandeep\").",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(12.dp)
                                    )
                                }
                            } else {
                                savedMemories.forEach { memory ->
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = memory.memoryKey.replace('_', ' ')
                                                        .replaceFirstChar { it.uppercase() } + " • " + memory.category,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.primary,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                                Text(
                                                    text = memory.value,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            IconButton(
                                                onClick = {
                                                    coroutineScope.launch {
                                                        userMemoryRepository.deleteMemory(memory.id)
                                                    }
                                                },
                                                modifier = Modifier.testTag("delete_memory_${memory.memoryKey}")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Outlined.Delete,
                                                    contentDescription = "Delete memory ${memory.memoryKey}",
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                }
                                OutlinedButton(
                                    onClick = { showClearMemoriesConfirm = true },
                                    modifier = Modifier.testTag("settings_clear_memories_button")
                                ) {
                                    Icon(Icons.Outlined.DeleteSweep, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                    Spacer(Modifier.size(8.dp))
                                    Text("Clear All Memories", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }

                // 13, 14, 15, 16, 17: ACCOUNT SYNC, THEME, LANGUAGE, ADVANCED FRAMEWORK, APP INFO, OWNER SETTINGS
                if (showAdvancedDiagnostics && (selectedTab == SettingsTab.ALL || selectedTab == SettingsTab.SYSTEM)) {
                    item(key = "section_cloud_vault") {
                        SettingsSectionCard(title = "13. Account & Cloud Sync") {
                            val readiness = remember(context) { viewModel.checkFirebaseAuthReadiness(context) }
                            if (authMode == AuthMode.LOCAL_OFFLINE || isPreviewSession) {
                                Text(
                                    text = if (isPreviewSession) "Preview Mode (preview@local.dev)" else "Local Mode (Offline & $0.00 Free)",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = if (readiness.isReady) {
                                        "Your chats, settings, and projects persist locally in Room DB. Link a Google Account anytime for optional Cloud Vault sync without losing local data."
                                    } else {
                                        "Cloud Sign-In is not configured in this build. Local Mode is active and fully persisted on-device. Use Data & Backup (.json) below for reinstall-safe exports."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.testTag(if (isPreviewSession) "preview_session_notice" else "local_mode_session_notice")
                                )
                                Button(
                                    onClick = { viewModel.linkGoogleAccount(context) },
                                    enabled = !uiState.isLinkingGoogle,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("link_google_account_button")
                                ) {
                                    if (uiState.isLinkingGoogle) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.onPrimary
                                        )
                                        Spacer(Modifier.size(8.dp))
                                    }
                                    Text(if (readiness.isReady) "Link Google Account" else "Check / Link Google Account")
                                }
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
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("sync_cloud_vault_button")
                                    ) {
                                        Icon(Icons.Outlined.CloudSync, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.size(6.dp))
                                        Text("Sync Now")
                                    }
                                    OutlinedButton(
                                        onClick = onSignOutRequested,
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("sign_out_button")
                                    ) {
                                        Text("Sign Out", color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    }

                    item(key = "section_data_backup") {
                        SettingsSectionCard(title = "Data & Backup ($0.00 Local JSON)") {
                            Text(
                                text = "Reinstall-safe offline backup. Export or restore all Room DB chats, preferences, and saved HTML/code project snapshots as JSON.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            uiState.backupStatusMessage?.let { msg ->
                                Text(
                                    text = msg,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.testTag("backup_status_message")
                                )
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = {
                                        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                                        exportBackupLauncher.launch("super_mixed_backup_$stamp.json")
                                    },
                                    enabled = !uiState.isBackingUp,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("export_workspace_backup_button")
                                ) {
                                    Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.size(6.dp))
                                    Text("Export Workspace Backup (.json)")
                                }
                                OutlinedButton(
                                    onClick = {
                                        importBackupLauncher.launch(arrayOf("application/json", "text/*"))
                                    },
                                    enabled = !uiState.isBackingUp,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("import_workspace_backup_button")
                                ) {
                                    Text("Import Workspace Backup (.json)")
                                }
                            }
                        }
                    }

                    item(key = "section_theme") {
                        SettingsSectionCard(title = "14. Theme") {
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
                        SettingsSectionCard(title = "15. Language") {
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
                        SettingsSectionCard(title = "16. Advanced Settings — Framework") {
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
                        SettingsSectionCard(title = "17. Application Information") {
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

                    item(key = "section_live_internet_network") {
                        SettingsSectionCard(title = "Live Internet & Network ($0.00)") {
                            com.example.ui.components.NetworkStatusPill(status = uiState.networkStatus)
                            Text(
                                text = "Default Net Mode",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                com.example.repositories.NetMode.entries.forEach { mode ->
                                    val selected = prefs.defaultNetMode == mode
                                    FilterChip(
                                        selected = selected,
                                        onClick = { viewModel.setDefaultNetMode(mode) },
                                        label = { Text(mode.badgeLabel, maxLines = 1) },
                                        modifier = Modifier.testTag("settings_net_mode_${mode.name.lowercase()}")
                                    )
                                }
                            }
                            Text(
                                text = "Max Web Context Budget",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                listOf(
                                    "Low 2.5k" to com.example.repositories.AppPreferences.WEB_BUDGET_LOW,
                                    "Balanced 5.5k" to com.example.repositories.AppPreferences.DEFAULT_WEB_CONTEXT_BUDGET_CHARS,
                                    "Deep 9k" to com.example.repositories.AppPreferences.WEB_BUDGET_DEEP
                                ).forEach { (label, budget) ->
                                    FilterChip(
                                        selected = prefs.webContextBudgetChars == budget,
                                        onClick = { viewModel.setWebContextBudget(budget) },
                                        label = { Text(label, maxLines = 1) },
                                        modifier = Modifier.testTag("settings_web_budget_$budget")
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { viewModel.clearWebCache() },
                                    modifier = Modifier
                                        .weight(1f)
                                        .minimumInteractiveComponentSize()
                                        .testTag("settings_clear_web_cache_button")
                                ) {
                                    Text("Clear Web Cache (${uiState.liveNetCacheCount})", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Button(
                                    onClick = { viewModel.testLiveNetConnection() },
                                    enabled = !uiState.isTestingLiveNet,
                                    modifier = Modifier
                                        .weight(1f)
                                        .minimumInteractiveComponentSize()
                                        .testTag("settings_test_live_net_button")
                                ) {
                                    Text(
                                        text = if (uiState.isTestingLiveNet) "Testing..." else "Test Live Net Connection",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            uiState.liveNetTestResult?.let { testRes ->
                                Text(
                                    text = testRes.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (testRes.success) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }

                    item(key = "section_crash_diagnostics") {
                        SettingsSectionCard(title = "Diagnostics") {
                            com.example.ui.components.DiagnosticsCrashLogSectionContent()
                        }
                    }
                }

                if (showAdvancedDiagnostics && (selectedTab == SettingsTab.ALL || selectedTab == SettingsTab.PROVIDERS || selectedTab == SettingsTab.SYSTEM)) {
                    item(key = "section_direct_apk_pwa") {
                        com.example.ui.components.DirectApkGitHubCard(
                            isTokenSaved = uiState.isGitHubTokenSaved,
                            hasWebArtifact = uiState.hasActiveWorkspaceFiles,
                            buildState = uiState.apkBuildState,
                            onSaveToken = { viewModel.saveGitHubTokenForApk(it) },
                            onClearToken = { viewModel.clearGitHubTokenForApk() },
                            onPushAndBuildApk = { slug -> viewModel.pushAndBuildApk(context, slug) },
                            onInstallApk = { path -> viewModel.installBuiltApk(context, path) },
                            onExportPwaZip = { viewModel.exportPwaZip(context) }
                        )
                    }
                }
            }
        }
    }

    uiState.honestReportMarkdown?.let { report ->
        @OptIn(ExperimentalComposeUiApi::class)
        AlertDialog(
            onDismissRequest = { viewModel.dismissHonestReport() },
            modifier = Modifier.semantics { testTagsAsResourceId = true },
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
        @OptIn(ExperimentalComposeUiApi::class)
        AlertDialog(
            onDismissRequest = { showDeleteHistoryConfirm = false },
            modifier = Modifier.semantics { testTagsAsResourceId = true },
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

    if (showClearMemoriesConfirm) {
        @OptIn(ExperimentalComposeUiApi::class)
        AlertDialog(
            onDismissRequest = { showClearMemoriesConfirm = false },
            modifier = Modifier.semantics { testTagsAsResourceId = true },
            title = { Text("Clear All Memories?") },
            text = { Text("This permanently deletes all saved personal memory facts from local Room storage.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        coroutineScope.launch {
                            userMemoryRepository.clearAllMemories()
                        }
                        showClearMemoriesConfirm = false
                    },
                    modifier = Modifier.testTag("confirm_clear_memories_button")
                ) {
                    Text("Clear All", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearMemoriesConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    pendingFrameworkSwitch?.let { targetFw ->
        @OptIn(ExperimentalComposeUiApi::class)
        AlertDialog(
            onDismissRequest = { pendingFrameworkSwitch = null },
            modifier = Modifier.semantics { testTagsAsResourceId = true },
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

    @OptIn(ExperimentalComposeUiApi::class)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = tokens.colors.surfaceBackground,
        modifier = Modifier.semantics { testTagsAsResourceId = true },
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
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val tokens = SuperMixedDesign.tokens
    Surface(
        color = tokens.colors.surfaceBackground,
        shape = RoundedCornerShape(tokens.radii.lg),
        modifier = modifier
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
    isOptionalFrontier: Boolean = false,
    collapsible: Boolean = false
) {
    val tokens = SuperMixedDesign.tokens
    var expanded by remember(item.provider) { mutableStateOf(!collapsible) }
    val statusBg = when {
        item.isByokActive -> Color(0xFFE6F4EA)
        item.isGatewayVerified -> Color(0xFFE8F0FE)
        item.isConfigured -> Color(0xFFE6F4EA)
        else -> Color(0xFFFEF7E0)
    }
    val statusFg = when {
        item.isByokActive -> Color(0xFF137333)
        item.isGatewayVerified -> Color(0xFF1A73E8)
        item.isConfigured -> Color(0xFF137333)
        else -> Color(0xFFB06000)
    }
    val statusText = item.connectionStatusLabel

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
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (collapsible) {
                            Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { expanded = !expanded }
                                .minimumInteractiveComponentSize()
                        } else {
                            Modifier
                        }
                    ),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.provider.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (item.provider.requiresUserApiKey) {
                            item.maskedKeyPreview?.let { "Key saved: $it" }
                                ?: if (isOptionalFrontier) {
                                    "Optional official portal key"
                                } else {
                                    "Tap to add free API key"
                                }
                        } else {
                            if (item.isConfigured) "Active via Firebase or Gemini key" else "Add Gemini key or configure Firebase"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(color = statusBg, shape = RoundedCornerShape(999.dp)) {
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = statusFg,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    if (collapsible) {
                        Icon(
                            imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            contentDescription = if (expanded) "Collapse" else "Expand",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (
                        item.provider.requiresUserApiKey ||
                        item.provider == HostingProvider.FIREBASE_AI_LOGIC ||
                        item.provider == HostingProvider.GEMINI_PLATFORM_DIRECT
                    ) {
                        val fieldLabel = when {
                            isOptionalFrontier -> "Enter ${item.provider.displayName} Official Key"
                            item.provider == HostingProvider.FIREBASE_AI_LOGIC ||
                                item.provider == HostingProvider.GEMINI_PLATFORM_DIRECT -> "Enter Google Gemini Free API Key"
                            else -> "Enter ${item.provider.displayName} Free API Key"
                        }
                        OutlinedTextField(
                            value = draftKey,
                            onValueChange = onDraftChange,
                            enabled = !keysLocked,
                            label = { Text(fieldLabel) },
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
                            color = if (res.success) Color(0xFF137333) else MaterialTheme.colorScheme.error
                        )
                    }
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

@Composable
private fun SuperMixedActiveFusedModelsCard(
    activeCount: Int,
    groups: List<SuperMixedProviderGroupUi>,
    isRefreshing: Boolean,
    onRefresh: () -> Unit
) {
    val tokens = SuperMixedDesign.tokens
    Surface(
        color = tokens.colors.surfaceBackground,
        shape = RoundedCornerShape(tokens.radii.md),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, tokens.colors.surfaceAccentBorderGradient, RoundedCornerShape(tokens.radii.md))
            .testTag("super_mixed_active_fused_card")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "SUPER MIXED MULTI MODEL — Active Fused Models ($activeCount)",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = tokens.colors.primaryAccent
                    )
                    Text(
                        text = "Strictly $0.00 free active pool executed in parallel",
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.colors.secondaryText
                    )
                }
                OutlinedButton(
                    onClick = onRefresh,
                    enabled = !isRefreshing,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .tactilePressScale(enabled = !isRefreshing)
                        .testTag("refresh_active_free_models_button")
                ) {
                    if (isRefreshing) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = "Refresh free models",
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.size(4.dp))
                        Text(
                            text = "Refresh Free Models",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1
                        )
                    }
                }
            }

            val configuredGroups = groups.filter { it.isConfigured }
            val standbyLabels = groups.filter { !it.isConfigured }.map { it.providerLabel }

            configuredGroups.forEach { group ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("fused_provider_group_${group.provider.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        color = tokens.colors.elevatedBackground,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.border(
                            1.dp,
                            tokens.colors.primaryAccent.copy(alpha = 0.35f),
                            RoundedCornerShape(6.dp)
                        )
                    ) {
                        Text(
                            text = group.providerLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = tokens.colors.primaryAccent,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Text(
                        text = if (group.activeModelNames.isNotEmpty()) {
                            group.activeModelNames.joinToString(" • ")
                        } else {
                            "Cooling down / temporarily limited"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (group.activeModelNames.isNotEmpty()) tokens.colors.primaryText else tokens.colors.secondaryText,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            if (standbyLabels.isNotEmpty()) {
                Text(
                    text = "Standby (configure key below): ${standbyLabels.joinToString(", ")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.colors.secondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GatewayActivationStatusBanner(
    status: GatewayActivationStatus,
    isChecking: Boolean,
    onReverifyNow: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = SuperMixedDesign.tokens
    val effectiveKind = if (isChecking) GatewayActivationStatusKind.CHECKING else status.kind
    val isDark = tokens.colors.isDark
    val isActivated = effectiveKind == GatewayActivationStatusKind.ALL_ACTIVATED ||
        effectiveKind == GatewayActivationStatusKind.PARTIAL_ACTIVATED
    val isSignInWarning = effectiveKind == GatewayActivationStatusKind.DISCONNECTED &&
        status.headline.equals("Sign in required", ignoreCase = true)

    val containerColor = when {
        effectiveKind == GatewayActivationStatusKind.CHECKING || isActivated ->
            if (isDark) GatewayActivationBlueContainerDark else GatewayActivationBlueContainerLight
        isSignInWarning -> tokens.colors.warningContainer
        else -> MaterialTheme.colorScheme.errorContainer
    }
    val borderColor = when {
        effectiveKind == GatewayActivationStatusKind.CHECKING ->
            if (isDark) GatewayActivationBlue else GatewayActivationBlueBorderLight
        isActivated -> GatewayActivationBlue
        isSignInWarning -> tokens.colors.warning.copy(alpha = 0.65f)
        else -> MaterialTheme.colorScheme.error.copy(alpha = 0.65f)
    }
    val headlineColor = when {
        effectiveKind == GatewayActivationStatusKind.CHECKING || isActivated ->
            if (isDark) GatewayActivationBlueTextDark else GatewayActivationBlue
        isSignInWarning -> tokens.colors.warning
        else -> MaterialTheme.colorScheme.error
    }
    val detailColor = when {
        effectiveKind == GatewayActivationStatusKind.CHECKING || isActivated ->
            if (isDark) GatewayActivationBlueSubtextDark else tokens.colors.primaryText
        isSignInWarning -> tokens.colors.primaryText
        else -> MaterialTheme.colorScheme.onErrorContainer
    }

    Surface(
        color = containerColor,
        shape = RoundedCornerShape(tokens.radii.lg),
        modifier = modifier
            .fillMaxWidth()
            .border(1.5.dp, borderColor, RoundedCornerShape(tokens.radii.lg))
            .testTag("gateway_activation_banner")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (effectiveKind == GatewayActivationStatusKind.CHECKING) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = headlineColor
                        )
                    } else {
                        Icon(
                            imageVector = when {
                                isActivated -> Icons.Outlined.CheckCircle
                                else -> Icons.Outlined.Info
                            },
                            contentDescription = status.headline,
                            tint = headlineColor,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Text(
                        text = if (effectiveKind == GatewayActivationStatusKind.CHECKING) {
                            "Verifying Smart Gateway & API keys..."
                        } else {
                            status.headline
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = headlineColor,
                        modifier = Modifier.testTag("gateway_activation_headline")
                    )
                }

                OutlinedButton(
                    onClick = onReverifyNow,
                    enabled = !isChecking,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("gateway_activation_reverify_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = "Re-verify Now",
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.size(4.dp))
                    Text(
                        text = if (isChecking) "Checking..." else "Re-verify Now",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1
                    )
                }
            }

            if (effectiveKind == GatewayActivationStatusKind.CHECKING) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(tokens.radii.pill)),
                    color = headlineColor,
                    trackColor = borderColor.copy(alpha = 0.25f)
                )
                Text(
                    text = "Testing live provider pools & Workers AI...",
                    style = MaterialTheme.typography.bodySmall,
                    color = detailColor,
                    modifier = Modifier.testTag("gateway_activation_detail")
                )
            } else {
                Text(
                    text = status.detailLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = detailColor,
                    modifier = Modifier.testTag("gateway_activation_detail")
                )
            }

            if (isActivated && (status.activeProviderLabels.isNotEmpty() || status.unavailableProviderLabels.isNotEmpty())) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    status.activeProviderLabels.forEach { label ->
                        Surface(
                            color = headlineColor.copy(alpha = if (isDark) 0.20f else 0.12f),
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier
                                .border(
                                    1.dp,
                                    headlineColor.copy(alpha = 0.45f),
                                    RoundedCornerShape(999.dp)
                                )
                                .testTag("gateway_active_provider_chip_${label.lowercase().replace(" ", "_")}")
                        ) {
                            Text(
                                text = "$label: ACTIVE",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = headlineColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    status.unavailableProviderLabels.forEach { label ->
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier
                                .testTag("gateway_unavailable_provider_chip_${label.lowercase().replace(" ", "_")}")
                        ) {
                            Text(
                                text = "$label: OFFLINE",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

