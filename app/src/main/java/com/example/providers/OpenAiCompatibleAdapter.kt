package com.example.providers

import com.example.models.HostingProvider
import com.example.thinking.NativeThinkingAdapter
import com.example.thinking.ProviderReasoningConfiguration
import com.example.thinking.RequestParameterSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSource
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

/**
 * Genuine HTTP + SSE streaming adapter for OpenAI-compatible free-tier providers:
 * Groq, OpenRouter (:free), Hugging Face Inference Router, and Mistral Free Tier.
 * Never logs Authorization headers or raw API keys.
 */
class OpenAiCompatibleAdapter(
    override val hostingProvider: HostingProvider,
    private val apiKeyProvider: () -> String?,
    private val baseUrl: String = hostingProvider.defaultBaseUrl,
    private val baseClient: OkHttpClient = defaultOkHttpClient()
) : AIProviderAdapter {

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    override fun isConfigured(): Boolean = !apiKeyProvider().isNullOrBlank()

    private fun normalizedBaseUrl(): String =
        if (baseUrl.endsWith("/")) baseUrl.dropLast(1) else baseUrl

    private fun buildClient(timeoutMs: Long): OkHttpClient =
        baseClient.newBuilder()
            .connectTimeout(15_000L, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(15_000L, TimeUnit.MILLISECONDS)
            .build()

    override suspend fun testConnection(): ConnectionTestResult = withContext(Dispatchers.IO) {
        val key = apiKeyProvider()?.trim().orEmpty()
        if (key.isEmpty()) {
            return@withContext ConnectionTestResult(
                success = false,
                message = "No API key configured for ${hostingProvider.displayName}.",
                latencyMs = 0L
            )
        }
        val start = System.currentTimeMillis()
        val request = Request.Builder()
            .url("${normalizedBaseUrl()}/models")
            .get()
            .header("Authorization", "Bearer $key")
            .applyOpenRouterHeadersIfNeeded()
            .build()

        val client = buildClient(12_000L)
        try {
            client.newCall(request).execute().use { response ->
                val latency = System.currentTimeMillis() - start
                val quotaNote = extractQuotaNote(response.headers)
                if (response.isSuccessful) {
                    ConnectionTestResult(
                        success = true,
                        message = "Connected to ${hostingProvider.displayName} (HTTP ${response.code}, ${latency}ms).",
                        latencyMs = latency,
                        quotaNote = quotaNote
                    )
                } else {
                    val mapped = mapHttpFailure(response.code, response.headers, response.body?.string().orEmpty())
                    ConnectionTestResult(
                        success = false,
                        message = mapped.message,
                        latencyMs = latency,
                        quotaNote = quotaNote
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val latency = System.currentTimeMillis() - start
            ConnectionTestResult(
                success = false,
                message = "Connection error: ${e.localizedMessage ?: e::class.java.simpleName}",
                latencyMs = latency
            )
        }
    }

    override fun streamChat(request: ProviderRequest): Flow<ProviderStreamEvent> = flow {
        val key = apiKeyProvider()?.trim().orEmpty()
        if (key.isEmpty()) {
            throw ProviderException(
                httpCode = 401,
                isAuthFailure = true,
                message = "${hostingProvider.displayName} is not configured."
            )
        }
        if (request.imageBitmap != null) {
            throw ProviderException(
                httpCode = 400,
                isTransient = false,
                message = "${request.model.modelName} does not support image attachments."
            )
        }

        val start = System.currentTimeMillis()
        val reasoningCfg = NativeThinkingAdapter.resolveForModel(
            model = request.model,
            thinkingMode = request.thinkingMode,
            powerStop = request.powerStop
        )
        val payload = buildChatPayload(request, stream = true, reasoningConfig = reasoningCfg)
        val httpRequest = Request.Builder()
            .url("${normalizedBaseUrl()}/chat/completions")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("Authorization", "Bearer $key")
            .header("Accept", "text/event-stream")
            .applyOpenRouterHeadersIfNeeded()
            .build()

        val call = buildClient(request.timeoutMs).newCall(httpRequest)
        val cancelHandle = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                call.cancel()
            }
        }
        try {
            call.execute().use { response ->
                val quotaNote = extractQuotaNote(response.headers)
                if (!response.isSuccessful) {
                    val errBody = response.body?.string().orEmpty()
                    throw mapHttpFailure(response.code, response.headers, errBody)
                }

                val body = response.body ?: throw ProviderException(
                    httpCode = 500,
                    isTransient = true,
                    message = "${hostingProvider.displayName} returned an empty response body."
                )

                val contentType = response.header("Content-Type").orEmpty().lowercase()
                val textBuffer = StringBuilder()
                val reasoningBuffer = StringBuilder()
                var promptTokens: Int? = null
                var completionTokens: Int? = null
                var returnedModelId: String? = null

                if ("text/event-stream" in contentType || "stream" in contentType) {
                    val source: BufferedSource = body.source()
                    while (!source.exhausted()) {
                        val line = source.readUtf8Line() ?: break
                        val trimmed = line.trim()
                        if (!trimmed.startsWith("data:")) continue
                        val dataPayload = trimmed.removePrefix("data:").trim()
                        if (dataPayload == "[DONE]") break
                        if (dataPayload.isEmpty()) continue

                        val chunkJson = runCatching { JSONObject(dataPayload) }.getOrNull() ?: continue
                        chunkJson.optString("model", "").takeIf { it.isNotBlank() }?.let {
                            returnedModelId = it
                        }
                        chunkJson.optJSONObject("usage")?.let { usage ->
                            if (usage.has("prompt_tokens")) promptTokens = usage.optInt("prompt_tokens")
                            if (usage.has("completion_tokens")) completionTokens = usage.optInt("completion_tokens")
                        }

                        val choices = chunkJson.optJSONArray("choices") ?: continue
                        if (choices.length() == 0) continue
                        val firstChoice = choices.optJSONObject(0) ?: continue
                        val deltaObj = firstChoice.optJSONObject("delta")
                        val contentDelta = deltaObj?.optString("content", "").orEmpty()
                        val reasoningDelta = deltaObj?.optString("reasoning_content", "").orEmpty()
                            .ifBlank { deltaObj?.optString("reasoning", "").orEmpty() }
                        if (reasoningDelta.isNotEmpty()) {
                            reasoningBuffer.append(reasoningDelta)
                            emit(ProviderStreamEvent.ThinkingDelta(reasoningDelta))
                        }
                        if (contentDelta.isNotEmpty()) {
                            textBuffer.append(contentDelta)
                            emit(ProviderStreamEvent.TextDelta(contentDelta))
                        }
                    }
                } else {
                    // Graceful fallback if provider responds with standard JSON despite stream=true
                    val rawJson = body.string()
                    val parsed = parseUnaryJson(rawJson)
                    promptTokens = parsed.promptTokens
                    completionTokens = parsed.completionTokens
                    returnedModelId = parsed.modelId
                    if (parsed.reasoningText.isNotEmpty()) {
                        reasoningBuffer.append(parsed.reasoningText)
                        emit(ProviderStreamEvent.ThinkingDelta(parsed.reasoningText))
                    }
                    if (parsed.text.isNotEmpty()) {
                        textBuffer.append(parsed.text)
                        emit(ProviderStreamEvent.TextDelta(parsed.text))
                    }
                }

                val finalText = textBuffer.toString()
                if (finalText.isBlank()) {
                    if (reasoningBuffer.isNotBlank()) {
                        throw ProviderException(
                            httpCode = 200,
                            isTransient = true,
                            message = "REASONING_TRUNCATED: ${hostingProvider.displayName} returned reasoning tokens without final content."
                        )
                    }
                    throw ProviderException(
                        httpCode = 200,
                        isTransient = true,
                        message = "EMPTY_RESPONSE: ${hostingProvider.displayName} completed without generating text."
                    )
                }

                emit(
                    ProviderStreamEvent.Completed(
                        ProviderCompletionResult(
                            text = finalText,
                            promptTokens = promptTokens,
                            completionTokens = completionTokens,
                            quotaNote = quotaNote,
                            latencyMs = System.currentTimeMillis() - start,
                            appliedReasoningConfig = reasoningCfg.appliedModeLabel,
                            serverReturnedModelId = returnedModelId ?: request.model.officialModelId,
                            rawServerModelId = returnedModelId
                        )
                    )
                )
            }
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        } catch (e: ProviderException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw ProviderException(
                httpCode = 504,
                isTransient = true,
                message = "${hostingProvider.displayName} timed out after ${request.timeoutMs}ms.",
                cause = e
            )
        } catch (e: IOException) {
            throw ProviderException(
                httpCode = 503,
                isTransient = true,
                message = "Network error communicating with ${hostingProvider.displayName}: ${e.localizedMessage ?: "IO error"}",
                cause = e
            )
        } finally {
            cancelHandle?.dispose()
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun generateChat(request: ProviderRequest): ProviderCompletionResult =
        withContext(Dispatchers.IO) {
            val key = apiKeyProvider()?.trim().orEmpty()
            if (key.isEmpty()) {
                throw ProviderException(
                    httpCode = 401,
                    isAuthFailure = true,
                    message = "${hostingProvider.displayName} is not configured."
                )
            }
            val start = System.currentTimeMillis()
            val reasoningCfg = NativeThinkingAdapter.resolveForModel(
                model = request.model,
                thinkingMode = request.thinkingMode,
                powerStop = request.powerStop
            )
            val payload = buildChatPayload(request, stream = false, reasoningConfig = reasoningCfg)
            val httpRequest = Request.Builder()
                .url("${normalizedBaseUrl()}/chat/completions")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .header("Authorization", "Bearer $key")
                .applyOpenRouterHeadersIfNeeded()
                .build()

            val call = buildClient(request.timeoutMs).newCall(httpRequest)
            val cancelHandle = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.invokeOnCompletion { cause ->
                if (cause is CancellationException) {
                    call.cancel()
                }
            }
            try {
                call.execute().use { response ->
                    val quotaNote = extractQuotaNote(response.headers)
                    val bodyStr = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throw mapHttpFailure(response.code, response.headers, bodyStr)
                    }
                    val parsed = parseUnaryJson(bodyStr)
                    if (parsed.text.isBlank()) {
                        if (parsed.reasoningText.isNotBlank()) {
                            throw ProviderException(
                                httpCode = 200,
                                isTransient = true,
                                message = "REASONING_TRUNCATED: ${hostingProvider.displayName} exhausted tokens in reasoning without emitting content."
                            )
                        }
                        throw ProviderException(
                            httpCode = 200,
                            isTransient = true,
                            message = "EMPTY_RESPONSE: ${hostingProvider.displayName} returned an empty response."
                        )
                    }
                    ProviderCompletionResult(
                        text = parsed.text,
                        promptTokens = parsed.promptTokens,
                        completionTokens = parsed.completionTokens,
                        quotaNote = quotaNote,
                        latencyMs = System.currentTimeMillis() - start,
                        appliedReasoningConfig = reasoningCfg.appliedModeLabel,
                        serverReturnedModelId = parsed.modelId ?: request.model.officialModelId,
                        rawServerModelId = parsed.modelId
                    )
                }
            } catch (e: CancellationException) {
                call.cancel()
                throw e
            } catch (e: ProviderException) {
                throw e
            } catch (e: SocketTimeoutException) {
                throw ProviderException(
                    httpCode = 504,
                    isTransient = true,
                    message = "${hostingProvider.displayName} timed out.",
                    cause = e
                )
            } catch (e: IOException) {
                throw ProviderException(
                    httpCode = 503,
                    isTransient = true,
                    message = "Network error communicating with ${hostingProvider.displayName}.",
                    cause = e
                )
            } finally {
                cancelHandle?.dispose()
            }
        }

    override suspend fun fetchModelCatalog(): Result<List<RemoteModelDescriptor>> =
        withContext(Dispatchers.IO) {
            val key = apiKeyProvider()?.trim().orEmpty()
            val requestBuilder = Request.Builder()
                .url("${normalizedBaseUrl()}/models")
                .get()
                .applyOpenRouterHeadersIfNeeded()

            if (key.isNotEmpty()) {
                requestBuilder.header("Authorization", "Bearer $key")
            }

            try {
                buildClient(12_000L).newCall(requestBuilder.build()).execute().use { response ->
                    val bodyStr = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        return@withContext Result.failure(
                            mapHttpFailure(response.code, response.headers, bodyStr)
                        )
                    }
                    val root = JSONObject(bodyStr)
                    val data = root.optJSONArray("data") ?: JSONArray()
                    val descriptors = buildList {
                        for (i in 0 until data.length()) {
                            val item = data.optJSONObject(i) ?: continue
                            val id = item.optString("id", "").trim()
                            if (id.isEmpty()) continue
                            val pricingObj = item.optJSONObject("pricing")
                            val promptPrice = pricingObj?.optString("prompt")?.toDoubleOrNull()
                            val completionPrice = pricingObj?.optString("completion")?.toDoubleOrNull()
                            val contextLen = item.optInt("context_length", 0).takeIf { it > 0 }
                            add(RemoteModelDescriptor(id, promptPrice, completionPrice, contextLen))
                        }
                    }
                    Result.success(descriptors)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun fetchOpenRouterKeyQuota(): OpenRouterKeyQuota? = withContext(Dispatchers.IO) {
        if (hostingProvider != HostingProvider.OPENROUTER_FREE) return@withContext null
        val key = apiKeyProvider()?.trim().orEmpty()
        if (key.isEmpty()) return@withContext null
        val request = Request.Builder()
            .url("${normalizedBaseUrl()}/key")
            .get()
            .header("Authorization", "Bearer $key")
            .applyOpenRouterHeadersIfNeeded()
            .build()
        runCatching {
            buildClient(10_000L).newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val raw = response.body?.string().orEmpty()
                val data = JSONObject(raw).optJSONObject("data") ?: return@use null
                val freeObj = data.optJSONObject("free_model_daily_requests")
                val rem = freeObj?.takeIf { it.has("remaining") }?.optInt("remaining")
                val lim = freeObj?.takeIf { it.has("limit") }?.optInt("limit")
                if (rem != null || lim != null) OpenRouterKeyQuota(rem, lim) else null
            }
        }.getOrNull()
    }

    private data class ParsedUnaryResponse(
        val text: String,
        val reasoningText: String,
        val promptTokens: Int?,
        val completionTokens: Int?,
        val modelId: String?
    )

    private fun buildChatPayload(
        request: ProviderRequest,
        stream: Boolean,
        reasoningConfig: ProviderReasoningConfiguration? = null
    ): JSONObject {
        val messages = JSONArray()
        request.systemInstruction?.takeIf { it.isNotBlank() }?.let { sys ->
            messages.put(JSONObject().put("role", "system").put("content", sys))
        }
        request.history.takeLast(12).forEach { turn ->
            messages.put(
                JSONObject()
                    .put("role", if (turn.role == "user") "user" else "assistant")
                    .put("content", turn.text)
            )
        }
        messages.put(JSONObject().put("role", "user").put("content", request.prompt))

        val requestedEffort = reasoningConfig?.openAiReasoningEffort
            ?: if (reasoningConfig?.openRouterReasoningEnabled == true) "medium" else null
        val sanitized = RequestParameterSanitizer.sanitize(
            provider = hostingProvider,
            officialModelId = request.model.officialModelId,
            requestedEffort = requestedEffort,
            isBuildMode = request.isBuildMode,
            jsonModeOrToolsEnabled = false
        )

        return JSONObject()
            .put("model", request.model.officialModelId)
            .put("messages", messages)
            .put("stream", stream)
            .put("temperature", 0.4)
            .apply {
                RequestParameterSanitizer.applyToOpenAiPayload(this, sanitized)
            }
    }

    private fun parseUnaryJson(rawJson: String): ParsedUnaryResponse {
        val root = JSONObject(rawJson)
        val modelId = root.optString("model", "").takeIf { it.isNotBlank() }
        val choices = root.optJSONArray("choices") ?: JSONArray()
        var contentText = ""
        var reasoningText = ""
        if (choices.length() > 0) {
            val msgObj = choices.optJSONObject(0)?.optJSONObject("message")
            contentText = msgObj?.optString("content", "").orEmpty()
            reasoningText = msgObj?.optString("reasoning_content", "").orEmpty()
                .ifBlank { msgObj?.optString("reasoning", "").orEmpty() }
        }
        val usage = root.optJSONObject("usage")
        val promptTokens = usage?.takeIf { it.has("prompt_tokens") }?.optInt("prompt_tokens")
        val completionTokens = usage?.takeIf { it.has("completion_tokens") }?.optInt("completion_tokens")
        return ParsedUnaryResponse(contentText, reasoningText, promptTokens, completionTokens, modelId)
    }

    private fun extractQuotaNote(headers: okhttp3.Headers): String {
        val remReq = headers["x-ratelimit-remaining-requests"]
        val limReq = headers["x-ratelimit-limit-requests"]
        val remTok = headers["x-ratelimit-remaining-tokens"]
        val resetReq = headers["x-ratelimit-reset-requests"]
        val parts = mutableListOf<String>()
        if (!remReq.isNullOrBlank()) {
            parts.add(if (!limReq.isNullOrBlank()) "Requests left: $remReq/$limReq" else "Requests left: $remReq")
        }
        if (!remTok.isNullOrBlank()) {
            parts.add("Tokens left: $remTok")
        }
        if (!resetReq.isNullOrBlank()) {
            parts.add("Reset: $resetReq")
        }
        return if (parts.isEmpty()) QUOTA_UNAVAILABLE_MSG else parts.joinToString(" • ")
    }

    private fun mapHttpFailure(code: Int, headers: okhttp3.Headers, rawBody: String): ProviderException {
        val retryAfter = headers["Retry-After"]?.toLongOrNull()
            ?: parseResetSeconds(headers["x-ratelimit-reset-requests"])
            ?: parseResetSeconds(headers["x-ratelimit-reset-tokens"])
        val parsedMsg = runCatching {
            val json = JSONObject(rawBody)
            json.optJSONObject("error")?.optString("message").orEmpty()
                .ifBlank { json.optString("detail", "") }
                .ifBlank { json.optString("message", "") }
        }.getOrDefault("")
        val detail = parsedMsg.ifBlank { "HTTP $code from ${hostingProvider.displayName}" }
        val headerSummary = extractQuotaNote(headers)

        return when (code) {
            401, 403 -> ProviderException(
                httpCode = code,
                isAuthFailure = true,
                isTransient = false,
                rateLimitHeadersSummary = headerSummary,
                message = "Authentication/access error ($code) on ${hostingProvider.displayName}: $detail"
            )
            404 -> ProviderException(
                httpCode = 404,
                isTransient = true,
                rateLimitHeadersSummary = headerSummary,
                message = "Model endpoint not found (404) on ${hostingProvider.displayName}: $detail"
            )
            429 -> ProviderException(
                httpCode = 429,
                isRateLimit = true,
                isTransient = true,
                retryAfterSeconds = retryAfter ?: 30L,
                rateLimitHeadersSummary = headerSummary,
                message = "Rate limit reached (429) on ${hostingProvider.displayName}. $detail"
            )
            in 500..599 -> ProviderException(
                httpCode = code,
                isTransient = true,
                rateLimitHeadersSummary = headerSummary,
                message = "Provider server error ($code) on ${hostingProvider.displayName}. $detail"
            )
            else -> ProviderException(
                httpCode = code,
                isTransient = false,
                rateLimitHeadersSummary = headerSummary,
                message = "Request rejected ($code) on ${hostingProvider.displayName}: $detail"
            )
        }
    }

    private fun parseResetSeconds(rawHeader: String?): Long? {
        if (rawHeader.isNullOrBlank()) return null
        val trimmed = rawHeader.trim().lowercase()
        trimmed.toLongOrNull()?.let { return it }
        if (trimmed.endsWith("ms")) {
            return trimmed.removeSuffix("ms").toDoubleOrNull()?.let { (it / 1000.0).toLong().coerceAtLeast(1L) }
        }
        if (trimmed.endsWith("s")) {
            return trimmed.removeSuffix("s").toDoubleOrNull()?.let { it.toLong().coerceAtLeast(1L) }
        }
        return null
    }

    private fun Request.Builder.applyOpenRouterHeadersIfNeeded(): Request.Builder {
        if (hostingProvider == HostingProvider.OPENROUTER_FREE) {
            header("HTTP-Referer", "https://super-mixed-multi-model.app")
            header("X-Title", "SUPER MIXED MULTI MODEL")
        }
        return this
    }

    companion object {
        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .retryOnConnectionFailure(false)
            .build()
    }
}
