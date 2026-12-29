package com.example.providers

import android.graphics.Bitmap
import android.util.Base64
import com.example.data.models.PowerStop
import com.example.data.models.ThinkingMode
import com.example.models.HostingProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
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
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Direct Google Gemini Platform REST/SSE adapter for authorized billing keys
 * (targeting Google Gemini 4 Carbon `gemini-4-carbon` and Gemini 4 Neon `gemini-4-neon`).
 *
 * Enforces official Gemini 4 constraints:
 * - Authenticates strictly via `x-goog-api-key` header (NEVER URL query string).
 * - Sets `generationConfig.thinkingConfig.thinkingLevel`:
 *   * `gemini-4-carbon`: LOW | MEDIUM | HIGH
 *   * `gemini-4-neon`: LOW | MEDIUM | HIGH (default) | XHIGH (NEVER MINIMAL)
 * - Strictly omits `temperature`, `top_p`, `top_k`, and explicit `cachedContent`.
 * - Supports SSE streaming (`:streamGenerateContent?alt=sse`), unary calls, cancellation,
 *   Interactions API continuation payloads, and model probes (mapping 403/404 enterprise/region gates).
 */
class GeminiPlatformAdapter(
    private val apiKeyProvider: () -> String?,
    private val baseUrl: String = HostingProvider.GEMINI_PLATFORM_DIRECT.defaultBaseUrl,
    private val baseClient: OkHttpClient = OpenAiCompatibleAdapter.defaultOkHttpClient(),
    private val ttftWatchdogMs: Long = OpenAiCompatibleAdapter.DEFAULT_TTFT_WATCHDOG_MS
) : AIProviderAdapter {

    override val hostingProvider: HostingProvider = HostingProvider.GEMINI_PLATFORM_DIRECT

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    override fun isConfigured(): Boolean = !apiKeyProvider()?.trim().isNullOrEmpty()

    private fun normalizedBaseUrl(): String =
        if (baseUrl.endsWith("/")) baseUrl.dropLast(1) else baseUrl

    fun resolveTimeouts(request: ProviderRequest): OpenAiCompatibleAdapter.ResolvedTimeouts {
        if (request.timeoutMs < 15_000L) {
            val clamped = request.timeoutMs.coerceAtLeast(50L)
            return OpenAiCompatibleAdapter.ResolvedTimeouts(
                connectMs = minOf(clamped, 8_000L),
                readMs = clamped,
                callMs = clamped
            )
        }
        val isFastChat = !request.isBuildMode &&
            request.thinkingMode == ThinkingMode.NORMAL &&
            request.powerStop == PowerStop.DEFAULT
        return if (isFastChat) {
            OpenAiCompatibleAdapter.ResolvedTimeouts(
                connectMs = 8_000L,
                readMs = 15_000L,
                callMs = minOf(request.timeoutMs, 30_000L).coerceAtLeast(20_000L)
            )
        } else {
            OpenAiCompatibleAdapter.ResolvedTimeouts(
                connectMs = 10_000L,
                readMs = 35_000L,
                callMs = request.timeoutMs.coerceIn(45_000L, 90_000L)
            )
        }
    }

    private fun buildClient(timeoutMs: Long): OkHttpClient =
        baseClient.newBuilder()
            .connectTimeout(minOf(timeoutMs, 10_000L).coerceAtLeast(50L), TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs.coerceAtLeast(50L), TimeUnit.MILLISECONDS)
            .writeTimeout(15_000L, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs.coerceAtLeast(50L), TimeUnit.MILLISECONDS)
            .build()

    private fun buildClient(timeouts: OpenAiCompatibleAdapter.ResolvedTimeouts): OkHttpClient =
        baseClient.newBuilder()
            .connectTimeout(timeouts.connectMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeouts.readMs, TimeUnit.MILLISECONDS)
            .writeTimeout(15_000L, TimeUnit.MILLISECONDS)
            .callTimeout(timeouts.callMs, TimeUnit.MILLISECONDS)
            .build()

    override suspend fun testConnection(): ConnectionTestResult = withContext(Dispatchers.IO) {
        val key = apiKeyProvider()?.trim().orEmpty()
        if (key.isEmpty()) {
            return@withContext ConnectionTestResult(
                success = false,
                message = "No Google Gemini Platform key configured.",
                latencyMs = 0L,
                httpCode = 401
            )
        }
        val start = System.currentTimeMillis()
        val request = Request.Builder()
            .url("${normalizedBaseUrl()}/models")
            .get()
            .header("x-goog-api-key", key)
            .build()

        try {
            buildClient(12_000L).newCall(request).execute().use { response ->
                val latency = System.currentTimeMillis() - start
                if (response.isSuccessful) {
                    ConnectionTestResult(
                        success = true,
                        message = "Connected to Google Gemini Platform (HTTP ${response.code}, ${latency}ms).",
                        latencyMs = latency,
                        quotaNote = QUOTA_UNAVAILABLE_MSG,
                        httpCode = response.code
                    )
                } else {
                    val mapped = mapHttpFailure(response.code, response.headers, response.body?.string().orEmpty())
                    ConnectionTestResult(
                        success = false,
                        message = mapped.message,
                        latencyMs = latency,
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
                message = "Gemini Platform connection error: ${e.localizedMessage ?: e::class.java.simpleName}",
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
                message = "Google Gemini Platform key is not configured.",
                latencyMs = 0L
            )
        }
        val cleanId = modelId.removePrefix("models/")
        val start = System.currentTimeMillis()
        val request = Request.Builder()
            .url("${normalizedBaseUrl()}/models/$cleanId")
            .get()
            .header("x-goog-api-key", key)
            .build()

        try {
            buildClient(12_000L).newCall(request).execute().use { response ->
                val latency = System.currentTimeMillis() - start
                val bodyStr = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    ModelProbeResult(
                        modelId = cleanId,
                        success = true,
                        httpCode = response.code,
                        message = "Model '$cleanId' authorized on Gemini Platform (HTTP ${response.code}).",
                        latencyMs = latency
                    )
                } else {
                    val mapped = mapHttpFailure(response.code, response.headers, bodyStr)
                    ModelProbeResult(
                        modelId = cleanId,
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
                modelId = cleanId,
                success = false,
                httpCode = null,
                message = "Probe error for '$cleanId': ${e.localizedMessage ?: e::class.java.simpleName}",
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
                message = "Google Gemini Platform key is not configured."
            )
        }

        val start = System.currentTimeMillis()
        val modelId = request.model.officialModelId.removePrefix("models/")
        val thinkingLevel = resolveThinkingLevelForModel(modelId, request.thinkingMode, request.powerStop)
        val appliedCfg = "Gemini Platform ($modelId) thinkingLevel=$thinkingLevel"
        val payload = buildGeneratePayload(request, thinkingLevel)

        val httpRequest = Request.Builder()
            .url("${normalizedBaseUrl()}/models/$modelId:streamGenerateContent?alt=sse")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("x-goog-api-key", key)
            .header("content-type", "application/json")
            .header("Accept", "text/event-stream")
            .build()

        val timeouts = resolveTimeouts(request)
        val call = buildClient(timeouts).newCall(httpRequest)
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                call.cancel()
            }
        }
        val receivedFirstToken = AtomicBoolean(false)
        val ttftTimedOut = AtomicBoolean(false)
        val effectiveTtftMs = minOf(ttftWatchdogMs, timeouts.callMs).coerceAtLeast(50L)

        try {
            coroutineScope {
                val watchdogJob = launch(Dispatchers.IO) {
                    delay(effectiveTtftMs)
                    if (!receivedFirstToken.get()) {
                        ttftTimedOut.set(true)
                        call.cancel()
                    }
                }
                try {
                    call.execute().use { response ->
                    val activeResponse = if (
                        response.code == 400 &&
                        payload.has("safetySettings")
                    ) {
                        val errBody = response.body?.string().orEmpty()
                        if (com.example.fusion.reliability.ApiSafetyConfig.isUnsupportedSafetySettingHttp400(400, errBody)) {
                            watchdogJob.cancel()
                            val strippedPayload = JSONObject(payload.toString()).apply { remove("safetySettings") }
                            val retryReq = httpRequest.newBuilder()
                                .post(strippedPayload.toString().toRequestBody(jsonMediaType))
                                .build()
                            buildClient(timeouts).newCall(retryReq).execute()
                        } else {
                            watchdogJob.cancel()
                            throw mapHttpFailure(response.code, response.headers, errBody)
                        }
                    } else {
                        response
                    }
                    activeResponse.use { finalResponse ->
                        if (!finalResponse.isSuccessful) {
                            watchdogJob.cancel()
                            val errBody = finalResponse.body?.string().orEmpty()
                            throw mapHttpFailure(finalResponse.code, finalResponse.headers, errBody)
                        }
                        val body = finalResponse.body ?: run {
                            watchdogJob.cancel()
                            throw ProviderException(
                                httpCode = 500,
                                isTransient = true,
                                message = "Google Gemini Platform returned an empty response body."
                            )
                        }

                        val contentType = finalResponse.header("Content-Type").orEmpty().lowercase()
                        val textBuffer = StringBuilder()
                        var promptTokens: Int? = null
                        var completionTokens: Int? = null
                        var returnedModelVersion: String? = null
                        var lastFinishReason: String? = null
                        var lastPromptBlockReason: String? = null
                        var wasSafetyBlocked = false

                        if ("text/event-stream" in contentType || "stream" in contentType) {
                            val source: BufferedSource = body.source()
                            while (!source.exhausted()) {
                                val line = source.readUtf8Line() ?: break
                                val trimmed = line.trim()
                                if (!trimmed.startsWith("data:")) continue
                                val dataPayload = trimmed.removePrefix("data:").trim()
                                if (dataPayload.isEmpty() || dataPayload == "[DONE]") continue

                                val chunkJson = runCatching { JSONObject(dataPayload) }.getOrNull() ?: continue
                                val parsed = parseGenerateContentChunk(chunkJson)
                                parsed.promptTokens?.let { promptTokens = it }
                                parsed.completionTokens?.let { completionTokens = it }
                                parsed.modelVersion?.let { returnedModelVersion = it }
                                parsed.finishReason?.let { lastFinishReason = it }
                                parsed.promptBlockReason?.let { lastPromptBlockReason = it }
                                if (parsed.isSafetyBlocked) wasSafetyBlocked = true
                                if (parsed.thoughtText.isNotEmpty()) {
                                    if (receivedFirstToken.compareAndSet(false, true)) {
                                        watchdogJob.cancel()
                                    }
                                    emit(ProviderStreamEvent.ThinkingDelta(parsed.thoughtText))
                                }
                                if (parsed.text.isNotEmpty()) {
                                    if (receivedFirstToken.compareAndSet(false, true)) {
                                        watchdogJob.cancel()
                                    }
                                    textBuffer.append(parsed.text)
                                    emit(ProviderStreamEvent.TextDelta(parsed.text))
                                }
                            }
                        } else {
                            val parsed = parseGenerateContentChunk(JSONObject(body.string()))
                            promptTokens = parsed.promptTokens
                            completionTokens = parsed.completionTokens
                            returnedModelVersion = parsed.modelVersion
                            lastFinishReason = parsed.finishReason
                            lastPromptBlockReason = parsed.promptBlockReason
                            wasSafetyBlocked = parsed.isSafetyBlocked
                            if (parsed.thoughtText.isNotEmpty()) {
                                if (receivedFirstToken.compareAndSet(false, true)) {
                                    watchdogJob.cancel()
                                }
                                emit(ProviderStreamEvent.ThinkingDelta(parsed.thoughtText))
                            }
                            if (parsed.text.isNotEmpty()) {
                                if (receivedFirstToken.compareAndSet(false, true)) {
                                    watchdogJob.cancel()
                                }
                                textBuffer.append(parsed.text)
                                emit(ProviderStreamEvent.TextDelta(parsed.text))
                            }
                        }

                        watchdogJob.cancel()
                        val finalText = textBuffer.toString()
                        if (finalText.isBlank()) {
                            if (wasSafetyBlocked) {
                                val reasonDetail = lastPromptBlockReason ?: lastFinishReason ?: "SAFETY"
                                throw ProviderException(
                                    httpCode = 200,
                                    isTransient = false,
                                    isSafetyBlock = true,
                                    finishReason = lastFinishReason,
                                    promptBlockReason = lastPromptBlockReason,
                                    message = "Google Gemini Platform stopped response due to upstream safety filter ($reasonDetail)."
                                )
                            }
                            throw ProviderException(
                                httpCode = 500,
                                isTransient = true,
                                message = "Google Gemini Platform completed without generating text."
                            )
                        }

                        emit(
                            ProviderStreamEvent.Completed(
                                ProviderCompletionResult(
                                    text = finalText,
                                    promptTokens = promptTokens,
                                    completionTokens = completionTokens,
                                    quotaNote = QUOTA_UNAVAILABLE_MSG,
                                    latencyMs = System.currentTimeMillis() - start,
                                    appliedReasoningConfig = appliedCfg,
                                    serverReturnedModelId = returnedModelVersion ?: modelId,
                                    rawServerModelId = returnedModelVersion,
                                    finishReason = lastFinishReason,
                                    promptBlockReason = lastPromptBlockReason
                                )
                            )
                        )
                    }
                    }
                } finally {
                    watchdogJob.cancel()
                }
            }
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        } catch (e: ProviderException) {
            throw e
        } catch (e: InterruptedIOException) {
            throw ProviderException(
                httpCode = 504,
                isTransient = true,
                message = "Google Gemini Platform timed out after ${timeouts.callMs}ms.",
                cause = e
            )
        } catch (e: IOException) {
            if (ttftTimedOut.get()) {
                throw ProviderException(
                    httpCode = 504,
                    isTransient = true,
                    message = "Google Gemini Platform stalled before first token (${effectiveTtftMs}ms TTFT watchdog).",
                    cause = e
                )
            }
            throw ProviderException(
                httpCode = 503,
                isTransient = true,
                message = "Network error communicating with Google Gemini Platform: ${e.localizedMessage ?: "IO error"}",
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
                    message = "Google Gemini Platform key is not configured."
                )
            }
            val start = System.currentTimeMillis()
            val modelId = request.model.officialModelId.removePrefix("models/")
            val thinkingLevel = resolveThinkingLevelForModel(modelId, request.thinkingMode, request.powerStop)
            val appliedCfg = "Gemini Platform ($modelId) thinkingLevel=$thinkingLevel"
            val payload = buildGeneratePayload(request, thinkingLevel)

            val httpRequest = Request.Builder()
                .url("${normalizedBaseUrl()}/models/$modelId:generateContent")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .header("x-goog-api-key", key)
                .header("content-type", "application/json")
                .build()

            val call = buildClient(resolveTimeouts(request)).newCall(httpRequest)
            val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause != null) {
                    call.cancel()
                }
            }
            try {
                call.execute().use { response ->
                    val firstBodyStr = if (!response.isSuccessful) response.body?.string().orEmpty() else ""
                    if (
                        response.code == 400 &&
                        payload.has("safetySettings") &&
                        com.example.fusion.reliability.ApiSafetyConfig.isUnsupportedSafetySettingHttp400(400, firstBodyStr)
                    ) {
                        val strippedPayload = JSONObject(payload.toString()).apply { remove("safetySettings") }
                        val retryReq = httpRequest.newBuilder()
                            .post(strippedPayload.toString().toRequestBody(jsonMediaType))
                            .build()
                        buildClient(resolveTimeouts(request)).newCall(retryReq).execute().use { retryResp ->
                            val retryBody = retryResp.body?.string().orEmpty()
                            if (!retryResp.isSuccessful) {
                                throw mapHttpFailure(retryResp.code, retryResp.headers, retryBody)
                            }
                            return@withContext parseUnaryCompletionResult(retryBody, modelId, appliedCfg, start)
                        }
                    }
                    val bodyStr = if (!response.isSuccessful) firstBodyStr else response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throw mapHttpFailure(response.code, response.headers, bodyStr)
                    }
                    parseUnaryCompletionResult(bodyStr, modelId, appliedCfg, start)
                }
            } catch (e: CancellationException) {
                call.cancel()
                throw e
            } catch (e: ProviderException) {
                throw e
            } catch (e: InterruptedIOException) {
                throw ProviderException(
                    httpCode = 504,
                    isTransient = true,
                    message = "Google Gemini Platform timed out.",
                    cause = e
                )
            } catch (e: IOException) {
                throw ProviderException(
                    httpCode = 503,
                    isTransient = true,
                    message = "Network error communicating with Google Gemini Platform.",
                    cause = e
                )
            } finally {
                cancelHandle?.dispose()
            }
        }

    override suspend fun fetchModelCatalog(): Result<List<RemoteModelDescriptor>> =
        withContext(Dispatchers.IO) {
            val key = apiKeyProvider()?.trim().orEmpty()
            if (key.isEmpty()) {
                return@withContext Result.failure(
                    ProviderException(httpCode = 401, isAuthFailure = true, message = "Google Gemini Platform key not configured.")
                )
            }
            val request = Request.Builder()
                .url("${normalizedBaseUrl()}/models")
                .get()
                .header("x-goog-api-key", key)
                .build()

            try {
                buildClient(12_000L).newCall(request).execute().use { response ->
                    val bodyStr = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        return@withContext Result.failure(mapHttpFailure(response.code, response.headers, bodyStr))
                    }
                    val root = JSONObject(bodyStr)
                    val models = root.optJSONArray("models") ?: JSONArray()
                    val descriptors = buildList {
                        for (i in 0 until models.length()) {
                            val obj = models.optJSONObject(i) ?: continue
                            val id = obj.optString("name", "").removePrefix("models/").trim()
                            if (id.isNotEmpty()) {
                                val ctx = obj.optInt("inputTokenLimit", 0).takeIf { it > 0 }
                                add(RemoteModelDescriptor(id, null, null, ctx))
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

    fun buildGeneratePayload(
        request: ProviderRequest,
        thinkingLevel: String = resolveThinkingLevelForModel(
            request.model.officialModelId.removePrefix("models/"),
            request.thinkingMode,
            request.powerStop
        )
    ): JSONObject {
        val modelId = request.model.officialModelId.removePrefix("models/")
        val effectiveRequestedEffort = when {
            modelId.contains("neon", ignoreCase = true) && thinkingLevel.equals("MINIMAL", ignoreCase = true) -> "MEDIUM"
            (modelId.contains("carbon", ignoreCase = true) || modelId.contains("argon", ignoreCase = true)) &&
                thinkingLevel.equals("MINIMAL", ignoreCase = true) -> "LOW"
            else -> thinkingLevel
        }
        val sanitized = com.example.thinking.RequestParameterSanitizer.sanitize(
            provider = hostingProvider,
            officialModelId = modelId,
            requestedEffort = effectiveRequestedEffort,
            isBuildMode = request.isBuildMode,
            requestedMaxTokens = when (request.powerStop) {
                PowerStop.MAXIMUM_POWER -> 65_536
                PowerStop.ULTIMATE_MAX_POWER -> 32_768
                PowerStop.DEFAULT -> 16_384
            }
        )
        val safeLevel = (sanitized.thinkingLevel ?: "low").uppercase()
        val contents = JSONArray()
        request.history.takeLast(12).filter { it.text.isNotBlank() }.forEach { turn ->
            contents.put(
                JSONObject()
                    .put("role", if (turn.role == "user") "user" else "model")
                    .put("parts", JSONArray().put(JSONObject().put("text", turn.text)))
            )
        }

        val userParts = JSONArray()
        if (request.imageBitmap != null) {
            userParts.put(
                JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", "image/jpeg")
                        .put("data", bitmapToBase64Jpeg(request.imageBitmap))
                )
            )
        }
        userParts.put(JSONObject().put("text", request.prompt))
        contents.put(JSONObject().put("role", "user").put("parts", userParts))

        val genConfig = JSONObject().apply {
            val isGemini25 = modelId.startsWith("gemini-2.5", ignoreCase = true)
            val legacyBudget = if (isGemini25) {
                resolveGemini25ThinkingBudget(modelId, request.thinkingMode, request.powerStop)
            } else {
                null
            }
            val exclusiveThinkingCfg = com.example.thinking.RequestParameterSanitizer.buildExclusiveGeminiThinkingConfig(
                sanitized = sanitized,
                overrideLegacyBudget = legacyBudget
            )
            if (exclusiveThinkingCfg.length() > 0) {
                put("thinkingConfig", exclusiveThinkingCfg)
            }
            val maxTokens = when (request.powerStop) {
                PowerStop.MAXIMUM_POWER -> 65_536
                PowerStop.ULTIMATE_MAX_POWER -> 32_768
                PowerStop.DEFAULT -> sanitized.maxOutputTokens.coerceAtLeast(16_384)
            }
            put("maxOutputTokens", maxTokens)
            // Strictly omit temperature, top_p, top_k, and explicit cachedContent for Gemini 4 Carbon / Neon
        }

        return JSONObject().apply {
            request.systemInstruction?.takeIf { it.isNotBlank() }?.let { sys ->
                put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sys)))
                )
            }
            put("contents", contents)
            put("generationConfig", genConfig)
            if (com.example.fusion.reliability.ApiSafetyConfig.shouldAttachSafetySettings(hostingProvider, modelId)) {
                val safetyThreshold = com.example.fusion.reliability.GeminiSafetyThreshold.fromRaw(request.geminiSafetyThreshold)
                put("safetySettings", com.example.fusion.reliability.ApiSafetyConfig.buildSafetySettingsJsonArray(safetyThreshold))
            }
        }
    }

    private fun parseUnaryCompletionResult(
        bodyStr: String,
        modelId: String,
        appliedCfg: String,
        start: Long
    ): ProviderCompletionResult {
        val parsed = parseGenerateContentChunk(JSONObject(bodyStr))
        if (parsed.text.isBlank()) {
            if (parsed.isSafetyBlocked) {
                val reasonDetail = parsed.promptBlockReason ?: parsed.finishReason ?: "SAFETY"
                throw ProviderException(
                    httpCode = 200,
                    isTransient = false,
                    isSafetyBlock = true,
                    finishReason = parsed.finishReason,
                    promptBlockReason = parsed.promptBlockReason,
                    message = "Google Gemini Platform stopped response due to upstream safety filter ($reasonDetail)."
                )
            }
            throw ProviderException(
                httpCode = 500,
                isTransient = true,
                message = "Google Gemini Platform returned an empty response."
            )
        }
        return ProviderCompletionResult(
            text = parsed.text,
            promptTokens = parsed.promptTokens,
            completionTokens = parsed.completionTokens,
            quotaNote = QUOTA_UNAVAILABLE_MSG,
            latencyMs = System.currentTimeMillis() - start,
            appliedReasoningConfig = appliedCfg,
            serverReturnedModelId = parsed.modelVersion ?: modelId,
            rawServerModelId = parsed.modelVersion,
            finishReason = parsed.finishReason,
            promptBlockReason = parsed.promptBlockReason
        )
    }

    /**
     * Builds an Interactions API continuation/background payload for `gemini-4-neon`
     * when long outputs (>65,536 tokens) or previousInteractionId continuation are needed.
     */
    fun buildInteractionsPayload(
        request: ProviderRequest,
        expectedOutputTokens: Int = 65_536
    ): JSONObject {
        val modelId = request.model.officialModelId.removePrefix("models/")
        val level = resolveThinkingLevelForModel(modelId, request.thinkingMode, request.powerStop).lowercase()
        val json = com.example.fusion.Neon4Engine.toInteractionsApiJson(
            com.example.fusion.NeonRequestPayload(
                model = modelId,
                input = request.prompt,
                thinkingLevel = level,
                previousInteractionId = request.previousInteractionId,
                expectedOutputTokens = expectedOutputTokens,
                background = expectedOutputTokens > 65_536,
                timeoutMs = request.timeoutMs
            )
        )
        request.systemInstruction?.takeIf { it.isNotBlank() }?.let { sys ->
            json.put("system_instruction", sys)
        }
        return json
    }

    private fun bitmapToBase64Jpeg(bitmap: Bitmap): String {
        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, baos)
        return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }

    private data class ParsedChunk(
        val text: String,
        val thoughtText: String,
        val promptTokens: Int?,
        val completionTokens: Int?,
        val modelVersion: String?,
        val finishReason: String? = null,
        val promptBlockReason: String? = null,
        val isSafetyBlocked: Boolean = false
    )

    private fun parseGenerateContentChunk(root: JSONObject): ParsedChunk {
        val blockInfo = com.example.fusion.reliability.ApiSafetyConfig.inspectGeminiResponseBlock(root)
        val candidates = root.optJSONArray("candidates") ?: JSONArray()
        val sb = StringBuilder()
        val thoughtSb = StringBuilder()
        if (candidates.length() > 0) {
            val parts = candidates.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: continue
                    val text = part.optString("text", "")
                    if (part.optBoolean("thought", false)) {
                        if (text.isNotEmpty()) thoughtSb.append(text)
                    } else if (text.isNotEmpty()) {
                        sb.append(text)
                    }
                }
            }
        }
        val usage = root.optJSONObject("usageMetadata")
        val pTok = usage?.takeIf { it.has("promptTokenCount") }?.optInt("promptTokenCount")
        val cTok = usage?.takeIf { it.has("candidatesTokenCount") }?.optInt("candidatesTokenCount")
        val ver = root.optString("modelVersion", "").takeIf { it.isNotBlank() }
        return ParsedChunk(
            text = sb.toString(),
            thoughtText = thoughtSb.toString(),
            promptTokens = pTok,
            completionTokens = cTok,
            modelVersion = ver,
            finishReason = blockInfo.finishReason,
            promptBlockReason = blockInfo.promptBlockReason,
            isSafetyBlocked = blockInfo.isBlocked
        )
    }

    private fun mapHttpFailure(code: Int, headers: okhttp3.Headers, rawBody: String): ProviderException {
        val retryAfter = headers["Retry-After"]?.toLongOrNull()
        val parsedMsg = runCatching {
            val json = JSONObject(rawBody)
            json.optJSONObject("error")?.optString("message").orEmpty()
                .ifBlank { json.optString("message", "") }
        }.getOrDefault("")
        val detail = parsedMsg.ifBlank { "HTTP $code from Google Gemini Platform" }

        return when (code) {
            400 -> {
                val safetyCheck = com.example.fusion.reliability.ResponseSafetyHandler.inspectHttpError(400, rawBody)
                ProviderException(
                    httpCode = 400,
                    isTransient = false,
                    isSafetyBlock = safetyCheck.isBlocked,
                    finishReason = if (safetyCheck.isBlocked) safetyCheck.rawReason else null,
                    message = "Gemini Platform rejected request (400): $detail"
                )
            }
            401 -> ProviderException(
                httpCode = 401,
                isAuthFailure = true,
                isTransient = false,
                message = "Gemini Platform credentials invalid (401 Unauthorized): $detail"
            )
            403 -> ProviderException(
                httpCode = 403,
                isAuthFailure = true,
                isTransient = false,
                message = "Gemini Platform access restricted (enterprise/regional eligibility or billing required, HTTP 403): $detail"
            )
            404 -> ProviderException(
                httpCode = 404,
                isTransient = false,
                message = "Gemini model unavailable on this project/region/tier (404): $detail"
            )
            429 -> ProviderException(
                httpCode = 429,
                isRateLimit = true,
                isTransient = true,
                retryAfterSeconds = retryAfter ?: 30L,
                message = "Gemini Platform rate limit reached (429): $detail"
            )
            in 500..599 -> ProviderException(
                httpCode = code,
                isTransient = true,
                message = "Gemini Platform server error ($code): $detail"
            )
            else -> ProviderException(
                httpCode = code,
                isTransient = false,
                message = "Gemini Platform rejected request ($code): $detail"
            )
        }
    }

    companion object {
        fun resolveGemini4ThinkingLevel(mode: ThinkingMode, power: PowerStop): String = when {
            power == PowerStop.MAXIMUM_POWER || power == PowerStop.ULTIMATE_MAX_POWER -> "HIGH"
            mode == ThinkingMode.SUPER_EXTREME || mode == ThinkingMode.CRITICAL -> "HIGH"
            mode == ThinkingMode.HIGH -> "MEDIUM"
            else -> "LOW"
        }

        fun resolveThinkingLevelForModel(modelId: String, mode: ThinkingMode, power: PowerStop): String {
            if (!modelId.contains("neon", ignoreCase = true)) {
                return resolveGemini4ThinkingLevel(mode, power)
            }
            return when {
                power == PowerStop.MAXIMUM_POWER || mode == ThinkingMode.SUPER_EXTREME -> "XHIGH"
                power == PowerStop.ULTIMATE_MAX_POWER || mode == ThinkingMode.CRITICAL -> "HIGH"
                mode == ThinkingMode.HIGH -> "HIGH" // Neon default thinkingLevel = HIGH
                else -> "LOW"
            }
        }

        fun resolveGemini25ThinkingBudget(modelId: String, mode: ThinkingMode, power: PowerStop): Int {
            val isPro = modelId.contains("pro", ignoreCase = true)
            return when {
                power == PowerStop.MAXIMUM_POWER || mode == ThinkingMode.SUPER_EXTREME ->
                    if (isPro) 24_576 else 16_384
                power == PowerStop.ULTIMATE_MAX_POWER || mode == ThinkingMode.CRITICAL ->
                    if (isPro) 16_384 else 8_192
                mode == ThinkingMode.HIGH ->
                    if (isPro) 8_192 else 4_096
                else -> if (isPro) 128 else 0
            }
        }
    }
}
