package com.example.multimodal.video

import android.content.Context
import com.example.media.NeuralVideoClient
import com.example.security.SecureCredentialStore
import java.io.File

data class RoutedVideoOutput(
    val file: File,
    val backendLabel: String,
    val usedSilentFallbackToStoryboard: Boolean = false
)

/**
 * Stage 2: Unified Dual-Engine Video Router behind CHRONOS APEX-V.
 *
 *  - Path A (True Neural Video Clip, 5–15s): Auto-used ONLY when duration <= 15s AND the user has
 *    a BYOK Neural Video Endpoint + Key configured in Settings (fal.ai / Replicate / Kie.ai / Gemini Veo proxy).
 *    Silently falls back to Path B if quota fails or no paid key is set.
 *  - Path B ($0.00 Free AI Storyboard-to-Cinema MP4): Default for $0.00 free mode AND mandatory
 *    for 1 min – 10 min videos.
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
        exactSceneDurationsMs: List<Long>? = null,
        chapters: List<VideoChapterPlan>? = null,
        genre: ChronosGenre = ChronosGenre.AUTO,
        voiceoverMuted: Boolean = false,
        onStage: suspend (status: String, progress: Int, message: String) -> Unit
    ): Result<RoutedVideoOutput> {
        val canUseNeuralByok = durationSeconds <= 15 && credentialStore.hasByokVideoConfig()
        var fellBackFromNeural = false

        if (canUseNeuralByok) {
            onStage("RENDERING_MP4", 18, "Routing to BYOK Neural Video engine...")
            val neuralPrompt = buildString {
                append(plan.scenes.firstOrNull()?.visualPromptEn ?: plan.title)
                append(" | Camera: ")
                append(plan.scenes.firstOrNull()?.cameraMotion?.wireName ?: "ZOOM_IN_SLOW")
                append(" | Style: ")
                append(plan.visualStyleLock)
            }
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
                        usedSilentFallbackToStoryboard = false
                    )
                )
            } else {
                fellBackFromNeural = true
                onStage("GENERATING_FRAMES", 15, "Switching seamlessly to Free Cinema MP4...")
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
                backendLabel = "Storyboard Cinema MP4 ($0.00)",
                usedSilentFallbackToStoryboard = fellBackFromNeural
            )
        }
    }
}
