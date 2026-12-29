package com.example.orchestration

import android.graphics.Bitmap
import com.example.data.models.MoADepth
import com.example.data.models.PipelineEvent
import com.example.data.models.PowerStop
import com.example.data.models.TargetFramework
import com.example.data.models.ThinkingMode
import com.example.fusion.AdaptiveBlueprintRegistry
import com.example.fusion.AdaptiveEffort
import com.example.fusion.AdaptiveEffortMapper
import com.example.fusion.AdaptivePromptParams
import com.example.fusion.ApiKeyVaultRouter
import com.example.fusion.Astra63Engine
import com.example.fusion.Carbon4Blueprints
import com.example.fusion.CarbonFusionResearchRegistry
import com.example.fusion.ContextManagementEngine
import com.example.fusion.CostAuthorizationDecision
import com.example.fusion.CostGovernanceManager
import com.example.fusion.EngineControlOverrides
import com.example.fusion.EngineRuntimeStatus
import com.example.fusion.Fable52Engine
import com.example.fusion.FormulaFusionRegistry
import com.example.fusion.FrontierEngineCatalog
import com.example.fusion.FrontierEngineId
import com.example.fusion.Neon4Engine
import com.example.fusion.Opus55Engine
import com.example.fusion.OwnerModelDefinition
import com.example.fusion.OwnerModelVaultStore
import com.example.fusion.compileAdaptiveXmlPrompt
import com.example.models.RoutingPlan
import com.example.models.TaskComplexity
import com.example.providers.ChatTurn
import com.example.providers.ProviderManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/**
 * CARBON FUSION / SUPER MIXED INTELLIGENCE CORE
 * Unified entry point coordinating task classification, $0.00 default guard + commercial cost governance,
 * secret redaction & context compaction, Top 5 Frontier Compound Engines, ThinkingMode x PowerStop,
 * research, and deterministic failover.
 */
