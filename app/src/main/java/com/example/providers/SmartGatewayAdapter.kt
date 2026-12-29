package com.example.providers

import android.graphics.Bitmap
import android.util.Base64
import com.example.data.models.PowerStop
import com.example.data.models.ThinkingMode
import com.example.models.HostingProvider
import com.example.models.ModelModality
import com.example.orchestration.FreeTierGuard
import com.example.orchestration.GuardDecision
import com.example.orchestration.ModelRegistry
import com.example.repositories.AppPreferences
import com.example.thinking.ReasoningParamStyle
import com.example.thinking.RequestParameterSanitizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import com.example.branding.ServerBranding
import com.example.voice.CloudVoiceLibrary
import com.example.voice.CloudVoicePersona
import okhttp3.ConnectionPool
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
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

data class GatewayAuthCredential(
    val token: String,
    val authMode: String // "master_token" or "firebase_jwt"
)

data class SuperMixedGatewayResult(
    val provider: String,
    val model: String,
    val ok: Boolean,
    val httpStatus: Int,
    val latencyMs: Long,
    val reasoningApplied: String,
    val content: String? = null,
    val error: String? = null
)

data class GatewayStageResult(
    val stage: Int,
    val name: String,
    val passed: Boolean,
    val latencyMs: Long = 0L,
    val detail: String = ""
)

data class GatewayLiveProbeResult(
    val provider: String,
    val ok: Boolean,
    val httpStatus: Int,
    val latencyMs: Long,
    val workingKeys: Int,
    val totalKeys: Int
)

data class GatewayVerificationResult(
    val ok: Boolean,
    val verified: Boolean = false,
    val stagesPassed: Int = 0,
    val stages: List<GatewayStageResult> = emptyList(),
    val authMode: String? = null,
    val uid: String? = null,
    val uidHash: String? = null,
    val serverNonceEcho: String? = null,
    val serverTimestampUtc: String? = null,
    val unlimitedFreeAccess: Boolean = false,
    val activeProviders: List<String> = emptyList(),
    val activeProviderCount: Int = 0,
    val configuredProviders: Map<String, Boolean> = emptyMap(),
    val workersAiBound: Boolean? = null,
    val liveProbeResults: List<GatewayLiveProbeResult> = emptyList(),
    val failedStage: Int? = null,
    val stageName: String? = null,
    val message: String,
    val httpCode: Int? = null,
    val latencyMs: Long = 0L,
    val brandName: String = ServerBranding.SERVER_BRAND_NAME,
    val serverVersion: String = ServerBranding.SERVER_VERSION
) {
    fun formatFailureHeadline(): String {
        val stage = failedStage
        val cleanMsg = message.ifBlank { "Smart Gateway verification failed." }
        return if (stage != null && stage in 1..5) {
            "Stage $stage/5 Failed: $cleanMsg"
        } else {
            cleanMsg
        }
    }
}

enum class GatewayActivationStatusKind {
    CHECKING,
    ALL_ACTIVATED,
    PARTIAL_ACTIVATED,
    DISCONNECTED
}

data class GatewayActivationStatus(
    val kind: GatewayActivationStatusKind = GatewayActivationStatusKind.DISCONNECTED,
    val headline: String = "Smart Gateway not connected",
    val detailLine: String = "Sign in with Google or configure a Gateway Client Token to activate Smart Gateway API keys.",
    val activeProviderLabels: List<String> = emptyList(),
    val unavailableProviderLabels: List<String> = emptyList(),
    val workersAiBound: Boolean = false,
    val httpCode: Int? = null,
    val latencyMs: Long = 0L,
    val checkedAtMs: Long = 0L
)

data class GatewayTelemetryHeaders(
    val provider: String? = null,
    val model: String? = null,
    val fallbackCount: Int = 0,
    val cacheStatus: String? = null,
    val latencyMs: Long = 0L,
    val authStage: String? = null,
    val authMode: String? = null,
    val reasoningApplied: String? = null,
    val maxTokens: Int? = null
)

data class GatewayHealthResult(
    val ok: Boolean,
    val message: String,
    val latencyMs: Long,
    val httpCode: Int? = null,
    val configuredProviders: Map<String, Boolean> = emptyMap(),
    val freeTierOnly: Boolean = true,
    val unlimitedFreeAccess: Boolean = true,
    val syncedModelsCount: Int = 0,
    val rejectedPaidCount: Int = 0,
    val brandName: String = ServerBranding.SERVER_BRAND_NAME,
    val serverVersion: String = ServerBranding.SERVER_VERSION
)

data class GatewayKeyPoolEntry(
    val provider: String,
    val configured: Boolean,
    val totalKeys: Int,
    val healthyKeys: Int,
    val coolingDownKeys: Int,
    val avgLatencyMs: Long? = null,
    val healthScore: Int = 0
)

data class GatewayKeyPoolSnapshot(
    val ok: Boolean,
    val brandName: String = ServerBranding.SERVER_BRAND_NAME,
    val activeProviderCount: Int = 0,
    val totalHealthyKeys: Int = 0,
    val providers: List<GatewayKeyPoolEntry> = emptyList(),
    val latencyMs: Long = 0L,
    val message: String = ""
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
    val lastAuthStage: String? = null,
    val lastAuthMode: String? = null,
    val lastReasoningApplied: String? = null,
    val lastMaxTokens: Int? = null,
    val fallbackBanner: String? = null,
    val updatedAtMs: Long = 0L
)

/**
 * Splits inline `<think>...</think>` blocks safely across arbitrary streaming chunk boundaries.
 */
internal class InlineThinkStreamSplitter {
    private var inThink = false
    private val pending = StringBuilder()

    data class SplitPiece(val thinking: String, val text: String)

    fun process(chunk: String): SplitPiece {
        if (chunk.isEmpty()) return SplitPiece("", "")
        pending.append(chunk)
        val thinkOut = StringBuilder()
        val textOut = StringBuilder()

        while (pending.isNotEmpty()) {
            val current = pending.toString()
            val tag = if (inThink) "</think>" else "<think>"
            val idx = current.indexOf(tag, ignoreCase = true)
            if (idx >= 0) {
                val before = current.substring(0, idx)
                if (inThink) thinkOut.append(before) else textOut.append(before)
                pending.delete(0, idx + tag.length)
                inThink = !inThink
                continue
            }
            // Hold back a potential partial tag prefix at the end of the buffer.
            val holdBack = partialTagSuffixLength(current, tag)
            val safeLen = current.length - holdBack
            if (safeLen > 0) {
                val safe = current.substring(0, safeLen)
                if (inThink) thinkOut.append(safe) else textOut.append(safe)
                pending.delete(0, safeLen)
            }
            break
        }
        return SplitPiece(thinkOut.toString(), textOut.toString())
    }

    fun flush(): SplitPiece {
        if (pending.isEmpty()) return SplitPiece("", "")
        val leftover = pending.toString()
        pending.clear()
        return if (inThink) SplitPiece(leftover, "") else SplitPiece("", leftover)
    }

    private fun partialTagSuffixLength(text: String, tag: String): Int {
        val maxCheck = minOf(text.length, tag.length - 1)
        for (len in maxCheck downTo 1) {
            if (text.endsWith(tag.substring(0, len), ignoreCase = true)) {
                return len
            }
        }
        return 0
    }
}

/**
 * Dual-mode adapter for the self-hosted $0.00 Cloudflare Workers Smart AI Proxy & Failover Server.
 * Preserves full-power model IDs, Thinking/Reasoning parameters, deep-thinking streaming timeouts,
 * anti-replay nonce verification, live upstream canary probing, and dual-auth 401 token refresh.
 */
