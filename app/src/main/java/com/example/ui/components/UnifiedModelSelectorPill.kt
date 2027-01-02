package com.example.ui.components

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.example.data.models.TaskState
import com.example.data.models.TaskStateMachine
import com.example.data.models.ThinkingMode
import com.example.fusion.CarbonEngineType
import com.example.fusion.CarbonFusionResearchRegistry
import com.example.fusion.EngineOperationalStatus
import com.example.fusion.EngineRuntimeStatus
import com.example.fusion.FrontierEngineCatalog
import com.example.fusion.FrontierEngineId
import com.example.fusion.ModelAccessVerificationMatrix
import com.example.fusion.OwnerModelDefinition
import com.example.fusion.UnifiedEngineRegistryEntry
import com.example.models.RankedModelItem
import com.example.orchestration.IntelligentRouter
import com.example.thinking.ThinkingModeManager
import com.example.ui.theme.AnimatedStatusDot
import com.example.ui.theme.SuperMixedDesign
import com.example.ui.theme.tactilePressScale
import kotlinx.coroutines.delay

/**
 * Top Execution Header Controls:
 * 1) Model Selector Dropdown ("Select model to use in Chat"): Rank #1 CARBON FUSION ENGINE + Frontier Compound Engines + $0.00 models + Frontier Research Models
 * 2) Engine Blueprints Popover trigger
 * 3) Thinking Mode Dropdown: Normal | High | Critical | SUPER EXTREME THINKING
 * 4) Real-time monotonic execution timer ("Running for Xm Ys") & accessible TaskState status dot/pill.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TopIntelligenceControlBar(
    selectedModelId: String,
    thinkingMode: ThinkingMode,
    topRankedModels: List<RankedModelItem>,
    isUnifiedEngineAvailable: Boolean,
    activeFreeProviderCount: Int,
    onSelectModel: (String) -> Unit,
    onSelectThinkingMode: (ThinkingMode) -> Unit,
    isGenerating: Boolean = false,
    thinkingStartedAtMs: Long? = null,
    thinkingCompletedDurationMs: Long? = null,
    taskState: TaskState = TaskState.DRAFT,
    engineRuntimeStatus: EngineRuntimeStatus = EngineRuntimeStatus(),
    carbonFusionStatus: EngineOperationalStatus = EngineOperationalStatus.READY,
    carbonFusionStatusDetail: String = "",
    frontierAccessMatrices: List<ModelAccessVerificationMatrix> = emptyList(),
    activeFusedModelNames: List<String> = emptyList(),
    onOpenEngineBlueprints: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    providerKeyStatusLookup: ((com.example.models.HostingProvider) -> String)? = null,
    ownerModels: List<OwnerModelDefinition> = emptyList(),
    onOpenOwnerVault: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val tokens = SuperMixedDesign.tokens
    val timerRunning = isGenerating && thinkingStartedAtMs != null && TaskStateMachine.isActiveTimerRunning(taskState)
    var liveNowMs by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(timerRunning, thinkingStartedAtMs) {
        if (timerRunning) {
            while (true) {
                liveNowMs = SystemClock.elapsedRealtime()
                delay(1_000L)
            }
        }
    }

    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(tokens.spacing.sm, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        ModelSelectorDropdownPill(
            selectedModelId = selectedModelId,
            topRankedModels = topRankedModels,
            isUnifiedEngineAvailable = isUnifiedEngineAvailable,
            activeFreeProviderCount = activeFreeProviderCount,
            engineRuntimeStatus = engineRuntimeStatus,
            carbonFusionStatus = carbonFusionStatus,
            carbonFusionStatusDetail = carbonFusionStatusDetail,
            frontierAccessMatrices = frontierAccessMatrices,
            onSelectModel = onSelectModel,
            onOpenSettings = onOpenSettings,
            providerKeyStatusLookup = providerKeyStatusLookup,
            ownerModels = ownerModels,
            onOpenOwnerVault = onOpenOwnerVault
        )

        if (onOpenEngineBlueprints != null) {
            Surface(
                color = tokens.colors.elevatedBackground,
                shape = RoundedCornerShape(tokens.radii.pill),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .tactilePressScale()
                    .clip(RoundedCornerShape(tokens.radii.pill))
                    .border(1.dp, tokens.colors.border, RoundedCornerShape(tokens.radii.pill))
                    .clickable(onClick = onOpenEngineBlueprints)
                    .testTag("engine_blueprints_button")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Tune,
                        contentDescription = "Engine Blueprints and Controls",
                        tint = tokens.colors.primaryAccent,
                        modifier = Modifier.size(tokens.icons.sm)
                    )
                    Text(
                        text = "Blueprints",
                        style = MaterialTheme.typography.labelLarge,
                        color = tokens.colors.primaryText
                    )
                }
            }
        }

        ThinkingModeDropdownPill(
            thinkingMode = thinkingMode,
            onSelectThinkingMode = onSelectThinkingMode
        )

        if (FrontierEngineCatalog.isCompoundEngineId(selectedModelId) && activeFusedModelNames.isNotEmpty()) {
            TopFusedModelsDropdownPill(fusedModelNames = activeFusedModelNames)
        }

        if (isGenerating && thinkingStartedAtMs != null) {
            val elapsedMs = if (TaskStateMachine.isActiveTimerRunning(taskState)) {
                (liveNowMs - thinkingStartedAtMs).coerceAtLeast(0L)
            } else {
                (thinkingCompletedDurationMs ?: (liveNowMs - thinkingStartedAtMs)).coerceAtLeast(0L)
            }
            val timerText = when (taskState) {
                TaskState.QUEUED -> "Queued (${formatElapsedDuration(elapsedMs)})"
                TaskState.WAITING_FOR_QUOTA_RESET -> "Rate Limited (${formatElapsedDuration(elapsedMs)})"
                TaskState.WAITING_FOR_AUTHORIZATION -> "Authorization Required (${formatElapsedDuration(elapsedMs)})"
                TaskState.WAITING_FOR_BUDGET_APPROVAL -> "Budget Approval Required (${formatElapsedDuration(elapsedMs)})"
                TaskState.WAITING_FOR_USER -> "Waiting (${formatElapsedDuration(elapsedMs)})"
                else -> "Running for ${formatElapsedDuration(elapsedMs)}"
            }
            val dotColor = taskStateStatusColor(taskState)
            val isActivelyRunning = taskState != TaskState.QUEUED && TaskStateMachine.isActiveTimerRunning(taskState)
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(tokens.radii.pill),
                modifier = Modifier
                    .border(1.dp, dotColor.copy(alpha = 0.4f), RoundedCornerShape(tokens.radii.pill))
                    .semantics { contentDescription = "Execution state ${accessibleTaskStateLabel(taskState)}: $timerText" }
                    .testTag("active_running_timer_pill")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    AnimatedStatusDot(
                        color = dotColor,
                        isPulsing = isActivelyRunning,
                        accessibilityLabel = accessibleTaskStateLabel(taskState)
                    )
                    Icon(
                        imageVector = Icons.Outlined.Timer,
                        contentDescription = null,
                        tint = tokens.colors.primaryAccent,
                        modifier = Modifier.size(tokens.icons.xs)
                    )
                    Text(
                        text = timerText,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        } else if (taskState != TaskState.DRAFT) {
            val statusDotColor = taskStateStatusColor(taskState)
            val statusLabel = accessibleTaskStateLabel(taskState)
            Surface(
                color = tokens.colors.elevatedBackground,
                shape = RoundedCornerShape(tokens.radii.pill),
                modifier = Modifier
                    .border(1.dp, tokens.colors.border, RoundedCornerShape(tokens.radii.pill))
                    .semantics { contentDescription = "Task status: $statusLabel" }
                    .testTag("task_state_pill")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    AnimatedStatusDot(
                        color = statusDotColor,
                        isPulsing = false,
                        accessibilityLabel = statusLabel
                    )
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.colors.secondaryText
                    )
                }
            }
        }
    }
}

@Composable
fun taskStateStatusColor(state: TaskState): Color {
    val tokens = SuperMixedDesign.tokens
    return when (state) {
        TaskState.COMPLETED -> tokens.colors.success
        TaskState.WAITING_FOR_QUOTA_RESET,
        TaskState.WAITING_FOR_AUTHORIZATION,
        TaskState.WAITING_FOR_BUDGET_APPROVAL,
        TaskState.WAITING_FOR_USER,
        TaskState.PARTIALLY_COMPLETED -> tokens.colors.warning
        TaskState.FAILED,
        TaskState.CANCELLED -> tokens.colors.error
        TaskState.QUEUED -> tokens.colors.secondaryText
        else -> tokens.colors.primaryAccent
    }
}

@Composable
fun operationalStatusColor(status: EngineOperationalStatus): Color {
    val tokens = SuperMixedDesign.tokens
    return when (status) {
        EngineOperationalStatus.READY -> tokens.colors.success
        EngineOperationalStatus.RUNNING,
        EngineOperationalStatus.TESTING -> tokens.colors.primaryAccent
        EngineOperationalStatus.LIMITED,
        EngineOperationalStatus.PARTIALLY_AVAILABLE -> tokens.colors.warning
        EngineOperationalStatus.NOT_CONFIGURED -> tokens.colors.secondaryText
        EngineOperationalStatus.UNAUTHORIZED,
        EngineOperationalStatus.ACCESS_RESTRICTED,
        EngineOperationalStatus.UNAVAILABLE,
        EngineOperationalStatus.FAILED,
        EngineOperationalStatus.ERROR -> tokens.colors.error
    }
}

fun accessibleTaskStateLabel(state: TaskState): String = when (state) {
    TaskState.WAITING_FOR_QUOTA_RESET -> "Rate Limited"
    else -> state.displayName
}

@Composable
fun ModelSelectorDropdownPill(
    selectedModelId: String,
    topRankedModels: List<RankedModelItem>,
    isUnifiedEngineAvailable: Boolean,
    activeFreeProviderCount: Int,
    onSelectModel: (String) -> Unit,
    engineRuntimeStatus: EngineRuntimeStatus = EngineRuntimeStatus(),
    carbonFusionStatus: EngineOperationalStatus = EngineOperationalStatus.READY,
    carbonFusionStatusDetail: String = "",
    frontierAccessMatrices: List<ModelAccessVerificationMatrix> = emptyList(),
    isOmniAutoSelected: Boolean = false,
    unifiedEngines: List<UnifiedEngineRegistryEntry> = emptyList(),
    onSelectTriCoreEngine: ((CarbonEngineType) -> Unit)? = null,
    showTriCoreEngines: Boolean = false,
    onOpenSettings: (() -> Unit)? = null,
    providerKeyStatusLookup: ((com.example.models.HostingProvider) -> String)? = null,
    ownerModels: List<OwnerModelDefinition> = emptyList(),
    onOpenOwnerVault: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val tokens = SuperMixedDesign.tokens
    var expanded by remember { mutableStateOf(false) }
    val menuScrollState = rememberScrollState()
    LaunchedEffect(expanded) {
        if (expanded) {
            menuScrollState.scrollTo(0)
        }
    }

    val commercialDescriptors = remember { CarbonFusionResearchRegistry.buildCommercialFrontierDescriptors() }
    val selectedCommercial = commercialDescriptors.find { it.internalId == selectedModelId }
    val selectedCustomOwner = ownerModels.find { !it.isBuiltIn && it.id == selectedModelId }
    val selectedLabel = when {
        isOmniAutoSelected && onSelectTriCoreEngine != null -> CarbonEngineType.OMNI_AUTO.displayName
        selectedCustomOwner != null -> selectedCustomOwner.displayName
        FrontierEngineCatalog.isCompoundEngineId(selectedModelId) -> FrontierEngineCatalog.displayLabelFor(selectedModelId)
        selectedCommercial != null -> selectedCommercial.modelName
        else -> topRankedModels.find { it.model.internalId == selectedModelId }?.model?.modelName ?: selectedModelId
    }

    val pillDotColor = when {
        selectedCommercial != null -> {
            val status = frontierAccessMatrices
                .find { it.modelId == selectedCommercial.officialModelId }
                ?.operationalStatus
                ?: EngineOperationalStatus.NOT_CONFIGURED
            operationalStatusColor(status)
        }
        isUnifiedEngineAvailable -> operationalStatusColor(carbonFusionStatus)
        else -> tokens.colors.error
    }

    val pillStatusAccessibility = when {
        selectedCommercial != null -> {
            frontierAccessMatrices.find { it.modelId == selectedCommercial.officialModelId }?.operationalStatus?.label
                ?: EngineOperationalStatus.NOT_CONFIGURED.label
        }
        else -> carbonFusionStatus.label
    }

    Box(modifier = modifier) {
        Surface(
            color = tokens.colors.surfaceBackground,
            shape = RoundedCornerShape(tokens.radii.pill),
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .tactilePressScale()
                .clip(RoundedCornerShape(tokens.radii.pill))
                .border(1.dp, tokens.colors.border, RoundedCornerShape(tokens.radii.pill))
                .clickable { expanded = true }
                .testTag("model_selector_pill")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                AnimatedStatusDot(
                    color = pillDotColor,
                    isPulsing = carbonFusionStatus == EngineOperationalStatus.RUNNING,
                    accessibilityLabel = pillStatusAccessibility
                )
                Icon(
                    imageVector = Icons.Filled.AutoAwesome,
                    contentDescription = null,
                    tint = tokens.colors.primaryAccent,
                    modifier = Modifier.size(tokens.icons.sm)
                )
                Text(
                    text = selectedLabel,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = tokens.colors.primaryText,
                    modifier = Modifier.widthIn(max = 300.dp)
                )
                Icon(
                    imageVector = Icons.Outlined.KeyboardArrowDown,
                    contentDescription = "Select model to use in Chat",
                    tint = tokens.colors.secondaryText,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        @OptIn(ExperimentalComposeUiApi::class)
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            scrollState = menuScrollState,
            offset = DpOffset(0.dp, 6.dp),
            modifier = Modifier
                .semantics { testTagsAsResourceId = true }
                .statusBarsPadding()
                .background(tokens.colors.elevatedBackground)
                .widthIn(min = 320.dp, max = 400.dp)
                .heightIn(max = 520.dp)
        ) {
            DropdownMenuItem(
                enabled = false,
                onClick = { /* intentional-noop: disabled section header */ },
                text = {
                    Text(
                        text = "Select model to use in Chat",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = tokens.colors.primaryAccent
                    )
                }
            )

            if (showTriCoreEngines && onSelectTriCoreEngine != null) {
                DropdownMenuItem(
                    enabled = false,
                    onClick = { /* intentional-noop: disabled section header */ },
                    text = {
                        Text(
                            text = "CARBON FUSION TRI-CORE ENGINES",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = tokens.colors.secondaryAccent
                        )
                    }
                )
                CarbonEngineType.entries.forEach { engine ->
                    val reg = unifiedEngines.firstOrNull { it.engineId == engine }
                    val isEngineSelected = when (engine) {
                        CarbonEngineType.OMNI_AUTO -> isOmniAutoSelected
                        CarbonEngineType.CORE_SUPER_MIXED -> !isOmniAutoSelected && FrontierEngineCatalog.normalizeEngineId(selectedModelId) == FrontierEngineId.SUPER_MIXED
                        CarbonEngineType.IMAGE_LUMINA_APEX_X,
                        CarbonEngineType.VIDEO_CHRONOS_APEX_V -> false
                    }
                    val healthBadge = formatTriCoreEngineBadge(engine, reg)
                    DropdownMenuItem(
                        onClick = {
                            onSelectTriCoreEngine(engine)
                            expanded = false
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.AutoAwesome,
                                contentDescription = null,
                                tint = tokens.colors.primaryAccent
                            )
                        },
                        trailingIcon = {
                            if (isEngineSelected) {
                                Icon(Icons.Outlined.Check, contentDescription = "Selected", tint = tokens.colors.success)
                            }
                        },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = engine.displayName,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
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
                                            text = healthBadge,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = tokens.colors.primaryAccent,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = engine.subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.colors.secondaryText
                                )
                            }
                        },
                        modifier = Modifier.testTag("tricore_option_${engine.testTagSuffix}")
                    )
                }
                HorizontalDivider(color = tokens.colors.divider)
            }

            // SECTION 1 (FIRST): DIRECT BEST FREE API MODELS ($0.00) — Strictly 4 Top Flagships
            DropdownMenuItem(
                enabled = false,
                onClick = { /* intentional-noop: disabled section header */ },
                text = {
                    Text(
                        text = "DIRECT BEST FREE API MODELS ($0.00)",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = tokens.colors.primaryAccent
                    )
                },
                modifier = Modifier.testTag("direct_free_section_header")
            )

            val configuredDirectProviders = remember(topRankedModels) {
                topRankedModels.filter { it.isSelectable }.map { it.model.hostingProvider }.toSet()
            }
            val top4DirectModels = remember(configuredDirectProviders) {
                com.example.orchestration.ModelRegistry().getTop4DirectFreeModels(configuredDirectProviders)
            }

            top4DirectModels.forEachIndexed { index, directModel ->
                val rankedMatch = topRankedModels.find { it.model.internalId == directModel.internalId }
                val isDirectSelectable = rankedMatch?.isSelectable ?: (
                    directModel.hostingProvider == com.example.models.HostingProvider.FIREBASE_AI_LOGIC &&
                        activeFreeProviderCount > 0
                    )
                val isSelected = selectedModelId == directModel.internalId
                val shortBadge = when (directModel.hostingProvider) {
                    com.example.models.HostingProvider.FIREBASE_AI_LOGIC -> "GEMINI"
                    com.example.models.HostingProvider.GROQ -> "GROQ"
                    com.example.models.HostingProvider.OPENROUTER_FREE -> "OPENROUTER"
                    com.example.models.HostingProvider.CEREBRAS -> "CEREBRAS"
                    com.example.models.HostingProvider.NVIDIA_NIM -> "NVIDIA"
                    com.example.models.HostingProvider.MISTRAL_DIRECT -> "MISTRAL"
                    else -> directModel.hostingProvider.id.uppercase()
                }
                val ctxLabel = if (directModel.contextWindow >= 1_000_000) "1M ctx" else "${directModel.contextWindow / 1000}K ctx"
                val keyStatus = if (isDirectSelectable) {
                    "$0.00 Free"
                } else {
                    providerKeyStatusLookup?.invoke(directModel.hostingProvider)?.let { "$it • Tap Settings" }
                        ?: "Tap Settings to configure key"
                }
                DropdownMenuItem(
                    enabled = true,
                    onClick = {
                        expanded = false
                        if (isDirectSelectable || onOpenSettings == null) {
                            onSelectModel(directModel.internalId)
                        } else {
                            onOpenSettings.invoke()
                        }
                    },
                    trailingIcon = {
                        if (isSelected) {
                            Icon(Icons.Outlined.Check, contentDescription = "Selected", tint = tokens.colors.success)
                        }
                    },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "#${index + 1} ${directModel.modelName}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Surface(
                                    color = tokens.colors.surfaceBackground,
                                    shape = RoundedCornerShape(tokens.radii.pill),
                                    modifier = Modifier.border(
                                        1.dp,
                                        (if (isDirectSelectable) tokens.colors.primaryAccent else tokens.colors.warning).copy(alpha = 0.4f),
                                        RoundedCornerShape(tokens.radii.pill)
                                    )
                                ) {
                                    Text(
                                        text = shortBadge,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isDirectSelectable) tokens.colors.primaryAccent else tokens.colors.warning,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                    )
                                }
                            }
                            Text(
                                text = "${directModel.originCompany.displayName} • ${directModel.officialModelId} • $ctxLabel • $keyStatus",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isDirectSelectable) tokens.colors.secondaryText else tokens.colors.warning
                            )
                        }
                    },
                    modifier = Modifier.testTag("model_option_${directModel.internalId}")
                )
            }

            HorizontalDivider(color = tokens.colors.divider)

            // SECTION 2 (LAST): MADE BY THE OWNER • CREATOR — Strictly 6 Elite Owner Models
            DropdownMenuItem(
                enabled = false,
                onClick = { /* intentional-noop: disabled section header */ },
                text = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = "Made by the Owner",
                            tint = tokens.colors.primaryAccent,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "MADE BY THE OWNER • CREATOR",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = tokens.colors.primaryAccent,
                            modifier = Modifier.weight(1f, fill = false)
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
                                text = "OWNER BUILT",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = tokens.colors.primaryAccent,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                            )
                        }
                    }
                },
                modifier = Modifier.testTag("owner_section_header")
            )

            val normalizedSelected = FrontierEngineCatalog.normalizeEngineId(selectedModelId)
            val visibleCompoundEngines = FrontierEngineCatalog.allTopFormulaAndFusionEngines
            visibleCompoundEngines.forEach { engineDesc ->
                val isSelected = FrontierEngineCatalog.isCompoundEngineId(selectedModelId) &&
                    normalizedSelected == engineDesc.id
                val tierLabel = FrontierEngineCatalog.liveTierLabelForEngine(engineDesc.id, engineRuntimeStatus)
                val tierBadgeText = when (tierLabel) {
                    com.example.fusion.EngineTierMode.PAID_FRONTIER.label -> "LIVE PAID API"
                    com.example.fusion.EngineTierMode.HYBRID.label -> "HYBRID"
                    else -> "FREE POOL ACTIVE"
                }
                val isSuperMixedEntry = engineDesc.id == FrontierEngineId.SUPER_MIXED
                val optionTag = if (isSuperMixedEntry) {
                    "model_option_super_mixed"
                } else {
                    "model_option_${engineDesc.id.replace('-', '_')}"
                }
                val titleText = if (isSuperMixedEntry) {
                    engineDesc.displayName
                } else {
                    "#${engineDesc.rank} ${engineDesc.displayName}"
                }
                val badgeColor = when (tierBadgeText) {
                    "LIVE PAID API" -> tokens.colors.primaryAccent
                    "HYBRID" -> tokens.colors.secondaryAccent
                    else -> if (isUnifiedEngineAvailable) tokens.colors.success else tokens.colors.warning
                }
                val subtitleText = when {
                    isUnifiedEngineAvailable -> "${engineDesc.scoreBadge} • ${engineDesc.subLabel}"
                    else -> "Unavailable (cooling down — auto-recovers on reset)"
                }
                DropdownMenuItem(
                    enabled = true,
                    onClick = {
                        onSelectModel(engineDesc.id)
                        expanded = false
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = null,
                            tint = tokens.colors.primaryAccent
                        )
                    },
                    trailingIcon = {
                        if (isSelected) {
                            Icon(Icons.Outlined.Check, contentDescription = "Selected", tint = tokens.colors.success)
                        }
                    },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = titleText,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (isSuperMixedEntry) {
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
                                            text = "SUPER FUSION",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = tokens.colors.primaryAccent,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                                Surface(
                                    color = tokens.colors.surfaceBackground,
                                    shape = RoundedCornerShape(tokens.radii.pill),
                                    modifier = Modifier
                                        .border(
                                            1.dp,
                                            badgeColor.copy(alpha = 0.45f),
                                            RoundedCornerShape(tokens.radii.pill)
                                        )
                                        .let { mod ->
                                            if (isSuperMixedEntry) mod.testTag("carbon_fusion_status_badge") else mod
                                        }
                                ) {
                                    Text(
                                        text = tierBadgeText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = badgeColor,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                    )
                                }
                            }
                            Text(
                                text = subtitleText,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isSuperMixedEntry || isUnifiedEngineAvailable) {
                                    tokens.colors.secondaryText
                                } else {
                                    tokens.colors.error
                                }
                            )
                            if (isSuperMixedEntry && !isUnifiedEngineAvailable && carbonFusionStatusDetail.isNotBlank()) {
                                Text(
                                    text = carbonFusionStatusDetail,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.colors.error
                                )
                            }
                        }
                    },
                    modifier = Modifier.testTag(optionTag)
                )
            }

            val customVaultModels = ownerModels.filterNot { it.isBuiltIn }
            customVaultModels.forEach { customModel ->
                val isSelected = selectedModelId == customModel.id
                DropdownMenuItem(
                    enabled = isUnifiedEngineAvailable,
                    onClick = {
                        onSelectModel(customModel.id)
                        expanded = false
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = null,
                            tint = tokens.colors.primaryAccent
                        )
                    },
                    trailingIcon = {
                        if (isSelected) {
                            Icon(Icons.Outlined.Check, contentDescription = "Selected", tint = tokens.colors.success)
                        }
                    },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = customModel.displayName,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Surface(
                                    color = tokens.colors.surfaceBackground,
                                    shape = RoundedCornerShape(tokens.radii.pill),
                                    modifier = Modifier.border(
                                        1.dp,
                                        tokens.colors.success.copy(alpha = 0.45f),
                                        RoundedCornerShape(tokens.radii.pill)
                                    )
                                ) {
                                    Text(
                                        text = "FREE POOL ACTIVE",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = tokens.colors.success,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                    )
                                }
                            }
                            Text(
                                text = "${customModel.scoreBadge} • ${customModel.systemDirective.take(72)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = tokens.colors.secondaryText,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    modifier = Modifier.testTag("model_option_${customModel.id.replace('-', '_')}")
                )
            }

            if (onOpenOwnerVault != null || onOpenSettings != null) {
                DropdownMenuItem(
                    onClick = {
                        expanded = false
                        (onOpenOwnerVault ?: onOpenSettings)?.invoke()
                    },
                    text = {
                        Text(
                            text = "Owner Models & Backup Vault (.json) • Manage / Restore",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.colors.primaryAccent
                        )
                    },
                    modifier = Modifier.testTag("owner_vault_dropdown_footer")
                )
            }

            // Secondary models stay in ModelRegistry as the Silent Background Failover Pool.

            val authorizedCommercial = commercialDescriptors.filter { desc ->
                val accessMatrix = frontierAccessMatrices.find { it.modelId == desc.officialModelId }
                val opStatus = accessMatrix?.operationalStatus ?: EngineOperationalStatus.NOT_CONFIGURED
                opStatus == EngineOperationalStatus.READY ||
                    opStatus == EngineOperationalStatus.LIMITED ||
                    opStatus == EngineOperationalStatus.PARTIALLY_AVAILABLE
            }

            if (authorizedCommercial.isNotEmpty()) {
                HorizontalDivider(color = tokens.colors.divider)

                DropdownMenuItem(
                    enabled = false,
                    onClick = { /* intentional-noop: disabled section header */ },
                    text = {
                        Text(
                            text = "FRONTIER RESEARCH MODELS (AUTHORIZED)",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = tokens.colors.primaryAccent
                        )
                    }
                )

                authorizedCommercial.forEach { desc ->
                    val isSelected = selectedModelId == desc.internalId
                    val accessMatrix = frontierAccessMatrices.find { it.modelId == desc.officialModelId }
                    val opStatus = accessMatrix?.operationalStatus ?: EngineOperationalStatus.NOT_CONFIGURED
                    val statusColor = operationalStatusColor(opStatus)
                    DropdownMenuItem(
                        enabled = true,
                        onClick = {
                            onSelectModel(desc.internalId)
                            expanded = false
                        },
                        trailingIcon = {
                            if (isSelected) {
                                Icon(Icons.Outlined.Check, contentDescription = "Selected", tint = tokens.colors.success)
                            }
                        },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = desc.modelName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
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
                                            text = opStatus.label,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = statusColor,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = "${desc.originCompany.displayName} • ${desc.hostingProvider.displayName} • ${desc.contextWindow / 1000}K ctx",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.colors.secondaryText
                                )
                            }
                        },
                        modifier = Modifier.testTag("model_option_${desc.internalId}")
                    )
                }
            }
        }
    }
}

