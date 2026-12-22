package com.example.providers

import android.util.Base64
import android.graphics.Bitmap
import com.example.models.HostingProvider
import com.example.models.ModelModality
import com.example.orchestration.FreeTierGuard
import com.example.orchestration.GuardDecision
import com.example.orchestration.ModelRegistry
import com.example.repositories.AppPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

data class GatewayTelemetryHeaders(
    val provider: String? = null,
    val model: String? = null,
    val fallbackCount: Int = 0,
    val cacheStatus: String? = null,
    val latencyMs: Long = 0L
)

data class GatewayHealthResult(
    val ok: Boolean,
    val message: String,
    val latencyMs: Long,
    val httpCode: Int? = null,
    val configuredProviders: Map<String, Boolean> = emptyMap(),
    val freeTierOnly: Boolean = true,
    val syncedModelsCount: Int = 0,
    val rejectedPaidCount: Int = 0
)

data class ProviderTelemetrySnapshot(
    val activeMode: String = "Direct",
    val activeProvider: String = "Ready",
    val activeModel: String = "—",
    val lastLatencyMs: Long = 0L,
    val lastFallbackCount: Int = 0,
    val lastCacheStatus: String? = null,
    val lastPromptTokens: Int? = null,
    val lastCompletionTokens: Int? = null,
    val fallbackBanner: String? = null,
    val updatedAtMs: Long = 0L
)

/**
 * Dual-mode adapter for the self-hosted $0.00 Cloudflare Workers Smart AI Proxy & Failover Server.
 * Preserves zero-buffering SSE streaming, strict https:// URL enforcement, $0.00 model verification,
 * X-Gateway-* telemetry parsing, and automatic fallback eligibility on Error 1027 / 5xx / DNS / timeouts.
 */
