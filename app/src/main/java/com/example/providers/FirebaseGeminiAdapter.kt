package com.example.providers

import android.content.Context
import android.util.Log
import com.example.models.HostingProvider
import com.example.thinking.NativeThinkingAdapter
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.HarmBlockThreshold
import com.google.firebase.ai.type.HarmCategory
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.SafetySetting
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "FirebaseGeminiAdapter"

/**
 * Native Firebase AI Logic adapter for Google Gemini free-tier models.
 * Secured via Firebase App Check (no API key embedded in APK).
 */
class FirebaseGeminiAdapter(
    private val appContext: Context? = null
) : AIProviderAdapter {

    override val hostingProvider: HostingProvider = HostingProvider.FIREBASE_AI_LOGIC

    private val modelCache = ConcurrentHashMap<String, GenerativeModel>()

    override fun isConfigured(): Boolean = runCatching {
        val ctx = appContext?.applicationContext ?: appContext ?: return@runCatching false
        val app = FirebaseApp.getApps(ctx).firstOrNull() ?: return@runCatching false
        val options = app.options
        options.apiKey.isNotBlank() && options.applicationId.isNotBlank()
    }.getOrDefault(false)

    private fun defaultThinkingLevelFor(modelId: String): ThinkingLevel = when {
        modelId.contains("gemma", ignoreCase = true) -> ThinkingLevel.MINIMAL
        modelId == "gemini-2.5-flash-lite" -> ThinkingLevel.MINIMAL
        else -> ThinkingLevel.LOW
    }

    private fun thinkingLevelLabel(level: ThinkingLevel): String = when (level) {
        ThinkingLevel.MINIMAL -> "MINIMAL"
        ThinkingLevel.LOW -> "LOW"
        ThinkingLevel.MEDIUM -> "MEDIUM"
        ThinkingLevel.HIGH -> "HIGH"
        else -> level.toString()
    }

    private fun buildSafetySettings(modelId: String, thresholdRaw: String): List<SafetySetting> {
        if (!com.example.fusion.reliability.ApiSafetyConfig.shouldAttachSafetySettings(hostingProvider, modelId)) {
            return emptyList()
        }
        val threshold = com.example.fusion.reliability.GeminiSafetyThreshold.fromRaw(thresholdRaw)
        val sdkThreshold = when (threshold) {
            com.example.fusion.reliability.GeminiSafetyThreshold.BLOCK_MEDIUM_AND_ABOVE -> HarmBlockThreshold.MEDIUM_AND_ABOVE
            com.example.fusion.reliability.GeminiSafetyThreshold.BLOCK_ONLY_HIGH -> HarmBlockThreshold.ONLY_HIGH
        }
        return listOf(
            SafetySetting(HarmCategory.HARASSMENT, sdkThreshold),
            SafetySetting(HarmCategory.HATE_SPEECH, sdkThreshold),
            SafetySetting(HarmCategory.SEXUALLY_EXPLICIT, sdkThreshold),
            SafetySetting(HarmCategory.DANGEROUS_CONTENT, sdkThreshold)
        )
    }

    private fun getOrCreateModel(
        modelId: String,
        systemInstruction: String?,
        thinkingLevel: ThinkingLevel? = defaultThinkingLevelFor(modelId),
        safetyThresholdRaw: String = com.example.fusion.reliability.ApiSafetyConfig.DEFAULT_THRESHOLD.name
    ): GenerativeModel {
        val isGemma = modelId.contains("gemma", ignoreCase = true)
        val effectiveLevel = if (isGemma) {
            if (thinkingLevel == ThinkingLevel.MINIMAL || thinkingLevel == null) ThinkingLevel.MINIMAL else ThinkingLevel.HIGH
        } else {
            thinkingLevel
        }
        val levelLabel = effectiveLevel?.let { thinkingLevelLabel(it) } ?: "NONE"
        val normalizedSafety = com.example.fusion.reliability.GeminiSafetyThreshold.fromRaw(safetyThresholdRaw).apiValue
        val cacheKey = "$modelId::$levelLabel::$normalizedSafety::${systemInstruction.orEmpty().hashCode()}"
        return modelCache.getOrPut(cacheKey) {
            val genConfig = if (effectiveLevel != null) {
                generationConfig {
                    thinkingConfig = thinkingConfig {
                        this.thinkingLevel = effectiveLevel
                    }
                }
            } else {
                generationConfig {}
            }
            Firebase.ai.generativeModel(
                modelName = modelId,
                generationConfig = genConfig,
                safetySettings = buildSafetySettings(modelId, normalizedSafety),
                systemInstruction = systemInstruction?.takeIf { it.isNotBlank() }?.let { sys ->
                    content { text(sys) }
                }
            )
        }
    }

    override suspend fun testConnection(): ConnectionTestResult {
        val start = System.currentTimeMillis()
        return try {
            val testModel = getOrCreateModel("gemini-2.5-flash-lite", null, ThinkingLevel.MINIMAL)
            val response = withTimeout(15_000L) {
                testModel.generateContent("Respond with OK.")
            }
            val latency = System.currentTimeMillis() - start
            val text = response.text.orEmpty().trim()
            if (text.isNotEmpty()) {
                ConnectionTestResult(
                    success = true,
                    message = "Connected via Firebase AI Logic + App Check (${latency}ms).",
                    latencyMs = latency,
                    quotaNote = QUOTA_UNAVAILABLE_MSG
                )
            } else {
                ConnectionTestResult(
                    success = false,
                    message = "Firebase AI Logic returned an empty response.",
                    latencyMs = latency
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val latency = System.currentTimeMillis() - start
            Log.e(TAG, "Firebase Gemini connection test failed", e)
            val mapped = mapException(e)
            ConnectionTestResult(
                success = false,
                message = mapped.message,
                latencyMs = latency
            )
        }
    }

    override fun streamChat(request: ProviderRequest): Flow<ProviderStreamEvent> = flow {
        val start = System.currentTimeMillis()
        val reasoningCfg = NativeThinkingAdapter.resolveForModel(
            model = request.model,
            thinkingMode = request.thinkingMode,
            powerStop = request.powerStop
        )
        val isGemma = request.model.officialModelId.contains("gemma", ignoreCase = true)
        val resolvedThinkingLevel = if (isGemma) {
            if (reasoningCfg.firebaseThinkingLevel == ThinkingLevel.MINIMAL || reasoningCfg.firebaseThinkingLevel == null) {
                ThinkingLevel.MINIMAL
            } else {
                ThinkingLevel.HIGH
            }
        } else {
            reasoningCfg.firebaseThinkingLevel ?: defaultThinkingLevelFor(request.model.officialModelId)
        }
        try {
            val result = withTimeout(request.timeoutMs) {
                val model = getOrCreateModel(
                    modelId = request.model.officialModelId,
                    systemInstruction = request.systemInstruction,
                    thinkingLevel = resolvedThinkingLevel,
                    safetyThresholdRaw = request.geminiSafetyThreshold
                )
                val fullBuffer = StringBuilder()
                var lastFinishReason: String? = null
                var lastPromptBlockReason: String? = null

                val streamFlow = if (request.imageBitmap != null) {
                    val promptContent = content {
                        image(request.imageBitmap)
                        text(request.prompt)
                    }
                    model.generateContentStream(promptContent)
                } else if (request.history.isNotEmpty()) {
                    val geminiHistory: List<Content> = request.history.takeLast(12).map { turn ->
                        val mappedRole = if (turn.role == "user") "user" else "model"
                        content(mappedRole) { text(turn.text) }
                    }
                    val chat = model.startChat(history = geminiHistory)
                    chat.sendMessageStream(request.prompt)
                } else {
                    model.generateContentStream(request.prompt)
                }

                streamFlow.collect { chunk ->
                    chunk.promptFeedback?.blockReason?.name?.takeIf { it.isNotBlank() }?.let {
                        lastPromptBlockReason = it
                    }
                    chunk.candidates.firstOrNull()?.finishReason?.name?.takeIf { it.isNotBlank() }?.let {
                        lastFinishReason = it
                    }
                    val delta = chunk.text
                    if (!delta.isNullOrEmpty()) {
                        fullBuffer.append(delta)
                        emit(ProviderStreamEvent.TextDelta(delta))
                    }
                }

                val finalText = fullBuffer.toString()
                if (finalText.isBlank()) {
                    val isBlocked = com.example.fusion.reliability.ApiSafetyConfig.isSafetyFinishReason(lastFinishReason) ||
                        (!lastPromptBlockReason.isNullOrBlank() && lastPromptBlockReason != "BLOCK_REASON_UNSPECIFIED")
                    if (isBlocked) {
                        val reason = lastPromptBlockReason ?: lastFinishReason ?: "SAFETY"
                        throw ProviderException(
                            httpCode = 200,
                            isTransient = false,
                            isSafetyBlock = true,
                            finishReason = lastFinishReason,
                            promptBlockReason = lastPromptBlockReason,
                            message = "Firebase Gemini stopped response due to upstream safety filter ($reason)."
                        )
                    }
                    throw ProviderException(
                        httpCode = null,
                        isTransient = true,
                        message = "Gemini returned an empty response."
                    )
                }
                ProviderCompletionResult(
                    text = finalText,
                    promptTokens = null,
                    completionTokens = null,
                    quotaNote = QUOTA_UNAVAILABLE_MSG,
                    latencyMs = System.currentTimeMillis() - start,
                    appliedReasoningConfig = reasoningCfg.appliedModeLabel,
                    serverReturnedModelId = request.model.officialModelId,
                    rawServerModelId = null,
                    finishReason = lastFinishReason,
                    promptBlockReason = lastPromptBlockReason
                )
            }
            emit(ProviderStreamEvent.Completed(result))
        } catch (e: TimeoutCancellationException) {
            throw ProviderException(
                httpCode = 504,
                isTransient = true,
                message = "Gemini request timed out after ${request.timeoutMs}ms.",
                cause = e
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: ProviderException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Firebase Gemini streamChat failed", e)
            throw mapException(e)
        }
    }

    override suspend fun generateChat(request: ProviderRequest): ProviderCompletionResult {
        var completion: ProviderCompletionResult? = null
        streamChat(request).collect { event ->
            if (event is ProviderStreamEvent.Completed) {
                completion = event.result
            }
        }
        return completion ?: throw ProviderException(
            httpCode = null,
            isTransient = true,
            message = "Gemini completed without output."
        )
    }

    override suspend fun fetchModelCatalog(): Result<List<RemoteModelDescriptor>> {
        // Firebase AI Logic client SDK does not expose a dynamic /models REST catalog endpoint;
        // models are maintained via official Firebase AI Logic documentation & registry checks.
        return Result.success(
            listOf(
                RemoteModelDescriptor("gemini-3.8-flash", 0.0, 0.0, 1_048_576),
                RemoteModelDescriptor("gemini-2.5-pro", 0.0, 0.0, 1_048_576),
                RemoteModelDescriptor("gemini-2.5-flash", 0.0, 0.0, 1_048_576),
                RemoteModelDescriptor("gemini-2.5-flash-lite", 0.0, 0.0, 1_048_576),
                RemoteModelDescriptor("gemma-3-27b-it", 0.0, 0.0, 131_072)
            )
        )
    }

    private fun mapException(e: Exception): ProviderException {
        val msg = e.message.orEmpty()
        val lower = msg.lowercase()
        return when {
            e is TimeoutCancellationException || e is RequestTimeoutException -> ProviderException(
                httpCode = 504,
                isTransient = true,
                message = "Gemini request timed out. Please try again.",
                cause = e
            )
            e is QuotaExceededException || "429" in lower || "quota" in lower || "resource_exhausted" in lower ->
                ProviderException(
                    httpCode = 429,
                    isRateLimit = true,
                    isTransient = true,
                    message = "Gemini free-tier rate limit reached (HTTP 429). Wait briefly or use another free provider.",
                    cause = e
                )
            "app check" in lower || "403" in lower -> ProviderException(
                httpCode = 403,
                isAuthFailure = true,
                isTransient = false,
                message = "Firebase App Check attestation error (HTTP 403): ${msg.ifBlank { "Verify App Check registration." }}",
                cause = e
            )
            e is ServerException && ("503" in lower || "504" in lower || "unavailable" in lower || "overloaded" in lower) ->
                ProviderException(
                    httpCode = 503,
                    isTransient = true,
                    message = "Gemini service temporarily busy (503). Failing over.",
                    cause = e
                )
            "400" in lower -> ProviderException(
                httpCode = 400,
                isTransient = false,
                message = "Invalid request sent to Gemini (HTTP 400): $msg",
                cause = e
            )
            else -> {
                val exClass = e.javaClass.simpleName
                val clean = msg.ifBlank { "Firebase Gemini service error" }
                ProviderException(
                    httpCode = 500,
                    isTransient = true,
                    message = "Firebase Gemini ($exClass): $clean",
                    cause = e
                )
            }
        }
    }
}
