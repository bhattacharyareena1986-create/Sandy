package com.example.multimodal.image

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import com.example.data.models.ThinkingLevelOption
import com.example.media.MediaExportHelper
import com.example.models.HostingProvider
import com.example.providers.GatewayAuthCredential
import com.example.providers.SmartGatewayAdapter
import com.example.security.SecureCredentialStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit

data class LuminaAspectSpec(
    val label: String,
    val width: Int,
    val height: Int,
    val ratioFloat: Float
) {
    companion object {
        val SQUARE = LuminaAspectSpec("1:1", 1024, 1024, 1f)
        val LANDSCAPE = LuminaAspectSpec("16:9", 1280, 720, 16f / 9f)
        val PORTRAIT = LuminaAspectSpec("9:16", 720, 1280, 9f / 16f)
        val FOUR_THREE = LuminaAspectSpec("4:3", 1152, 864, 4f / 3f)
        val FOUR_FIVE = LuminaAspectSpec("4:5", 864, 1080, 4f / 5f)

        val all = listOf(SQUARE, LANDSCAPE, PORTRAIT, FOUR_FIVE, FOUR_THREE)

        fun fromLabel(label: String): LuminaAspectSpec =
            all.firstOrNull { it.label == label } ?: SQUARE
    }
}

data class RoutedImageOutput(
    val file: File,
    val backendModel: String,
    val tierLabel: String,
    val usedSilentQuotaFallback: Boolean = false,
    val rawModelId: String = backendModel,
    val usedNeuronsQuotaFallback: Boolean = false,
    val quotaFallbackNotice: String? = null,
    val latencyMs: Long = 0L
)

data class ParallelImageComparisonResult(
    val modelId: String,
    val backendLabel: String,
    val output: RoutedImageOutput? = null,
    val error: String? = null,
    val latencyMs: Long = 0L
)

data class SuperMixRenderCandidate(
    val modelId: String,
    val backendLabel: String,
    val localFilePath: String,
    val tierLabel: String,
    val latencyMs: Long,
    val qualityScore: Int,
    val width: Int = 0,
    val height: Int = 0,
    val isWinner: Boolean = false
)

data class SuperMixFusionResult(
    val winner: RoutedImageOutput,
    val candidates: List<SuperMixRenderCandidate>,
    val branchErrors: List<String> = emptyList(),
    val fusedSummary: String = ""
)

data class LuminaBackendOption(
    val id: String,
    val displayLabel: String,
    val tagSuffix: String
)

/**
 * Stage 2: Unified Multi-Engine Image Router behind LUMINA APEX-X.
 *
 * Automatic routing order:
 *  1) Tier 1 — Direct Gemini Nano Banana Image Generation (:generateContent, x-goog-api-key):
 *     High/Extreme/Pro -> gemini-3-pro-image -> gemini-3.1-flash-image -> gemini-3.1-flash-lite-image
 *     Normal/Auto/Fast -> gemini-3.1-flash-image -> gemini-3.1-flash-lite-image
 *     Retries once without imageConfig on HTTP 400. Falls over to Tier 2 on quota/billing/404 errors.
 *  2) Tier 2 — $0.00 Free Cloud Cluster (Cloudflare Worker Smart Proxy or Direct Workers AI):
 *     @cf/black-forest-labs/flux-2-dev -> flux-2-klein-9b -> flux-2-klein-4b -> lucid-origin -> phoenix-1.0 -> flux-1-schnell
 *  3) Tier 3 — Pollinations Flux fallback (optional Bearer key via gen.pollinations.ai/image,
 *     or unkeyed legacy image.pollinations.ai/prompt with enhance=false, up to 1800 chars).
 */
