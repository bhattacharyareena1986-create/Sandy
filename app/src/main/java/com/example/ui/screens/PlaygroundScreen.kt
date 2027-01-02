package com.example.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.core.content.ContextCompat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.audio.PlaygroundReadAloudEngine
import com.example.data.models.TaskState
import com.example.diagnostics.ForensicErrorStore
import com.example.repositories.ConversationRepository
import com.example.repositories.ThinkingLevelMode
import com.example.repositories.ThinkingLevelPreferences
import com.example.ui.components.CopyErrorLogButton
import com.example.ui.components.DeepResearchArmedChip
import com.example.ui.components.DeepResearchProcessDrawer
import com.example.ui.components.DeepResearchProgressCard
import com.example.ui.components.EnhancerMode
import com.example.ui.components.InlineMediaAttachmentList
import com.example.ui.components.LiveVoiceModeDialog
import com.example.ui.components.MagicEnhanceButton
import com.example.ui.components.QuickGeminiUnlockBanner
import com.example.ui.components.MarkdownMessageContent
import com.example.ui.components.PLAYGROUND_STARTERS
import com.example.ui.components.ReadAloudTopBar
import com.example.ui.components.StarterTemplateGrid
import com.example.ui.components.ThinkingDrawer
import com.example.ui.components.ThinkingLevelDropdown
import com.example.ui.components.VoiceInputButton
import com.example.ui.state.ChatViewModel
import java.util.Locale

/**
 * Mode 1: Pure Clean White AI Q&A Playground.
 * Zero clutter cards or promo grids on empty state. Unlimited multi-line input, Voice Mic,
 * image/file attachment, streaming Markdown, Copy, Regenerate, Speak Aloud (TTS), and Share.
 */