@Composable
fun ThinkingModeDropdownPill(
    thinkingMode: ThinkingMode,
    onSelectThinkingMode: (ThinkingMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = SuperMixedDesign.tokens
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        Surface(
            color = tokens.colors.elevatedBackground,
            shape = RoundedCornerShape(tokens.radii.pill),
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .tactilePressScale()
                .clip(RoundedCornerShape(tokens.radii.pill))
                .border(1.dp, tokens.colors.primaryAccent.copy(alpha = 0.45f), RoundedCornerShape(tokens.radii.pill))
                .clickable { expanded = true }
                .testTag("thinking_mode_selector")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Psychology,
                    contentDescription = null,
                    tint = tokens.colors.primaryAccent,
                    modifier = Modifier.size(tokens.icons.sm)
                )
                Text(
                    text = thinkingMode.displayName,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = tokens.colors.primaryText
                )
                Icon(
                    imageVector = Icons.Outlined.KeyboardArrowDown,
                    contentDescription = "Select thinking mode",
                    tint = tokens.colors.secondaryText,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        @OptIn(ExperimentalComposeUiApi::class)
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            offset = DpOffset(0.dp, 6.dp),
            modifier = Modifier
                .semantics { testTagsAsResourceId = true }
                .background(tokens.colors.elevatedBackground)
        ) {
            ThinkingModeManager.allModes().forEach { mode ->
                val isSelected = mode == thinkingMode
                DropdownMenuItem(
                    onClick = {
                        onSelectThinkingMode(mode)
                        expanded = false
                    },
                    trailingIcon = {
                        if (isSelected) {
                            Icon(Icons.Outlined.Check, contentDescription = "Selected", tint = tokens.colors.success)
                        }
                    },
                    text = {
                        Column {
                            Text(
                                text = mode.displayName,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = ThinkingModeManager.badgeSummary(mode),
                                style = MaterialTheme.typography.labelSmall,
                                color = tokens.colors.secondaryText
                            )
                        }
                    },
                    modifier = Modifier.testTag("thinking_option_${mode.name.lowercase()}")
                )
            }
        }
    }
}

