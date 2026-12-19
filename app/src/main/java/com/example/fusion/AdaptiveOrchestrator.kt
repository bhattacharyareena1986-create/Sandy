package com.example.fusion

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
 * Interleaved Lead-Agent & Subagent Orchestrator
 * Coordinates subagent delegation, adaptive thinking, anti-stop completion gate, and real-time narration.
 */
class AdaptiveOrchestrator(
    private val superMixedEngine: SuperMixedEngine,
    private val auditService: ExecutionAuditService
) {
    fun executeAdaptiveFusion(
        prompt: String,
        history: List<ChatTurn>,
        imageBitmap: android.graphics.Bitmap? = null,
        collaborationEnabled: Boolean = true,
        depth: MoADepth = MoADepth.DEEP,
        thinkingMode: ThinkingMode = depth.toThinkingMode(),
        powerStop: PowerStop = PowerStop.DEFAULT,
        targetFramework: TargetFramework = TargetFramework.WEB_APP_GAME,
        workspaceFileCount: Int = 0,
        selectedModelId: String = com.example.orchestration.IntelligentRouter.SUPER_MIXED_ENGINE_ID,
        preferredLanguage: String? = null
    ): Flow<PipelineEvent> = flow {
        val effort = AdaptiveEffortMapper.mapPowerStop(powerStop, thinkingMode)
        auditService.recordAudit("Adaptive Lead-Agent dispatched task with effort '$effort': ${prompt.take(40)}...")

        val compiledXml = compileAdaptiveXmlPrompt(
            AdaptivePromptParams(
                userTask = prompt,
                effort = effort,
                ownershipMode = "full-owner",
                completionEnforced = true
            )
        )
        auditService.recordAudit("Compiled Adaptive XML Prompt length: ${compiledXml.length} chars")

        emitAll(
            superMixedEngine.processPrompt(
                prompt = compiledXml,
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
}

private fun MoADepth.toThinkingMode(): ThinkingMode = when (this) {
    MoADepth.FAST -> ThinkingMode.NORMAL
    MoADepth.DEEP -> ThinkingMode.CRITICAL
    MoADepth.MAX -> ThinkingMode.SUPER_EXTREME
}
