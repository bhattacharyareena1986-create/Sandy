package com.example.multimodal.video

import android.content.Context
import com.example.media.GatewayFallbackRecommendedException
import com.example.media.MediaExportHelper
import com.example.media.NeuralVideoClient
import com.example.providers.GatewayAuthCredential
import com.example.providers.SmartGatewayAdapter
import com.example.security.SecureCredentialStore
import kotlinx.coroutines.CancellationException
import java.io.File
import java.util.UUID

data class RoutedVideoOutput(
    val file: File,
    val backendLabel: String,
    val usedSilentFallbackToStoryboard: Boolean = false,
    val usedSingleKeyframeFallback: Boolean = false,
    val fallbackBannerMessage: String? = null,
    val omniInteractionId: String? = null
)

/**
 * Stage 2: Unified Multi-Engine Video Router behind CHRONOS APEX-V.
 *
 *  - Path A1 (Smart Gateway `/v1/video/jobs`, multi-clip neural chaining up to 60s):
 *    Routes through Cloudflare Smart Gateway (free Hugging Face `Lightricks/LTX-2.5` / `Wan2.2`,
 *    GA `veo-3.1-generate-001`, or `gemini-omni-1.2-flash`), chaining sequential segments using
 *    extracted last-frame PNG + hero reference continuity and stitching via [VideoRenderPipeline.appendMp4FilesSequential].
 *  - Path A2 (Native Google `gemini-omni-1.2-flash` Interactions API, multi-clip chaining up to 60s):
 *    Chains `previousInteractionId` + last-frame PNG when a paid Gemini API key is configured.
 *  - Path A3 (BYOK Neural Video Endpoint, multi-clip chaining up to 60s):
 *    Chains custom BYOK endpoints (Replicate / fal.ai / Runway / Kling) with I2V last-frame continuity.
 *  - Path B ($0.00 Free 24fps Chronos Super-Mixed Cinema Engine): Honest fallback when no live neural
 *    provider succeeds or for >60s (up to 10 min) long-form productions.
 */
