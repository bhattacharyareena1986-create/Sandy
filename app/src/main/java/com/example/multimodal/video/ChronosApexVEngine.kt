package com.example.multimodal.video

import android.content.Context
import com.example.multimodal.image.ImageProviderRouter
import com.example.security.SecureCredentialStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

data class ChronosGenerationResult(
    val file: File,
    val plan: CinemaProductionPlan,
    val backendLabel: String,
    val provenanceChip: String,
    val usedSilentFallbackToStoryboard: Boolean,
    val usedSingleKeyframeFallback: Boolean = false,
    val fallbackBannerMessage: String? = null,
    val omniInteractionId: String? = null
)

/**
 * CHRONOS APEX-V — Unified Super-Mixed Video Meta-Model.
 * Fuses:
 *  - Stage 1: SUPER MIXED MULTI MODEL Deep-Thinking Film Director (`CinemaDirectorBrain`)
 *  - Stage 2: Dual-Engine Video Router (`VideoProviderRouter` -> BYOK Neural or $0.00 Storyboard MP4)
 *  - Stage 3: Media3 ExoPlayer & WorkManager persistent post-production delivery
 */
class ChronosApexVEngine(
    context: Context,
    credentialStore: SecureCredentialStore,
    gatewayBaseUrlProvider: () -> String,
    authCredentialProvider: (suspend (forceRefresh: Boolean) -> com.example.providers.GatewayAuthCredential?)? = null
) {
    private val director = ChronosSuperMixedFusionDirector(context)
    private val imageRouter = ImageProviderRouter(
        context = context,
        credentialStore = credentialStore,
        gatewayBaseUrlProvider = gatewayBaseUrlProvider,
        authCredentialProvider = { forceRefresh ->
            authCredentialProvider?.invoke(forceRefresh)
                ?: runCatching {
                    com.example.di.AppContainer.getInstance(context)
                        .smartGatewayAdapter
                        .resolveCredential(forceRefresh)
                }.getOrNull()
        }
    )
    private val storyboardRenderer = StoryboardMp4Renderer(
        context = context,
        imageRouter = imageRouter,
        credentialStore = credentialStore,
        gatewayBaseUrlProvider = gatewayBaseUrlProvider,
        authCredentialProvider = { forceRefresh ->
            authCredentialProvider?.invoke(forceRefresh)
                ?: runCatching {
                    com.example.di.AppContainer.getInstance(context)
                        .smartGatewayAdapter
                        .resolveCredential(forceRefresh)
                }.getOrNull()
        }
    )
    private val videoRouter = VideoProviderRouter(
        context = context,
        credentialStore = credentialStore,
        storyboardRenderer = storyboardRenderer,
        gatewayBaseUrlProvider = gatewayBaseUrlProvider,
        authCredentialProvider = authCredentialProvider
    )

    suspend fun generate(
        rawPrompt: String,
        aspectRatio: String,
        durationSeconds: Int,
        referenceImagePath: String? = null,
        thinkingLevel: com.example.data.models.ThinkingLevelOption = com.example.data.models.ThinkingLevelOption.AUTO_3_GEAR,
        genre: ChronosGenre = ChronosGenre.AUTO,
        voiceoverMuted: Boolean = false,
        autoAdaptiveThinking: Boolean = true,
        jobId: String? = null,
        preferFreeCinemaEngine: Boolean = false,
        onStage: suspend (status: String, progress: Int, message: String) -> Unit
    ): Result<ChronosGenerationResult> {
        val safeDuration = durationSeconds.coerceIn(
            ChronosSuperMixedFusionDirector.MIN_DURATION_SEC,
            ChronosSuperMixedFusionDirector.MAX_DURATION_SEC
        )
        val effectiveLevel = if (autoAdaptiveThinking || thinkingLevel == com.example.data.models.ThinkingLevelOption.AUTO_3_GEAR) {
            com.example.fusion.CarbonThinkingTier.resolveAutoTier(
                prompt = rawPrompt,
                hasReferences = !referenceImagePath.isNullOrBlank(),
                durationSec = safeDuration,
                isVideo = true
            ).toThinkingLevelOption()
        } else {
            thinkingLevel
        }

        // Stage 1: Parallel Dual-Director Fusion (Track A Fast NORMAL || Track B Deep L5-L7)
        onStage("DEEP_THINKING", 6, "Dual-Director Fusion: Fast || ${effectiveLevel.shortLabel} (${safeDuration}s)...")
        val fused = supervisorScope {
            val fastDeferred = async {
                director.directFused(
                    rawPrompt = rawPrompt,
                    aspectRatio = aspectRatio,
                    durationSeconds = safeDuration,
                    requestedGenre = genre,
                    thinkingLevel = com.example.data.models.ThinkingLevelOption.NORMAL,
                    voiceoverMuted = voiceoverMuted
                )
            }
            val deepDeferred = async {
                try {
                    withTimeoutOrNull(14_000L) {
                        director.directFused(
                            rawPrompt = rawPrompt,
                            aspectRatio = aspectRatio,
                            durationSeconds = safeDuration,
                            requestedGenre = genre,
                            thinkingLevel = effectiveLevel,
                            voiceoverMuted = voiceoverMuted
                        )
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
            }
            val fastDir = fastDeferred.await()
            val deepDir = deepDeferred.await()
            if (deepDir != null) {
                deepDir.copy(
                    plan = deepDir.plan.copy(
                        title = deepDir.plan.title.ifBlank { fastDir.plan.title },
                        scenes = if (deepDir.plan.scenes.isNotEmpty()) deepDir.plan.scenes else fastDir.plan.scenes
                    )
                )
            } else {
                fastDir
            }
        }
        val plan = fused.plan
        val chapterNote = if (fused.chapters.size > 1) " • ${fused.chapters.size} chapters" else ""
        onStage(
            "DEEP_THINKING",
            12,
            "${fused.genre.displayLabel}: \"${plan.title}\" (${plan.scenes.size} scenes, ${safeDuration}s$chapterNote)"
        )

        // Stage 2: Route to BYOK/Gateway Neural Video or $0.00 Storyboard-to-Cinema MP4
        val routed = videoRouter.routeAndRender(
            plan = plan,
            aspectRatio = aspectRatio,
            durationSeconds = safeDuration,
            referenceImagePath = referenceImagePath,
            exactSceneDurationsMs = fused.exactSceneDurationsMs,
            chapters = fused.chapters,
            genre = fused.genre,
            voiceoverMuted = voiceoverMuted,
            jobId = jobId,
            preferFreeCinemaEngine = preferFreeCinemaEngine,
            thinkingLevel = effectiveLevel,
            onStage = onStage
        )

        return routed.map { out ->
            ChronosGenerationResult(
                file = out.file,
                plan = plan,
                backendLabel = out.backendLabel,
                provenanceChip = "Engine: $DISPLAY_NAME • Core: ${out.backendLabel}",
                usedSilentFallbackToStoryboard = out.usedSilentFallbackToStoryboard,
                usedSingleKeyframeFallback = out.usedSingleKeyframeFallback,
                fallbackBannerMessage = out.fallbackBannerMessage,
                omniInteractionId = out.omniInteractionId
            )
        }
    }

    companion object {
        const val ENGINE_ID = "chronos_apex_v"
        const val DISPLAY_NAME = "CHRONOS APEX-V"
        const val SUBTITLE = "Super Mixed Cinema Engine • Deep-Think Director + Multi-Engine"
    }
}
