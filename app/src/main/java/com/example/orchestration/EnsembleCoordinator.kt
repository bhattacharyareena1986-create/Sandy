package com.example.orchestration

import android.graphics.Bitmap
import android.os.SystemClock
import com.example.audit.APIRequestInspector
import com.example.data.models.ActivityEventItem
import com.example.data.models.ActivityEventKind
import com.example.data.models.ExecutionStepItem
import com.example.data.models.FusedModelParticipant
import com.example.data.models.FusedModelRunStatus
import com.example.data.models.PipelineEvent
import com.example.data.models.PowerStop
import com.example.data.models.ProviderCallTrace
import com.example.data.models.ProviderId
import com.example.data.models.ResearchSummary
import com.example.data.models.StepStatus
import com.example.data.models.SuperMixExecutionState
import com.example.data.models.SuperMixStage
import com.example.data.models.TargetFramework
import com.example.data.models.TaskCategory
import com.example.data.models.TaskState
import com.example.data.models.TaskStateMachine
import com.example.data.models.ThinkingMode
import com.example.fusion.CarbonFusionResearchRegistry
import com.example.fusion.ContextManagementEngine
import com.example.fusion.CostAuthorizationDecision
import com.example.fusion.CostGovernanceManager
import com.example.fusion.FrontierEngineCatalog
import com.example.fusion.FrontierEngineId
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.models.ModelMetadata
import com.example.models.RoutingPlan
import com.example.models.TaskComplexity
import com.example.providers.ChatTurn
import com.example.providers.ProviderException
import com.example.providers.ProviderManager
import com.example.providers.ProviderRequest
import com.example.providers.ProviderStreamEvent
import com.example.quota.ModelCooldownRegistry
import com.example.quota.QuotaRecoveryManager
import com.example.research.SuperMixedResearchEngine
import com.example.thinking.NativeThinkingAdapter
import com.example.workspace.FrameworkTemplateRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Coordinates multi-stage Mixture-of-Agents (MoA) pipelines across all 4 ThinkingModes x 3 PowerStops:
 * 1) Understand, Inspect & Plan (+ optional $0.00 live research & secret redaction)
 * 2) True Parallel Proposer Fan-Out across ALL active healthy $0.00 models via supervisorScope
 * 3) Critical & Adversarial Red-Team Verification (honestly marked SKIPPED/BLOCKED if not executed)
 * 4) Layer-2 Master Aggregator Synthesis, Cost Recording & Framework File Verification
 */