open class SmartGatewayAdapter(
    private val baseUrlProvider: () -> String,
    private val clientTokenProvider: () -> String?,
    override val hostingProvider: HostingProvider = HostingProvider.OPENROUTER_FREE,
    private val client: OkHttpClient = defaultGatewayClient(),
    private val authCredentialProvider: (suspend (forceRefresh: Boolean) -> GatewayAuthCredential?)? = null,
    private val hasFirebaseSessionProvider: () -> Boolean = { false },
    private val appPackageName: String = DEFAULT_APP_PACKAGE,
    private val appVersionName: String = com.example.BuildConfig.VERSION_NAME
) : AIProviderAdapter {

    private val _telemetryFlow = MutableStateFlow(ProviderTelemetrySnapshot())
    val telemetryFlow: StateFlow<ProviderTelemetrySnapshot> = _telemetryFlow.asStateFlow()

    private val _verificationFlow = MutableStateFlow<GatewayVerificationResult?>(null)
    val verificationFlow: StateFlow<GatewayVerificationResult?> = _verificationFlow.asStateFlow()

    private val _isVerifyingFlow = MutableStateFlow(false)
    val isVerifyingFlow: StateFlow<Boolean> = _isVerifyingFlow.asStateFlow()

    private val _activationStatusFlow = MutableStateFlow(
        evaluateActivationStatus(
            verification = null,
            isVerifying = false,
            hasGatewayCredential = hasAnyGatewayCredential(),
            gatewayBaseUrl = normalizedBaseUrl()
        )
    )
    val activationStatusFlow: StateFlow<GatewayActivationStatus> = _activationStatusFlow.asStateFlow()

    @Volatile
    var verifiedGatewayProviders: Map<String, Boolean> = emptyMap()
        private set

    fun refreshActivationStatusSnapshot() {
        _activationStatusFlow.value = evaluateActivationStatus(
            verification = _verificationFlow.value,
            isVerifying = _isVerifyingFlow.value,
            hasGatewayCredential = hasAnyGatewayCredential(),
            gatewayBaseUrl = normalizedBaseUrl()
        )
    }

    private fun publishVerificationState(result: GatewayVerificationResult) {
        if (result.ok && result.configuredProviders.values.any { it }) {
            verifiedGatewayProviders = result.configuredProviders
        } else if (result.ok && result.activeProviders.isNotEmpty()) {
            verifiedGatewayProviders = result.activeProviders.associateWith { true }
        }
        _verificationFlow.value = result
        _activationStatusFlow.value = evaluateActivationStatus(
            verification = result,
            isVerifying = false,
            hasGatewayCredential = hasAnyGatewayCredential(),
            gatewayBaseUrl = normalizedBaseUrl()
        )
    }

    override fun isConfigured(): Boolean {
        val base = normalizedBaseUrl()
        val hasMasterToken = clientTokenProvider()?.trim()?.isNotEmpty() == true
        val hasFirebaseUser = hasFirebaseSessionProvider()
        return AppPreferences.isValidGatewayUrl(base) && (hasMasterToken || hasFirebaseUser)
    }

    fun normalizedBaseUrl(): String = AppPreferences.normalizeGatewayUrl(baseUrlProvider())

    fun hasAnyGatewayCredential(): Boolean {
        val hasMasterToken = clientTokenProvider()?.trim()?.isNotEmpty() == true
        return hasMasterToken || hasFirebaseSessionProvider()
    }

    suspend fun resolveCredential(forceRefresh: Boolean = false): GatewayAuthCredential? {
        if (authCredentialProvider != null) {
            return authCredentialProvider.invoke(forceRefresh)?.takeIf { it.token.isNotBlank() }
        }
        val token = clientTokenProvider()?.trim().orEmpty()
        return if (token.isNotEmpty()) {
            GatewayAuthCredential(token = token, authMode = AUTH_MODE_MASTER_TOKEN)
        } else {
            null
        }
    }

    private fun Request.Builder.applyGatewayHeaders(
        token: String,
        accept: String,
        verifyNonce: String? = null
    ): Request.Builder = this
        .header("Authorization", "Bearer $token")
        .header("Accept", accept)
        .header("X-App-Package", appPackageName)
        .header("X-App-Version", appVersionName.ifBlank { "1.0" })
        .apply {
            if (!verifyNonce.isNullOrBlank()) {
                header("X-Verify-Nonce", verifyNonce)
            }
        }

    fun clearVerificationStatus() {
        _verificationFlow.value = null
        _isVerifyingFlow.value = false
        _activationStatusFlow.value = evaluateActivationStatus(
            verification = null,
            isVerifying = false,
            hasGatewayCredential = hasAnyGatewayCredential(),
            gatewayBaseUrl = normalizedBaseUrl()
        )
    }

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

    internal fun buildStreamingClientFor(request: ProviderRequest): OkHttpClient {
        val explicitShortTestTimeout = request.timeoutMs in 50L..14_999L
        val connectSec = STREAM_CONNECT_TIMEOUT_SECONDS
        val writeSec = STREAM_WRITE_TIMEOUT_SECONDS
        val readMs = if (explicitShortTestTimeout) {
            request.timeoutMs
        } else {
            maxOf(STREAM_READ_TIMEOUT_SECONDS * 1_000L, request.timeoutMs)
        }
        val callMs = if (explicitShortTestTimeout) {
            request.timeoutMs
        } else {
            maxOf(STREAM_CALL_TIMEOUT_SECONDS * 1_000L, readMs + 60_000L)
        }
        return client.newBuilder()
            .connectTimeout(connectSec, TimeUnit.SECONDS)
            .writeTimeout(writeSec, TimeUnit.SECONDS)
            .readTimeout(readMs, TimeUnit.MILLISECONDS)
            .callTimeout(callMs, TimeUnit.MILLISECONDS)
            .build()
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
                val unlimitedFree = json?.optBoolean("unlimited_free_access", true) ?: true
                val brandName = json?.optString("brand_name")?.takeIf { it.isNotBlank() }
                    ?: ServerBranding.SERVER_BRAND_NAME
                val serverVersion = json?.optString("version")?.takeIf { it.isNotBlank() }
                    ?: ServerBranding.SERVER_VERSION
                if (configuredMap.values.any { it }) {
                    verifiedGatewayProviders = configuredMap
                }
                GatewayHealthResult(
                    ok = true,
                    message = "Healthy (${configuredMap.count { it.value }} providers configured)",
                    latencyMs = latency,
                    httpCode = resp.code,
                    configuredProviders = configuredMap,
                    freeTierOnly = freeOnly,
                    unlimitedFreeAccess = unlimitedFree,
                    brandName = brandName,
                    serverVersion = serverVersion
                )
            }
        } catch (err: Exception) {
            if (err is kotlinx.coroutines.CancellationException) throw err
            GatewayHealthResult(
                ok = false,
                message = err.localizedMessage ?: "Network error reaching Smart Gateway.",
                latencyMs = System.currentTimeMillis() - start
            )
        }
    }

    /**
     * Silent connection-pool warm-up ping (`HEAD /v1/health`) to pre-establish TLS/HTTP2 sockets
     * so the user's first AI prompt, key check, or voice request responds instantaneously.
     */
    suspend fun warmUpConnection(): Long = withContext(Dispatchers.IO) {
        val base = normalizedBaseUrl()
        if (!AppPreferences.isValidGatewayUrl(base)) return@withContext -1L
        val start = System.currentTimeMillis()
        val fastClient = client.newBuilder()
            .callTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .build()
        val req = Request.Builder()
            .url("$base/v1/health")
            .head()
            .build()
        runCatching {
            fastClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) System.currentTimeMillis() - start else -1L
            }
        }.getOrDefault(-1L)
    }

    /**
     * Fetches zero-secret key pool health telemetry (`GET /v1/keys/pool?provider=...`).
     */
    suspend fun fetchKeyPoolStatus(provider: String = "all"): GatewayKeyPoolSnapshot = withContext(Dispatchers.IO) {
        val base = normalizedBaseUrl()
        if (!AppPreferences.isValidGatewayUrl(base)) {
            return@withContext GatewayKeyPoolSnapshot(ok = false, message = "Invalid gateway URL.")
        }
        val cred = resolveCredential(forceRefresh = false)
            ?: return@withContext GatewayKeyPoolSnapshot(ok = false, message = "Sign in or configure gateway token first.")
        val start = System.currentTimeMillis()
        val fastClient = client.newBuilder()
            .callTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
        val safeProvider = provider.trim().lowercase().ifBlank { "all" }
        val req = Request.Builder()
            .url("$base/v1/keys/pool?provider=$safeProvider")
            .applyGatewayHeaders(cred.token, accept = "application/json")
            .get()
            .build()
        try {
            fastClient.newCall(req).execute().use { resp ->
                val latency = System.currentTimeMillis() - start
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext GatewayKeyPoolSnapshot(
                        ok = false,
                        latencyMs = latency,
                        message = describeGatewayFailure(resp.code, raw)
                    )
                }
                val json = JSONObject(raw)
                val arr = json.optJSONArray("providers") ?: JSONArray()
                val entries = buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        add(
                            GatewayKeyPoolEntry(
                                provider = obj.optString("provider"),
                                configured = obj.optBoolean("configured", false),
                                totalKeys = obj.optInt("total_keys", 0),
                                healthyKeys = obj.optInt("healthy_keys", 0),
                                coolingDownKeys = obj.optInt("cooling_down_keys", 0),
                                avgLatencyMs = obj.takeIf { it.has("avg_latency_ms") && !it.isNull("avg_latency_ms") }
                                    ?.optLong("avg_latency_ms"),
                                healthScore = obj.optInt("health_score", 0)
                            )
                        )
                    }
                }
                GatewayKeyPoolSnapshot(
                    ok = true,
                    brandName = json.optString("brand_name").ifBlank { ServerBranding.SERVER_BRAND_NAME },
                    activeProviderCount = json.optInt("active_provider_count", entries.count { it.configured }),
                    totalHealthyKeys = json.optInt("total_healthy_keys", entries.sumOf { it.healthyKeys }),
                    providers = entries,
                    latencyMs = latency,
                    message = "OK"
                )
            }
        } catch (err: Exception) {
            if (err is kotlinx.coroutines.CancellationException) throw err
            GatewayKeyPoolSnapshot(
                ok = false,
                latencyMs = System.currentTimeMillis() - start,
                message = err.localizedMessage ?: "Failed to fetch key pool status."
            )
        }
    }

    /**
     * Fetches the curated Cloud Neural Voice Library (`GET /v1/voices`), falling back cleanly to the
     * built-in catalog when offline or unauthenticated.
     */
    suspend fun fetchVoiceLibrary(): List<CloudVoicePersona> = withContext(Dispatchers.IO) {
        val base = normalizedBaseUrl()
        val cred = resolveCredential(forceRefresh = false)
        if (!AppPreferences.isValidGatewayUrl(base) || cred == null) {
            return@withContext CloudVoiceLibrary.DEFAULT_VOICES
        }
        val fastClient = client.newBuilder()
            .callTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
        val req = Request.Builder()
            .url("$base/v1/voices")
            .applyGatewayHeaders(cred.token, accept = "application/json")
            .get()
            .build()
        runCatching {
            fastClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use CloudVoiceLibrary.DEFAULT_VOICES
                CloudVoiceLibrary.parseRemoteVoicesJson(resp.body?.string().orEmpty())
            }
        }.getOrDefault(CloudVoiceLibrary.DEFAULT_VOICES)
    }

    /**
     * Executes the anti-fake 5-stage verification check with a fresh random `X-Verify-Nonce`.
     * Rejects any cached/spoofed response where `server_nonce_echo != sentNonce` or `stages_passed < 5`.
     * When [liveProbe] is true, calls `POST /v1/auth/verify?live_probe=true` to test real upstream keys.
     */
    suspend fun verifyFiveStageGatewayAccess(
        liveProbe: Boolean = false
    ): GatewayVerificationResult = withContext(Dispatchers.IO) {
        _isVerifyingFlow.value = true
        _activationStatusFlow.value = evaluateActivationStatus(
            verification = _verificationFlow.value,
            isVerifying = true,
            hasGatewayCredential = hasAnyGatewayCredential(),
            gatewayBaseUrl = normalizedBaseUrl()
        )
        try {
            val base = normalizedBaseUrl()
            if (!AppPreferences.isValidGatewayUrl(base)) {
                return@withContext GatewayVerificationResult(
                    ok = false,
                    message = "Gateway URL must start with https:// (e.g., https://my-gw.workers.dev)."
                ).also { publishVerificationState(it) }
            }
            val initialCred = resolveCredential(forceRefresh = false)
                ?: return@withContext GatewayVerificationResult(
                    ok = false,
                    message = "Sign in with Google or configure a Gateway Client Token first."
                ).also { publishVerificationState(it) }

            val sentNonce = generateVerifyNonce()
            val start = System.currentTimeMillis()
            var currentCred: GatewayAuthCredential = initialCred
            var retried = false
            val verifyUrl = if (liveProbe) "$base/v1/auth/verify?live_probe=true" else "$base/v1/auth/verify"
            val probeClient = if (liveProbe) {
                client.newBuilder()
                    .readTimeout(25, TimeUnit.SECONDS)
                    .callTimeout(35, TimeUnit.SECONDS)
                    .build()
            } else {
                client
            }

            try {
                while (true) {
                    val builder = Request.Builder()
                        .url(verifyUrl)
                        .applyGatewayHeaders(currentCred.token, accept = "application/json", verifyNonce = sentNonce)
                    val request = if (liveProbe) {
                        builder
                            .header("Content-Type", "application/json")
                            .post(JSONObject().put("live_probe", true).toString().toRequestBody(JSON_MEDIA_TYPE))
                            .build()
                    } else {
                        builder.get().build()
                    }

                    probeClient.newCall(request).execute().use { resp ->
                        val raw = resp.body?.string().orEmpty()
                        val latency = System.currentTimeMillis() - start
                        if (resp.code == 401 && !retried && currentCred.authMode == AUTH_MODE_FIREBASE_JWT) {
                            val refreshed = resolveCredential(forceRefresh = true)
                            if (refreshed != null && refreshed.token != currentCred.token) {
                                currentCred = refreshed
                                retried = true
                                return@use
                            }
                        }
                        val json = runCatching { JSONObject(raw) }.getOrNull()
                        val stagesList = parseStagesJson(json?.optJSONArray("stages"))
                        val configuredMap = parseConfiguredProvidersJson(json?.optJSONObject("configured_providers"))
                        val workersAiBound = json?.takeIf { it.has("workers_ai_bound") }
                            ?.optBoolean("workers_ai_bound", false)
                        val providersArr = json?.optJSONArray("active_providers") ?: JSONArray()
                        val providersList = buildList {
                            for (i in 0 until providersArr.length()) {
                                val item = providersArr.optString(i).trim()
                                if (item.isNotEmpty()) add(item)
                            }
                        }
                        val liveProbes = parseLiveProbesJson(json?.optJSONArray("live_probe"))
                        if (!resp.isSuccessful) {
                            val errObj = json?.optJSONObject("error")
                            val failedStage = errObj?.takeIf { it.has("failed_stage") }?.optInt("failed_stage")
                            val stageName = errObj?.optString("stage_name")?.takeIf { it.isNotBlank() }
                            val errMsg = errObj?.optString("message")?.takeIf { it.isNotBlank() }
                                ?: describeGatewayFailure(resp.code, raw)
                            return@withContext GatewayVerificationResult(
                                ok = false,
                                verified = false,
                                stagesPassed = ((failedStage ?: 1) - 1).coerceAtLeast(0),
                                stages = stagesList,
                                authMode = currentCred.authMode,
                                activeProviders = providersList,
                                activeProviderCount = providersList.size,
                                configuredProviders = configuredMap,
                                workersAiBound = workersAiBound,
                                liveProbeResults = liveProbes,
                                failedStage = failedStage,
                                stageName = stageName,
                                message = errMsg,
                                httpCode = resp.code,
                                latencyMs = latency
                            ).also { publishVerificationState(it) }
                        }

                        val verified = json?.optBoolean("verified", false) ?: false
                        val stagesPassed = json?.optInt("stages_passed", 0) ?: 0
                        val echoedNonce = json?.optString("server_nonce_echo")?.takeIf { it.isNotBlank() }
                            ?: resp.header("X-Verify-Nonce-Echo")?.takeIf { it.isNotBlank() }
                        val authMode = json?.optString("auth_mode")?.takeIf { it.isNotBlank() } ?: currentCred.authMode
                        val uid = json?.optString("uid")?.takeIf { it.isNotBlank() }
                        val uidHash = json?.optString("uid_hash")?.takeIf { it.isNotBlank() }
                        val serverTs = json?.optString("server_timestamp_utc")?.takeIf { it.isNotBlank() }
                        val unlimited = json?.optBoolean("unlimited_free_access", false) ?: false
                        val count = json?.optInt("active_provider_count", providersList.size) ?: providersList.size

                        val nonceValid = echoedNonce != null && echoedNonce == sentNonce
                        val liveProbeOk = !liveProbe || liveProbes.any { it.ok }
                        val passedAll = verified && stagesPassed >= 5 && nonceValid && liveProbeOk

                        val msg = when {
                            !nonceValid -> "Anti-fake check failed: server_nonce_echo missing or mismatched."
                            !verified || stagesPassed < 5 -> "Gateway verification incomplete ($stagesPassed/5 stages)."
                            !liveProbeOk -> "Stage 4 canary failed: 0/${liveProbes.size} live upstream providers responded OK."
                            liveProbe && liveProbes.isNotEmpty() -> {
                                val liveOk = liveProbes.count { it.ok }
                                "Verified 5/5 • $liveOk/${liveProbes.size} live providers OK • Unlimited Free Access"
                            }
                            else -> "Verified 5/5 • Full-Power Cloud Models Active • Unlimited Free Access"
                        }

                        return@withContext GatewayVerificationResult(
                            ok = passedAll,
                            verified = passedAll,
                            stagesPassed = when {
                                !nonceValid -> 0
                                !liveProbeOk -> minOf(stagesPassed, 3)
                                else -> stagesPassed
                            },
                            stages = stagesList,
                            authMode = authMode,
                            uid = uid,
                            uidHash = uidHash,
                            serverNonceEcho = echoedNonce,
                            serverTimestampUtc = serverTs,
                            unlimitedFreeAccess = unlimited,
                            activeProviders = providersList,
                            activeProviderCount = count,
                            configuredProviders = configuredMap,
                            workersAiBound = workersAiBound,
                            liveProbeResults = liveProbes,
                            brandName = json?.optString("brand_name")?.takeIf { it.isNotBlank() }
                                ?: ServerBranding.SERVER_BRAND_NAME,
                            serverVersion = json?.optString("version")?.takeIf { it.isNotBlank() }
                                ?: ServerBranding.SERVER_VERSION,
                            failedStage = when {
                                !nonceValid -> 1
                                !liveProbeOk -> 4
                                !passedAll -> (stagesPassed + 1).coerceIn(1, 5)
                                else -> null
                            },
                            stageName = when {
                                !nonceValid -> "NONCE_ECHO_MISMATCH"
                                !liveProbeOk -> "LIVE_UPSTREAM_CANARY_PROBE"
                                else -> null
                            },
                            message = msg,
                            httpCode = resp.code,
                            latencyMs = latency
                        ).also { publishVerificationState(it) }
                    }
                }
            } catch (err: Exception) {
                if (err is kotlinx.coroutines.CancellationException) throw err
                return@withContext GatewayVerificationResult(
                    ok = false,
                    message = err.localizedMessage ?: "Network error verifying Smart Gateway.",
                    latencyMs = System.currentTimeMillis() - start
                ).also { publishVerificationState(it) }
            }
            @Suppress("UNREACHABLE_CODE")
            GatewayVerificationResult(ok = false, message = "Verification aborted.")
                .also { publishVerificationState(it) }
        } finally {
            _isVerifyingFlow.value = false
            if (_activationStatusFlow.value.kind == GatewayActivationStatusKind.CHECKING) {
                refreshActivationStatusSnapshot()
            }
        }
    }

    fun publishVerificationTimeout(
        message: String = "Smart Gateway verification timed out after 40s. Tap Re-verify Now."
    ): GatewayVerificationResult {
        _isVerifyingFlow.value = false
        return GatewayVerificationResult(
            ok = false,
            message = message
        ).also { publishVerificationState(it) }
    }

    suspend fun fetchRemoteGatewayModels(): Result<List<ModelRegistry.RemoteGatewayModel>> =
        withContext(Dispatchers.IO) {
            val base = normalizedBaseUrl()
            val initialCred = resolveCredential(forceRefresh = false)
            if (!AppPreferences.isValidGatewayUrl(base)) {
                return@withContext Result.failure(IllegalArgumentException("Invalid https:// Gateway URL."))
            }
            if (initialCred == null) {
                return@withContext Result.failure(IllegalStateException("Sign in with Google or provide a Gateway Client Token."))
            }
            var currentCred: GatewayAuthCredential = initialCred
            var retried = false
            runCatching {
                while (true) {
                    val request = Request.Builder()
                        .url("$base/v1/models")
                        .get()
                        .applyGatewayHeaders(currentCred.token, accept = "application/json")
                        .build()
                    val result = client.newCall(request).execute().use { resp ->
                        val raw = resp.body?.string().orEmpty()
                        if (resp.code == 401 && !retried && currentCred.authMode == AUTH_MODE_FIREBASE_JWT) {
                            val refreshed = resolveCredential(forceRefresh = true)
                            if (refreshed != null && refreshed.token != currentCred.token) {
                                currentCred = refreshed
                                retried = true
                                return@use null
                            }
                        }
                        if (!resp.isSuccessful) {
                            throw ProviderException(
                                httpCode = resp.code,
                                isAuthFailure = resp.code == 401 || resp.code == 403,
                                isTransient = resp.code >= 500 || resp.code == 429,
                                isGatewayFallbackEligible = isFallbackEligibleStatus(resp.code, raw),
                                message = describeGatewayFailure(resp.code, raw)
                            )
                        }
                        parseRemoteModelsJson(raw)
                    }
                    if (result != null) return@runCatching result
                }
                emptyList()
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
        val initialCred = resolveCredential(forceRefresh = false)
        if (!AppPreferences.isValidGatewayUrl(base) || initialCred == null) {
            close(
                ProviderException(
                    httpCode = null,
                    isAuthFailure = true,
                    isGatewayFallbackEligible = true,
                    message = "Smart Gateway is not configured (valid https:// URL and Google Sign-In or Client Token required)."
                )
            )
            return@callbackFlow
        }
        val guardDecision = FreeTierGuard.validate(
            request.model,
            isProviderConfigured = true,
            allowDirectGeminiFallback = request.model.hostingProvider == HostingProvider.GEMINI_PLATFORM_DIRECT
        )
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
        val okClient = buildStreamingClientFor(request)

        var currentCred: GatewayAuthCredential = initialCred
        var retriedAuth = false
        var activeCall: okhttp3.Call? = null
        try {
            while (true) {
                val httpRequest = Request.Builder()
                    .url("$base/v1/chat/completions")
                    .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .applyGatewayHeaders(currentCred.token, accept = "text/event-stream")
                    .header("Content-Type", "application/json")
                    .build()

                val call = okClient.newCall(httpRequest)
                activeCall = call
                val completed = call.execute().use { resp ->
                    val headers = parseTelemetryHeaders(resp.headers::get, System.currentTimeMillis() - startMs)
                    if (!resp.isSuccessful) {
                        val errBody = resp.body?.string().orEmpty()
                        if (resp.code == 401 && !retriedAuth && currentCred.authMode == AUTH_MODE_FIREBASE_JWT) {
                            val refreshed = resolveCredential(forceRefresh = true)
                            if (refreshed != null && refreshed.token != currentCred.token) {
                                currentCred = refreshed
                                retriedAuth = true
                                return@use false
                            }
                        }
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
                    val thinkSplitter = InlineThinkStreamSplitter()
                    var promptTokens: Int? = null
                    var completionTokens: Int? = null
                    var returnedModel: String? = headers.model
                    var lastFinishReason: String? = null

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
                                        val firstChoice = choices?.optJSONObject(0)
                                        val finishReason = firstChoice?.optString("finish_reason")
                                            ?.takeIf { it.isNotBlank() && it != "null" }
                                        if (finishReason != null) {
                                            lastFinishReason = finishReason
                                        }
                                        val delta = firstChoice?.optJSONObject("delta")
                                        val explicitReasoning = extractReasoningText(delta)
                                        if (explicitReasoning.isNotEmpty()) {
                                            trySend(ProviderStreamEvent.ThinkingDelta(explicitReasoning))
                                        }
                                        val rawContent = delta?.optString("content").orEmpty()
                                        if (rawContent.isNotEmpty()) {
                                            val piece = thinkSplitter.process(rawContent)
                                            if (piece.thinking.isNotEmpty()) {
                                                trySend(ProviderStreamEvent.ThinkingDelta(piece.thinking))
                                            }
                                            if (piece.text.isNotEmpty()) {
                                                fullText.append(piece.text)
                                                trySend(ProviderStreamEvent.TextDelta(piece.text))
                                            }
                                        }
                                    }
                                }
                            }
                            line = reader.readLine()
                        }
                    }

                    val tail = thinkSplitter.flush()
                    if (tail.thinking.isNotEmpty()) {
                        trySend(ProviderStreamEvent.ThinkingDelta(tail.thinking))
                    }
                    if (tail.text.isNotEmpty()) {
                        fullText.append(tail.text)
                        trySend(ProviderStreamEvent.TextDelta(tail.text))
                    }

                    val safetyInspection = com.example.fusion.reliability.ResponseSafetyHandler.inspectOpenAiChoiceFinishReason(
                        lastFinishReason
                    )
                    if (safetyInspection.isBlocked && fullText.isBlank()) {
                        close(
                            ProviderException(
                                httpCode = 200,
                                isTransient = false,
                                isSafetyBlock = true,
                                finishReason = lastFinishReason,
                                isGatewayFallbackEligible = false,
                                message = "Response stopped by upstream content filter (${lastFinishReason ?: "SAFETY"})."
                            )
                        )
                        return@use true
                    }

                    val totalLatency = if (headers.latencyMs > 0L) headers.latencyMs else (System.currentTimeMillis() - startMs)
                    val estPrompt = promptTokens ?: estimateTokens(request.prompt + (request.systemInstruction.orEmpty()))
                    val estCompletion = completionTokens ?: estimateTokens(fullText.toString())
                    val appliedReasoning = headers.reasoningApplied
                        ?: if (request.reasoningEnabled == false) "off" else resolveRequestedEffort(request)
                    _telemetryFlow.value = ProviderTelemetrySnapshot(
                        activeMode = "Gateway",
                        activeProvider = headers.provider ?: "smart-gateway",
                        activeModel = headers.model ?: returnedModel ?: request.model.officialModelId,
                        lastLatencyMs = totalLatency,
                        lastFallbackCount = headers.fallbackCount,
                        lastCacheStatus = headers.cacheStatus,
                        lastPromptTokens = estPrompt,
                        lastCompletionTokens = estCompletion,
                        lastAuthStage = headers.authStage,
                        lastAuthMode = headers.authMode,
                        lastReasoningApplied = appliedReasoning,
                        lastMaxTokens = headers.maxTokens,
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
                                appliedReasoningConfig = appliedReasoning,
                                serverReturnedModelId = headers.model ?: returnedModel,
                                rawServerModelId = returnedModel,
                                finishReason = lastFinishReason,
                                gatewayProvider = headers.provider,
                                gatewayModel = headers.model,
                                gatewayFallbackCount = headers.fallbackCount,
                                gatewayCacheStatus = headers.cacheStatus,
                                viaSmartGateway = true,
                                gatewayAuthStage = headers.authStage,
                                gatewayAuthMode = headers.authMode,
                                gatewayReasoningApplied = headers.reasoningApplied,
                                gatewayMaxTokens = headers.maxTokens
                            )
                        )
                    )
                    close()
                    true
                }
                if (completed) break
            }
        } catch (err: ProviderException) {
            close(err)
        } catch (err: Exception) {
            close(wrapNetworkException(err))
        }

        awaitClose { activeCall?.cancel() }
    }

    override suspend fun generateChat(request: ProviderRequest): ProviderCompletionResult =
        withContext(Dispatchers.IO) {
            val startMs = System.currentTimeMillis()
            val base = normalizedBaseUrl()
            val initialCred = resolveCredential(forceRefresh = false)
            if (!AppPreferences.isValidGatewayUrl(base) || initialCred == null) {
                throw ProviderException(
                    httpCode = null,
                    isAuthFailure = true,
                    isGatewayFallbackEligible = true,
                    message = "Smart Gateway is not configured."
                )
            }
            val guardDecision = FreeTierGuard.validate(
                request.model,
                isProviderConfigured = true,
                allowDirectGeminiFallback = request.model.hostingProvider == HostingProvider.GEMINI_PLATFORM_DIRECT
            )
            if (guardDecision is GuardDecision.Rejected) {
                throw ProviderException(
                    httpCode = 403,
                    isGatewayFallbackEligible = false,
                    message = "Blocked by \$0.00 Free-Tier Guard: ${guardDecision.reason}"
                )
            }

            val payload = buildGatewayPayload(request, stream = false)
            val okClient = buildStreamingClientFor(request)

            var currentCred: GatewayAuthCredential = initialCred
            var retriedAuth = false
            try {
                while (true) {
                    val httpRequest = Request.Builder()
                        .url("$base/v1/chat/completions")
                        .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                        .applyGatewayHeaders(currentCred.token, accept = "application/json")
                        .header("Content-Type", "application/json")
                        .build()

                    val completion = okClient.newCall(httpRequest).execute().use { resp ->
                        val raw = resp.body?.string().orEmpty()
                        val headers = parseTelemetryHeaders(resp.headers::get, System.currentTimeMillis() - startMs)
                        if (!resp.isSuccessful) {
                            if (resp.code == 401 && !retriedAuth && currentCred.authMode == AUTH_MODE_FIREBASE_JWT) {
                                val refreshed = resolveCredential(forceRefresh = true)
                                if (refreshed != null && refreshed.token != currentCred.token) {
                                    currentCred = refreshed
                                    retriedAuth = true
                                    return@use null
                                }
                            }
                            val httpSafetyCheck = com.example.fusion.reliability.ResponseSafetyHandler.inspectHttpError(resp.code, raw)
                            throw ProviderException(
                                httpCode = resp.code,
                                isRateLimit = resp.code == 429,
                                isAuthFailure = resp.code == 401 || resp.code == 403,
                                isTransient = !httpSafetyCheck.isBlocked && (resp.code >= 500 || resp.code == 429),
                                isSafetyBlock = httpSafetyCheck.isBlocked,
                                finishReason = httpSafetyCheck.rawReason,
                                isGatewayFallbackEligible = !httpSafetyCheck.isBlocked && isFallbackEligibleStatus(resp.code, raw),
                                message = describeGatewayFailure(resp.code, raw)
                            )
                        }
                        val json = JSONObject(raw)
                        val choices = json.optJSONArray("choices")
                        val firstChoice = choices?.optJSONObject(0)
                        val finishReason = firstChoice?.optString("finish_reason")
                            ?.takeIf { it.isNotBlank() && it != "null" }
                        val message = firstChoice?.optJSONObject("message")
                        val rawText = message?.optString("content").orEmpty()
                        val splitter = InlineThinkStreamSplitter()
                        val piece = splitter.process(rawText)
                        val tail = splitter.flush()
                        val text = piece.text + tail.text

                        val safetyInspection = com.example.fusion.reliability.ResponseSafetyHandler.inspectOpenAiChoiceFinishReason(
                            finishReason
                        )
                        if (safetyInspection.isBlocked && text.isBlank()) {
                            throw ProviderException(
                                httpCode = 200,
                                isTransient = false,
                                isSafetyBlock = true,
                                finishReason = finishReason,
                                isGatewayFallbackEligible = false,
                                message = "Response stopped by upstream content filter (${finishReason ?: "SAFETY"})."
                            )
                        }

                        val usage = json.optJSONObject("usage")
                        val promptTokens = usage?.takeIf { it.has("prompt_tokens") }?.optInt("prompt_tokens")
                            ?: estimateTokens(request.prompt + (request.systemInstruction.orEmpty()))
                        val completionTokens = usage?.takeIf { it.has("completion_tokens") }?.optInt("completion_tokens")
                            ?: estimateTokens(text)
                        val returnedModel = json.optString("model").takeIf { it.isNotBlank() }
                        val totalLatency = if (headers.latencyMs > 0L) headers.latencyMs else (System.currentTimeMillis() - startMs)
                        val appliedReasoning = headers.reasoningApplied
                            ?: if (request.reasoningEnabled == false) "off" else resolveRequestedEffort(request)

                        _telemetryFlow.value = ProviderTelemetrySnapshot(
                            activeMode = "Gateway",
                            activeProvider = headers.provider ?: "smart-gateway",
                            activeModel = headers.model ?: returnedModel ?: request.model.officialModelId,
                            lastLatencyMs = totalLatency,
                            lastFallbackCount = headers.fallbackCount,
                            lastCacheStatus = headers.cacheStatus,
                            lastPromptTokens = promptTokens,
                            lastCompletionTokens = completionTokens,
                            lastAuthStage = headers.authStage,
                            lastAuthMode = headers.authMode,
                            lastReasoningApplied = appliedReasoning,
                            lastMaxTokens = headers.maxTokens,
                            fallbackBanner = null,
                            updatedAtMs = System.currentTimeMillis()
                        )

                        ProviderCompletionResult(
                            text = text,
                            promptTokens = promptTokens,
                            completionTokens = completionTokens,
                            quotaNote = "Smart Gateway Free Pool (\$0.00)",
                            latencyMs = totalLatency,
                            appliedReasoningConfig = appliedReasoning,
                            serverReturnedModelId = headers.model ?: returnedModel,
                            rawServerModelId = returnedModel,
                            finishReason = finishReason,
                            gatewayProvider = headers.provider,
                            gatewayModel = headers.model,
                            gatewayFallbackCount = headers.fallbackCount,
                            gatewayCacheStatus = headers.cacheStatus,
                            viaSmartGateway = true,
                            gatewayAuthStage = headers.authStage,
                            gatewayAuthMode = headers.authMode,
                            gatewayReasoningApplied = headers.reasoningApplied,
                            gatewayMaxTokens = headers.maxTokens
                        )
                    }
                    if (completion != null) return@withContext completion
                }
                throw ProviderException(httpCode = null, message = "Smart Gateway request exited without response.")
            } catch (err: ProviderException) {
                throw err
            } catch (err: Exception) {
                if (err is kotlinx.coroutines.CancellationException) throw err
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

        val routedModel = resolveGatewayModelSlug(request)
        val requestedEffort = resolveRequestedEffort(request)
        val sanitized = RequestParameterSanitizer.sanitize(
            provider = request.model.hostingProvider,
            officialModelId = request.model.officialModelId,
            requestedEffort = requestedEffort,
            isBuildMode = request.isBuildMode,
            jsonModeOrToolsEnabled = request.jsonOutputMode,
            requestedMaxTokens = request.maxOutputTokens
        )

        val payload = JSONObject()
            .put("model", routedModel)
            .put("messages", messages)
            .put("stream", stream)

        if (request.strictProvider) {
            payload.put("strict_provider", true)
            val prefSlug = when (request.model.hostingProvider) {
                HostingProvider.GROQ -> "groq"
                HostingProvider.FIREBASE_AI_LOGIC,
                HostingProvider.GEMINI_PLATFORM_DIRECT -> "gemini"
                HostingProvider.CEREBRAS -> "cerebras"
                HostingProvider.OPENROUTER_FREE -> "openrouter"
                HostingProvider.MISTRAL_DIRECT -> "mistral"
                HostingProvider.NVIDIA_NIM -> "nvidia_nim"
                else -> null
            }
            if (prefSlug != null) {
                payload.put("preferred_provider", prefSlug)
            }
        }

        val safeTemp = (request.temperature ?: AppPreferences.DEFAULT_TEMPERATURE)
            .coerceIn(AppPreferences.MIN_TEMPERATURE, AppPreferences.MAX_TEMPERATURE)
        payload.put("temperature", safeTemp)

        // Preserve full reasoning/build output budgets up to Worker ceiling (32,768).
        val requestedTokens = request.maxOutputTokens
            ?: if (request.isBuildMode || request.powerStop != PowerStop.DEFAULT) {
                maxOf(sanitized.maxOutputTokens, DEFAULT_REASONING_MAX_TOKENS)
            } else {
                maxOf(sanitized.maxOutputTokens, DEFAULT_GATEWAY_MAX_TOKENS)
            }
        payload.put("max_tokens", requestedTokens.coerceIn(AppPreferences.MIN_OUTPUT_TOKENS, MAX_GATEWAY_OUTPUT_TOKENS))

        if (request.jsonOutputMode && request.model.supportedModalities.contains(ModelModality.JSON_MODE)) {
            payload.put("response_format", JSONObject().put("type", "json_object"))
        }

        // Complete Thinking / Reasoning Pass-Through with strict mutual exclusion:
        // Gemini 3*/4*/helium use `thinking_level` ONLY (strip `thinking_budget`),
        // whereas legacy Gemini 2.5* uses `thinking_budget` ONLY (strip `thinking_level`).
        payload.remove("thinking_level")
        payload.remove("thinking_budget")
        if (request.reasoningEnabled == false) {
            payload.put("reasoning", JSONObject().put("exclude", true))
            payload.put("reasoning_effort", "none")
        } else {
            val effectiveEffort = sanitized.reasoningEffort
                ?: sanitized.thinkingLevel
                ?: requestedEffort
            payload.put("reasoning_effort", effectiveEffort)
            payload.put(
                "reasoning",
                JSONObject()
                    .put("enabled", true)
                    .put("effort", effectiveEffort)
            )
            if (sanitized.spec.usesLegacyThinkingBudget && sanitized.thinkingBudget != null) {
                payload.put("thinking_budget", sanitized.thinkingBudget)
            } else if (sanitized.thinkingLevel != null ||
                sanitized.spec.paramStyle == ReasoningParamStyle.GEMINI_THINKING_LEVEL ||
                sanitized.spec.paramStyle == ReasoningParamStyle.GEMMA4_THINKING_LEVEL
            ) {
                payload.put("thinking_level", sanitized.thinkingLevel ?: effectiveEffort)
            }
            if (!sanitized.groqReasoningFormat.isNullOrBlank()) {
                payload.put("reasoning_format", sanitized.groqReasoningFormat)
            } else if (request.model.hostingProvider == HostingProvider.GROQ) {
                payload.put("reasoning_format", "parsed")
            }
        }
        return payload
    }

    /**
     * Calls `POST /v1/chat/super-mixed` on the Smart Gateway to execute ALL configured
     * free providers concurrently via `Promise.allSettled` and return structured per-provider
     * results & telemetry.
     */
    suspend fun callSuperMixedParallel(
        prompt: String,
        systemInstruction: String? = null,
        thinkingMode: ThinkingMode = ThinkingMode.HIGH,
        powerStop: PowerStop = PowerStop.DEFAULT,
        providers: List<String>? = null
    ): Result<List<SuperMixedGatewayResult>> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizedBaseUrl()
            require(AppPreferences.isValidGatewayUrl(base)) { "Invalid https:// Gateway URL." }
            val cred = resolveCredential(forceRefresh = false)
                ?: error("Smart Gateway credential unavailable.")
            val messages = JSONArray().apply {
                if (!systemInstruction.isNullOrBlank()) {
                    put(JSONObject().put("role", "system").put("content", systemInstruction))
                }
                put(JSONObject().put("role", "user").put("content", prompt))
            }
            val payload = JSONObject()
                .put("model", "super-mixed")
                .put("parallel", true)
                .put("stream", false)
                .put("messages", messages)
                .put(
                    "reasoning_effort",
                    when (thinkingMode) {
                        ThinkingMode.SUPER_EXTREME -> "xhigh"
                        ThinkingMode.CRITICAL, ThinkingMode.HIGH -> "high"
                        ThinkingMode.NORMAL -> if (powerStop != PowerStop.DEFAULT) "medium" else "low"
                    }
                )
            if (!providers.isNullOrEmpty()) {
                payload.put("providers", JSONArray(providers))
            }

            fun sendReq(token: String): Pair<Int, String> {
                val req = Request.Builder()
                    .url("$base/v1/chat/super-mixed")
                    .applyGatewayHeaders(token, accept = "application/json")
                    .header("Content-Type", "application/json")
                    .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                return client.newCall(req).execute().use { resp ->
                    resp.code to resp.body?.string().orEmpty()
                }
            }

            var (code, raw) = sendReq(cred.token)
            if (code == 401 && cred.authMode == AUTH_MODE_FIREBASE_JWT) {
                val refreshed = resolveCredential(forceRefresh = true)
                if (refreshed != null && refreshed.token != cred.token) {
                    val retry = sendReq(refreshed.token)
                    code = retry.first
                    raw = retry.second
                }
            }
            if (code !in 200..299) {
                error(describeGatewayFailure(code, raw))
            }
            val json = JSONObject(raw)
            val arr = json.optJSONArray("results") ?: JSONArray()
            buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    add(
                        SuperMixedGatewayResult(
                            provider = item.optString("provider"),
                            model = item.optString("model"),
                            ok = item.optBoolean("ok", false),
                            httpStatus = item.optInt("http_status", 0),
                            latencyMs = item.optLong("latency_ms", 0L),
                            reasoningApplied = item.optString("reasoning_applied", "none"),
                            content = item.optString("content").takeIf { it.isNotBlank() && it != "null" },
                            error = item.optString("error").takeIf { it.isNotBlank() && it != "null" }
                        )
                    )
                }
            }
        }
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
        private val secureRandom = SecureRandom()
        const val DEFAULT_APP_PACKAGE = "com.sandyos.supermixed.app"
        const val AUTH_MODE_MASTER_TOKEN = "master_token"
        const val AUTH_MODE_FIREBASE_JWT = "firebase_jwt"
        const val GATEWAY_BUSY_FALLBACK_NOTICE = "Gateway busy — switched to Direct Mode"
        const val STREAM_CONNECT_TIMEOUT_SECONDS = 15L
        const val STREAM_READ_TIMEOUT_SECONDS = 120L
        const val STREAM_WRITE_TIMEOUT_SECONDS = 30L
        const val STREAM_CALL_TIMEOUT_SECONDS = 300L
        const val DEFAULT_GATEWAY_MAX_TOKENS = 8_192
        const val DEFAULT_REASONING_MAX_TOKENS = 16_384
        const val MAX_GATEWAY_OUTPUT_TOKENS = 32_768
        private val VIRTUAL_ROUTING_SLUGS = setOf("auto", "coding", "fast", "vision", "super-mixed")

        fun generateVerifyNonce(): String {
            val bytes = ByteArray(16)
            secureRandom.nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        fun resolveRequestedEffort(request: ProviderRequest): String {
            if (request.reasoningEnabled == false) return "none"
            return when (request.thinkingMode) {
                ThinkingMode.SUPER_EXTREME -> "xhigh"
                ThinkingMode.CRITICAL -> "high"
                ThinkingMode.HIGH -> if (request.powerStop == PowerStop.ULTIMATE_MAX_POWER) "xhigh" else "high"
                ThinkingMode.NORMAL -> when (request.powerStop) {
                    PowerStop.ULTIMATE_MAX_POWER -> "high"
                    PowerStop.MAXIMUM_POWER -> "medium"
                    PowerStop.DEFAULT -> if (request.isBuildMode) "high" else "low"
                }
            }
        }

        /**
         * Extracts upstream reasoning text across all standard formats:
         * `reasoning_content`, `reasoning`, and `reasoning_details` (`summary` / `text`).
         */
        fun extractReasoningText(obj: JSONObject?): String {
            if (obj == null) return ""
            val direct = obj.optString("reasoning_content").takeIf { it.isNotEmpty() && it != "null" }
                ?: obj.optString("reasoning").takeIf { it.isNotEmpty() && it != "null" }
            if (direct != null) return direct

            val details = obj.optJSONArray("reasoning_details") ?: return ""
            val sb = StringBuilder()
            for (i in 0 until details.length()) {
                val item = details.optJSONObject(i) ?: continue
                val text = item.optString("text").takeIf { it.isNotEmpty() && it != "null" }
                    ?: item.optString("summary").takeIf { it.isNotEmpty() && it != "null" }
                if (text != null) {
                    if (sb.isNotEmpty()) sb.append("\n")
                    sb.append(text)
                }
            }
            return sb.toString()
        }

        private fun parseStagesJson(arr: JSONArray?): List<GatewayStageResult> {
            if (arr == null) return emptyList()
            val list = mutableListOf<GatewayStageResult>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list.add(
                    GatewayStageResult(
                        stage = obj.optInt("stage", i + 1),
                        name = obj.optString("name", "STAGE_${i + 1}"),
                        passed = obj.optBoolean("passed", false),
                        latencyMs = obj.optLong("latency_ms", 0L),
                        detail = obj.optString("detail", "")
                    )
                )
            }
            return list
        }

        private fun parseLiveProbesJson(arr: JSONArray?): List<GatewayLiveProbeResult> {
            if (arr == null) return emptyList()
            val list = mutableListOf<GatewayLiveProbeResult>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val provider = obj.optString("provider").trim()
                if (provider.isEmpty()) continue
                list.add(
                    GatewayLiveProbeResult(
                        provider = provider,
                        ok = obj.optBoolean("ok", false),
                        httpStatus = obj.optInt("http_status", 0),
                        latencyMs = obj.optLong("latency_ms", 0L),
                        workingKeys = obj.optInt("working_keys", 0),
                        totalKeys = obj.optInt("total_keys", 0)
                    )
                )
            }
            return list
        }

        fun resolveGatewayModelSlug(request: ProviderRequest): String {
            if (request.imageBitmap != null) return "vision"
            val official = request.model.officialModelId.trim()
            if (official.isNotEmpty() && official.lowercase() !in VIRTUAL_ROUTING_SLUGS) {
                val providerSlug = when (request.model.hostingProvider) {
                    HostingProvider.GROQ -> "groq"
                    HostingProvider.FIREBASE_AI_LOGIC,
                    HostingProvider.GEMINI_PLATFORM_DIRECT -> "gemini"
                    HostingProvider.CEREBRAS -> "cerebras"
                    HostingProvider.OPENROUTER_FREE -> "openrouter"
                    HostingProvider.MISTRAL_DIRECT -> "mistral"
                    HostingProvider.NVIDIA_NIM -> "nvidia_nim"
                    else -> null
                }
                if (providerSlug != null) {
                    if (providerSlug == "openrouter" && official.equals("openrouter/free", ignoreCase = true)) {
                        return "openrouter/free"
                    }
                    return if (official.startsWith("$providerSlug/", ignoreCase = true)) {
                        official
                    } else {
                        "$providerSlug/$official"
                    }
                }
                return official
            }
            return if (request.isBuildMode) "coding" else "auto"
        }

        fun parseRemoteModelsJson(raw: String): List<ModelRegistry.RemoteGatewayModel> {
            val json = JSONObject(raw)
            val arr = json.optJSONArray("data") ?: JSONArray()
            val parsed = mutableListOf<ModelRegistry.RemoteGatewayModel>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (obj.has("available") && !obj.optBoolean("available", true)) continue
                val id = obj.optString("id").trim()
                if (id.isEmpty()) continue
                val provider = obj.optString("provider").ifBlank {
                    id.substringBefore('/', "")
                }
                val modelId = obj.optString("model_id").ifBlank {
                    if (id.contains('/') && id.substringBefore('/').lowercase() == provider.lowercase()) {
                        id.substringAfter('/')
                    } else {
                        id
                    }
                }
                val isFree = obj.optBoolean("free_tier", true)
                val capsArr = obj.optJSONArray("capabilities")
                val caps = mutableSetOf<String>()
                if (capsArr != null) {
                    for (j in 0 until capsArr.length()) {
                        val c = capsArr.optString(j).trim().lowercase()
                        if (c.isNotEmpty()) caps.add(c)
                    }
                }
                val supportsVision = obj.optBoolean("supports_vision", false) || ("vision" in caps)
                val supportsJson = obj.optBoolean("supports_json", false) ||
                    ("json" in caps) || ("json_mode" in caps)
                val displayName = obj.optString("display_name")
                    .ifBlank { obj.optString("name") }
                    .ifBlank { id }
                parsed.add(
                    ModelRegistry.RemoteGatewayModel(
                        id = id,
                        provider = provider,
                        modelId = modelId,
                        displayName = displayName,
                        isFree = isFree,
                        contextWindow = obj.optInt("context_window", 131_072),
                        supportsVision = supportsVision,
                        supportsJson = supportsJson
                    )
                )
            }
            return parsed
        }

        private val sharedGatewayPool = ConnectionPool(8, 5, TimeUnit.MINUTES)

        private val sharedOkHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectionPool(sharedGatewayPool)
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
                .callTimeout(45, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }

        fun defaultGatewayClient(): OkHttpClient = sharedOkHttpClient

        fun parseTelemetryHeaders(
            headerLookup: (String) -> String?,
            fallbackLatencyMs: Long = 0L
        ): GatewayTelemetryHeaders {
            val provider = headerLookup("X-Actual-Provider")?.trim()?.takeIf { it.isNotEmpty() }
                ?: headerLookup("X-Upstream-Provider")?.trim()?.takeIf { it.isNotEmpty() }
                ?: headerLookup("X-Gateway-Provider")?.trim()?.takeIf { it.isNotEmpty() }
            val model = headerLookup("X-Actual-Model")?.trim()?.takeIf { it.isNotEmpty() }
                ?: headerLookup("X-Upstream-Model")?.trim()?.takeIf { it.isNotEmpty() }
                ?: headerLookup("X-Gateway-Model")?.trim()?.takeIf { it.isNotEmpty() }
            val fallbackCount = headerLookup("X-Gateway-Fallback-Count")?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            val cacheStatus = headerLookup("X-Gateway-Cache-Status")?.trim()?.takeIf { it.isNotEmpty() }
            val latencyMs = headerLookup("X-Gateway-Latency-Ms")?.trim()?.toLongOrNull()?.coerceAtLeast(0L) ?: fallbackLatencyMs
            val authStage = headerLookup("X-Gateway-Auth-Stage")?.trim()?.takeIf { it.isNotEmpty() }
                ?: headerLookup("X-Gateway-Verified")?.trim()?.takeIf { it.isNotEmpty() }
            val authMode = headerLookup("X-Gateway-Auth-Mode")?.trim()?.takeIf { it.isNotEmpty() }
            val reasoningApplied = headerLookup("X-Reasoning-Effort")?.trim()?.takeIf { it.isNotEmpty() }
                ?: headerLookup("X-Gateway-Reasoning-Applied")?.trim()?.takeIf { it.isNotEmpty() }
            val maxTokens = headerLookup("X-Max-Tokens-Applied")?.trim()?.toIntOrNull()?.takeIf { it > 0 }
                ?: headerLookup("X-Gateway-Max-Tokens")?.trim()?.toIntOrNull()?.takeIf { it > 0 }
            return GatewayTelemetryHeaders(
                provider = provider,
                model = model,
                fallbackCount = fallbackCount,
                cacheStatus = cacheStatus,
                latencyMs = latencyMs,
                authStage = authStage,
                authMode = authMode,
                reasoningApplied = reasoningApplied,
                maxTokens = maxTokens
            )
        }

        fun isFallbackEligibleStatus(httpCode: Int, rawBody: String): Boolean {
            if (httpCode >= 500 || httpCode == 404 || httpCode == 408 || httpCode == 410 || httpCode == 424 || httpCode == 429 || httpCode == 401 || httpCode == 403) return true
            return rawBody.contains("1027") || rawBody.contains("exceeded", ignoreCase = true)
        }

        fun extractGatewayErrorMessage(rawBody: String): String? {
            val trimmed = rawBody.trim()
            if (trimmed.isEmpty()) return null
            val extracted = if (trimmed.startsWith("{")) {
                runCatching {
                    val root = JSONObject(trimmed)
                    val err = root.opt("error")
                    when (err) {
                        is JSONObject -> err.optString("message").trim().takeIf { it.isNotEmpty() }
                        is String -> err.trim().takeIf { it.isNotEmpty() }
                        else -> root.optString("message").trim().takeIf { it.isNotEmpty() }
                    }
                }.getOrNull()
            } else {
                null
            }
            val rawCandidate = (extracted ?: trimmed)
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(220)
            if (rawCandidate.isEmpty()) return null
            return com.example.diagnostics.ForensicErrorStore.redactSecrets(rawCandidate)
        }

        fun describeGatewayFailure(httpCode: Int, rawBody: String): String {
            if (rawBody.contains("1027")) {
                return "Cloudflare Worker free request limit reached (Error 1027)."
            }
            val parsedReason = extractGatewayErrorMessage(rawBody)
            return when (httpCode) {
                401 -> parsedReason?.let { "Gateway rejected credentials (HTTP 401): $it" }
                    ?: "Gateway rejected credentials (HTTP 401)."
                403 -> parsedReason?.let { "Gateway blocked request (HTTP 403): $it" }
                    ?: "Gateway blocked request (HTTP 403 — check \$0.00 free-tier policy or auth)."
                404 -> parsedReason?.let { "Model or endpoint not found (HTTP 404): $it" }
                    ?: "Model or endpoint not found on Smart Gateway (HTTP 404)."
                410 -> parsedReason?.let { "Model retired upstream (HTTP 410): $it" }
                    ?: "Model retired upstream on Smart Gateway (HTTP 410)."
                424 -> parsedReason?.let { "Requested provider unavailable on Smart Gateway (HTTP 424): $it" }
                    ?: "Requested provider is unavailable on Smart Gateway (HTTP 424)."
                429 -> parsedReason?.let { "Smart Gateway rate limited (HTTP 429): $it" }
                    ?: "Smart Gateway rate limited (HTTP 429)."
                in 500..599 -> parsedReason?.let { "Smart Gateway error (HTTP $httpCode): $it" }
                    ?: "Smart Gateway error (HTTP $httpCode)."
                else -> parsedReason?.let { "Smart Gateway returned HTTP $httpCode: $it" }
                    ?: "Smart Gateway returned HTTP $httpCode."
            }
        }

        fun parseConfiguredProvidersJson(obj: JSONObject?): Map<String, Boolean> {
            if (obj == null) return emptyMap()
            val out = linkedMapOf<String, Boolean>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                out[k] = obj.optBoolean(k, false)
            }
            return out
        }

        private val EXPECTED_CORE_POOL_KEYS = listOf("gemini", "nvidia_nim", "groq", "openrouter")

        fun friendlyGatewayProviderName(rawProvider: String): String =
            when (rawProvider.trim().lowercase()) {
                "gemini", "google", "google_ai_studio" -> "Gemini"
                "nvidia_nim", "nvidia" -> "NVIDIA"
                "groq" -> "Groq"
                "openrouter" -> "OpenRouter"
                "cerebras" -> "Cerebras"
                "mistral" -> "Mistral"
                "workers_ai", "ai" -> "Workers AI"
                else -> rawProvider.trim().replaceFirstChar { it.uppercase() }
            }

        fun evaluateActivationStatus(
            verification: GatewayVerificationResult?,
            isVerifying: Boolean,
            hasGatewayCredential: Boolean,
            gatewayBaseUrl: String,
            nowMs: Long = System.currentTimeMillis()
        ): GatewayActivationStatus {
            if (isVerifying) {
                return GatewayActivationStatus(
                    kind = GatewayActivationStatusKind.CHECKING,
                    headline = "Verifying Smart Gateway & API keys...",
                    detailLine = "Testing live provider pools & Workers AI...",
                    checkedAtMs = nowMs
                )
            }
            if (!AppPreferences.isValidGatewayUrl(gatewayBaseUrl)) {
                return GatewayActivationStatus(
                    kind = GatewayActivationStatusKind.DISCONNECTED,
                    headline = "Smart Gateway not connected",
                    detailLine = "Gateway URL must use https:// before verifying.",
                    checkedAtMs = nowMs
                )
            }
            if (!hasGatewayCredential && verification == null) {
                return GatewayActivationStatus(
                    kind = GatewayActivationStatusKind.DISCONNECTED,
                    headline = "Sign in required",
                    detailLine = "Sign in with Google or configure a Gateway Client Token to activate Smart Gateway API keys.",
                    checkedAtMs = nowMs
                )
            }
            if (verification == null) {
                return GatewayActivationStatus(
                    kind = GatewayActivationStatusKind.DISCONNECTED,
                    headline = "Smart Gateway not connected",
                    detailLine = "Live verification has not completed yet. Tap Re-verify Now.",
                    checkedAtMs = nowMs
                )
            }
            if (!verification.ok || !verification.verified || verification.stagesPassed < 5) {
                val baseMsg = verification.message.ifBlank { "Smart Gateway verification failed." }
                val withHttp = if (verification.httpCode != null && !baseMsg.contains("HTTP ${verification.httpCode}")) {
                    "$baseMsg (HTTP ${verification.httpCode})"
                } else {
                    baseMsg
                }
                return GatewayActivationStatus(
                    kind = GatewayActivationStatusKind.DISCONNECTED,
                    headline = "Smart Gateway not connected",
                    detailLine = withHttp,
                    workersAiBound = verification.workersAiBound == true,
                    httpCode = verification.httpCode,
                    latencyMs = verification.latencyMs,
                    checkedAtMs = nowMs
                )
            }

            val healthyKeys = if (verification.liveProbeResults.isNotEmpty()) {
                verification.liveProbeResults.filter { it.ok }.map { it.provider }
            } else {
                verification.activeProviders
            }
            val failedKeys = if (verification.liveProbeResults.isNotEmpty()) {
                verification.liveProbeResults.filter { !it.ok }.map { it.provider }
            } else {
                emptyList()
            }
            val missingCoreKeys = EXPECTED_CORE_POOL_KEYS.filter { core ->
                core !in healthyKeys && core !in failedKeys
            }
            val workersAiReady = verification.workersAiBound == true

            val activeLabels = (healthyKeys.map(::friendlyGatewayProviderName) +
                if (workersAiReady) listOf("Workers AI") else emptyList()).distinct()
            val unavailableLabels = ((failedKeys + missingCoreKeys).map(::friendlyGatewayProviderName) +
                if (!workersAiReady) listOf("Workers AI") else emptyList()).distinct()

            if (activeLabels.isEmpty()) {
                return GatewayActivationStatus(
                    kind = GatewayActivationStatusKind.DISCONNECTED,
                    headline = "Smart Gateway not connected",
                    detailLine = "0 active API keys or Workers AI bindings detected on Smart Gateway.",
                    workersAiBound = false,
                    httpCode = verification.httpCode,
                    latencyMs = verification.latencyMs,
                    checkedAtMs = nowMs
                )
            }

            return if (unavailableLabels.isEmpty()) {
                GatewayActivationStatus(
                    kind = GatewayActivationStatusKind.ALL_ACTIVATED,
                    headline = "Your all API key was activated",
                    detailLine = "Smart Gateway CONNECTED • Active (${activeLabels.size}): ${activeLabels.joinToString(", ")}",
                    activeProviderLabels = activeLabels,
                    unavailableProviderLabels = emptyList(),
                    workersAiBound = true,
                    httpCode = verification.httpCode,
                    latencyMs = verification.latencyMs,
                    checkedAtMs = nowMs
                )
            } else {
                GatewayActivationStatus(
                    kind = GatewayActivationStatusKind.PARTIAL_ACTIVATED,
                    headline = "Your API key was activated",
                    detailLine = "Active: ${activeLabels.joinToString(", ")} • Unavailable: ${unavailableLabels.joinToString(", ")}",
                    activeProviderLabels = activeLabels,
                    unavailableProviderLabels = unavailableLabels,
                    workersAiBound = workersAiReady,
                    httpCode = verification.httpCode,
                    latencyMs = verification.latencyMs,
                    checkedAtMs = nowMs
                )
            }
        }

        fun estimateTokens(text: String): Int =
            if (text.isBlank()) 0 else ((text.length + 3) / 4).coerceAtLeast(1)
    }
}
