package com.example.providers

import android.graphics.Bitmap
import android.util.Base64
import com.example.data.models.PowerStop
import com.example.data.models.ThinkingMode
import com.example.fusion.Astra63Engine
import com.example.fusion.AstraRequestPayload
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
 * Production OpenAI Platform Responses API (/v1/responses) adapter targeting GPT-6.3 Astra (`gpt-6.3-astra`).
 *
 * Enforces official gpt-6.3-astra constraints:
 * - Authenticates via `Authorization: Bearer <key>` (never logs secrets).
 * - Uses Responses API `POST /v1/responses` with `reasoning.effort` = low | medium | high | xhigh | max.
 * - Keeps Persistent Mode (`background=true`, `experimental.persistent.deadline`, `clock` tool)
 *   strictly separate and omits `reasoning.effort` when persistent mode is enabled.
 * - Strips unsupported `reasoning.mode = "pro"` and normalizes `service_tier = "ultrafast"` -> `"fast"`.
 * - Supports SSE streaming (`response.output_text.delta` / `response.completed`), unary responses,
 *   model probes, and coroutine cancellation.
 */
class OpenAiResponsesAdapter(
    private val apiKeyProvider: () -> String?,
    private val baseUrl: String = HostingProvider.OPENAI_DIRECT.defaultBaseUrl,
    private val baseClient: OkHttpClient = OpenAiCompatibleAdapter.defaultOkHttpClient()
) : AIProviderAdapter {

    override val hostingProvider: HostingProvider = HostingProvider.OPENAI_DIRECT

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
                message = "No OpenAI Platform API key configured.",
                latencyMs = 0L,
                httpCode = 401
            )
        }
        val start = System.currentTimeMillis()
        val request = Request.Builder()
            .url("${normalizedBaseUrl()}/models")
            .get()
            .header("Authorization", "Bearer $key")
            .build()

        try {
            buildClient(12_000L).newCall(request).execute().use { response ->
                val latency = System.currentTimeMillis() - start
                val quotaNote = extractOpenAiQuotaNote(response.headers)
                if (response.isSuccessful) {
                    ConnectionTestResult(
                        success = true,
                        message = "Connected to OpenAI Platform (HTTP ${response.code}, ${latency}ms).",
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
                message = "OpenAI Platform connection error: ${e.localizedMessage ?: e::class.java.simpleName}",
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
                message = "OpenAI Platform API key is not configured.",
                latencyMs = 0L
            )
        }
        val start = System.currentTimeMillis()
        val request = Request.Builder()
            .url("${normalizedBaseUrl()}/models/$modelId")
            .get()
            .header("Authorization", "Bearer $key")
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
                        message = "Model '$modelId' authorized on OpenAI Platform (HTTP ${response.code}).",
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
                message = "OpenAI Platform API key is not configured."
            )
        }
        val start = System.currentTimeMillis()
        val effort = resolveEffort(request.thinkingMode, request.powerStop)
        val persistent = request.astraPersistentMode
        val appliedCfg = if (persistent) {
            "OpenAI Responses API persistent background (deadline=24h, clock tool; effort omitted)"
        } else {
            "OpenAI Responses API reasoning.effort=$effort"
        }
        val payload = buildResponsesPayload(
            request = request,
            stream = !persistent,
            persistentMode = persistent,
            effortOverride = if (persistent) null else effort
        )

        val httpRequest = Request.Builder()
            .url("${normalizedBaseUrl()}/responses")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("Authorization", "Bearer $key")
            .header("Content-Type", "application/json")
            .header("Accept", if (persistent) "application/json" else "text/event-stream")
            .build()

        val call = buildClient(request.timeoutMs).newCall(httpRequest)
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                call.cancel()
            }
        }

        try {
            call.execute().use { response ->
                val quotaNote = extractOpenAiQuotaNote(response.headers)
                if (!response.isSuccessful) {
                    val errBody = response.body?.string().orEmpty()
                    throw mapHttpFailure(response.code, response.headers, errBody)
                }

                val body = response.body ?: throw ProviderException(
                    httpCode = 500,
                    isTransient = true,
                    message = "OpenAI Responses API returned an empty response body."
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
                            "response.reasoning_summary_text.delta",
                            "response.reasoning_text.delta" -> {
                                val delta = eventJson.optString("delta", "")
                                if (delta.isNotEmpty()) {
                                    emit(ProviderStreamEvent.ThinkingDelta(delta))
                                }
                            }
                            "response.output_text.delta" -> {
                                val delta = eventJson.optString("delta", "")
                                if (delta.isNotEmpty()) {
                                    textBuffer.append(delta)
                                    emit(ProviderStreamEvent.TextDelta(delta))
                                }
                            }
                            "response.completed", "response.incomplete" -> {
                                val respObj = eventJson.optJSONObject("response") ?: eventJson
                                respObj.optString("model", "").takeIf { it.isNotBlank() }?.let {
                                    returnedModelId = it
                                }
                                respObj.optJSONObject("usage")?.let { usage ->
                                    if (usage.has("input_tokens")) promptTokens = usage.optInt("input_tokens")
                                    if (usage.has("output_tokens")) completionTokens = usage.optInt("output_tokens")
                                }
                                if (textBuffer.isEmpty()) {
                                    val fallbackText = extractOutputText(respObj)
                                    if (fallbackText.isNotEmpty()) {
                                        textBuffer.append(fallbackText)
                                        emit(ProviderStreamEvent.TextDelta(fallbackText))
                                    }
                                }
                            }
                            "error" -> {
                                val errMsg = eventJson.optJSONObject("error")?.optString("message")
                                    ?.ifBlank { "OpenAI Responses streaming error." }
                                    ?: eventJson.optString("message", "OpenAI Responses streaming error.")
                                throw ProviderException(
                                    httpCode = 500,
                                    isTransient = true,
                                    message = errMsg
                                )
                            }
                        }
                    }
                } else {
                    val parsed = parseUnaryResponsesJson(body.string())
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
                        message = "OpenAI Responses API completed without generating output text."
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
                message = "OpenAI Responses API timed out after ${request.timeoutMs}ms.",
                cause = e
            )
        } catch (e: IOException) {
            throw ProviderException(
                httpCode = 503,
                isTransient = true,
                message = "Network error communicating with OpenAI Platform: ${e.localizedMessage ?: "IO error"}",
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
                    message = "OpenAI Platform API key is not configured."
                )
            }
            val start = System.currentTimeMillis()
            val effort = resolveEffort(request.thinkingMode, request.powerStop)
            val persistent = request.astraPersistentMode
            val appliedCfg = if (persistent) {
                "OpenAI Responses API persistent background (deadline=24h, clock tool; effort omitted)"
            } else {
                "OpenAI Responses API reasoning.effort=$effort"
            }
            val payload = buildResponsesPayload(
                request = request,
                stream = false,
                persistentMode = persistent,
                effortOverride = if (persistent) null else effort
            )

            val httpRequest = Request.Builder()
                .url("${normalizedBaseUrl()}/responses")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .header("Authorization", "Bearer $key")
                .header("Content-Type", "application/json")
                .build()

            val call = buildClient(request.timeoutMs).newCall(httpRequest)
            try {
                call.execute().use { response ->
                    val quotaNote = extractOpenAiQuotaNote(response.headers)
                    val bodyStr = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throw mapHttpFailure(response.code, response.headers, bodyStr)
                    }
                    val parsed = parseUnaryResponsesJson(bodyStr)
                    if (parsed.text.isBlank()) {
                        throw ProviderException(
                            httpCode = 500,
                            isTransient = true,
                            message = "OpenAI Responses API returned an empty response."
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
                    message = "OpenAI Platform timed out.",
                    cause = e
                )
            } catch (e: IOException) {
                throw ProviderException(
                    httpCode = 503,
                    isTransient = true,
                    message = "Network error communicating with OpenAI Platform.",
                    cause = e
                )
            }
        }

    override suspend fun fetchModelCatalog(): Result<List<RemoteModelDescriptor>> =
        withContext(Dispatchers.IO) {
            val key = apiKeyProvider()?.trim().orEmpty()
            if (key.isEmpty()) {
                return@withContext Result.failure(
                    ProviderException(httpCode = 401, isAuthFailure = true, message = "OpenAI Platform key not configured.")
                )
            }
            val request = Request.Builder()
                .url("${normalizedBaseUrl()}/models")
                .get()
                .header("Authorization", "Bearer $key")
                .build()

            try {
                buildClient(12_000L).newCall(request).execute().use { response ->
                    val bodyStr = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        return@withContext Result.failure(mapHttpFailure(response.code, response.headers, bodyStr))
                    }
                    val root = JSONObject(bodyStr)
                    val data = root.optJSONArray("data") ?: JSONArray()
                    val descriptors = buildList {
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
                    Result.success(descriptors)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    fun buildResponsesPayload(
        request: ProviderRequest,
        stream: Boolean,
        persistentMode: Boolean = request.astraPersistentMode,
        effortOverride: String? = resolveEffort(request.thinkingMode, request.powerStop),
        reasoningMode: String? = null,
        serviceTier: String? = null
    ): JSONObject {
        val baseJson = Astra63Engine.toResponsesApiJson(
            AstraRequestPayload(
                model = request.model.officialModelId.ifBlank { Astra63Engine.MODEL_ID },
                input = request.prompt,
                instructions = request.systemInstruction,
                reasoningEffort = if (persistentMode) null else effortOverride,
                reasoningMode = reasoningMode,
                serviceTier = serviceTier,
                persistentMode = persistentMode
            )
        )

        // If conversation history or image attachment is present, encode structured Responses API `input` items
        if (request.history.isNotEmpty() || request.imageBitmap != null) {
            val inputArray = JSONArray()
            request.history.takeLast(12).filter { it.text.isNotBlank() }.forEach { turn ->
                inputArray.put(
                    JSONObject()
                        .put("role", if (turn.role == "user") "user" else "assistant")
                        .put("content", turn.text)
                )
            }
            if (request.imageBitmap != null) {
                val contentParts = JSONArray().apply {
                    put(
                        JSONObject()
                            .put("type", "input_image")
                            .put("image_url", "data:image/jpeg;base64,${bitmapToBase64Jpeg(request.imageBitmap)}")
                    )
                    put(
                        JSONObject()
                            .put("type", "input_text")
                            .put("text", request.prompt)
                    )
                }
                inputArray.put(JSONObject().put("role", "user").put("content", contentParts))
            } else {
                inputArray.put(JSONObject().put("role", "user").put("content", request.prompt))
            }
            baseJson.put("input", inputArray)
        }

        val maxOutputTokens = when (request.powerStop) {
            PowerStop.MAXIMUM_POWER -> 65_536
            PowerStop.ULTIMATE_MAX_POWER -> 32_768
            PowerStop.DEFAULT -> 16_384
        }
        baseJson.put("max_output_tokens", maxOutputTokens)
        if (!persistentMode) {
            baseJson.put("stream", stream)
        }
        return baseJson
    }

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

    private fun parseUnaryResponsesJson(rawJson: String): ParsedUnaryResponse {
        val root = JSONObject(rawJson)
        val modelId = root.optString("model", "").takeIf { it.isNotBlank() }
        val text = extractOutputText(root)
        val usage = root.optJSONObject("usage")
        val pTok = usage?.takeIf { it.has("input_tokens") }?.optInt("input_tokens")
        val cTok = usage?.takeIf { it.has("output_tokens") }?.optInt("output_tokens")
        return ParsedUnaryResponse(text, pTok, cTok, modelId)
    }

    private fun extractOutputText(root: JSONObject): String {
        val direct = root.optString("output_text", "")
        if (direct.isNotBlank()) return direct

        val outputArr = root.optJSONArray("output") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until outputArr.length()) {
            val item = outputArr.optJSONObject(i) ?: continue
            val contentArr = item.optJSONArray("content") ?: continue
            for (j in 0 until contentArr.length()) {
                val part = contentArr.optJSONObject(j) ?: continue
                val type = part.optString("type", "")
                if (type == "output_text" || type == "text") {
                    sb.append(part.optString("text", ""))
                }
            }
        }
        return sb.toString()
    }

    private fun extractOpenAiQuotaNote(headers: okhttp3.Headers): String {
        val remReq = headers["x-ratelimit-remaining-requests"]
        val limReq = headers["x-ratelimit-limit-requests"]
        val remTok = headers["x-ratelimit-remaining-tokens"]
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
        val detail = parsedMsg.ifBlank { "HTTP $code from OpenAI Platform" }
        val summary = extractOpenAiQuotaNote(headers)

        return when (code) {
            401 -> ProviderException(
                httpCode = 401,
                isAuthFailure = true,
                isTransient = false,
                rateLimitHeadersSummary = summary,
                message = "OpenAI authentication failed (401 Unauthorized): $detail"
            )
            403 -> ProviderException(
                httpCode = 403,
                isAuthFailure = true,
                isTransient = false,
                rateLimitHeadersSummary = summary,
                message = "OpenAI account/project access restricted (403): $detail"
            )
            404 -> ProviderException(
                httpCode = 404,
                isTransient = false,
                rateLimitHeadersSummary = summary,
                message = "OpenAI model unavailable on this account/tier (404): $detail"
            )
            429 -> ProviderException(
                httpCode = 429,
                isRateLimit = true,
                isTransient = true,
                retryAfterSeconds = retryAfter ?: 30L,
                rateLimitHeadersSummary = summary,
                message = "OpenAI rate limit reached (429): $detail"
            )
            in 500..599 -> ProviderException(
                httpCode = code,
                isTransient = true,
                rateLimitHeadersSummary = summary,
                message = "OpenAI server error ($code): $detail"
            )
            else -> ProviderException(
                httpCode = code,
                isTransient = false,
                rateLimitHeadersSummary = summary,
                message = "OpenAI Responses API rejected request ($code): $detail"
            )
        }
    }

    companion object {
        fun resolveEffort(mode: ThinkingMode, power: PowerStop, allowMaxCeiling: Boolean = true): String =
            when {
                power == PowerStop.MAXIMUM_POWER -> if (allowMaxCeiling) "max" else "xhigh"
                power == PowerStop.ULTIMATE_MAX_POWER -> "xhigh"
                mode == ThinkingMode.SUPER_EXTREME -> "xhigh"
                mode == ThinkingMode.CRITICAL -> "high"
                mode == ThinkingMode.HIGH -> "medium"
                else -> "low"
            }
    }
}