open class SmartGatewayAdapter(
    private val baseUrlProvider: () -> String,
    private val clientTokenProvider: () -> String?,
    override val hostingProvider: HostingProvider = HostingProvider.OPENROUTER_FREE,
    private val client: OkHttpClient = defaultGatewayClient()
) : AIProviderAdapter {

    private val _telemetryFlow = MutableStateFlow(ProviderTelemetrySnapshot())
    val telemetryFlow: StateFlow<ProviderTelemetrySnapshot> = _telemetryFlow.asStateFlow()

    override fun isConfigured(): Boolean {
        val base = normalizedBaseUrl()
        val token = clientTokenProvider()?.trim().orEmpty()
        return AppPreferences.isValidGatewayUrl(base) && token.isNotEmpty()
    }

    fun normalizedBaseUrl(): String = AppPreferences.normalizeGatewayUrl(baseUrlProvider())

    fun recordDirectTelemetry(
        providerName: String,
        modelName: String,
        latencyMs: Long,
        promptTokens: Int?,
        completionTokens: Int?,
        fallbackBanner: String? = null
    ) {
        _telemetryFlow.value = ProviderTelemetrySnapshot(
            activeMode = "Direct",
            activeProvider = providerName,
            activeModel = modelName,
            lastLatencyMs = latencyMs,
            lastFallbackCount = 0,
            lastCacheStatus = null,
            lastPromptTokens = promptTokens,
            lastCompletionTokens = completionTokens,
            fallbackBanner = fallbackBanner,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    fun clearFallbackBanner() {
        val current = _telemetryFlow.value
        if (current.fallbackBanner != null) {
            _telemetryFlow.value = current.copy(fallbackBanner = null)
        }
    }

    override suspend fun testConnection(): ConnectionTestResult {
        val health = checkHealth()
        val providersOnline = health.configuredProviders.count { it.value }
        return ConnectionTestResult(
            success = health.ok,
            message = if (health.ok) {
                "Smart Gateway online ($providersOnline provider${if (providersOnline == 1) "" else "s"} ready, ${health.latencyMs}ms)."
            } else {
                health.message
            },
            latencyMs = health.latencyMs,
            quotaNote = if (health.freeTierOnly) "Cloudflare Worker Free-Tier Proxy ($0.00)" else "Check gateway pricing config",
            httpCode = health.httpCode
        )
    }

    suspend fun checkHealth(): GatewayHealthResult = withContext(Dispatchers.IO) {
        val base = normalizedBaseUrl()
        if (!AppPreferences.isValidGatewayUrl(base)) {
            return@withContext GatewayHealthResult(
                ok = false,
                message = "Gateway URL must start with https:// (e.g., https://my-gw.workers.dev).",
                latencyMs = 0L
            )
        }
        val start = System.currentTimeMillis()
        val request = Request.Builder()
            .url("$base/v1/health")
            .get()
            .header("Accept", "application/json")
            .build()
        try {
            client.newCall(request).execute().use { resp ->
                val latency = System.currentTimeMillis() - start
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext GatewayHealthResult(
                        ok = false,
                        message = describeGatewayFailure(resp.code, bodyStr),
                        latencyMs = latency,
                        httpCode = resp.code
                    )
                }
                val json = runCatching { JSONObject(bodyStr) }.getOrNull()
                val providersObj = json?.optJSONObject("configured_providers")
                val configuredMap = linkedMapOf<String, Boolean>()
                if (providersObj != null) {
                    val keys = providersObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        configuredMap[k] = providersObj.optBoolean(k, false)
                    }
                }
                val freeOnly = json?.optBoolean("free_tier_only", true) ?: true
                GatewayHealthResult(
                    ok = true,
                    message = "Healthy (${configuredMap.count { it.value }} providers configured)",
                    latencyMs = latency,
                    httpCode = resp.code,
                    configuredProviders = configuredMap,
                    freeTierOnly = freeOnly
                )
            }
        } catch (err: Exception) {
            GatewayHealthResult(
                ok = false,
                message = err.localizedMessage ?: "Network error reaching Smart Gateway.",
                latencyMs = System.currentTimeMillis() - start
            )
        }
    }

    suspend fun fetchRemoteGatewayModels(): Result<List<ModelRegistry.RemoteGatewayModel>> =
        withContext(Dispatchers.IO) {
            val base = normalizedBaseUrl()
            val token = clientTokenProvider()?.trim().orEmpty()
            if (!AppPreferences.isValidGatewayUrl(base)) {
                return@withContext Result.failure(IllegalArgumentException("Invalid https:// Gateway URL."))
            }
            if (token.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Gateway Client Token is missing."))
            }
            val request = Request.Builder()
                .url("$base/v1/models")
                .get()
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/json")
                .build()
            runCatching {
                client.newCall(request).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw ProviderException(
                            httpCode = resp.code,
                            isAuthFailure = resp.code == 401 || resp.code == 403,
                            isTransient = resp.code >= 500 || resp.code == 429,
                            isGatewayFallbackEligible = isFallbackEligibleStatus(resp.code, raw),
                            message = describeGatewayFailure(resp.code, raw)
                        )
                    }
                    val json = JSONObject(raw)
                    val arr = json.optJSONArray("data") ?: JSONArray()
                    val parsed = mutableListOf<ModelRegistry.RemoteGatewayModel>()
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val id = obj.optString("id").trim()
                        if (id.isEmpty()) continue
                        val provider = obj.optString("provider").ifBlank {
                            id.substringBefore('/', "")
                        }
                        val modelId = obj.optString("model_id").ifBlank {
                            if (id.contains('/')) id.substringAfter('/') else id
                        }
                        val isFree = obj.optBoolean("free_tier", true)
                        parsed.add(
                            ModelRegistry.RemoteGatewayModel(
                                id = id,
                                provider = provider,
                                modelId = modelId,
                                displayName = obj.optString("name").ifBlank { id },
                                isFree = isFree,
                                contextWindow = obj.optInt("context_window", 131_072),
                                supportsVision = obj.optBoolean("supports_vision", false),
                                supportsJson = obj.optBoolean("supports_json", false)
                            )
                        )
                    }
                    parsed
                }
            }
        }

    override suspend fun fetchModelCatalog(): Result<List<RemoteModelDescriptor>> {
        return fetchRemoteGatewayModels().map { list ->
            list.map { item ->
                RemoteModelDescriptor(
                    id = item.id,
                    promptPrice = if (item.isFree) 0.0 else 1.0,
                    completionPrice = if (item.isFree) 0.0 else 1.0,
                    contextLength = item.contextWindow
                )
            }
        }
    }

    override fun streamChat(request: ProviderRequest): Flow<ProviderStreamEvent> = callbackFlow {
        val startMs = System.currentTimeMillis()
        val base = normalizedBaseUrl()
        val token = clientTokenProvider()?.trim().orEmpty()
        if (!AppPreferences.isValidGatewayUrl(base) || token.isEmpty()) {
            close(
                ProviderException(
                    httpCode = null,
                    isAuthFailure = true,
                    isGatewayFallbackEligible = true,
                    message = "Smart Gateway is not configured (valid https:// URL and Client Token required)."
                )
            )
            return@callbackFlow
        }
        val guardDecision = FreeTierGuard.validate(request.model, isProviderConfigured = true)
        if (guardDecision is GuardDecision.Rejected) {
            close(
                ProviderException(
                    httpCode = 403,
                    isGatewayFallbackEligible = false,
                    message = "Blocked by \$0.00 Free-Tier Guard: ${guardDecision.reason}"
                )
            )
            return@callbackFlow
        }

        val payload = buildGatewayPayload(request, stream = true)
        val isFast = !request.isBuildMode &&
            request.thinkingMode == com.example.data.models.ThinkingMode.NORMAL &&
            request.powerStop == com.example.data.models.PowerStop.DEFAULT
        val readMs = when {
            request.timeoutMs < 15_000L -> request.timeoutMs.coerceAtLeast(50L)
            isFast -> 15_000L
            else -> request.timeoutMs.coerceIn(35_000L, 90_000L)
        }
        val callMs = when {
            request.timeoutMs < 15_000L -> request.timeoutMs.coerceAtLeast(50L)
            isFast -> 30_000L
            else -> (request.timeoutMs + 15_000L).coerceIn(75_000L, 120_000L)
        }
        val okClient = client.newBuilder()
            .connectTimeout(if (isFast) 8_000L else 10_000L, TimeUnit.MILLISECONDS)
            .readTimeout(readMs, TimeUnit.MILLISECONDS)
            .callTimeout(callMs, TimeUnit.MILLISECONDS)
            .build()

        val httpRequest = Request.Builder()
            .url("$base/v1/chat/completions")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Authorization", "Bearer $token")
            .header("Accept", "text/event-stream")
            .header("Content-Type", "application/json")
            .build()

        val call = okClient.newCall(httpRequest)
        try {
            call.execute().use { resp ->
                val headers = parseTelemetryHeaders(resp.headers::get, System.currentTimeMillis() - startMs)
                if (!resp.isSuccessful) {
                    val errBody = resp.body?.string().orEmpty()
                    throw ProviderException(
                        httpCode = resp.code,
                        isRateLimit = resp.code == 429,
                        isAuthFailure = resp.code == 401 || resp.code == 403,
                        isTransient = resp.code >= 500 || resp.code == 429,
                        isGatewayFallbackEligible = isFallbackEligibleStatus(resp.code, errBody),
                        message = describeGatewayFailure(resp.code, errBody)
                    )
                }
                val body = resp.body ?: throw ProviderException(
                    httpCode = resp.code,
                    isTransient = true,
                    isGatewayFallbackEligible = true,
                    message = "Empty SSE response from Smart Gateway."
                )

                val fullText = StringBuilder()
                var promptTokens: Int? = null
                var completionTokens: Int? = null
                var returnedModel: String? = headers.model

                BufferedReader(InputStreamReader(body.byteStream(), Charsets.UTF_8)).use { reader ->
                    var line = reader.readLine()
                    while (line != null) {
                        val trimmed = line.trim()
                        if (trimmed.startsWith("data:")) {
                            val data = trimmed.removePrefix("data:").trim()
                            if (data == "[DONE]") break
                            if (data.startsWith("{")) {
                                val chunk = runCatching { JSONObject(data) }.getOrNull()
                                if (chunk != null) {
                                    if (returnedModel.isNullOrBlank()) {
                                        returnedModel = chunk.optString("model").takeIf { it.isNotBlank() }
                                    }
                                    val usage = chunk.optJSONObject("usage")
                                    if (usage != null) {
                                        if (usage.has("prompt_tokens")) promptTokens = usage.optInt("prompt_tokens")
                                        if (usage.has("completion_tokens")) completionTokens = usage.optInt("completion_tokens")
                                    }
                                    val choices = chunk.optJSONArray("choices")
                                    val delta = choices?.optJSONObject(0)?.optJSONObject("delta")
                                    val reasoningDelta = delta?.optString("reasoning_content")?.takeIf { it.isNotEmpty() }
                                        ?: delta?.optString("reasoning")?.takeIf { it.isNotEmpty() }
                                    if (reasoningDelta != null) {
                                        trySend(ProviderStreamEvent.ThinkingDelta(reasoningDelta))
                                    }
                                    val contentDelta = delta?.optString("content")?.takeIf { it.isNotEmpty() }
                                    if (contentDelta != null) {
                                        fullText.append(contentDelta)
                                        trySend(ProviderStreamEvent.TextDelta(contentDelta))
                                    }
                                }
                            }
                        }
                        line = reader.readLine()
                    }
                }

                val totalLatency = if (headers.latencyMs > 0L) headers.latencyMs else (System.currentTimeMillis() - startMs)
                val estPrompt = promptTokens ?: estimateTokens(request.prompt + (request.systemInstruction.orEmpty()))
                val estCompletion = completionTokens ?: estimateTokens(fullText.toString())
                _telemetryFlow.value = ProviderTelemetrySnapshot(
                    activeMode = "Gateway",
                    activeProvider = headers.provider ?: "smart-gateway",
                    activeModel = headers.model ?: returnedModel ?: request.model.officialModelId,
                    lastLatencyMs = totalLatency,
                    lastFallbackCount = headers.fallbackCount,
                    lastCacheStatus = headers.cacheStatus,
                    lastPromptTokens = estPrompt,
                    lastCompletionTokens = estCompletion,
                    fallbackBanner = null,
                    updatedAtMs = System.currentTimeMillis()
                )
                trySend(
                    ProviderStreamEvent.Completed(
                        ProviderCompletionResult(
                            text = fullText.toString(),
                            promptTokens = estPrompt,
                            completionTokens = estCompletion,
                            quotaNote = "Smart Gateway Free Pool (\$0.00)",
                            latencyMs = totalLatency,
                            appliedReasoningConfig = if (request.reasoningEnabled == false) "Reasoning Off" else request.thinkingMode.name,
                            serverReturnedModelId = headers.model ?: returnedModel,
                            rawServerModelId = returnedModel,
                            gatewayProvider = headers.provider,
                            gatewayModel = headers.model,
                            gatewayFallbackCount = headers.fallbackCount,
                            gatewayCacheStatus = headers.cacheStatus,
                            viaSmartGateway = true
                        )
                    )
                )
                close()
            }
        } catch (err: ProviderException) {
            close(err)
        } catch (err: Exception) {
            close(wrapNetworkException(err))
        }

        awaitClose { call.cancel() }
    }

    override suspend fun generateChat(request: ProviderRequest): ProviderCompletionResult =
        withContext(Dispatchers.IO) {
            val startMs = System.currentTimeMillis()
            val base = normalizedBaseUrl()
            val token = clientTokenProvider()?.trim().orEmpty()
            if (!AppPreferences.isValidGatewayUrl(base) || token.isEmpty()) {
                throw ProviderException(
                    httpCode = null,
                    isAuthFailure = true,
                    isGatewayFallbackEligible = true,
                    message = "Smart Gateway is not configured."
                )
            }
            val guardDecision = FreeTierGuard.validate(request.model, isProviderConfigured = true)
            if (guardDecision is GuardDecision.Rejected) {
                throw ProviderException(
                    httpCode = 403,
                    isGatewayFallbackEligible = false,
                    message = "Blocked by \$0.00 Free-Tier Guard: ${guardDecision.reason}"
                )
            }

            val payload = buildGatewayPayload(request, stream = false)
            val isFast = !request.isBuildMode &&
                request.thinkingMode == com.example.data.models.ThinkingMode.NORMAL &&
                request.powerStop == com.example.data.models.PowerStop.DEFAULT
            val readMs = when {
                request.timeoutMs < 15_000L -> request.timeoutMs.coerceAtLeast(50L)
                isFast -> 15_000L
                else -> request.timeoutMs.coerceIn(35_000L, 90_000L)
            }
            val callMs = when {
                request.timeoutMs < 15_000L -> request.timeoutMs.coerceAtLeast(50L)
                isFast -> 30_000L
                else -> (request.timeoutMs + 15_000L).coerceIn(75_000L, 120_000L)
            }
            val okClient = client.newBuilder()
                .connectTimeout(if (isFast) 8_000L else 10_000L, TimeUnit.MILLISECONDS)
                .readTimeout(readMs, TimeUnit.MILLISECONDS)
                .callTimeout(callMs, TimeUnit.MILLISECONDS)
                .build()
            val httpRequest = Request.Builder()
                .url("$base/v1/chat/completions")
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .build()

            try {
                okClient.newCall(httpRequest).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    val headers = parseTelemetryHeaders(resp.headers::get, System.currentTimeMillis() - startMs)
                    if (!resp.isSuccessful) {
                        throw ProviderException(
                            httpCode = resp.code,
                            isRateLimit = resp.code == 429,
                            isAuthFailure = resp.code == 401 || resp.code == 403,
                            isTransient = resp.code >= 500 || resp.code == 429,
                            isGatewayFallbackEligible = isFallbackEligibleStatus(resp.code, raw),
                            message = describeGatewayFailure(resp.code, raw)
                        )
                    }
                    val json = JSONObject(raw)
                    val choices = json.optJSONArray("choices")
                    val message = choices?.optJSONObject(0)?.optJSONObject("message")
                    val text = message?.optString("content").orEmpty()
                    val usage = json.optJSONObject("usage")
                    val promptTokens = usage?.takeIf { it.has("prompt_tokens") }?.optInt("prompt_tokens")
                        ?: estimateTokens(request.prompt + request.systemInstruction.orEmpty())
                    val completionTokens = usage?.takeIf { it.has("completion_tokens") }?.optInt("completion_tokens")
                        ?: estimateTokens(text)
                    val returnedModel = json.optString("model").takeIf { it.isNotBlank() }
                    val totalLatency = if (headers.latencyMs > 0L) headers.latencyMs else (System.currentTimeMillis() - startMs)

                    _telemetryFlow.value = ProviderTelemetrySnapshot(
                        activeMode = "Gateway",
                        activeProvider = headers.provider ?: "smart-gateway",
                        activeModel = headers.model ?: returnedModel ?: request.model.officialModelId,
                        lastLatencyMs = totalLatency,
                        lastFallbackCount = headers.fallbackCount,
                        lastCacheStatus = headers.cacheStatus,
                        lastPromptTokens = promptTokens,
                        lastCompletionTokens = completionTokens,
                        fallbackBanner = null,
                        updatedAtMs = System.currentTimeMillis()
                    )

                    ProviderCompletionResult(
                        text = text,
                        promptTokens = promptTokens,
                        completionTokens = completionTokens,
                        quotaNote = "Smart Gateway Free Pool (\$0.00)",
                        latencyMs = totalLatency,
                        appliedReasoningConfig = if (request.reasoningEnabled == false) "Reasoning Off" else request.thinkingMode.name,
                        serverReturnedModelId = headers.model ?: returnedModel,
                        rawServerModelId = returnedModel,
                        gatewayProvider = headers.provider,
                        gatewayModel = headers.model,
                        gatewayFallbackCount = headers.fallbackCount,
                        gatewayCacheStatus = headers.cacheStatus,
                        viaSmartGateway = true
                    )
                }
            } catch (err: ProviderException) {
                throw err
            } catch (err: Exception) {
                throw wrapNetworkException(err)
            }
        }

    internal fun buildGatewayPayload(request: ProviderRequest, stream: Boolean): JSONObject {
        val messages = JSONArray()
        request.systemInstruction?.trim()?.takeIf { it.isNotEmpty() }?.let { sys ->
            messages.put(JSONObject().put("role", "system").put("content", sys))
        }
        request.history.forEach { turn ->
            messages.put(JSONObject().put("role", turn.role).put("content", turn.text))
        }
        val bitmap = request.imageBitmap
        if (bitmap != null) {
            val contentArr = JSONArray()
                .put(JSONObject().put("type", "text").put("text", request.prompt))
                .put(
                    JSONObject()
                        .put("type", "image_url")
                        .put("image_url", JSONObject().put("url", encodeBitmapDataUrl(bitmap)))
                )
            messages.put(JSONObject().put("role", "user").put("content", contentArr))
        } else {
            messages.put(JSONObject().put("role", "user").put("content", request.prompt))
        }

        val routedModel = when {
            request.imageBitmap != null -> "vision"
            request.isBuildMode -> "coding"
            else -> "auto"
        }

        val payload = JSONObject()
            .put("model", routedModel)
            .put("messages", messages)
            .put("stream", stream)

        val safeTemp = (request.temperature ?: AppPreferences.DEFAULT_TEMPERATURE)
            .coerceIn(AppPreferences.MIN_TEMPERATURE, AppPreferences.MAX_TEMPERATURE)
        payload.put("temperature", safeTemp)

        val safeMaxTokens = (request.maxOutputTokens ?: AppPreferences.DEFAULT_MAX_OUTPUT_TOKENS)
            .coerceIn(AppPreferences.MIN_OUTPUT_TOKENS, AppPreferences.MAX_FREE_OUTPUT_TOKENS)
        payload.put("max_tokens", safeMaxTokens)

        if (request.jsonOutputMode && request.model.supportedModalities.contains(ModelModality.JSON_MODE)) {
            payload.put("response_format", JSONObject().put("type", "json_object"))
        }
        if (request.reasoningEnabled == false) {
            payload.put("include_reasoning", false)
        }
        return payload
    }

    private fun wrapNetworkException(err: Exception): ProviderException {
        val isTimeout = err is java.io.InterruptedIOException || err is SocketTimeoutException
        val isDns = !isTimeout && (err is UnknownHostException || err is IOException)
        return ProviderException(
            httpCode = null,
            isTransient = isTimeout || isDns,
            isGatewayFallbackEligible = isTimeout || isDns,
            message = when {
                isTimeout -> "Smart Gateway timed out."
                isDns -> "Smart Gateway unreachable (${err.localizedMessage ?: "network error"})."
                else -> err.localizedMessage ?: "Smart Gateway request failed."
            },
            cause = err
        )
    }

    private fun encodeBitmapDataUrl(bitmap: Bitmap): String {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
        return "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        const val GATEWAY_BUSY_FALLBACK_NOTICE = "Gateway busy — switched to Direct Mode"

        fun defaultGatewayClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        fun parseTelemetryHeaders(
            headerLookup: (String) -> String?,
            fallbackLatencyMs: Long = 0L
        ): GatewayTelemetryHeaders {
            val provider = headerLookup("X-Gateway-Provider")?.trim()?.takeIf { it.isNotEmpty() }
            val model = headerLookup("X-Gateway-Model")?.trim()?.takeIf { it.isNotEmpty() }
            val fallbackCount = headerLookup("X-Gateway-Fallback-Count")?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            val cacheStatus = headerLookup("X-Gateway-Cache-Status")?.trim()?.takeIf { it.isNotEmpty() }
            val latencyMs = headerLookup("X-Gateway-Latency-Ms")?.trim()?.toLongOrNull()?.coerceAtLeast(0L) ?: fallbackLatencyMs
            return GatewayTelemetryHeaders(
                provider = provider,
                model = model,
                fallbackCount = fallbackCount,
                cacheStatus = cacheStatus,
                latencyMs = latencyMs
            )
        }

        fun isFallbackEligibleStatus(httpCode: Int, rawBody: String): Boolean {
            if (httpCode >= 500 || httpCode == 408 || httpCode == 429 || httpCode == 401 || httpCode == 403) return true
            return rawBody.contains("1027") || rawBody.contains("exceeded", ignoreCase = true)
        }

        fun describeGatewayFailure(httpCode: Int, rawBody: String): String {
            if (rawBody.contains("1027")) {
                return "Cloudflare Worker free request limit reached (Error 1027)."
            }
            return when (httpCode) {
                401 -> "Gateway rejected Client Token (HTTP 401)."
                403 -> "Gateway blocked request (HTTP 403 — check \$0.00 free-tier policy or token)."
                429 -> "Smart Gateway rate limited (HTTP 429)."
                in 500..599 -> "Smart Gateway error (HTTP $httpCode)."
                else -> "Smart Gateway returned HTTP $httpCode."
            }
        }

        fun estimateTokens(text: String): Int =
            if (text.isBlank()) 0 else ((text.length + 3) / 4).coerceAtLeast(1)
    }
}
