package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.models.AttachmentImportState
import com.example.data.models.AttachmentSource
import com.example.data.models.FusedModelRunStatus
import com.example.data.models.PowerStop
import com.example.data.models.ProjectCreationType
import com.example.data.models.SuperMixStage
import com.example.models.HostingProvider
import com.example.data.models.TaskState
import com.example.data.models.TaskStateMachine
import com.example.data.models.ThinkingMode
import com.example.ui.components.formatClockDuration
import com.example.database.ConversationEntity
import com.example.database.MessageEntity
import com.example.fusion.AdaptiveEffortMapper
import com.example.fusion.Astra63Engine
import com.example.fusion.FrontierEngineCatalog
import com.example.fusion.FrontierEngineId
import com.example.fusion.Neon4Engine
import com.example.fusion.Opus55Engine
import com.example.models.RankedModelItem
import com.example.orchestration.IntelligentRouter
import com.example.ui.components.EnhancerMode
import com.example.ui.components.MagicEnhanceButton
import com.example.ui.components.MarkdownMessageContent
import com.example.ui.components.MessageBubble
import com.example.ui.components.NetModeTogglePill
import com.example.ui.components.NetworkStatusPill
import com.example.ui.components.PreviewPane
import com.example.ui.components.PreviewSubTab
import com.example.ui.components.SourcesCheckedChip
import com.example.ui.components.ThinkingDrawer
import com.example.ui.components.ThinkingPowerSlider
import com.example.ui.components.TopIntelligenceControlBar
import com.example.ui.components.DeepResearchArmedChip
import com.example.ui.components.DeepResearchProcessDrawer
import com.example.ui.components.DeepResearchProgressCard
import com.example.ui.components.LiveVoiceModeDialog
import com.example.ui.components.VoiceInputButton
import com.example.ui.components.accessibleTaskStateLabel
import com.example.ui.components.formatElapsedDuration
import com.example.ui.components.taskStateStatusColor
import com.example.ui.state.ChatUiState
import com.example.ui.state.ChatViewModel
import com.example.ui.state.StarterPromptCardData
import com.example.ui.theme.AnimatedStatusDot
import com.example.ui.theme.SuperMixedDesign
import com.example.ui.theme.SuperMixedMotion
import com.example.ui.theme.rememberReducedMotion
import com.example.ui.theme.tactilePressScale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    onOpenSettings: () -> Unit,
    onOpenOwnerVault: (() -> Unit)? = null,
    onOpenImageStudio: ((prompt: String) -> Unit)? = null,
    onOpenVideoStudio: ((prompt: String, imagePath: String?) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val providerTelemetry by viewModel.providerTelemetry.collectAsStateWithLifecycle()
    val workspaceState by viewModel.workspaceState.collectAsStateWithLifecycle()
    val qaRunState by viewModel.qaRunState.collectAsStateWithLifecycle()
    val savedQaReports by viewModel.savedQaReports.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val tokens = SuperMixedDesign.tokens
    val reducedMotion = rememberReducedMotion()
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var showHistorySheet by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var showGitHubDialog by remember { mutableStateOf(false) }
    var gitHubInput by remember { mutableStateOf("") }
    var gitHubTokenInput by remember { mutableStateOf("") }
    var saveGitHubToken by remember { mutableStateOf(false) }
    var showDriveDialog by remember { mutableStateOf(false) }
    var driveTokenInput by remember { mutableStateOf("") }
    var showCameraDeniedDialog by remember { mutableStateOf(false) }
    var showEngineBlueprintsDialog by remember { mutableStateOf(false) }
    var showLiveVoiceDialog by remember { mutableStateOf(false) }
    // Strictly 2 primary mobile tabs: 0 = Chat, 1 = Preview
    var selectedMobileTab by rememberSaveable { mutableIntStateOf(0) }
    var isWideTwoPaneLayout by remember { mutableStateOf(false) }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.attachLocalFile(context, uri)
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.attachImageFromUri(context, uri)
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicturePreview()
    ) { bitmap ->
        if (bitmap != null) {
            viewModel.attachCapturedBitmap(bitmap)
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            cameraLauncher.launch(null)
        } else {
            showCameraDeniedDialog = true
        }
    }

    val launchCameraWithPermissionCheck = {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            cameraLauncher.launch(null)
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val openPreviewWorkspace = {
        if (isWideTwoPaneLayout) {
            viewModel.refreshPreview()
        } else {
            selectedMobileTab = 1
        }
    }

    // Live countdown ticker shown ONLY if 100% of configured models are simultaneously exhausted
    var countdownSeconds by remember { mutableLongStateOf(0L) }
    LaunchedEffect(uiState.allModelsExhaustedRetryUntilMs) {
        val targetUntil = uiState.allModelsExhaustedRetryUntilMs
        if (targetUntil == null) {
            countdownSeconds = 0L
        } else {
            while (true) {
                val remMs = targetUntil - System.currentTimeMillis()
                if (remMs <= 0L) {
                    countdownSeconds = 0L
                    viewModel.clearExhaustionCountdown()
                    break
                }
                countdownSeconds = ((remMs + 999L) / 1000L).coerceAtLeast(1L)
                delay(1_000L)
            }
        }
    }

    val visibleMessages = remember(messages, uiState.isGenerating, uiState.activeAssistantMessageId) {
        if (!uiState.isGenerating) {
            messages
        } else {
            messages.filterNot {
                (uiState.activeAssistantMessageId != null && it.id == uiState.activeAssistantMessageId) ||
                    it.terminalState == "IN_PROGRESS"
            }
        }
    }

    val listState = rememberLazyListState()
    val hasThinkingDrawerItem = uiState.executionSteps.isNotEmpty() || uiState.isGenerating || uiState.thinkingCompletedDurationMs != null
    LaunchedEffect(
        visibleMessages.size,
        uiState.isGenerating,
        uiState.streamingText.length,
        hasThinkingDrawerItem,
        uiState.executionSteps.size,
        uiState.activityEvents.size
    ) {
        val totalItems = visibleMessages.size + (if (hasThinkingDrawerItem) 1 else 0) + (if (uiState.isGenerating) 1 else 0)
        val targetIndex = totalItems - 1
        if (targetIndex >= 0) {
            listState.animateScrollToItem(targetIndex)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            ChatTopBar(
                hasMessages = messages.isNotEmpty(),
                uiState = uiState,
                topRankedModels = uiState.topRankedModels,
                onSelectModel = viewModel::selectModelOrUnifiedEngine,
                onSelectThinkingMode = viewModel::selectThinkingMode,
                onOpenEngineBlueprints = { showEngineBlueprintsDialog = true },
                onOpenHistory = { showHistorySheet = true },
                onNewChat = { viewModel.startNewConversation() },
                onRequestClear = { showClearConfirm = true },
                onOpenPreview = openPreviewWorkspace,
                onOpenSettings = onOpenSettings,
                onOpenOwnerVault = onOpenOwnerVault ?: onOpenSettings
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .navigationBarsPadding()
        ) {
            AnimatedVisibility(
                visible = uiState.errorBanner != null,
                enter = SuperMixedMotion.panelEnter(tokens.motion, reducedMotion),
                exit = SuperMixedMotion.panelExit(tokens.motion, reducedMotion)
            ) {
                val bannerErr = uiState.errorBanner.orEmpty()
                if (bannerErr.isNotBlank()) {
                    LaunchedEffect(bannerErr) {
                        com.example.diagnostics.ForensicErrorStore.record(
                            screenTag = "AppGenerator",
                            module = "ChatWorkspace",
                            summary = bannerErr
                        )
                    }
                }
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(tokens.radii.sm)
                ) {
                    Column(
                        modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = bannerErr,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = { viewModel.dismissErrorBanner() },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "Dismiss error",
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                        if (bannerErr.isNotBlank()) {
                            com.example.ui.components.CopyErrorLogButton(
                                screenTag = "AppGenerator",
                                module = "ChatWorkspace",
                                summary = bannerErr,
                                testTag = "chat_copy_error_log_button"
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = countdownSeconds > 0L,
                enter = SuperMixedMotion.panelEnter(tokens.motion, reducedMotion),
                exit = SuperMixedMotion.panelExit(tokens.motion, reducedMotion)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .testTag("all_models_exhausted_banner"),
                    shape = RoundedCornerShape(tokens.radii.sm)
                ) {
                    Text(
                        text = "All active free models are cooling down. Auto-recovery ready in ${countdownSeconds}s.",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                val isWideTwoPane = maxWidth >= 720.dp
                LaunchedEffect(isWideTwoPane) {
                    isWideTwoPaneLayout = isWideTwoPane
                }
                if (isWideTwoPane) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        ChatConversationPane(
                            uiState = uiState,
                            messages = visibleMessages,
                            showRoutingBadge = preferences.showRoutingMetadataBadge,
                            isExhaustedLocked = countdownSeconds > 0L,
                            listState = listState,
                            onPromptChanged = viewModel::updatePromptInput,
                            onSelectPowerStop = viewModel::selectPowerStop,
                            onCycleNetMode = viewModel::cycleNetMode,
                            onSend = { viewModel.sendPrompt() },
                            onStop = { viewModel.stopGeneration() },
                            onRegenerate = { viewModel.regenerateLastResponse() },
                            onOpenPreview = openPreviewWorkspace,
                            onAnimateToVideo = viewModel::animateInlineImageToVideo,
                            onOpenImageStudio = onOpenImageStudio,
                            onOpenVideoStudio = onOpenVideoStudio,
                            onUploadFiles = { openDocumentLauncher.launch(arrayOf("*/*")) },
                            onGoogleDrive = {
                                showDriveDialog = true
                                if (uiState.isDriveConnected && uiState.driveFiles.isEmpty()) {
                                    viewModel.connectAndListDriveFiles()
                                }
                            },
                            onOpenGitHubImport = { showGitHubDialog = true },
                            onLaunchCamera = launchCameraWithPermissionCheck,
                            onOpenLiveVoice = { showLiveVoiceDialog = true },
                            onToggleDeepResearch = viewModel::toggleDeepResearch,
                            onDisableDeepResearch = { viewModel.setDeepResearchEnabled(false) },
                            onClearImage = { viewModel.clearAttachedImage() },
                            onRemoveAttachment = { id -> viewModel.removeAttachedFile(id) },
                            onClearImportedAttachments = { viewModel.clearImportedAttachments() },
                            onSelectStarterType = { type ->
                                viewModel.selectProjectStarter(type)
                            },
                            onDismissStarterCard = { viewModel.dismissStarterCard() },
                            onOpenSettings = onOpenSettings,
                            onSaveQuickGeminiKey = { key ->
                                val count = viewModel.saveQuickGeminiApiKey(key)
                                android.widget.Toast.makeText(
                                    context,
                                    "Saved to Google Gemini • $count Model${if (count == 1) "" else "s"} Active",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            },
                            onSaveDetectedProvider = { provider, key ->
                                val count = viewModel.saveSmartProviderKey(provider, key)
                                val label = com.example.security.ApiKeyPrefixDetector.friendlyLabel(provider)
                                android.widget.Toast.makeText(
                                    context,
                                    "Saved to $label • $count Model${if (count == 1) "" else "s"} Active",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            },
                            onRestoreVault = { vaultJson, pin ->
                                viewModel.restoreEncryptedVault(vaultJson, pin)
                            },
                            preferences = preferences,
                            providerTelemetry = providerTelemetry,
                            onSelectSkillPreset = viewModel::selectSkillPreset,
                            onSystemInstructionsChanged = viewModel::setSystemInstructions,
                            onTemperatureChanged = viewModel::setStudioTemperature,
                            onMaxOutputTokensChanged = viewModel::setStudioMaxOutputTokens,
                            onReasoningEnabledChanged = viewModel::setStudioReasoningEnabled,
                            onJsonOutputModeChanged = viewModel::setStudioJsonOutputMode,
                            onGeminiSafetyThresholdChanged = viewModel::setGeminiSafetyThreshold,
                            onDismissFallbackBanner = viewModel::dismissGatewayFallbackBanner,
                            modifier = Modifier
                                .weight(0.46f)
                                .fillMaxHeight()
                        )
                        VerticalDivider(
                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                            modifier = Modifier.width(1.dp)
                        )
                        PreviewPane(
                            workspaceState = workspaceState,
                            onSelectFile = viewModel::selectWorkspaceFile,
                            onRefresh = viewModel::refreshPreview,
                            onReportConsoleError = viewModel::reportPreviewConsoleError,
                            onClearConsoleErrors = viewModel::clearPreviewConsoleErrors,
                            onAutoFixError = viewModel::autoFixPreviewError,
                            onRollbackVersion = viewModel::rollbackWorkspaceVersion,
                            activePowerStop = uiState.powerStop,
                            superMixState = uiState.superMixExecutionState,
                            geminiQaState = qaRunState,
                            savedQaReports = savedQaReports,
                            onRunGeminiTest = { viewModel.runGeminiTest(context) },
                            onSelectQaReport = viewModel::selectQaReport,
                            onDeleteQaReport = viewModel::deleteQaReport,
                            onExportQaReportAndZip = { r -> viewModel.exportQaReportAndZip(context, r) },
                            onDownloadQaReport = { r -> viewModel.downloadQaReport(context, r) },
                            onDownloadQaProjectZip = { r -> viewModel.downloadQaProjectZip(context, r) },
                            onShareQaFiles = { r -> viewModel.shareQaFiles(context, r) },
                            onExportQaGameplayVideo = { r -> viewModel.exportQaGameplayVideo(context, r) },
                            onCopyQaLiveLink = { r -> viewModel.copyQaLiveLink(context, r) },
                            onClearQaFeedback = viewModel::clearQaFeedback,
                            onUpdateFileContent = viewModel::updateWorkspaceFileContent,
                            modifier = Modifier
                                .weight(0.54f)
                                .fillMaxHeight()
                        )
                    }
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            AnimatedContent(
                                targetState = selectedMobileTab,
                                transitionSpec = {
                                    SuperMixedMotion.workspaceSwitch(
                                        toPreview = targetState == 1,
                                        motion = tokens.motion,
                                        reducedMotion = reducedMotion
                                    )
                                },
                                label = "mobile_workspace_switch"
                            ) { activeTab ->
                                when (activeTab) {
                                    0 -> ChatConversationPane(
                                        uiState = uiState,
                                        messages = visibleMessages,
                                        showRoutingBadge = preferences.showRoutingMetadataBadge,
                                        isExhaustedLocked = countdownSeconds > 0L,
                                        listState = listState,
                                        onPromptChanged = viewModel::updatePromptInput,
                                        onSelectPowerStop = viewModel::selectPowerStop,
                                        onCycleNetMode = viewModel::cycleNetMode,
                                        onSend = { viewModel.sendPrompt() },
                                        onStop = { viewModel.stopGeneration() },
                                        onRegenerate = { viewModel.regenerateLastResponse() },
                                        onOpenPreview = openPreviewWorkspace,
                                        onAnimateToVideo = viewModel::animateInlineImageToVideo,
                                        onOpenImageStudio = onOpenImageStudio,
                                        onOpenVideoStudio = onOpenVideoStudio,
                                        onUploadFiles = { openDocumentLauncher.launch(arrayOf("*/*")) },
                                        onGoogleDrive = {
                                            showDriveDialog = true
                                            if (uiState.isDriveConnected && uiState.driveFiles.isEmpty()) {
                                                viewModel.connectAndListDriveFiles()
                                            }
                                        },
                                        onOpenGitHubImport = { showGitHubDialog = true },
                                        onLaunchCamera = launchCameraWithPermissionCheck,
                                        onOpenLiveVoice = { showLiveVoiceDialog = true },
                                        onToggleDeepResearch = viewModel::toggleDeepResearch,
                                        onDisableDeepResearch = { viewModel.setDeepResearchEnabled(false) },
                                        onClearImage = { viewModel.clearAttachedImage() },
                                        onRemoveAttachment = { id -> viewModel.removeAttachedFile(id) },
                                        onClearImportedAttachments = { viewModel.clearImportedAttachments() },
                                        onSelectStarterType = { type ->
                                            viewModel.selectProjectStarter(type)
                                        },
                                        onDismissStarterCard = { viewModel.dismissStarterCard() },
                                        onOpenSettings = onOpenSettings,
                                        onSaveQuickGeminiKey = { key ->
                                            val count = viewModel.saveQuickGeminiApiKey(key)
                                            android.widget.Toast.makeText(
                                                context,
                                                "Saved to Google Gemini • $count Model${if (count == 1) "" else "s"} Active",
                                                android.widget.Toast.LENGTH_LONG
                                            ).show()
                                        },
                                        onSaveDetectedProvider = { provider, key ->
                                            val count = viewModel.saveSmartProviderKey(provider, key)
                                            val label = com.example.security.ApiKeyPrefixDetector.friendlyLabel(provider)
                                            android.widget.Toast.makeText(
                                                context,
                                                "Saved to $label • $count Model${if (count == 1) "" else "s"} Active",
                                                android.widget.Toast.LENGTH_LONG
                                            ).show()
                                        },
                                        onRestoreVault = { vaultJson, pin ->
                                            viewModel.restoreEncryptedVault(vaultJson, pin)
                                        },
                                        preferences = preferences,
                                        providerTelemetry = providerTelemetry,
                                        onSelectSkillPreset = viewModel::selectSkillPreset,
                                        onSystemInstructionsChanged = viewModel::setSystemInstructions,
                                        onTemperatureChanged = viewModel::setStudioTemperature,
                                        onMaxOutputTokensChanged = viewModel::setStudioMaxOutputTokens,
                                        onReasoningEnabledChanged = viewModel::setStudioReasoningEnabled,
                                        onJsonOutputModeChanged = viewModel::setStudioJsonOutputMode,
                                        onGeminiSafetyThresholdChanged = viewModel::setGeminiSafetyThreshold,
                                        onDismissFallbackBanner = viewModel::dismissGatewayFallbackBanner,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    else -> PreviewPane(
                                        workspaceState = workspaceState,
                                        onSelectFile = viewModel::selectWorkspaceFile,
                                        onRefresh = viewModel::refreshPreview,
                                        onReportConsoleError = viewModel::reportPreviewConsoleError,
                                        onClearConsoleErrors = viewModel::clearPreviewConsoleErrors,
                                        onAutoFixError = {
                                            viewModel.autoFixPreviewError()
                                            selectedMobileTab = 0
                                        },
                                        onRollbackVersion = viewModel::rollbackWorkspaceVersion,
                                        onBackToChat = { selectedMobileTab = 0 },
                                        activePowerStop = uiState.powerStop,
                                        superMixState = uiState.superMixExecutionState,
                                        geminiQaState = qaRunState,
                                        savedQaReports = savedQaReports,
                                        onRunGeminiTest = { viewModel.runGeminiTest(context) },
                                        onSelectQaReport = viewModel::selectQaReport,
                                        onDeleteQaReport = viewModel::deleteQaReport,
                                        onExportQaReportAndZip = { r -> viewModel.exportQaReportAndZip(context, r) },
                                        onDownloadQaReport = { r -> viewModel.downloadQaReport(context, r) },
                                        onDownloadQaProjectZip = { r -> viewModel.downloadQaProjectZip(context, r) },
                                        onShareQaFiles = { r -> viewModel.shareQaFiles(context, r) },
                                        onExportQaGameplayVideo = { r -> viewModel.exportQaGameplayVideo(context, r) },
                                        onCopyQaLiveLink = { r -> viewModel.copyQaLiveLink(context, r) },
                                        onClearQaFeedback = viewModel::clearQaFeedback,
                                        onUpdateFileContent = viewModel::updateWorkspaceFileContent,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                            }
                        }

                        HorizontalDivider(color = tokens.colors.divider)
                        // Mobile Bottom NavigationBar: strictly 2 workspaces ONLY [Chat | Preview]
                        NavigationBar(
                            containerColor = tokens.colors.surfaceBackground,
                            tonalElevation = tokens.elevation.subtle,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("mobile_bottom_nav_bar")
                        ) {
                            NavigationBarItem(
                                selected = selectedMobileTab == 0,
                                onClick = { selectedMobileTab = 0 },
                                icon = {
                                    Icon(
                                        imageVector = Icons.Outlined.ChatBubbleOutline,
                                        contentDescription = "Chat"
                                    )
                                },
                                label = { Text("Chat") },
                                modifier = Modifier.testTag("mobile_nav_chat")
                            )
                            NavigationBarItem(
                                selected = selectedMobileTab == 1,
                                onClick = { selectedMobileTab = 1 },
                                icon = {
                                    BadgedBox(
                                        badge = {
                                            if (workspaceState.files.isNotEmpty()) {
                                                Badge {
                                                    Text("${workspaceState.files.size}")
                                                }
                                            }
                                        }
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Visibility,
                                            contentDescription = "Preview"
                                        )
                                    }
                                },
                                label = { Text("Preview") },
                                modifier = Modifier.testTag("mobile_nav_preview")
                            )
                        }
                    }
                }
            }
        }
    }

    if (showGitHubDialog) {
        @OptIn(ExperimentalComposeUiApi::class)
        AlertDialog(
            onDismissRequest = { showGitHubDialog = false },
            modifier = Modifier.semantics { testTagsAsResourceId = true },
            title = { Text("Import from GitHub") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Enter a GitHub URL or owner/repo slug (e.g., kotlin/kotlinx.coroutines). Optional Personal Access Token enables private repos & higher rate limits.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = gitHubInput,
                        onValueChange = { gitHubInput = it },
                        singleLine = true,
                        label = { Text("GitHub Repository") },
                        placeholder = { Text("https://github.com/owner/repo") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("github_repo_input")
                    )
                    OutlinedTextField(
                        value = gitHubTokenInput,
                        onValueChange = { gitHubTokenInput = it },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        label = { Text("Optional GitHub Token (PAT)") },
                        placeholder = { Text("ghp_... (optional)") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("github_token_input")
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Checkbox(
                            checked = saveGitHubToken,
                            onCheckedChange = { saveGitHubToken = it },
                            modifier = Modifier.testTag("github_save_token_checkbox")
                        )
                        Text(
                            text = "Save token locally in Android Keystore",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (uiState.isGitHubTokenSaved) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Saved Keystore token active",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.secondary
                            )
                            TextButton(
                                onClick = { viewModel.clearGitHubToken() },
                                modifier = Modifier.testTag("github_clear_token_button")
                            ) {
                                Text("Clear Token")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.importFromGitHubRepo(
                            rawUrlOrSlug = gitHubInput,
                            tokenOverride = gitHubTokenInput.takeIf { it.isNotBlank() },
                            saveTokenToKeystore = saveGitHubToken
                        )
                        gitHubInput = ""
                        gitHubTokenInput = ""
                        saveGitHubToken = false
                        showGitHubDialog = false
                    },
                    enabled = gitHubInput.isNotBlank(),
                    modifier = Modifier.testTag("github_import_confirm")
                ) {
                    Text("Import")
                }
            },
            dismissButton = {
                TextButton(onClick = { showGitHubDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showDriveDialog) {
        @OptIn(ExperimentalComposeUiApi::class)
        AlertDialog(
            onDismissRequest = { showDriveDialog = false },
            modifier = Modifier.semantics { testTagsAsResourceId = true },
            title = { Text("Google Drive Import") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .verticalScroll(rememberScrollState())
                        .testTag("drive_import_dialog"),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = if (uiState.isDriveConnected) {
                            "Connected to Google Drive v3 API. Pick a file below to attach its text/code context."
                        } else {
                            "Paste a Google Drive OAuth 2.0 Bearer access token (scope: drive.readonly) to list and import real Drive files."
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = driveTokenInput,
                        onValueChange = { driveTokenInput = it },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        label = {
                            Text(if (uiState.isDriveConnected) "Update OAuth Bearer Token (optional)" else "Google Drive OAuth Access Token")
                        },
                        placeholder = { Text("ya29....") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("drive_token_input")
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = {
                                viewModel.connectAndListDriveFiles(driveTokenInput.takeIf { it.isNotBlank() })
                                driveTokenInput = ""
                            },
                            enabled = !uiState.isLoadingDrive && (driveTokenInput.isNotBlank() || uiState.isDriveConnected),
                            modifier = Modifier.testTag("drive_connect_button")
                        ) {
                            Text(if (uiState.isDriveConnected) "Refresh Files" else "Connect & List")
                        }
                        if (uiState.isDriveConnected) {
                            OutlinedButton(
                                onClick = { viewModel.disconnectGoogleDrive() },
                                modifier = Modifier.testTag("drive_disconnect_button")
                            ) {
                                Text("Disconnect")
                            }
                        }
                    }
                    if (uiState.isLoadingDrive) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    uiState.driveStatusMessage?.let { msg ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    uiState.driveFiles.forEach { file ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = file.name,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${file.mimeType} • ${formatAttachmentBytes(file.sizeBytes)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        viewModel.importDriveFile(file)
                                        showDriveDialog = false
                                    },
                                    modifier = Modifier.testTag("drive_import_${file.id}")
                                ) {
                                    Text("Import")
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showDriveDialog = false }) {
                    Text("Close")
                }
            }
        )
    }

    if (showCameraDeniedDialog) {
        @OptIn(ExperimentalComposeUiApi::class)
        AlertDialog(
            onDismissRequest = { showCameraDeniedDialog = false },
            modifier = Modifier.semantics { testTagsAsResourceId = true },
            title = { Text("Camera Permission Needed") },
            text = {
                Text("Camera access was not granted. You can still attach any photo from your device without storage permissions using the Android Photo Picker.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showCameraDeniedDialog = false
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    modifier = Modifier.testTag("camera_fallback_photo_picker")
                ) {
                    Text("Choose Photo")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCameraDeniedDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showLiveVoiceDialog) {
        val latestReply = visibleMessages.lastOrNull { it.role == "assistant" }?.content
        LiveVoiceModeDialog(
            latestAssistantReply = latestReply,
            isGenerating = uiState.isGenerating,
            selectedVoiceId = preferences.voicePresetId,
            onSelectVoiceId = viewModel::setVoicePresetId,
            onSendSpokenPrompt = { spoken ->
                viewModel.updatePromptInput(spoken)
                viewModel.sendPrompt(overridePrompt = spoken)
            },
            onSendMultimodalTurn = { prompt, frameB64 ->
                viewModel.sendLiveVoiceMultimodalTurn(prompt, frameB64)
            },
            geminiSafetyThreshold = preferences.geminiSafetyThreshold,
            selectedEngineId = uiState.selectedModelId,
            onDismiss = { showLiveVoiceDialog = false }
        )
    }

    if (showHistorySheet) {
        ConversationHistorySheet(
            conversations = conversations,
            searchQuery = uiState.searchQuery,
            activeConversationId = uiState.activeConversationId,
            onSearchChange = viewModel::updateSearchQuery,
            onNewConversation = {
                viewModel.startNewConversation()
                showHistorySheet = false
            },
            onSelectConversation = { id ->
                viewModel.selectConversation(id)
                showHistorySheet = false
            },
            onDeleteConversation = { convId ->
                coroutineScope.launch {
                    val deleted = viewModel.deleteConversationWithUndo(convId)
                    if (deleted != null) {
                        val snackbarResult = snackbarHostState.showSnackbar(
                            message = "Deleted \"${deleted.title}\"",
                            actionLabel = "Undo",
                            duration = SnackbarDuration.Long
                        )
                        if (snackbarResult == SnackbarResult.ActionPerformed) {
                            viewModel.undoLastDeletedConversation()
                        }
                    }
                }
            },
            onDismiss = { showHistorySheet = false }
        )
    }

    if (showClearConfirm) {
        @OptIn(ExperimentalComposeUiApi::class)
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            modifier = Modifier.semantics { testTagsAsResourceId = true },
            title = { Text("Clear Conversation?") },
            text = { Text("Remove all messages from the active conversation? Saved history in other threads remains untouched.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.clearActiveConversation()
                        showClearConfirm = false
                    }
                ) {
                    Text("Clear", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showEngineBlueprintsDialog) {
        EngineBlueprintsDialog(
            uiState = uiState,
            onToggleModule = viewModel::toggleEngineModule,
            onToggleAstraPersistent = viewModel::setAstraPersistentMode,
            onToggleMaxEffort = viewModel::setUseMaxEffortCeiling,
            onDismiss = { showEngineBlueprintsDialog = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatConversationPane(
    uiState: ChatUiState,
    messages: List<MessageEntity>,
    showRoutingBadge: Boolean,
    isExhaustedLocked: Boolean,
    listState: LazyListState,
    onPromptChanged: (String) -> Unit,
    onSelectPowerStop: (PowerStop) -> Unit,
    onCycleNetMode: () -> Unit = {},
    onSend: () -> Unit,
    onStop: () -> Unit,
    onRegenerate: () -> Unit,
    onOpenPreview: () -> Unit,
    onAnimateToVideo: ((String, String, String) -> Unit)? = null,
    onOpenImageStudio: ((prompt: String) -> Unit)? = null,
    onOpenVideoStudio: ((prompt: String, imagePath: String?) -> Unit)? = null,
    onUploadFiles: () -> Unit,
    onGoogleDrive: () -> Unit,
    onOpenGitHubImport: () -> Unit,
    onLaunchCamera: () -> Unit,
    onOpenLiveVoice: () -> Unit = {},
    onToggleDeepResearch: () -> Unit = {},
    onDisableDeepResearch: () -> Unit = {},
    onClearImage: () -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onClearImportedAttachments: () -> Unit,
    onSelectStarterType: (ProjectCreationType) -> Unit,
    onDismissStarterCard: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onSaveQuickGeminiKey: (String) -> Unit = {},
    onSaveDetectedProvider: ((HostingProvider, String) -> Unit)? = null,
    onRestoreVault: ((vaultJson: String, pin: String) -> Result<Int>)? = null,
    preferences: com.example.repositories.AppPreferences = com.example.repositories.AppPreferences(),
    providerTelemetry: com.example.providers.ProviderTelemetrySnapshot = com.example.providers.ProviderTelemetrySnapshot(),
    onSelectSkillPreset: (com.example.ui.components.SkillPreset?) -> Unit = {},
    onSystemInstructionsChanged: (String) -> Unit = {},
    onTemperatureChanged: (Double) -> Unit = {},
    onMaxOutputTokensChanged: (Int) -> Unit = {},
    onReasoningEnabledChanged: (Boolean) -> Unit = {},
    onJsonOutputModeChanged: (Boolean) -> Unit = {},
    onGeminiSafetyThresholdChanged: (String) -> Unit = {},
    onDismissFallbackBanner: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (uiState.activeFreeProviderCount == 0) {
            Column(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("no_free_provider_banner"),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                com.example.ui.components.QuickGeminiUnlockBanner(
                    onSaveAndUnlock = onSaveQuickGeminiKey,
                    onSaveDetectedProvider = onSaveDetectedProvider,
                    onRestoreVault = onRestoreVault
                )
                TextButton(
                    onClick = onOpenSettings,
                    modifier = Modifier
                        .align(Alignment.End)
                        .minimumInteractiveComponentSize()
                        .testTag("add_free_api_key_banner_button")
                ) {
                    Text(
                        text = "More providers in Settings",
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .widthIn(max = 760.dp)
                .fillMaxWidth()
        ) {
            if (messages.isEmpty() && !uiState.isGenerating) {
                EmptyChatWelcomeState(
                    activeFreeProviders = uiState.activeFreeProviderCount,
                    onSelectStarterType = onSelectStarterType
                )
            } else {
                val lastAssistantId = messages.lastOrNull { it.role == "assistant" }?.id
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("chat_messages_list")
                ) {
                    itemsIndexed(
                        items = messages,
                        key = { _, item -> item.id }
                    ) { _, message ->
                        val msgSources = if (message.role == "assistant") {
                            uiState.sourcesByMessageId[message.id].orEmpty()
                        } else {
                            emptyList()
                        }
                        if (msgSources.isNotEmpty()) {
                            SourcesCheckedChip(
                                sources = msgSources,
                                latencyMs = uiState.latencyByMessageId[message.id] ?: 0L,
                                modifier = Modifier.padding(bottom = 6.dp)
                            )
                        }
                        MessageBubble(
                            message = message,
                            isLastAssistantMessage = message.id == lastAssistantId && !uiState.isGenerating,
                            showRoutingBadge = showRoutingBadge,
                            onRegenerate = onRegenerate,
                            onOpenPreview = onOpenPreview,
                            onAnimateToVideo = onAnimateToVideo,
                            onOpenImageStudio = onOpenImageStudio,
                            onOpenVideoStudio = onOpenVideoStudio
                        )
                        val deepReport = if (message.role == "assistant") {
                            uiState.deepResearchByMessageId[message.id]
                        } else {
                            null
                        }
                        if (deepReport != null) {
                            DeepResearchProcessDrawer(
                                report = deepReport,
                                modifier = Modifier.padding(top = 6.dp)
                            )
                        }
                    }

                    uiState.deepResearchProgress?.let { progress ->
                        item(key = "deep_research_progress_item") {
                            DeepResearchProgressCard(progress = progress)
                        }
                    }

                    if (uiState.executionSteps.isNotEmpty() || uiState.isGenerating || uiState.thinkingCompletedDurationMs != null || uiState.streamingThinkingText.isNotBlank()) {
                        item(key = "thinking_drawer_item") {
                            ThinkingDrawer(
                                isGenerating = uiState.isGenerating,
                                startedAtMs = uiState.thinkingStartedAtMs,
                                completedDurationMs = uiState.thinkingCompletedDurationMs,
                                lookedThroughFiles = uiState.lookedThroughFiles,
                                editedFiles = uiState.editedFiles,
                                steps = uiState.executionSteps,
                                taskState = uiState.taskState,
                                activityEvents = uiState.activityEvents,
                                conversationKey = uiState.activeConversationId,
                                streamingThinkingText = uiState.streamingThinkingText
                            )
                        }
                    }

                    if (uiState.isGenerating) {
                        item(key = "streaming_bubble") {
                            StreamingAssistantBubble(uiState = uiState)
                        }
                    }
                }
            }
        }

        val tokens = SuperMixedDesign.tokens
        val reducedMotion = rememberReducedMotion()
        var lastStarterCard by remember { mutableStateOf<StarterPromptCardData?>(null) }
        if (uiState.activeStarterCard != null) {
            lastStarterCard = uiState.activeStarterCard
        }

        Column(
            modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .padding(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Removable [X] Starter Prompt Card when either of the 2 project creation chips is clicked
            AnimatedVisibility(
                visible = uiState.activeStarterCard != null,
                enter = SuperMixedMotion.cardEnter(tokens.motion, reducedMotion),
                exit = SuperMixedMotion.cardExit(tokens.motion, reducedMotion)
            ) {
                val card = uiState.activeStarterCard ?: lastStarterCard
                if (card != null) {
                    val cardTag = if (card.type == ProjectCreationType.ANDROID_APP) {
                        "starter_card_android_app"
                    } else {
                        "starter_card_game"
                    }
                    Surface(
                        color = tokens.colors.surfaceBackground,
                        shape = RoundedCornerShape(tokens.radii.md),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, tokens.colors.surfaceAccentBorderGradient, RoundedCornerShape(tokens.radii.md))
                            .testTag(cardTag)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = card.title,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = tokens.colors.primaryAccent
                                    )
                                    Surface(
                                        color = tokens.colors.elevatedBackground,
                                        shape = RoundedCornerShape(tokens.radii.pill)
                                    ) {
                                        Text(
                                            text = card.frameworkTarget.label,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = tokens.colors.secondaryAccent,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = card.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    color = tokens.colors.primaryText
                                )
                            }
                            IconButton(
                                onClick = onDismissStarterCard,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .tactilePressScale()
                                    .testTag("dismiss_starter_card")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "Dismiss starter card",
                                    tint = tokens.colors.secondaryText,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }

            // C.5 Subtle Gateway Fallback Notice Banner
            AnimatedVisibility(visible = !providerTelemetry.fallbackBanner.isNullOrBlank()) {
                Surface(
                    color = tokens.colors.elevatedBackground,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, tokens.colors.warning.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                        .testTag("gateway_fallback_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = providerTelemetry.fallbackBanner.orEmpty(),
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.colors.primaryText,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onDismissFallbackBanner) {
                            Text("OK", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            // AI Studio Controls & Net inside a ModalBottomSheet so the composer never gets squeezed or pushed off-screen
            var showStudioControls by rememberSaveable { mutableStateOf(false) }

            if (showStudioControls) {
                @OptIn(ExperimentalComposeUiApi::class)
                ModalBottomSheet(
                    onDismissRequest = { showStudioControls = false },
                    containerColor = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.semantics { testTagsAsResourceId = true }
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 28.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "Advanced Controls & Net",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        com.example.ui.components.StudioControlPanel(
                            systemInstructions = preferences.systemInstructions,
                            temperature = preferences.studioTemperature,
                            maxOutputTokens = preferences.studioMaxOutputTokens,
                            reasoningEnabled = preferences.studioReasoningEnabled,
                            jsonOutputMode = preferences.studioJsonOutputMode,
                            onSystemInstructionsChanged = onSystemInstructionsChanged,
                            onTemperatureChanged = onTemperatureChanged,
                            onMaxOutputTokensChanged = onMaxOutputTokensChanged,
                            onReasoningEnabledChanged = onReasoningEnabledChanged,
                            onJsonOutputModeChanged = onJsonOutputModeChanged,
                            externalExpanded = true,
                            geminiSafetyThreshold = preferences.geminiSafetyThreshold,
                            onGeminiSafetyThresholdChanged = onGeminiSafetyThresholdChanged
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .testTag("skill_presets_bar"),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            NetModeTogglePill(
                                mode = uiState.netMode,
                                isFetching = uiState.isLiveNetFetching,
                                onClick = onCycleNetMode
                            )
                            com.example.ui.components.SkillPreset.entries.forEach { preset ->
                                val isSelected = uiState.activeSkillPreset == preset
                                FilterChip(
                                    selected = isSelected,
                                    onClick = { onSelectSkillPreset(preset) },
                                    label = { Text(preset.label, style = MaterialTheme.typography.labelSmall) },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("skill_preset_${preset.name.lowercase()}")
                                )
                            }
                        }
                    }
                }
            }

            PromptComposer(
                uiState = uiState,
                isExhaustedLocked = isExhaustedLocked,
                showStudioControls = showStudioControls,
                onToggleStudioControls = { showStudioControls = !showStudioControls },
                onSelectPowerStop = onSelectPowerStop,
                onPromptChanged = onPromptChanged,
                onCycleNetMode = onCycleNetMode,
                onSend = onSend,
                onStop = onStop,
                onUploadFiles = onUploadFiles,
                onGoogleDrive = onGoogleDrive,
                onOpenGitHubImport = onOpenGitHubImport,
                onLaunchCamera = onLaunchCamera,
                onOpenLiveVoice = onOpenLiveVoice,
                onToggleDeepResearch = onToggleDeepResearch,
                onDisableDeepResearch = onDisableDeepResearch,
                onClearImage = onClearImage,
                onRemoveAttachment = onRemoveAttachment,
                onClearImportedAttachments = onClearImportedAttachments
            )
        }
    }
}

@Composable
private fun ChatTopBar(
    hasMessages: Boolean,
    uiState: ChatUiState,
    topRankedModels: List<RankedModelItem>,
    onSelectModel: (String) -> Unit,
    onSelectThinkingMode: (ThinkingMode) -> Unit,
    onOpenEngineBlueprints: () -> Unit,
    onOpenHistory: () -> Unit,
    onNewChat: () -> Unit,
    onRequestClear: () -> Unit,
    onOpenPreview: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenOwnerVault: (() -> Unit)? = null
) {
    val tokens = SuperMixedDesign.tokens
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(tokens.colors.subtleHeaderGradient)
            .statusBarsPadding()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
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
                IconButton(
                    onClick = onOpenHistory,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .tactilePressScale()
                        .testTag("history_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.History,
                        contentDescription = "Conversation history",
                        tint = tokens.colors.primaryText
                    )
                }
                Image(
                    painter = painterResource(id = R.drawable.img_super_mixed_logo),
                    contentDescription = "Super Mixed Multi Model Logo",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .border(1.dp, tokens.colors.surfaceAccentBorderGradient, CircleShape)
                )
                Text(
                    text = "SUPER MIXED MULTI MODEL",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = tokens.colors.primaryText
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (hasMessages) {
                    IconButton(
                        onClick = onRequestClear,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .tactilePressScale()
                            .testTag("clear_chat_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "Clear conversation",
                            tint = tokens.colors.secondaryText
                        )
                    }
                }
                IconButton(
                    onClick = onNewChat,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .tactilePressScale()
                        .testTag("new_chat_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AddComment,
                        contentDescription = "New conversation",
                        tint = tokens.colors.secondaryText
                    )
                }
                IconButton(
                    onClick = onOpenPreview,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .tactilePressScale()
                        .testTag("eye_preview_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Visibility,
                        contentDescription = "Open Preview workspace",
                        tint = tokens.colors.primaryAccent
                    )
                }
                IconButton(
                    onClick = onOpenSettings,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .tactilePressScale()
                        .testTag("settings_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Settings,
                        contentDescription = "Open settings",
                        tint = tokens.colors.primaryAccent
                    )
                }
            }
        }

        if (!uiState.networkStatus.isOnline || !uiState.liveNetStatusNote.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                if (!uiState.networkStatus.isOnline) {
                    NetworkStatusPill(status = uiState.networkStatus)
                }
                val note = uiState.liveNetStatusNote
                if (!note.isNullOrBlank()) {
                    Text(
                        text = note,
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.colors.secondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = androidx.compose.ui.text.style.TextAlign.End,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .padding(start = 8.dp)
                    )
                }
            }
        }

        val headerFusedNames = remember(uiState.superMixExecutionState.fusedModelNames, topRankedModels) {
            uiState.superMixExecutionState.fusedModelNames.ifEmpty {
                topRankedModels.filter { it.isSelectable }.map { it.model.modelName }
            }
        }
        TopIntelligenceControlBar(
            selectedModelId = uiState.selectedModelId,
            thinkingMode = uiState.thinkingMode,
            topRankedModels = topRankedModels,
            isUnifiedEngineAvailable = uiState.isUnifiedEngineAvailable,
            activeFreeProviderCount = uiState.activeFreeProviderCount,
            onSelectModel = onSelectModel,
            onSelectThinkingMode = onSelectThinkingMode,
            isGenerating = uiState.isGenerating,
            thinkingStartedAtMs = uiState.thinkingStartedAtMs,
            thinkingCompletedDurationMs = uiState.thinkingCompletedDurationMs,
            taskState = uiState.taskState,
            engineRuntimeStatus = uiState.engineRuntimeStatus,
            carbonFusionStatus = uiState.carbonFusionStatus,
            carbonFusionStatusDetail = uiState.carbonFusionStatusDetail,
            frontierAccessMatrices = uiState.frontierAccessMatrices,
            activeFusedModelNames = headerFusedNames,
            onOpenEngineBlueprints = onOpenEngineBlueprints,
            onOpenSettings = onOpenSettings,
            ownerModels = uiState.ownerModels,
            onOpenOwnerVault = onOpenOwnerVault ?: onOpenSettings
        )
        HorizontalDivider(color = tokens.colors.divider)
    }
}

@Composable
private fun EngineBlueprintsDialog(
    uiState: ChatUiState,
    onToggleModule: (String) -> Unit,
    onToggleAstraPersistent: (Boolean) -> Unit,
    onToggleMaxEffort: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val tokens = SuperMixedDesign.tokens
    val normalizedId = FrontierEngineCatalog.normalizeEngineId(uiState.selectedModelId)
    val customOwnerModel = uiState.ownerModels.find { !it.isBuiltIn && it.id == normalizedId }
    val descriptor = FrontierEngineCatalog.findEngine(normalizedId)
        ?: customOwnerModel?.let { custom ->
            com.example.fusion.FrontierEngineDescriptor(
                id = custom.id,
                rank = custom.rank,
                displayName = custom.displayName,
                canonicalModelId = custom.canonicalModelId,
                developer = custom.developer,
                scoreBadge = custom.scoreBadge,
                subLabel = custom.subLabel,
                modules = listOf(
                    com.example.fusion.EngineCognitiveModule(
                        id = "${custom.id}_directive",
                        displayName = "Custom Owner Directive (${custom.defaultThinkingMode})",
                        description = custom.systemDirective,
                        enabledByDefault = true
                    )
                )
            )
        }
        ?: FrontierEngineCatalog.topFrontierEngines.first()
    val tierLabel = FrontierEngineCatalog.liveTierLabelForEngine(descriptor.id, uiState.engineRuntimeStatus)
    val effortSummary = when (descriptor.id) {
        FrontierEngineId.ASTRA_6_3 -> "Effort: ${Astra63Engine.mapEffort(uiState.powerStop, uiState.engineOverrides.useMaxEffortCeiling)}"
        FrontierEngineId.NEON_4 -> "thinking_level: ${Neon4Engine.mapThinkingLevel(uiState.powerStop)}"
        FrontierEngineId.OPUS_5_5 -> "Effort: ${Opus55Engine.mapEffort(uiState.powerStop, uiState.engineOverrides.useMaxEffortCeiling)}"
        FrontierEngineId.CARBON_4 -> "RMoA: ${com.example.fusion.Carbon4Blueprints.stageSummaryForPowerStop(uiState.powerStop)}"
        FrontierEngineId.FABLE_5_2 -> "Owner Pipeline: ${com.example.fusion.Fable52Blueprints.stageSummaryForPowerStop(uiState.powerStop)}"
        FrontierEngineId.SUPER_MIXED -> "Super Fusion: Carbon + Neon + Astra + Opus + Fable"
        else -> if (customOwnerModel != null) {
            "Custom Owner Route: ${customOwnerModel.preferredProviderOrder.joinToString(" -> ")}"
        } else {
            "Effort: ${AdaptiveEffortMapper.mapPowerStop(uiState.powerStop, uiState.thinkingMode)}"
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
                    text = if (customOwnerModel != null) {
                        "${descriptor.displayName} Blueprints"
                    } else {
                        "#${descriptor.rank} ${descriptor.displayName} Blueprints"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = tokens.colors.primaryText
                )
                Text(
                    text = "${descriptor.canonicalModelId} • ${descriptor.developer} • $tierLabel",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.colors.primaryAccent
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
                    .testTag("engine_blueprints_dialog"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    color = tokens.colors.elevatedBackground,
                    shape = RoundedCornerShape(tokens.radii.sm),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, tokens.colors.divider, RoundedCornerShape(tokens.radii.sm))
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = descriptor.scoreBadge,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = tokens.colors.primaryText
                        )
                        Text(
                            text = "$effortSummary • PowerStop: ${uiState.powerStop.displayName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.colors.secondaryAccent
                        )
                    }
                }

                if (descriptor.id == FrontierEngineId.ASTRA_6_3) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Astra Persistent Mode",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Uses background + 24h deadline + clock tool (omits reasoning.effort automatically).",
                                style = MaterialTheme.typography.labelSmall,
                                color = tokens.colors.secondaryText
                            )
                        }
                        androidx.compose.material3.Switch(
                            checked = uiState.engineOverrides.astraPersistentMode,
                            onCheckedChange = onToggleAstraPersistent,
                            modifier = Modifier.testTag("astra_persistent_mode_switch")
                        )
                    }
                }

                if (descriptor.id in setOf(FrontierEngineId.ASTRA_6_3, FrontierEngineId.OPUS_5_5)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Enable Max Effort Ceiling",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Allow effort='max' instead of clamping Maximum Power at 'xhigh'.",
                                style = MaterialTheme.typography.labelSmall,
                                color = tokens.colors.secondaryText
                            )
                        }
                        androidx.compose.material3.Switch(
                            checked = uiState.engineOverrides.useMaxEffortCeiling,
                            onCheckedChange = onToggleMaxEffort,
                            modifier = Modifier.testTag("max_effort_ceiling_switch")
                        )
                    }
                }

                Text(
                    text = "Cognitive Modules (${descriptor.modules.size})",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = tokens.colors.primaryAccent
                )
                descriptor.modules.forEach { module ->
                    val enabled = module.id !in uiState.engineOverrides.disabledModuleIds
                    Surface(
                        color = tokens.colors.elevatedBackground,
                        shape = RoundedCornerShape(tokens.radii.sm),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, tokens.colors.divider, RoundedCornerShape(tokens.radii.sm))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = module.displayName,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = tokens.colors.primaryText
                                )
                                Text(
                                    text = module.description,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.colors.secondaryText
                                )
                            }
                            androidx.compose.material3.Switch(
                                checked = enabled,
                                onCheckedChange = { onToggleModule(module.id) },
                                modifier = Modifier.testTag("blueprint_module_switch_${module.id}")
                            )
                        }
                    }
                }

                Text(
                    text = "Last Turn Backing Models",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = tokens.colors.primaryAccent
                )
                if (uiState.lastTurnBackingModels.isEmpty()) {
                    Text(
                        text = "No turn executed yet — run a prompt to inspect exact executed backing models.",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.colors.secondaryText
                    )
                } else {
                    uiState.lastTurnBackingModels.forEach { traceLabel ->
                        Text(
                            text = "• $traceLabel",
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.colors.primaryText
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("engine_blueprints_close_button")
            ) {
                Text("Done", color = tokens.colors.primaryAccent)
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmptyChatWelcomeState(
    activeFreeProviders: Int,
    onSelectStarterType: (ProjectCreationType) -> Unit
) {
    val tokens = SuperMixedDesign.tokens
    // STRICTLY 2 floating Quick-Start Pill Chips ONLY: Build an Android app | Create a game
    val starters = remember {
        listOf(
            ProjectCreationType.ANDROID_APP to "Build an Android app",
            ProjectCreationType.GAME to "Create a game"
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Image(
            painter = painterResource(id = R.drawable.img_super_mixed_logo),
            contentDescription = "Super Mixed Multi Model emblem",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .border(1.5.dp, tokens.colors.surfaceAccentBorderGradient, CircleShape)
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "Build your ideas",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.SemiBold,
            color = tokens.colors.primaryText,
            modifier = Modifier.testTag("empty_state_heading")
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = if (activeFreeProviders > 0) {
                "Apps, games, and interactive prototypes — ready to run."
            } else {
                "Add a free API key in Settings to start building."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = tokens.colors.secondaryText
        )
        Spacer(modifier = Modifier.height(22.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            starters.forEach { (type, label) ->
                val chipTag = if (type == ProjectCreationType.ANDROID_APP) {
                    "starter_chip_android"
                } else {
                    "starter_chip_game"
                }
                Surface(
                    color = tokens.colors.surfaceBackground,
                    shape = RoundedCornerShape(999.dp),
                    shadowElevation = 2.dp,
                    onClick = { onSelectStarterType(type) },
                    modifier = Modifier
                        .border(1.dp, tokens.colors.border, RoundedCornerShape(999.dp))
                        .minimumInteractiveComponentSize()
                        .tactilePressScale()
                        .testTag(chipTag)
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                        color = tokens.colors.primaryText,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun StreamingAssistantBubble(uiState: ChatUiState) {
    val tokens = SuperMixedDesign.tokens
    val reducedMotion = rememberReducedMotion()
    val isCompoundSelected = FrontierEngineCatalog.isCompoundEngineId(uiState.selectedModelId)
    val mixState = uiState.superMixExecutionState
    val participants = remember(mixState.participants, uiState.activeFusedModels) {
        mixState.participants.ifEmpty { uiState.activeFusedModels }
    }
    var fusedModelsExpanded by rememberSaveable { mutableStateOf(false) }

    val resolvedModelName = remember(uiState.streamingModelLabel, uiState.selectedModelId, uiState.topRankedModels, uiState.ownerModels, isCompoundSelected) {
        val customOwner = uiState.ownerModels.find { !it.isBuiltIn && it.id == uiState.selectedModelId }
        if (customOwner != null) {
            customOwner.displayName
        } else if (isCompoundSelected) {
            FrontierEngineCatalog.displayLabelFor(uiState.selectedModelId)
        } else {
            val candidate = uiState.streamingModelLabel?.takeIf { it.isNotBlank() }
            val frontierDescriptors = com.example.fusion.CarbonFusionResearchRegistry.buildCommercialFrontierDescriptors()
            when {
                candidate != null -> uiState.topRankedModels.find { it.model.internalId == candidate }?.model?.modelName
                    ?: frontierDescriptors.find { it.internalId == candidate || it.officialModelId == candidate }?.modelName
                    ?: candidate
                else -> uiState.topRankedModels.find { it.model.internalId == uiState.selectedModelId }?.model?.modelName
                    ?: frontierDescriptors.find { it.internalId == uiState.selectedModelId }?.modelName
                    ?: uiState.selectedModelId
            }
        }
    }

    val startedAtMs = uiState.thinkingStartedAtMs
    val timerRunning = uiState.isGenerating && startedAtMs != null && TaskStateMachine.isActiveTimerRunning(uiState.taskState)
    var liveNowMs by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(timerRunning, startedAtMs) {
        if (timerRunning) {
            while (true) {
                liveNowMs = SystemClock.elapsedRealtime()
                delay(1_000L)
            }
        }
    }

    val rawElapsedMs = if (startedAtMs == null) {
        0L
    } else if (TaskStateMachine.isActiveTimerRunning(uiState.taskState)) {
        (liveNowMs - startedAtMs).coerceAtLeast(0L)
    } else {
        (uiState.thinkingCompletedDurationMs ?: (liveNowMs - startedAtMs)).coerceAtLeast(0L)
    }
    val elapsedMs = maxOf(rawElapsedMs, mixState.elapsedMillis)
    val clockLabel = formatClockDuration(elapsedMs)

    val elapsedLabel = when (uiState.taskState) {
        TaskState.QUEUED -> "Queued • $clockLabel"
        TaskState.WAITING_FOR_QUOTA_RESET -> "Rate Limited • $clockLabel"
        TaskState.WAITING_FOR_USER -> "Waiting • $clockLabel"
        else -> clockLabel
    }

    val dotColor = taskStateStatusColor(uiState.taskState)
    val stateLabel = accessibleTaskStateLabel(uiState.taskState)
    val isActivelyPulsing = uiState.taskState != TaskState.QUEUED && TaskStateMachine.isActiveTimerRunning(uiState.taskState)
    val respondedFusedCount = participants.count { it.status == FusedModelRunStatus.DONE }
    val activeFusedCount = participants.count {
        it.status == FusedModelRunStatus.ACTIVE ||
            it.status == FusedModelRunStatus.SYNTHESIZING
    }
    val skippedFusedCount = participants.count { it.status == FusedModelRunStatus.SKIPPED }
    val fusedChipLabel = "Healthy/Responded: $respondedFusedCount | Active: $activeFusedCount | Skipped: $skippedFusedCount"

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(tokens.radii.lg))
            .background(tokens.colors.surfaceBackground)
            .border(1.dp, tokens.colors.surfaceAccentBorderGradient, RoundedCornerShape(tokens.radii.lg))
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
                Image(
                    painter = painterResource(id = R.drawable.img_super_mixed_logo),
                    contentDescription = "Active model emblem",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                )
                AnimatedStatusDot(
                    color = dotColor,
                    isPulsing = isActivelyPulsing,
                    accessibilityLabel = "Active status: $stateLabel",
                    modifier = Modifier.testTag("streaming_status_dot")
                )
                Text(
                    text = resolvedModelName,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = tokens.colors.primaryAccent,
                    modifier = Modifier.testTag("streaming_model_header")
                )
            }
            Surface(
                color = tokens.colors.elevatedBackground,
                shape = RoundedCornerShape(tokens.radii.pill),
                modifier = Modifier
                    .border(1.dp, dotColor.copy(alpha = 0.4f), RoundedCornerShape(tokens.radii.pill))
                    .semantics { contentDescription = "Active execution time: $elapsedLabel" }
                    .testTag("streaming_elapsed_timer")
            ) {
                Text(
                    text = elapsedLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.colors.primaryText,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }

        if (mixState.topologyLabel.isNotBlank()) {
            val poolSuffix = mixState.activePoolSummary.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(tokens.radii.pill),
                modifier = Modifier.testTag("streaming_topology_pill")
            ) {
                Text(
                    text = "${mixState.topologyLabel}$poolSuffix",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                )
            }
        }

        if ((isCompoundSelected || participants.isNotEmpty()) && participants.isNotEmpty()) {
            Surface(
                color = tokens.colors.elevatedBackground,
                shape = RoundedCornerShape(tokens.radii.pill),
                modifier = Modifier
                    .border(1.dp, tokens.colors.border, RoundedCornerShape(tokens.radii.pill))
                    .clip(RoundedCornerShape(tokens.radii.pill))
                    .minimumInteractiveComponentSize()
                    .clickable { fusedModelsExpanded = !fusedModelsExpanded }
                    .testTag("fused_models_chip")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = fusedChipLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.primaryText
                    )
                    Icon(
                        imageVector = if (fusedModelsExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = if (fusedModelsExpanded) "Hide fused models" else "Show fused models",
                        tint = tokens.colors.secondaryText,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }

            AnimatedVisibility(
                visible = fusedModelsExpanded,
                enter = SuperMixedMotion.panelEnter(tokens.motion, reducedMotion),
                exit = SuperMixedMotion.panelExit(tokens.motion, reducedMotion)
            ) {
                Surface(
                    color = tokens.colors.secondaryBackground,
                    shape = RoundedCornerShape(tokens.radii.md),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, tokens.colors.divider, RoundedCornerShape(tokens.radii.md))
                        .testTag("fused_models_panel")
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        participants.forEach { participant ->
                            val statusColor = when (participant.status) {
                                FusedModelRunStatus.ACTIVE -> tokens.colors.primaryAccent
                                FusedModelRunStatus.SYNTHESIZING -> tokens.colors.warning
                                FusedModelRunStatus.DONE -> tokens.colors.success
                                FusedModelRunStatus.SKIPPED -> tokens.colors.secondaryText
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Surface(
                                        color = tokens.colors.elevatedBackground,
                                        shape = RoundedCornerShape(6.dp),
                                        modifier = Modifier.border(
                                            1.dp,
                                            tokens.colors.border,
                                            RoundedCornerShape(6.dp)
                                        )
                                    ) {
                                        Text(
                                            text = participant.providerShortBadge,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = tokens.colors.primaryAccent,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                    Text(
                                        text = participant.modelName,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = tokens.colors.primaryText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Surface(
                                    color = statusColor.copy(alpha = 0.14f),
                                    shape = RoundedCornerShape(tokens.radii.pill)
                                ) {
                                    val statusText = if (participant.status == FusedModelRunStatus.SKIPPED && !participant.detail.isNullOrBlank()) {
                                        "Skipped (${participant.detail})"
                                    } else {
                                        participant.status.label
                                    }
                                    Text(
                                        text = statusText,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = statusColor,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        val stageText = buildString {
            append(mixState.currentStage.label)
            val detail = mixState.remainingStepsSummary.takeIf { it.isNotBlank() } ?: uiState.statusBanner
            if (!detail.isNullOrBlank()) {
                append(" • ")
                append(detail)
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                strokeWidth = 2.dp,
                color = tokens.colors.primaryAccent
            )
            Text(
                text = stageText,
                style = MaterialTheme.typography.labelMedium,
                color = tokens.colors.secondaryText,
                modifier = Modifier.weight(1f)
            )
            if (mixState.progressPercent > 0) {
                Text(
                    text = "${mixState.progressPercent}%",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = tokens.colors.primaryAccent,
                    modifier = Modifier.testTag("streaming_progress_percent")
                )
            }
        }
        if (mixState.progressPercent > 0) {
            LinearProgressIndicator(
                progress = { (mixState.progressPercent / 100f).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(tokens.radii.pill)),
                color = tokens.colors.primaryAccent,
                trackColor = tokens.colors.elevatedBackground
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(tokens.radii.pill)),
                color = tokens.colors.primaryAccent,
                trackColor = tokens.colors.elevatedBackground
            )
        }
        if (uiState.streamingText.isNotBlank()) {
            MarkdownMessageContent(markdown = uiState.streamingText)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PromptComposer(
    uiState: ChatUiState,
    isExhaustedLocked: Boolean,
    showStudioControls: Boolean = false,
    onToggleStudioControls: () -> Unit = {},
    onSelectPowerStop: (PowerStop) -> Unit = {},
    onPromptChanged: (String) -> Unit,
    onCycleNetMode: () -> Unit = {},
    onSend: () -> Unit,
    onStop: () -> Unit,
    onUploadFiles: () -> Unit,
    onGoogleDrive: () -> Unit,
    onOpenGitHubImport: () -> Unit,
    onLaunchCamera: () -> Unit,
    onOpenLiveVoice: () -> Unit = {},
    onToggleDeepResearch: () -> Unit = {},
    onDisableDeepResearch: () -> Unit = {},
    onClearImage: () -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onClearImportedAttachments: () -> Unit
) {
    var showPlusMenu by remember { mutableStateOf(false) }
    var showModeMenu by remember { mutableStateOf(false) }

    val compactModeLabel = when (uiState.powerStop) {
        PowerStop.DEFAULT -> "Default"
        PowerStop.MAXIMUM_POWER -> "Plan"
        PowerStop.ULTIMATE_MAX_POWER -> "Max"
    }

    Column(
        modifier = Modifier.fillMaxWidth().imePadding(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (uiState.isDeepResearchEnabled) {
            DeepResearchArmedChip(onRemove = onDisableDeepResearch)
        }
        if (uiState.isLiveNetFetching && !uiState.liveNetStatusNote.isNullOrBlank()) {
            Text(
                text = uiState.liveNetStatusNote.orEmpty(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 8.dp)
            )
        }
        val attachedBitmap = uiState.attachedBitmap
        if (attachedBitmap != null) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.border(
                    1.dp,
                    MaterialTheme.colorScheme.outline,
                    RoundedCornerShape(12.dp)
                )
            ) {
                Row(
                    modifier = Modifier.padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Image(
                        bitmap = attachedBitmap.asImageBitmap(),
                        contentDescription = "Attached image preview",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(8.dp))
                    )
                    Text(
                        text = "Image attached for vision analysis",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    IconButton(
                        onClick = onClearImage,
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Remove image",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        val fileChips = uiState.attachedFiles.filter { it.source != AttachmentSource.CAMERA }
        if (uiState.isImportingGitHub || fileChips.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (uiState.isImportingGitHub) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            Text("Importing repository context...", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                if (fileChips.isNotEmpty()) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        fileChips.forEach { item ->
                            val bg = if (item.state == AttachmentImportState.ERROR) {
                                MaterialTheme.colorScheme.errorContainer
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            }
                            Surface(
                                color = bg,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.testTag("attached_file_chip_${item.id}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(start = 10.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = when (item.source) {
                                            AttachmentSource.GITHUB_REPO -> Icons.Outlined.Code
                                            AttachmentSource.GOOGLE_DRIVE -> Icons.Outlined.CloudDownload
                                            else -> Icons.Outlined.Description
                                        },
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Column {
                                        Text(
                                            text = item.displayName,
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${item.source.label} • ${formatAttachmentBytes(item.sizeBytes)} • ${item.state.label}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(
                                        onClick = { onRemoveAttachment(item.id) },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("remove_attachment_${item.id}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Close,
                                            contentDescription = "Remove ${item.displayName}",
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val tokens = SuperMixedDesign.tokens
        Surface(
            color = tokens.colors.surfaceBackground,
            shape = RoundedCornerShape(22.dp),
            tonalElevation = tokens.elevation.subtle,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, tokens.colors.border, RoundedCornerShape(22.dp))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                // Row 1: Full-width spacious text input (never crushed on mobile)
                OutlinedTextField(
                    value = uiState.promptInput,
                    onValueChange = onPromptChanged,
                    placeholder = {
                        Text(
                            text = "What do you want to build today?",
                            style = MaterialTheme.typography.bodyLarge,
                            color = tokens.colors.secondaryText
                        )
                    },
                    minLines = 1,
                    maxLines = 5,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = { if (!uiState.isGenerating && !isExhaustedLocked) onSend() }
                    ),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = androidx.compose.ui.graphics.Color.Transparent,
                        unfocusedBorderColor = androidx.compose.ui.graphics.Color.Transparent,
                        focusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
                        unfocusedContainerColor = androidx.compose.ui.graphics.Color.Transparent
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("prompt_input")
                )

                // Row 2: Clean action toolbar (left: + & Mode pill | right: Enhance, Mic, Send/Stop)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box {
                            IconButton(
                                onClick = { showPlusMenu = true },
                                enabled = !uiState.isGenerating,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .tactilePressScale(enabled = !uiState.isGenerating)
                                    .testTag("plus_attach_menu_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Add,
                                    contentDescription = "Open attachment actions menu",
                                    tint = tokens.colors.primaryAccent
                                )
                            }

                            @OptIn(ExperimentalComposeUiApi::class)
                            DropdownMenu(
                                expanded = showPlusMenu,
                                onDismissRequest = { showPlusMenu = false },
                                modifier = Modifier
                                    .semantics { testTagsAsResourceId = true }
                                    .background(tokens.colors.elevatedBackground)
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Upload files") },
                                    leadingIcon = { Icon(Icons.Outlined.UploadFile, contentDescription = null) },
                                    onClick = {
                                        showPlusMenu = false
                                        onUploadFiles()
                                    },
                                    modifier = Modifier.testTag("plus_option_upload_files")
                                )
                                DropdownMenuItem(
                                    text = { Text("Google Drive") },
                                    leadingIcon = { Icon(Icons.Outlined.CloudDownload, contentDescription = null) },
                                    onClick = {
                                        showPlusMenu = false
                                        onGoogleDrive()
                                    },
                                    modifier = Modifier.testTag("plus_option_google_drive")
                                )
                                DropdownMenuItem(
                                    text = { Text("Import from GitHub") },
                                    leadingIcon = { Icon(Icons.Outlined.Code, contentDescription = null) },
                                    onClick = {
                                        showPlusMenu = false
                                        onOpenGitHubImport()
                                    },
                                    modifier = Modifier.testTag("plus_option_github")
                                )
                                DropdownMenuItem(
                                    text = { Text("Camera") },
                                    leadingIcon = { Icon(Icons.Outlined.PhotoCamera, contentDescription = null) },
                                    onClick = {
                                        showPlusMenu = false
                                        onLaunchCamera()
                                    },
                                    modifier = Modifier.testTag("plus_option_camera")
                                )
                                HorizontalDivider(color = tokens.colors.divider)
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(
                                                text = "Deep Research",
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (uiState.isDeepResearchEnabled) tokens.colors.primaryAccent else tokens.colors.primaryText
                                            )
                                            Text(
                                                text = "Multi-wave web + multi-model deep report",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = tokens.colors.secondaryText
                                            )
                                        }
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Outlined.TravelExplore,
                                            contentDescription = null,
                                            tint = if (uiState.isDeepResearchEnabled) tokens.colors.primaryAccent else tokens.colors.primaryText
                                        )
                                    },
                                    trailingIcon = if (uiState.isDeepResearchEnabled) {
                                        { Icon(Icons.Outlined.Check, contentDescription = "Active", tint = tokens.colors.primaryAccent) }
                                    } else null,
                                    onClick = {
                                        showPlusMenu = false
                                        onToggleDeepResearch()
                                    },
                                    modifier = Modifier.testTag("plus_option_deep_research")
                                )
                            }
                        }

                        // Compact Default / Plan / Max floating popup selector
                        Box {
                            Surface(
                                color = tokens.colors.elevatedBackground,
                                shape = RoundedCornerShape(999.dp),
                                onClick = { showModeMenu = true },
                                enabled = !uiState.isGenerating,
                                modifier = Modifier
                                    .border(1.dp, tokens.colors.border, RoundedCornerShape(999.dp))
                                    .minimumInteractiveComponentSize()
                                    .testTag("composer_mode_selector")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = compactModeLabel,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = tokens.colors.primaryText
                                    )
                                    Icon(
                                        imageVector = Icons.Outlined.KeyboardArrowDown,
                                        contentDescription = "Select build mode",
                                        tint = tokens.colors.secondaryText,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }

                            @OptIn(ExperimentalComposeUiApi::class)
                            DropdownMenu(
                                expanded = showModeMenu,
                                onDismissRequest = { showModeMenu = false },
                                containerColor = tokens.colors.surfaceBackground,
                                modifier = Modifier.semantics { testTagsAsResourceId = true }
                            ) {
                                val modeItems = listOf(
                                    Triple(PowerStop.DEFAULT, "Default", "Fast & balanced"),
                                    Triple(PowerStop.MAXIMUM_POWER, "Plan", "Thoughtful multi-step plan"),
                                    Triple(PowerStop.ULTIMATE_MAX_POWER, "Max", "Deep reasoning & checks")
                                )
                                modeItems.forEach { (stop, title, desc) ->
                                    val isSelected = uiState.powerStop == stop
                                    DropdownMenuItem(
                                        text = {
                                            Column {
                                                Text(title, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium)
                                                Text(desc, style = MaterialTheme.typography.labelSmall, color = tokens.colors.secondaryText)
                                            }
                                        },
                                        trailingIcon = if (isSelected) {
                                            { Icon(Icons.Outlined.Check, contentDescription = "Selected", tint = tokens.colors.primaryAccent) }
                                        } else null,
                                        onClick = {
                                            showModeMenu = false
                                            onSelectPowerStop(stop)
                                        },
                                        modifier = Modifier.testTag("composer_mode_${title.lowercase()}")
                                    )
                                }
                                HorizontalDivider(color = tokens.colors.divider)
                                DropdownMenuItem(
                                    text = { Text("Advanced Controls & Net") },
                                    leadingIcon = { Icon(Icons.Outlined.Tune, contentDescription = null) },
                                    onClick = {
                                        showModeMenu = false
                                        onToggleStudioControls()
                                    },
                                    modifier = Modifier.testTag("studio_control_panel_toggle")
                                )
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        MagicEnhanceButton(
                            currentPrompt = uiState.promptInput,
                            mode = EnhancerMode.PLAYGROUND,
                            onEnhanced = onPromptChanged,
                            testTag = "appgen_magic_enhance"
                        )

                        IconButton(
                            onClick = onOpenLiveVoice,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("appgen_mic_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Mic,
                                contentDescription = "Open Live Voice, Camera & Screen Share",
                                tint = tokens.colors.primaryAccent
                            )
                        }

                        if (uiState.isGenerating) {
                            FilledIconButton(
                                onClick = onStop,
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = tokens.colors.error,
                                    contentColor = MaterialTheme.colorScheme.onError
                                ),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .tactilePressScale()
                                    .testTag("stop_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Stop,
                                    contentDescription = "Stop generation"
                                )
                            }
                        } else {
                            val canSend = !isExhaustedLocked && (
                                uiState.promptInput.isNotBlank() ||
                                    uiState.attachedBitmap != null ||
                                    uiState.importedContextAttachments.isNotEmpty()
                                )
                            FilledIconButton(
                                onClick = onSend,
                                enabled = canSend,
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = tokens.colors.primaryAccent,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .tactilePressScale(enabled = canSend)
                                    .testTag("send_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Send,
                                    contentDescription = "Send prompt"
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConversationHistorySheet(
    conversations: List<ConversationEntity>,
    searchQuery: String,
    activeConversationId: String?,
    onSearchChange: (String) -> Unit,
    onNewConversation: () -> Unit,
    onSelectConversation: (String) -> Unit,
    onDeleteConversation: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var pendingDeleteConv by remember { mutableStateOf<ConversationEntity?>(null) }

    @OptIn(ExperimentalComposeUiApi::class)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.semantics { testTagsAsResourceId = true }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Conversation History",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                TextButton(
                    onClick = onNewConversation,
                    modifier = Modifier.testTag("new_conversation_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AddComment,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("New Chat")
                }
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchChange,
                singleLine = true,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Search,
                        contentDescription = "Search conversations"
                    )
                },
                placeholder = { Text("Search previous conversations...") },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("search_conversations_input")
            )

            if (conversations.isEmpty()) {
                Text(
                    text = "No saved conversations match your filter yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp)
                ) {
                    itemsIndexed(conversations, key = { _, c -> c.id }) { _, conv ->
                        val isActive = conv.id == activeConversationId
                        Surface(
                            color = if (isActive) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { onSelectConversation(conv.id) }
                                .testTag("history_item_${conv.id}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Text(
                                        text = conv.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (conv.lastMessagePreview.isNotBlank()) {
                                        Text(
                                            text = conv.lastMessagePreview,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    val relTime = DateUtils.getRelativeTimeSpanString(conv.updatedAt)
                                    Text(
                                        text = "$relTime • ${conv.messageCount} msgs",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(
                                    onClick = { pendingDeleteConv = conv },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("delete_history_item_${conv.id}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.DeleteOutline,
                                        contentDescription = "Delete conversation",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                    }
                }
            }
        }
    }

    pendingDeleteConv?.let { targetConv ->
        @OptIn(ExperimentalComposeUiApi::class)
        AlertDialog(
            onDismissRequest = { pendingDeleteConv = null },
            modifier = Modifier.semantics { testTagsAsResourceId = true },
            title = { Text("Delete Conversation?") },
            text = {
                Text("Delete \"${targetConv.title}\"? You can immediately restore it using Undo from the bottom bar.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteConversation(targetConv.id)
                        pendingDeleteConv = null
                    },
                    modifier = Modifier.testTag("confirm_delete_conversation_button")
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDeleteConv = null },
                    modifier = Modifier.testTag("cancel_delete_conversation_button")
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

private fun formatAttachmentBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> "${"%.1f".format(bytes / (1024.0 * 1024.0))} MB"
    bytes >= 1024L -> "${(bytes / 1024L).coerceAtLeast(1L)} KB"
    else -> "$bytes B"
}
