package com.example.fusion

import android.graphics.Bitmap
import com.example.data.models.MoADepth
import com.example.data.models.PipelineEvent
import com.example.data.models.PowerStop
import com.example.data.models.TargetFramework
import com.example.data.models.ThinkingMode
import com.example.orchestration.SuperMixedEngine
import com.example.providers.ChatTurn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/**
 * CARBON FUSION — Unified AI System Core
 * Orchestrates multi-model execution, reasoning policies, critical analysis,
 * deep research, and strict $0.00 cost guarding.
 */
class CarbonFusionCore(
    private val superMixedEngine: SuperMixedEngine,
    private val capabilityRegistry: CapabilityRegistry,
    private val reasoningPolicyEngine: ReasoningPolicyEngine,
    private val auditService: ExecutionAuditService
) {
    fun executeFusion(
        prompt: String,
        history: List<ChatTurn>,
        imageBitmap: Bitmap? = null,
        collaborationEnabled: Boolean = true,
        depth: MoADepth = MoADepth.DEEP,
        thinkingMode: ThinkingMode = depth.toThinkingMode(),
        powerStop: PowerStop = PowerStop.DEFAULT,
        targetFramework: TargetFramework = TargetFramework.WEB_APP_GAME,
        workspaceFileCount: Int = 0,
        selectedModelId: String = com.example.orchestration.IntelligentRouter.SUPER_MIXED_ENGINE_ID,
        preferredLanguage: String? = null
    ): Flow<PipelineEvent> = flow {
        auditService.recordAudit("Executing Carbon Fusion prompt: ${prompt.take(40)}... [Thinking: ${thinkingMode.name}, Power: ${powerStop.name}]")
        val policy = reasoningPolicyEngine.resolvePolicy(thinkingMode, powerStop)
        auditService.recordAudit("Resolved Reasoning Policy: $policy")

        emitAll(
            superMixedEngine.processPrompt(
                prompt = prompt,
                history = history,
                imageBitmap = imageBitmap,
                collaborationEnabled = collaborationEnabled,
                depth = depth,
                thinkingMode = thinkingMode,
                powerStop = powerStop,
                targetFramework = targetFramework,
                workspaceFileCount = workspaceFileCount,
                selectedModelId = selectedModelId,
                preferredLanguage = preferredLanguage
            )
        )
    }

    fun getCapabilities(): List<String> = capabilityRegistry.getSupportedCapabilities()

    fun getAuditLogs(): List<String> = auditService.getLogs()
}

private fun MoADepth.toThinkingMode(): ThinkingMode = when (this) {
    MoADepth.FAST -> ThinkingMode.NORMAL
    MoADepth.DEEP -> ThinkingMode.CRITICAL
    MoADepth.MAX -> ThinkingMode.SUPER_EXTREME
}