@Composable
private fun TopFusedModelsDropdownPill(
    fusedModelNames: List<String>,
    modifier: Modifier = Modifier
) {
    val tokens = SuperMixedDesign.tokens
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        Surface(
            color = tokens.colors.elevatedBackground,
            shape = RoundedCornerShape(tokens.radii.pill),
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .tactilePressScale()
                .clip(RoundedCornerShape(tokens.radii.pill))
                .border(1.dp, tokens.colors.primaryAccent.copy(alpha = 0.4f), RoundedCornerShape(tokens.radii.pill))
                .clickable { expanded = true }
                .testTag("top_fused_models_chip")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "Fused Models (${fusedModelNames.size})",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.colors.primaryAccent,
                    maxLines = 1
                )
                Icon(
                    imageVector = Icons.Outlined.KeyboardArrowDown,
                    contentDescription = "Show fused free models",
                    tint = tokens.colors.secondaryText,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        @OptIn(ExperimentalComposeUiApi::class)
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            offset = DpOffset(0.dp, 6.dp),
            modifier = Modifier
                .semantics { testTagsAsResourceId = true }
                .background(tokens.colors.elevatedBackground)
                .widthIn(min = 260.dp, max = 360.dp)
                .heightIn(max = 360.dp)
                .testTag("top_fused_models_dropdown")
        ) {
            DropdownMenuItem(
                enabled = false,
                onClick = { /* intentional-noop: disabled section header */ },
                text = {
                    Text(
                        text = "Active Free Models in SUPER MIXED (${fusedModelNames.size})",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = tokens.colors.primaryAccent
                    )
                }
            )
            HorizontalDivider(color = tokens.colors.divider)
            fusedModelNames.forEach { modelName ->
                DropdownMenuItem(
                    onClick = { expanded = false },
                    text = {
                        Text(
                            text = modelName,
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.colors.primaryText,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
            }
        }
    }
}

@Composable
fun UnifiedModelSelectorPill(
    activeFreeProviderCount: Int,
    modifier: Modifier = Modifier
) {
    TopIntelligenceControlBar(
        selectedModelId = IntelligentRouter.SUPER_MIXED_ENGINE_ID,
        thinkingMode = ThinkingMode.CRITICAL,
        topRankedModels = emptyList(),
        isUnifiedEngineAvailable = activeFreeProviderCount > 0,
        activeFreeProviderCount = activeFreeProviderCount,
        onSelectModel = {},
        onSelectThinkingMode = {},
        modifier = modifier
    )
}
