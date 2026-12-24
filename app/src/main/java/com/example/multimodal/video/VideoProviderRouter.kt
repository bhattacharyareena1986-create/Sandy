package com.example.multimodal.video

import android.content.Context
import com.example.media.NeuralVideoClient
import com.example.security.SecureCredentialStore
import java.io.File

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
 *  - Path A1 (Native Google `gemini-omni-1.2-flash` Interactions API, <=15s or Extend via `previousInteractionId`):
 *    Used when a paid Gemini API key is configured. On Free Tier / 403 / 400 / 429 billing-required errors,
 *    surfaces an honest badge and seamlessly falls back to Path B.
 *  - Path A2 (BYOK Neural Video Endpoint, <=15s): Used when custom BYOK endpoint + key are configured
 *    (Replicate / fal.ai / Runway / Kling).
 *  - Path B ($0.00 Free 24fps Chronos Super-Mixed Cinema Engine): Default for $0.00 free mode,
 *    fallback on billing/quota rejection, and mandatory for 1 min – 10 min videos.
 */
class VideoProviderRouter(
    private val context: Context,
    private val credentialStore: SecureCredentialStore,
    private val storyboardRenderer: StoryboardMp4Renderer
) {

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
        onStage: suspend (status: String, progress: Int, message: String) -> Unit
    ): Result<RoutedVideoOutput> {
        val neuralPrompt = buildString {
            append(plan.scenes.firstOrNull()?.visualPromptEn ?: plan.title)
            append(" | Camera: ")
            append(plan.scenes.firstOrNull()?.cameraMotion?.wireName ?: "PUSH_IN")
            append(" | Style: ")
            append(plan.visualStyleLock)
        }
        val refs = buildList {
            if (!referenceImagePath.isNullOrBlank()) add(referenceImagePath)
            referenceImagePaths.forEach { if (it.isNotBlank() && it !in this) add(it) }
        }
        var fellBackFromNeural = false
        var fallbackBanner: String? = null

        // Path A1: Native Google gemini-omni-1.2-flash Interactions API (<=15s or Extend up to 30s)
        val paidGeminiKey = credentialStore.getPaidGeminiKey()?.trim().orEmpty()
            .ifEmpty { credentialStore.getApiKey(com.example.models.HostingProvider.GEMINI_PLATFORM_DIRECT)?.trim().orEmpty() }
        val maxOmniDuration = if (!previousInteractionId.isNullOrBlank()) 30 else 15
        if (durationSeconds <= maxOmniDuration && paidGeminiKey.isNotEmpty()) {
            onStage("RENDERING_MP4", 16, "Routing to Gemini Omni 1.2 Flash...")
            val omniClient = NeuralVideoClient(
                context = context,
                endpointProvider = { null },
                apiKeyProvider = { null }
            )
            val omniRes = omniClient.generateGeminiOmniClip(
                prompt = neuralPrompt,
                aspectRatio = aspectRatio,
                durationSeconds = durationSeconds.coerceIn(3, 15),
                geminiApiKey = paidGeminiKey,
                resolution = "720p",
                referenceImagePaths = refs.take(6),
                previousInteractionId = previousInteractionId,
                onProgress = { pct, msg -> onStage("RENDERING_MP4", pct, msg) }
            )
            if (omniRes.isSuccess) {
                val out = omniRes.getOrThrow()
                return Result.success(
                    RoutedVideoOutput(
                        file = out.file,
                        backendLabel = "Gemini Omni 1.2 Flash",
                        usedSilentFallbackToStoryboard = false,
                        usedSingleKeyframeFallback = false,
                        omniInteractionId = out.interactionId.ifBlank { null }
                    )
                )
            } else {
                val errMsg = omniRes.exceptionOrNull()?.localizedMessage.orEmpty()
                fellBackFromNeural = true
                fallbackBanner = if (NeuralVideoClient.isBillingOrAccessRejection(errMsg)) {
                    NeuralVideoClient.BILLING_FALLBACK_BADGE
                } else {
                    "Neural Omni unavailable — rendering with 24fps Chronos Super-Mixed Cinema Engine"
                }
                onStage("GENERATING_FRAMES", 16, fallbackBanner)
            }
        }

        // Path A2: BYOK Neural Video Endpoint
        val canUseNeuralByok = durationSeconds <= 15 && credentialStore.hasByokVideoConfig()
        if (canUseNeuralByok) {
            onStage("RENDERING_MP4", 18, "Routing to BYOK Neural Video engine...")
            val client = NeuralVideoClient(
                context = context,
                endpointProvider = { credentialStore.getByokVideoEndpoint() },
                apiKeyProvider = { credentialStore.getByokVideoKey() }
            )
            val res = client.generateClip(
                prompt = neuralPrompt,
                aspectRatio = aspectRatio,
                durationSeconds = durationSeconds.coerceIn(5, 15),
                onProgress = { pct, msg -> onStage("RENDERING_MP4", pct, msg) }
            )
            if (res.isSuccess) {
                return Result.success(
                    RoutedVideoOutput(
                        file = res.getOrThrow(),
                        backendLabel = "Neural Video (BYOK)",
                        usedSilentFallbackToStoryboard = false,
                        usedSingleKeyframeFallback = false
                    )
                )
            } else {
                fellBackFromNeural = true
                fallbackBanner = "BYOK Neural Video unavailable — rendering with 24fps Chronos Super-Mixed Cinema Engine"
                onStage("GENERATING_FRAMES", 16, fallbackBanner)
            }
        }

        val mp4Res = storyboardRenderer.render(
            plan = plan,
            aspectRatio = aspectRatio,
            referenceImagePath = referenceImagePath,
            exactSceneDurationsMs = exactSceneDurationsMs,
            chapters = chapters,
            genre = genre,
            voiceoverMuted = voiceoverMuted,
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
}
