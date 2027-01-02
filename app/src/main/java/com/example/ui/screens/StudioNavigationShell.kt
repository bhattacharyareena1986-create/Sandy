package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.database.MediaJobDao
import com.example.di.AppContainer
import com.example.fusion.CarbonEngineType
import com.example.fusion.FrontierEngineId
import com.example.fusion.UnifiedEngineRegistryEntry
import com.example.multimodal.image.LuminaApexXEngine
import com.example.multimodal.video.ChronosApexVEngine
import com.example.security.AuthMode
import com.example.ui.components.AccountProfileCard
import com.example.ui.components.ModelSelectorDropdownPill
import com.example.ui.components.formatTriCoreEngineBadge
import com.example.ui.state.ChatViewModel
import com.sandyos.studio.core.StudioHandoffPayload
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

enum class StudioMode(val label: String, val icon: ImageVector) {
    PLAYGROUND("Playground", Icons.Outlined.ChatBubbleOutline),
    IMAGES("Images", Icons.Outlined.Image),
    VIDEO("Video", Icons.Outlined.Videocam),
    GAME_TESTING("Game Testing", Icons.Outlined.BugReport),
    APP_GENERATION("App Generation", Icons.Outlined.Code)
}

/**
 * Google AI Studio-style Pure Clean White ModalNavigationDrawer shell with
 * STRICT PER-MODE MODEL DROPDOWN ISOLATION:
 *  - Playground     : Existing SUPER MIXED MULTI MODEL + text/reasoning options (100% intact)
 *  - Images         : ONE unified flagship super-model dropdown (`LUMINA APEX-X`)
 *  - Video          : ONE unified flagship super-model dropdown (`CHRONOS APEX-V`)
 *  - App Generation : Completely untouched coding/app-builder workspace pipeline
 */
