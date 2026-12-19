package com.example.providers

import android.graphics.Bitmap
import android.util.Base64
import com.example.fusion.AdaptiveEffortMapper
import com.example.models.HostingProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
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
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

/**
 * Production Anthropic Messages API (/v1/messages) adapter supporting Claude Opus 5.5
 * over official commercial API credentials.
 *
 * Enforces Anthropic adaptive thinking constraints:
 * - Authenticates strictly via `x-api-key` + `anthropic-version: 2023-06-01` headers.
 * - Always sends `thinking = { "type": "adaptive" }` and `output_config = { "effort": ... }`.
 * - Strictly omits `temperature`, `top_p`, and `top_k`.
 * - Never sends forced `tool_choice` ("any" or "tool"); strictly "auto" when tools are supplied.
 * - Never logs or leaks raw API keys in errors or telemetry.
 */
class AnthropicClaudeAdapter(
    private val apiKeyProvider: () -> String?,
    private val baseUrl: String = HostingProvider.ANTHROPIC_DIRECT.defaultBaseUrl,
    private val baseClient: OkHttpClient = OpenAiCompatibleAdapter.defaultOkHttpClient(),
    private val anthropicVersion: String = ANTHROPIC_API_VERSION
) : AIProviderAdapter {

    override val hostingProvider: HostingProvider = HostingProvider.ANTHROPIC_DIRECT

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    override fun isConfigured(): Boolean = !apiKeyProvider()?.trim().isNullOrEmpty()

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
                message = "No Anthropic Console API key configured.",
                latencyMs = 0L,
                httpCode = 401
            )
        }
        val start = System.currentTimeMillis()
        val request = Request.Builder()
            .url("${normalizedBaseUrl()}/models")
            .get()
            .header("x-api-key", key)
            .header("anthropic-version", anthropicVersion)
            .build()

        try {
            buildClient(12_000L).newCall(request).execute().use { response ->
                val latency = System.currentTimeMillis() - start
                val quotaNote = extractAnthropicQuotaNote(response.headers)
                if (response.isSuccessful) {
                    ConnectionTestResult(
                        success = true,
                        message = "Connected to Anthropic Console (HTTP ${response.code}, ${latency}ms).",
                        latencyMs = latency,
                        quotaNote = quotaNote,
                        httpCode = response.code
                    )
                } else {
                    val mapped = mapHttpFailure(response.code, response.headers, response.body?.string().orEmpty())
                    ConnectionTestResult(
                        success = false,
                        message = mapped.message,
                        latencyMs = latency,
                        quotaNote = quotaNote,
                        httpCode = response.code
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val latency = System.currentTimeMillis() - start
            ConnectionTestResult(
                success = false,
                message = "Anthropic connection error: ${e.localizedMessage ?: e::class.java.simpleName}",
                latencyMs = latency
            )
        }
    }

    override suspend fun probeModelAccess(modelId: String): ModelProbeResult = withContext(Dispatchers.IO) {
        val key = apiKeyProvider()?.trim().orEmpty()
        if (key.isEmpty()) {
            return@withContext ModelProbeResult(
                modelId = modelId,
                success = false,
                httpCode = 401,
                message = "Anthropic Console API key is not configured.",
                latencyMs = 0L
            )
        }
        val start = System.currentTimeMillis()
        val request = Request.Builder()
            .url("${normalizedBaseUrl()}/models/$modelId")
            .get()
            .header("x-api-key", key)
            .header("anthropic-version", anthropicVersion)
            .build()

        try {
            buildClient(12_000L).newCall(request).execute().use { response ->
                val latency = System.currentTimeMillis() - start
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    ModelProbeResult(
                        modelId = modelId,
                        success = true,
                        httpCode = response.code,
                        message = "Model '$modelId' authorized on Anthropic Console (HTTP ${response.code}).",
                        latencyMs = latency
                    )
                } else {
                    val mapped = mapHttpFailure(response.code, response.headers, body)
                    ModelProbeResult(
                        modelId = modelId,
                        success = false,
                        httpCode = response.code,
                        message = mapped.message,
                        latencyMs = latency
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val latency = System.currentTimeMillis() - start
            ModelProbeResult(
                modelId = modelId,
                success = false,
                httpCode = null,
                message = "Probe error for '$modelId': ${e.localizedMessage ?: e::class.java.simpleName}",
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
                message = "Anthropic Console API key is not configured."
            )
        }
        val start = System.currentTimeMillis()
        val effort = AdaptiveEffortMapper.mapPowerStop(request.powerStop, request.thinkingMode)
        val appliedCfg = "Anthropic adaptive thinking (effort=$effort)"
        val payload = buildMessagesPayload(request = request, stream = true, effort = effort)

        val httpRequest = Request.Builder()
            .url("${normalizedBaseUrl()}/messages")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("x-api-key", key)
            .header("anthropic-version", anthropicVersion)
            .header("content-type", "application/json")
            .header("Accept", "text/event-stream")
            .build()

        val call = buildClient(request.timeoutMs).newCall(httpRequest)
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                call.cancel()
            }
        }

        try {
            call.execute().use { response ->
                val quotaNote = extractAnthropicQuotaNote(response.headers)
                if (!response.isSuccessful) {
                    val errBody = response.body?.string().orEmpty()
                    throw mapHttpFailure(response.code, response.headers, errBody)
                }

                val body = response.body ?: throw ProviderException(
                    httpCode = 500,
                    isTransient = true,
                    message = "Anthropic Console returned an empty response body."
                )

                val contentType = response.header("Content-Type").orEmpty().lowercase()
                val textBuffer = StringBuilder()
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
                        if (dataPayload.isEmpty() || dataPayload == "[DONE]") continue

                        val eventJson = runCatching { JSONObject(dataPayload) }.getOrNull() ?: continue
                        when (eventJson.optString("type", "")) {
                            "message_start" -> {
                                val msgObj = eventJson.optJSONObject("message")
                                msgObj?.optString("model", "")?.takeIf { it.isNotBlank() }?.let {
                                    returnedModelId = it
                                }
                                msgObj?.optJSONObject("usage")?.let { usage ->
                                    if (usage.has("input_tokens")) promptTokens = usage.optInt("input_tokens")
                                }
                            }
                            "content_block_delta" -> {
                                val deltaObj = eventJson.optJSONObject("delta") ?: continue
                                when (deltaObj.optString("type")) {
                                    "thinking_delta" -> {
                                        val deltaThinking = deltaObj.optString("thinking", "")
                                        if (deltaThinking.isNotEmpty()) {
                                            emit(ProviderStreamEvent.ThinkingDelta(deltaThinking))
                                        }
                                    }
                                    "text_delta" -> {
                                        val deltaText = deltaObj.optString("text", "")
                                        if (deltaText.isNotEmpty()) {
                                            textBuffer.append(deltaText)
                                            emit(ProviderStreamEvent.TextDelta(deltaText))
                                        }
                                    }
                                }
                            }
                            "message_delta" -> {
                                eventJson.optJSONObject("usage")?.let { usage ->
                                    if (usage.has("output_tokens")) completionTokens = usage.optInt("output_tokens")
                                    if (usage.has("input_tokens") && promptTokens == null) {
                                        promptTokens = usage.optInt("input_tokens")
                                    }
                                }
                            }
                            "error" -> {
                                val errMsg = eventJson.optJSONObject("error")?.optString("message")
                                    ?.ifBlank { "Anthropic streaming error." }
                                    ?: "Anthropic streaming error."
                                throw ProviderException(
                                    httpCode = 500,
                                    isTransient = true,
                                    message = errMsg
                                )
                            }
                        }
                    }
                } else {
                    val parsed = parseUnaryJson(body.string())
                    promptTokens = parsed.promptTokens
                    completionTokens = parsed.completionTokens
                    returnedModelId = parsed.modelId
                    if (parsed.text.isNotEmpty()) {
                        textBuffer.append(parsed.text)
                        emit(ProviderStreamEvent.TextDelta(parsed.text))
                    }
                }

                val finalText = textBuffer.toString()
                if (finalText.isBlank()) {
                    throw ProviderException(
                        httpCode = 500,
                        isTransient = true,
                        message = "Anthropic Console completed without generating text."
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
                            appliedReasoningConfig = appliedCfg,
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
                message = "Anthropic Console timed out after ${request.timeoutMs}ms.",
                cause = e
            )
        } catch (e: IOException) {
            throw ProviderException(
                httpCode = 503,
                isTransient = true,
                message = "Network error communicating with Anthropic Console: ${e.localizedMessage ?: "IO error"}",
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
                    message = "Anthropic Console API key is not configured."
                )
            }
            val start = System.currentTimeMillis()
            val effort = AdaptiveEffortMapper.mapPowerStop(request.powerStop, request.thinkingMode)
            val appliedCfg = "Anthropic adaptive thinking (effort=$effort)"
            val payload = buildMessagesPayload(request = request, stream = false, effort = effort)

            val httpRequest = Request.Builder()
                .url("${normalizedBaseUrl()}/messages")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .header("x-api-key", key)
                .header("anthropic-version", anthropicVersion)
                .header("content-type", "application/json")
                .build()

            val call = buildClient(request.timeoutMs).newCall(httpRequest)
            try {
                call.execute().use { response ->
                    val quotaNote = extractAnthropicQuotaNote(response.headers)
                    val bodyStr = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throw mapHttpFailure(response.code, response.headers, bodyStr)
                    }
                    val parsed = parseUnaryJson(bodyStr)
                    if (parsed.text.isBlank()) {
                        throw ProviderException(
                            httpCode = 500,
                            isTransient = true,
                            message = "Anthropic Console returned an empty response."
                        )
                    }
                    ProviderCompletionResult(
                        text = parsed.text,
                        promptTokens = parsed.promptTokens,
                        completionTokens = parsed.completionTokens,
                        quotaNote = quotaNote,
                        latencyMs = System.currentTimeMillis() - start,
                        appliedReasoningConfig = appliedCfg,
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
                    message = "Anthropic Console timed out.",
                    cause = e
                )
            } catch (e: IOException) {
                throw ProviderException(
                    httpCode = 503,
                    isTransient = true,
                    message = "Network error communicating with Anthropic Console.",
                    cause = e
                )
            }
        }

    override suspend fun fetchModelCatalog(): Result<List<RemoteModelDescriptor>> =
        withContext(Dispatchers.IO) {
            val key = apiKeyProvider()?.trim().orEmpty()
            if (key.isEmpty()) {
                return@withContext Result.failure(
                    ProviderException(httpCode = 401, isAuthFailure = true, message = "Anthropic Console key not configured.")
                )
            }
            val request = Request.Builder()
                .url("${normalizedBaseUrl()}/models")
                .get()
                .header("x-api-key", key)
                .header("anthropic-version", anthropicVersion)
                .build()

            try {
                buildClient(12_000L).newCall(request).execute().use { response ->
                    val bodyStr = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        return@withContext Result.failure(mapHttpFailure(response.code, response.headers, bodyStr))
                    }
                    val root = JSONObject(bodyStr)
                    val data = root.optJSONArray("data") ?: JSONArray()
                    val list = buildList {
                        for (i in 0 until data.length()) {
                            val obj = data.optJSONObject(i) ?: continue
                            val id = obj.optString("id", "").trim()
                            if (id.isNotEmpty()) {
                                add(
                                    RemoteModelDescriptor(
                                        id = id,
                                        promptPrice = null,
                                        completionPrice = null,
                                        contextLength = obj.optInt("context_window", 0).takeIf { it > 0 }
                                    )
                                )
                            }
                        }
                    }
                    Result.success(list)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    fun buildMessagesPayload(
        request: ProviderRequest,
        stream: Boolean,
        effort: String = AdaptiveEffortMapper.mapPowerStop(request.powerStop, request.thinkingMode),
        tools: List<JSONObject> = emptyList()
    ): JSONObject {
        val normalizedEffort = effort.lowercase().takeIf {
            it in setOf("low", "medium", "high", "xhigh", "max")
        } ?: "medium"

        val messages = JSONArray()
        val rawHistory = request.history.takeLast(12).filter { it.text.isNotBlank() }
        rawHistory.forEach { turn ->
            val role = if (turn.role == "user") "user" else "assistant"
            messages.put(JSONObject().put("role", role).put("content", turn.text))
        }

        val finalUserContent: Any = if (request.imageBitmap != null) {
            val encoded = bitmapToBase64Jpeg(request.imageBitmap)
            JSONArray().apply {
                put(
                    JSONObject()
                        .put("type", "image")
                        .put(
                            "source",
                            JSONObject()
                                .put("type", "base64")
                                .put("media_type", "image/jpeg")
                                .put("data", encoded)
                        )
                )
                put(JSONObject().put("type", "text").put("text", request.prompt))
            }
        } else {
            request.prompt
        }
        messages.put(JSONObject().put("role", "user").put("content", finalUserContent))

        val isOpus55 = request.model.officialModelId.equals(
            com.example.fusion.Opus55Engine.MODEL_ID,
            ignoreCase = true
        )
        val maxTokens = if (isOpus55) {
            com.example.fusion.Opus55Engine.recommendedMaxTokens(normalizedEffort)
        } else {
            when (request.powerStop) {
                com.example.data.models.PowerStop.MAXIMUM_POWER -> 32_768
                com.example.data.models.PowerStop.ULTIMATE_MAX_POWER -> 16_384
                com.example.data.models.PowerStop.DEFAULT -> 8_192
            }
        }

        return JSONObject().apply {
            put("model", request.model.officialModelId)
            put("max_tokens", maxTokens)
            put("stream", stream)
            request.systemInstruction?.takeIf { it.isNotBlank() }?.let { sys ->
                put("system", sys)
            }
            put("thinking", JSONObject().put("type", "adaptive"))
            put("output_config", JSONObject().put("effort", normalizedEffort))
            if (tools.isNotEmpty()) {
                val toolsArr = JSONArray()
                tools.forEach { toolsArr.put(it) }
                put("tools", toolsArr)
                put("tool_choice", JSONObject().put("type", "auto"))
            }
            put("messages", messages)
        }
    }

    fun filterCarriedThinkingBlocks(
        blocks: List<com.example.fusion.ThinkingBlockEntry>,
        targetModelId: String
    ): List<com.example.fusion.ThinkingBlockEntry> =
        blocks.filter { it.sourceModelId.equals(targetModelId, ignoreCase = true) }

    private fun bitmapToBase64Jpeg(bitmap: Bitmap): String {
        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, baos)
        return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }

    private data class ParsedUnaryResponse(
        val text: String,
        val promptTokens: Int?,
        val completionTokens: Int?,
        val modelId: String?
    )

    private fun parseUnaryJson(rawJson: String): ParsedUnaryResponse {
        val root = JSONObject(rawJson)
        val modelId = root.optString("model", "").takeIf { it.isNotBlank() }
        val contentArr = root.optJSONArray("content") ?: JSONArray()
        val sb = StringBuilder()
        for (i in 0 until contentArr.length()) {
            val block = contentArr.optJSONObject(i) ?: continue
            if (block.optString("type") == "text") {
                sb.append(block.optString("text", ""))
            }
        }
        val usage = root.optJSONObject("usage")
        val promptTokens = usage?.takeIf { it.has("input_tokens") }?.optInt("input_tokens")
        val completionTokens = usage?.takeIf { it.has("output_tokens") }?.optInt("output_tokens")
        return ParsedUnaryResponse(sb.toString(), promptTokens, completionTokens, modelId)
    }

    private fun extractAnthropicQuotaNote(headers: okhttp3.Headers): String {
        val remReq = headers["anthropic-ratelimit-requests-remaining"]
        val limReq = headers["anthropic-ratelimit-requests-limit"]
        val remTok = headers["anthropic-ratelimit-tokens-remaining"]
        val parts = mutableListOf<String>()
        if (!remReq.isNullOrBlank()) {
            parts.add(if (!limReq.isNullOrBlank()) "Requests left: $remReq/$limReq" else "Requests left: $remReq")
        }
        if (!remTok.isNullOrBlank()) {
            parts.add("Tokens left: $remTok")
        }
        return if (parts.isEmpty()) QUOTA_UNAVAILABLE_MSG else parts.joinToString(" • ")
    }

    private fun mapHttpFailure(code: Int, headers: okhttp3.Headers, rawBody: String): ProviderException {
        val retryAfter = headers["Retry-After"]?.toLongOrNull()
        val parsedMsg = runCatching {
            val json = JSONObject(rawBody)
            json.optJSONObject("error")?.optString("message").orEmpty()
                .ifBlank { json.optString("message", "") }
        }.getOrDefault("")
        val detail = parsedMsg.ifBlank { "HTTP $code from Anthropic Console" }
        val headerSummary = extractAnthropicQuotaNote(headers)

        return when (code) {
            401 -> ProviderException(
                httpCode = 401,
                isAuthFailure = true,
                isTransient = false,
                rateLimitHeadersSummary = headerSummary,
                message = "Anthropic authentication failed (401 Unauthorized): $detail"
            )
            403 -> ProviderException(
                httpCode = 403,
                isAuthFailure = true,
                isTransient = false,
                rateLimitHeadersSummary = headerSummary,
                message = "Anthropic account/model access restricted (403): $detail"
            )
            404 -> ProviderException(
                httpCode = 404,
                isTransient = false,
                rateLimitHeadersSummary = headerSummary,
                message = "Anthropic model not found or unauthorized on account (404): $detail"
            )
            429 -> ProviderException(
                httpCode = 429,
                isRateLimit = true,
                isTransient = true,
                retryAfterSeconds = retryAfter ?: 30L,
                rateLimitHeadersSummary = headerSummary,
                message = "Anthropic rate limit reached (429): $detail"
            )
            in 500..599 -> ProviderException(
                httpCode = code,
                isTransient = true,
                rateLimitHeadersSummary = headerSummary,
                message = "Anthropic server error ($code): $detail"
            )
            else -> ProviderException(
                httpCode = code,
                isTransient = false,
                rateLimitHeadersSummary = headerSummary,
                message = "Anthropic request rejected ($code): $detail"
            )
        }
    }

    companion object {
        const val ANTHROPIC_API_VERSION = "2023-06-01"
    }
}
