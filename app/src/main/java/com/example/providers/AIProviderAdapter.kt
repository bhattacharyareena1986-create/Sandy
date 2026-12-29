package com.example.providers

import android.graphics.Bitmap
import com.example.data.models.PowerStop
import com.example.data.models.ThinkingMode
import com.example.models.HostingProvider
import com.example.models.RegisteredModel
import kotlinx.coroutines.flow.Flow
import java.util.UUID

const val QUOTA_UNAVAILABLE_MSG = "Quota information unavailable from provider."

data class ChatTurn(
    val role: String, // "user" or "assistant"
    val text: String
)

data class StudioRequestControls(
    val temperature: Double? = null,
    val maxOutputTokens: Int? = null,
    val reasoningEnabled: Boolean? = null,
    val jsonOutputMode: Boolean = false,
    val customSystemInstructions: String = "",
    val presetSystemDirective: String = "",
    val geminiSafetyThreshold: String = com.example.fusion.reliability.ApiSafetyConfig.DEFAULT_THRESHOLD.name
) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<StudioRequestControls>
}

data class ProviderRequest(
    val model: RegisteredModel,
    val prompt: String,
    val history: List<ChatTurn> = emptyList(),
    val systemInstruction: String? = null,
    val imageBitmap: Bitmap? = null,
    val timeoutMs: Long = 30_000L,
    val thinkingMode: ThinkingMode = ThinkingMode.NORMAL,
    val powerStop: PowerStop = PowerStop.DEFAULT,
    val requestId: String = UUID.randomUUID().toString(),
    val astraPersistentMode: Boolean = false,
    val previousInteractionId: String? = null,
    val isBuildMode: Boolean = false,
    val temperature: Double? = null,
    val maxOutputTokens: Int? = null,
    val reasoningEnabled: Boolean? = null,
    val jsonOutputMode: Boolean = false,
    val strictProvider: Boolean = false,
    val geminiSafetyThreshold: String = com.example.fusion.reliability.ApiSafetyConfig.DEFAULT_THRESHOLD.name
)

sealed interface ProviderStreamEvent {
    data class ThinkingDelta(val delta: String) : ProviderStreamEvent
    data class TextDelta(val delta: String) : ProviderStreamEvent
    data class Completed(val result: ProviderCompletionResult) : ProviderStreamEvent
}

data class ProviderCompletionResult(
    val text: String,
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    val quotaNote: String = QUOTA_UNAVAILABLE_MSG,
    val latencyMs: Long = 0L,
    val appliedReasoningConfig: String = "Default",
    val serverReturnedModelId: String? = null,
    val rawServerModelId: String? = null,
    val gatewayProvider: String? = null,
    val gatewayModel: String? = null,
    val gatewayFallbackCount: Int = 0,
    val gatewayCacheStatus: String? = null,
    val viaSmartGateway: Boolean = false,
    val gatewayAuthStage: String? = null,
    val gatewayAuthMode: String? = null,
    val gatewayReasoningApplied: String? = null,
    val gatewayMaxTokens: Int? = null,
    val finishReason: String? = null,
    val promptBlockReason: String? = null
)

data class ConnectionTestResult(
    val success: Boolean,
    val message: String,
    val latencyMs: Long,
    val quotaNote: String = QUOTA_UNAVAILABLE_MSG,
    val httpCode: Int? = null
)

data class ModelProbeResult(
    val modelId: String,
    val success: Boolean,
    val httpCode: Int?,
    val message: String,
    val latencyMs: Long
)

data class RemoteModelDescriptor(
    val id: String,
    val promptPrice: Double?,
    val completionPrice: Double?,
    val contextLength: Int?
)

data class OpenRouterKeyQuota(
    val freeDailyRemaining: Int?,
    val freeDailyLimit: Int?
)

class ProviderException(
    val httpCode: Int?,
    val isRateLimit: Boolean = false,
    val isAuthFailure: Boolean = false,
    val isTransient: Boolean = false,
    val retryAfterSeconds: Long? = null,
    val rateLimitHeadersSummary: String? = null,
    val isGatewayFallbackEligible: Boolean = false,
    val isSafetyBlock: Boolean = false,
    val finishReason: String? = null,
    val promptBlockReason: String? = null,
    override val message: String,
    override val cause: Throwable? = null
) : Exception(message, cause)

interface AIProviderAdapter {
    val hostingProvider: HostingProvider
    fun isConfigured(): Boolean
    suspend fun testConnection(): ConnectionTestResult
    fun streamChat(request: ProviderRequest): Flow<ProviderStreamEvent>
    suspend fun generateChat(request: ProviderRequest): ProviderCompletionResult
    suspend fun fetchModelCatalog(): Result<List<RemoteModelDescriptor>>
    suspend fun probeModelAccess(modelId: String): ModelProbeResult {
        val conn = testConnection()
        return ModelProbeResult(
            modelId = modelId,
            success = conn.success,
            httpCode = conn.httpCode,
            message = conn.message,
            latencyMs = conn.latencyMs
        )
    }
}
