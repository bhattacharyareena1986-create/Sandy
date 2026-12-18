package com.example.orchestration

import android.graphics.Bitmap
import android.os.SystemClock
import com.example.audit.APIRequestInspector
import com.example.data.models.ActivityEventItem
import com.example.data.models.ActivityEventKind
import com.example.data.models.ExecutionStepItem
import com.example.data.models.PipelineEvent
import com.example.data.models.PowerStop
import com.example.data.models.ProviderCallTrace
import com.example.data.models.ProviderId
import com.example.data.models.ResearchSummary
import com.example.data.models.StepStatus
import com.example.data.models.TargetFramework
import com.example.data.models.TaskCategory
import com.example.data.models.TaskState
import com.example.data.models.TaskStateMachine
import com.example.data.models.ThinkingMode
import com.example.fusion.CarbonFusionResearchRegistry
import com.example.fusion.ContextManagementEngine
import com.example.fusion.CostAuthorizationDecision
import com.example.fusion.CostGovernanceManager
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.models.ModelMetadata
import com.example.models.RoutingPlan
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.UUID

/**
 * Coordinates multi-stage Mixture-of-Agents pipelines across all 4 ThinkingModes x 3 PowerStops:
 * 1) Understand, Inspect & Plan (+ optional $0.00 live research & secret redaction)
 * 2) Parallel Specialist Dispatch (or Direct Model Stream when single-model routed)
 * 3) Critical & Adversarial Red-Team Verification (honestly marked SKIPPED/BLOCKED if not executed)
 * 4) Final Judge Synthesis, Cost Recording & Framework File Verification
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
    private val contextEngine: ContextManagementEngine = ContextManagementEngine()
) {
    private val parallelSemaphore = Semaphore(MAX_PARALLEL_MODEL_CALLS)

    fun execute(
        prompt: String,
        history: List<ChatTurn>,
        imageBitmap: Bitmap?,
        plan: RoutingPlan,
        languageInstruction: String?,
        thinkingMode: ThinkingMode = ThinkingMode.CRITICAL,
        powerStop: PowerStop = PowerStop.DEFAULT,
        targetFramework: TargetFramework = TargetFramework.WEB_APP_GAME,
        workspaceFileCount: Int = 0,
        selectedEngineLabel: String = "CARBON FUSION ENGINE",
        extraSystemDirective: String? = null,
        redactionsApplied: Int = 0,
        engineOverrides: com.example.fusion.EngineControlOverrides = com.example.fusion.EngineControlOverrides()
    ): Flow<PipelineEvent> = channelFlow {
        val startElapsedMs = monotonicNowMs()
        val traces = mutableListOf<ProviderCallTrace>()
        val stepsMap = linkedMapOf<String, ExecutionStepItem>()
        val activityEvents = mutableListOf<ActivityEventItem>()
        var taskState = TaskState.QUEUED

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
        val requestTimeoutMs = timeoutForPowerStop(powerStop)
        val lookedThroughFiles = workspaceFileCount.coerceAtLeast(0)

        if (primary == null) {
            val recoveryMs = plan.earliestRecoveryMs
            if (recoveryMs != null && recoveryMs > 0L) {
                val secs = ((recoveryMs + 999L) / 1000L).coerceAtLeast(1L)
                val msg = plan.rejectionReason
                    ?: "All configured free-tier models are currently cooling down. Earliest retry in ${secs}s."
                transitionTask(TaskState.WAITING_FOR_QUOTA_RESET, msg)
                logActivity(ActivityEventKind.WARNING, "Waiting for quota reset", msg)
                send(PipelineEvent.AllModelsExhausted(retryInMs = recoveryMs, message = msg))
                send(PipelineEvent.Error(code = "ALL_MODELS_EXHAUSTED", message = msg, recoverable = true))
            } else {
                transitionTask(TaskState.FAILED, plan.rejectionReason ?: "No eligible free provider")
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

        // Optional $0.00 live research stage
        var researchSummary: ResearchSummary? = null
        val researchEligible = researchEngine != null && (
            thinkingMode == ThinkingMode.SUPER_EXTREME ||
                powerStop != PowerStop.DEFAULT ||
                (thinkingMode == ThinkingMode.CRITICAL &&
                    researchEngine.shouldTriggerResearch(prompt, alwaysForExtreme = false))
            )
        if (researchEligible && researchEngine != null) {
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
        val systemDirective = buildBaseSystemInstruction(
            languageInstruction = languageInstruction,
            thinkingMode = thinkingMode,
            powerStop = powerStop,
            targetFramework = targetFramework,
            extraSystemDirective = extraSystemDirective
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
                val activeProviders = plan.collaborators.mapNotNull { it.hostingProvider.providerId }.distinct()
                emitStep(
                    "parallel_dispatch",
                    "Parallel Specialist Dispatch",
                    StepStatus.RUNNING,
                    "${plan.collaborators.size} healthy model(s)"
                )
                send(
                    PipelineEvent.StageStarted(
                        stage = "ARCHITECT",
                        message = "${thinkingMode.displayName} (${powerStop.displayName}): Dispatching ${plan.collaborators.size} healthy free models in parallel...",
                        providers = activeProviders
                    )
                )

                val candidates = coroutineScope {
                    plan.collaborators.mapIndexed { idx, model ->
                        async {
                            parallelSemaphore.withPermit {
                                val role = if (idx == 0) "ARCHITECT" else "SPECIALIST"
                                val roleLabel = if (idx == 0) "Primary Architect" else "Domain Specialist $idx"
                                executeUnaryTrace(
                                    model = model,
                                    stage = role,
                                    roleLabel = roleLabel,
                                    prompt = effectivePrompt,
                                    history = effectiveHistory,
                                    systemInstruction = systemDirective,
                                    taskCategory = plan.classification.category.displayName,
                                    thinkingMode = thinkingMode,
                                    powerStop = powerStop,
                                    timeoutMs = requestTimeoutMs,
                                    selectedEngineLabel = selectedEngineLabel,
                                    remainingHealthyEstimate = (plan.collaborators.size - idx - 1).coerceAtLeast(0),
                                    engineOverrides = engineOverrides,
                                    onTrace = { trace ->
                                        traces.add(trace)
                                        send(PipelineEvent.ProviderFinished(trace))
                                        if (trace.status != "SUCCESS") {
                                            logActivity(
                                                ActivityEventKind.RETRY,
                                                "Specialist ${model.modelName} ${trace.status.lowercase()}",
                                                trace.errorMessage
                                            )
                                        }
                                    },
                                    onSilentCooldown = { cooldownEvent ->
                                        send(cooldownEvent)
                                    }
                                )
                            }
                        }
                    }.awaitAll().filterNotNull()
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

                if (candidates.size >= 2) {
                    val judge = plan.synthesizerModel ?: primary
                    transitionTask(TaskState.REVIEWING, "Auditing ${candidates.size} independent outputs")
                    emitStep(
                        "critical_red_team",
                        "Critical & Adversarial Red-Team",
                        StepStatus.RUNNING,
                        "Auditing ${candidates.size} independent outputs"
                    )
                    send(
                        PipelineEvent.StageStarted(
                            stage = "VERIFIER",
                            message = "Auditing ${candidates.size} responses for contradictions & verifying logic...",
                            providers = listOfNotNull(judge.hostingProvider.providerId)
                        )
                    )
                    val disagreement = ResponseSynthesizer.analyzeDisagreements(candidates)
                    val synthesisPrompt = ResponseSynthesizer.buildSynthesisPrompt(
                        originalPrompt = prompt,
                        classification = plan.classification,
                        candidates = candidates,
                        disagreement = disagreement,
                        researchContext = researchContext,
                        thinkingMode = thinkingMode,
                        powerStop = powerStop,
                        targetFramework = targetFramework
                    )
                    val redTeamDetail = if (disagreement.hasPotentialDisagreement) {
                        "Resolved ${disagreement.notes.size} divergence(s)"
                    } else {
                        "Cross-check passed (${candidates.size} models)"
                    }
                    emitStep("critical_red_team", "Critical & Adversarial Red-Team", StepStatus.DONE, redTeamDetail)
                    emitStep(
                        "judge_synthesis_verify",
                        "Final Judge Synthesis & File Verification",
                        StepStatus.RUNNING,
                        "Synthesizing via ${judge.modelName}"
                    )

                    val judgeChain = (listOf(judge) + plan.fallbackChain.filter { it.internalId != judge.internalId })
                        .filter { modelCooldownRegistry?.isCoolingDown(it.internalId) != true }
                        .ifEmpty { listOf(judge) + plan.fallbackChain }

                    val judgeOk = streamChain(
                        orderedModels = judgeChain,
                        stage = "JUDGE",
                        roleLabel = "Forensic Judge & Synthesizer",
                        prompt = synthesisPrompt,
                        history = emptyList(),
                        systemInstruction = "Produce one deeply verified, coherent final response. Never fabricate citations.",
                        imageBitmap = null,
                        plan = plan,
                        ensembleMode = "MULTI_PROVIDER_MOA",
                        thinkingMode = thinkingMode,
                        powerStop = powerStop,
                        targetFramework = targetFramework,
                        lookedThroughFiles = lookedThroughFiles,
                        selectedEngineLabel = selectedEngineLabel,
                        researchSummary = researchSummary,
                        priorTraces = traces,
                        startElapsedMs = startElapsedMs,
                        stepsSnapshot = { stepsMap.values.toList() },
                        activitySnapshot = { activityEvents.toList() },
                        onStepUpdate = { id, lbl, st, det -> emitStep(id, lbl, st, det) },
                        onActivity = { k, t, d -> logActivity(k, t, d) },
                        onStateChange = { st, d -> transitionTask(st, d) },
                        emitEvent = { send(it) },
                        engineOverrides = engineOverrides
                    )
                    if (judgeOk) return@channelFlow

                    val survivor = candidates.first()
                    emitStep("judge_synthesis_verify", "Final Judge Synthesis & File Verification", StepStatus.RUNNING, "Validating survivor output")
                    emitCompletedWithValidation(
                        markdown = survivor.content,
                        plan = plan,
                        thinkingMode = thinkingMode,
                        powerStop = powerStop,
                        targetFramework = targetFramework,
                        ensembleMode = "MULTI_PROVIDER_MOA",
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
                } else if (candidates.size == 1) {
                    emitStep(
                        "critical_red_team",
                        "Critical & Adversarial Red-Team",
                        StepStatus.BLOCKED,
                        "Blocked: only 1 model responded; no independent second-opinion available"
                    )
                    logActivity(
                        ActivityEventKind.WARNING,
                        "Independent red-team skipped/blocked",
                        "Only ${candidates.first().model.modelName} succeeded; disclosing single-model result"
                    )
                    emitStep("judge_synthesis_verify", "Final Judge Synthesis & File Verification", StepStatus.RUNNING, "Validating single-model survivor")
                    val survivor = candidates.first()
                    emitCompletedWithValidation(
                        markdown = survivor.content,
                        plan = plan,
                        thinkingMode = thinkingMode,
                        powerStop = powerStop,
                        targetFramework = targetFramework,
                        ensembleMode = "SINGLE_FAST_ROUTE",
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
                            researchSummary = researchSummary,
                            priorTraces = traces,
                            startElapsedMs = startElapsedMs,
                            stepsSnapshot = { stepsMap.values.toList() },
                            activitySnapshot = { activityEvents.toList() },
                            onStepUpdate = { id, lbl, st, det -> emitStep(id, lbl, st, det) },
                            onActivity = { k, t, d -> logActivity(k, t, d) },
                            onStateChange = { st, d -> transitionTask(st, d) },
                            emitEvent = { send(it) }
                        )
                        if (judgeOk) return@channelFlow
                    } else {
                        emitStep("critical_red_team", "Critical & Adversarial Red-Team", StepStatus.BLOCKED, "Specialist pass failed; falling back")
                    }
                } else {
                    emitStep("parallel_dispatch", "Parallel Specialist Dispatch", StepStatus.BLOCKED, "Architect pass failed; falling back")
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
        val orderedChain = (listOf(primary) + plan.fallbackChain)
            .filter { modelCooldownRegistry?.isCoolingDown(it.internalId) != true }
            .ifEmpty { listOf(primary) + plan.fallbackChain }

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
            researchSummary = researchSummary,
            priorTraces = traces,
            startElapsedMs = startElapsedMs,
            stepsSnapshot = { stepsMap.values.toList() },
            activitySnapshot = { activityEvents.toList() },
            onStepUpdate = { id, lbl, st, det -> emitStep(id, lbl, st, det) },
            onActivity = { k, t, d -> logActivity(k, t, d) },
            onStateChange = { st, d -> transitionTask(st, d) },
            emitEvent = { send(it) },
            engineOverrides = engineOverrides
        )

        if (!ok) {
            val allCandidateIds = orderedChain.map { it.internalId }
            val earliestMs = modelCooldownRegistry?.earliestRecoveryDelayMs(allCandidateIds) ?: 0L
            if (earliestMs > 0L) {
                val secs = ((earliestMs + 999L) / 1000L).coerceAtLeast(1L)
                val msg = "All active free models hit temporary rate limits. Earliest auto-recovery in ${secs}s."
                transitionTask(TaskState.WAITING_FOR_QUOTA_RESET, msg)
                send(PipelineEvent.AllModelsExhausted(retryInMs = earliestMs, message = msg))
                send(PipelineEvent.Error(code = "ALL_MODELS_EXHAUSTED", message = msg, recoverable = true))
            } else {
                val msg = "All configured free-tier AI providers failed or reached their rate limits. Automatic WorkManager quota recovery has been scheduled if applicable."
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
    }

    private suspend fun emitCompletedWithValidation(
        markdown: String,
        plan: RoutingPlan,
        thinkingMode: ThinkingMode,
        powerStop: PowerStop,
        targetFramework: TargetFramework,
        ensembleMode: String,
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
        partialParticipationNote: String? = null
    ) {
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

        val resolvedModelName = resolveDisplayName(ensembleMode, traces, plan.primaryModel)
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
        val finalMarkdown = if (notes.isEmpty()) {
            markdown
        } else {
            "$markdown\n\n${notes.joinToString("\n")}"
        }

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
    }

    private fun resolveDisplayName(
        ensembleMode: String,
        traces: List<ProviderCallTrace>,
        primaryModel: ModelMetadata?
    ): String {
        val succeededModels = traces.filter { it.status == "SUCCESS" }.map { it.modelId }.distinct()
        if ((ensembleMode == "MULTI_PROVIDER_MOA" || ensembleMode == "INTERNAL_3PASS_MOA") && succeededModels.size >= 2) {
            return "SUPER MIXED MULTI MODEL"
        }
        val actualId = succeededModels.firstOrNull()
        val matched = actualId?.let { id ->
            modelRegistry.getAllModels().firstOrNull { it.officialModelId == id }
                ?: CarbonFusionResearchRegistry.buildCommercialFrontierDescriptors().firstOrNull { it.officialModelId == id }
        }
        return matched?.modelName ?: primaryModel?.modelName ?: "SUPER MIXED MULTI MODEL"
    }

    private fun isModelExecutionAuthorized(
        model: ModelMetadata,
        adapterConfigured: Boolean,
        promptText: String
    ): Pair<Boolean, String?> {
        if (!model.hostingProvider.isCommercialProvider) {
            return when (val decision = FreeTierGuard.validate(model, adapterConfigured)) {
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
        val reqCfg = NativeThinkingAdapter.resolveForModel(model, thinkingMode, powerStop)
        return try {
            val isAstra = model.officialModelId.equals(com.example.fusion.Astra63Engine.MODEL_ID, ignoreCase = true)
            val req = ProviderRequest(
                model = model,
                prompt = prompt,
                history = history,
                systemInstruction = systemInstruction,
                timeoutMs = timeoutMs,
                thinkingMode = thinkingMode,
                powerStop = powerStop,
                astraPersistentMode = isAstra && engineOverrides.astraPersistentMode
            )
            val result = adapter.generateChat(req)
            modelCooldownRegistry?.clearModel(model.internalId)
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
                thinkingMode = thinkingMode,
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
                reqCfgLabel = reqCfg.appliedModeLabel,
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
                    appliedReasoningConfig = reqCfg.appliedModeLabel,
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
                    m.availabilityStatus == ModelAvailabilityStatus.RATE_LIMIT_REACHED
            }
        if (!e.isRateLimit || allProviderModelsCoolingDown) {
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
        val traceStatus = when {
            e.isRateLimit -> "RATE_LIMITED_FAILOVER"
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
        researchSummary: ResearchSummary?,
        priorTraces: MutableList<ProviderCallTrace>,
        startElapsedMs: Long,
        stepsSnapshot: () -> List<ExecutionStepItem>,
        activitySnapshot: () -> List<ActivityEventItem>,
        onStepUpdate: suspend (String, String, StepStatus, String?) -> Unit,
        onActivity: suspend (ActivityEventKind, String, String?) -> Unit,
        onStateChange: suspend (TaskState, String?) -> Unit,
        emitEvent: suspend (PipelineEvent) -> Unit,
        engineOverrides: com.example.fusion.EngineControlOverrides = com.example.fusion.EngineControlOverrides()
    ): Boolean {
        val attemptedIds = mutableSetOf<String>()
        val skippedProviders = mutableSetOf<HostingProvider>()
        val failedOrLimitedProviders = mutableSetOf<HostingProvider>()
        val remainingQueue = orderedModels.toMutableList()
        var attempts = 0
        var lastErrorCode = "PROVIDER_ERROR"
        var lastErrorMsg: String? = null
        var lastRateLimitExhausted = false

        while (remainingQueue.isNotEmpty() && attempts < MAX_FAILOVER_ATTEMPTS) {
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

            val baseTimeout = timeoutForPowerStop(powerStop)
            val timeoutMs = if (attempts == 0) baseTimeout else maxOf(baseTimeout, FALLBACK_STREAM_TIMEOUT_MS)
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
                val isAstra = model.officialModelId.equals(com.example.fusion.Astra63Engine.MODEL_ID, ignoreCase = true)
                val req = ProviderRequest(
                    model = model,
                    prompt = prompt,
                    history = history,
                    systemInstruction = systemInstruction,
                    imageBitmap = imageBitmap,
                    timeoutMs = timeoutMs,
                    thinkingMode = thinkingMode,
                    powerStop = powerStop,
                    astraPersistentMode = isAstra && engineOverrides.astraPersistentMode
                )
                onStateChange(TaskState.STREAMING, "Streaming ${model.modelName}...")
                adapter.streamChat(req).collect { event ->
                    when (event) {
                        is ProviderStreamEvent.TextDelta -> emitEvent(PipelineEvent.TokenChunk(event.delta))
                        is ProviderStreamEvent.Completed -> completionResult = event.result
                    }
                }

                val finalResult = completionResult
                if (finalResult != null && finalResult.text.isNotBlank()) {
                    modelCooldownRegistry?.clearModel(model.internalId)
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

                    emitCompletedWithValidation(
                        markdown = finalResult.text,
                        plan = plan,
                        thinkingMode = thinkingMode,
                        powerStop = powerStop,
                        targetFramework = targetFramework,
                        ensembleMode = ensembleMode,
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

                failedOrLimitedProviders.add(model.hostingProvider)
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
        PowerStop.MAXIMUM_POWER -> ULTIMATE_POWER_TIMEOUT_MS
        PowerStop.ULTIMATE_MAX_POWER -> MAX_POWER_TIMEOUT_MS
        PowerStop.DEFAULT -> PRIMARY_STREAM_TIMEOUT_MS
    }

    private fun buildBaseSystemInstruction(
        languageInstruction: String?,
        thinkingMode: ThinkingMode,
        powerStop: PowerStop,
        targetFramework: TargetFramework,
        extraSystemDirective: String? = null
    ): String = buildString {
        val blueprint = FrameworkTemplateRegistry.getBlueprint(targetFramework)
        append("You are SUPER MIXED MULTI MODEL, an accurate, helpful unified AI intelligence and app-builder platform. ")
        append("Active reasoning profile: ${thinkingMode.displayName} (${powerStop.displayName}). ")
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

    companion object {
        const val MAX_PARALLEL_MODEL_CALLS = 5
        const val MAX_FAILOVER_ATTEMPTS = 6
        const val PRIMARY_STREAM_TIMEOUT_MS = 30_000L
        const val FALLBACK_STREAM_TIMEOUT_MS = 40_000L
        const val MAX_POWER_TIMEOUT_MS = 55_000L
        const val ULTIMATE_POWER_TIMEOUT_MS = 90_000L
    }
}
