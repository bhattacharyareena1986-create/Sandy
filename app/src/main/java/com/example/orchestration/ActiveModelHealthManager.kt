package com.example.orchestration

import com.example.models.FreeTierEligibility
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.models.ModelCapabilityProfile
import com.example.models.ModelMetadata
import com.example.models.ModelModality
import com.example.models.OriginCompany
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

enum class ModelHealthState {
    ACTIVE_VERIFIED,
    PENDING_PROBE,
    DEGRADED_COOLDOWN,
    DEAD_DISABLED
}

data class ActiveModelProbeStatus(
    val internalId: String,
    val provider: HostingProvider,
    val state: ModelHealthState,
    val lastLatencyMs: Long = 0L,
    val lastCheckedEpochMs: Long = 0L,
    val lastError: String? = null
)

/**
 * Tracks live ACTIVE_VERIFIED health across the configured $0.00 model pool,
 * performs 12-hour dynamic OpenRouter `:free` discovery (strictly $0 prompt & completion,
 * excluding embedding/rerank/broken `-1` variants), and provides in-flight hot-swap
 * candidate selection when a parallel slot returns 429/503/404.
 */
class ActiveModelHealthManager(
    private val modelRegistry: ModelRegistry,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()
) {
    private val statusMap = ConcurrentHashMap<String, ActiveModelProbeStatus>()
    private val _statuses = MutableStateFlow<Map<String, ActiveModelProbeStatus>>(emptyMap())
    val statuses: StateFlow<Map<String, ActiveModelProbeStatus>> = _statuses.asStateFlow()

    @Volatile
    private var lastOpenRouterDiscoveryEpochMs: Long = 0L

    fun markVerified(model: ModelMetadata, latencyMs: Long, nowMs: Long = System.currentTimeMillis()) {
        statusMap[model.internalId] = ActiveModelProbeStatus(
            internalId = model.internalId,
            provider = model.hostingProvider,
            state = ModelHealthState.ACTIVE_VERIFIED,
            lastLatencyMs = latencyMs.coerceAtLeast(1L),
            lastCheckedEpochMs = nowMs,
            lastError = null
        )
        _statuses.value = statusMap.toMap()
    }

    fun markDegraded(model: ModelMetadata, error: String, httpCode: Int? = null, nowMs: Long = System.currentTimeMillis()) {
        val state = if (httpCode == 402 || httpCode == 404 || httpCode == 410) {
            ModelHealthState.DEAD_DISABLED
        } else {
            ModelHealthState.DEGRADED_COOLDOWN
        }
        statusMap[model.internalId] = ActiveModelProbeStatus(
            internalId = model.internalId,
            provider = model.hostingProvider,
            state = state,
            lastCheckedEpochMs = nowMs,
            lastError = error.take(140)
        )
        _statuses.value = statusMap.toMap()
    }

    fun getStatus(internalId: String, nowMs: Long = System.currentTimeMillis()): ActiveModelProbeStatus? {
        val probe = statusMap[internalId] ?: return null
        if (probe.state == ModelHealthState.DEAD_DISABLED && (nowMs - probe.lastCheckedEpochMs) >= DEAD_MODEL_TTL_MS) {
            statusMap.remove(internalId, probe)
            _statuses.value = statusMap.toMap()
            return null
        }
        return probe
    }

    fun resetProviderHealth(provider: HostingProvider) {
        val removed = statusMap.entries.removeIf { (_, probe) -> probe.provider == provider }
        if (removed) {
            _statuses.value = statusMap.toMap()
        }
    }

    fun resetAllHealth() {
        if (statusMap.isNotEmpty()) {
            statusMap.clear()
            _statuses.value = emptyMap()
        }
    }

    fun clearModelHealth(internalId: String) {
        val removed = statusMap.remove(internalId)
        if (removed != null) {
            _statuses.value = statusMap.toMap()
        }
    }

    fun clearDegradedAndDead() {
        val removed = statusMap.entries.removeIf { (_, probe) ->
            probe.state == ModelHealthState.DEGRADED_COOLDOWN ||
                probe.state == ModelHealthState.DEAD_DISABLED
        }
        if (removed) {
            _statuses.value = statusMap.toMap()
        }
    }

    fun isHealthyForParallel(
        model: ModelMetadata,
        configuredProviders: Set<HostingProvider>,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (model.isRetired || !model.isStrictlyZeroCost) return false
        if (model.hostingProvider !in configuredProviders) return false
        if (model.availabilityStatus != ModelAvailabilityStatus.FREE_API_AVAILABLE) return false
        val probe = getStatus(model.internalId, nowMs)
        return probe?.state != ModelHealthState.DEAD_DISABLED
    }

    /**
     * Picks an unattempted healthy backup model (preferring a different provider first)
     * so a 429/503/404 slot can be hot-swapped in-flight without shrinking quorum.
     */
    fun pickHotSwapReplacement(
        failedModel: ModelMetadata,
        alreadyAttemptedIds: Set<String>,
        configuredProviders: Set<HostingProvider>
    ): ModelMetadata? {
        val pool = modelRegistry.getAllModels().filter { candidate ->
            candidate.internalId !in alreadyAttemptedIds &&
                candidate.internalId != failedModel.internalId &&
                isHealthyForParallel(candidate, configuredProviders) &&
                statusMap[candidate.internalId]?.state != ModelHealthState.DEGRADED_COOLDOWN
        }
        return pool.sortedWith(
            compareByDescending<ModelMetadata> { it.hostingProvider != failedModel.hostingProvider }
                .thenByDescending { statusMap[it.internalId]?.state == ModelHealthState.ACTIVE_VERIFIED }
                .thenByDescending { it.capabilityProfile.weightedRankingScore }
        ).firstOrNull()
    }

    fun shouldRefreshOpenRouterDiscovery(nowMs: Long = System.currentTimeMillis()): Boolean =
        lastOpenRouterDiscoveryEpochMs == 0L || (nowMs - lastOpenRouterDiscoveryEpochMs) >= OPENROUTER_DISCOVERY_TTL_MS

    /**
     * Fetches the live OpenRouter model catalog and registers only strictly free (`0`/`0`),
     * `:free`-suffixed text/chat models while excluding `-1`, embedding, and rerank endpoints.
     */
    suspend fun discoverOpenRouterFreeModels(
        endpointUrl: String = "https://openrouter.ai/api/v1/models",
        force: Boolean = false
    ): List<ModelMetadata> = withContext(Dispatchers.IO) {
        val nowMs = System.currentTimeMillis()
        if (!force && !shouldRefreshOpenRouterDiscovery(nowMs)) {
            return@withContext emptyList()
        }
        val req = Request.Builder()
            .url(endpointUrl)
            .header("Accept", "application/json")
            .header("HTTP-Referer", "https://super-mixed-multi-model.app")
            .header("X-Title", "SUPER MIXED MULTI MODEL")
            .get()
            .build()
        val body = runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                resp.body?.string().orEmpty()
            }
        }.getOrElse { return@withContext emptyList() }

        val discovered = parseStrictFreeOpenRouterModels(body)
        discovered.forEach { model ->
            if (modelRegistry.getModelById(model.internalId) == null) {
                modelRegistry.upsertValidatedFreeModel(model)
            }
        }
        lastOpenRouterDiscoveryEpochMs = nowMs
        discovered
    }

    /**
     * Discovers live chat/reasoning models directly from configured local BYOK providers
     * (Groq, NVIDIA NIM, Gemini, Mistral, Cerebras) so retired 404 models are demoted automatically.
     */
    suspend fun discoverByokProviderModels(
        providerKeys: Map<HostingProvider, String>
    ): Int = withContext(Dispatchers.IO) {
        var discoveredTotal = 0
        for ((provider, rawKey) in providerKeys) {
            val apiKey = rawKey.trim()
            if (apiKey.isEmpty()) continue
            val (url, useGoogleHeader) = when (provider) {
                HostingProvider.GROQ -> "https://api.groq.com/openai/v1/models" to false
                HostingProvider.NVIDIA_NIM -> "https://integrate.api.nvidia.com/v1/models" to false
                HostingProvider.MISTRAL_DIRECT -> "https://api.mistral.ai/v1/models" to false
                HostingProvider.CEREBRAS -> "https://api.cerebras.ai/v1/models" to false
                HostingProvider.GEMINI_PLATFORM_DIRECT,
                HostingProvider.FIREBASE_AI_LOGIC -> "https://generativelanguage.googleapis.com/v1beta/models" to true
                else -> continue
            }
            val reqBuilder = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .get()
            if (useGoogleHeader) {
                reqBuilder.header("x-goog-api-key", apiKey)
            } else {
                reqBuilder.header("Authorization", "Bearer $apiKey")
            }
            val body = runCatching {
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use ""
                    resp.body?.string().orEmpty()
                }
            }.getOrDefault("")
            if (body.isBlank()) continue
            val parsedIds = parseProviderLiveModelIds(provider, body)
            if (parsedIds.isEmpty()) continue
            discoveredTotal += parsedIds.size
            // Demote retired hardcoded models for this provider if no longer listed live.
            modelRegistry.getModelsByProvider(provider).forEach { existing ->
                if (!existing.isRetired && existing.officialModelId !in parsedIds) {
                    markDegraded(
                        model = existing,
                        error = "No longer present in live ${provider.displayName} /models catalog",
                        httpCode = 404
                    )
                }
            }
        }
        discoveredTotal
    }

    internal fun parseProviderLiveModelIds(provider: HostingProvider, jsonBody: String): Set<String> {
        val root = runCatching { JSONObject(jsonBody) }.getOrNull() ?: return emptySet()
        val ids = linkedSetOf<String>()
        if (provider == HostingProvider.GEMINI_PLATFORM_DIRECT || provider == HostingProvider.FIREBASE_AI_LOGIC) {
            val arr = root.optJSONArray("models") ?: return emptySet()
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i) ?: continue
                val methods = m.optJSONArray("supportedGenerationMethods")
                val supportsGen = (0 until (methods?.length() ?: 0)).any {
                    methods?.optString(it) == "generateContent"
                }
                if (!supportsGen) continue
                val rawName = m.optString("name").trim()
                val id = rawName.removePrefix("models/")
                if (id.isNotBlank() && isChatLikeModelId(id)) {
                    ids.add(id)
                }
            }
            return ids
        }
        val data = root.optJSONArray("data") ?: return emptySet()
        for (i in 0 until data.length()) {
            val m = data.optJSONObject(i) ?: continue
            if (provider == HostingProvider.GROQ && m.has("active") && !m.optBoolean("active", true)) continue
            val id = m.optString("id").trim()
            if (id.isNotBlank() && isChatLikeModelId(id)) {
                ids.add(id)
            }
        }
        return ids
    }

    private fun isChatLikeModelId(id: String): Boolean {
        val lower = id.lowercase()
        val excluded = listOf(
            "embed", "rerank", "whisper", "tts", "asr", "transcri", "voxtral",
            "playai", "orpheus", "guard", "moderation", "ocr", "clip", "imagen",
            "veo", "aqa", "diffusion", "flux", "sdxl", "reward", "audio", "speech"
        )
        return excluded.none { lower.contains(it) }
    }

    /**
     * Pure JSON parser exposed for deterministic unit testing.
     */
    fun parseStrictFreeOpenRouterModels(
        jsonBody: String,
        timestampIso: String = "2026-12-21T00:00:00Z"
    ): List<ModelMetadata> {
        val root = runCatching { JSONObject(jsonBody) }.getOrNull() ?: return emptyList()
        val data = root.optJSONArray("data") ?: return emptyList()
        val out = mutableListOf<ModelMetadata>()
        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: continue
            val id = item.optString("id").trim()
            if (id.isEmpty()) continue
            val isAutoFree = id == "openrouter/free"
            if (!isAutoFree && !id.endsWith(":free", ignoreCase = true)) continue
            val idLower = id.lowercase()
            if (idLower == "openrouter/auto" ||
                idLower.contains("embed") || idLower.contains("rerank") || idLower.contains("moderation") ||
                idLower.contains("whisper") || idLower.contains("tts") ||
                idLower.endsWith("-1") || idLower.contains("-1:")
            ) {
                continue
            }
            val pricing = item.optJSONObject("pricing")
            val promptPrice = pricing?.optString("prompt")?.trim()?.toDoubleOrNull() ?: -1.0
            val completionPrice = pricing?.optString("completion")?.trim()?.toDoubleOrNull() ?: -1.0
            if (promptPrice != 0.0 || completionPrice != 0.0) continue

            val contextLen = item.optInt("context_length", 32_768).coerceAtLeast(4_096)
            val displayName = item.optString("name").trim().ifBlank { id }
            val internalId = "openrouter_dyn_" + idLower.replace(Regex("[^a-z0-9]+"), "_").trim('_')
            out.add(
                ModelMetadata(
                    internalId = internalId,
                    modelName = displayName,
                    originCompany = resolveOriginCompany(idLower),
                    hostingProvider = HostingProvider.OPENROUTER_FREE,
                    officialModelId = id,
                    apiEndpoint = "https://openrouter.ai/api/v1/chat/completions",
                    inputPricePer1M = 0.0,
                    outputPricePer1M = 0.0,
                    freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
                    rateLimits = "OpenRouter Free Tier (auto-discovered)",
                    contextWindow = contextLen,
                    supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE),
                    availabilityStatus = ModelAvailabilityStatus.FREE_API_AVAILABLE,
                    lastVerifiedTimestamp = timestampIso,
                    officialDocsUrl = "https://openrouter.ai/models",
                    version = "dynamic-free",
                    capabilityProfile = ModelCapabilityProfile(
                        reasoningScore = 82,
                        codingScore = 80,
                        mathScore = 78,
                        multilingualScore = 82,
                        speedScore = 84,
                        synthesisScore = 81,
                        accuracyScore = 82,
                        instructionScore = 82,
                        reliabilityScore = 80,
                        researchToolsScore = 78
                    )
                )
            )
        }
        return out
    }

    private fun resolveOriginCompany(idLower: String): OriginCompany = when {
        idLower.startsWith("google/") || idLower.contains("gemini") || idLower.contains("gemma") -> OriginCompany.GOOGLE
        idLower.startsWith("meta") || idLower.contains("llama") -> OriginCompany.META
        idLower.startsWith("deepseek") -> OriginCompany.DEEPSEEK
        idLower.startsWith("mistral") || idLower.contains("codestral") -> OriginCompany.MISTRAL_AI
        idLower.startsWith("nvidia") || idLower.contains("nemotron") -> OriginCompany.NVIDIA
        idLower.startsWith("qwen") || idLower.startsWith("alibaba") -> OriginCompany.ALIBABA
        idLower.startsWith("moonshot") || idLower.contains("kimi") -> OriginCompany.MOONSHOT_AI
        idLower.startsWith("z-ai") || idLower.contains("glm") -> OriginCompany.Z_AI
        idLower.startsWith("openai") || idLower.contains("gpt") -> OriginCompany.OPENAI
        idLower.startsWith("anthropic") || idLower.contains("claude") -> OriginCompany.ANTHROPIC
        else -> OriginCompany.RECURSIVE
    }

    companion object {
        const val OPENROUTER_DISCOVERY_TTL_MS: Long = 6L * 60L * 60L * 1000L
        const val DEAD_MODEL_TTL_MS: Long = 6L * 60L * 60L * 1000L
    }
}