@Composable
fun StudioNavigationShell(
    chatViewModel: ChatViewModel,
    mediaJobDao: MediaJobDao,
    videoHistoryDao: com.example.database.VideoHistoryDao? = null,
    hasByokVideoKey: Boolean,
    onOpenSettings: () -> Unit,
    onOpenOwnerVault: () -> Unit = onOpenSettings,
    userDisplayName: String = "Local Creator",
    userEmail: String? = null,
    userPhotoUrl: String? = null,
    authMode: AuthMode = AuthMode.LOCAL_OFFLINE,
    isFirebaseReady: Boolean = false,
    isAuthBusy: Boolean = false,
    onEditLocalName: ((String) -> Unit)? = null,
    onSignInWithGoogle: () -> Unit = {},
    onSignOut: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var activeMode by rememberSaveable { mutableStateOf(StudioMode.PLAYGROUND) }
    var isOmniAutoSelected by rememberSaveable { mutableStateOf(false) }
    var historyExpanded by rememberSaveable { mutableStateOf(false) }
    var pendingImagePrompt by remember { mutableStateOf<String?>(null) }
    var pendingVideoHandoff by remember { mutableStateOf<Pair<String, String>?>(null) }
    var pendingImageHandoffPayload by remember { mutableStateOf<StudioHandoffPayload?>(null) }
    var pendingVideoHandoffPayload by remember { mutableStateOf<StudioHandoffPayload?>(null) }
    var imageResetTrigger by rememberSaveable { mutableStateOf(0) }
    var videoResetTrigger by rememberSaveable { mutableStateOf(0) }
    var gameTestingResetTrigger by rememberSaveable { mutableStateOf(0) }

    val appContainer = remember(context) {
        runCatching { AppContainer.getInstance(context) }.getOrNull()
    }
    val hasGatewayCredential = remember(appContainer, authMode, isAuthBusy) {
        authMode == AuthMode.GOOGLE_FIREBASE ||
            appContainer?.smartGatewayAdapter?.hasAnyGatewayCredential() == true
    }
    val hasByokImageKey = remember(appContainer, activeMode) {
        appContainer?.credentialStore?.let { store ->
            store.hasPaidGeminiBillingKey() ||
                (!store.getCloudflareAccountId().isNullOrBlank() && !store.getCloudflareAiToken().isNullOrBlank()) ||
                !store.getPollinationsApiKey().isNullOrBlank()
        } == true
    }

    val carbonFusionRepo = remember(context) {
        runCatching { AppContainer.getInstance(context).carbonFusionRepository }.getOrNull()
    }
    LaunchedEffect(carbonFusionRepo) {
        carbonFusionRepo?.fetchUnifiedModels()
    }
    val unifiedEngines by (carbonFusionRepo?.unifiedEnginesFlow ?: remember {
        MutableStateFlow<List<UnifiedEngineRegistryEntry>>(emptyList())
    }).collectAsStateWithLifecycle()

    val selectTriCoreEngine: (CarbonEngineType) -> Unit = { engine ->
        when (engine) {
            CarbonEngineType.OMNI_AUTO -> {
                isOmniAutoSelected = true
                chatViewModel.setOmniAutoMode(true)
                activeMode = StudioMode.PLAYGROUND
            }
            CarbonEngineType.CORE_SUPER_MIXED -> {
                isOmniAutoSelected = false
                chatViewModel.setOmniAutoMode(false)
                activeMode = StudioMode.PLAYGROUND
                chatViewModel.selectModelOrUnifiedEngine(FrontierEngineId.SUPER_MIXED)
            }
            CarbonEngineType.IMAGE_LUMINA_APEX_X -> {
                activeMode = StudioMode.IMAGES
            }
            CarbonEngineType.VIDEO_CHRONOS_APEX_V -> {
                activeMode = StudioMode.VIDEO
            }
        }
    }

    val uiState by chatViewModel.uiState.collectAsStateWithLifecycle()
    val conversations by chatViewModel.conversations.collectAsStateWithLifecycle()
    val recentMediaJobs by mediaJobDao.observeRecentJobs(6).collectAsStateWithLifecycle(initialValue = emptyList())

    ModalNavigationDrawer(
        modifier = modifier.fillMaxSize(),
        drawerState = drawerState,
        scrimColor = Color(0x441F1F1F),
        drawerContent = {
            @OptIn(ExperimentalComposeUiApi::class)
            ModalDrawerSheet(
                drawerContainerColor = MaterialTheme.colorScheme.background,
                modifier = Modifier
                    .width(280.dp)
                    .fillMaxHeight()
                    .semantics { testTagsAsResourceId = true }
                    .testTag("studio_navigation_drawer")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "SUPER MIXED MULTI MODEL",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { scope.launch { drawerState.close() } },
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("drawer_close_button")
                        ) {
                            Icon(Icons.Outlined.Close, contentDescription = "Close menu")
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = "EXPLORE",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.4.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )

                    StudioMode.entries.forEach { mode ->
                        val isSelected = activeMode == mode
                        val navAliasTag = when (mode) {
                            StudioMode.PLAYGROUND -> "nav_tab_home"
                            StudioMode.IMAGES -> "nav_tab_image_studio"
                            StudioMode.VIDEO -> "nav_tab_video_studio"
                            else -> null
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp)
                                .clip(RoundedCornerShape(24.dp))
                                .background(
                                    if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
                                )
                                .clickable {
                                    activeMode = mode
                                    scope.launch { drawerState.close() }
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp)
                                .testTag("drawer_mode_${mode.name.lowercase()}"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = mode.icon,
                                contentDescription = mode.label,
                                tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier
                                    .weight(1f)
                                    .then(if (navAliasTag != null) Modifier.testTag(navAliasTag) else Modifier)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline)

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { historyExpanded = !historyExpanded }
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Recent History",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Icon(
                            imageVector = if (historyExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            contentDescription = "Toggle recent history",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    AnimatedVisibility(visible = historyExpanded) {
                        val combinedHistory = buildList {
                            conversations.take(6).forEach { add("CHAT" to (it.id to it.title.ifBlank { "Untitled Chat" })) }
                            recentMediaJobs.take(4).forEach { add(it.mediaType to (it.id to it.prompt.take(36))) }
                        }.take(10)

                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().height(170.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            items(combinedHistory) { (type, pair) ->
                                val (id, label) = pair
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable {
                                            when (type) {
                                                "CHAT" -> {
                                                    chatViewModel.selectConversation(id)
                                                    activeMode = StudioMode.PLAYGROUND
                                                }
                                                "IMAGE" -> activeMode = StudioMode.IMAGES
                                                "VIDEO" -> activeMode = StudioMode.VIDEO
                                            }
                                            scope.launch { drawerState.close() }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = when (type) {
                                            "IMAGE" -> "IMG"
                                            "VIDEO" -> "VID"
                                            else -> "CHAT"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable {
                                scope.launch { drawerState.close() }
                                onOpenSettings()
                            }
                            .padding(horizontal = 10.dp, vertical = 12.dp)
                            .testTag("drawer_settings_button"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = "Settings",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "Settings & API Keys",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    AccountProfileCard(
                        displayName = userDisplayName,
                        email = userEmail,
                        photoUrl = userPhotoUrl,
                        authMode = authMode,
                        isFirebaseReady = isFirebaseReady,
                        isBusy = isAuthBusy,
                        compact = true,
                        onEditLocalName = onEditLocalName,
                        onSignInWithGoogle = {
                            scope.launch { drawerState.close() }
                            onSignInWithGoogle()
                        },
                        onSignOut = {
                            scope.launch { drawerState.close() }
                            onSignOut()
                        }
                    )
                }
            }
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
        ) {
            // Pure White Top App Bar with strict per-mode model selector dropdown
            Surface(
                color = MaterialTheme.colorScheme.background,
                modifier = Modifier.fillMaxWidth().statusBarsPadding()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp)
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = { scope.launch { drawerState.open() } },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("studio_hamburger_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Menu,
                                contentDescription = "Open navigation menu",
                                tint = MaterialTheme.colorScheme.onBackground
                            )
                        }

                        when (activeMode) {
                            StudioMode.PLAYGROUND -> {
                                Box(modifier = Modifier.weight(1f)) {
                                    ModelSelectorDropdownPill(
                                        selectedModelId = uiState.selectedModelId,
                                        topRankedModels = uiState.topRankedModels,
                                        isUnifiedEngineAvailable = uiState.isUnifiedEngineAvailable,
                                        activeFreeProviderCount = uiState.activeFreeProviderCount,
                                        onSelectModel = { modelId ->
                                            isOmniAutoSelected = false
                                            chatViewModel.setOmniAutoMode(false)
                                            chatViewModel.selectModelOrUnifiedEngine(modelId)
                                        },
                                        engineRuntimeStatus = uiState.engineRuntimeStatus,
                                        carbonFusionStatus = uiState.carbonFusionStatus,
                                        carbonFusionStatusDetail = uiState.carbonFusionStatusDetail,
                                        frontierAccessMatrices = uiState.frontierAccessMatrices,
                                        isOmniAutoSelected = isOmniAutoSelected,
                                        unifiedEngines = unifiedEngines,
                                        onSelectTriCoreEngine = selectTriCoreEngine,
                                        onOpenSettings = onOpenSettings,
                                        ownerModels = uiState.ownerModels,
                                        onOpenOwnerVault = onOpenOwnerVault,
                                        providerKeyStatusLookup = { provider ->
                                            val gwActive = chatViewModel.isProviderActiveOnGateway(provider)
                                            val localActive = chatViewModel.hasLocalByokKey(provider)
                                            "Gateway Secret: ${if (gwActive) "Active" else "Missing"} | Local Key: ${if (localActive) "Active" else "Not Set"}"
                                        }
                                    )
                                }
                            }
                            StudioMode.IMAGES -> {
                                SingleSuperModelDropdown(
                                    displayName = LuminaApexXEngine.DISPLAY_NAME,
                                    badgeSubtitle = LuminaApexXEngine.SUBTITLE,
                                    icon = Icons.Outlined.AutoAwesome,
                                    testTag = "images_model_dropdown",
                                    activeEngine = CarbonEngineType.IMAGE_LUMINA_APEX_X,
                                    unifiedEngines = unifiedEngines,
                                    onSelectTriCoreEngine = selectTriCoreEngine,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            StudioMode.VIDEO -> {
                                SingleSuperModelDropdown(
                                    displayName = ChronosApexVEngine.DISPLAY_NAME,
                                    badgeSubtitle = ChronosApexVEngine.SUBTITLE,
                                    icon = Icons.Outlined.Movie,
                                    testTag = "video_model_dropdown",
                                    activeEngine = CarbonEngineType.VIDEO_CHRONOS_APEX_V,
                                    unifiedEngines = unifiedEngines,
                                    onSelectTriCoreEngine = selectTriCoreEngine,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            StudioMode.GAME_TESTING -> {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "APEX QA Lab",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onBackground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "Device Recording • Audit • Auto-Fix",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            StudioMode.APP_GENERATION -> {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = activeMode.label,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onBackground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "App & Game Workspace",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        TextButton(
                            onClick = {
                                when (activeMode) {
                                    StudioMode.PLAYGROUND, StudioMode.APP_GENERATION -> chatViewModel.startNewConversation()
                                    StudioMode.IMAGES -> imageResetTrigger += 1
                                    StudioMode.VIDEO -> videoResetTrigger += 1
                                    StudioMode.GAME_TESTING -> gameTestingResetTrigger += 1
                                }
                            },
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("studio_new_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Add,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.width(2.dp))
                            Text("New", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                        }

                        IconButton(
                            onClick = onOpenSettings,
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("studio_settings_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Settings,
                                contentDescription = "Open Settings",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                }
            }

            // Active Studio Body with silky 220ms fade+slide mode-switch transition
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                AnimatedContent(
                    targetState = activeMode,
                    transitionSpec = {
                        val forward = targetState.ordinal >= initialState.ordinal
                        val offsetSign = if (forward) 1 else -1
                        (fadeIn(tween(220, easing = FastOutSlowInEasing)) +
                            slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { fullW -> offsetSign * (fullW / 24) }) togetherWith
                            (fadeOut(tween(170, easing = FastOutSlowInEasing)) +
                                slideOutHorizontally(tween(170, easing = FastOutSlowInEasing)) { fullW -> -offsetSign * (fullW / 28) })
                    },
                    label = "studio_mode_transition"
                ) { mode ->
                    when (mode) {
                        StudioMode.PLAYGROUND -> PlaygroundScreen(
                            viewModel = chatViewModel,
                            isOmniAutoMode = isOmniAutoSelected,
                            onRouteToImageStudio = { imagePrompt ->
                                pendingImagePrompt = imagePrompt
                                activeMode = StudioMode.IMAGES
                            },
                            onRouteToVideoStudio = { videoPrompt ->
                                pendingVideoHandoff = videoPrompt to ""
                                activeMode = StudioMode.VIDEO
                            }
                        )
                        StudioMode.IMAGES -> ImageStudioScreen(
                            mediaJobDao = mediaJobDao,
                            initialPrompt = pendingImagePrompt,
                            onConsumeInitialPrompt = { pendingImagePrompt = null },
                            initialHandoffPayload = pendingImageHandoffPayload,
                            onConsumeHandoffPayload = { pendingImageHandoffPayload = null },
                            resetTrigger = imageResetTrigger,
                            isSignedInWithGoogle = (authMode == AuthMode.GOOGLE_FIREBASE),
                            hasGatewayCredential = hasGatewayCredential,
                            hasByokImageKey = hasByokImageKey,
                            isFirebaseReady = isFirebaseReady,
                            isAuthBusy = isAuthBusy,
                            onSignInWithGoogle = onSignInWithGoogle,
                            onOpenSettings = onOpenSettings,
                            onAnimateInVideoStudio = { handoffPrompt, imagePath ->
                                pendingVideoHandoff = handoffPrompt to imagePath
                                activeMode = StudioMode.VIDEO
                            },
                            onAnimateInVideoStudioWithPayload = { payload ->
                                pendingVideoHandoff = payload.prompt to (payload.imagePath ?: "")
                                pendingVideoHandoffPayload = payload
                                activeMode = StudioMode.VIDEO
                            }
                        )
                        StudioMode.VIDEO -> VideoStudioScreen(
                            mediaJobDao = mediaJobDao,
                            videoHistoryDao = videoHistoryDao,
                            hasByokVideoKey = hasByokVideoKey,
                            initialHandoffPrompt = pendingVideoHandoff?.first,
                            initialHandoffImagePath = pendingVideoHandoff?.second,
                            onConsumeHandoff = { pendingVideoHandoff = null },
                            initialHandoffPayload = pendingVideoHandoffPayload,
                            onConsumeHandoffPayload = { pendingVideoHandoffPayload = null },
                            resetTrigger = videoResetTrigger,
                            isSignedInWithGoogle = (authMode == AuthMode.GOOGLE_FIREBASE),
                            hasGatewayCredential = hasGatewayCredential,
                            isFirebaseReady = isFirebaseReady,
                            isAuthBusy = isAuthBusy,
                            onSignInWithGoogle = onSignInWithGoogle,
                            onOpenSettings = onOpenSettings,
                            onCaptureSceneAsMasterStill = { payload ->
                                pendingImagePrompt = payload.prompt
                                pendingImageHandoffPayload = payload
                                activeMode = StudioMode.IMAGES
                            }
                        )
                        StudioMode.GAME_TESTING -> com.example.multimodal.testing.GameTestingScreen(
                            resetTrigger = gameTestingResetTrigger,
                            onOpenSettings = onOpenSettings,
                            topRankedModels = uiState.topRankedModels,
                            isUnifiedEngineAvailable = uiState.isUnifiedEngineAvailable,
                            activeFreeProviderCount = uiState.activeFreeProviderCount,
                            engineRuntimeStatus = uiState.engineRuntimeStatus,
                            frontierAccessMatrices = uiState.frontierAccessMatrices,
                            ownerModels = uiState.ownerModels,
                            onOpenOwnerVault = onOpenOwnerVault
                        )
                        StudioMode.APP_GENERATION -> ChatScreen(
                            viewModel = chatViewModel,
                            onOpenSettings = onOpenSettings,
                            onOpenOwnerVault = onOpenOwnerVault,
                            onOpenImageStudio = { imagePrompt ->
                                pendingImagePrompt = imagePrompt
                                activeMode = StudioMode.IMAGES
                            },
                            onOpenVideoStudio = { videoPrompt, imagePath ->
                                pendingVideoHandoff = videoPrompt to (imagePath ?: "")
                                activeMode = StudioMode.VIDEO
                            }
                        )
                    }
                }
            }
        }
    }
}

/**
 * Unified top selector dropdown pill for Images (`LUMINA APEX-X`) and Video (`CHRONOS APEX-V`)
 * allowing direct 1-tap switching across all 4 official Tri-Core engines while preserving
 * all studio state cleanly across switches.
 */
@Composable
private fun SingleSuperModelDropdown(
    displayName: String,
    badgeSubtitle: String,
    icon: ImageVector,
    testTag: String,
    activeEngine: CarbonEngineType,
    unifiedEngines: List<UnifiedEngineRegistryEntry>,
    onSelectTriCoreEngine: (CarbonEngineType) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(999.dp),
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(999.dp))
                .clickable { expanded = true }
                .minimumInteractiveComponentSize()
                .testTag(testTag)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Icon(
                    imageVector = Icons.Outlined.KeyboardArrowDown,
                    contentDescription = "Select engine",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = MaterialTheme.colorScheme.background,
            modifier = Modifier.semantics { testTagsAsResourceId = true }
        ) {
            DropdownMenuItem(
                enabled = false,
                onClick = { /* intentional-noop: disabled section header */ },
                text = {
                    Text(
                        text = "CARBON FUSION TRI-CORE ENGINES",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            )
            CarbonEngineType.entries.forEach { engine ->
                val isSelected = engine == activeEngine
                val reg = unifiedEngines.firstOrNull { it.engineId == engine }
                val badgeText = formatTriCoreEngineBadge(engine, reg)
                DropdownMenuItem(
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = engine.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Text(
                                text = "${engine.subtitle} • $badgeText",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = when (engine) {
                                CarbonEngineType.OMNI_AUTO -> Icons.Outlined.AutoAwesome
                                CarbonEngineType.CORE_SUPER_MIXED -> Icons.Outlined.ChatBubbleOutline
                                CarbonEngineType.IMAGE_LUMINA_APEX_X -> Icons.Outlined.Image
                                CarbonEngineType.VIDEO_CHRONOS_APEX_V -> Icons.Outlined.Movie
                            },
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    },
                    trailingIcon = {
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Outlined.Check,
                                contentDescription = "Selected",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    },
                    onClick = {
                        expanded = false
                        onSelectTriCoreEngine(engine)
                    },
                    modifier = Modifier.testTag("studio_tricore_option_${engine.testTagSuffix}")
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            DropdownMenuItem(
                enabled = false,
                onClick = { /* intentional-noop: disabled section header */ },
                text = {
                    Text(
                        text = badgeSubtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            )
        }
    }
}