class ImageProviderRouter(
    private val context: Context,
    private val credentialStore: SecureCredentialStore,
    private val gatewayBaseUrlProvider: () -> String,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .callTimeout(95, TimeUnit.SECONDS)
        .build(),
    private val authCredentialProvider: (suspend (forceRefresh: Boolean) -> GatewayAuthCredential?)? = null,
    private val allowInsecureLoopbackForTest: Boolean = false,
    private val directCloudflareBaseUrlOverride: String? = null
) {
    internal val configuredHttpClient: OkHttpClient get() = httpClient
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private class ProxyHttpException(
        val httpCode: Int,
        override val message: String,
        val errorCode: String? = null,
        val retryableFallback: Boolean = false,
        val resetUtc: String? = null
    ) : RuntimeException(message)

    private suspend fun resolveGatewayCredential(forceRefresh: Boolean = false): GatewayAuthCredential? {
        val masterToken = credentialStore.getGatewayClientToken()?.trim().orEmpty()
        if (masterToken.isNotEmpty()) {
            return GatewayAuthCredential(
                token = masterToken,
                authMode = SmartGatewayAdapter.AUTH_MODE_MASTER_TOKEN
            )
        }
        return authCredentialProvider?.invoke(forceRefresh)?.takeIf { it.token.isNotBlank() }
    }

    private fun isReachableGatewayUrl(url: String): Boolean {
        val clean = url.trim().lowercase()
        if (clean.startsWith("https://")) return true
        return allowInsecureLoopbackForTest &&
            (clean.startsWith("http://127.0.0.1") || clean.startsWith("http://localhost"))
    }

    suspend fun routeAndGenerate(
        blueprint: VisualBlueprint,
        aspect: LuminaAspectSpec,
        referenceImagePath: String? = null,
        preferredModelOrder: List<String>? = null,
        thinkingLevel: ThinkingLevelOption = ThinkingLevelOption.AUTO_3_GEAR,
        seed: Int? = null,
        referenceImagePaths: List<String> = emptyList(),
        selectedModelId: String = LUMINA_MODEL_AUTO,
        strictSelectedModel: Boolean = false,
        onStage: suspend (Int, String) -> Unit = { _, _ -> }
    ): Result<RoutedImageOutput> = withContext(Dispatchers.IO) {
        runCatching {
            val normalizedSelection = selectedModelId.trim().ifBlank { LUMINA_MODEL_AUTO }
            val isExplicitCfModel = normalizedSelection.startsWith("@cf/")
            val isExplicitGeminiByok = normalizedSelection == GEMINI_BYOK_MODEL_SELECTION
            val effectiveStrict = strictSelectedModel || isExplicitCfModel || isExplicitGeminiByok

            val paidGeminiKey = credentialStore.getPaidGeminiKey()?.trim().orEmpty()
                .ifEmpty { credentialStore.getApiKey(HostingProvider.GEMINI_PLATFORM_DIRECT)?.trim().orEmpty() }
            var silentFallbackFromTier1 = false
            var tier1Error: String? = null

            val refPaths = buildList {
                if (!referenceImagePath.isNullOrBlank()) add(referenceImagePath)
                referenceImagePaths.forEach { if (it.isNotBlank() && it !in this) add(it) }
            }
            val effectiveSeed = seed ?: (((blueprint.masterPromptEn.hashCode() xor System.nanoTime().toInt()) and 0x7FFFFFFF).let { if (it <= 0) 1 else it })

            val routeStartMs = System.currentTimeMillis()
            val freeAspect = capAspectForFreeTier(aspect, thinkingLevel)
            var cfNeuronsQuotaNotice: String? = null
            var skipDirectCfDueToNeurons = false

            // Tier 1: Official 2026 Gemini Nano Banana :generateContent chain (skipped when user explicitly chose a @cf/... model)
            if (isExplicitGeminiByok && paidGeminiKey.isEmpty()) {
                error("Gemini (BYOK) image engine selected, but no Gemini API key is configured in Settings.")
            }
            if (!isExplicitCfModel && paidGeminiKey.isNotEmpty()) {
                val geminiModels = geminiModelChainFor(thinkingLevel)
                val safePrompt = compressPromptPreservingSubject(blueprint.masterPromptEn, MAX_IMAGE_PROMPT_CHARS)
                val imageSize = if (thinkingLevel == ThinkingLevelOption.HIGH || thinkingLevel == ThinkingLevelOption.EXTREME_SUPER_POWERFUL) "2K" else "1K"
                for ((idx, modelId) in geminiModels.withIndex()) {
                    onStage(26 + idx * 7, "Generating with ${friendlyBackendName(modelId)}...")
                    val geminiRes = runCatching {
                        callGeminiGenerateContentImage(
                            apiKey = paidGeminiKey,
                            modelId = modelId,
                            prompt = safePrompt,
                            aspect = aspect,
                            imageSize = imageSize,
                            referenceImagePaths = refPaths.take(14)
                        )
                    }
                    if (geminiRes.isSuccess) {
                        onStage(92, "Finalizing high-res image...")
                        return@runCatching RoutedImageOutput(
                            file = writeImageBytes(geminiRes.getOrThrow()),
                            backendModel = formatBackendModelBadge(modelId),
                            tierLabel = GEMINI_TIER_LABEL,
                            usedSilentQuotaFallback = false,
                            rawModelId = modelId,
                            latencyMs = (System.currentTimeMillis() - routeStartMs).coerceAtLeast(1L)
                        )
                    } else {
                        val ex = geminiRes.exceptionOrNull()
                        val msg = ex?.localizedMessage.orEmpty()
                        val isQuota = isQuotaOrFreeTierError(msg)
                        val diagMsg = if (isQuota) {
                            "Gemini Image ($modelId) requires a paid Gemini API billing key ($msg). " +
                                "Recommendation: add a free Cloudflare Workers AI token ($0.00, 10,000 daily Neurons, HD watermark-free FLUX) in Settings."
                        } else {
                            "Model $modelId failed: $msg"
                        }
                        tier1Error = diagMsg
                        com.example.diagnostics.ForensicErrorStore.record(
                            screenTag = "ImageStudio",
                            module = "ImageProviderRouter:GeminiImage",
                            summary = diagMsg,
                            throwable = ex,
                            providerOrModel = modelId
                        )
                        if (isQuota) {
                            silentFallbackFromTier1 = true
                        }
                    }
                }
                if (isExplicitGeminiByok) {
                    error(tier1Error ?: "Gemini (BYOK) image generation failed.")
                }
            }

            // Tier 2A: $0.00 Free Cloud Cluster via Cloudflare Smart Proxy (dual-auth: Master Token OR Firebase JWT)
            val gatewayUrl = gatewayBaseUrlProvider().trim().trimEnd('/')
            val initialProxyCredential = if (isReachableGatewayUrl(gatewayUrl)) {
                resolveGatewayCredential(forceRefresh = false)
            } else {
                null
            }
            var proxyError: String? = null

            if (isReachableGatewayUrl(gatewayUrl) && initialProxyCredential != null) {
                val proxyLadder = when (thinkingLevel) {
                    ThinkingLevelOption.HIGH,
                    ThinkingLevelOption.EXTREME_SUPER_POWERFUL ->
                        listOf(CF_FLUX_KLEIN_9B, CF_FLUX_2_DEV, CF_LUCID_ORIGIN, CF_FLUX_KLEIN, CF_PHOENIX, CF_FLUX_SCHNELL)
                    else ->
                        listOf(CF_FLUX_SCHNELL, CF_FLUX_KLEIN, CF_LUCID_ORIGIN, CF_FLUX_2_DEV, CF_FLUX_KLEIN_9B, CF_PHOENIX)
                }
                val preferredModel = if (isExplicitCfModel) {
                    normalizedSelection
                } else {
                    preferredModelOrder?.firstOrNull { it in proxyLadder } ?: proxyLadder.first()
                }
                onStage(52, "Generating via ${friendlyBackendName(preferredModel)}...")
                val proxyRes = runCatching {
                    callCloudflareProxyWithRefresh(
                        baseUrl = gatewayUrl,
                        initialCredential = initialProxyCredential,
                        blueprint = blueprint,
                        preferredModel = preferredModel,
                        aspect = freeAspect,
                        referenceImagePaths = refPaths.take(4),
                        seed = effectiveSeed,
                        strictModel = effectiveStrict
                    )
                }
                if (proxyRes.isSuccess) {
                    val (bytes, usedModel) = proxyRes.getOrThrow()
                    onStage(94, "Finalizing high-res image...")
                    return@runCatching RoutedImageOutput(
                        file = writeImageBytes(bytes),
                        backendModel = formatBackendModelBadge(usedModel),
                        tierLabel = "$0.00 Free Cloud",
                        usedSilentQuotaFallback = silentFallbackFromTier1 || (usedModel != preferredModel && !effectiveStrict),
                        rawModelId = usedModel,
                        latencyMs = (System.currentTimeMillis() - routeStartMs).coerceAtLeast(1L)
                    )
                } else {
                    val ex = proxyRes.exceptionOrNull()
                    val proxyEx = ex as? ProxyHttpException
                    proxyError = ex?.localizedMessage
                    val isNeuronsExhausted = proxyEx?.errorCode == CLOUDFLARE_NEURONS_EXHAUSTED_CODE ||
                        proxyEx?.httpCode == 429 ||
                        classifyCloudflareError(proxyEx?.httpCode ?: 0, proxyError.orEmpty()) == CloudflareHealAction.ABORT_DAILY_NEURONS_3036
                    if (isNeuronsExhausted) {
                        val resetAt = proxyEx?.resetUtc?.ifBlank { null } ?: "00:00 UTC"
                        cfNeuronsQuotaNotice =
                            "Cloudflare daily 10,000 Neurons free quota reached (resets at $resetAt). Switched to free fallback."
                        skipDirectCfDueToNeurons = true
                        proxyError = cfNeuronsQuotaNotice
                    }
                    com.example.diagnostics.ForensicErrorStore.record(
                        screenTag = "ImageStudio",
                        module = "ImageProviderRouter:Proxy",
                        summary = proxyError ?: "Proxy image route failed",
                        httpCode = proxyEx?.httpCode,
                        throwable = ex,
                        providerOrModel = preferredModel
                    )
                }
            } else if (isReachableGatewayUrl(gatewayUrl)) {
                proxyError = "Smart Gateway authentication required (sign in with Google or set Owner Master Token)."
            }

            // Tier 2B: $0.00 Free Cloud Cluster via Direct Cloudflare Workers AI REST
            val accountId = credentialStore.getCloudflareAccountId()?.trim().orEmpty()
            val cfToken = credentialStore.getCloudflareAiToken()?.trim().orEmpty()
            var cfError: String? = null
            if (!skipDirectCfDueToNeurons && accountId.isNotEmpty() && cfToken.isNotEmpty()) {
                val chain = when {
                    isExplicitCfModel -> listOf(normalizedSelection)
                    !preferredModelOrder.isNullOrEmpty() -> preferredModelOrder
                    thinkingLevel == ThinkingLevelOption.HIGH || thinkingLevel == ThinkingLevelOption.EXTREME_SUPER_POWERFUL -> listOf(
                        CF_FLUX_KLEIN_9B,
                        CF_FLUX_2_DEV,
                        CF_FLUX_KLEIN,
                        CF_LUCID_ORIGIN,
                        CF_PHOENIX,
                        CF_FLUX_SCHNELL
                    )
                    else -> listOf(
                        CF_FLUX_SCHNELL,
                        CF_FLUX_KLEIN,
                        CF_LUCID_ORIGIN,
                        CF_FLUX_2_DEV,
                        CF_FLUX_KLEIN_9B,
                        CF_PHOENIX
                    )
                }
                val permanentlySkippedModels = mutableSetOf<String>()
                var activePrompt = blueprint.masterPromptEn
                var activeRefPath = referenceImagePath
                var lastErr = "Cloudflare Workers AI request failed."
                var didRephraseFor3030 = false
                var didReencodeFor5004 = false
                var abortCfLoop = false

                for ((idx, modelId) in chain.withIndex()) {
                    if (abortCfLoop) break
                    if (modelId in permanentlySkippedModels) continue
                    onStage(
                        55 + idx * 10,
                        when (idx) {
                            0 -> "Making the first draft..."
                            1 -> "Refining details..."
                            else -> "Switching to backup studio engine..."
                        }
                    )
                    val attemptBlueprint = blueprint.copy(masterPromptEn = activePrompt)
                    val directRes = runCatching {
                        callCloudflareDirect(
                            accountId = accountId,
                            apiToken = cfToken,
                            modelId = modelId,
                            blueprint = attemptBlueprint,
                            aspect = freeAspect,
                            referenceImagePath = activeRefPath,
                            seed = effectiveSeed
                        )
                    }
                    if (directRes.isSuccess) {
                        onStage(95, "Finalizing high-res image...")
                        return@runCatching RoutedImageOutput(
                            file = writeImageBytes(directRes.getOrThrow()),
                            backendModel = formatBackendModelBadge(modelId),
                            tierLabel = "$0.00 Free Cloud",
                            usedSilentQuotaFallback = silentFallbackFromTier1,
                            rawModelId = modelId,
                            latencyMs = (System.currentTimeMillis() - routeStartMs).coerceAtLeast(1L)
                        )
                    }

                    val err = directRes.exceptionOrNull()
                    lastErr = err?.localizedMessage ?: lastErr
                    val healAction = (err as? CloudflareApiException)?.healAction
                        ?: classifyCloudflareError(0, lastErr)

                    when (healAction) {
                        CloudflareHealAction.ABORT_DAILY_NEURONS_3036 -> {
                            lastErr = "Cloudflare daily 10,000 Neurons free quota reached (resets at 00:00 UTC)."
                            cfNeuronsQuotaNotice = "$lastErr Switched to free fallback."
                            abortCfLoop = true
                        }
                        CloudflareHealAction.REPHRASE_MODERATED_3030 -> {
                            if (!didRephraseFor3030) {
                                didRephraseFor3030 = true
                                activePrompt = sanitizeBenignPrompt(activePrompt)
                                val retryRes = runCatching {
                                    callCloudflareDirect(
                                        accountId = accountId,
                                        apiToken = cfToken,
                                        modelId = modelId,
                                        blueprint = blueprint.copy(masterPromptEn = activePrompt),
                                        aspect = freeAspect,
                                        referenceImagePath = activeRefPath,
                                        seed = effectiveSeed
                                    )
                                }
                                if (retryRes.isSuccess) {
                                    onStage(95, "Finalizing high-res image...")
                                    return@runCatching RoutedImageOutput(
                                        file = writeImageBytes(retryRes.getOrThrow()),
                                        backendModel = formatBackendModelBadge(modelId),
                                        tierLabel = "$0.00 Free Cloud",
                                        usedSilentQuotaFallback = true,
                                        rawModelId = modelId,
                                        latencyMs = (System.currentTimeMillis() - routeStartMs).coerceAtLeast(1L)
                                    )
                                }
                            }
                        }
                        CloudflareHealAction.BACKOFF_CAPACITY_3040 -> {
                            delay(1_200L)
                        }
                        CloudflareHealAction.REENCODE_INPUT_5004 -> {
                            if (!didReencodeFor5004 && !activeRefPath.isNullOrBlank()) {
                                didReencodeFor5004 = true
                                val cleaned = reencodeReferenceImageCleanly(activeRefPath)
                                if (cleaned != null) {
                                    activeRefPath = cleaned.absolutePath
                                    val retryRes = runCatching {
                                        callCloudflareDirect(
                                            accountId = accountId,
                                            apiToken = cfToken,
                                            modelId = modelId,
                                            blueprint = attemptBlueprint,
                                            aspect = freeAspect,
                                            referenceImagePath = activeRefPath,
                                            seed = effectiveSeed
                                        )
                                    }
                                    if (retryRes.isSuccess) {
                                        onStage(95, "Finalizing high-res image...")
                                        return@runCatching RoutedImageOutput(
                                            file = writeImageBytes(retryRes.getOrThrow()),
                                            backendModel = formatBackendModelBadge(modelId),
                                            tierLabel = "$0.00 Free Cloud",
                                            usedSilentQuotaFallback = silentFallbackFromTier1,
                                            rawModelId = modelId,
                                            latencyMs = (System.currentTimeMillis() - routeStartMs).coerceAtLeast(1L)
                                        )
                                    }
                                }
                            }
                        }
                        CloudflareHealAction.SKIP_PAID_ONLY_5035 -> {
                            permanentlySkippedModels.add(modelId)
                        }
                        CloudflareHealAction.SWITCH_NEXT_MODEL -> Unit
                    }
                }
                cfError = lastErr
            }

            if (effectiveStrict && isExplicitCfModel && !skipDirectCfDueToNeurons) {
                val explicitReason = buildString {
                    append("Selected model $normalizedSelection failed cleanly without aliasing. ")
                    if (!cfError.isNullOrBlank()) append("Direct CF: $cfError. ")
                    if (!proxyError.isNullOrBlank()) append("Gateway: $proxyError")
                }
                error(explicitReason)
            }

            // Tier 3: Pollinations Flux fallback (optional Bearer API key via gen.pollinations.ai, else unkeyed zero-key fallback)
            val pollinationsKey = credentialStore.getPollinationsApiKey()?.trim().orEmpty().ifBlank { null }
            val stageFallbackMsg = when {
                cfNeuronsQuotaNotice != null -> "Cloudflare daily Neurons reached — switching to free fallback..."
                pollinationsKey != null -> "Generating via Pollinations Flux..."
                else -> "Generating via Free Zero-Key Fallback..."
            }
            onStage(72, stageFallbackMsg)
            val freeRes = runCatching {
                callPollinationsFallback(
                    prompt = blueprint.masterPromptEn,
                    aspect = freeAspect,
                    apiKey = pollinationsKey,
                    seed = effectiveSeed
                )
            }
            if (freeRes.isSuccess) {
                onStage(95, "Finalizing high-res image...")
                return@runCatching RoutedImageOutput(
                    file = writeImageBytes(freeRes.getOrThrow()),
                    backendModel = "Pollinations Flux",
                    tierLabel = if (pollinationsKey != null) "Pollinations Keyed" else FREE_FALLBACK_TIER_LABEL,
                    usedSilentQuotaFallback = true,
                    rawModelId = "pollinations/flux",
                    usedNeuronsQuotaFallback = cfNeuronsQuotaNotice != null,
                    quotaFallbackNotice = cfNeuronsQuotaNotice,
                    latencyMs = (System.currentTimeMillis() - routeStartMs).coerceAtLeast(1L)
                )
            }

            val reason = buildString {
                if (cfNeuronsQuotaNotice != null) {
                    append(cfNeuronsQuotaNotice).append(" ")
                } else {
                    append("Image generation failed across configured and zero-key free routes. ")
                }
                val freeErr = freeRes.exceptionOrNull()?.localizedMessage
                if (!freeErr.isNullOrBlank()) append("Free fallback: $freeErr. ")
                if (!cfError.isNullOrBlank()) append("Cloudflare: $cfError. ")
                if (!proxyError.isNullOrBlank() && cfNeuronsQuotaNotice == null) append("Proxy: $proxyError. ")
                if (!tier1Error.isNullOrBlank() && !silentFallbackFromTier1) append("BYOK: $tier1Error")
            }
            com.example.diagnostics.ForensicErrorStore.record(
                screenTag = "ImageStudio",
                module = "ImageProviderRouter:Exhausted",
                summary = reason,
                throwable = freeRes.exceptionOrNull(),
                providerOrModel = "AllImageTiers"
            )
            error(reason)
        }
    }

    suspend fun routeAndGenerateParallelComparison(
        blueprint: VisualBlueprint,
        aspect: LuminaAspectSpec,
        models: List<String> = DEFAULT_PARALLEL_MODELS,
        referenceImagePaths: List<String> = emptyList(),
        seed: Int? = null,
        onStage: suspend (Int, String) -> Unit = { _, _ -> }
    ): List<ParallelImageComparisonResult> = withContext(Dispatchers.IO) {
        val uniqueModels = models.distinct().ifEmpty { DEFAULT_PARALLEL_MODELS }
        val effectiveSeed = seed ?: (((blueprint.masterPromptEn.hashCode() xor System.nanoTime().toInt()) and 0x7FFFFFFF).let { if (it <= 0) 1 else it })
        val gatewayUrl = gatewayBaseUrlProvider().trim().trimEnd('/')
        val initialCredential = if (isReachableGatewayUrl(gatewayUrl)) {
            resolveGatewayCredential(forceRefresh = false)
        } else {
            null
        }

        if (isReachableGatewayUrl(gatewayUrl) && initialCredential != null) {
            onStage(42, "Running ${uniqueModels.size} image models in parallel via Smart Gateway...")
            val multiAttempt = runCatching {
                callCloudflareMultiProxyWithRefresh(
                    baseUrl = gatewayUrl,
                    initialCredential = initialCredential,
                    blueprint = blueprint,
                    models = uniqueModels,
                    aspect = aspect,
                    referenceImagePaths = referenceImagePaths.take(4),
                    seed = effectiveSeed
                )
            }
            if (multiAttempt.isSuccess) {
                val results = multiAttempt.getOrThrow()
                if (results.isNotEmpty()) {
                    onStage(94, "Parallel comparison ready (${results.count { it.output != null }}/${results.size} succeeded)")
                    return@withContext results
                }
            }
        }

        onStage(48, "Generating ${uniqueModels.size} strict models concurrently...")
        supervisorScope {
            uniqueModels.map { modelId ->
                async {
                    val startMs = System.currentTimeMillis()
                    val timedRes = withTimeoutOrNull(35_000L) {
                        routeAndGenerate(
                            blueprint = blueprint,
                            aspect = aspect,
                            referenceImagePath = referenceImagePaths.firstOrNull(),
                            referenceImagePaths = referenceImagePaths,
                            seed = effectiveSeed,
                            selectedModelId = modelId,
                            strictSelectedModel = true
                        )
                    } ?: Result.failure(IllegalStateException("Timed out after 35s for $modelId"))
                    val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                    if (timedRes.isSuccess) {
                        val out = timedRes.getOrThrow()
                        ParallelImageComparisonResult(
                            modelId = modelId,
                            backendLabel = formatBackendModelBadge(modelId),
                            output = out,
                            error = null,
                            latencyMs = latency
                        )
                    } else {
                        ParallelImageComparisonResult(
                            modelId = modelId,
                            backendLabel = formatBackendModelBadge(modelId),
                            output = null,
                            error = timedRes.exceptionOrNull()?.localizedMessage ?: "Model $modelId failed.",
                            latencyMs = latency
                        )
                    }
                }
            }.awaitAll()
        }
    }

    /**
     * Stage 2 Unified Parallel Multi-Engine Render Pool for LUMINA APEX-X:
     * Launches a bounded pool (Fast FLUX.1-Schnell || High-Fidelity FLUX.2-Dev/Lucid + optional BYOK Gemini)
     * inside `supervisorScope`, scores every valid candidate bitmap, promotes the winner, and preserves
     * secondary renders for optional "N engines fused • Compare" inspection.
     * Enforces Zero-Spend $0.00 default unless user explicitly saved a BYOK key.
     */
    suspend fun routeAndGenerateSuperMix(
        blueprint: VisualBlueprint,
        aspect: LuminaAspectSpec,
        referenceImagePath: String? = null,
        preferredModelOrder: List<String>? = null,
        thinkingLevel: ThinkingLevelOption = ThinkingLevelOption.AUTO_3_GEAR,
        seed: Int? = null,
        referenceImagePaths: List<String> = emptyList(),
        branchTimeoutMs: Long = 90_000L,
        includeByokBranch: Boolean = true,
        skipBoundsCheckForUnitTest: Boolean = false,
        enableMultiEngineCompare: Boolean = false,
        onFastPreviewReady: (suspend (RoutedImageOutput) -> Unit)? = null,
        onStage: suspend (Int, String) -> Unit = { _, _ -> }
    ): Result<SuperMixFusionResult> = withContext(Dispatchers.IO) {
        val refPaths = buildList {
            if (!referenceImagePath.isNullOrBlank()) add(referenceImagePath)
            referenceImagePaths.forEach { if (it.isNotBlank() && it !in this) add(it) }
        }
        val effectiveSeed = seed ?: (((blueprint.masterPromptEn.hashCode() xor System.nanoTime().toInt()) and 0x7FFFFFFF).let { if (it <= 0) 1 else it })

        val highFidelityModel = preferredModelOrder?.firstOrNull {
            it == CF_FLUX_2_DEV || it == CF_LUCID_ORIGIN || it == CF_FLUX_KLEIN_9B || it == CF_FLUX_KLEIN
        } ?: if (thinkingLevel == ThinkingLevelOption.HIGH || thinkingLevel == ThinkingLevelOption.EXTREME_SUPER_POWERFUL) {
            CF_FLUX_2_DEV
        } else {
            CF_FLUX_KLEIN
        }

        val paidGeminiKey = credentialStore.getPaidGeminiKey()?.trim().orEmpty()
            .ifEmpty { credentialStore.getApiKey(HostingProvider.GEMINI_PLATFORM_DIRECT)?.trim().orEmpty() }

        val gatewayUrl = gatewayBaseUrlProvider().trim().trimEnd('/')
        val hasGatewayCred = isReachableGatewayUrl(gatewayUrl) && resolveGatewayCredential(forceRefresh = false) != null
        val hasDirectCf = !credentialStore.getCloudflareAccountId().isNullOrBlank() &&
            !credentialStore.getCloudflareAiToken().isNullOrBlank()

        if (!enableMultiEngineCompare || (!hasGatewayCred && !hasDirectCf && paidGeminiKey.isEmpty())) {
            val singleFallback = routeAndGenerate(
                blueprint = blueprint,
                aspect = aspect,
                referenceImagePath = refPaths.firstOrNull(),
                referenceImagePaths = refPaths,
                preferredModelOrder = preferredModelOrder,
                thinkingLevel = thinkingLevel,
                seed = effectiveSeed,
                onStage = onStage
            )
            return@withContext singleFallback.map { out ->
                val latency = out.latencyMs.coerceAtLeast(1L)
                val scored = scoreImageCandidate(out.file, aspect, latencyMs = latency, modelId = out.rawModelId, skipBoundsCheckForUnitTest = skipBoundsCheckForUnitTest)
                SuperMixFusionResult(
                    winner = out,
                    candidates = listOf(
                        SuperMixRenderCandidate(
                            modelId = out.rawModelId,
                            backendLabel = out.backendModel,
                            localFilePath = out.file.absolutePath,
                            tierLabel = out.tierLabel,
                            latencyMs = latency,
                            qualityScore = scored.score,
                            width = scored.width,
                            height = scored.height,
                            isWinner = true
                        )
                    ),
                    fusedSummary = "Single Best: ${out.backendModel}"
                )
            }
        }

        // Opt-in Compare 2 Engines: strictly max 2 free models to protect daily 10,000 Neuron budget
        val poolModels = buildList {
            add(CF_FLUX_SCHNELL)
            if (highFidelityModel != CF_FLUX_SCHNELL) add(highFidelityModel)
            if (size < 2 && includeByokBranch && paidGeminiKey.isNotEmpty()) add(GEMINI_BYOK_MODEL_SELECTION)
        }.distinct().take(2)

        onStage(38, "Fusing ${poolModels.size} engines in parallel (${poolModels.joinToString(" + ") { friendlyBackendName(it) }})...")

        val branchResults = supervisorScope {
            poolModels.map { modelId ->
                async {
                    val startMs = System.currentTimeMillis()
                    try {
                        val timed = withTimeoutOrNull(branchTimeoutMs) {
                            routeAndGenerate(
                                blueprint = blueprint,
                                aspect = aspect,
                                referenceImagePath = refPaths.firstOrNull(),
                                referenceImagePaths = refPaths,
                                preferredModelOrder = listOf(modelId),
                                thinkingLevel = thinkingLevel,
                                seed = effectiveSeed,
                                selectedModelId = modelId,
                                strictSelectedModel = true
                            )
                        } ?: Result.failure(IllegalStateException("Timed out after ${branchTimeoutMs / 1000}s for $modelId"))
                        val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                        if (timed.isSuccess && modelId == CF_FLUX_SCHNELL && onFastPreviewReady != null) {
                            runCatching { onFastPreviewReady(timed.getOrThrow()) }
                        }
                        Triple(modelId, timed, latency)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                        Triple(modelId, Result.failure(t), latency)
                    }
                }
            }.awaitAll()
        }

        val scoredCandidates = mutableListOf<Pair<RoutedImageOutput, SuperMixRenderCandidate>>()
        val errors = mutableListOf<String>()

        for ((modelId, res, latency) in branchResults) {
            if (res.isSuccess) {
                val out = res.getOrThrow()
                val scored = scoreImageCandidate(
                    file = out.file,
                    requestedAspect = aspect,
                    latencyMs = latency,
                    modelId = modelId,
                    skipBoundsCheckForUnitTest = skipBoundsCheckForUnitTest
                )
                if (scored.isValid) {
                    scoredCandidates.add(
                        out to SuperMixRenderCandidate(
                            modelId = out.rawModelId,
                            backendLabel = out.backendModel,
                            localFilePath = out.file.absolutePath,
                            tierLabel = out.tierLabel,
                            latencyMs = latency,
                            qualityScore = scored.score,
                            width = scored.width,
                            height = scored.height,
                            isWinner = false
                        )
                    )
                } else {
                    errors.add("$modelId: invalid bitmap (${scored.width}x${scored.height})")
                }
            } else {
                errors.add("$modelId: ${res.exceptionOrNull()?.localizedMessage ?: "failed"}")
            }
        }

        if (scoredCandidates.isEmpty()) {
            // Final graceful recovery via standard multi-tier fallback (incl. Tier 3 Pollinations)
            onStage(72, "Recovering via backup free engine...")
            val fallbackRes = routeAndGenerate(
                blueprint = blueprint,
                aspect = aspect,
                referenceImagePath = refPaths.firstOrNull(),
                referenceImagePaths = refPaths,
                preferredModelOrder = preferredModelOrder,
                thinkingLevel = thinkingLevel,
                seed = effectiveSeed,
                selectedModelId = LUMINA_MODEL_AUTO,
                strictSelectedModel = false,
                onStage = onStage
            )
            return@withContext fallbackRes.map { out ->
                val scored = scoreImageCandidate(out.file, aspect, latencyMs = 1L, modelId = out.rawModelId, skipBoundsCheckForUnitTest = skipBoundsCheckForUnitTest)
                SuperMixFusionResult(
                    winner = out,
                    candidates = listOf(
                        SuperMixRenderCandidate(
                            modelId = out.rawModelId,
                            backendLabel = out.backendModel,
                            localFilePath = out.file.absolutePath,
                            tierLabel = out.tierLabel,
                            latencyMs = 1L,
                            qualityScore = scored.score,
                            width = scored.width,
                            height = scored.height,
                            isWinner = true
                        )
                    ),
                    branchErrors = errors,
                    fusedSummary = "Recovered via ${out.backendModel}"
                )
            }
        }

        val ranked = scoredCandidates.sortedByDescending { it.second.qualityScore }
        val winningOutput = ranked.first().first
        val finalCandidates = ranked.mapIndexed { idx, pair ->
            pair.second.copy(isWinner = idx == 0)
        }
        val summary = if (finalCandidates.size > 1) {
            "${finalCandidates.size} engines fused • Best: ${winningOutput.backendModel}"
        } else {
            "Engine: ${winningOutput.backendModel}"
        }
        onStage(94, summary)
        Result.success(
            SuperMixFusionResult(
                winner = winningOutput,
                candidates = finalCandidates,
                branchErrors = errors,
                fusedSummary = summary
            )
        )
    }

    internal data class CandidateScore(
        val isValid: Boolean,
        val score: Int,
        val width: Int,
        val height: Int
    )

    internal fun scoreImageCandidate(
        file: File,
        requestedAspect: LuminaAspectSpec,
        latencyMs: Long,
        modelId: String,
        skipBoundsCheckForUnitTest: Boolean = false
    ): CandidateScore {
        if (!file.exists() || file.length() <= 0L) {
            return CandidateScore(isValid = false, score = 0, width = 0, height = 0)
        }
        var w = requestedAspect.width
        var h = requestedAspect.height
        if (!skipBoundsCheckForUnitTest) {
            val opts = BoundedBitmapDecoder.readBounds(file)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) {
                return CandidateScore(isValid = false, score = 0, width = opts.outWidth, height = opts.outHeight)
            }
            w = opts.outWidth
            h = opts.outHeight
        }
        val actualRatio = w.toFloat() / h.coerceAtLeast(1).toFloat()
        val ratioDrift = kotlin.math.abs(actualRatio - requestedAspect.ratioFloat)
        val aspectScore = (30 - (ratioDrift * 25f).toInt()).coerceIn(5, 30)
        val resScore = when {
            w * h >= 1_000_000 -> 28
            w * h >= 500_000 -> 22
            else -> 14
        }
        val modelBonus = when {
            modelId == GEMINI_NANO_BANANA_3_MODEL -> 30
            modelId == GEMINI_BYOK_MODEL_SELECTION || modelId.startsWith("gemini-") -> 28
            modelId == CF_FLUX_2_DEV -> 28
            modelId == CF_LUCID_ORIGIN || modelId == CF_FLUX_KLEIN_9B -> 24
            modelId == CF_FLUX_KLEIN -> 18
            modelId == CF_PHOENIX -> 16
            modelId == CF_FLUX_SCHNELL -> 10
            else -> 12
        }
        val detailScore = ((file.length() / 16_384L).toInt()).coerceIn(2, 18)
        val lowEntropyPenalty = if (file.length() in 1L..70_000L && modelId == CF_FLUX_SCHNELL) -4 else 0
        val speedBonus = if (latencyMs in 1..4_000L) 2 else 0
        return CandidateScore(
            isValid = true,
            score = (aspectScore + resScore + modelBonus + detailScore + speedBonus + lowEntropyPenalty).coerceIn(1, 100),
            width = w,
            height = h
        )
    }

    private fun callPollinationsFallback(
        prompt: String,
        aspect: LuminaAspectSpec,
        apiKey: String? = null,
        seed: Int? = null
    ): ByteArray {
        val url = buildPollinationsUrl(prompt, aspect, apiKey, seed)
        val zeroKeyClient = httpClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .callTimeout(35, TimeUnit.SECONDS)
            .build()
        val reqBuilder = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "image/*")
            .header("User-Agent", "SuperMixedMultiModel/1.0")
        if (!apiKey.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $apiKey")
        }
        zeroKeyClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                val code = resp.code
                val msg = when (code) {
                    401 -> "Pollinations HTTP 401: API key rejected or unauthorized."
                    402 -> "Pollinations HTTP 402: Payment or quota credit required."
                    429 -> "Pollinations HTTP 429: Free fallback rate limit reached. Add a Gemini or Cloudflare key in Settings."
                    else -> "Pollinations HTTP $code"
                }
                com.example.diagnostics.ForensicErrorStore.record(
                    screenTag = "ImageStudio",
                    module = "ImageProviderRouter:Pollinations",
                    summary = msg,
                    httpCode = code,
                    providerOrModel = if (!apiKey.isNullOrBlank()) "gen.pollinations.ai" else "image.pollinations.ai"
                )
                error(msg)
            }
            val contentType = resp.header("Content-Type").orEmpty().lowercase()
            val bytes = resp.body?.bytes() ?: error("Empty image body.")
            return decodeAndValidateImageResponse(contentType, bytes)
        }
    }

    private fun callGeminiGenerateContentImage(
        apiKey: String,
        modelId: String,
        prompt: String,
        aspect: LuminaAspectSpec,
        imageSize: String = "1K",
        referenceImagePaths: List<String> = emptyList()
    ): ByteArray {
        val parts = JSONArray().put(JSONObject().put("text", prompt))
        for (refPath in referenceImagePaths.take(14)) {
            val refFile = File(refPath)
            if (refFile.exists() && refFile.length() > 0L) {
                val b64 = BoundedBitmapDecoder.encodeBoundedReferenceJpegBase64(
                    file = refFile,
                    maxEdgePx = BoundedBitmapDecoder.DEFAULT_REF_MAX_EDGE_PX,
                    quality = BoundedBitmapDecoder.DEFAULT_REF_JPEG_QUALITY,
                    maxBytes = 4 * 1024 * 1024
                ) ?: continue
                parts.put(
                    JSONObject().put(
                        "inlineData",
                        JSONObject()
                            .put("mimeType", "image/jpeg")
                            .put("data", b64)
                    )
                )
            }
        }
        val url = "$GEMINI_MODELS_BASE_URL/$modelId:generateContent"

        fun executeRequest(includeImageConfig: Boolean): Pair<Int, String> {
            val genConfig = JSONObject().put(
                "responseModalities",
                JSONArray().put("IMAGE")
            )
            if (includeImageConfig) {
                genConfig.put(
                    "imageConfig",
                    JSONObject()
                        .put("aspectRatio", aspect.label)
                        .put("imageSize", imageSize)
                )
            }
            val payload = JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
                .put("generationConfig", genConfig)
            val req = Request.Builder()
                .url(url)
                .header("x-goog-api-key", apiKey)
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            return httpClient.newCall(req).execute().use { resp ->
                resp.code to resp.body?.string().orEmpty()
            }
        }

        var (code, raw) = executeRequest(includeImageConfig = true)
        if (code == 400) {
            // Gracefully retry without imageConfig if the endpoint variant rejects aspectRatio/imageSize hints
            val retry = executeRequest(includeImageConfig = false)
            code = retry.first
            raw = retry.second
        }
        if (code !in 200..299) {
            error("Gemini Image ($modelId) HTTP $code: ${raw.take(260)}")
        }
        return extractGeminiGenerateContentImageBytes(raw)
    }

    private suspend fun callCloudflareProxyWithRefresh(
        baseUrl: String,
        initialCredential: GatewayAuthCredential,
        blueprint: VisualBlueprint,
        preferredModel: String,
        aspect: LuminaAspectSpec,
        referenceImagePaths: List<String>,
        seed: Int,
        strictModel: Boolean = false
    ): Pair<ByteArray, String> {
        return try {
            callCloudflareProxy(
                baseUrl = baseUrl,
                clientToken = initialCredential.token,
                blueprint = blueprint,
                preferredModel = preferredModel,
                aspect = aspect,
                referenceImagePaths = referenceImagePaths,
                seed = seed,
                strictModel = strictModel
            )
        } catch (err: ProxyHttpException) {
            if (err.httpCode == 401 && initialCredential.authMode == SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT) {
                val refreshed = resolveGatewayCredential(forceRefresh = true)
                    ?: throw ProxyHttpException(401, "Firebase session expired — please sign in again.")
                callCloudflareProxy(
                    baseUrl = baseUrl,
                    clientToken = refreshed.token,
                    blueprint = blueprint,
                    preferredModel = preferredModel,
                    aspect = aspect,
                    referenceImagePaths = referenceImagePaths,
                    seed = seed,
                    strictModel = strictModel
                )
            } else {
                throw err
            }
        }
    }

    private fun callCloudflareProxy(
        baseUrl: String,
        clientToken: String,
        blueprint: VisualBlueprint,
        preferredModel: String,
        aspect: LuminaAspectSpec,
        referenceImagePaths: List<String>,
        seed: Int,
        strictModel: Boolean = false
    ): Pair<ByteArray, String> {
        val alignedW = alignMultipleOf16(aspect.width.coerceAtMost(1280))
        val alignedH = alignMultipleOf16(aspect.height.coerceAtMost(1280))
        val requestedSteps = if (preferredModel == CF_FLUX_2_DEV) {
            if (blueprint.recommendedSteps in 16..28) blueprint.recommendedSteps else FLUX_2_DEV_DEFAULT_STEPS
        } else {
            blueprint.recommendedSteps.coerceIn(4, 28)
        }
        val payload = JSONObject()
            .put("prompt", blueprint.masterPromptEn)
            .put("model", preferredModel)
            .put("strict_model", strictModel)
            .put("width", alignedW)
            .put("height", alignedH)
            .put("seed", seed)
            .put("steps", requestedSteps)
            .put("thinking_level", if (preferredModel == CF_FLUX_KLEIN_9B || preferredModel == CF_FLUX_2_DEV) "high" else "minimal")
        if (!preferredModel.contains("flux", ignoreCase = true) && blueprint.negativePrompt.isNotBlank()) {
            payload.put("negative_prompt", blueprint.negativePrompt)
        }

        val encodedRefs = JSONArray()
        referenceImagePaths.take(4).forEach { refPath ->
            val refFile = File(refPath)
            if (refFile.exists() && refFile.length() > 0L) {
                BoundedBitmapDecoder.encodeBoundedReferenceJpegBase64(
                    file = refFile,
                    maxEdgePx = BoundedBitmapDecoder.DEFAULT_REF_MAX_EDGE_PX,
                    quality = BoundedBitmapDecoder.DEFAULT_REF_JPEG_QUALITY,
                    maxBytes = 4 * 1024 * 1024
                )?.let { encodedRefs.put(it) }
            }
        }
        if (encodedRefs.length() > 0) {
            payload.put("image", encodedRefs.getString(0))
            payload.put("images", encodedRefs)
        }

        val req = Request.Builder()
            .url("$baseUrl/v1/images/generations")
            .header("Authorization", "Bearer $clientToken")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()

        httpClient.newCall(req).execute().use { resp ->
            runCatching {
                com.sandyos.studio.core.CloudflareNeuronBudgetGuard.syncFromResponseHeaders(context, resp.headers)
            }
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val errObj = runCatching { JSONObject(raw).optJSONObject("error") }.getOrNull()
                val errMsg = errObj?.optString("message")?.takeIf { it.isNotBlank() } ?: "HTTP ${resp.code}"
                val errCode = errObj?.optString("code")?.takeIf { it.isNotBlank() }
                val retryableFallback = errObj?.optBoolean("retryable_fallback", false) ?: false
                val resetUtc = errObj?.optString("reset_utc")?.takeIf { it.isNotBlank() }
                throw ProxyHttpException(
                    httpCode = resp.code,
                    message = "Proxy image error (HTTP ${resp.code}): $errMsg",
                    errorCode = errCode,
                    retryableFallback = retryableFallback,
                    resetUtc = resetUtc
                )
            }
            val json = JSONObject(raw)
            val b64 = json.optJSONArray("data")?.optJSONObject(0)?.optString("b64_json").orEmpty()
            if (b64.isBlank()) error("Proxy returned empty image data.")
            val usedModel = resp.header("X-Sandy-Image-Model")?.takeIf { it.isNotBlank() }
                ?: json.optString("backend_model")
                .ifBlank { json.optString("model_used") }
                .ifBlank { json.optJSONObject("request_metadata")?.optString("fallback_model_used").orEmpty() }
                .ifBlank { preferredModel }
            val decodedBytes = Base64.decode(b64, Base64.DEFAULT)
            val validatedBytes = decodeAndValidateImageResponse(
                contentType = resp.header("X-Sandy-Image-Mime") ?: "image/png",
                rawBytes = decodedBytes,
                skipBoundsCheckForUnitTest = allowInsecureLoopbackForTest
            )
            return validatedBytes to usedModel
        }
    }

    private suspend fun callCloudflareMultiProxyWithRefresh(
        baseUrl: String,
        initialCredential: GatewayAuthCredential,
        blueprint: VisualBlueprint,
        models: List<String>,
        aspect: LuminaAspectSpec,
        referenceImagePaths: List<String>,
        seed: Int
    ): List<ParallelImageComparisonResult> {
        return try {
            callCloudflareMultiProxy(
                baseUrl = baseUrl,
                clientToken = initialCredential.token,
                blueprint = blueprint,
                models = models,
                aspect = aspect,
                referenceImagePaths = referenceImagePaths,
                seed = seed
            )
        } catch (err: ProxyHttpException) {
            if (err.httpCode == 401 && initialCredential.authMode == SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT) {
                val refreshed = resolveGatewayCredential(forceRefresh = true)
                    ?: throw ProxyHttpException(401, "Firebase session expired — please sign in again.")
                callCloudflareMultiProxy(
                    baseUrl = baseUrl,
                    clientToken = refreshed.token,
                    blueprint = blueprint,
                    models = models,
                    aspect = aspect,
                    referenceImagePaths = referenceImagePaths,
                    seed = seed
                )
            } else {
                throw err
            }
        }
    }

    private fun callCloudflareMultiProxy(
        baseUrl: String,
        clientToken: String,
        blueprint: VisualBlueprint,
        models: List<String>,
        aspect: LuminaAspectSpec,
        referenceImagePaths: List<String>,
        seed: Int
    ): List<ParallelImageComparisonResult> {
        val alignedW = alignMultipleOf16(aspect.width.coerceAtMost(1280))
        val alignedH = alignMultipleOf16(aspect.height.coerceAtMost(1280))
        val hasFlux2Dev = models.any { it.contains("flux-2-dev") }
        val requestedSteps = if (hasFlux2Dev) {
            if (blueprint.recommendedSteps in 16..28) blueprint.recommendedSteps else FLUX_2_DEV_DEFAULT_STEPS
        } else {
            blueprint.recommendedSteps.coerceIn(4, 28)
        }
        val payload = JSONObject()
            .put("prompt", blueprint.masterPromptEn)
            .put("models", JSONArray(models))
            .put("compare_mode", true)
            .put("width", alignedW)
            .put("height", alignedH)
            .put("seed", seed)
            .put("steps", requestedSteps)
        if (!models.all { it.contains("flux", ignoreCase = true) } && blueprint.negativePrompt.isNotBlank()) {
            payload.put("negative_prompt", blueprint.negativePrompt)
        }

        val encodedRefs = JSONArray()
        referenceImagePaths.take(4).forEach { refPath ->
            val refFile = File(refPath)
            if (refFile.exists() && refFile.length() > 0L) {
                BoundedBitmapDecoder.encodeBoundedReferenceJpegBase64(
                    file = refFile,
                    maxEdgePx = BoundedBitmapDecoder.DEFAULT_REF_MAX_EDGE_PX,
                    quality = BoundedBitmapDecoder.DEFAULT_REF_JPEG_QUALITY,
                    maxBytes = 4 * 1024 * 1024
                )?.let { encodedRefs.put(it) }
            }
        }
        if (encodedRefs.length() > 0) {
            payload.put("image", encodedRefs.getString(0))
            payload.put("images", encodedRefs)
        }

        val req = Request.Builder()
            .url("$baseUrl/v1/images/multi")
            .header("Authorization", "Bearer $clientToken")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()

        val multiClient = httpClient.newBuilder()
            .readTimeout(90, TimeUnit.SECONDS)
            .callTimeout(95, TimeUnit.SECONDS)
            .build()

        multiClient.newCall(req).execute().use { resp ->
            runCatching {
                com.sandyos.studio.core.CloudflareNeuronBudgetGuard.syncFromResponseHeaders(context, resp.headers)
            }
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val errMsg = runCatching {
                    JSONObject(raw).optJSONObject("error")?.optString("message")
                }.getOrNull()?.takeIf { it.isNotBlank() } ?: "HTTP ${resp.code}"
                throw ProxyHttpException(resp.code, "Parallel image gateway error (HTTP ${resp.code}): $errMsg")
            }
            val json = JSONObject(raw)
            val arr = json.optJSONArray("results") ?: JSONArray()
            val outList = ArrayList<ParallelImageComparisonResult>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val modelId = item.optString("model").ifBlank { models.getOrElse(i) { CF_FLUX_SCHNELL } }
                val latencyMs = item.optLong("latency_ms", 0L)
                val b64 = item.optString("b64_json").trim()
                val isOk = item.optBoolean("ok", false) || item.optString("status").equals("ok", ignoreCase = true)
                if (b64.isNotEmpty() && isOk) {
                    val decoded = runCatching { Base64.decode(b64, Base64.DEFAULT) }
                    if (decoded.isSuccess && decoded.getOrThrow().isNotEmpty()) {
                        val file = writeImageBytes(decoded.getOrThrow())
                        outList.add(
                            ParallelImageComparisonResult(
                                modelId = modelId,
                                backendLabel = formatBackendModelBadge(modelId),
                                output = RoutedImageOutput(
                                    file = file,
                                    backendModel = formatBackendModelBadge(modelId),
                                    tierLabel = "$0.00 Free Cloud",
                                    usedSilentQuotaFallback = false,
                                    rawModelId = modelId
                                ),
                                error = null,
                                latencyMs = latencyMs
                            )
                        )
                        continue
                    }
                }
                val errMsg = item.optString("error").ifBlank { "Model $modelId returned no image." }
                outList.add(
                    ParallelImageComparisonResult(
                        modelId = modelId,
                        backendLabel = formatBackendModelBadge(modelId),
                        output = null,
                        error = errMsg,
                        latencyMs = latencyMs
                    )
                )
            }
            return outList
        }
    }

    private fun callCloudflareDirect(
        accountId: String,
        apiToken: String,
        modelId: String,
        blueprint: VisualBlueprint,
        aspect: LuminaAspectSpec,
        referenceImagePath: String?,
        seed: Int? = null
    ): ByteArray {
        val cfBase = directCloudflareBaseUrlOverride?.trim()?.trimEnd('/')
            ?: "https://api.cloudflare.com/client/v4"
        val url = "$cfBase/accounts/$accountId/ai/run/$modelId"
        val alignedW = alignMultipleOf16(aspect.width)
        val alignedH = alignMultipleOf16(aspect.height)
        val req = when {
            modelId.contains("flux-2-klein") -> buildFlux2KleinMultipartRequest(
                url = url,
                apiToken = apiToken,
                prompt = blueprint.masterPromptEn,
                width = alignedW,
                height = alignedH,
                guidance = 3.5f,
                seed = seed,
                referenceImageFile = referenceImagePath?.let { File(it) }?.takeIf { it.exists() && it.length() in 1..(4 * 1024 * 1024) }
            )
            modelId.contains("flux-2-dev") -> buildFlux2DevMultipartRequest(
                url = url,
                apiToken = apiToken,
                prompt = blueprint.masterPromptEn,
                width = alignedW,
                height = alignedH,
                steps = if (blueprint.recommendedSteps in 16..28) blueprint.recommendedSteps else FLUX_2_DEV_DEFAULT_STEPS,
                guidance = 4.0f,
                seed = seed,
                referenceImageFile = referenceImagePath?.let { File(it) }?.takeIf { it.exists() && it.length() in 1..(4 * 1024 * 1024) }
            )
            modelId == CF_LUCID_ORIGIN -> buildLucidOriginJsonRequest(
                url = url,
                apiToken = apiToken,
                prompt = blueprint.masterPromptEn,
                width = alignedW,
                height = alignedH,
                guidance = 4.5f,
                numSteps = (blueprint.recommendedSteps * 3).coerceIn(18, 28),
                seed = seed
            )
            modelId == CF_FLUX_SCHNELL -> buildFlux1SchnellJsonRequest(
                url = url,
                apiToken = apiToken,
                prompt = blueprint.masterPromptEn,
                steps = blueprint.recommendedSteps.coerceIn(4, 8)
            )
            else -> {
                val payload = JSONObject()
                    .put("prompt", blueprint.masterPromptEn)
                    .put("width", alignedW)
                    .put("height", alignedH)
                    .put("num_steps", (blueprint.recommendedSteps * 3).coerceIn(12, 24))
                if (modelId == CF_PHOENIX && blueprint.negativePrompt.isNotBlank()) {
                    payload.put("negative_prompt", blueprint.negativePrompt)
                }
                Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $apiToken")
                    .header("Content-Type", "application/json")
                    .post(payload.toString().toRequestBody(jsonMedia))
                    .build()
            }
        }

        httpClient.newCall(req).execute().use { resp ->
            val contentType = resp.header("Content-Type").orEmpty().lowercase()
            if (!resp.isSuccessful) {
                val bodyErr = resp.body?.string().orEmpty().take(360)
                val healAction = classifyCloudflareError(resp.code, bodyErr)
                throw CloudflareApiException(
                    httpCode = resp.code,
                    healAction = healAction,
                    message = "Cloudflare AI HTTP ${resp.code}: $bodyErr"
                )
            }
            val rawBytes = resp.body?.bytes() ?: error("Empty image stream.")
            return decodeAndValidateImageResponse(contentType, rawBytes)
        }
    }

    private fun reencodeReferenceImageCleanly(path: String): File? = runCatching {
        val original = File(path)
        if (!original.exists()) return null
        val bmp = BoundedBitmapDecoder.decodeBoundedFile(original, maxEdgePx = 1024) ?: return null
        val out = File(context.cacheDir, "cf_clean_ref_${System.nanoTime()}.png")
        BoundedBitmapDecoder.withRecycledBitmap(bmp) { safeBmp ->
            FileOutputStream(out).use { safeBmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
        }
        out
    }.getOrNull()

    private fun isQuotaOrFreeTierError(message: String): Boolean {
        val m = message.lowercase()
        return m.contains("429") ||
            m.contains("quota") ||
            m.contains("limit: 0") ||
            m.contains("free tier") ||
            m.contains("billing") ||
            m.contains("resource_exhausted") ||
            m.contains("404")
    }

    private fun writeImageBytes(bytes: ByteArray): File {
        val ext = detectImageExtension(bytes)
        val outFile = File(MediaExportHelper.imagesDir(context), "lumina_${UUID.randomUUID()}.$ext")
        FileOutputStream(outFile).use { it.write(bytes) }
        return outFile
    }

    companion object {
        const val GEMINI_MODELS_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"
        const val GEMINI_NANO_BANANA_3_MODEL = "gemini-nano-banana-3"
        const val GEMINI_PRO_IMAGE_MODEL = "gemini-3-pro-image"
        const val GEMINI_FLASH_IMAGE_MODEL = "gemini-3.1-flash-image"
        const val GEMINI_FLASH_LITE_IMAGE_MODEL = "gemini-3.1-flash-lite-image"
        const val GEMINI_25_FLASH_IMAGE_MODEL = "gemini-2.5-flash-image"
        const val GEMINI_TIER_LABEL = "Gemini API"
        const val FREE_FALLBACK_TIER_LABEL = "Free Zero-Key Fallback"
        const val FREE_FALLBACK_WARNING =
            "Free zero-key fallback used (rate-limited & watermarked). Sign in to Smart Gateway or add a free Cloudflare Workers AI token (or paid Gemini key) in Settings for HD watermark-free FLUX."
        const val MAX_IMAGE_PROMPT_CHARS = 1_800
        const val FLUX_2_DEV_DEFAULT_STEPS = 20
        const val CLOUDFLARE_NEURONS_EXHAUSTED_CODE = "CLOUDFLARE_NEURONS_EXHAUSTED"

        fun capAspectForFreeTier(
            aspect: LuminaAspectSpec,
            thinkingLevel: ThinkingLevelOption
        ): LuminaAspectSpec {
            val maxEdge = if (thinkingLevel == ThinkingLevelOption.HIGH ||
                thinkingLevel == ThinkingLevelOption.EXTREME_SUPER_POWERFUL
            ) {
                1280
            } else {
                1024
            }
            val currentMax = maxOf(aspect.width, aspect.height)
            if (currentMax <= maxEdge) {
                return aspect.copy(
                    width = alignMultipleOf16(aspect.width, maxDim = maxEdge),
                    height = alignMultipleOf16(aspect.height, maxDim = maxEdge)
                )
            }
            val scale = maxEdge.toFloat() / currentMax.coerceAtLeast(1).toFloat()
            val scaledW = alignMultipleOf16((aspect.width * scale).toInt(), maxDim = maxEdge)
            val scaledH = alignMultipleOf16((aspect.height * scale).toInt(), maxDim = maxEdge)
            return aspect.copy(width = scaledW, height = scaledH)
        }

        const val CF_FLUX_2_DEV = "@cf/black-forest-labs/flux-2-dev"
        const val CF_FLUX_KLEIN_9B = "@cf/black-forest-labs/flux-2-klein-9b"
        const val CF_FLUX_KLEIN = "@cf/black-forest-labs/flux-2-klein-4b"
        const val CF_LUCID_ORIGIN = "@cf/leonardo/lucid-origin"
        const val CF_PHOENIX = "@cf/leonardo/phoenix-1.0"
        const val CF_FLUX_SCHNELL = "@cf/black-forest-labs/flux-1-schnell"

        const val LUMINA_MODEL_AUTO = "auto_fusion"
        const val LUMINA_MODEL_PARALLEL_COMPARE = "parallel_comparison"
        const val GEMINI_BYOK_MODEL_SELECTION = "gemini_byok"

        val DEFAULT_PARALLEL_MODELS: List<String> = listOf(
            CF_FLUX_2_DEV,
            CF_FLUX_SCHNELL
        )

        val SELECTABLE_OPTIONS: List<LuminaBackendOption> = listOf(
            LuminaBackendOption(LUMINA_MODEL_AUTO, "Auto Fusion", "auto_fusion"),
            LuminaBackendOption(LUMINA_MODEL_PARALLEL_COMPARE, "Compare 2x", "compare_4x"),
            LuminaBackendOption(CF_FLUX_2_DEV, "FLUX.2-Dev", "flux_2_dev"),
            LuminaBackendOption(CF_FLUX_KLEIN_9B, "FLUX.2-Klein-9B", "flux_2_klein_9b"),
            LuminaBackendOption(CF_FLUX_KLEIN, "FLUX.2-Klein-4B", "flux_2_klein_4b"),
            LuminaBackendOption(CF_LUCID_ORIGIN, "Lucid Origin", "lucid_origin"),
            LuminaBackendOption(CF_PHOENIX, "Phoenix 1.0", "phoenix_1_0"),
            LuminaBackendOption(CF_FLUX_SCHNELL, "FLUX.1-Schnell", "flux_1_schnell"),
            LuminaBackendOption(GEMINI_BYOK_MODEL_SELECTION, "Gemini (BYOK)", "gemini_byok")
        )

        fun displayOptionLabel(modelId: String): String =
            SELECTABLE_OPTIONS.firstOrNull { it.id == modelId }?.displayLabel ?: friendlyBackendName(modelId)

        fun formatBackendModelBadge(modelId: String): String {
            val clean = modelId.trim()
            if (clean.startsWith("@cf/") || clean.startsWith("gemini-")) {
                return "${friendlyBackendName(clean)} ($clean)"
            }
            return friendlyBackendName(clean)
        }

        fun detectImageExtension(bytes: ByteArray): String {
            if (bytes.size >= 4 &&
                bytes[0] == 0x89.toByte() &&
                bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() &&
                bytes[3] == 0x47.toByte()
            ) {
                return "png"
            }
            if (bytes.size >= 3 &&
                bytes[0] == 0xFF.toByte() &&
                bytes[1] == 0xD8.toByte() &&
                bytes[2] == 0xFF.toByte()
            ) {
                return "jpg"
            }
            if (bytes.size >= 12 &&
                bytes[0] == 'R'.code.toByte() &&
                bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() &&
                bytes[3] == 'F'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() &&
                bytes[9] == 'E'.code.toByte() &&
                bytes[10] == 'B'.code.toByte() &&
                bytes[11] == 'P'.code.toByte()
            ) {
                return "webp"
            }
            return "png"
        }

        fun geminiModelChainFor(thinkingLevel: ThinkingLevelOption): List<String> =
            when (thinkingLevel) {
                ThinkingLevelOption.HIGH,
                ThinkingLevelOption.EXTREME_SUPER_POWERFUL -> listOf(
                    GEMINI_PRO_IMAGE_MODEL,
                    GEMINI_FLASH_IMAGE_MODEL,
                    GEMINI_FLASH_LITE_IMAGE_MODEL,
                    GEMINI_25_FLASH_IMAGE_MODEL
                )
                ThinkingLevelOption.NORMAL,
                ThinkingLevelOption.AUTO_3_GEAR,
                ThinkingLevelOption.THINKING -> listOf(
                    GEMINI_FLASH_IMAGE_MODEL,
                    GEMINI_FLASH_LITE_IMAGE_MODEL,
                    GEMINI_25_FLASH_IMAGE_MODEL
                )
            }

        /**
         * Parses inline image bytes from a Gemini `:generateContent` JSON response
         * (`candidates[0].content.parts[]` `inlineData.data` or `inline_data.data`).
         */
        fun extractGeminiGenerateContentImageBytes(rawJson: String): ByteArray {
            val json = JSONObject(rawJson)
            val b64 = extractBase64Image(json)
            if (b64.isBlank()) {
                error("Gemini Image response did not contain inline image bytes.")
            }
            return Base64.decode(b64, Base64.DEFAULT)
        }

        internal fun extractBase64Image(json: JSONObject): String {
            val candidates = json.optJSONArray("candidates")
            if (candidates != null) {
                for (i in 0 until candidates.length()) {
                    val parts = candidates.optJSONObject(i)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts") ?: continue
                    for (j in 0 until parts.length()) {
                        val part = parts.optJSONObject(j) ?: continue
                        val inlineData = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data")
                        val data = inlineData?.optString("data").orEmpty()
                        if (data.isNotBlank()) return data
                    }
                }
            }
            val direct = json.optJSONObject("output_image")?.optString("data").orEmpty()
            if (direct.isNotBlank()) return direct
            return ""
        }

        /**
         * Trims generic trailing quality fluff before cutting user subject tokens, preserving up to [maxChars].
         */
        fun compressPromptPreservingSubject(prompt: String, maxChars: Int = MAX_IMAGE_PROMPT_CHARS): String {
            var cleaned = prompt.trim().replace(Regex("\\s+"), " ")
            if (cleaned.length <= maxChars) return cleaned
            val fluffPatterns = listOf(
                Regex(",?\\s*ultra[- ]?detailed\\s*(?:masterpiece|8k|4k|hdr)?", RegexOption.IGNORE_CASE),
                Regex(",?\\s*physically[- ]?based surface textures", RegexOption.IGNORE_CASE),
                Regex(",?\\s*clean artistic studio composition", RegexOption.IGNORE_CASE),
                Regex(",?\\s*family[- ]?friendly editorial lighting", RegexOption.IGNORE_CASE),
                Regex(",?\\s*natural color harmony", RegexOption.IGNORE_CASE),
                Regex(",?\\s*accurate anatomy", RegexOption.IGNORE_CASE),
                Regex(",?\\s*clean framing\\.?$", RegexOption.IGNORE_CASE)
            )
            for (rx in fluffPatterns) {
                if (cleaned.length <= maxChars) break
                cleaned = rx.replace(cleaned, "").trim().trimEnd(',')
            }
            return cleaned.take(maxChars)
        }

        fun buildPollinationsUrl(
            prompt: String,
            aspect: LuminaAspectSpec,
            apiKey: String? = null,
            seed: Int? = null
        ): String {
            val cleanPrompt = compressPromptPreservingSubject(prompt, MAX_IMAGE_PROMPT_CHARS)
            val encoded = java.net.URLEncoder.encode(cleanPrompt, "UTF-8").replace("+", "%20")
            val w = alignMultipleOf16(aspect.width.coerceAtMost(1280))
            val h = alignMultipleOf16(aspect.height.coerceAtMost(1280))
            val resolvedSeed = (seed ?: ((cleanPrompt.hashCode() xor System.nanoTime().toInt()) and 0x7FFFFFFF)).let {
                if (it <= 0) 1 else it
            }
            return if (!apiKey.isNullOrBlank()) {
                "https://gen.pollinations.ai/image/$encoded?model=flux&width=$w&height=$h&nologo=true&enhance=false&seed=$resolvedSeed"
            } else {
                "https://image.pollinations.ai/prompt/$encoded?width=$w&height=$h&model=flux&nologo=true&enhance=false&seed=$resolvedSeed"
            }
        }

        fun alignMultipleOf16(dimension: Int, minDim: Int = 256, maxDim: Int = 1920): Int {
            val clamped = dimension.coerceIn(minDim, maxDim)
            val rounded = ((clamped + 8) / 16) * 16
            return rounded.coerceIn(minDim, maxDim)
        }

        fun classifyCloudflareError(httpCode: Int, responseBody: String): CloudflareHealAction {
            val body = responseBody.lowercase()
            return when {
                body.contains("3036") || body.contains("daily free allocation") || body.contains("neurons") ->
                    CloudflareHealAction.ABORT_DAILY_NEURONS_3036
                body.contains("3030") || body.contains("flagged") || body.contains("moderation") ->
                    CloudflareHealAction.REPHRASE_MODERATED_3030
                body.contains("3040") || body.contains("capacity") ->
                    CloudflareHealAction.BACKOFF_CAPACITY_3040
                body.contains("5004") || body.contains("invalid base64") ->
                    CloudflareHealAction.REENCODE_INPUT_5004
                body.contains("5035") || (httpCode == 403 && body.contains("paid")) ->
                    CloudflareHealAction.SKIP_PAID_ONLY_5035
                else -> CloudflareHealAction.SWITCH_NEXT_MODEL
            }
        }

        fun sanitizeBenignPrompt(prompt: String): String =
            prompt
                .replace(Regex("\\b(blood|gore|violent|weapon|gun|nude|nsfw|explode|explosion|kill)\\b", RegexOption.IGNORE_CASE), "dramatic")
                .replace(Regex("\\s+"), " ")
                .trim()
                .let { "$it, clean artistic studio composition, family-friendly editorial lighting" }

        /**
         * Dual-format Cloudflare/image decoder: handles both `application/json` base64 payloads
         * (`result.image` or `image`) AND raw `image/png`, `image/jpeg`, `image/webp`, or
         * `application/octet-stream` binary bytes, validating decoded dimensions with
         * `BitmapFactory.Options(inJustDecodeBounds = true)`.
         */
        fun decodeAndValidateImageResponse(
            contentType: String,
            rawBytes: ByteArray,
            skipBoundsCheckForUnitTest: Boolean = false
        ): ByteArray {
            if (rawBytes.isEmpty()) error("Image response returned 0 bytes.")
            val ct = contentType.lowercase()
            val imageBytes = if (ct.contains("json") || rawBytes.firstOrNull() == '{'.code.toByte()) {
                val json = JSONObject(String(rawBytes, Charsets.UTF_8))
                val b64 = json.optJSONObject("result")?.optString("image").orEmpty()
                    .ifBlank { json.optString("image") }
                if (b64.isBlank()) error("JSON image response missing base64 image field.")
                Base64.decode(b64, Base64.DEFAULT)
            } else {
                rawBytes
            }
            if (imageBytes.isEmpty()) error("Decoded image bytes are empty.")
            if (!skipBoundsCheckForUnitTest) {
                val opts = BoundedBitmapDecoder.readBounds(imageBytes)
                if (opts.outWidth <= 0 || opts.outHeight <= 0) {
                    error("Corrupted or invalid image bytes (dimensions ${opts.outWidth}x${opts.outHeight}).")
                }
            }
            return imageBytes
        }

        /**
         * Builds the strict Cloudflare Workers AI `multipart/form-data` request required by
         * `@cf/black-forest-labs/flux-2-klein-4b` and `@cf/black-forest-labs/flux-2-klein-9b`.
         * Intentionally omits `steps` / `num_steps`, clamps dimensions divisible by 16, and sends zero JSON body.
         */
        fun buildFlux2KleinMultipartRequest(
            url: String,
            apiToken: String,
            prompt: String,
            width: Int,
            height: Int,
            guidance: Float = 3.5f,
            seed: Int? = null,
            referenceImageFile: File? = null
        ): Request {
            val builder = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("prompt", prompt)
                .addFormDataPart("width", alignMultipleOf16(width).toString())
                .addFormDataPart("height", alignMultipleOf16(height).toString())
                .addFormDataPart("guidance", guidance.coerceIn(1f, 15f).toString())
            if (seed != null) {
                builder.addFormDataPart("seed", seed.toString())
            }
            if (referenceImageFile != null && referenceImageFile.exists()) {
                builder.addFormDataPart(
                    "input_image_0",
                    referenceImageFile.name,
                    referenceImageFile.asRequestBody("image/png".toMediaType())
                )
            }
            return Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $apiToken")
                .post(builder.build())
                .build()
        }

        /**
         * Builds the `multipart/form-data` request for `@cf/black-forest-labs/flux-2-dev`
         * (maximum-detail 2026 flagship used on High / Extreme Thinking).
         */
        fun buildFlux2DevMultipartRequest(
            url: String,
            apiToken: String,
            prompt: String,
            width: Int,
            height: Int,
            steps: Int = FLUX_2_DEV_DEFAULT_STEPS,
            guidance: Float = 4.0f,
            seed: Int? = null,
            referenceImageFile: File? = null
        ): Request {
            val builder = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("prompt", prompt)
                .addFormDataPart("width", alignMultipleOf16(width).toString())
                .addFormDataPart("height", alignMultipleOf16(height).toString())
                .addFormDataPart("steps", steps.coerceIn(1, 28).toString())
                .addFormDataPart("guidance", guidance.coerceIn(1f, 15f).toString())
            if (seed != null) {
                builder.addFormDataPart("seed", seed.toString())
            }
            if (referenceImageFile != null && referenceImageFile.exists()) {
                builder.addFormDataPart(
                    "input_image_0",
                    referenceImageFile.name,
                    referenceImageFile.asRequestBody("image/png".toMediaType())
                )
            }
            return Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $apiToken")
                .post(builder.build())
                .build()
        }

        /**
         * Builds the JSON request for `@cf/leonardo/lucid-origin` (Anime / Stylized Art Engine).
         */
        fun buildLucidOriginJsonRequest(
            url: String,
            apiToken: String,
            prompt: String,
            width: Int,
            height: Int,
            guidance: Float = 4.5f,
            numSteps: Int = 16,
            seed: Int? = null
        ): Request {
            val json = JSONObject()
                .put("prompt", prompt)
                .put("width", alignMultipleOf16(width))
                .put("height", alignMultipleOf16(height))
                .put("guidance", guidance.coerceIn(1f, 15f).toDouble())
                .put("num_steps", numSteps.coerceIn(8, 30))
            if (seed != null) {
                json.put("seed", seed)
            }
            return Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $apiToken")
                .header("Content-Type", "application/json")
                .post(json.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
        }

        /**
         * Builds the JSON request for `@cf/black-forest-labs/flux-1-schnell`.
         * Strictly sends ONLY `prompt` and `steps` (never sends `seed`, which causes HTTP 400).
         */
        fun buildFlux1SchnellJsonRequest(
            url: String,
            apiToken: String,
            prompt: String,
            steps: Int = 4
        ): Request {
            val json = JSONObject()
                .put("prompt", prompt)
                .put("steps", steps.coerceIn(1, 8))
            return Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $apiToken")
                .header("Content-Type", "application/json")
                .post(json.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
        }

        fun friendlyBackendName(modelId: String): String = when {
            modelId.contains("gemini-3-pro-image") -> "Nano Banana Pro"
            modelId.contains("gemini-3.1-flash-lite-image") -> "Nano Banana Lite"
            modelId.contains("gemini-3.1-flash-image") -> "Nano Banana 2"
            modelId.contains("gemini-2.5-flash-image") -> "Gemini Flash Image"
            modelId.contains("nano-banana-3") -> "Nano Banana 3"
            modelId.contains("nano-banana-2.1") -> "Nano Banana 2.1"
            modelId.contains("flux-2-dev") -> "FLUX.2-Dev Flagship"
            modelId.contains("flux-1-schnell") -> "FLUX.1-Schnell"
            modelId.contains("flux-2-klein-9b") -> "FLUX.2-Klein-9B"
            modelId.contains("flux-2-klein") -> "FLUX.2-Klein-4B"
            modelId.contains("phoenix") -> "Leonardo Phoenix 1.0"
            modelId.contains("lucid-origin") -> "Leonardo Lucid Origin"
            else -> modelId.substringAfterLast('/')
        }
    }
}

enum class CloudflareHealAction {
    REPHRASE_MODERATED_3030,
    ABORT_DAILY_NEURONS_3036,
    BACKOFF_CAPACITY_3040,
    REENCODE_INPUT_5004,
    SKIP_PAID_ONLY_5035,
    SWITCH_NEXT_MODEL
}

class CloudflareApiException(
    val httpCode: Int,
    val healAction: CloudflareHealAction,
    override val message: String
) : RuntimeException(message)