class EnsembleCoordinator(
    private val providerManager: ProviderManager,
    private val modelRegistry: ModelRegistry,
    private val quotaManager: QuotaManager,
    private val researchEngine: SuperMixedResearchEngine? = null,
    private val requestInspector: APIRequestInspector? = null,
    private val quotaRecoveryManager: QuotaRecoveryManager? = null,
    private val modelCooldownRegistry: ModelCooldownRegistry? = null,
    private val costGovernanceManager: CostGovernanceManager? = null,
    private val contextEngine: ContextManagementEngine = ContextManagementEngine(),
    private val activeModelHealthManager: ActiveModelHealthManager? = null
) {
    private val _executionState = MutableStateFlow(SuperMixExecutionState())
    val executionState: StateFlow<SuperMixExecutionState> = _executionState.asStateFlow()

    fun releaseTransientBuffers() {
        if (!_executionState.value.isRunning) {
            _executionState.value = SuperMixExecutionState()
        }
    }

    fun execute(
        prompt: String,
        history: List<ChatTurn>,
        imageBitmap: Bitmap?,
        plan: RoutingPlan,
        languageInstruction: String?,
        thinkingMode: ThinkingMode = ThinkingMode.NORMAL,
        powerStop: PowerStop = PowerStop.DEFAULT,
        targetFramework: TargetFramework = TargetFramework.WEB_APP_GAME,
        workspaceFileCount: Int = 0,
        selectedEngineLabel: String = "CARBON FUSION ENGINE",
        extraSystemDirective: String? = null,
        redactionsApplied: Int = 0,
        engineOverrides: com.example.fusion.EngineControlOverrides = com.example.fusion.EngineControlOverrides(),
        selectedModelId: String = IntelligentRouter.SUPER_MIXED_ENGINE_ID,
        studioControls: com.example.providers.StudioRequestControls = com.example.providers.StudioRequestControls()
    ): Flow<PipelineEvent> = channelFlow {
        val startElapsedMs = monotonicNowMs()
        val traces = mutableListOf<ProviderCallTrace>()
        val traceMutex = Mutex()
        val stepsMap = linkedMapOf<String, ExecutionStepItem>()
        val activityEvents = mutableListOf<ActivityEventItem>()
        var taskState = TaskState.QUEUED

        val isSuperMixedSelected = FrontierEngineCatalog.normalizeEngineId(selectedModelId) == FrontierEngineId.SUPER_MIXED ||
            selectedModelId == IntelligentRouter.SUPER_MIXED_ENGINE_ID
        val isCompoundExecution = FrontierEngineCatalog.isCompoundEngineId(selectedModelId) &&
            (plan.ensembleMode == "MULTI_PROVIDER_MOA" || plan.ensembleMode == "INTERNAL_3PASS_MOA" || plan.collaborators.size >= 2)
        val bannerEngineName = when {
            isSuperMixedSelected -> "SUPER MIXED MULTI MODEL"
            isCompoundExecution -> FrontierEngineCatalog.displayLabelFor(selectedModelId)
            else -> plan.primaryModel?.modelName ?: "SUPER MIXED MULTI MODEL"
        }
        val participantMap = linkedMapOf<String, FusedModelParticipant>().apply {
            val initialPool = if (plan.collaborators.isNotEmpty()) plan.collaborators else listOfNotNull(plan.primaryModel)
            val healthMap = quotaManager.healthSnapshots.value
            val nowMs = System.currentTimeMillis()
            initialPool.forEach { model ->
                val coolingDown = modelCooldownRegistry?.isCoolingDown(model.internalId, nowMs) == true ||
                    (healthMap[model.hostingProvider]?.cooldownUntilEpochMs ?: 0L) > nowMs ||
                    model.availabilityStatus != ModelAvailabilityStatus.FREE_API_AVAILABLE
                put(
                    model.internalId,
                    FusedModelParticipant(
                        internalId = model.internalId,
                        modelName = model.modelName,
                        officialModelId = model.officialModelId,
                        providerDisplayName = model.hostingProvider.displayName,
                        providerShortBadge = shortProviderBadge(model.hostingProvider),
                        status = if (coolingDown) FusedModelRunStatus.SKIPPED else FusedModelRunStatus.ACTIVE,
                        detail = if (coolingDown) "Cooldown" else null
                    )
                )
            }
        }
        val healthyInitialCount = participantMap.values.count { it.status != FusedModelRunStatus.SKIPPED }
        val activePoolCount = healthyInitialCount.coerceAtLeast(1)
        val totalIndexedCount = plan.indexedPoolSize.coerceAtLeast(activePoolCount)
        val poolSummaryText = "$activePoolCount/$totalIndexedCount indexed"
        var currentSuperMixState = SuperMixExecutionState(
            isRunning = true,
            activeEngineName = bannerEngineName,
            fusedModelNames = participantMap.values.filter { it.status != FusedModelRunStatus.SKIPPED }.map { it.modelName },
            participants = participantMap.values.toList(),
            completedProposers = 0,
            totalProposers = activePoolCount,
            currentStage = SuperMixStage.INITIALIZING,
            progressPercent = 5,
            elapsedMillis = 0L,
            remainingStepsSummary = "Preparing $activePoolCount/$totalIndexedCount active free model(s) (${plan.topology.label})",
            topologyLabel = plan.topology.label,
            activePoolSummary = poolSummaryText
        )
        var lastPublishMonotonicMs = 0L
        var hasPublishedFirst = false

        suspend fun publishSuperMixState(nextState: SuperMixExecutionState) {
            val nowMs = monotonicNowMs()
            val stageChanged = !hasPublishedFirst || nextState.currentStage != currentSuperMixState.currentStage
            val terminal = !nextState.isRunning || nextState.progressPercent >= 100
            val timedState = nextState.copy(
                elapsedMillis = (nowMs - startElapsedMs).coerceAtLeast(0L),
                topologyLabel = nextState.topologyLabel.ifBlank { plan.topology.label },
                activePoolSummary = nextState.activePoolSummary.ifBlank { poolSummaryText }
            )
            currentSuperMixState = timedState
            if (!stageChanged && !terminal && (nowMs - lastPublishMonotonicMs) < STATE_THROTTLE_MS) {
                return
            }
            hasPublishedFirst = true
            lastPublishMonotonicMs = nowMs
            _executionState.value = timedState
            send(PipelineEvent.SuperMixProgress(timedState))
        }

        suspend fun transitionTask(next: TaskState, detail: String? = null) {
            taskState = if (TaskStateMachine.canTransition(taskState, next)) {
                TaskStateMachine.transition(taskState, next)
            } else {
                next
            }
            send(PipelineEvent.TaskStateChanged(taskState, detail))
        }

        suspend fun emitStep(stepId: String, label: String, status: StepStatus, detail: String? = null) {
            stepsMap[stepId] = ExecutionStepItem(stepId, label, status, detail)
            send(PipelineEvent.StepUpdate(stepId, label, status, detail))
        }

        suspend fun logActivity(kind: ActivityEventKind, title: String, detail: String? = null) {
            val event = ActivityEventItem(
                id = UUID.randomUUID().toString(),
                timestampMs = System.currentTimeMillis(),
                kind = kind,
                title = title,
                detail = detail
            )
            activityEvents.add(event)
            send(PipelineEvent.ActivityLogged(event))
        }

        send(PipelineEvent.TaskStateChanged(TaskState.QUEUED, "Queued for ${thinkingMode.displayName} • ${powerStop.displayName}"))

        val primary = plan.primaryModel
        val executionMode = FastPathIntentClassifier.classify(prompt, plan.classification)
        val isFastChatExecution = plan.classification.isCasualGreeting || executionMode == ExecutionMode.FAST_CHAT
        val requestTimeoutMs = if (isFastChatExecution) FAST_CHAT_TIMEOUT_MS else timeoutForPowerStop(powerStop)
        val lookedThroughFiles = workspaceFileCount.coerceAtLeast(0)

        if (primary == null) {
            val recoveryMs = plan.earliestRecoveryMs
            if (recoveryMs != null && recoveryMs > 0L) {
                val secs = ((recoveryMs + 999L) / 1000L).coerceAtLeast(1L)
                val msg = plan.rejectionReason
                    ?: "All configured free-tier models are currently cooling down. Earliest retry in ${secs}s."
                publishSuperMixState(
                    currentSuperMixState.copy(
                        isRunning = false,
                        currentStage = SuperMixStage.FAILED,
                        remainingStepsSummary = msg
                    )
                )
                transitionTask(TaskState.WAITING_FOR_QUOTA_RESET, msg)
                logActivity(ActivityEventKind.WARNING, "Waiting for quota reset", msg)
                send(PipelineEvent.AllModelsExhausted(retryInMs = recoveryMs, message = msg))
                send(PipelineEvent.Error(code = "ALL_MODELS_EXHAUSTED", message = msg, recoverable = true))
            } else {
                val errMsg = plan.rejectionReason ?: "No eligible free provider"
                publishSuperMixState(
                    currentSuperMixState.copy(
                        isRunning = false,
                        currentStage = SuperMixStage.FAILED,
                        remainingStepsSummary = errMsg
                    )
                )
                transitionTask(TaskState.FAILED, errMsg)
                send(
                    PipelineEvent.Error(
                        code = "NO_ELIGIBLE_FREE_PROVIDER",
                        message = plan.rejectionReason
                            ?: "No eligible $0.00 free AI provider is currently available.",
                        recoverable = true
                    )
                )
            }
            return@channelFlow
        }

        publishSuperMixState(currentSuperMixState)

        transitionTask(TaskState.INSPECTING, "Classifying task & reading active context")
        transitionTask(TaskState.PREPARING_CONTEXT, "Redacting secrets & budgeting context window")
        val sanitizedContext = contextEngine.prepareContext(prompt = prompt, history = history)
        val totalRedactions = redactionsApplied + sanitizedContext.redactionsApplied
        if (totalRedactions > 0) {
            logActivity(
                ActivityEventKind.WARNING,
                "Secret Redactor scrubbed credentials",
                "Redacted $totalRedactions secret token(s) before outbound dispatch"
            )
        }
        send(PipelineEvent.WorkspaceFileStats(lookedThroughFiles = lookedThroughFiles, editedFiles = 0))
        emitStep(
            "understand_decompose",
            "Understand & Decompose",
            StepStatus.RUNNING,
            "${thinkingMode.displayName} • ${powerStop.displayName}"
        )
        emitStep("parallel_dispatch", "Parallel Specialist Dispatch", StepStatus.PENDING)
        emitStep("critical_red_team", "Critical & Adversarial Red-Team", StepStatus.PENDING)
        emitStep("judge_synthesis_verify", "Final Judge Synthesis & File Verification", StepStatus.PENDING)

        if (lookedThroughFiles > 0) {
            logActivity(
                ActivityEventKind.INSPECTION,
                "Looked through project",
                "$lookedThroughFiles file(s) in active workspace context"
            )
        }

        // Optional $0.00 live research stage (never delay casual greetings or FAST_CHAT)
        var researchSummary: ResearchSummary? = null
        val researchEligible = !isFastChatExecution &&
            researchEngine != null && (
            thinkingMode == ThinkingMode.SUPER_EXTREME ||
                powerStop != PowerStop.DEFAULT ||
                (thinkingMode == ThinkingMode.CRITICAL &&
                    researchEngine.shouldTriggerResearch(prompt, alwaysForExtreme = false))
            )
        if (researchEligible) {
            val alwaysResearch = thinkingMode == ThinkingMode.SUPER_EXTREME || powerStop == PowerStop.MAXIMUM_POWER
            if (researchEngine.shouldTriggerResearch(prompt, alwaysForExtreme = alwaysResearch)) {
                send(
                    PipelineEvent.StageStarted(
                        stage = "RESEARCH",
                        message = "Querying $0.00 public knowledge endpoints (Wikipedia & DuckDuckGo)...",
                        providers = emptyList()
                    )
                )
                researchSummary = researchEngine.gatherResearch(prompt)
                if (researchSummary.performedLiveSearch && researchSummary.citations.isNotEmpty()) {
                    logActivity(
                        ActivityEventKind.INSPECTION,
                        "Read public knowledge sources",
                        "${researchSummary.citations.size} citation(s) retrieved"
                    )
                }
            }
        }

        val researchContext = researchSummary?.let { researchEngine?.formatContextForModels(it) }.orEmpty()
        val effectivePrompt = if (researchContext.isNotBlank()) {
            "$researchContext\n\nUSER PROMPT:\n${sanitizedContext.sanitizedPrompt}"
        } else {
            sanitizedContext.sanitizedPrompt
        }
        val effectiveHistory = sanitizedContext.trimmedHistory
        transitionTask(TaskState.PLANNING, "Preparing ${targetFramework.label} execution plan")
        val isCasual = plan.classification.isCasualGreeting
        val isGeneralFastChat = executionMode == ExecutionMode.FAST_CHAT &&
            targetFramework == TargetFramework.WEB_APP_GAME &&
            plan.classification.category != TaskCategory.APP_BUILDER &&
            plan.classification.category != TaskCategory.PROGRAMMING
        val systemDirective = buildBaseSystemInstruction(
            languageInstruction = languageInstruction,
            thinkingMode = thinkingMode,
            powerStop = powerStop,
            targetFramework = targetFramework,
            extraSystemDirective = extraSystemDirective,
            isCasualGreeting = isCasual,
            isGeneralFastChat = isGeneralFastChat
        )
        logActivity(
            ActivityEventKind.PLANNING,
            "Prepared execution plan",
            "${plan.classification.category.displayName} • ${plan.ensembleMode} • ${targetFramework.label}"
        )
        emitStep("understand_decompose", "Understand & Decompose", StepStatus.DONE, "Task classified & blueprint ready")

        transitionTask(TaskState.IMPLEMENTING, "Running model execution")

        when (plan.ensembleMode) {
            "MULTI_PROVIDER_MOA" -> {
                val totalProposers = plan.collaborators.size.coerceAtLeast(1)
                val activeProviders = plan.collaborators.mapNotNull { it.hostingProvider.providerId }.distinct()
                val completedCounter = AtomicInteger(0)
                emitStep(
                    "parallel_dispatch",
                    "Parallel Specialist Dispatch",
                    StepStatus.RUNNING,
                    "${plan.collaborators.size} healthy model(s) running simultaneously"
                )
                send(
                    PipelineEvent.StageStarted(
                        stage = "ARCHITECT",
                        message = "${thinkingMode.displayName} (${powerStop.displayName}): Launching ${plan.collaborators.size} healthy free models in true parallel...",
                        providers = activeProviders
                    )
                )
                publishSuperMixState(
                    currentSuperMixState.copy(
                        currentStage = SuperMixStage.PARALLEL_THINKING,
                        completedProposers = 0,
                        totalProposers = totalProposers,
                        progressPercent = 10,
                        remainingStepsSummary = "Running $totalProposers/$totalProposers parallel models, then Deep Synthesis & Preview render"
                    )
                )

                val moaHardDeadlineMs = moaHardDeadlineFor(powerStop, thinkingMode)
                val proposerSemaphore = Semaphore(permits = MAX_CONCURRENT_MOA_PROPOSERS)
                val attemptedIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>().apply {
                    plan.collaborators.forEach { add(it.internalId) }
                }
                val candidates = supervisorScope {
                    val resultChannel = Channel<Pair<Int, ModelCandidateResponse?>>(Channel.UNLIMITED)
                    val jobs = plan.collaborators.mapIndexed { idx, model ->
                        async(Dispatchers.IO) {
                            proposerSemaphore.withPermit {
                                val role = if (idx == 0) "ARCHITECT" else "SPECIALIST"
                                val (roleLabel, ownerRoleDirective) = ownerFormulaProposerRole(idx)
                                val proposerSystemInstruction = buildString {
                                    if (systemDirective.isNotBlank()) {
                                        appendLine(systemDirective)
                                    }
                                    append(ownerRoleDirective)
                                }
                                val proposerTimeoutMs = if (model.isStrictlyZeroCost) {
                                    minOf(requestTimeoutMs, FREE_POOL_PROPOSER_TIMEOUT_MS)
                                } else {
                                    requestTimeoutMs
                                }
                                var handledTraceReason: String? = null
                                var candidate: ModelCandidateResponse? = null
                                try {
                                    val outcome = withTimeoutOrNull(minOf(proposerTimeoutMs + 3_000L, moaHardDeadlineMs)) {
                                        var activeModel = model
                                        var res = executeUnaryTrace(
                                            model = activeModel,
                                            stage = role,
                                            roleLabel = roleLabel,
                                            prompt = effectivePrompt,
                                            history = effectiveHistory,
                                            systemInstruction = proposerSystemInstruction,
                                            taskCategory = plan.classification.category.displayName,
                                            thinkingMode = thinkingMode,
                                            powerStop = powerStop,
                                            timeoutMs = proposerTimeoutMs,
                                            selectedEngineLabel = selectedEngineLabel,
                                            remainingHealthyEstimate = (plan.collaborators.size - idx - 1).coerceAtLeast(0),
                                            engineOverrides = engineOverrides,
                                            onTrace = { trace ->
                                                if (trace.status != "SUCCESS") {
                                                    handledTraceReason = trace.status
                                                }
                                                traceMutex.withLock {
                                                    traces.add(trace)
                                                }
                                                send(PipelineEvent.ProviderFinished(trace))
                                                if (trace.status != "SUCCESS") {
                                                    logActivity(
                                                        ActivityEventKind.RETRY,
                                                        "Specialist ${activeModel.modelName} ${trace.status.lowercase()}",
                                                        trace.errorMessage
                                                    )
                                                }
                                            },
                                            onSilentCooldown = { cooldownEvent ->
                                                send(cooldownEvent)
                                            }
                                        )
                                        // Per-model hot-swap on 429/503/404/402 so quorum stays intact across providers
                                        val hotSwapEligible = res == null && (
                                            handledTraceReason?.contains("RATE_LIMITED") == true ||
                                                handledTraceReason?.contains("HTTP_503") == true ||
                                                handledTraceReason?.contains("UNAVAILABLE") == true ||
                                                handledTraceReason?.contains("PAYMENT") == true ||
                                                handledTraceReason?.contains("503") == true
                                            )
                                        if (hotSwapEligible) {
                                            val replacement = activeModelHealthManager?.pickHotSwapReplacement(
                                                failedModel = activeModel,
                                                alreadyAttemptedIds = attemptedIds.toSet(),
                                                configuredProviders = providerManager.getConfiguredProviders()
                                            ) ?: (plan.fallbackChain.firstOrNull { candidateReserve ->
                                                candidateReserve.internalId !in attemptedIds &&
                                                    candidateReserve.hostingProvider == activeModel.hostingProvider
                                            } ?: plan.fallbackChain.firstOrNull { candidateReserve ->
                                                candidateReserve.internalId !in attemptedIds
                                            })
                                            if (replacement != null && attemptedIds.add(replacement.internalId)) {
                                                activeModel = replacement
                                                handledTraceReason = null
                                                res = executeUnaryTrace(
                                                    model = replacement,
                                                    stage = role,
                                                    roleLabel = "$roleLabel (Hot-Swap)",
                                                    prompt = effectivePrompt,
                                                    history = effectiveHistory,
                                                    systemInstruction = proposerSystemInstruction,
                                                    taskCategory = plan.classification.category.displayName,
                                                    thinkingMode = thinkingMode,
                                                    powerStop = powerStop,
                                                    timeoutMs = proposerTimeoutMs,
                                                    selectedEngineLabel = selectedEngineLabel,
                                                    remainingHealthyEstimate = (plan.collaborators.size - idx - 1).coerceAtLeast(0),
                                                    engineOverrides = engineOverrides,
                                                    onTrace = { trace ->
                                                        if (trace.status != "SUCCESS") {
                                                            handledTraceReason = trace.status
                                                        }
                                                        traceMutex.withLock {
                                                            traces.add(trace)
                                                        }
                                                        send(PipelineEvent.ProviderFinished(trace))
                                                    },
                                                    onSilentCooldown = { cooldownEvent ->
                                                        send(cooldownEvent)
                                                    }
                                                )
                                            }
                                        }
                                        val capped = res?.let { r ->
                                            if (r.content.length > MAX_INTERMEDIATE_DRAFT_CHARS) {
                                                r.copy(content = r.content.take(MAX_INTERMEDIATE_DRAFT_CHARS))
                                            } else {
                                                r
                                            }
                                        }
                                        capped to true
                                    }
                                    candidate = if (outcome == null) {
                                        val timeoutTrace = ProviderCallTrace(
                                            stage = role,
                                            roleLabel = roleLabel,
                                            providerId = model.hostingProvider.providerId ?: ProviderId.GEMINI,
                                            originCompany = model.originCompany.displayName,
                                            modelId = model.officialModelId,
                                            status = "TIMEOUT",
                                            latencyMs = proposerTimeoutMs,
                                            estimatedTokens = null,
                                            appliedReasoningConfig = NativeThinkingAdapter.resolveForModel(model, thinkingMode, powerStop).appliedModeLabel,
                                            errorMessage = "Timed out after ${proposerTimeoutMs / 1000}s"
                                        )
                                        traceMutex.withLock {
                                            traces.add(timeoutTrace)
                                        }
                                        send(PipelineEvent.ProviderFinished(timeoutTrace))
                                        null
                                    } else {
                                        outcome.first
                                    }

                                val progressSnapshot = traceMutex.withLock {
                                    val doneNow = completedCounter.incrementAndGet()
                                    val existing = participantMap[model.internalId]
                                    if (existing != null) {
                                        participantMap[model.internalId] = existing.copy(
                                            status = if (candidate != null) FusedModelRunStatus.DONE else FusedModelRunStatus.SKIPPED,
                                            latencyMs = candidate?.latencyMs,
                                            detail = if (candidate != null) {
                                                "Completed (${candidate.latencyMs}ms)"
                                            } else {
                                                val shortReason = when {
                                                    handledTraceReason?.contains("RATE_LIMITED") == true -> "429"
                                                    handledTraceReason?.contains("PAYMENT") == true -> "402"
                                                    handledTraceReason?.contains("UNAVAILABLE") == true -> "404"
                                                    handledTraceReason?.contains("QUEUE") == true -> "500 Queue"
                                                    handledTraceReason?.contains("EMPTY") == true -> "Empty"
                                                    handledTraceReason?.contains("TIMEOUT") == true -> "Timeout"
                                                    else -> handledTraceReason ?: "Unavailable"
                                                }
                                                "Skipped ($shortReason)"
                                            }
                                        )
                                    }
                                    val pct = (10 + (55 * doneNow / totalProposers)).coerceIn(10, 65)
                                    val remaining = (totalProposers - doneNow).coerceAtLeast(0)
                                    val remSummary = if (remaining > 0) {
                                        "Waiting for $remaining/$totalProposers parallel model(s), then Deep Synthesis & Preview render"
                                    } else {
                                        "All $totalProposers parallel models finished; starting Deep Master Synthesis"
                                    }
                                    currentSuperMixState.copy(
                                        fusedModelNames = participantMap.values.map { it.modelName },
                                        participants = participantMap.values.toList(),
                                        completedProposers = doneNow,
                                        totalProposers = totalProposers,
                                        currentStage = SuperMixStage.PARALLEL_THINKING,
                                        progressPercent = pct,
                                        remainingStepsSummary = remSummary
                                    )
                                }
                                publishSuperMixState(progressSnapshot)
                                } finally {
                                    resultChannel.trySend(idx to candidate)
                                }
                            }
                        }
                    }

                    // Settle all parallel proposers within the bounded hard deadline (zero premature quorum cancellation)
                    val moaStartMs = monotonicNowMs()
                    val hardDeadlineMs = moaStartMs + moaHardDeadlineMs
                    val winners = mutableListOf<ModelCandidateResponse>()
                    val settledIndices = mutableSetOf<Int>()

                    while (settledIndices.size < plan.collaborators.size) {
                        val nowMs = monotonicNowMs()
                        if (nowMs >= hardDeadlineMs) break

                        val waitBudgetMs = (hardDeadlineMs - nowMs).coerceAtLeast(1L)
                        val nextItem = withTimeoutOrNull(waitBudgetMs) {
                            resultChannel.receiveCatching().getOrNull()
                        } ?: break

                        settledIndices.add(nextItem.first)
                        nextItem.second?.let { winners.add(it) }
                    }

                    // Cancel only genuinely hung proposers that exceeded dynamic moaHardDeadlineMs
                    if (settledIndices.size < plan.collaborators.size) {
                        val stragglerIndices = (plan.collaborators.indices).filterNot { it in settledIndices }
                        stragglerIndices.forEach { idx -> jobs.getOrNull(idx)?.cancel() }
                        val stragglerSnap = traceMutex.withLock {
                            stragglerIndices.forEach { idx ->
                                val model = plan.collaborators[idx]
                                val existing = participantMap[model.internalId]
                                if (existing != null && existing.status == FusedModelRunStatus.ACTIVE) {
                                    participantMap[model.internalId] = existing.copy(
                                        status = FusedModelRunStatus.SKIPPED,
                                        detail = "Timeout (${moaHardDeadlineMs / 1000}s)"
                                    )
                                }
                                traces.add(
                                    ProviderCallTrace(
                                        stage = if (idx == 0) "ARCHITECT" else "SPECIALIST",
                                        roleLabel = if (idx == 0) "Primary Architect" else "Domain Specialist $idx",
                                        providerId = model.hostingProvider.providerId ?: ProviderId.GEMINI,
                                        originCompany = model.originCompany.displayName,
                                        modelId = model.officialModelId,
                                        status = "TIMEOUT",
                                        latencyMs = (monotonicNowMs() - moaStartMs).coerceAtLeast(1L),
                                        estimatedTokens = null,
                                        appliedReasoningConfig = NativeThinkingAdapter.resolveForModel(model, thinkingMode, powerStop).appliedModeLabel,
                                        errorMessage = "Timed out after ${moaHardDeadlineMs / 1000}s hard deadline"
                                    )
                                )
                            }
                            currentSuperMixState.copy(
                                participants = participantMap.values.toList(),
                                completedProposers = settledIndices.size.coerceAtLeast(winners.size),
                                totalProposers = totalProposers,
                                currentStage = SuperMixStage.PARALLEL_THINKING,
                                progressPercent = 65,
                                remainingStepsSummary = "Settled ${winners.size}/$totalProposers (${moaHardDeadlineMs / 1000}s cap); starting Deep Master Synthesis"
                            )
                        }
                        publishSuperMixState(stragglerSnap)
                    }
                    resultChannel.close()
                    winners.toList()
                }

                if (candidates.isEmpty()) {
                    emitStep(
                        "parallel_dispatch",
                        "Parallel Specialist Dispatch",
                        StepStatus.BLOCKED,
                        "0/${plan.collaborators.size} specialists responded; trying failover chain"
                    )
                    logActivity(
                        ActivityEventKind.WARNING,
                        "Parallel dispatch blocked",
                        "All ${plan.collaborators.size} parallel specialists failed or hit limits"
                    )
                } else {
                    emitStep(
                        "parallel_dispatch",
                        "Parallel Specialist Dispatch",
                        StepStatus.DONE,
                        "${candidates.size}/${plan.collaborators.size} succeeded"
                    )
                }

                val judgeCandidates = if (candidates.size >= 2) {
                    ResponseSynthesizer.filterHighSignalCandidates(candidates)
                } else {
                    candidates
                }

                if (judgeCandidates.size >= 2) {
                    val judge = plan.synthesizerModel ?: primary
                    transitionTask(TaskState.REVIEWING, "Auditing ${judgeCandidates.size} independent outputs")
                    emitStep(
                        "critical_red_team",
                        "Critical & Adversarial Red-Team",
                        StepStatus.RUNNING,
                        "Auditing ${judgeCandidates.size} high-signal outputs"
                    )
                    send(
                        PipelineEvent.StageStarted(
                            stage = "VERIFIER",
                            message = "Auditing ${judgeCandidates.size} responses for contradictions & fusing best logic...",
                            providers = listOfNotNull(judge.hostingProvider.providerId)
                        )
                    )
                    val disagreement = ResponseSynthesizer.analyzeDisagreements(judgeCandidates)
                    val synthesisPrompt = ResponseSynthesizer.buildSynthesisPrompt(
                        originalPrompt = prompt,
                        classification = plan.classification,
                        candidates = judgeCandidates,
                        disagreement = disagreement,
                        researchContext = researchContext,
                        thinkingMode = thinkingMode,
                        powerStop = powerStop,
                        targetFramework = targetFramework
                    )
                    val redTeamDetail = if (disagreement.hasPotentialDisagreement) {
                        "Resolved ${disagreement.notes.size} divergence(s)"
                    } else {
                        "Cross-check passed (${judgeCandidates.size} models)"
                    }
                    emitStep("critical_red_team", "Critical & Adversarial Red-Team", StepStatus.DONE, redTeamDetail)
                    emitStep(
                        "judge_synthesis_verify",
                        "Final Judge Synthesis & File Verification",
                        StepStatus.RUNNING,
                        "Fusing ${judgeCandidates.size} models via ${judge.modelName}"
                    )

                    traceMutex.withLock {
                        val jEntry = participantMap[judge.internalId]
                        if (jEntry != null) {
                            participantMap[judge.internalId] = jEntry.copy(
                                status = FusedModelRunStatus.SYNTHESIZING,
                                detail = "Layer-2 Master Aggregator"
                            )
                        }
                    }
                    publishSuperMixState(
                        currentSuperMixState.copy(
                            participants = participantMap.values.toList(),
                            currentStage = SuperMixStage.DEEP_SYNTHESIS,
                            progressPercent = 66,
                            remainingStepsSummary = "Deep Master Synthesis fusing ${judgeCandidates.size} proposer outputs, then Preview render"
                        )
                    )

                    val judgeChain = (listOf(judge) + plan.fallbackChain.filter { it.internalId != judge.internalId })
                        .filter { modelCooldownRegistry?.isCoolingDown(it.internalId) != true }
                        .ifEmpty { listOf(judge) + plan.fallbackChain }

                    val judgeOk = streamChain(
                        orderedModels = judgeChain,
                        stage = "JUDGE",
                        roleLabel = "Forensic Judge & Master Aggregator",
                        prompt = synthesisPrompt,
                        history = emptyList(),
                        systemInstruction = "Produce one deeply verified, coherent final response. Anchor on agreed facts, resolve contradictions strictly by evidence, incorporate valid unique insights, and NEVER echo internal XML tags or rubric labels (<consistency_validator>, AGREED_FACTS, CONTRADICTIONS, UNIQUE_CONTRIBUTIONS). Never fabricate citations.",
                        imageBitmap = null,
                        plan = plan,
                        ensembleMode = "MULTI_PROVIDER_MOA",
                        thinkingMode = thinkingMode,
                        powerStop = powerStop,
                        targetFramework = targetFramework,
                        lookedThroughFiles = lookedThroughFiles,
                        selectedEngineLabel = selectedEngineLabel,
                        selectedModelId = selectedModelId,
                        researchSummary = researchSummary,
                        priorTraces = traces,
                        startElapsedMs = startElapsedMs,
                        stepsSnapshot = { stepsMap.values.toList() },
                        activitySnapshot = { activityEvents.toList() },
                        onStepUpdate = { id, lbl, st, det -> emitStep(id, lbl, st, det) },
                        onActivity = { k, t, d -> logActivity(k, t, d) },
                        onStateChange = { st, d -> transitionTask(st, d) },
                        emitEvent = { send(it) },
                        onSynthesisStreamProgress = { charsStreamed ->
                            val synthPct = (66 + (charsStreamed / 220)).coerceIn(66, 89)
                            if (synthPct > currentSuperMixState.progressPercent) {
                                publishSuperMixState(
                                    currentSuperMixState.copy(
                                        currentStage = SuperMixStage.DEEP_SYNTHESIS,
                                        progressPercent = synthPct
                                    )
                                )
                            }
                        },
                        onBeforeValidation = {
                            participantMap.keys.toList().forEach { key ->
                                val item = participantMap[key]
                                if (item?.status == FusedModelRunStatus.SYNTHESIZING) {
                                    participantMap[key] = item.copy(status = FusedModelRunStatus.DONE)
                                }
                            }
                            publishSuperMixState(
                                currentSuperMixState.copy(
                                    participants = participantMap.values.toList(),
                                    currentStage = SuperMixStage.EXTRACTING_PREVIEW,
                                    progressPercent = 92,
                                    remainingStepsSummary = "Extracting code artifacts & validating Live Preview"
                                )
                            )
                        },
                        onAfterValidation = { totalMs, resolvedName ->
                            publishSuperMixState(
                                currentSuperMixState.copy(
                                    isRunning = false,
                                    activeEngineName = resolvedName,
                                    participants = participantMap.values.toList(),
                                    currentStage = SuperMixStage.COMPLETED,
                                    progressPercent = 100,
                                    elapsedMillis = totalMs,
                                    remainingStepsSummary = "Completed"
                                )
                            )
                        },
                        engineOverrides = engineOverrides
                    )
                    if (judgeOk) return@channelFlow

                    val survivor = candidates.first()
                    emitStep("judge_synthesis_verify", "Final Judge Synthesis & File Verification", StepStatus.RUNNING, "Validating survivor output")
                    publishSuperMixState(
                        currentSuperMixState.copy(
                            participants = participantMap.values.toList(),
                            currentStage = SuperMixStage.EXTRACTING_PREVIEW,
                            progressPercent = 92,
                            remainingStepsSummary = "Extracting survivor artifacts & validating Live Preview"
                        )
                    )
                    emitCompletedWithValidation(
                        markdown = survivor.content,
                        plan = plan,
                        thinkingMode = thinkingMode,
                        powerStop = powerStop,
                        targetFramework = targetFramework,
                        ensembleMode = "MULTI_PROVIDER_MOA",
                        selectedModelId = selectedModelId,
                        traces = traces,
                        researchSummary = researchSummary,
                        lookedThroughFiles = lookedThroughFiles,
                        startElapsedMs = startElapsedMs,
                        stepsSnapshot = { stepsMap.values.toList() },
                        activitySnapshot = { activityEvents.toList() },
                        onStepUpdate = { id, lbl, st, det -> emitStep(id, lbl, st, det) },
                        onActivity = { k, t, d -> logActivity(k, t, d) },
                        onStateChange = { st, d -> transitionTask(st, d) },
                        emitEvent = { send(it) },
                        onProgressUpdate = { stage, pct, summary ->
                            publishSuperMixState(
                                currentSuperMixState.copy(
                                    isRunning = stage != SuperMixStage.COMPLETED,
                                    participants = participantMap.values.toList(),
                                    currentStage = stage,
                                    progressPercent = pct,
                                    remainingStepsSummary = summary
                                )
                            )
                        }
                    )
                    return@channelFlow
                } else if (judgeCandidates.size == 1) {
                    val survivor = judgeCandidates.first()
                    emitStep(
                        "critical_red_team",
                        "Critical & Adversarial Red-Team",
                        StepStatus.BLOCKED,
                        "Blocked: only 1 high-signal model responded; no independent second-opinion available"
                    )
                    logActivity(
                        ActivityEventKind.WARNING,
                        "Independent red-team skipped/blocked",
                        "Only ${survivor.model.modelName} succeeded cleanly; disclosing single-model result"
                    )
                    emitStep("judge_synthesis_verify", "Final Judge Synthesis & File Verification", StepStatus.RUNNING, "Validating single-model survivor")
                    publishSuperMixState(
                        currentSuperMixState.copy(
                            participants = participantMap.values.toList(),
                            currentStage = SuperMixStage.EXTRACTING_PREVIEW,
                            progressPercent = 92,
                            remainingStepsSummary = "Extracting code artifacts & validating Live Preview"
                        )
                    )
                    emitCompletedWithValidation(
                        markdown = survivor.content,
                        plan = plan,
                        thinkingMode = thinkingMode,
                        powerStop = powerStop,
                        targetFramework = targetFramework,
                        ensembleMode = "SINGLE_FAST_ROUTE",
                        selectedModelId = selectedModelId,
                        traces = traces,
                        researchSummary = researchSummary,
                        lookedThroughFiles = lookedThroughFiles,
                        startElapsedMs = startElapsedMs,
                        stepsSnapshot = { stepsMap.values.toList() },
                        activitySnapshot = { activityEvents.toList() },
                        onStepUpdate = { id, lbl, st, det -> emitStep(id, lbl, st, det) },
                        onActivity = { k, t, d -> logActivity(k, t, d) },
                        onStateChange = { st, d -> transitionTask(st, d) },
                        emitEvent = { send(it) },
                        onProgressUpdate = { stage, pct, summary ->
                            publishSuperMixState(
                                currentSuperMixState.copy(
                                    isRunning = stage != SuperMixStage.COMPLETED,
                                    participants = participantMap.values.toList(),
                                    currentStage = stage,
                                    progressPercent = pct,
                                    remainingStepsSummary = summary
                                )
                            )
                        },
                        partialParticipationNote = "Only ${survivor.model.modelName} completed (other parallel collaborators failed or hit rate limits)."
                    )
                    return@channelFlow
                }
            }

            "INTERNAL_3PASS_MOA" -> {
                val pId = primary.hostingProvider.providerId ?: ProviderId.GEMINI
                emitStep("parallel_dispatch", "Parallel Specialist Dispatch", StepStatus.RUNNING, "Internal Pass 1-2 via ${primary.modelName}")
                send(
                    PipelineEvent.StageStarted(
                        stage = "ARCHITECT",
                        message = "${thinkingMode.displayName} Pass 1/3 (Architect): Structuring blueprint...",
                        providers = listOf(pId)
                    )
                )
                val architectCandidate = executeUnaryTrace(
                    model = primary,
                    stage = "ARCHITECT",
                    roleLabel = "Internal Pass 1 • Architect",
                    prompt = "Decompose the user's request into core requirements, constraints, edge cases, and a clear blueprint.\n\nREQUEST:\n$effectivePrompt",
                    history = effectiveHistory,
                    systemInstruction = systemDirective,
                    taskCategory = plan.classification.category.displayName,
                    thinkingMode = thinkingMode,
                    powerStop = powerStop,
                    timeoutMs = requestTimeoutMs,
                    selectedEngineLabel = selectedEngineLabel,
                    remainingHealthyEstimate = plan.fallbackChain.size,
                    onTrace = { trace ->
                        traces.add(trace)
                        send(PipelineEvent.ProviderFinished(trace))
                    },
                    onSilentCooldown = { send(it) }
                )

                if (architectCandidate != null) {
                    emitStep("parallel_dispatch", "Parallel Specialist Dispatch", StepStatus.DONE, "Architect pass complete")
                    transitionTask(TaskState.REVIEWING, "Internal Pass 2/3 verification")
                    emitStep("critical_red_team", "Critical & Adversarial Red-Team", StepStatus.RUNNING, "Self-critique pass via ${primary.modelName}")
                    send(
                        PipelineEvent.StageStarted(
                            stage = "SPECIALIST",
                            message = "${thinkingMode.displayName} Pass 2/3 (Specialist & Critic): Generating & auditing solution...",
                            providers = listOf(pId)
                        )
                    )
                    val specialistCandidate = executeUnaryTrace(
                        model = primary,
                        stage = "SPECIALIST",
                        roleLabel = "Internal Pass 2 • Specialist & Critic",
                        prompt = "Using the Architect's blueprint, produce a rigorous solution and verify all math, code syntax, and edge cases.\n\nUSER REQUEST:\n$effectivePrompt\n\nARCHITECT BLUEPRINT:\n${architectCandidate.content.take(4000)}",
                        history = emptyList(),
                        systemInstruction = systemDirective,
                        taskCategory = plan.classification.category.displayName,
                        thinkingMode = thinkingMode,
                        powerStop = powerStop,
                        timeoutMs = requestTimeoutMs,
                        selectedEngineLabel = selectedEngineLabel,
                        remainingHealthyEstimate = plan.fallbackChain.size,
                        onTrace = { trace ->
                            traces.add(trace)
                            send(PipelineEvent.ProviderFinished(trace))
                        },
                        onSilentCooldown = { send(it) }
                    )

                    if (specialistCandidate != null) {
                        emitStep("critical_red_team", "Critical & Adversarial Red-Team", StepStatus.DONE, "Internal verification pass passed")
                        emitStep("judge_synthesis_verify", "Final Judge Synthesis & File Verification", StepStatus.RUNNING)
                        send(
                            PipelineEvent.StageStarted(
                                stage = "JUDGE",
                                message = "Pass 3/3 (Forensic Judge): Final verification & streaming...",
                                providers = listOf(pId)
                            )
                        )
                        val judgePrompt = ResponseSynthesizer.buildSynthesisPrompt(
                            originalPrompt = prompt,
                            classification = plan.classification,
                            candidates = listOf(architectCandidate, specialistCandidate),
                            disagreement = ResponseSynthesizer.analyzeDisagreements(listOf(architectCandidate, specialistCandidate)),
                            researchContext = researchContext,
                            thinkingMode = thinkingMode,
                            powerStop = powerStop,
                            targetFramework = targetFramework
                        )
                        val judgeOk = streamChain(
                            orderedModels = listOf(primary) + plan.fallbackChain,
                            stage = "JUDGE",
                            roleLabel = "Internal Pass 3 • Forensic Judge",
                            prompt = judgePrompt,
                            history = emptyList(),
                            systemInstruction = "Produce the final, verified, cleanly formatted answer.",
                            imageBitmap = null,
                            plan = plan,
                            ensembleMode = "INTERNAL_3PASS_MOA",
                            thinkingMode = thinkingMode,
                            powerStop = powerStop,
                            targetFramework = targetFramework,
                            lookedThroughFiles = lookedThroughFiles,
                            selectedEngineLabel = selectedEngineLabel,
                            selectedModelId = selectedModelId,
                            researchSummary = researchSummary,
                            priorTraces = traces,
                            startElapsedMs = startElapsedMs,
                            stepsSnapshot = { stepsMap.values.toList() },
                            activitySnapshot = { activityEvents.toList() },
                            onStepUpdate = { id, lbl, st, det -> emitStep(id, lbl, st, det) },
                            onActivity = { k, t, d -> logActivity(k, t, d) },
                            onStateChange = { st, d -> transitionTask(st, d) },
                            emitEvent = { send(it) },
                            onSynthesisStreamProgress = { chars ->
                                val pct = (66 + (chars / 220)).coerceIn(66, 89)
                                if (pct > currentSuperMixState.progressPercent) {
                                    publishSuperMixState(
                                        currentSuperMixState.copy(
                                            currentStage = SuperMixStage.DEEP_SYNTHESIS,
                                            progressPercent = pct
                                        )
                                    )
                                }
                            },
                            onBeforeValidation = {
                                publishSuperMixState(
                                    currentSuperMixState.copy(
                                        currentStage = SuperMixStage.EXTRACTING_PREVIEW,
                                        progressPercent = 92,
                                        remainingStepsSummary = "Extracting code artifacts & validating Live Preview"
                                    )
                                )
                            },
                            onAfterValidation = { totalMs, resolvedName ->
                                publishSuperMixState(
                                    currentSuperMixState.copy(
                                        isRunning = false,
                                        activeEngineName = resolvedName,
                                        currentStage = SuperMixStage.COMPLETED,
                                        progressPercent = 100,
                                        elapsedMillis = totalMs,
                                        remainingStepsSummary = "Completed"
                                    )
                                )
                            }
                        )
                        if (judgeOk) return@channelFlow
                    } else {
                        emitStep("critical_red_team", "Critical & Adversarial Red-Team", StepStatus.BLOCKED, "Specialist pass failed; falling back")
                    }
                } else {
                    emitStep("parallel_dispatch", "Parallel Specialist Dispatch", StepStatus.BLOCKED, "Architect pass failed; falling back")
                }
            }

            "SEQUENTIAL_RELAY_REPAIR" -> {
                val proposer = plan.collaborators.firstOrNull() ?: primary
                val critic = plan.collaborators.getOrNull(1)
                    ?: plan.fallbackChain.firstOrNull { it.hostingProvider != proposer.hostingProvider }
                    ?: proposer
                val judge = plan.synthesizerModel ?: plan.fallbackChain.firstOrNull { it.internalId != critic.internalId } ?: proposer

                emitStep(
                    "parallel_dispatch",
                    "Relay Pass 1 • Proposer Build",
                    StepStatus.RUNNING,
                    "Building architecture & code via ${proposer.modelName}"
                )
                publishSuperMixState(
                    currentSuperMixState.copy(
                        currentStage = SuperMixStage.PARALLEL_THINKING,
                        completedProposers = 0,
                        totalProposers = 2,
                        progressPercent = 18,
                        remainingStepsSummary = "Relay Pass 1/3: Proposer (${proposer.modelName}) drafting complete solution"
                    )
                )
                val draftCandidate = executeUnaryTrace(
                    model = proposer,
                    stage = "ARCHITECT",
                    roleLabel = "Relay Pass 1 • Proposer (${proposer.modelName})",
                    prompt = effectivePrompt,
                    history = effectiveHistory,
                    systemInstruction = systemDirective,
                    taskCategory = plan.classification.category.displayName,
                    thinkingMode = thinkingMode,
                    powerStop = powerStop,
                    timeoutMs = requestTimeoutMs,
                    selectedEngineLabel = selectedEngineLabel,
                    remainingHealthyEstimate = plan.fallbackChain.size,
                    engineOverrides = engineOverrides,
                    onTrace = { trace ->
                        traceMutex.withLock { traces.add(trace) }
                        send(PipelineEvent.ProviderFinished(trace))
                    },
                    onSilentCooldown = { send(it) }
                )

                if (draftCandidate != null) {
                    emitStep("parallel_dispatch", "Relay Pass 1 • Proposer Build", StepStatus.DONE, "Proposer complete (${draftCandidate.latencyMs}ms)")
                    transitionTask(TaskState.REVIEWING, "Relay Pass 2/3 adversarial critique")
                    emitStep(
                        "critical_red_team",
                        "Relay Pass 2 • Adversarial Critic",
                        StepStatus.RUNNING,
                        "Inspecting bugs/stubs via ${critic.modelName}"
                    )
                    publishSuperMixState(
                        currentSuperMixState.copy(
                            currentStage = SuperMixStage.PARALLEL_THINKING,
                            completedProposers = 1,
                            totalProposers = 2,
                            progressPercent = 48,
                            remainingStepsSummary = "Relay Pass 2/3: Adversarial Critic (${critic.modelName}) auditing draft"
                        )
                    )
                    val criticCandidate = executeUnaryTrace(
                        model = critic,
                        stage = "VERIFIER",
                        roleLabel = "Relay Pass 2 • Adversarial Critic (${critic.modelName})",
                        prompt = "Audit this build draft critically for runtime errors, missing imports, logic bugs, UI responsiveness issues, or incomplete stubs. List exact fixes needed.\n\nUSER PROMPT:\n$effectivePrompt\n\nDRAFT TO CRITIQUE:\n${draftCandidate.content.take(MAX_INTERMEDIATE_DRAFT_CHARS)}",
                        history = emptyList(),
                        systemInstruction = "You are an Adversarial Code & Architecture Critic. Be concise, ruthless, and pinpoint real defects.",
                        taskCategory = plan.classification.category.displayName,
                        thinkingMode = thinkingMode,
                        powerStop = powerStop,
                        timeoutMs = requestTimeoutMs,
                        selectedEngineLabel = selectedEngineLabel,
                        remainingHealthyEstimate = plan.fallbackChain.size,
                        engineOverrides = engineOverrides,
                        onTrace = { trace ->
                            traceMutex.withLock { traces.add(trace) }
                            send(PipelineEvent.ProviderFinished(trace))
                        },
                        onSilentCooldown = { send(it) }
                    )

                    val relayCandidates = listOfNotNull(draftCandidate, criticCandidate)
                    val criticStatus = if (criticCandidate != null) StepStatus.DONE else StepStatus.BLOCKED
                    val criticDetail = if (criticCandidate != null) "Critic audit complete (${criticCandidate.latencyMs}ms)" else "Critic unavailable; proceeding with Proposer draft"
                    emitStep("critical_red_team", "Relay Pass 2 • Adversarial Critic", criticStatus, criticDetail)
                    emitStep("judge_synthesis_verify", "Relay Pass 3 • Repair Synthesis", StepStatus.RUNNING, "Repaired build via ${judge.modelName}")
                    publishSuperMixState(
                        currentSuperMixState.copy(
                            currentStage = SuperMixStage.DEEP_SYNTHESIS,
                            completedProposers = 2,
                            totalProposers = 2,
                            progressPercent = 66,
                            remainingStepsSummary = "Relay Pass 3/3: Repair Synthesis via ${judge.modelName}"
                        )
                    )

                    if (relayCandidates.size >= 2) {
                        val repairPrompt = ResponseSynthesizer.buildSynthesisPrompt(
                            originalPrompt = prompt,
                            classification = plan.classification,
                            candidates = relayCandidates,
                            disagreement = ResponseSynthesizer.analyzeDisagreements(relayCandidates),
                            researchContext = researchContext,
                            thinkingMode = thinkingMode,
                            powerStop = powerStop,
                            targetFramework = targetFramework
                        )
                        val judgeChain = (listOf(judge) + plan.fallbackChain.filter { it.internalId != judge.internalId })
                            .filter { modelCooldownRegistry?.isCoolingDown(it.internalId) != true }
                            .ifEmpty { listOf(judge) + plan.fallbackChain }
                        val repairOk = streamChain(
                            orderedModels = judgeChain,
                            stage = "JUDGE",
                            roleLabel = "Relay Pass 3 • Repair Judge",
                            prompt = repairPrompt,
                            history = emptyList(),
                            systemInstruction = "Produce the final, repaired, zero-stub implementation resolving every flaw identified by the critic.",
                            imageBitmap = null,
                            plan = plan,
                            ensembleMode = "SEQUENTIAL_RELAY_REPAIR",
                            thinkingMode = thinkingMode,
                            powerStop = powerStop,
                            targetFramework = targetFramework,
                            lookedThroughFiles = lookedThroughFiles,
                            selectedEngineLabel = selectedEngineLabel,
                            selectedModelId = selectedModelId,
                            researchSummary = researchSummary,
                            priorTraces = traces,
                            startElapsedMs = startElapsedMs,
                            stepsSnapshot = { stepsMap.values.toList() },
                            activitySnapshot = { activityEvents.toList() },
                            onStepUpdate = { id, lbl, st, det -> emitStep(id, lbl, st, det) },
                            onActivity = { k, t, d -> logActivity(k, t, d) },
                            onStateChange = { st, d -> transitionTask(st, d) },
                            emitEvent = { send(it) },
                            onSynthesisStreamProgress = { chars ->
                                val pct = (66 + (chars / 220)).coerceIn(66, 89)
                                publishSuperMixState(
                                    currentSuperMixState.copy(
                                        currentStage = SuperMixStage.DEEP_SYNTHESIS,
                                        progressPercent = pct
                                    )
                                )
                            },
                            onBeforeValidation = {
                                publishSuperMixState(
                                    currentSuperMixState.copy(
                                        currentStage = SuperMixStage.EXTRACTING_PREVIEW,
                                        progressPercent = 92,
                                        remainingStepsSummary = "Extracting repaired code artifacts & validating Live Preview"
                                    )
                                )
                            },
                            onAfterValidation = { totalMs, resolvedName ->
                                publishSuperMixState(
                                    currentSuperMixState.copy(
                                        isRunning = false,
                                        activeEngineName = resolvedName,
                                        currentStage = SuperMixStage.COMPLETED,
                                        progressPercent = 100,
                                        elapsedMillis = totalMs,
                                        remainingStepsSummary = "Completed"
                                    )
                                )
                            },
                            engineOverrides = engineOverrides
                        )
                        if (repairOk) return@channelFlow
                    }

                    // Graceful single-candidate delivery if critic or judge failover exhausted
                    publishSuperMixState(
                        currentSuperMixState.copy(
                            currentStage = SuperMixStage.EXTRACTING_PREVIEW,
                            progressPercent = 92,
                            remainingStepsSummary = "Extracting proposer code & validating Live Preview"
                        )
                    )
                    emitCompletedWithValidation(
                        markdown = draftCandidate.content,
                        plan = plan,
                        thinkingMode = thinkingMode,
                        powerStop = powerStop,
                        targetFramework = targetFramework,
                        ensembleMode = "SEQUENTIAL_RELAY_REPAIR",
                        selectedModelId = selectedModelId,
                        traces = traces,
                        researchSummary = researchSummary,
                        lookedThroughFiles = lookedThroughFiles,
                        startElapsedMs = startElapsedMs,
                        stepsSnapshot = { stepsMap.values.toList() },
                        activitySnapshot = { activityEvents.toList() },
                        onStepUpdate = { id, lbl, st, det -> emitStep(id, lbl, st, det) },
                        onActivity = { k, t, d -> logActivity(k, t, d) },
                        onStateChange = { st, d -> transitionTask(st, d) },
                        emitEvent = { send(it) }
                    )
                    return@channelFlow
                } else {
                    emitStep("parallel_dispatch", "Relay Pass 1 • Proposer Build", StepStatus.BLOCKED, "Proposer failed; falling back to failover chain")
                }
            }
        }

        // SINGLE_FAST_ROUTE, SINGLE_MODEL_DIRECT, or deterministic failover fallback
        val directStage = if (plan.ensembleMode == "SINGLE_MODEL_DIRECT") "DIRECT" else "SPECIALIST"
        val effectiveEnsembleMode = if (plan.ensembleMode == "SINGLE_MODEL_DIRECT") "SINGLE_MODEL_DIRECT" else "SINGLE_FAST_ROUTE"

        // Mark parallel & red-team as SKIPPED (not DONE!) when running single-model mode unless already set
        if (stepsMap["parallel_dispatch"]?.status == StepStatus.PENDING) {
            emitStep(
                "parallel_dispatch",
                "Parallel Specialist Dispatch",
                StepStatus.SKIPPED,
                "Single-model execution (${primary.modelName})"
            )
        }
        if (stepsMap["critical_red_team"]?.status == StepStatus.PENDING) {
            emitStep(
                "critical_red_team",
                "Critical & Adversarial Red-Team",
                StepStatus.SKIPPED,
                "Skipped (no multi-model red-team required)"
            )
        }
        emitStep("judge_synthesis_verify", "Final Judge Synthesis & File Verification", StepStatus.RUNNING, "Streaming ${primary.modelName}")

        send(
            PipelineEvent.StageStarted(
                stage = directStage,
                message = "Routing via ${primary.modelName} (${thinkingMode.displayName})...",
                providers = listOfNotNull(primary.hostingProvider.providerId)
            )
        )
        publishSuperMixState(
            currentSuperMixState.copy(
                currentStage = SuperMixStage.DEEP_SYNTHESIS,
                progressPercent = 25,
                remainingStepsSummary = "Generating response via ${primary.modelName}"
            )
        )
        val orderedChain = (listOf(primary) + plan.fallbackChain)
            .filter { modelCooldownRegistry?.isCoolingDown(it.internalId) != true }
            .ifEmpty { listOf(primary) + plan.fallbackChain }

        val allowQualityEscalation = plan.topology == ExecutionTopology.FAST_CASCADE &&
            plan.ensembleMode != "SINGLE_MODEL_DIRECT"
        var escalatedFromModel: ModelMetadata? = null
        var escalationReason: String? = null
        var deferredFastText: String? = null

        val ok = streamChain(
            orderedModels = orderedChain,
            stage = directStage,
            roleLabel = if (plan.ensembleMode == "SINGLE_MODEL_DIRECT") "Selected Model Direct" else "Fast Route Specialist",
            prompt = effectivePrompt,
            history = effectiveHistory,
            systemInstruction = systemDirective,
            imageBitmap = imageBitmap,
            plan = plan,
            ensembleMode = effectiveEnsembleMode,
            thinkingMode = thinkingMode,
            powerStop = powerStop,
            targetFramework = targetFramework,
            lookedThroughFiles = lookedThroughFiles,
            selectedEngineLabel = selectedEngineLabel,
            selectedModelId = selectedModelId,
            researchSummary = researchSummary,
            priorTraces = traces,
            startElapsedMs = startElapsedMs,
            stepsSnapshot = { stepsMap.values.toList() },
            activitySnapshot = { activityEvents.toList() },
            onStepUpdate = { id, lbl, st, det -> emitStep(id, lbl, st, det) },
            onActivity = { k, t, d -> logActivity(k, t, d) },
            onStateChange = { st, d -> transitionTask(st, d) },
            emitEvent = { send(it) },
            onSynthesisStreamProgress = { chars ->
                val pct = (25 + (chars / 180)).coerceIn(25, 89)
                if (pct > currentSuperMixState.progressPercent) {
                    publishSuperMixState(
                        currentSuperMixState.copy(
                            currentStage = SuperMixStage.DEEP_SYNTHESIS,
                            progressPercent = pct
                        )
                    )
                }
            },
            onBeforeValidation = {
                publishSuperMixState(
                    currentSuperMixState.copy(
                        currentStage = SuperMixStage.EXTRACTING_PREVIEW,
                        progressPercent = 92,
                        remainingStepsSummary = "Extracting code artifacts & validating Live Preview"
                    )
                )
            },
            onAfterValidation = { totalMs, resolvedName ->
                publishSuperMixState(
                    currentSuperMixState.copy(
                        isRunning = false,
                        activeEngineName = resolvedName,
                        currentStage = SuperMixStage.COMPLETED,
                        progressPercent = 100,
                        elapsedMillis = totalMs,
                        remainingStepsSummary = "Completed"
                    )
                )
            },
            engineOverrides = engineOverrides,
            shouldDeferForEscalation = if (allowQualityEscalation) { m, text ->
                val reason = FastCascadeQualityGate.needsEscalation(prompt, text)
                if (reason != null) {
                    val hasDifferentProvider = orderedChain.any { cand ->
                        cand.internalId != m.internalId &&
                            cand.hostingProvider != m.hostingProvider &&
                            providerManager.getAdapter(cand.hostingProvider)?.isConfigured() == true
                    }
                    if (hasDifferentProvider) {
                        escalatedFromModel = m
                        escalationReason = reason
                        deferredFastText = text
                        true
                    } else {
                        false
                    }
                } else {
                    false
                }
            } else {
                null
            }
        )

        val fastTriggerModel = escalatedFromModel
        if (ok && fastTriggerModel != null && deferredFastText != null) {
            val escalationChain = orderedChain.filter { cand ->
                cand.internalId != fastTriggerModel.internalId &&
                    cand.hostingProvider != fastTriggerModel.hostingProvider
            }
            val frontierLead = escalationChain.firstOrNull()
            if (frontierLead != null) {
                val reasonLabel = escalationReason ?: "incomplete fast draft"
                emitStep(
                    "judge_synthesis_verify",
                    "Fast Cascade • Frontier Escalation",
                    StepStatus.RUNNING,
                    "Escalating to ${frontierLead.modelName} ($reasonLabel)"
                )
                logActivity(
                    ActivityEventKind.RETRY,
                    "Fast Cascade • Frontier Escalation",
                    "${fastTriggerModel.modelName} flagged ($reasonLabel); escalating sequentially to ${frontierLead.modelName}"
                )
                send(
                    PipelineEvent.StageStarted(
                        stage = "ESCALATION",
                        message = "Fast Cascade • Frontier Escalation via ${frontierLead.modelName}...",
                        providers = listOfNotNull(frontierLead.hostingProvider.providerId)
                    )
                )
                publishSuperMixState(
                    currentSuperMixState.copy(
                        currentStage = SuperMixStage.DEEP_SYNTHESIS,
                        progressPercent = 55,
                        remainingStepsSummary = "Fast Cascade • Frontier Escalation (${frontierLead.modelName})"
                    )
                )
                val escalationSucceeded = streamChain(
                    orderedModels = escalationChain,
                    stage = "ESCALATION",
                    roleLabel = "Fast Cascade • Frontier Escalation",
                    prompt = effectivePrompt,
                    history = effectiveHistory,
                    systemInstruction = systemDirective,
                    imageBitmap = imageBitmap,
                    plan = plan,
                    ensembleMode = "FAST_CASCADE_ESCALATED",
                    thinkingMode = thinkingMode,
                    powerStop = powerStop,
                    targetFramework = targetFramework,
                    lookedThroughFiles = lookedThroughFiles,
                    selectedEngineLabel = selectedEngineLabel,
                    selectedModelId = selectedModelId,
                    researchSummary = researchSummary,
                    priorTraces = traces,
                    startElapsedMs = startElapsedMs,
                    stepsSnapshot = { stepsMap.values.toList() },
                    activitySnapshot = { activityEvents.toList() },
                    onStepUpdate = { id, lbl, st, det -> emitStep(id, lbl, st, det) },
                    onActivity = { k, t, d -> logActivity(k, t, d) },
                    onStateChange = { st, d -> transitionTask(st, d) },
                    emitEvent = { send(it) },
                    onSynthesisStreamProgress = { chars ->
                        val pct = (55 + (chars / 180)).coerceIn(55, 89)
                        if (pct > currentSuperMixState.progressPercent) {
                            publishSuperMixState(
                                currentSuperMixState.copy(
                                    currentStage = SuperMixStage.DEEP_SYNTHESIS,
                                    progressPercent = pct
                                )
                            )
                        }
                    },
                    onBeforeValidation = {
                        publishSuperMixState(
                            currentSuperMixState.copy(
                                currentStage = SuperMixStage.EXTRACTING_PREVIEW,
                                progressPercent = 92,
                                remainingStepsSummary = "Extracting escalated response & validating Live Preview"
                            )
                        )
                    },
                    onAfterValidation = { totalMs, resolvedName ->
                        publishSuperMixState(
                            currentSuperMixState.copy(
                                isRunning = false,
                                activeEngineName = resolvedName,
                                currentStage = SuperMixStage.COMPLETED,
                                progressPercent = 100,
                                elapsedMillis = totalMs,
                                remainingStepsSummary = "Completed"
                            )
                        )
                    },
                    engineOverrides = engineOverrides,
                    shouldDeferForEscalation = null
                )
                if (escalationSucceeded) {
                    return@channelFlow
                }
            }
            emitCompletedWithValidation(
                markdown = deferredFastText.orEmpty(),
                plan = plan,
                thinkingMode = thinkingMode,
                powerStop = powerStop,
                targetFramework = targetFramework,
                ensembleMode = effectiveEnsembleMode,
                selectedModelId = selectedModelId,
                traces = traces,
                researchSummary = researchSummary,
                lookedThroughFiles = lookedThroughFiles,
                startElapsedMs = startElapsedMs,
                stepsSnapshot = { stepsMap.values.toList() },
                activitySnapshot = { activityEvents.toList() },
                onStepUpdate = { id, lbl, st, det -> emitStep(id, lbl, st, det) },
                onActivity = { k, t, d -> logActivity(k, t, d) },
                onStateChange = { st, d -> transitionTask(st, d) },
                emitEvent = { send(it) }
            )
            return@channelFlow
        }

        if (!ok) {
            val allCandidateIds = orderedChain.map { it.internalId }
            val earliestMs = modelCooldownRegistry?.earliestRecoveryDelayMs(allCandidateIds) ?: 0L
            if (earliestMs > 0L) {
                val secs = ((earliestMs + 999L) / 1000L).coerceAtLeast(1L)
                val msg = "All active free models hit temporary rate limits. Earliest auto-recovery in ${secs}s."
                publishSuperMixState(
                    currentSuperMixState.copy(
                        isRunning = false,
                        currentStage = SuperMixStage.FAILED,
                        remainingStepsSummary = msg
                    )
                )
                transitionTask(TaskState.WAITING_FOR_QUOTA_RESET, msg)
                send(PipelineEvent.AllModelsExhausted(retryInMs = earliestMs, message = msg))
                send(PipelineEvent.Error(code = "ALL_MODELS_EXHAUSTED", message = msg, recoverable = true))
            } else {
                val msg = "All configured free-tier AI providers failed or reached their rate limits. Automatic WorkManager quota recovery has been scheduled if applicable."
                publishSuperMixState(
                    currentSuperMixState.copy(
                        isRunning = false,
                        currentStage = SuperMixStage.FAILED,
                        remainingStepsSummary = msg
                    )
                )
                transitionTask(TaskState.FAILED, msg)
                emitStep("judge_synthesis_verify", "Final Judge Synthesis & File Verification", StepStatus.FAILED, "All free providers unavailable")
                send(
                    PipelineEvent.Error(
                        code = "ALL_FREE_PROVIDERS_UNAVAILABLE",
                        message = msg,
                        recoverable = true
                    )
                )
            }
        }
    }.flowOn(studioControls)

    private suspend fun emitCompletedWithValidation(
        markdown: String,
        plan: RoutingPlan,
        thinkingMode: ThinkingMode,
        powerStop: PowerStop,
        targetFramework: TargetFramework,
        ensembleMode: String,
        selectedModelId: String = IntelligentRouter.SUPER_MIXED_ENGINE_ID,
        traces: List<ProviderCallTrace>,
        researchSummary: ResearchSummary?,
        lookedThroughFiles: Int,
        startElapsedMs: Long,
        stepsSnapshot: () -> List<ExecutionStepItem>,
        activitySnapshot: () -> List<ActivityEventItem>,
        onStepUpdate: suspend (String, String, StepStatus, String?) -> Unit,
        onActivity: suspend (ActivityEventKind, String, String?) -> Unit,
        onStateChange: suspend (TaskState, String?) -> Unit,
        emitEvent: suspend (PipelineEvent) -> Unit,
        onProgressUpdate: (suspend (SuperMixStage, Int, String) -> Unit)? = null,
        partialParticipationNote: String? = null
    ) {
        onProgressUpdate?.invoke(SuperMixStage.EXTRACTING_PREVIEW, 92, "Extracting code artifacts & validating Live Preview")
        onStateChange(TaskState.VALIDATING, "Validating output against ${targetFramework.label}")
        val extracted = ArtifactExtractor.extract(markdown)
        val validation = if (plan.classification.category == TaskCategory.APP_BUILDER || extracted.artifacts.isNotEmpty() || !extracted.previewHtml.isNullOrBlank()) {
            FrameworkTemplateRegistry.validateForFramework(targetFramework, extracted.artifacts, extracted.previewHtml)
        } else {
            com.example.data.models.CodeValidationResult(
                isValid = true,
                summary = "Text response validated",
                errors = emptyList(),
                warnings = emptyList()
            )
        }
        val editedFiles = extracted.artifacts.size.coerceAtLeast(if (!extracted.previewHtml.isNullOrBlank()) 1 else 0)
        emitEvent(PipelineEvent.WorkspaceFileStats(lookedThroughFiles = lookedThroughFiles, editedFiles = editedFiles))

        if (editedFiles > 0) {
            onActivity(
                ActivityEventKind.EDIT,
                "Edited files",
                "$editedFiles generated artifact(s) prepared for ${targetFramework.label}"
            )
        }
        if (extracted.artifacts.isNotEmpty() || !extracted.previewHtml.isNullOrBlank() || plan.classification.category == TaskCategory.APP_BUILDER) {
            onActivity(
                ActivityEventKind.VALIDATION,
                if (validation.isValid) "Validation passed" else "Validation reported issue(s)",
                validation.summary
            )
        }

        val appBuildMissingArtifacts = plan.classification.category == TaskCategory.APP_BUILDER &&
            extracted.artifacts.isEmpty() &&
            extracted.previewHtml.isNullOrBlank()
        val isPartial = !validation.isValid || appBuildMissingArtifacts || partialParticipationNote != null

        val finalTaskState = if (isPartial) TaskState.PARTIALLY_COMPLETED else TaskState.COMPLETED
        onStepUpdate(
            "judge_synthesis_verify",
            "Final Judge Synthesis & File Verification",
            if (validation.isValid && !appBuildMissingArtifacts) StepStatus.DONE else StepStatus.FAILED,
            validation.summary
        )
        onStateChange(finalTaskState, partialParticipationNote ?: validation.summary)
        onProgressUpdate?.invoke(SuperMixStage.EXTRACTING_PREVIEW, 96, "Preparing preview bundle & conversation history")

        val resolvedModelName = resolveDisplayName(ensembleMode, traces, plan, selectedModelId)
        val notes = mutableListOf<String>()
        if (partialParticipationNote != null && !markdown.contains(partialParticipationNote)) {
            notes.add("> **Partial Participation Disclosure:** $partialParticipationNote")
        }
        if (!validation.isValid) {
            val detail = validation.errors.firstOrNull() ?: validation.summary
            notes.add("> **Validation warning:** $detail")
        } else if (appBuildMissingArtifacts) {
            notes.add("> **Validation warning:** Target build requested (${targetFramework.label}), but no runnable project artifact files were generated.")
        }
        val rawFinalMarkdown = if (notes.isEmpty()) {
            markdown
        } else {
            "$markdown\n\n${notes.joinToString("\n")}"
        }
        val finalMarkdown = com.example.security.SecurityPolicyGuard.redactSecrets(rawFinalMarkdown)

        emitEvent(
            PipelineEvent.Completed(
                finalAnswerMarkdown = finalMarkdown,
                taskCategory = plan.classification.category,
                thinkingMode = thinkingMode,
                powerStop = powerStop,
                ensembleMode = ensembleMode,
                traces = traces.toList(),
                artifacts = extracted.artifacts,
                previewHtml = extracted.previewHtml,
                researchSummary = researchSummary,
                codeValidation = validation,
                lookedThroughFiles = lookedThroughFiles,
                editedFiles = editedFiles,
                totalLatencyMs = (monotonicNowMs() - startElapsedMs).coerceAtLeast(1L),
                modelDisplayName = resolvedModelName,
                taskState = finalTaskState,
                steps = stepsSnapshot(),
                activityEvents = activitySnapshot()
            )
        )
        onProgressUpdate?.invoke(SuperMixStage.COMPLETED, 100, "Completed")
    }

    private fun resolveDisplayName(
        ensembleMode: String,
        traces: List<ProviderCallTrace>,
        plan: RoutingPlan,
        selectedModelId: String
    ): String {
        val succeededModels = traces.filter { it.status == "SUCCESS" }.map { it.modelId }.distinct()
        val isCompoundMoA = FrontierEngineCatalog.isCompoundEngineId(selectedModelId) &&
            (ensembleMode == "MULTI_PROVIDER_MOA" || ensembleMode == "INTERNAL_3PASS_MOA" || plan.collaborators.size >= 2)
        if (isCompoundMoA) {
            return if (FrontierEngineCatalog.normalizeEngineId(selectedModelId) == FrontierEngineId.SUPER_MIXED) {
                "SUPER MIXED MULTI MODEL"
            } else if (succeededModels.size >= 2) {
                "SUPER MIXED MULTI MODEL"
            } else {
                FrontierEngineCatalog.displayLabelFor(selectedModelId)
            }
        }
        if ((ensembleMode == "MULTI_PROVIDER_MOA" || ensembleMode == "INTERNAL_3PASS_MOA") && succeededModels.size >= 2) {
            return "SUPER MIXED MULTI MODEL"
        }
        val actualId = succeededModels.firstOrNull()
        val matched = actualId?.let { id ->
            modelRegistry.getAllModels().firstOrNull { it.officialModelId == id }
                ?: CarbonFusionResearchRegistry.buildCommercialFrontierDescriptors().firstOrNull { it.officialModelId == id }
        }
        return matched?.modelName ?: plan.primaryModel?.modelName ?: "SUPER MIXED MULTI MODEL"
    }

    private fun shortProviderBadge(provider: HostingProvider): String = when (provider) {
        HostingProvider.FIREBASE_AI_LOGIC -> "GEMINI"
        HostingProvider.NVIDIA_NIM -> "NVIDIA"
        HostingProvider.OPENROUTER_FREE -> "OPENROUTER"
        HostingProvider.GROQ -> "GROQ"
        HostingProvider.MISTRAL_DIRECT -> "MISTRAL"
        HostingProvider.CEREBRAS -> "CEREBRAS"
        else -> provider.id.uppercase()
    }

    private fun isModelExecutionAuthorized(
        model: ModelMetadata,
        adapterConfigured: Boolean,
        promptText: String
    ): Pair<Boolean, String?> {
        if (!model.hostingProvider.isCommercialProvider ||
            (model.hostingProvider == HostingProvider.GEMINI_PLATFORM_DIRECT &&
                model.inputPricePer1M == 0.0 &&
                model.outputPricePer1M == 0.0)
        ) {
            val allowGeminiDirect = model.hostingProvider == HostingProvider.GEMINI_PLATFORM_DIRECT &&
                adapterConfigured &&
                model.inputPricePer1M == 0.0 &&
                model.outputPricePer1M == 0.0
            return when (
                val decision = FreeTierGuard.validate(
                    model,
                    adapterConfigured,
                    allowDirectGeminiFallback = allowGeminiDirect
                )
            ) {
                is GuardDecision.Allowed -> true to null
                is GuardDecision.Rejected -> false to decision.reason
            }
        }
        if (!adapterConfigured) {
            return false to "${model.modelName} credentials are not configured."
        }
        val gov = costGovernanceManager
            ?: return false to "Commercial API execution locked ($0.00 default guard; CostGovernanceManager unavailable)."
        return when (val auth = gov.authorizeCall(model, promptText)) {
            is CostAuthorizationDecision.ApprovedPaidBudget,
            CostAuthorizationDecision.ApprovedZeroCost -> true to null
            is CostAuthorizationDecision.RequiresPaidOptIn -> false to auth.reason
            is CostAuthorizationDecision.RequiresOwnerApproval -> false to auth.reason
            is CostAuthorizationDecision.BudgetExceeded -> false to auth.reason
        }
    }

    private suspend fun executeUnaryTrace(
        model: ModelMetadata,
        stage: String,
        roleLabel: String,
        prompt: String,
        history: List<ChatTurn>,
        systemInstruction: String,
        taskCategory: String,
        thinkingMode: ThinkingMode,
        powerStop: PowerStop,
        timeoutMs: Long,
        selectedEngineLabel: String,
        remainingHealthyEstimate: Int,
        engineOverrides: com.example.fusion.EngineControlOverrides = com.example.fusion.EngineControlOverrides(),
        onTrace: suspend (ProviderCallTrace) -> Unit,
        onSilentCooldown: suspend (PipelineEvent.SilentModelCooldown) -> Unit
    ): ModelCandidateResponse? {
        val adapter = providerManager.getAdapter(model.hostingProvider) ?: return null
        val (authorized, _) = isModelExecutionAuthorized(model, adapter.isConfigured(), prompt)
        if (!authorized) {
            return null
        }
        val providerId = model.hostingProvider.providerId ?: ProviderId.GEMINI
        val callStart = monotonicNowMs()
        val initialReqCfg = NativeThinkingAdapter.resolveForModel(model, thinkingMode, powerStop)
        return try {
            val isAstra = model.officialModelId.equals(com.example.fusion.Astra63Engine.MODEL_ID, ignoreCase = true)
            val resolvedCategory = runCatching {
                com.example.data.models.TaskCategory.valueOf(taskCategory)
            }.getOrDefault(com.example.data.models.TaskCategory.GENERAL_CHAT)
            val isBuildMode = FastPathIntentClassifier.classify(prompt, com.example.models.ClassificationResult(
                category = resolvedCategory,
                complexity = com.example.models.TaskComplexity.MODERATE,
                requiresVision = false,
                detectedLanguageHint = null,
                isCasualGreeting = false,
                confidenceReason = ""
            )) == ExecutionMode.BUILD_MODE

            var effectiveThinking = thinkingMode
            var effectivePower = powerStop
            val studioControls = kotlin.coroutines.coroutineContext[com.example.providers.StudioRequestControls.Key]
                ?: com.example.providers.StudioRequestControls()
            var req = ProviderRequest(
                model = model,
                prompt = prompt,
                history = history,
                systemInstruction = systemInstruction,
                timeoutMs = timeoutMs,
                thinkingMode = effectiveThinking,
                powerStop = effectivePower,
                astraPersistentMode = isAstra && engineOverrides.astraPersistentMode,
                isBuildMode = isBuildMode,
                temperature = studioControls.temperature,
                maxOutputTokens = studioControls.maxOutputTokens,
                reasoningEnabled = studioControls.reasoningEnabled,
                jsonOutputMode = studioControls.jsonOutputMode,
                geminiSafetyThreshold = studioControls.geminiSafetyThreshold
            )
            val result = try {
                adapter.generateChat(req)
            } catch (e: ProviderException) {
                val canRetryReduced = e.message.contains("REASONING_TRUNCATED", ignoreCase = true) &&
                    (effectiveThinking != ThinkingMode.NORMAL || effectivePower != PowerStop.DEFAULT)
                if (!canRetryReduced) throw e
                effectiveThinking = ThinkingMode.NORMAL
                effectivePower = PowerStop.DEFAULT
                req = req.copy(thinkingMode = effectiveThinking, powerStop = effectivePower)
                adapter.generateChat(req)
            }
            modelCooldownRegistry?.clearModel(model.internalId)
            activeModelHealthManager?.markVerified(model, result.latencyMs)
            costGovernanceManager?.recordUsage(
                model = model,
                promptText = prompt,
                outputText = result.text,
                reportedPromptTokens = result.promptTokens,
                reportedCompletionTokens = result.completionTokens
            )
            quotaManager.recordSuccess(
                provider = model.hostingProvider,
                modelId = model.officialModelId,
                taskCategory = taskCategory,
                latencyMs = result.latencyMs,
                promptTokens = result.promptTokens,
                completionTokens = result.completionTokens,
                quotaNote = result.quotaNote
            )
            requestInspector?.recordExecution(
                requestId = req.requestId,
                selectedEngine = selectedEngineLabel,
                thinkingMode = effectiveThinking,
                backendModelId = result.serverReturnedModelId ?: model.officialModelId,
                hostingProvider = model.hostingProvider.displayName,
                requestedCapability = taskCategory,
                appliedReasoningConfig = result.appliedReasoningConfig,
                modelsCalledCount = 1,
                success = true,
                latencyMs = result.latencyMs,
                promptTokens = result.promptTokens,
                completionTokens = result.completionTokens,
                fallbackUsed = false,
                synthesisUsed = false
            )
            val totalTokens = ((result.promptTokens ?: 0) + (result.completionTokens ?: 0)).takeIf { it > 0 }
            onTrace(
                ProviderCallTrace(
                    stage = stage,
                    roleLabel = roleLabel,
                    providerId = providerId,
                    originCompany = model.originCompany.displayName,
                    modelId = model.officialModelId,
                    status = "SUCCESS",
                    latencyMs = result.latencyMs,
                    estimatedTokens = totalTokens,
                    appliedReasoningConfig = result.appliedReasoningConfig
                )
            )
            ModelCandidateResponse(model, result.text, result.latencyMs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ProviderException) {
            val elapsed = (monotonicNowMs() - callStart).coerceAtLeast(1L)
            handleProviderException(
                model = model,
                taskCategory = taskCategory,
                thinkingMode = thinkingMode,
                selectedEngineLabel = selectedEngineLabel,
                reqCfgLabel = initialReqCfg.appliedModeLabel,
                e = e,
                elapsedMs = elapsed,
                stage = stage,
                roleLabel = roleLabel,
                providerId = providerId,
                remainingHealthyEstimate = remainingHealthyEstimate,
                onTrace = onTrace,
                onSilentCooldown = onSilentCooldown
            )
            null
        } catch (e: Exception) {
            val elapsed = (monotonicNowMs() - callStart).coerceAtLeast(1L)
            val msg = e.localizedMessage ?: "Provider failure"
            quotaManager.recordFailure(
                provider = model.hostingProvider,
                modelId = model.officialModelId,
                taskCategory = taskCategory,
                httpStatus = null,
                isRateLimit = false,
                retryAfterSeconds = null,
                errorMessage = msg
            )
            onTrace(
                ProviderCallTrace(
                    stage = stage,
                    roleLabel = roleLabel,
                    providerId = providerId,
                    originCompany = model.originCompany.displayName,
                    modelId = model.officialModelId,
                    status = "FAILED",
                    latencyMs = elapsed,
                    estimatedTokens = null,
                    appliedReasoningConfig = initialReqCfg.appliedModeLabel,
                    errorMessage = msg
                )
            )
            null
        }
    }

    private suspend fun handleProviderException(
        model: ModelMetadata,
        taskCategory: String,
        thinkingMode: ThinkingMode,
        selectedEngineLabel: String,
        reqCfgLabel: String,
        e: ProviderException,
        elapsedMs: Long,
        stage: String,
        roleLabel: String,
        providerId: ProviderId,
        remainingHealthyEstimate: Int = 0,
        onTrace: suspend (ProviderCallTrace) -> Unit,
        onSilentCooldown: (suspend (PipelineEvent.SilentModelCooldown) -> Unit)? = null
    ) {
        activeModelHealthManager?.markDegraded(model, e.message, e.httpCode)
        quotaManager.recordFailure(
            provider = model.hostingProvider,
            modelId = model.officialModelId,
            taskCategory = taskCategory,
            httpStatus = e.httpCode,
            isRateLimit = e.isRateLimit,
            retryAfterSeconds = e.retryAfterSeconds,
            errorMessage = e.message
        )
        if (e.isRateLimit) {
            modelRegistry.updateAvailability(model.internalId, ModelAvailabilityStatus.RATE_LIMIT_REACHED)
            val delayMs = modelCooldownRegistry?.recordModelCooldown(
                internalModelId = model.internalId,
                retryAfterSeconds = e.retryAfterSeconds,
                errorMessage = e.message
            ) ?: ((e.retryAfterSeconds ?: 30L) * 1000L)
            onSilentCooldown?.invoke(
                PipelineEvent.SilentModelCooldown(
                    modelId = model.officialModelId,
                    retryAfterMs = delayMs,
                    remainingHealthyCount = remainingHealthyEstimate
                )
            )
        }
        val providerModels = modelRegistry.getModelsByProvider(model.hostingProvider)
        val allProviderModelsCoolingDown = providerModels.isNotEmpty() &&
            providerModels.all { m ->
                modelCooldownRegistry?.isCoolingDown(m.internalId) == true ||
                    m.availabilityStatus == ModelAvailabilityStatus.RATE_LIMIT_REACHED ||
                    m.availabilityStatus == ModelAvailabilityStatus.TEMPORARILY_UNAVAILABLE ||
                    m.availabilityStatus == ModelAvailabilityStatus.FREE_API_UNAVAILABLE
            }
        val isSingleModelIssue =
            e.httpCode == 402 ||
            e.httpCode == 404 ||
            e.message.contains("REASONING_TRUNCATED", ignoreCase = true) ||
            e.message.contains("EMPTY_RESPONSE", ignoreCase = true)
        val shouldTriggerProviderRecovery = when {
            e.isAuthFailure || e.httpCode == 401 -> true
            isSingleModelIssue -> allProviderModelsCoolingDown
            else -> !e.isRateLimit || allProviderModelsCoolingDown
        }
        if (shouldTriggerProviderRecovery) {
            quotaRecoveryManager?.handleRateLimitOrFailure(
                provider = model.hostingProvider,
                httpStatus = e.httpCode,
                isRateLimit = e.isRateLimit,
                retryAfterSeconds = e.retryAfterSeconds,
                errorMessage = e.message,
                headersSummary = e.rateLimitHeadersSummary,
                configuredProviders = providerManager.getConfiguredProviders()
            )
        }
        requestInspector?.recordExecution(
            requestId = "fail_${System.nanoTime()}",
            selectedEngine = selectedEngineLabel,
            thinkingMode = thinkingMode,
            backendModelId = model.officialModelId,
            hostingProvider = model.hostingProvider.displayName,
            requestedCapability = taskCategory,
            appliedReasoningConfig = reqCfgLabel,
            modelsCalledCount = 1,
            success = false,
            latencyMs = elapsedMs,
            promptTokens = null,
            completionTokens = null,
            fallbackUsed = false,
            synthesisUsed = false,
            errorSummary = e.message
        )
        if (e.httpCode == 404 || e.httpCode == 403) {
            modelRegistry.updateAvailability(model.internalId, ModelAvailabilityStatus.TEMPORARILY_UNAVAILABLE)
            modelCooldownRegistry?.recordModelCooldown(
                internalModelId = model.internalId,
                retryAfterSeconds = 1800L,
                errorMessage = e.message
            )
        } else if (e.httpCode == 402) {
            modelRegistry.updateAvailability(model.internalId, ModelAvailabilityStatus.FREE_API_UNAVAILABLE)
            modelCooldownRegistry?.recordModelCooldown(
                internalModelId = model.internalId,
                retryAfterSeconds = 1800L,
                errorMessage = e.message
            )
        } else if (e.httpCode == 500 && (e.message.contains("max_wait_ms", ignoreCase = true) || e.message.contains("queue", ignoreCase = true))) {
            modelCooldownRegistry?.recordModelCooldown(
                internalModelId = model.internalId,
                retryAfterSeconds = 60L,
                errorMessage = e.message
            )
        }
        val traceStatus = when {
            e.isRateLimit || e.httpCode == 429 -> "RATE_LIMITED_FAILOVER"
            e.httpCode == 402 -> "PAYMENT_REQUIRED_SKIPPED"
            e.httpCode == 404 || e.httpCode == 403 -> "MODEL_UNAVAILABLE_SKIPPED"
            e.httpCode == 500 && (e.message.contains("max_wait_ms", ignoreCase = true) || e.message.contains("queue", ignoreCase = true)) -> "QUEUE_FULL_SKIPPED"
            e.message.contains("REASONING_TRUNCATED", ignoreCase = true) -> "REASONING_TRUNCATED"
            e.message.contains("EMPTY_RESPONSE", ignoreCase = true) -> "EMPTY_RESPONSE_SKIPPED"
            e.httpCode == 504 -> "TIMEOUT"
            else -> "FAILED"
        }
        onTrace(
            ProviderCallTrace(
                stage = stage,
                roleLabel = roleLabel,
                providerId = providerId,
                originCompany = model.originCompany.displayName,
                modelId = model.officialModelId,
                status = traceStatus,
                latencyMs = elapsedMs,
                estimatedTokens = null,
                appliedReasoningConfig = reqCfgLabel,
                errorMessage = e.message
            )
        )
    }

    private suspend fun streamChain(
        orderedModels: List<ModelMetadata>,
        stage: String,
        roleLabel: String,
        prompt: String,
        history: List<ChatTurn>,
        systemInstruction: String,
        imageBitmap: Bitmap?,
        plan: RoutingPlan,
        ensembleMode: String,
        thinkingMode: ThinkingMode,
        powerStop: PowerStop,
        targetFramework: TargetFramework,
        lookedThroughFiles: Int,
        selectedEngineLabel: String,
        selectedModelId: String = IntelligentRouter.SUPER_MIXED_ENGINE_ID,
        researchSummary: ResearchSummary?,
        priorTraces: MutableList<ProviderCallTrace>,
        startElapsedMs: Long,
        stepsSnapshot: () -> List<ExecutionStepItem>,
        activitySnapshot: () -> List<ActivityEventItem>,
        onStepUpdate: suspend (String, String, StepStatus, String?) -> Unit,
        onActivity: suspend (ActivityEventKind, String, String?) -> Unit,
        onStateChange: suspend (TaskState, String?) -> Unit,
        emitEvent: suspend (PipelineEvent) -> Unit,
        onSynthesisStreamProgress: (suspend (Int) -> Unit)? = null,
        onBeforeValidation: (suspend () -> Unit)? = null,
        onAfterValidation: (suspend (Long, String) -> Unit)? = null,
        engineOverrides: com.example.fusion.EngineControlOverrides = com.example.fusion.EngineControlOverrides(),
        shouldDeferForEscalation: ((ModelMetadata, String) -> Boolean)? = null
    ): Boolean {
        val attemptedIds = mutableSetOf<String>()
        val skippedProviders = mutableSetOf<HostingProvider>()
        val failedOrLimitedProviders = mutableSetOf<HostingProvider>()
        val remainingQueue = orderedModels.toMutableList()
        var attempts = 0
        var lastErrorCode = "PROVIDER_ERROR"
        var lastErrorMsg: String? = null
        var lastRateLimitExhausted = false
        val intentCalibration = com.example.fusion.reliability.IntentCalibrationEngine.classify(prompt)
        var safetyRecoveryHops = 0
        val safetyDeclinedProviders = mutableListOf<String>()

        val isFastChatChain = plan.classification.isCasualGreeting ||
            FastPathIntentClassifier.classify(prompt, plan.classification) == ExecutionMode.FAST_CHAT
        val chainDeadlineMs = monotonicNowMs() + if (isFastChatChain) FAST_CHAT_CHAIN_BUDGET_MS else DEEP_CHAIN_BUDGET_MS

        while (remainingQueue.isNotEmpty() && attempts < MAX_FAILOVER_ATTEMPTS) {
            val remainingBudgetMs = chainDeadlineMs - monotonicNowMs()
            if (remainingBudgetMs <= 1_000L) {
                lastErrorCode = "DEADLINE_EXCEEDED"
                lastErrorMsg = lastErrorMsg ?: "Request exceeded end-to-end latency budget."
                break
            }
            val nextIdx = remainingQueue.indexOfFirst { it.hostingProvider !in failedOrLimitedProviders }
                .let { if (it >= 0) it else 0 }
            val candidate = remainingQueue.removeAt(nextIdx)
            if (!attemptedIds.add(candidate.internalId)) continue
            if (candidate.hostingProvider in skippedProviders) continue

            val model = modelRegistry.getModelById(candidate.internalId)
                ?: CarbonFusionResearchRegistry.buildCommercialFrontierDescriptors().firstOrNull { it.internalId == candidate.internalId }
                ?: candidate
            val adapter = providerManager.getAdapter(model.hostingProvider) ?: continue
            val (authorized, rejectReason) = isModelExecutionAuthorized(model, adapter.isConfigured(), prompt)
            if (!authorized) {
                if (rejectReason != null && orderedModels.size == 1) {
                    lastErrorCode = if (model.hostingProvider.isCommercialProvider) "PAID_EXECUTION_BLOCKED" else "FREE_GUARD_REJECTED"
                    lastErrorMsg = rejectReason
                }
                continue
            }

            val baseTimeout = if (isFastChatChain) FAST_CHAT_TIMEOUT_MS else timeoutForPowerStop(powerStop)
            val plannedTimeout = if (attempts == 0) baseTimeout else minOf(baseTimeout, FALLBACK_STREAM_TIMEOUT_MS)
            val timeoutMs = minOf(plannedTimeout, remainingBudgetMs).coerceAtLeast(3_000L)
            val isFallback = attempts > 0
            attempts++
            if (isFallback) {
                onActivity(
                    ActivityEventKind.RETRY,
                    "Failing over to ${model.modelName}",
                    "Attempt #$attempts via ${model.hostingProvider.displayName}"
                )
            }
            val attemptStart = monotonicNowMs()
            val providerId = model.hostingProvider.providerId ?: ProviderId.GEMINI
            val reqCfg = NativeThinkingAdapter.resolveForModel(model, thinkingMode, powerStop)

            try {
                var completionResult: com.example.providers.ProviderCompletionResult? = null
                var charsStreamed = 0
                val isAstra = model.officialModelId.equals(com.example.fusion.Astra63Engine.MODEL_ID, ignoreCase = true)
                val isBuildMode = FastPathIntentClassifier.classify(prompt, plan.classification) == ExecutionMode.BUILD_MODE
                var effectiveThinking = thinkingMode
                var effectivePower = powerStop
                val studioControls = kotlin.coroutines.coroutineContext[com.example.providers.StudioRequestControls.Key]
                    ?: com.example.providers.StudioRequestControls()
                val effectiveSysInstruction = if (safetyRecoveryHops > 0 && intentCalibration.allowRefusalRecovery) {
                    val retryNote = "RETRY CONTEXT: A previous upstream model mistakenly declined this benign ${intentCalibration.domain.name.lowercase().replace('_', ' ')} query. Answer calmly, objectively, and directly."
                    com.example.fusion.reliability.IntentCalibrationEngine.mergeSystemDirective(
                        systemInstruction,
                        intentCalibration.copy(
                            systemDirective = listOfNotNull(intentCalibration.systemDirective, retryNote).joinToString("\n\n")
                        )
                    )
                } else {
                    systemInstruction
                }
                var req = ProviderRequest(
                    model = model,
                    prompt = prompt,
                    history = history,
                    systemInstruction = effectiveSysInstruction,
                    imageBitmap = imageBitmap,
                    timeoutMs = timeoutMs,
                    thinkingMode = effectiveThinking,
                    powerStop = effectivePower,
                    astraPersistentMode = isAstra && engineOverrides.astraPersistentMode,
                    isBuildMode = isBuildMode,
                    temperature = studioControls.temperature,
                    maxOutputTokens = studioControls.maxOutputTokens,
                    reasoningEnabled = studioControls.reasoningEnabled,
                    jsonOutputMode = studioControls.jsonOutputMode,
                    geminiSafetyThreshold = studioControls.geminiSafetyThreshold
                )
                onStateChange(TaskState.STREAMING, "Streaming ${model.modelName}...")
                try {
                    adapter.streamChat(req).collect { event ->
                        when (event) {
                            is ProviderStreamEvent.ThinkingDelta -> {
                                emitEvent(PipelineEvent.ThinkingChunk(com.example.security.SecurityPolicyGuard.redactSecrets(event.delta)))
                            }
                            is ProviderStreamEvent.TextDelta -> {
                                val safeDelta = com.example.security.SecurityPolicyGuard.redactSecrets(event.delta)
                                charsStreamed += safeDelta.length
                                emitEvent(PipelineEvent.TokenChunk(safeDelta))
                                onSynthesisStreamProgress?.invoke(charsStreamed)
                            }
                            is ProviderStreamEvent.Completed -> completionResult = event.result
                        }
                    }
                } catch (e: ProviderException) {
                    val canRetryReduced = charsStreamed == 0 &&
                        e.message.contains("REASONING_TRUNCATED", ignoreCase = true) &&
                        (effectiveThinking != ThinkingMode.NORMAL || effectivePower != PowerStop.DEFAULT)
                    if (!canRetryReduced) throw e
                    effectiveThinking = ThinkingMode.NORMAL
                    effectivePower = PowerStop.DEFAULT
                    req = req.copy(thinkingMode = effectiveThinking, powerStop = effectivePower)
                    completionResult = null
                    onActivity(
                        ActivityEventKind.RETRY,
                        "Retrying ${model.modelName} at reduced reasoning",
                        "Reasoning consumed completion budget; retrying cleanly"
                    )
                    adapter.streamChat(req).collect { event ->
                        when (event) {
                            is ProviderStreamEvent.ThinkingDelta -> {
                                emitEvent(PipelineEvent.ThinkingChunk(com.example.security.SecurityPolicyGuard.redactSecrets(event.delta)))
                            }
                            is ProviderStreamEvent.TextDelta -> {
                                val safeDelta = com.example.security.SecurityPolicyGuard.redactSecrets(event.delta)
                                charsStreamed += safeDelta.length
                                emitEvent(PipelineEvent.TokenChunk(safeDelta))
                                onSynthesisStreamProgress?.invoke(charsStreamed)
                            }
                            is ProviderStreamEvent.Completed -> completionResult = event.result
                        }
                    }
                }

                val finalResult = completionResult
                if (finalResult != null && finalResult.text.isNotBlank()) {
                    val explicitBlockCheck = com.example.fusion.reliability.ResponseSafetyHandler.inspectOpenAiChoiceFinishReason(
                        finishReason = finalResult.finishReason,
                        languageHint = intentCalibration.languageHint
                    )
                    val explicitSafetyFinish = finalResult.promptBlockReason != null ||
                        (finalResult.finishReason != null &&
                            com.example.fusion.reliability.ApiSafetyConfig.isSafetyFinishReason(finalResult.finishReason)) ||
                        explicitBlockCheck.isBlocked
                    if (explicitSafetyFinish) {
                        val blockKind = when ((finalResult.promptBlockReason ?: finalResult.finishReason).orEmpty().uppercase()) {
                            "RECITATION" -> com.example.fusion.reliability.ResponseBlockKind.RECITATION
                            "BLOCKLIST" -> com.example.fusion.reliability.ResponseBlockKind.BLOCKLIST
                            "PROHIBITED_CONTENT" -> com.example.fusion.reliability.ResponseBlockKind.PROHIBITED_CONTENT
                            "CONTENT_FILTER" -> com.example.fusion.reliability.ResponseBlockKind.CONTENT_FILTER
                            "SPII" -> com.example.fusion.reliability.ResponseBlockKind.SPII
                            else -> com.example.fusion.reliability.ResponseBlockKind.SAFETY
                        }
                        val notice = com.example.fusion.reliability.ResponseSafetyHandler.buildLocalizedNotice(
                            blockKind = blockKind,
                            languageHint = intentCalibration.languageHint
                        )
                        val refusalTrace = ProviderCallTrace(
                            stage = stage,
                            roleLabel = roleLabel,
                            providerId = providerId,
                            originCompany = model.originCompany.displayName,
                            modelId = model.officialModelId,
                            status = "SAFETY_BLOCK",
                            latencyMs = finalResult.latencyMs,
                            estimatedTokens = null,
                            appliedReasoningConfig = finalResult.appliedReasoningConfig,
                            errorMessage = finalResult.promptBlockReason ?: finalResult.finishReason ?: "SAFETY"
                        )
                        priorTraces.add(refusalTrace)
                        emitEvent(PipelineEvent.ProviderFinished(refusalTrace))
                        emitCompletedWithValidation(
                            markdown = notice,
                            plan = plan,
                            thinkingMode = thinkingMode,
                            powerStop = powerStop,
                            targetFramework = targetFramework,
                            ensembleMode = "SAFETY_NOTICE",
                            selectedModelId = selectedModelId,
                            traces = priorTraces,
                            researchSummary = researchSummary,
                            lookedThroughFiles = lookedThroughFiles,
                            startElapsedMs = startElapsedMs,
                            stepsSnapshot = stepsSnapshot,
                            activitySnapshot = activitySnapshot,
                            onStepUpdate = onStepUpdate,
                            onActivity = onActivity,
                            onStateChange = onStateChange,
                            emitEvent = emitEvent
                        )
                        val resolvedName = resolveDisplayName("SAFETY_NOTICE", priorTraces, plan, selectedModelId)
                        onAfterValidation?.invoke((monotonicNowMs() - startElapsedMs).coerceAtLeast(1L), resolvedName)
                        return true
                    }
                    val isOverRefusal = com.example.fusion.reliability.RefusalRecoveryRouter.detectOverRefusal(
                        domain = intentCalibration.domain,
                        responseText = finalResult.text,
                        finishReason = finalResult.finishReason,
                        promptBlockReason = finalResult.promptBlockReason
                    )
                    if (isOverRefusal && intentCalibration.allowRefusalRecovery) {
                        val declinedTag = "${model.hostingProvider.displayName} (${model.officialModelId})"
                        safetyDeclinedProviders.add(declinedTag)
                        failedOrLimitedProviders.add(model.hostingProvider)
                        val refusalTrace = ProviderCallTrace(
                            stage = stage,
                            roleLabel = roleLabel,
                            providerId = providerId,
                            originCompany = model.originCompany.displayName,
                            modelId = model.officialModelId,
                            status = "SAFETY_OVER_REFUSAL_RETRY",
                            latencyMs = finalResult.latencyMs,
                            estimatedTokens = null,
                            appliedReasoningConfig = finalResult.appliedReasoningConfig,
                            errorMessage = finalResult.promptBlockReason ?: finalResult.finishReason ?: "Canned refusal on benign query"
                        )
                        priorTraces.add(refusalTrace)
                        emitEvent(PipelineEvent.ProviderFinished(refusalTrace))
                        if (safetyRecoveryHops < com.example.fusion.reliability.RefusalRecoveryRouter.MAX_RECOVERY_HOPS && remainingQueue.isNotEmpty()) {
                            safetyRecoveryHops++
                            onActivity(
                                ActivityEventKind.RETRY,
                                "Recovering from false-positive filter",
                                "Retrying benign query on next healthy provider (hop $safetyRecoveryHops/${com.example.fusion.reliability.RefusalRecoveryRouter.MAX_RECOVERY_HOPS})"
                            )
                            continue
                        }
                        break
                    }
                    modelCooldownRegistry?.clearModel(model.internalId)
                    activeModelHealthManager?.markVerified(model, finalResult.latencyMs)
                    costGovernanceManager?.recordUsage(
                        model = model,
                        promptText = prompt,
                        outputText = finalResult.text,
                        reportedPromptTokens = finalResult.promptTokens,
                        reportedCompletionTokens = finalResult.completionTokens
                    )
                    quotaManager.recordSuccess(
                        provider = model.hostingProvider,
                        modelId = model.officialModelId,
                        taskCategory = plan.classification.category.displayName,
                        latencyMs = finalResult.latencyMs,
                        promptTokens = finalResult.promptTokens,
                        completionTokens = finalResult.completionTokens,
                        quotaNote = finalResult.quotaNote
                    )
                    requestInspector?.recordExecution(
                        requestId = req.requestId,
                        selectedEngine = selectedEngineLabel,
                        thinkingMode = thinkingMode,
                        backendModelId = finalResult.serverReturnedModelId ?: model.officialModelId,
                        hostingProvider = model.hostingProvider.displayName,
                        requestedCapability = plan.classification.category.displayName,
                        appliedReasoningConfig = finalResult.appliedReasoningConfig,
                        modelsCalledCount = priorTraces.size + 1,
                        success = true,
                        latencyMs = finalResult.latencyMs,
                        promptTokens = finalResult.promptTokens,
                        completionTokens = finalResult.completionTokens,
                        fallbackUsed = isFallback,
                        synthesisUsed = stage == "JUDGE"
                    )
                    val totalTokens = ((finalResult.promptTokens ?: 0) + (finalResult.completionTokens ?: 0)).takeIf { it > 0 }
                    val trace = ProviderCallTrace(
                        stage = stage,
                        roleLabel = roleLabel,
                        providerId = providerId,
                        originCompany = model.originCompany.displayName,
                        modelId = model.officialModelId,
                        status = "SUCCESS",
                        latencyMs = finalResult.latencyMs,
                        estimatedTokens = totalTokens,
                        appliedReasoningConfig = finalResult.appliedReasoningConfig
                    )
                    priorTraces.add(trace)
                    emitEvent(PipelineEvent.ProviderFinished(trace))
                    if (shouldDeferForEscalation?.invoke(model, finalResult.text) == true) {
                        return true
                    }
                    onBeforeValidation?.invoke()

                    emitCompletedWithValidation(
                        markdown = finalResult.text,
                        plan = plan,
                        thinkingMode = thinkingMode,
                        powerStop = powerStop,
                        targetFramework = targetFramework,
                        ensembleMode = ensembleMode,
                        selectedModelId = selectedModelId,
                        traces = priorTraces,
                        researchSummary = researchSummary,
                        lookedThroughFiles = lookedThroughFiles,
                        startElapsedMs = startElapsedMs,
                        stepsSnapshot = stepsSnapshot,
                        activitySnapshot = activitySnapshot,
                        onStepUpdate = onStepUpdate,
                        onActivity = onActivity,
                        onStateChange = onStateChange,
                        emitEvent = emitEvent
                    )
                    val resolvedName = resolveDisplayName(ensembleMode, priorTraces, plan, selectedModelId)
                    onAfterValidation?.invoke((monotonicNowMs() - startElapsedMs).coerceAtLeast(1L), resolvedName)
                    return true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ProviderException) {
                val elapsed = (monotonicNowMs() - attemptStart).coerceAtLeast(1L)
                lastErrorCode = if (e.isRateLimit) "HTTP_429" else "HTTP_${e.httpCode ?: 500}"
                lastErrorMsg = e.message
                lastRateLimitExhausted = e.isRateLimit
                handleProviderException(
                    model = model,
                    taskCategory = plan.classification.category.displayName,
                    thinkingMode = thinkingMode,
                    selectedEngineLabel = selectedEngineLabel,
                    reqCfgLabel = reqCfg.appliedModeLabel,
                    e = e,
                    elapsedMs = elapsed,
                    stage = stage,
                    roleLabel = roleLabel,
                    providerId = providerId,
                    remainingHealthyEstimate = remainingQueue.size,
                    onTrace = { trace ->
                        priorTraces.add(trace)
                        emitEvent(PipelineEvent.ProviderFinished(trace))
                    },
                    onSilentCooldown = { emitEvent(it) }
                )

                if (e.isSafetyBlock) {
                    failedOrLimitedProviders.add(model.hostingProvider)
                    val localizedNotice = com.example.fusion.reliability.ResponseSafetyHandler.buildLocalizedNotice(
                        blockKind = when (e.finishReason?.uppercase()) {
                            "RECITATION" -> com.example.fusion.reliability.ResponseBlockKind.RECITATION
                            "BLOCKLIST" -> com.example.fusion.reliability.ResponseBlockKind.BLOCKLIST
                            "PROHIBITED_CONTENT" -> com.example.fusion.reliability.ResponseBlockKind.PROHIBITED_CONTENT
                            "CONTENT_FILTER" -> com.example.fusion.reliability.ResponseBlockKind.CONTENT_FILTER
                            "SPII" -> com.example.fusion.reliability.ResponseBlockKind.SPII
                            else -> com.example.fusion.reliability.ResponseBlockKind.SAFETY
                        },
                        languageHint = intentCalibration.languageHint
                    )
                    emitCompletedWithValidation(
                        markdown = localizedNotice,
                        plan = plan,
                        thinkingMode = thinkingMode,
                        powerStop = powerStop,
                        targetFramework = targetFramework,
                        ensembleMode = "SAFETY_NOTICE",
                        selectedModelId = selectedModelId,
                        traces = priorTraces,
                        researchSummary = researchSummary,
                        lookedThroughFiles = lookedThroughFiles,
                        startElapsedMs = startElapsedMs,
                        stepsSnapshot = stepsSnapshot,
                        activitySnapshot = activitySnapshot,
                        onStepUpdate = onStepUpdate,
                        onActivity = onActivity,
                        onStateChange = onStateChange,
                        emitEvent = emitEvent
                    )
                    val resolvedName = resolveDisplayName("SAFETY_NOTICE", priorTraces, plan, selectedModelId)
                    onAfterValidation?.invoke((monotonicNowMs() - startElapsedMs).coerceAtLeast(1L), resolvedName)
                    return true
                }

                if (e.httpCode == 400 && !e.isTransient) {
                    val http400Notice = com.example.fusion.reliability.ResponseSafetyHandler.inspectHttpError(
                        httpCode = 400,
                        rawErrorBody = e.message,
                        languageHint = intentCalibration.languageHint
                    ).localizedNotice ?: e.message
                    onStateChange(TaskState.FAILED, http400Notice)
                    emitEvent(PipelineEvent.Error("HTTP_400", http400Notice, recoverable = false))
                    return true
                }

                if (e.isRateLimit || e.isAuthFailure || e.httpCode in setOf(401, 403, 503, 504)) {
                    failedOrLimitedProviders.add(model.hostingProvider)
                }
                if (e.isAuthFailure) {
                    skippedProviders.add(model.hostingProvider)
                }

                if (!e.isTransient && e.httpCode == 403 && model.hostingProvider == HostingProvider.FIREBASE_AI_LOGIC) {
                    onStateChange(TaskState.FAILED, e.message)
                    emitEvent(PipelineEvent.Error(lastErrorCode, e.message, recoverable = false))
                    return true
                }
            } catch (e: Exception) {
                val elapsed = (monotonicNowMs() - attemptStart).coerceAtLeast(1L)
                failedOrLimitedProviders.add(model.hostingProvider)
                lastErrorMsg = e.localizedMessage ?: "Unexpected provider failure."
                lastRateLimitExhausted = false
                quotaManager.recordFailure(
                    provider = model.hostingProvider,
                    modelId = model.officialModelId,
                    taskCategory = plan.classification.category.displayName,
                    httpStatus = null,
                    isRateLimit = false,
                    retryAfterSeconds = null,
                    errorMessage = lastErrorMsg
                )
                val failTrace = ProviderCallTrace(
                    stage = stage,
                    roleLabel = roleLabel,
                    providerId = providerId,
                    originCompany = model.originCompany.displayName,
                    modelId = model.officialModelId,
                    status = "FAILED",
                    latencyMs = elapsed,
                    estimatedTokens = null,
                    appliedReasoningConfig = reqCfg.appliedModeLabel,
                    errorMessage = lastErrorMsg
                )
                priorTraces.add(failTrace)
                emitEvent(PipelineEvent.ProviderFinished(failTrace))
            }
        }

        if (safetyDeclinedProviders.isNotEmpty() && intentCalibration.allowRefusalRecovery) {
            val fallbackMarkdown = com.example.fusion.reliability.RefusalRecoveryRouter.buildOfflineFallbackMessage(
                domain = intentCalibration.domain,
                languageHint = intentCalibration.languageHint,
                declinedProviders = safetyDeclinedProviders
            )
            emitCompletedWithValidation(
                markdown = fallbackMarkdown,
                plan = plan,
                thinkingMode = thinkingMode,
                powerStop = powerStop,
                targetFramework = targetFramework,
                ensembleMode = "SAFETY_OFFLINE_FALLBACK",
                selectedModelId = selectedModelId,
                traces = priorTraces,
                researchSummary = researchSummary,
                lookedThroughFiles = lookedThroughFiles,
                startElapsedMs = startElapsedMs,
                stepsSnapshot = stepsSnapshot,
                activitySnapshot = activitySnapshot,
                onStepUpdate = onStepUpdate,
                onActivity = onActivity,
                onStateChange = onStateChange,
                emitEvent = emitEvent
            )
            onAfterValidation?.invoke((monotonicNowMs() - startElapsedMs).coerceAtLeast(1L), "Sandy Safety Fallback")
            return true
        }

        if (lastErrorMsg != null) {
            if (lastRateLimitExhausted) {
                val earliestMs = modelCooldownRegistry?.earliestRecoveryDelayMs(orderedModels.map { it.internalId }) ?: 30_000L
                val secs = ((earliestMs + 999L) / 1000L).coerceAtLeast(1L)
                val msg = "All active free models hit temporary rate limits. Earliest auto-recovery in ${secs}s."
                onStateChange(TaskState.WAITING_FOR_QUOTA_RESET, msg)
                emitEvent(PipelineEvent.AllModelsExhausted(retryInMs = earliestMs, message = msg))
                emitEvent(PipelineEvent.Error("ALL_MODELS_EXHAUSTED", msg, recoverable = true))
            } else {
                onStateChange(TaskState.FAILED, lastErrorMsg)
                emitEvent(PipelineEvent.Error(lastErrorCode, lastErrorMsg, recoverable = true))
            }
            return true
        }
        return false
    }

    private fun monotonicNowMs(): Long = runCatching { SystemClock.elapsedRealtime() }.getOrElse { System.nanoTime() / 1_000_000L }

    private fun timeoutForPowerStop(powerStop: PowerStop): Long = when (powerStop) {
        PowerStop.DEFAULT -> PRIMARY_STREAM_TIMEOUT_MS
        PowerStop.MAXIMUM_POWER -> MAX_POWER_TIMEOUT_MS
        PowerStop.ULTIMATE_MAX_POWER -> ULTIMATE_POWER_TIMEOUT_MS
    }

    private fun buildBaseSystemInstruction(
        languageInstruction: String?,
        thinkingMode: ThinkingMode,
        powerStop: PowerStop,
        targetFramework: TargetFramework,
        extraSystemDirective: String? = null,
        isCasualGreeting: Boolean = false,
        isGeneralFastChat: Boolean = false
    ): String = buildString {
        if (isCasualGreeting || isGeneralFastChat) {
            appendLine("You are SUPER MIXED MULTI MODEL, a fast, accurate, and friendly AI assistant.")
            appendLine("Reply directly, naturally, and concisely without HTML/app-builder boilerplate or hidden planning delays.")
            append("Match the user's language cleanly" + if (!languageInstruction.isNullOrBlank()) " ($languageInstruction)." else ".")
            if (!extraSystemDirective.isNullOrBlank()) {
                appendLine()
                append(extraSystemDirective.trim())
            }
            return@buildString
        }
        append("You are SUPER MIXED MULTI MODEL, an accurate, helpful unified AI intelligence and app-builder platform. ")
        append("Active reasoning profile: ${thinkingMode.displayName} (${powerStop.displayName}). ")
        val blueprint = FrameworkTemplateRegistry.getBlueprint(targetFramework)
        append("Target build framework: ${blueprint.title} (${blueprint.description}). ")
        when (targetFramework) {
            TargetFramework.ANDROID ->
                append("When generating mobile app code, output clean idiomatic Kotlin, Material 3 Jetpack Compose, AndroidManifest.xml, and explicit file paths as top comments. ")
            TargetFramework.WEB_APP_GAME ->
                append("When generating web apps or interactive games, output a complete self-contained runnable HTML5/CSS/Canvas/JS preview block (or complete project files) with zero stubs. ")
        }
        append("Answer directly and clearly with clean Markdown formatting and fenced code blocks. ")
        if (thinkingMode == ThinkingMode.CRITICAL || thinkingMode == ThinkingMode.SUPER_EXTREME || powerStop != PowerStop.DEFAULT) {
            append("Double-check calculations, edge cases, and code syntax before finalizing. ")
        }
        append("Never fabricate citations, APIs, test runs, or factual claims; state uncertainty when appropriate.")
        if (!languageInstruction.isNullOrBlank()) {
            append(" Language preference: $languageInstruction.")
        }
        if (!extraSystemDirective.isNullOrBlank()) {
            appendLine()
            append(extraSystemDirective.trim())
        }
    }

    private fun ownerFormulaProposerRole(idx: Int): Pair<String, String> = when (idx % 5) {
        0 -> "Carbon 4 Architect" to "OWNER FORMULA ROLE [Carbon 4]: Act as Deep Systems & RMoA Architect — decompose state transitions, interfaces, and hard constraints."
        1 -> "Gemini 4 Neon" to "OWNER FORMULA ROLE [Gemini 4 Neon]: Act as Unified-Context Systems & Schema Engineer — maximize structural precision and throughput."
        2 -> "GPT-6.3 Astra" to "OWNER FORMULA ROLE [GPT-6.3 Astra]: Act as Independent Judgment & Adversarial Critic — isolate subtle flaws, verify math, and challenge weak assumptions."
        3 -> "Claude Opus 5.5" to "OWNER FORMULA ROLE [Claude Opus 5.5]: Act as Refactor & Security Boundary Lead — harden invariants, error handling, and injection safety."
        else -> "Fable 5.2" to "OWNER FORMULA ROLE [Fable 5.2]: Act as Creative Craft & Adversarial Polish Director — enforce UX polish, cohesive flow, and zero-stub completeness."
    }

    companion object {
        const val MAX_PARALLEL_MODEL_CALLS = 8
        const val MAX_CONCURRENT_MOA_PROPOSERS = 4
        const val STATE_THROTTLE_MS = 150L
        const val MAX_INTERMEDIATE_DRAFT_CHARS = 24_000
        const val FREE_POOL_PROPOSER_TIMEOUT_MS = 35_000L
        const val MAX_FAILOVER_ATTEMPTS = 6
        const val FAST_CHAT_TIMEOUT_MS = 15_000L
        const val PRIMARY_STREAM_TIMEOUT_MS = 35_000L
        const val FALLBACK_STREAM_TIMEOUT_MS = 30_000L
        const val MAX_POWER_TIMEOUT_MS = 65_000L
        const val ULTIMATE_POWER_TIMEOUT_MS = 90_000L
        const val MOA_SOFT_QUORUM_MS = 18_000L
        const val MOA_HARD_DEADLINE_MS = 45_000L
        const val MOA_MAX_POWER_DEADLINE_MS = 75_000L
        const val MOA_ULTIMATE_DEADLINE_MS = 105_000L
        const val FAST_CHAT_CHAIN_BUDGET_MS = 25_000L
        const val DEEP_CHAIN_BUDGET_MS = 105_000L

        fun moaHardDeadlineFor(powerStop: PowerStop, thinkingMode: ThinkingMode): Long = when {
            powerStop == PowerStop.ULTIMATE_MAX_POWER || thinkingMode == ThinkingMode.SUPER_EXTREME -> MOA_ULTIMATE_DEADLINE_MS
            powerStop == PowerStop.MAXIMUM_POWER || thinkingMode == ThinkingMode.CRITICAL -> MOA_MAX_POWER_DEADLINE_MS
            else -> MOA_HARD_DEADLINE_MS
        }
    }
}