class VideoProviderRouter(
    private val context: Context,
    private val credentialStore: SecureCredentialStore,
    private val storyboardRenderer: StoryboardMp4Renderer,
    private val gatewayBaseUrlProvider: () -> String = { "" },
    private val authCredentialProvider: (suspend (forceRefresh: Boolean) -> GatewayAuthCredential?)? = null,
    private val enableExperimentalGeminiOmni: Boolean = false,
    private val allowInsecureLoopbackForTest: Boolean = false,
    private val gatewayProvidersFetcher: (suspend (gatewayBaseUrl: String, credentialProvider: suspend (Boolean) -> GatewayAuthCredential?) -> Result<CarbonProvidersSnapshot>)? = null
) {

    private fun isAllowedGatewayUrl(base: String): Boolean =
        base.startsWith("https://", ignoreCase = true) ||
            (allowInsecureLoopbackForTest &&
                (base.startsWith("http://127.0.0.1") || base.startsWith("http://localhost")))

    private fun isExperimentalGeminiOmniEnabled(): Boolean {
        if (enableExperimentalGeminiOmni) return true
        return runCatching {
            context.getSharedPreferences("chronos_studio_prefs", Context.MODE_PRIVATE)
                .getBoolean("enable_experimental_gemini_omni", false)
        }.getOrDefault(false)
    }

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

    suspend fun routeAndRender(
        plan: CinemaProductionPlan,
        aspectRatio: String,
        durationSeconds: Int,
        referenceImagePath: String? = null,
        referenceImagePaths: List<String> = emptyList(),
        previousInteractionId: String? = null,
        exactSceneDurationsMs: List<Long>? = null,
        chapters: List<VideoChapterPlan>? = null,
        genre: ChronosGenre = ChronosGenre.AUTO,
        voiceoverMuted: Boolean = false,
        jobId: String? = null,
        preferFreeCinemaEngine: Boolean = false,
        thinkingLevel: com.example.data.models.ThinkingLevelOption = com.example.data.models.ThinkingLevelOption.AUTO_3_GEAR,
        onStage: suspend (status: String, progress: Int, message: String) -> Unit
    ): Result<RoutedVideoOutput> {
        val jobStore = if (!jobId.isNullOrBlank()) CarbonVideoJobStore(context) else null
        fun checkCancelled(): Result<RoutedVideoOutput>? =
            if (!jobId.isNullOrBlank() && jobStore?.isCancelled(jobId) == true) {
                Result.failure(CancellationException("Video job cancelled by user."))
            } else {
                null
            }

        checkCancelled()?.let { return it }

        val refs = buildList {
            if (!referenceImagePath.isNullOrBlank()) add(referenceImagePath)
            referenceImagePaths.forEach { if (it.isNotBlank() && it !in this) add(it) }
        }
        var fellBackFromNeural = false
        var fallbackBanner: String? = null

        val segmentPlan = buildNeuralSegmentPlan(
            plan = plan,
            totalDurationSec = durationSeconds,
            maxClipSec = MAX_NEURAL_CLIP_SEC
        )

        if (!preferFreeCinemaEngine) {
            // Path A1: Smart Gateway Neural Video Routing — discover live /v1/video/providers first so we never waste /v1/video/jobs calls when unconfigured
            val gatewayBase = gatewayBaseUrlProvider().trim().trimEnd('/')
            val gatewayCred = if (durationSeconds <= MAX_NEURAL_CHAIN_DURATION_SEC && isAllowedGatewayUrl(gatewayBase)) {
                resolveGatewayCredential(false)
            } else {
                null
            }
            if (gatewayCred != null) {
            val gwClient = NeuralVideoClient(
                context = context,
                endpointProvider = { null },
                apiKeyProvider = { null },
                allowInsecureLoopbackForTest = allowInsecureLoopbackForTest
            )
            val providersSnap = (gatewayProvidersFetcher?.invoke(gatewayBase) { force -> resolveGatewayCredential(force) }
                ?: gwClient.fetchGatewayVideoProviders(gatewayBase) { force -> resolveGatewayCredential(force) })
                .getOrNull()
            val configuredProviders = providersSnap?.providers?.filter { it.configured }.orEmpty()
            val hasGatewayVideoProvider = (providersSnap?.hasPaidVideoProvider == true) ||
                (providersSnap?.configuredVideoProviderCount ?: 0) > 0 ||
                configuredProviders.isNotEmpty()
            val preferredGatewayProvider = configuredProviders.firstOrNull { it.provider == "huggingface" }?.provider

            if (hasGatewayVideoProvider) {
                onStage("RENDERING_MP4", 16, "Routing ${durationSeconds}s across ${segmentPlan.size} Smart Gateway neural segment(s)...")
                val chainRes = runChainedNeuralSegments(
                    segments = segmentPlan,
                    heroRefs = refs,
                    initialInteractionId = previousInteractionId,
                    engineLabel = "Smart Gateway Neural Video"
                ) { segIdx, seg, segRefs, prevId ->
                    val basePct = 16 + (segIdx * 70) / segmentPlan.size.coerceAtLeast(1)
                    val res = gwClient.generateGatewayVideoClip(
                        gatewayBaseUrl = gatewayBase,
                        credentialProvider = { force -> resolveGatewayCredential(force) },
                        prompt = seg.prompt,
                        aspectRatio = aspectRatio,
                        durationSeconds = seg.durationSec,
                        preferredProvider = preferredGatewayProvider,
                        freePlanMode = false,
                        referenceImagePaths = segRefs,
                        previousInteractionId = prevId,
                        onProgress = { pct, msg ->
                            val scaled = (basePct + ((pct - 15) * 0.7f / segmentPlan.size.coerceAtLeast(1)).toInt()).coerceIn(16, 94)
                            onStage("RENDERING_MP4", scaled, "Clip ${segIdx + 1}/${segmentPlan.size}: $msg")
                        }
                    )
                    res.map { out -> ChainedClipOutput(out.file, out.interactionId, "${out.provider} (${out.modelId})") }
                }
                if (chainRes.isSuccess) {
                    val out = chainRes.getOrThrow()
                    return Result.success(
                        RoutedVideoOutput(
                            file = out.file,
                            backendLabel = out.backendLabel,
                            usedSilentFallbackToStoryboard = false,
                            usedSingleKeyframeFallback = false,
                            omniInteractionId = out.interactionId
                        )
                    )
                } else {
                    val err = chainRes.exceptionOrNull()
                    if (err is CancellationException || checkCancelled() != null) {
                        return Result.failure(err as? CancellationException ?: CancellationException("Video job cancelled by user."))
                    }
                    val errMsg = err?.localizedMessage.orEmpty()
                    fellBackFromNeural = true
                    fallbackBanner = when {
                        err is GatewayFallbackRecommendedException ||
                            NeuralVideoClient.isBillingOrAccessRejection(errMsg) ->
                            NeuralVideoClient.BILLING_FALLBACK_BADGE
                        else ->
                            "Smart Gateway neural render unavailable ($errMsg) — using 24fps Chronos Cinema Engine"
                    }
                    onStage("GENERATING_FRAMES", 16, fallbackBanner)
                }
            }
        }
        checkCancelled()?.let { return it }

        // Path A2: Experimental Direct Google gemini-omni-1.2-flash Interactions API (strictly opt-in via flag)
        val paidGeminiKey = credentialStore.getPaidGeminiKey()?.trim().orEmpty()
            .ifEmpty { credentialStore.getApiKey(com.example.models.HostingProvider.GEMINI_PLATFORM_DIRECT)?.trim().orEmpty() }
        if (durationSeconds <= MAX_NEURAL_CHAIN_DURATION_SEC &&
            paidGeminiKey.isNotEmpty() &&
            isExperimentalGeminiOmniEnabled()
        ) {
            onStage("RENDERING_MP4", 16, "Routing ${durationSeconds}s across ${segmentPlan.size} Gemini Omni 1.2 Flash clip(s)...")
            val omniClient = NeuralVideoClient(
                context = context,
                endpointProvider = { null },
                apiKeyProvider = { null },
                allowInsecureLoopbackForTest = allowInsecureLoopbackForTest
            )
            val chainRes = runChainedNeuralSegments(
                segments = segmentPlan,
                heroRefs = refs,
                initialInteractionId = previousInteractionId,
                engineLabel = "Gemini Omni 1.2 Flash"
            ) { segIdx, seg, segRefs, prevId ->
                val basePct = 16 + (segIdx * 70) / segmentPlan.size.coerceAtLeast(1)
                val res = omniClient.generateGeminiOmniClip(
                    prompt = seg.prompt,
                    aspectRatio = aspectRatio,
                    durationSeconds = seg.durationSec.coerceIn(3, MAX_NEURAL_CLIP_SEC),
                    geminiApiKey = paidGeminiKey,
                    resolution = "720p",
                    referenceImagePaths = segRefs.take(6),
                    previousInteractionId = prevId,
                    onProgress = { pct, msg ->
                        val scaled = (basePct + ((pct - 15) * 0.7f / segmentPlan.size.coerceAtLeast(1)).toInt()).coerceIn(16, 94)
                        onStage("RENDERING_MP4", scaled, "Clip ${segIdx + 1}/${segmentPlan.size}: $msg")
                    }
                )
                res.map { out -> ChainedClipOutput(out.file, out.interactionId.ifBlank { null }, "Gemini Omni 1.2 Flash") }
            }
            if (chainRes.isSuccess) {
                val out = chainRes.getOrThrow()
                return Result.success(
                    RoutedVideoOutput(
                        file = out.file,
                        backendLabel = out.backendLabel,
                        usedSilentFallbackToStoryboard = false,
                        usedSingleKeyframeFallback = false,
                        omniInteractionId = out.interactionId
                    )
                )
            } else {
                val err = chainRes.exceptionOrNull()
                if (err is CancellationException || checkCancelled() != null) {
                    return Result.failure(err as? CancellationException ?: CancellationException("Video job cancelled by user."))
                }
                val errMsg = err?.localizedMessage.orEmpty()
                fellBackFromNeural = true
                fallbackBanner = if (NeuralVideoClient.isBillingOrAccessRejection(errMsg)) {
                    NeuralVideoClient.BILLING_FALLBACK_BADGE
                } else {
                    "Neural Omni unavailable — rendering with 24fps Chronos Super-Mixed Cinema Engine"
                }
                onStage("GENERATING_FRAMES", 16, fallbackBanner)
            }
        }

        // Path A3: BYOK Neural Video Endpoint (multi-clip chaining up to 60s)
        val canUseNeuralByok = durationSeconds <= MAX_NEURAL_CHAIN_DURATION_SEC && credentialStore.hasByokVideoConfig()
        if (canUseNeuralByok) {
            onStage("RENDERING_MP4", 18, "Routing ${durationSeconds}s to BYOK Neural Video engine (${segmentPlan.size} clip(s))...")
            val client = NeuralVideoClient(
                context = context,
                endpointProvider = { credentialStore.getByokVideoEndpoint() },
                apiKeyProvider = { credentialStore.getByokVideoKey() }
            )
            val chainRes = runChainedNeuralSegments(
                segments = segmentPlan,
                heroRefs = refs,
                initialInteractionId = previousInteractionId,
                engineLabel = "Neural Video (BYOK)"
            ) { segIdx, seg, segRefs, _ ->
                val basePct = 18 + (segIdx * 68) / segmentPlan.size.coerceAtLeast(1)
                val res = client.generateClip(
                    prompt = seg.prompt,
                    aspectRatio = aspectRatio,
                    durationSeconds = seg.durationSec.coerceIn(4, MAX_NEURAL_CLIP_SEC),
                    referenceImagePath = segRefs.firstOrNull(),
                    onProgress = { pct, msg ->
                        val scaled = (basePct + ((pct - 15) * 0.7f / segmentPlan.size.coerceAtLeast(1)).toInt()).coerceIn(18, 94)
                        onStage("RENDERING_MP4", scaled, "Clip ${segIdx + 1}/${segmentPlan.size}: $msg")
                    }
                )
                res.map { f -> ChainedClipOutput(f, null, "Neural Video (BYOK)") }
            }
            if (chainRes.isSuccess) {
                val out = chainRes.getOrThrow()
                return Result.success(
                    RoutedVideoOutput(
                        file = out.file,
                        backendLabel = out.backendLabel,
                        usedSilentFallbackToStoryboard = false,
                        usedSingleKeyframeFallback = false
                    )
                )
            } else {
                val err = chainRes.exceptionOrNull()
                if (err is CancellationException || checkCancelled() != null) {
                    return Result.failure(err as? CancellationException ?: CancellationException("Video job cancelled by user."))
                }
                fellBackFromNeural = true
                fallbackBanner = "BYOK Neural Video unavailable — rendering with 24fps Chronos Super-Mixed Cinema Engine"
                onStage("GENERATING_FRAMES", 16, fallbackBanner)
            }
        }
        }

        checkCancelled()?.let { return it }

        // Path B: $0.00 Chronos Super-Mixed Storyboard-to-Cinema Fallback
        val mp4Res = storyboardRenderer.render(
            plan = plan,
            aspectRatio = aspectRatio,
            referenceImagePath = referenceImagePath,
            exactSceneDurationsMs = exactSceneDurationsMs,
            chapters = chapters,
            genre = genre,
            voiceoverMuted = voiceoverMuted,
            jobId = jobId,
            thinkingLevel = thinkingLevel,
            onStage = onStage
        )
        return mp4Res.map { file ->
            RoutedVideoOutput(
                file = file,
                backendLabel = "24fps Chronos Cinema MP4 ($0.00)",
                usedSilentFallbackToStoryboard = fellBackFromNeural,
                usedSingleKeyframeFallback = storyboardRenderer.lastRenderUsedSingleKeyframeFallback,
                fallbackBannerMessage = fallbackBanner
            )
        }
    }

    private data class ChainedClipOutput(
        val file: File,
        val interactionId: String? = null,
        val backendLabel: String
    )

    private suspend fun runChainedNeuralSegments(
        segments: List<NeuralSegmentSpec>,
        heroRefs: List<String>,
        initialInteractionId: String?,
        engineLabel: String,
        generator: suspend (index: Int, seg: NeuralSegmentSpec, refs: List<String>, prevId: String?) -> Result<ChainedClipOutput>
    ): Result<ChainedClipOutput> {
        val clipFiles = mutableListOf<File>()
        val tempFrameFiles = mutableListOf<File>()
        var lastInteractionId = initialInteractionId
        var lastFramePath: String? = null
        var lastBackendLabel = engineLabel

        try {
            for ((idx, seg) in segments.withIndex()) {
                val segRefs = buildList {
                    lastFramePath?.takeIf { it.isNotBlank() }?.let { add(it) }
                    heroRefs.forEach { if (it !in this) add(it) }
                }.take(6)

                val res = generator(idx, seg, segRefs, lastInteractionId)
                if (res.isFailure) {
                    clipFiles.forEach { runCatching { it.delete() } }
                    return Result.failure(res.exceptionOrNull() ?: IllegalStateException("Neural clip $idx failed"))
                }
                val out = res.getOrThrow()
                clipFiles.add(out.file)
                if (!out.interactionId.isNullOrBlank()) lastInteractionId = out.interactionId
                if (out.backendLabel.isNotBlank()) lastBackendLabel = out.backendLabel

                if (idx + 1 < segments.size) {
                    val frameOut = File(context.cacheDir, "chain_frame_${UUID.randomUUID()}.png")
                    val extracted = NeuralVideoClient.extractLastFramePngFile(out.file, frameOut)
                    if (extracted != null) {
                        tempFrameFiles.add(extracted)
                        lastFramePath = extracted.absolutePath
                    }
                }
            }

            if (clipFiles.isEmpty()) {
                return Result.failure(IllegalStateException("No neural clips produced."))
            }
            if (clipFiles.size == 1) {
                return Result.success(
                    ChainedClipOutput(
                        file = clipFiles.first(),
                        interactionId = lastInteractionId,
                        backendLabel = lastBackendLabel
                    )
                )
            }

            val mergedOut = File(
                MediaExportHelper.videosDir(context),
                "chronos_neural_chain_${UUID.randomUUID()}.mp4"
            )
            VideoRenderPipeline.appendMp4FilesSequential(clipFiles, mergedOut)
            val validation = StoryboardMp4Renderer.validateMp4Integrity(mergedOut)
            if (!validation.isValid) {
                runCatching { mergedOut.delete() }
                error(validation.reason ?: "Chained neural MP4 stitch failed validation.")
            }
            clipFiles.forEach { runCatching { it.delete() } }
            return Result.success(
                ChainedClipOutput(
                    file = mergedOut,
                    interactionId = lastInteractionId,
                    backendLabel = "$lastBackendLabel (${segments.size}x Chained)"
                )
            )
        } catch (t: Throwable) {
            clipFiles.forEach { runCatching { it.delete() } }
            return Result.failure(t)
        } finally {
            tempFrameFiles.forEach { runCatching { it.delete() } }
        }
    }

    companion object {
        const val MAX_NEURAL_CLIP_SEC = 15
        const val MAX_NEURAL_CHAIN_DURATION_SEC = 60

        data class NeuralSegmentSpec(
            val segmentIndex: Int,
            val durationSec: Int,
            val prompt: String
        )

        /**
         * Splits any 5s–60s video request into sequential <=15s neural segments preserving the full
         * scene & camera arc across clip boundaries for seamless I2V + interaction chaining.
         */
        fun buildNeuralSegmentPlan(
            plan: CinemaProductionPlan,
            totalDurationSec: Int,
            maxClipSec: Int = MAX_NEURAL_CLIP_SEC
        ): List<NeuralSegmentSpec> {
            val safeTotal = totalDurationSec.coerceIn(5, MAX_NEURAL_CHAIN_DURATION_SEC)
            val safeMaxClip = maxClipSec.coerceIn(5, 15)
            val clipCount = ((safeTotal + safeMaxClip - 1) / safeMaxClip).coerceAtLeast(1)
            val baseClipSec = safeTotal / clipCount
            val remainder = safeTotal % clipCount

            return (0 until clipCount).map { idx ->
                val dur = (baseClipSec + if (idx < remainder) 1 else 0).coerceIn(3, safeMaxClip)
                val matchingScene = plan.scenes.getOrNull(idx % plan.scenes.size.coerceAtLeast(1))
                val continuityDirective = if (idx == 0) {
                    "Opening segment"
                } else {
                    "Seamless motion continuation from exact final frame of segment $idx"
                }
                val segPrompt = buildString {
                    append(matchingScene?.visualPromptEn ?: plan.title)
                    append(" | Camera: ").append(matchingScene?.cameraMotion?.wireName ?: "PUSH_IN")
                    if (plan.visualStyleLock.isNotBlank()) {
                        append(" | Style: ").append(plan.visualStyleLock)
                    }
                    append(" | ").append(continuityDirective)
                }.take(NeuralVideoClient.MAX_NEURAL_PROMPT_CHARS)
                NeuralSegmentSpec(
                    segmentIndex = idx + 1,
                    durationSec = dur,
                    prompt = segPrompt
                )
            }
        }
    }
}

