package com.example.multimodal.image

import android.content.Context
import com.example.data.models.ThinkingLevelOption

enum class LuminaAestheticGenre(
    val displayLabel: String,
    val styleLockTokens: String,
    val preferredCloudflareModel: String
) {
    PHOTOREALISTIC_CINEMA(
        displayLabel = "Cinematic Photo",
        styleLockTokens = "photorealistic 35mm cinema still, anamorphic bokeh, volumetric rim lighting, natural skin and PBR micro-textures, filmic color grading",
        preferredCloudflareModel = ImageProviderRouter.CF_FLUX_2_DEV
    ),
    ANIME_SAKUGA(
        displayLabel = "Anime / 2D",
        styleLockTokens = "high-budget Japanese anime feature film frame, crisp cel shading, expressive dynamic linework, sakuga lighting bloom, rich painted sky",
        preferredCloudflareModel = ImageProviderRouter.CF_LUCID_ORIGIN
    ),
    THREE_D_ANIMATION(
        displayLabel = "3D Animation",
        styleLockTokens = "Pixar and Unreal Engine 5 stylized 3D animated film render, subsurface scattering, expressive soft studio lighting, polished global illumination",
        preferredCloudflareModel = ImageProviderRouter.CF_FLUX_2_DEV
    ),
    VFX_CYBERPUNK(
        displayLabel = "VFX Cyberpunk",
        styleLockTokens = "futuristic VFX sci-fi cyberpunk night scene, rain-slicked neon reflections, volumetric fog, chromatic lens glint, crisp high-contrast detail",
        preferredCloudflareModel = ImageProviderRouter.CF_LUCID_ORIGIN
    ),
    FANTASY_CONCEPT(
        displayLabel = "Fantasy Concept",
        styleLockTokens = "epic fantasy matte painting concept art, sweeping atmospheric perspective, dramatic god rays, ornate architectural details",
        preferredCloudflareModel = ImageProviderRouter.CF_LUCID_ORIGIN
    ),
    ULTRA_PORTRAIT(
        displayLabel = "Ultra Portrait",
        styleLockTokens = "editorial 85mm f/1.4 studio portrait photography, razor-sharp eyes, natural softbox catchlights, authentic fine texture, balanced neutral backdrop",
        preferredCloudflareModel = ImageProviderRouter.CF_FLUX_2_DEV
    )
}

data class LuminaFusedDirection(
    val blueprint: VisualBlueprint,
    val detectedGenre: LuminaAestheticGenre,
    val modelRoutingOrder: List<String>
)

/**
 * Tri-Modal Fusion Director combining `SUPER MIXED MULTI MODEL` Thinking +
 * `LUMINA APEX-X` Visual Thinking (`LuminaPromptDirector`).
 *
 * Detects user genre/aesthetic across English, Bengali, Hindi, Banglish, and Hinglish,
 * injects optics/lighting/texture directives, and selects the optimal $0.00 Cloudflare
 * Workers AI model ordering (`flux-2-dev`, `flux-2-klein-9b`, `flux-2-klein-4b`,
 * `lucid-origin`, `phoenix-1.0`, `flux-1-schnell`).
 */