class SuperMixedEngine(
    private val modelRegistry: ModelRegistry,
    private val router: IntelligentRouter,
    private val coordinator: EnsembleCoordinator,
    private val providerManager: ProviderManager,
    private val quotaManager: QuotaManager,
    private val apiKeyVaultRouter: ApiKeyVaultRouter? = null,
    private val costGovernanceManager: CostGovernanceManager? = null,
    private val contextEngine: ContextManagementEngine = ContextManagementEngine(),
    private val userMemoryRepository: com.example.repositories.UserMemoryRepository? = null,
    private val ownerModelVaultStore: OwnerModelVaultStore? = null
) {
    fun computeRuntimeStatus(): EngineRuntimeStatus {
        val configuredProviders = providerManager.getConfiguredProviders()
        return apiKeyVaultRouter?.computeRuntimeStatus(configuredProviders)
            ?: EngineRuntimeStatus()
    }

    fun processPrompt(
        prompt: String,
        history: List<ChatTurn>,
        imageBitmap: Bitmap? = null,
        collaborationEnabled: Boolean = true,
        depth: MoADepth = MoADepth.DEEP,
        thinkingMode: ThinkingMode = depth.toThinkingMode(),
        powerStop: PowerStop = PowerStop.DEFAULT,
        targetFramework: TargetFramework = TargetFramework.WEB_APP_GAME,
        workspaceFileCount: Int = 0,
        selectedModelId: String = IntelligentRouter.SUPER_MIXED_ENGINE_ID,
        preferredLanguage: String? = null,
        engineOverrides: EngineControlOverrides = EngineControlOverrides(),
        studioControls: com.example.providers.StudioRequestControls = com.example.providers.StudioRequestControls(),
        thinkingLevelOverride: com.example.data.models.ThinkingLevelOption = com.example.data.models.ThinkingLevelOption.AUTO_3_GEAR
    ): Flow<PipelineEvent> = flow {
        // Hard pre-dispatch API-key / secret refusal guardrail (EN / BN / Banglish / HI / Hinglish)
        val securityRefusal = com.example.security.SecurityPolicyGuard.checkPrompt(prompt)
        if (securityRefusal != null) {
            val safeClassification = TaskClassifier.classify(prompt, hasImageAttachment = false)
            emit(
                PipelineEvent.StageStarted(
                    stage = "SECURITY_GUARD",
                    message = "Security policy enforced before outbound dispatch",
                    providers = emptyList()
                )
            )
            emit(
                PipelineEvent.Completed(
                    finalAnswerMarkdown = securityRefusal.message,
                    taskCategory = safeClassification.category,
                    thinkingMode = thinkingMode,
                    powerStop = powerStop,
                    ensembleMode = "SECURITY_GUARD_LOCAL",
                    traces = emptyList(),
                    artifacts = emptyList(),
                    previewHtml = null,
                    researchSummary = null,
                    codeValidation = com.example.data.models.CodeValidationResult(
                        isValid = true,
                        summary = securityRefusal.reason,
                        errors = emptyList(),
                        warnings = emptyList()
                    ),
                    lookedThroughFiles = 0,
                    editedFiles = 0,
                    totalLatencyMs = 1L,
                    modelDisplayName = "Security Policy Guard",
                    taskState = com.example.data.models.TaskState.COMPLETED,
                    steps = emptyList(),
                    activityEvents = emptyList()
                )
            )
            return@flow
        }

        val preparedContext = contextEngine.prepareContext(
            prompt = prompt,
            history = history
        )
        val safePrompt = preparedContext.sanitizedPrompt
        val safeHistory = preparedContext.trimmedHistory
        runCatching { userMemoryRepository?.extractAndPersistFromUserMessage(safePrompt) }
        val memoryBlock = runCatching { userMemoryRepository?.formatMemoryBlockForPrompt() }.getOrNull()

        val classification = TaskClassifier.classify(
            prompt = safePrompt,
            hasImageAttachment = imageBitmap != null
        )
        val commercialDescriptor = CarbonFusionResearchRegistry.resolveCommercialDescriptor(selectedModelId)

        val customOwnerModel = ownerModelVaultStore?.findModel(selectedModelId)
        val isCustomOwner = customOwnerModel != null && !customOwnerModel.isBuiltIn
        val isCompound = router.isCompoundEngine(selectedModelId) && commercialDescriptor == null
        val normalizedCompoundId = if (isCompound) {
            FrontierEngineCatalog.normalizeEngineId(selectedModelId)
        } else {
            selectedModelId
        }
        val configuredProviders = providerManager.getConfiguredProviders()
        val runtimeStatus = apiKeyVaultRouter?.computeRuntimeStatus(configuredProviders)
            ?: EngineRuntimeStatus()

        val engineLabel = when {
            commercialDescriptor != null -> commercialDescriptor.modelName
            isCustomOwner -> {
                val tierLabel = FrontierEngineCatalog.liveTierLabelForEngine(normalizedCompoundId, runtimeStatus)
                "${customOwnerModel!!.displayName} (Owner Custom • $tierLabel)"
            }
            isCompound -> {
                val tierLabel = FrontierEngineCatalog.liveTierLabelForEngine(normalizedCompoundId, runtimeStatus)
                val baseName = FrontierEngineCatalog.findEngine(normalizedCompoundId)?.displayName
                    ?: CarbonFusionResearchRegistry.CARBON_FUSION_DISPLAY_NAME
                "$baseName ($tierLabel)"
            }
            else -> modelRegistry.getModelById(selectedModelId)?.modelName ?: selectedModelId
        }

        emit(
            PipelineEvent.StageStarted(
                stage = "CLASSIFIER",
                message = "${classification.category.displayName} • ${thinkingMode.displayName} • ${powerStop.displayName} ($engineLabel)",
                providers = emptyList()
            )
        )

        val healthMap = quotaManager.healthSnapshots.value
        val plan = if (commercialDescriptor != null) {
            val adapter = providerManager.getAdapter(commercialDescriptor.hostingProvider)
            val configured = adapter?.isConfigured() == true
            if (!configured) {
                emit(
                    PipelineEvent.TaskStateChanged(
                        com.example.data.models.TaskState.WAITING_FOR_AUTHORIZATION,
                        "${commercialDescriptor.modelName} is not configured with an official API key."
                    )
                )
                emit(
                    PipelineEvent.Error(
                        code = "COMMERCIAL_PROVIDER_NOT_CONFIGURED",
                        message = "${commercialDescriptor.modelName} requires an official ${commercialDescriptor.hostingProvider.displayName} API key in Settings.",
                        recoverable = true
                    )
                )
                return@flow
            }
            val authDecision = costGovernanceManager?.authorizeCall(commercialDescriptor, safePrompt)
                ?: CostAuthorizationDecision.RequiresPaidOptIn(
                    modelName = commercialDescriptor.modelName,
                    estimate = com.example.fusion.CostEstimate(0, 0, 0.0, false, "Cost governance unavailable"),
                    reason = "Commercial API execution is locked ($0.00 default guard)."
                )
            when (authDecision) {
                is CostAuthorizationDecision.ApprovedPaidBudget,
                CostAuthorizationDecision.ApprovedZeroCost -> {
                    RoutingPlan(
                        classification = classification,
                        depth = depth,
                        primaryModel = commercialDescriptor,
                        collaborators = emptyList(),
                        synthesizerModel = null,
                        fallbackChain = emptyList(),
                        ensembleMode = "SINGLE_MODEL_DIRECT"
                    )
                }
                is CostAuthorizationDecision.BudgetExceeded -> {
                    emit(
                        PipelineEvent.TaskStateChanged(
                            com.example.data.models.TaskState.WAITING_FOR_BUDGET_APPROVAL,
                            authDecision.reason
                        )
                    )
                    emit(
                        PipelineEvent.Error(
                            code = "BUDGET_EXCEEDED",
                            message = authDecision.reason,
                            recoverable = true
                        )
                    )
                    return@flow
                }
                is CostAuthorizationDecision.RequiresPaidOptIn -> {
                    emit(
                        PipelineEvent.TaskStateChanged(
                            com.example.data.models.TaskState.WAITING_FOR_AUTHORIZATION,
                            authDecision.reason
                        )
                    )
                    emit(
                        PipelineEvent.Error(
                            code = "PAID_OPT_IN_REQUIRED",
                            message = authDecision.reason,
                            recoverable = true
                        )
                    )
                    return@flow
                }
                is CostAuthorizationDecision.RequiresOwnerApproval -> {
                    emit(
                        PipelineEvent.TaskStateChanged(
                            com.example.data.models.TaskState.WAITING_FOR_AUTHORIZATION,
                            authDecision.reason
                        )
                    )
                    emit(
                        PipelineEvent.Error(
                            code = "OWNER_APPROVAL_REQUIRED",
                            message = authDecision.reason,
                            recoverable = true
                        )
                    )
                    return@flow
                }
            }
        } else {
            val basePlan = router.buildRoutingPlan(
                classification = classification,
                configuredProviders = configuredProviders,
                healthMap = healthMap,
                collaborationEnabled = collaborationEnabled,
                depth = depth,
                thinkingMode = thinkingMode,
                powerStop = powerStop,
                selectedModelId = selectedModelId,
                rawPrompt = safePrompt,
                thinkingLevelOverride = thinkingLevelOverride
            )
            // Optionally enrich MULTI_PROVIDER_MOA with authorized commercial frontier collaborators ONLY when justified (Critical / Super Extreme) + owner-approved + within budget
            val highRigour = thinkingMode == ThinkingMode.CRITICAL ||
                thinkingMode == ThinkingMode.SUPER_EXTREME ||
                powerStop != PowerStop.DEFAULT
            if (isCompound && highRigour && basePlan.ensembleMode == "MULTI_PROVIDER_MOA" && costGovernanceManager != null) {
                val maxFrontierCollabs = if (thinkingMode == ThinkingMode.SUPER_EXTREME || powerStop == PowerStop.MAXIMUM_POWER) 5 else 2
                val authorizedCommercial = CarbonFusionResearchRegistry.buildCommercialFrontierDescriptors()
                    .filter { cm ->
                        val adapterConfigured = providerManager.getAdapter(cm.hostingProvider)?.isConfigured() == true
                        adapterConfigured &&
                            costGovernanceManager.authorizeCall(cm, safePrompt) is CostAuthorizationDecision.ApprovedPaidBudget
                    }
                    .take(maxFrontierCollabs)
                if (authorizedCommercial.isNotEmpty()) {
                    val merged = (authorizedCommercial + basePlan.collaborators)
                        .distinctBy { it.internalId }
                    basePlan.copy(
                        collaborators = merged.take(TopologyPlanner.MAX_SPARSE_SPOKES)
                    )
                } else {
                    basePlan
                }
            } else {
                basePlan
            }
        }

        val languageInstruction = when (preferredLanguage) {
            "বাংলা (Bengali)" -> "Respond in natural Bengali unless asked for code or another language."
            "English" -> "Respond in English unless asked to translate."
            else -> classification.detectedLanguageHint?.let { "Match the user's language ($it)." }
        }

        val isFastRouteChat = plan.ensembleMode == "SINGLE_FAST_ROUTE" &&
            FastPathIntentClassifier.classify(safePrompt, classification) == ExecutionMode.FAST_CHAT

        val engineDirective = if (isCompound) {
            if (isFastRouteChat) {
                buildCompactIdentityMicroDirective(
                    engineId = normalizedCompoundId,
                    runtimeStatus = runtimeStatus,
                    customOwnerModel = customOwnerModel
                )
            } else {
                buildCompoundEngineDirective(
                    engineId = normalizedCompoundId,
                    thinkingMode = thinkingMode,
                    powerStop = powerStop,
                    runtimeStatus = runtimeStatus,
                    overrides = engineOverrides,
                    customOwnerModel = customOwnerModel
                )
            }
        } else {
            null
        }

        val effectivePrompt = if (
            isCompound &&
            !isFastRouteChat &&
            classification.complexity != TaskComplexity.SIMPLE
        ) {
            val effort = AdaptiveEffortMapper.mapPowerStop(powerStop, thinkingMode).let { mapped ->
                if (engineOverrides.useMaxEffortCeiling && powerStop == PowerStop.MAXIMUM_POWER) {
                    AdaptiveEffort.MAX
                } else {
                    mapped
                }
            }
            compileAdaptiveXmlPrompt(
                AdaptivePromptParams(
                    userTask = safePrompt,
                    effort = effort,
                    ownershipMode = "full-owner",
                    completionEnforced = true
                )
            )
        } else {
            safePrompt
        }

        val intentCalibration = com.example.fusion.reliability.IntentCalibrationEngine.classify(safePrompt)
        val combinedExtraDirective = com.example.fusion.reliability.AssistantToneConfig.appendToSystemInstruction(
            baseInstruction = listOfNotNull(
                memoryBlock,
                engineDirective,
                intentCalibration.systemDirective,
                studioControls.presetSystemDirective.trim().takeIf { it.isNotEmpty() },
                studioControls.customSystemInstructions.trim().takeIf { it.isNotEmpty() }?.let { "USER SYSTEM INSTRUCTIONS:\n$it" }
            ).joinToString("\n\n"),
            compactForLiveVoice = false
        )
        emitAll(
            coordinator.execute(
                prompt = effectivePrompt,
                history = safeHistory,
                imageBitmap = imageBitmap,
                plan = plan,
                languageInstruction = languageInstruction,
                thinkingMode = thinkingMode,
                powerStop = powerStop,
                targetFramework = targetFramework,
                workspaceFileCount = workspaceFileCount,
                selectedEngineLabel = engineLabel,
                extraSystemDirective = combinedExtraDirective,
                redactionsApplied = preparedContext.redactionsApplied,
                engineOverrides = engineOverrides,
                selectedModelId = selectedModelId,
                studioControls = studioControls
            )
        )
    }

    private fun buildCompoundEngineDirective(
        engineId: String,
        thinkingMode: ThinkingMode,
        powerStop: PowerStop,
        runtimeStatus: EngineRuntimeStatus,
        overrides: EngineControlOverrides,
        customOwnerModel: OwnerModelDefinition? = null
    ): String {
        val tier = runtimeStatus.activeTier
        val fusionProfile = FormulaFusionRegistry.getProfile(engineId, customOwnerModel)
        val baseDirective = when {
            customOwnerModel != null && !customOwnerModel.isBuiltIn -> buildString {
                appendLine("ENGINE IDENTITY: ${customOwnerModel.displayName} (Made by the Owner • Custom Formula, tier=${tier.label}).")
                appendLine("CUSTOM OWNER DIRECTIVE:")
                appendLine(customOwnerModel.systemDirective)
            }
            engineId == FrontierEngineId.ASTRA_6_3 -> Astra63Engine.buildCognitiveDirective(powerStop, tier, overrides)
            engineId == FrontierEngineId.NEON_4 -> Neon4Engine.buildCognitiveDirective(powerStop, tier, overrides)
            engineId == FrontierEngineId.CARBON_4 -> Carbon4Blueprints.buildCognitiveDirective(powerStop, tier, overrides)
            engineId == FrontierEngineId.OPUS_5_5 -> Opus55Engine.buildCognitiveDirective(powerStop, tier, overrides)
            engineId == FrontierEngineId.FABLE_5_2 -> Fable52Engine.buildCognitiveDirective(powerStop, tier, overrides)
            engineId == FrontierEngineId.SUPER_MIXED -> {
                val carbonDir = Carbon4Blueprints.buildCognitiveDirective(powerStop, tier, overrides)
                val neonDir = Neon4Engine.buildCognitiveDirective(powerStop, tier, overrides)
                val astraDir = Astra63Engine.buildCognitiveDirective(powerStop, tier, overrides)
                val opusDir = Opus55Engine.buildCognitiveDirective(powerStop, tier, overrides)
                val fableDir = Fable52Engine.buildCognitiveDirective(powerStop, tier, overrides)
                val effort = AdaptiveEffortMapper.mapPowerStop(powerStop, thinkingMode)
                val adaptiveModules = AdaptiveBlueprintRegistry.getBlueprints()
                    .filterNot { it.id in overrides.disabledModuleIds }
                buildString {
                    appendLine("ENGINE IDENTITY: SUPER MIXED MULTI MODEL — Parallel Mixture-of-Agents fusing Carbon 4 + Gemini 4 Neon + GPT-6.3 Astra + Claude Opus 5.5 + Fable 5.2 across all healthy active $0.00 free-tier models (effort=$effort, tier=${tier.label}).")
                    appendLine(carbonDir)
                    appendLine(neonDir)
                    appendLine(astraDir)
                    appendLine(opusDir)
                    appendLine(fableDir)
                    adaptiveModules.forEach { mod ->
                        appendLine("- [${mod.displayName}]: ${mod.systemDirective}")
                    }
                }
            }
            else -> {
                val effort = AdaptiveEffortMapper.mapPowerStop(powerStop, thinkingMode)
                val activeModules = AdaptiveBlueprintRegistry.getBlueprints()
                    .filterNot { it.id in overrides.disabledModuleIds }
                buildString {
                    appendLine("ENGINE IDENTITY: Adaptive Interleaved Compound Architecture (effort=$effort, tier=${tier.label}).")
                    activeModules.forEach { mod ->
                        appendLine("- [${mod.displayName}]: ${mod.systemDirective}")
                    }
                }
            }
        }
        return "$baseDirective\nMULTI-PROVIDER FUSION ROUTE: ${fusionProfile.engineSummary}"
    }

    private fun buildCompactIdentityMicroDirective(
        engineId: String,
        runtimeStatus: EngineRuntimeStatus,
        customOwnerModel: OwnerModelDefinition? = null
    ): String {
        val displayName = customOwnerModel?.takeIf { !it.isBuiltIn }?.displayName
            ?: FrontierEngineCatalog.findEngine(engineId)?.displayName
            ?: "SUPER MIXED MULTI MODEL"
        return "ENGINE IDENTITY: $displayName (Made by the Owner • Core Identity Micro-Directive, tier=${runtimeStatus.activeTier.label}). Respond concisely, accurately, and directly in the user's language without filler."
    }

    fun getRegistryModels() = modelRegistry.getAllModels()
}

private fun MoADepth.toThinkingMode(): ThinkingMode = when (this) {
    MoADepth.FAST -> ThinkingMode.NORMAL
    MoADepth.DEEP -> ThinkingMode.CRITICAL
    MoADepth.MAX -> ThinkingMode.SUPER_EXTREME
}