@Composable
fun PlaygroundScreen(
    viewModel: ChatViewModel,
    isOmniAutoMode: Boolean = false,
    onRouteToImageStudio: ((String) -> Unit)? = null,
    onRouteToVideoStudio: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    val listState = rememberLazyListState()
    var showLiveVoiceDialog by remember { mutableStateOf(false) }
    var showAttachMenu by remember { mutableStateOf(false) }
    var showDriveDialog by remember { mutableStateOf(false) }
    var driveTokenInput by remember { mutableStateOf("") }

    val appContainer = remember(context) { com.example.di.AppContainer.getInstance(context) }
    val readAloudEngine = remember(context) {
        PlaygroundReadAloudEngine(
            context = context,
            gatewayBaseUrlProvider = {
                com.example.repositories.AppPreferences.effectiveGatewayBaseUrl(viewModel.preferences.value)
            },
            gatewayTokenProvider = { appContainer.credentialStore.getGatewayClientToken() },
            gatewayAuthProvider = { forceRefresh -> appContainer.smartGatewayAdapter.resolveCredential(forceRefresh) },
            hasGatewayAuthSessionProvider = { appContainer.googleAuthManager.currentUser != null }
        )
    }
    val readAloudState by readAloudEngine.state.collectAsStateWithLifecycle()
    DisposableEffect(readAloudEngine) {
        onDispose {
            readAloudEngine.release()
        }
    }

    LaunchedEffect(Unit) {
        val saved = ThinkingLevelPreferences.load(context, ThinkingLevelMode.PLAYGROUND)
        if (saved != uiState.thinkingLevelOverride) {
            viewModel.selectThinkingLevelOverride(saved)
        }
    }

    val mediaPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.attachImageFromUri(context, uri)
            Toast.makeText(context, "Image attached for multimodal question", Toast.LENGTH_SHORT).show()
        }
    }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.attachLocalFile(context, uri)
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
        if (granted) cameraLauncher.launch(null)
        else Toast.makeText(context, "Camera permission is required to capture a photo.", Toast.LENGTH_SHORT).show()
    }

    val visibleMessages = remember(messages, uiState.isGenerating, uiState.activeAssistantMessageId) {
        if (!uiState.isGenerating) messages
        else messages.filterNot {
            (uiState.activeAssistantMessageId != null && it.id == uiState.activeAssistantMessageId) ||
                it.terminalState == "IN_PROGRESS"
        }
    }

    LaunchedEffect(visibleMessages.size, uiState.streamingText.length) {
        val target = visibleMessages.size + (if (uiState.isGenerating) 1 else 0) - 1
        if (target >= 0) {
            runCatching { listState.animateScrollToItem(target) }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .imePadding()
            .navigationBarsPadding()
            .testTag("playground_screen")
    ) {
        // Compact top control bar: Thinking Level Override Dropdown + Live Voice Mode trigger
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            ThinkingLevelDropdown(
                selected = uiState.thinkingLevelOverride,
                onSelect = { option ->
                    viewModel.selectThinkingLevelOverride(option)
                    ThinkingLevelPreferences.save(context, ThinkingLevelMode.PLAYGROUND, option)
                },
                testTag = "playground_thinking_dropdown"
            )
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(999.dp),
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    showLiveVoiceDialog = true
                },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("playground_live_voice_button")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.GraphicEq,
                        contentDescription = "Open Live Voice Mode",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Voice",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        // ChatGPT-style floating top Read Aloud waveform player bar
        ReadAloudTopBar(
            state = readAloudState,
            onTogglePlayPause = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                readAloudEngine.togglePlayPause()
            },
            onSeekFraction = readAloudEngine::seekToFraction,
            onSkipBack = { readAloudEngine.skipBySeconds(-10) },
            onSkipForward = { readAloudEngine.skipBySeconds(10) },
            onCycleSpeed = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                readAloudEngine.cycleSpeed()
            },
            onClose = readAloudEngine::stop
        )

        if (uiState.activeFreeProviderCount == 0) {
            QuickGeminiUnlockBanner(
                onSaveAndUnlock = { key ->
                    val readyCount = viewModel.saveQuickGeminiApiKey(key)
                    android.widget.Toast.makeText(
                        context,
                        "Saved to Google Gemini • $readyCount Model${if (readyCount == 1) "" else "s"} Active",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                },
                onSaveDetectedProvider = { provider, key ->
                    val readyCount = viewModel.saveSmartProviderKey(provider, key)
                    val label = com.example.security.ApiKeyPrefixDetector.friendlyLabel(provider)
                    android.widget.Toast.makeText(
                        context,
                        "Saved to $label • $readyCount Model${if (readyCount == 1) "" else "s"} Active",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                },
                onRestoreVault = { vaultJson, pin -> viewModel.restoreEncryptedVault(vaultJson, pin) },
                onVaultRestored = { count ->
                    android.widget.Toast.makeText(
                        context,
                        "Restored $count key${if (count == 1) "" else "s"} • Models Active",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                },
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }

        if (visibleMessages.isEmpty() && !uiState.isGenerating) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    Text(
                        text = "How can I help you today?",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.testTag("playground_greeting")
                    )
                    StarterTemplateGrid(
                        templates = PLAYGROUND_STARTERS,
                        onSelect = { starterPrompt ->
                            viewModel.updatePromptInput(starterPrompt)
                            viewModel.sendPrompt(starterPrompt)
                        },
                        testTagPrefix = "playground_starter"
                    )
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                val lastAssistantId = visibleMessages.lastOrNull { it.role != "user" }?.id
                items(visibleMessages, key = { it.id }) { msg ->
                    val isUser = msg.role == "user"
                    if (isUser) {
                        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(22.dp),
                                modifier = Modifier.widthIn(max = 310.dp)
                            ) {
                                Text(
                                    text = msg.content,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp)
                                )
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val latencyMs = uiState.latencyByMessageId[msg.id]
                            if (latencyMs != null || !msg.modelDisplayName.isNullOrBlank()) {
                                val secText = latencyMs?.let { String.format(Locale.US, "%.1fs", it / 1000.0) }
                                val gearText = when (msg.ensembleMode) {
                                    "MULTI_PROVIDER_MOA" -> "Gear 3"
                                    "INTERNAL_3PASS_MOA" -> "Gear 2"
                                    "SECURITY_GUARD_LOCAL" -> "Guard"
                                    else -> "Gear 1"
                                }
                                val modelShort = msg.modelDisplayName?.take(28).orEmpty()
                                val pillText = listOfNotNull(
                                    secText?.let { "⚡ $it" },
                                    gearText,
                                    modelShort.takeIf { it.isNotBlank() }
                                ).joinToString(" • ")
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    shape = RoundedCornerShape(999.dp),
                                    modifier = Modifier.testTag("playground_telemetry_pill")
                                ) {
                                    Text(
                                        text = pillText,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                            }
                            val msgSteps = remember(msg.stepsJson) { ConversationRepository.decodeStepsJson(msg.stepsJson) }
                            val msgEvents = remember(msg.activityEventsJson) { ConversationRepository.decodeActivityEventsJson(msg.activityEventsJson) }
                            val msgTraces = remember(msg.tracesJson) { ConversationRepository.decodeTracesJson(msg.tracesJson) }
                            val msgThinkingText = remember(msgTraces) {
                                msgTraces.joinToString("\n") { trace ->
                                    val errSuffix = trace.errorMessage?.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
                                    "[${trace.stage}] ${trace.roleLabel} (${trace.modelId}) — ${trace.status} • ${trace.latencyMs}ms • ${trace.appliedReasoningConfig}$errSuffix"
                                }
                            }
                            if (msgSteps.isNotEmpty() || msgEvents.isNotEmpty() || msgThinkingText.isNotBlank()) {
                                ThinkingDrawer(
                                    isGenerating = false,
                                    startedAtMs = null,
                                    completedDurationMs = msg.latencyMs,
                                    lookedThroughFiles = 0,
                                    editedFiles = 0,
                                    steps = msgSteps,
                                    taskState = if (msg.isError) TaskState.FAILED else TaskState.COMPLETED,
                                    activityEvents = msgEvents,
                                    conversationKey = "playground_msg_${msg.id}",
                                    streamingThinkingText = msgThinkingText,
                                    defaultExpanded = false
                                )
                            }
                            MarkdownMessageContent(markdown = msg.content)
                            if (!msg.artifactsJson.isNullOrBlank()) {
                                InlineMediaAttachmentList(
                                    artifactsJson = msg.artifactsJson,
                                    onAnimateToVideo = { imagePath, prompt, aspectRatio ->
                                        viewModel.animateInlineImageToVideo(
                                            imagePath = imagePath,
                                            prompt = prompt,
                                            aspectRatio = aspectRatio
                                        )
                                    },
                                    onOpenImageStudio = onRouteToImageStudio,
                                    onOpenVideoStudio = if (onRouteToVideoStudio != null) {
                                        { prompt, _ -> onRouteToVideoStudio(prompt) }
                                    } else {
                                        null
                                    }
                                )
                            }
                            val deepReport = uiState.deepResearchByMessageId[msg.id]
                            if (deepReport != null) {
                                DeepResearchProcessDrawer(
                                    report = deepReport,
                                    modifier = Modifier.padding(top = 6.dp)
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(0.dp)
                            ) {
                                IconButton(
                                    onClick = {
                                        clipboard.setText(AnnotatedString(msg.content))
                                        Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                                    },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Icon(
                                        Icons.Outlined.ContentCopy,
                                        contentDescription = "Copy response",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                if (msg.id == lastAssistantId) {
                                    IconButton(
                                        onClick = { viewModel.regenerateLastResponse() },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("playground_regenerate_button")
                                    ) {
                                        Icon(
                                            Icons.Outlined.Refresh,
                                            contentDescription = "Regenerate response",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        readAloudEngine.play(msg.id, msg.content)
                                    },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("playground_read_aloud_button_${msg.id}")
                                ) {
                                    val isThisPlaying = readAloudState.isVisible && readAloudState.messageId == msg.id && readAloudState.isPlaying
                                    Icon(
                                        Icons.AutoMirrored.Outlined.VolumeUp,
                                        contentDescription = if (isThisPlaying) "Pause read aloud" else "Speak response aloud",
                                        tint = if (isThisPlaying) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        val share = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_TEXT, msg.content)
                                        }
                                        context.startActivity(Intent.createChooser(share, "Share Answer"))
                                    },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Icon(
                                        Icons.Outlined.Share,
                                        contentDescription = "Share response",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                uiState.deepResearchProgress?.let { progress ->
                    item(key = "playground_deep_research_progress") {
                        DeepResearchProgressCard(progress = progress)
                    }
                }

                if (uiState.isGenerating) {
                    item(key = "playground_streaming") {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = uiState.streamingModelLabel?.takeIf { it.isNotBlank() } ?: "Thinking...",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                val topo = uiState.superMixExecutionState.topologyLabel
                                if (topo.isNotBlank()) {
                                    val pool = uiState.superMixExecutionState.activePoolSummary
                                    val pillLabel = if (pool.isNotBlank()) "$topo • $pool" else topo
                                    Surface(
                                        color = MaterialTheme.colorScheme.secondaryContainer,
                                        shape = RoundedCornerShape(999.dp),
                                        modifier = Modifier.testTag("playground_topology_pill")
                                    ) {
                                        Text(
                                            text = pillLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                        )
                                    }
                                }
                            }
                            if (uiState.streamingThinkingText.isNotBlank() || uiState.executionSteps.isNotEmpty() || uiState.activityEvents.isNotEmpty()) {
                                ThinkingDrawer(
                                    isGenerating = true,
                                    startedAtMs = uiState.thinkingStartedAtMs,
                                    completedDurationMs = uiState.thinkingCompletedDurationMs,
                                    lookedThroughFiles = uiState.lookedThroughFiles,
                                    editedFiles = uiState.editedFiles,
                                    steps = uiState.executionSteps,
                                    taskState = uiState.taskState,
                                    activityEvents = uiState.activityEvents,
                                    conversationKey = "playground_stream_${uiState.activeRequestId ?: "active"}",
                                    streamingThinkingText = uiState.streamingThinkingText,
                                    defaultExpanded = false
                                )
                            }
                            if (uiState.streamingText.isNotBlank()) {
                                MarkdownMessageContent(markdown = uiState.streamingText)
                            }
                        }
                    }
                }
            }
        }

        // Deep Research armed chip (if toggled ON)
        if (uiState.isDeepResearchEnabled) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                DeepResearchArmedChip(onRemove = { viewModel.setDeepResearchEnabled(false) })
            }
        }

        // Attachment chip (if user picked an image or file)
        if (uiState.attachedBitmap != null || uiState.attachedFiles.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 12.dp, end = 2.dp)
                    ) {
                        Text(
                            text = if (uiState.attachedBitmap != null) "1 image attached" else "${uiState.attachedFiles.size} file(s) attached",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        IconButton(
                            onClick = {
                                viewModel.clearAttachedImage()
                                viewModel.clearImportedAttachments()
                            },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("playground_remove_attachment_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "Remove attachment",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }

        // Error line if present
        uiState.errorBanner?.let { err ->
            LaunchedEffect(err) {
                ForensicErrorStore.record(
                    screenTag = "Playground",
                    module = "PlaygroundChat",
                    summary = err
                )
            }
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    CopyErrorLogButton(
                        screenTag = "Playground",
                        module = "PlaygroundChat",
                        summary = err,
                        testTag = "playground_copy_error_log_button"
                    )
                }
            }
        }

        // Rounded Pill Bottom Composer (#F1F3F4, 28dp corners)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(28.dp))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    Box {
                        IconButton(
                            onClick = { showAttachMenu = true },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("playground_attach_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Add,
                                contentDescription = "Attach image, file, or toggle Deep Research",
                                tint = if (uiState.isDeepResearchEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        @OptIn(ExperimentalComposeUiApi::class)
                        DropdownMenu(
                            expanded = showAttachMenu,
                            onDismissRequest = { showAttachMenu = false },
                            modifier = Modifier.semantics { testTagsAsResourceId = true }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Camera") },
                                leadingIcon = { Icon(Icons.Outlined.PhotoCamera, contentDescription = null) },
                                onClick = {
                                    showAttachMenu = false
                                    val granted = ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.CAMERA
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (granted) cameraLauncher.launch(null)
                                    else cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                                },
                                modifier = Modifier.testTag("playground_attach_camera")
                            )
                            DropdownMenuItem(
                                text = { Text("Gallery / Photos") },
                                leadingIcon = { Icon(Icons.Outlined.PhotoLibrary, contentDescription = null) },
                                onClick = {
                                    showAttachMenu = false
                                    mediaPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                },
                                modifier = Modifier.testTag("playground_attach_gallery")
                            )
                            DropdownMenuItem(
                                text = { Text("Files") },
                                leadingIcon = { Icon(Icons.Outlined.UploadFile, contentDescription = null) },
                                onClick = {
                                    showAttachMenu = false
                                    openDocumentLauncher.launch(arrayOf("*/*"))
                                },
                                modifier = Modifier.testTag("playground_attach_files")
                            )
                            DropdownMenuItem(
                                text = { Text("Google Drive") },
                                leadingIcon = { Icon(Icons.Outlined.CloudDownload, contentDescription = null) },
                                onClick = {
                                    showAttachMenu = false
                                    showDriveDialog = true
                                    if (uiState.isDriveConnected && uiState.driveFiles.isEmpty()) {
                                        viewModel.connectAndListDriveFiles()
                                    }
                                },
                                modifier = Modifier.testTag("playground_attach_drive")
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(
                                            text = "Deep Research",
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (uiState.isDeepResearchEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = "Multi-wave web + multi-model deep report",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Outlined.TravelExplore,
                                        contentDescription = null,
                                        tint = if (uiState.isDeepResearchEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                },
                                trailingIcon = if (uiState.isDeepResearchEnabled) {
                                    { Icon(Icons.Outlined.Check, contentDescription = "Active", tint = MaterialTheme.colorScheme.primary) }
                                } else null,
                                onClick = {
                                    showAttachMenu = false
                                    viewModel.toggleDeepResearch()
                                },
                                modifier = Modifier.testTag("playground_attach_deep_research")
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 44.dp, max = 160.dp)
                            .padding(vertical = 12.dp, horizontal = 4.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (uiState.promptInput.isEmpty()) {
                            Text(
                                text = "Ask anything...",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        BasicTextField(
                            value = uiState.promptInput,
                            onValueChange = viewModel::updatePromptInput,
                            textStyle = TextStyle(
                                color = MaterialTheme.colorScheme.onBackground,
                                fontSize = 16.sp,
                                lineHeight = 22.sp
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("playground_prompt_input")
                        )
                    }

                    MagicEnhanceButton(
                        currentPrompt = uiState.promptInput,
                        mode = EnhancerMode.PLAYGROUND,
                        onEnhanced = viewModel::updatePromptInput,
                        testTag = "playground_magic_enhance"
                    )

                    IconButton(
                        onClick = { showLiveVoiceDialog = true },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("playground_mic_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Mic,
                            contentDescription = "Open Live Voice, Camera & Screen Share",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }

                    val canSend = uiState.promptInput.isNotBlank() ||
                        uiState.attachedBitmap != null ||
                        uiState.attachedFiles.isNotEmpty()
                    IconButton(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (uiState.isGenerating) {
                                viewModel.stopGeneration()
                            } else if (canSend) {
                                viewModel.sendPrompt()
                            }
                        },
                        enabled = uiState.isGenerating || canSend,
                        colors = IconButtonDefaults.iconButtonColors(
                            containerColor = if (uiState.isGenerating || canSend) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                Color.Transparent
                            },
                            contentColor = if (uiState.isGenerating || canSend) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .background(Color.Transparent, CircleShape)
                            .testTag("playground_send_button")
                    ) {
                        Icon(
                            imageVector = if (uiState.isGenerating) Icons.Rounded.Stop else Icons.AutoMirrored.Rounded.Send,
                            contentDescription = if (uiState.isGenerating) "Stop response" else "Send message"
                        )
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(2.dp))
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
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = if (uiState.isDriveConnected) {
                            "Connected to Google Drive v3 API. Tap a file to attach."
                        } else {
                            "Paste a Google Drive OAuth 2.0 Bearer access token (drive.readonly)."
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = driveTokenInput,
                        onValueChange = { driveTokenInput = it },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        label = { Text("Google Drive OAuth Token") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                viewModel.connectAndListDriveFiles(driveTokenInput.takeIf { it.isNotBlank() })
                                driveTokenInput = ""
                            },
                            enabled = !uiState.isLoadingDrive && (driveTokenInput.isNotBlank() || uiState.isDriveConnected)
                        ) {
                            Text(if (uiState.isDriveConnected) "Refresh" else "Connect")
                        }
                        if (uiState.isDriveConnected) {
                            OutlinedButton(onClick = { viewModel.disconnectGoogleDrive() }) {
                                Text("Disconnect")
                            }
                        }
                    }
                    uiState.driveFiles.forEach { file ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.importDriveFile(file)
                                    showDriveDialog = false
                                }
                        ) {
                            Text(
                                text = file.name,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showDriveDialog = false }) { Text("Close") }
            }
        )
    }

    if (showLiveVoiceDialog) {
        val latestReply = visibleMessages.lastOrNull { it.role != "user" }?.content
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
}