class LuminaSuperMixedFusionDirector(
    context: Context
) {
    private val promptDirector = LuminaPromptDirector(context)

    suspend fun directFused(
        rawPrompt: String,
        styleHint: String? = null,
        aspectRatioLabel: String = "1:1",
        hasReferenceImage: Boolean = false,
        thinkingLevel: ThinkingLevelOption = ThinkingLevelOption.AUTO_3_GEAR
    ): LuminaFusedDirection {
        val genre = detectGenre(rawPrompt, styleHint)
        val fusedHint = listOfNotNull(styleHint?.takeIf { it.isNotBlank() }, genre.styleLockTokens)
            .joinToString(", ")

        val baseBlueprint = promptDirector.direct(
            rawPrompt = rawPrompt,
            styleHint = fusedHint,
            aspectRatioLabel = aspectRatioLabel,
            hasReferenceImage = hasReferenceImage,
            thinkingLevel = thinkingLevel
        )

        val enrichedPrompt = if (baseBlueprint.masterPromptEn.contains(genre.displayLabel.take(6), ignoreCase = true)) {
            baseBlueprint.masterPromptEn
        } else {
            "${baseBlueprint.masterPromptEn}, ${genre.styleLockTokens}"
        }.take(1_800)

        val enrichedBlueprint = baseBlueprint.copy(
            masterPromptEn = enrichedPrompt,
            thinkingSummary = "[${genre.displayLabel}] ${baseBlueprint.thinkingSummary}".take(200)
        )

        val routingOrder = selectModelOrder(
            genre = genre,
            thinkingLevel = thinkingLevel,
            hasReferenceImage = hasReferenceImage
        )

        return LuminaFusedDirection(
            blueprint = enrichedBlueprint,
            detectedGenre = genre,
            modelRoutingOrder = routingOrder
        )
    }

    companion object {
        private val ANIME_TOKENS = listOf("anime", "manga", "sakuga", "studio ghibli", "ghibli", "2d animation", "অ্যানিমে", "এনিমে", "cartoon")
        private val THREE_D_TOKENS = listOf("3d", "pixar", "disney", "blender", "unreal engine", "octane", "stylized 3d")
        private val CYBERPUNK_TOKENS = listOf("cyberpunk", "sci-fi", "scifi", "neon", "futuristic", "vfx", "spaceship", "hologram", "mecha", "সাই-ফাই")
        private val FANTASY_TOKENS = listOf("fantasy", "dragon", "castle", "magic", "wizard", "mythical", "concept art", "poster", "ফ্যান্টাসি")
        private val PORTRAIT_TOKENS = listOf("portrait", "headshot", "close-up face", "selfie", "fashion model", "পোর্ট্রেট")

        fun detectGenre(prompt: String, styleHint: String? = null): LuminaAestheticGenre {
            val combined = "${styleHint.orEmpty()} ${prompt.trim()}".lowercase()
            return when {
                ANIME_TOKENS.any { combined.contains(it) } -> LuminaAestheticGenre.ANIME_SAKUGA
                THREE_D_TOKENS.any { combined.contains(it) } -> LuminaAestheticGenre.THREE_D_ANIMATION
                CYBERPUNK_TOKENS.any { combined.contains(it) } -> LuminaAestheticGenre.VFX_CYBERPUNK
                FANTASY_TOKENS.any { combined.contains(it) } -> LuminaAestheticGenre.FANTASY_CONCEPT
                PORTRAIT_TOKENS.any { combined.contains(it) } -> LuminaAestheticGenre.ULTRA_PORTRAIT
                else -> LuminaAestheticGenre.PHOTOREALISTIC_CINEMA
            }
        }

        fun selectModelOrder(
            genre: LuminaAestheticGenre,
            thinkingLevel: ThinkingLevelOption,
            hasReferenceImage: Boolean
        ): List<String> {
            // Reference-image editing always prioritizes Klein 9B/4B multi-reference pipelines first
            if (hasReferenceImage) {
                return listOf(
                    ImageProviderRouter.CF_FLUX_KLEIN_9B,
                    ImageProviderRouter.CF_FLUX_KLEIN,
                    ImageProviderRouter.CF_FLUX_2_DEV,
                    ImageProviderRouter.CF_PHOENIX,
                    ImageProviderRouter.CF_FLUX_SCHNELL
                )
            }

            // High / Extreme Thinking unleashes the maximum-detail FLUX.2-dev flagship first
            if (thinkingLevel == ThinkingLevelOption.HIGH || thinkingLevel == ThinkingLevelOption.EXTREME_SUPER_POWERFUL) {
                return when (genre) {
                    LuminaAestheticGenre.ANIME_SAKUGA,
                    LuminaAestheticGenre.FANTASY_CONCEPT,
                    LuminaAestheticGenre.VFX_CYBERPUNK -> listOf(
                        ImageProviderRouter.CF_LUCID_ORIGIN,
                        ImageProviderRouter.CF_FLUX_2_DEV,
                        ImageProviderRouter.CF_FLUX_KLEIN_9B,
                        ImageProviderRouter.CF_PHOENIX,
                        ImageProviderRouter.CF_FLUX_KLEIN,
                        ImageProviderRouter.CF_FLUX_SCHNELL
                    )
                    else -> listOf(
                        ImageProviderRouter.CF_FLUX_2_DEV,
                        ImageProviderRouter.CF_FLUX_KLEIN_9B,
                        ImageProviderRouter.CF_LUCID_ORIGIN,
                        ImageProviderRouter.CF_PHOENIX,
                        ImageProviderRouter.CF_FLUX_KLEIN,
                        ImageProviderRouter.CF_FLUX_SCHNELL
                    )
                }
            }

            // Normal Thinking prioritizes ultra-fast turbo Klein 4B & Schnell
            if (thinkingLevel == ThinkingLevelOption.NORMAL) {
                return listOf(
                    ImageProviderRouter.CF_FLUX_KLEIN,
                    ImageProviderRouter.CF_FLUX_SCHNELL,
                    ImageProviderRouter.CF_LUCID_ORIGIN,
                    ImageProviderRouter.CF_FLUX_KLEIN_9B,
                    ImageProviderRouter.CF_PHOENIX
                )
            }

            // Auto / Thinking balances genre strength and speed
            return listOf(
                genre.preferredCloudflareModel,
                ImageProviderRouter.CF_FLUX_KLEIN_9B,
                ImageProviderRouter.CF_FLUX_KLEIN,
                ImageProviderRouter.CF_LUCID_ORIGIN,
                ImageProviderRouter.CF_PHOENIX,
                ImageProviderRouter.CF_FLUX_SCHNELL
            ).distinct()
        }
    }
}
