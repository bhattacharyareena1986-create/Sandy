package com.example.multimodal.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Base64
import com.example.BuildConfig
import com.example.fusion.CarbonThinkingTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Android Gateway client repository for Carbon Fusion Image Intelligence endpoints:
 *  - GET  /v1/image/providers
 *  - POST /v1/image/plan
 *  - POST /v1/image/generate
 *  - POST /v1/image/edit
 *  - POST /v1/image/evaluate
 * Also provides local Android Canvas crisp typography fallback overlay when non-Latin text drifts.
 */
class CarbonImageRepository(
    private val context: Context,
    private val gatewayBaseUrlProvider: () -> String,
    private val authCredentialProvider: suspend (forceRefresh: Boolean) -> String?,
    val projectStore: CarbonImageProjectStore,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .build()
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val _providersFlow = MutableStateFlow<CarbonImageProvidersSnapshot?>(null)
    val providersFlow: StateFlow<CarbonImageProvidersSnapshot?> = _providersFlow.asStateFlow()

    suspend fun fetchProviders(): Result<CarbonImageProvidersSnapshot> = withContext(Dispatchers.IO) {
        runCatching {
            val raw = executeAuthedRequest(method = "GET", path = "/v1/image/providers", body = null)
            CarbonImageProvidersSnapshot.fromJson(JSONObject(raw)).also {
                _providersFlow.value = it
            }
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun fetchQuota(): Result<com.sandyos.studio.core.NeuronBudgetSnapshot> = withContext(Dispatchers.IO) {
        runCatching {
            val raw = executeAuthedRequest(method = "GET", path = "/v1/quota", body = null)
            com.sandyos.studio.core.CloudflareNeuronBudgetGuard.syncFromQuotaJson(context, JSONObject(raw))
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun planImage(
        prompt: String,
        thinkingMode: VisualThinkingMode,
        routingMode: CarbonImageRoutingMode,
        aspectRatio: String,
        resolution: String,
        outputFormat: String,
        background: String,
        numberOfImages: Int,
        exactText: String? = null,
        references: List<CarbonImageReference> = emptyList(),
        thinkingTier: CarbonThinkingTier? = null
    ): Result<CarbonImagePlanResult> = withContext(Dispatchers.IO) {
        runCatching {
            val resolvedTier = thinkingTier ?: CarbonThinkingTier.fromLegacyVisualMode(thinkingMode)
            val payload = JSONObject().apply {
                put("prompt", prompt)
                put("thinking_mode", thinkingMode.wireName)
                put("thinking_tier", resolvedTier.wireId)
                put("routing_mode", routingMode.wireName)
                put("aspect_ratio", aspectRatio)
                put("resolution", resolution)
                put("output_format", outputFormat)
                put("background", background)
                put("number_of_images", numberOfImages.coerceIn(1, 10))
                if (!exactText.isNullOrBlank()) put("exact_text", exactText)
                if (references.isNotEmpty()) {
                    put("references", JSONArray().apply { references.forEach { put(it.toRequestJson()) } })
                }
            }
            val raw = executeAuthedRequest(method = "POST", path = "/v1/image/plan", body = payload)
            val root = JSONObject(raw)
            val bp = CarbonImageBlueprint.fromJson(root.getJSONObject("blueprint"))
            val costArr = root.optJSONArray("cost_matrix") ?: JSONArray()
            val costs = buildList {
                for (i in 0 until costArr.length()) {
                    costArr.optJSONObject(i)?.let { add(CarbonImageCostEstimate.fromJson(it)) }
                }
            }
            val rankedArr = root.optJSONArray("ranked_providers") ?: JSONArray()
            val warnings = mutableListOf<String>()
            val topRec = root.optString("recommended_provider").ifBlank { null }
            for (i in 0 until rankedArr.length()) {
                val r = rankedArr.optJSONObject(i) ?: continue
                if (r.optString("provider") == topRec || routingMode.wireName.contains(r.optString("provider"))) {
                    warnings.addAll(r.optJSONArray("requirement_warnings").toStrings())
                    break
                }
            }
            CarbonImagePlanResult(
                tier0FreeAvailable = root.optBoolean("tier_0_free_available", true),
                recommendedProvider = topRec,
                blueprint = bp,
                costMatrix = costs,
                requirementWarnings = warnings.distinct(),
                zeroSpendNotice = root.optString("zero_spend_notice")
            )
        }.onFailure { if (it is CancellationException) throw it }
    }

    /**
     * Stage 1 — Unified Parallel Dual-Depth Visual Brain (Fast L1-L2 || Deep L5-L7 Omni-Fusion):
     * Branch A builds immediate low-latency structural framing, subject anchor, and typography rules.
     * Branch B queries the Smart Gateway in parallel for deep L5-L7 director lighting, lens physics, and micro-texture.
     * If Branch B times out or fails, Branch A seamlessly drives Stage 2 with zero user-facing failure.
     */
    suspend fun planImageParallelFusion(
        prompt: String,
        routingMode: CarbonImageRoutingMode,
        aspectRatio: String,
        resolution: String,
        outputFormat: String,
        background: String,
        numberOfImages: Int,
        exactText: String? = null,
        references: List<CarbonImageReference> = emptyList(),
        deepTimeoutMs: Long = 12_000L
    ): CarbonImageDualFusionPlan = withContext(Dispatchers.IO) {
        val autoDeepTier = CarbonThinkingTier.resolveAutoTier(
            prompt = prompt,
            hasReferences = references.isNotEmpty(),
            exactText = exactText
        ).let { if (it.ordinal < CarbonThinkingTier.L5_MAXIMUM_THINK.ordinal) CarbonThinkingTier.L5_MAXIMUM_THINK else it }

        supervisorScope {
            val fastDeferred = async {
                val t0 = System.currentTimeMillis()
                val fast = buildFastLocalPlan(
                    prompt = prompt,
                    aspectRatio = aspectRatio,
                    resolution = resolution,
                    outputFormat = outputFormat,
                    background = background,
                    exactText = exactText,
                    references = references
                )
                fast to (System.currentTimeMillis() - t0).coerceAtLeast(1L)
            }
            val deepDeferred = async {
                val t0 = System.currentTimeMillis()
                val deep = try {
                    withTimeoutOrNull(deepTimeoutMs) {
                        planImage(
                            prompt = prompt,
                            thinkingMode = autoDeepTier.toLegacyVisualMode(),
                            routingMode = routingMode,
                            aspectRatio = aspectRatio,
                            resolution = resolution,
                            outputFormat = outputFormat,
                            background = background,
                            numberOfImages = numberOfImages,
                            exactText = exactText,
                            references = references,
                            thinkingTier = autoDeepTier
                        ).getOrNull()
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                deep to (System.currentTimeMillis() - t0).coerceAtLeast(1L)
            }

            val (fastPlan, fastMs) = fastDeferred.await()
            val (deepPlan, deepMs) = deepDeferred.await()
            val merged = if (deepPlan != null) {
                fuseVisualPlans(fastPlan, deepPlan, autoDeepTier)
            } else {
                fastPlan
            }
            CarbonImageDualFusionPlan(
                fastPlan = fastPlan,
                deepPlan = deepPlan,
                mergedPlan = merged,
                usedDeepFallback = deepPlan == null,
                fastLatencyMs = fastMs,
                deepLatencyMs = deepMs,
                fusedBrainLabel = if (deepPlan != null) {
                    "Dual Brain (L1–L2 Fast + ${autoDeepTier.code} Deep)"
                } else {
                    "Fast Brain Fallback (L1–L2 Local)"
                }
            )
        }
    }

    internal fun buildFastLocalPlan(
        prompt: String,
        aspectRatio: String,
        resolution: String,
        outputFormat: String,
        background: String,
        exactText: String? = null,
        references: List<CarbonImageReference> = emptyList()
    ): CarbonImagePlanResult {
        val clean = prompt.trim()
        val lower = clean.lowercase()
        val styleDir = when {
            listOf("anime", "manga", "sakuga").any { it in lower } -> "Crisp stylized anime feature illustration"
            listOf("3d", "pixar", "unreal").any { it in lower } -> "Polished 3D animated studio render"
            listOf("logo", "icon", "vector", "svg").any { it in lower } || outputFormat.equals("svg", ignoreCase = true) ->
                "Clean minimalist geometric vector mark"
            else -> "Photorealistic cinematic framing with balanced depth"
        }
        val enrichedPrompt = buildString {
            append(clean)
            if (!exactText.isNullOrBlank()) append(", crisp exact text \"${exactText.trim()}\"")
            if (background.equals("transparent", ignoreCase = true)) {
                append(", isolated centered subject on clean neutral cutout background")
            }
            append(", $aspectRatio framing, $resolution detail")
        }
        val trace = com.example.fusion.CarbonThinkingTrace.buildLocalDeterministic(
            tier = CarbonThinkingTier.L2_HIGH_THINK,
            domain = "image",
            promptSummary = clean,
            hasReferences = references.isNotEmpty()
        )
        val bp = CarbonImageBlueprint(
            thinkingMode = VisualThinkingMode.HIGH_VISUAL,
            detectedLanguage = if (clean.any { it.code > 127 }) "Multilingual" else "English",
            intent = if (!exactText.isNullOrBlank()) "poster_thumbnail" else "cinematic_still",
            title = clean.take(48).ifBlank { "Lumina Visual" },
            styleDirection = styleDir,
            cameraFraming = "$aspectRatio balanced rule-of-thirds anchor",
            directorPlan = "Fast L1–L2 structural lock: crisp subject, aspect ($aspectRatio), typography & cutout cues.",
            lightingRig = "Natural directional key light with subtle rim separation",
            materials = listOf("crisp subject edges", "authentic surface micro-detail"),
            negativeSpaceZones = if (!exactText.isNullOrBlank()) listOf("top clean title zone") else emptyList(),
            exactTypographyTexts = exactText?.takeIf { it.isNotBlank() }?.let { listOf(it.trim()) } ?: emptyList(),
            nonLatinTypographyDetected = exactText.orEmpty().any { it.code > 127 },
            masterPromptEn = enrichedPrompt,
            negativePrompt = VisualPromptArchitect.DEFAULT_NEGATIVE_PROMPT,
            qualityRubric = listOf("subject clarity", "aspect integrity", "clean lighting"),
            thinkEngineUsed = "Lumina Fast L1-L2 Local Brain",
            rawJson = "",
            thinkingTier = CarbonThinkingTier.L2_HIGH_THINK,
            thinkingTrace = trace
        )
        return CarbonImagePlanResult(
            tier0FreeAvailable = true,
            recommendedProvider = "cloudflare_flux",
            blueprint = bp,
            costMatrix = listOf(
                CarbonImageCostEstimate(
                    provider = "cloudflare_flux",
                    modelId = ImageProviderRouter.CF_FLUX_SCHNELL,
                    tier = "tier_0_free",
                    resolution = resolution,
                    imageCount = 1,
                    unitCostUsd = 0.0,
                    estimatedCostUsd = 0.0,
                    billingNotes = "$0.00 Cloudflare Workers AI Free Tier"
                )
            ),
            requirementWarnings = emptyList(),
            zeroSpendNotice = "Unified Parallel Free Mode ($0.00 • L1–L2 fast structural pass)."
        )
    }

    internal fun fuseVisualPlans(
        fast: CarbonImagePlanResult,
        deep: CarbonImagePlanResult,
        deepTier: CarbonThinkingTier
    ): CarbonImagePlanResult {
        val fb = fast.blueprint
        val db = deep.blueprint
        val mergedMasterPrompt = buildString {
            val base = db.masterPromptEn.trim().ifBlank { fb.masterPromptEn.trim() }
            append(base)
            fb.exactTypographyTexts.forEach { txt ->
                if (!base.contains(txt, ignoreCase = true)) {
                    append(", exact text \"$txt\"")
                }
            }
        }
        val mergedBlueprint = db.copy(
            title = db.title.ifBlank { fb.title },
            styleDirection = db.styleDirection.ifBlank { fb.styleDirection },
            cameraFraming = db.cameraFraming.ifBlank { fb.cameraFraming },
            lightingRig = db.lightingRig.ifBlank { fb.lightingRig },
            materials = (db.materials + fb.materials).distinct(),
            negativeSpaceZones = (db.negativeSpaceZones + fb.negativeSpaceZones).distinct(),
            exactTypographyTexts = (fb.exactTypographyTexts + db.exactTypographyTexts).distinct(),
            nonLatinTypographyDetected = fb.nonLatinTypographyDetected || db.nonLatinTypographyDetected,
            masterPromptEn = mergedMasterPrompt,
            negativePrompt = db.negativePrompt.ifBlank { fb.negativePrompt },
            qualityRubric = (db.qualityRubric + fb.qualityRubric).distinct(),
            directorPlan = "${fb.directorPlan} | ${db.directorPlan}".take(320),
            thinkEngineUsed = "Dual-Depth Fusion (L1-L2 + ${deepTier.code})",
            thinkingTier = deepTier
        )
        return deep.copy(
            blueprint = mergedBlueprint,
            requirementWarnings = (deep.requirementWarnings + fast.requirementWarnings).distinct()
        )
    }

    suspend fun generateImage(
        prompt: String,
        thinkingMode: VisualThinkingMode,
        routingMode: CarbonImageRoutingMode,
        aspectRatio: String,
        resolution: String,
        outputFormat: String,
        background: String,
        numberOfImages: Int,
        complexity: String = "medium",
        quality: String = "high",
        exactText: String? = null,
        references: List<CarbonImageReference> = emptyList(),
        blueprintRawJson: String? = null,
        confirmPaidRender: Boolean = false,
        maxApprovedCostUsd: Double? = null,
        thinkingTier: CarbonThinkingTier? = null,
        thinkingLevel: String? = null,
        brandHexColors: List<String> = emptyList(),
        structuredPrompt: StructuredPromptSpec? = null,
        proTuning: ProTuningConfig? = null
    ): Result<CarbonImageGenerateResult> = withContext(Dispatchers.IO) {
        runCatching {
            val resolvedTier = thinkingTier ?: CarbonThinkingTier.fromLegacyVisualMode(thinkingMode)
            val resolvedLevel = thinkingLevel ?: when {
                resolvedTier.ordinal >= CarbonThinkingTier.L3_CRITICAL_THINK.ordinal -> "high"
                resolvedTier == CarbonThinkingTier.L2_HIGH_THINK -> "medium"
                else -> "minimal"
            }
            val effectiveRouting = if (
                routingMode == CarbonImageRoutingMode.AUTO &&
                resolvedLevel == "high"
            ) {
                CarbonImageRoutingMode.CF_FLUX2_KLEIN_9B
            } else {
                routingMode
            }
            val isFluxRoute = effectiveRouting in setOf(
                CarbonImageRoutingMode.AUTO,
                CarbonImageRoutingMode.CF_FLUX_SCHNELL,
                CarbonImageRoutingMode.CF_FLUX2_KLEIN,
                CarbonImageRoutingMode.CF_FLUX2_KLEIN_9B,
                CarbonImageRoutingMode.CF_FLUX2_DEV,
                CarbonImageRoutingMode.FLUX_3_1
            )
            val payload = JSONObject().apply {
                put("prompt", prompt)
                put("thinking_mode", thinkingMode.wireName)
                put("thinking_tier", resolvedTier.wireId)
                put("thinking_level", resolvedLevel)
                put("routing_mode", effectiveRouting.wireName)
                put("aspect_ratio", aspectRatio)
                put("resolution", resolution)
                put("output_format", outputFormat)
                put("background", background)
                put("number_of_images", numberOfImages.coerceIn(1, 10))
                put("complexity", complexity)
                put("quality", quality)
                if (!exactText.isNullOrBlank()) put("exact_text", exactText)
                if (confirmPaidRender) put("confirmPaidRender", true)
                if (maxApprovedCostUsd != null) put("maxApprovedCostUsd", maxApprovedCostUsd)
                if (brandHexColors.isNotEmpty()) {
                    put("brand_hex_colors", JSONArray(brandHexColors.filter { it.startsWith("#") }.take(3)))
                }
                if (structuredPrompt != null && !structuredPrompt.isEmpty) {
                    put("structured_prompt", structuredPrompt.toRequestJson())
                }
                if (proTuning != null) {
                    proTuning.seed?.let { put("seed", it) }
                    put("steps", proTuning.steps)
                    put("guidance", proTuning.guidance.toDouble())
                    put("strength", proTuning.strength.toDouble())
                    // IMG-13: Omit negative_prompt automatically on FLUX models
                    if (!isFluxRoute && proTuning.negativePrompt.isNotBlank()) {
                        put("negative_prompt", proTuning.negativePrompt.trim())
                    }
                }
                if (references.isNotEmpty()) {
                    put("references", JSONArray().apply { references.take(10).forEach { put(it.toRequestJson()) } })
                }
                if (!blueprintRawJson.isNullOrBlank()) {
                    runCatching { JSONObject(blueprintRawJson) }.getOrNull()?.let { put("blueprint", it) }
                }
            }
            val raw = executeAuthedRequest(method = "POST", path = "/v1/image/generate", body = payload)
            parseAndSaveArtifacts(JSONObject(raw))
        }.onFailure { if (it is CancellationException) throw it }
    }

    /**
     * Stage 2 — Parallel Multi-Engine Free Render Pool via Gateway `/v1/images/multi`
     * (Fast FLUX.1-Schnell || High-Fidelity FLUX.2-Dev/Klein/Lucid).
     * Automatically scores returned candidates, promotes the winner, and preserves secondary renders.
     */
    suspend fun generateFreeSuperMixParallel(
        prompt: String,
        blueprint: CarbonImageBlueprint?,
        aspectRatio: String,
        resolution: String,
        outputFormat: String,
        background: String,
        exactText: String? = null,
        references: List<CarbonImageReference> = emptyList(),
        styleHint: String? = null,
        timeoutMs: Long = 45_000L
    ): Result<CarbonImageGenerateResult> = withContext(Dispatchers.IO) {
        runCatching {
            val baseUrl = gatewayBaseUrlProvider().trim().trimEnd('/')
            val token = authCredentialProvider(false)
            if (baseUrl.isEmpty() || token.isNullOrBlank()) {
                throw IllegalStateException("Smart Gateway credentials unavailable for parallel multi-engine image pool.")
            }
            val aspect = LuminaAspectSpec.fromLabel(aspectRatio)
            val alignedW = ImageProviderRouter.alignMultipleOf16(aspect.width.coerceAtMost(1280))
            val alignedH = ImageProviderRouter.alignMultipleOf16(aspect.height.coerceAtMost(1280))
            val lower = "${prompt} ${styleHint.orEmpty()}".lowercase()
            val highFidelityModel = when {
                listOf("anime", "manga", "cyberpunk", "vfx", "fantasy").any { it in lower } -> ImageProviderRouter.CF_LUCID_ORIGIN
                resolution == "2K" || resolution == "4K" -> ImageProviderRouter.CF_FLUX_2_DEV
                else -> ImageProviderRouter.CF_FLUX_2_DEV
            }
            val parallelModels = listOf(ImageProviderRouter.CF_FLUX_SCHNELL, highFidelityModel).distinct()
            val masterPrompt = buildString {
                append((blueprint?.masterPromptEn?.takeIf { it.isNotBlank() } ?: prompt.trim()))
                if (!exactText.isNullOrBlank() && !contains(exactText.trim(), ignoreCase = true)) {
                    append(", exact crisp text \"${exactText.trim()}\"")
                }
                if (background.equals("transparent", ignoreCase = true)) {
                    append(", isolated centered subject on clean solid neutral background")
                }
            }
            val payload = JSONObject().apply {
                put("prompt", masterPrompt)
                put("negative_prompt", blueprint?.negativePrompt?.ifBlank { VisualPromptArchitect.DEFAULT_NEGATIVE_PROMPT } ?: VisualPromptArchitect.DEFAULT_NEGATIVE_PROMPT)
                put("models", JSONArray(parallelModels))
                put("width", alignedW)
                put("height", alignedH)
                put("steps", if (highFidelityModel == ImageProviderRouter.CF_FLUX_2_DEV) ImageProviderRouter.FLUX_2_DEV_DEFAULT_STEPS else 18)
                val firstRefB64 = references.firstOrNull { !it.dataBase64.isNullOrBlank() }?.dataBase64
                if (!firstRefB64.isNullOrBlank()) {
                    put("image", firstRefB64)
                }
            }

            val raw = withTimeoutOrNull(timeoutMs) {
                executeAuthedRequest(method = "POST", path = "/v1/images/multi", body = payload)
            } ?: throw IllegalStateException("Parallel multi-engine pool timed out after ${timeoutMs / 1000}s.")

            val root = JSONObject(raw)
            val arr = root.optJSONArray("results") ?: JSONArray()
            val rootArtifacts = root.optJSONArray("artifacts") ?: JSONArray()
            val candidates = mutableListOf<Pair<CarbonImageSavedArtifact, SuperMixRenderCandidate>>()
            val ts = System.currentTimeMillis()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val isOk = item.optBoolean("ok", false) || item.optString("status").equals("ok", ignoreCase = true)
                var b64 = item.optString("b64_json").trim()
                if (b64.isBlank()) {
                    val artIdx = item.optInt("artifact_index", -1)
                    if (artIdx in 0 until rootArtifacts.length()) {
                        b64 = rootArtifacts.optJSONObject(artIdx)?.optString("b64_json")?.trim().orEmpty()
                    }
                }
                if (!isOk || b64.isBlank()) continue
                val bytes = runCatching { Base64.decode(b64.substringAfter("base64,", b64), Base64.DEFAULT) }.getOrNull() ?: continue
                if (bytes.isEmpty()) continue
                val modelId = item.optString("model")
                    .ifBlank { item.optString("model_id") }
                    .ifBlank { parallelModels.getOrElse(i) { ImageProviderRouter.CF_FLUX_SCHNELL } }
                val latency = item.optLong("latency_ms", 1L).coerceAtLeast(1L)
                val ext = ImageProviderRouter.detectImageExtension(bytes)
                val outFile = File(projectStore.assetsDir(), "carbon_sm_${ts}_${i}_${UUID.randomUUID().toString().take(6)}.$ext")
                outFile.writeBytes(bytes)
                val bounds = BoundedBitmapDecoder.readBounds(outFile)
                val w = if (bounds.outWidth > 0) bounds.outWidth else alignedW
                val h = if (bounds.outHeight > 0) bounds.outHeight else alignedH
                val modelScore = when (modelId) {
                    ImageProviderRouter.CF_FLUX_2_DEV -> 90
                    ImageProviderRouter.CF_LUCID_ORIGIN, ImageProviderRouter.CF_FLUX_KLEIN_9B -> 87
                    ImageProviderRouter.CF_FLUX_KLEIN -> 82
                    else -> 76
                } + ((outFile.length() / 32_768L).toInt()).coerceIn(0, 8)
                val artifact = CarbonImageSavedArtifact(
                    localPath = outFile.absolutePath,
                    mimeType = if (ext == "jpg") "image/jpeg" else "image/$ext",
                    isSvg = outputFormat.equals("svg", ignoreCase = true)
                )
                candidates.add(
                    artifact to SuperMixRenderCandidate(
                        modelId = modelId,
                        backendLabel = ImageProviderRouter.friendlyBackendName(modelId),
                        localFilePath = outFile.absolutePath,
                        tierLabel = "$0.00 Free Cloud",
                        latencyMs = latency,
                        qualityScore = modelScore.coerceIn(1, 100),
                        width = w,
                        height = h,
                        isWinner = false
                    )
                )
            }
            if (candidates.isEmpty()) {
                throw IllegalStateException("No candidate image succeeded from parallel pool.")
            }
            val ranked = candidates.sortedByDescending { it.second.qualityScore }
            val promotedCandidates = ranked.mapIndexed { idx, pair -> pair.second.copy(isWinner = idx == 0) }
            val winningArtifact = ranked.first().first
            val winningCandidate = promotedCandidates.first()
            val dimsLabel = if (winningCandidate.width > 0 && winningCandidate.height > 0) {
                " • ${winningCandidate.width}x${winningCandidate.height}"
            } else {
                ""
            }
            val summary = if (promotedCandidates.size > 1) {
                "${promotedCandidates.size} engines fused$dimsLabel"
            } else {
                "${winningCandidate.backendLabel}$dimsLabel"
            }
            CarbonImageGenerateResult(
                provider = "cloudflare_flux",
                modelId = winningCandidate.modelId,
                tier = "tier_0_free",
                estimatedCostUsd = 0.0,
                requirementWarnings = emptyList(),
                blueprint = blueprint,
                savedArtifacts = listOf(winningArtifact),
                parallelCandidates = promotedCandidates,
                fusedEngineSummary = summary
            )
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun editImage(
        prompt: String,
        operation: String,
        provider: String?,
        routingMode: CarbonImageRoutingMode,
        baseImageFile: File,
        maskImageFile: File? = null,
        maskGrayscale: List<Int>? = null,
        negativePrompt: String? = null,
        strength: Float? = null,
        references: List<CarbonImageReference> = emptyList(),
        outputFormat: String = "png",
        resolution: String = "1K",
        background: String = "opaque",
        confirmPaidRender: Boolean = false,
        maxApprovedCostUsd: Double? = null
    ): Result<CarbonImageGenerateResult> = withContext(Dispatchers.IO) {
        runCatching {
            val baseB64 = encodeFileToBase64(baseImageFile)
                ?: throw IllegalStateException("Base image could not be read.")
            val maskB64 = maskImageFile?.let { encodeFileToBase64(it) }
            val payload = JSONObject().apply {
                put("prompt", prompt)
                put("operation", operation)
                if (!provider.isNullOrBlank()) put("provider", provider)
                put("routing_mode", routingMode.wireName)
                put("base_image_base64", baseB64)
                if (!maskB64.isNullOrBlank()) put("mask_image_base64", maskB64)
                if (!maskGrayscale.isNullOrEmpty()) {
                    put("mask_grayscale", JSONArray(maskGrayscale))
                }
                if (!negativePrompt.isNullOrBlank() && operation == "inpaint") {
                    put("negative_prompt", negativePrompt.trim())
                }
                if (strength != null) put("strength", strength.toDouble())
                if (references.isNotEmpty()) {
                    put("references", JSONArray().apply { references.take(10).forEach { put(it.toRequestJson()) } })
                }
                put("output_format", outputFormat)
                put("resolution", resolution)
                put("background", background)
                if (confirmPaidRender) put("confirmPaidRender", true)
                if (maxApprovedCostUsd != null) put("maxApprovedCostUsd", maxApprovedCostUsd)
            }
            val raw = executeAuthedRequest(method = "POST", path = "/v1/image/edit", body = payload)
            parseAndSaveArtifacts(JSONObject(raw))
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun evaluateImage(
        originalPrompt: String,
        imageFile: File,
        exactText: String? = null,
        expectTransparent: Boolean = false,
        svgText: String? = null
    ): Result<CarbonImageQaReport> = withContext(Dispatchers.IO) {
        runCatching {
            val b64 = if (imageFile.exists() && svgText.isNullOrBlank()) encodeScaledBase64(imageFile, 768) else null
            val payload = JSONObject().apply {
                put("original_prompt", originalPrompt)
                if (!exactText.isNullOrBlank()) put("exact_text", exactText)
                put("expect_transparent", expectTransparent)
                if (!b64.isNullOrBlank()) put("image_base64", b64)
                if (!svgText.isNullOrBlank()) put("svg_text", svgText)
            }
            val raw = executeAuthedRequest(method = "POST", path = "/v1/image/evaluate", body = payload)
            CarbonImageQaReport.fromJson(JSONObject(raw))
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun translatePromptIndic(
        text: String,
        sourceLanguageCode: String? = null,
        targetLanguageCode: String = "eng_Latn",
        exactText: String? = null
    ): Result<IndicTranslationResult> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject().apply {
                put("text", text)
                if (!sourceLanguageCode.isNullOrBlank()) put("source_language", sourceLanguageCode)
                put("target_language", targetLanguageCode)
                if (!exactText.isNullOrBlank()) put("exact_text", exactText)
            }
            val raw = executeAuthedRequest(method = "POST", path = "/v1/image/translate", body = payload)
            IndicTranslationResult.fromJson(JSONObject(raw))
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun computeImageEmbedding(
        text: String,
        imageFile: File? = null
    ): Result<FloatArray> = withContext(Dispatchers.IO) {
        runCatching {
            val b64 = imageFile?.takeIf { it.exists() }?.let { encodeScaledBase64(it, 512) }
            val payload = JSONObject().apply {
                put("text", text.ifBlank { "visual search query" })
                if (!b64.isNullOrBlank()) put("image_base64", b64)
            }
            val raw = executeAuthedRequest(method = "POST", path = "/v1/image/embed", body = payload)
            val arr = JSONObject(raw).optJSONArray("embedding") ?: JSONArray()
            FloatArray(arr.length()) { idx -> arr.optDouble(idx, 0.0).toFloat() }
        }.onFailure { if (it is CancellationException) throw it }
    }

    /**
     * Local Android Canvas Non-Latin Script Overlay Fallback: renders clean sharp Unicode text
     * onto the generated image top/bottom safe zone so Bengali / Hindi / Arabic posters are 100% legible.
     */
    fun renderCrispTextOverlayBitmap(sourceFile: File, exactText: String): File? {
        if (!sourceFile.exists() || exactText.isBlank()) return null
        val decoded = BoundedBitmapDecoder.decodeBoundedFile(
            sourceFile,
            maxEdgePx = BoundedBitmapDecoder.DEFAULT_MAX_EDGE_PX
        ) ?: return null
        val src = if (decoded.isMutable && decoded.config == Bitmap.Config.ARGB_8888) {
            decoded
        } else {
            var copied: Bitmap? = null
            try {
                copied = decoded.copy(Bitmap.Config.ARGB_8888, true)
                copied
            } finally {
                BoundedBitmapDecoder.recycleIfIntermediate(decoded, copied)
            } ?: return null
        }
        return BoundedBitmapDecoder.withRecycledBitmap(src) { mutable ->
            val canvas = Canvas(mutable)
            val padX = (mutable.width * 0.08f)
            val textWidth = (mutable.width - padX * 2).toInt().coerceAtLeast(120)
            val textSizePx = (mutable.width / 14f).coerceIn(28f, 128f)
            val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                this.textSize = textSizePx
                isFakeBoldText = true
                setShadowLayer(8f, 0f, 3f, Color.argb(210, 0, 0, 0))
            }
            val layout = StaticLayout.Builder
                .obtain(exactText, 0, exactText.length, textPaint, textWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .build()
            val bandHeight = layout.height + mutable.height * 0.06f
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(145, 10, 12, 20)
            }
            canvas.drawRect(0f, 0f, mutable.width.toFloat(), bandHeight, bgPaint)
            canvas.save()
            canvas.translate(padX, mutable.height * 0.025f)
            layout.draw(canvas)
            canvas.restore()

            val outFile = File(projectStore.assetsDir(), "carbon_overlay_${System.currentTimeMillis()}.png")
            FileOutputStream(outFile).use { fos ->
                mutable.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }
            outFile
        }
    }

    fun encodeScaledBase64(file: File, maxDim: Int = 1024): String? = runCatching {
        if (!file.exists()) return null
        BoundedBitmapDecoder.encodeBoundedReferenceJpegBase64(
            file = file,
            maxEdgePx = maxDim,
            quality = BoundedBitmapDecoder.DEFAULT_REF_JPEG_QUALITY,
            maxBytes = 4 * 1024 * 1024
        )
    }.getOrNull()

    private fun encodeFileToBase64(file: File): String? = runCatching {
        if (!file.exists()) return null
        BoundedBitmapDecoder.encodeBoundedReferenceJpegBase64(
            file = file,
            maxEdgePx = BoundedBitmapDecoder.DEFAULT_REF_MAX_EDGE_PX,
            quality = BoundedBitmapDecoder.DEFAULT_REF_JPEG_QUALITY,
            maxBytes = 4 * 1024 * 1024
        )
    }.getOrNull()

    private fun parseAndSaveArtifacts(root: JSONObject): CarbonImageGenerateResult {
        val provider = root.optString("provider", "cloudflare_flux")
        val modelId = root.optString("model_id", "flux")
        val tier = root.optString("tier", "tier_0_free")
        val costUsd = root.optDouble("estimated_cost_usd", 0.0)
        val warnings = root.optJSONArray("requirement_warnings").toStrings()
        val bp = root.optJSONObject("blueprint")?.let { CarbonImageBlueprint.fromJson(it) }
        val arr = root.optJSONArray("artifacts") ?: JSONArray()
        val saved = mutableListOf<CarbonImageSavedArtifact>()

        val ts = System.currentTimeMillis()
        for (i in 0 until arr.length()) {
            val a = arr.optJSONObject(i) ?: continue
            val mime = a.optString("mime_type", "image/png")
            val b64 = a.optString("b64_json").trim()
            val svgText = a.optString("svg_text").trim()
            val layerRole = a.optString("layer_role").ifBlank { null }
            val retentionWarn = a.optString("retention_warning").ifBlank { null }

            if (svgText.isNotBlank()) {
                val svgFile = File(projectStore.assetsDir(), "carbon_${ts}_${i}.svg")
                svgFile.writeText(svgText)
                saved.add(
                    CarbonImageSavedArtifact(
                        localPath = svgFile.absolutePath,
                        mimeType = "image/svg+xml",
                        isSvg = true,
                        svgPath = svgFile.absolutePath,
                        layerRole = layerRole,
                        retentionWarning = retentionWarn
                    )
                )
            } else if (b64.isNotBlank()) {
                val ext = when {
                    mime.contains("jpeg") -> "jpg"
                    mime.contains("webp") -> "webp"
                    mime.contains("gif") -> "gif"
                    else -> "png"
                }
                val bytes = Base64.decode(b64.substringAfter("base64,", b64), Base64.DEFAULT)
                val imgFile = File(projectStore.assetsDir(), "carbon_${ts}_${i}_${UUID.randomUUID().toString().take(6)}.$ext")
                imgFile.writeBytes(bytes)
                saved.add(
                    CarbonImageSavedArtifact(
                        localPath = imgFile.absolutePath,
                        mimeType = mime,
                        isSvg = false,
                        layerRole = layerRole,
                        retentionWarning = retentionWarn
                    )
                )
            }
        }
        val variantsArr = root.optJSONArray("variants")
        val parsedCandidates = if (variantsArr != null && variantsArr.length() > 0) {
            buildList {
                for (i in 0 until variantsArr.length()) {
                    val v = variantsArr.optJSONObject(i) ?: continue
                    val vModel = v.optString("model_id").ifBlank { v.optString("model") }.ifBlank { modelId }
                    val artIdx = if (v.has("artifact_index")) v.optInt("artifact_index", -1) else v.optInt("artifactIndex", -1)
                    val matchedArtifact = if (artIdx in saved.indices) saved[artIdx] else saved.firstOrNull()
                    if (artIdx < 0 && saved.isEmpty()) continue
                    val localPath = if (artIdx in saved.indices) saved[artIdx].localPath else ""
                    if (localPath.isBlank() && variantsArr.length() <= 1) continue
                    add(
                        SuperMixRenderCandidate(
                            modelId = vModel,
                            backendLabel = ImageProviderRouter.friendlyBackendName(vModel),
                            localFilePath = localPath,
                            tierLabel = if (tier == "tier_0_free") "$0.00 Free Cloud" else tier,
                            latencyMs = v.optLong("latency_ms", 1L).coerceAtLeast(1L),
                            qualityScore = if (artIdx == 0) 90 else 80,
                            width = v.optInt("width", 0),
                            height = v.optInt("height", 0),
                            isWinner = artIdx == 0
                        )
                    )
                }
            }.filter { it.localFilePath.isNotBlank() }
        } else {
            emptyList()
        }
        val summary = if (parsedCandidates.size > 1) {
            "${parsedCandidates.size} engines compared"
        } else {
            ""
        }
        return CarbonImageGenerateResult(
            provider = provider,
            modelId = modelId,
            tier = tier,
            estimatedCostUsd = costUsd,
            requirementWarnings = warnings,
            blueprint = bp,
            savedArtifacts = saved,
            parallelCandidates = parsedCandidates,
            fusedEngineSummary = summary
        )
    }

    private suspend fun executeAuthedRequest(
        method: String,
        path: String,
        body: JSONObject?
    ): String {
        val baseUrl = gatewayBaseUrlProvider().trim().trimEnd('/')
        if (baseUrl.isEmpty()) throw IllegalStateException("Smart Gateway URL not configured.")
        var token = authCredentialProvider(false)
            ?: throw IllegalStateException("Sign in with Google or configure Gateway token first.")

        for (attempt in 0..1) {
            val reqBuilder = Request.Builder()
                .url("$baseUrl$path")
                .header("Authorization", "Bearer $token")
                .header("X-App-Package", BuildConfig.APPLICATION_ID)
            if (method == "GET") {
                reqBuilder.get()
            } else {
                reqBuilder.post((body?.toString() ?: "{}").toRequestBody(jsonMedia))
            }
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                runCatching {
                    com.sandyos.studio.core.CloudflareNeuronBudgetGuard.syncFromResponseHeaders(context, resp.headers)
                }
                val text = resp.body?.string().orEmpty()
                if (resp.code == 401 && attempt == 0) {
                    token = authCredentialProvider(true) ?: break
                    return@use
                }
                if (resp.code == 402) {
                    val obj = runCatching { JSONObject(text) }.getOrNull()
                    val errObj = obj?.optJSONObject("error")
                    val costEst = errObj?.optJSONObject("cost_breakdown")?.let { CarbonImageCostEstimate.fromJson(it) }
                    val estUsd = errObj?.optDouble("estimated_cost_usd", costEst?.estimatedCostUsd ?: 0.0) ?: 0.0
                    val msg = errObj?.optString("message").orEmpty().ifBlank { "Paid render confirmation required." }
                    throw CarbonImageBillingGuardException(estUsd, costEst, msg)
                }
                if (!resp.isSuccessful) {
                    val errMsg = runCatching {
                        JSONObject(text).optJSONObject("error")?.optString("message")
                    }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Gateway HTTP ${resp.code}: ${text.take(220)}"
                    throw IllegalStateException(errMsg)
                }
                return text
            }
        }
        throw IllegalStateException("Gateway authentication failed.")
    }
}
