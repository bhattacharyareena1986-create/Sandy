package com.example.multimodal.image

import android.content.Context
import com.example.data.models.ThinkingLevelOption

enum class LuminaAestheticGenre(
    val displayLabel: String,
    val styleLockTokens: String,
    val preferredCloudflareModel: String
) {
    AUTO(
        displayLabel = "Auto",
        styleLockTokens = "",
        preferredCloudflareModel = ImageProviderRouter.CF_FLUX_2_DEV
    ),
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
    val modelRoutingOrder: List<String>,
    val qualityRubric: String = "",
    val brainMode: String = "DETERMINISTIC_FALLBACK"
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
        val exactAuto = isAutoExactMode(styleHint)
        val genre = detectGenre(rawPrompt, if (exactAuto) null else styleHint)
        val explicitStyle = resolveExplicitStyleHint(styleHint, genre)

        val masterPlan = promptDirector.directMasterPlan(
            rawPrompt = rawPrompt.trim().take(MAX_USER_PROMPT_CHARS),
            styleHint = explicitStyle,
            aspectRatioLabel = aspectRatioLabel,
            hasReferenceImage = hasReferenceImage,
            thinkingLevel = thinkingLevel
        )
        val baseBlueprint = masterPlan.blueprint

        val enrichedPrompt = buildEnrichedPrompt(
            baseMasterPrompt = baseBlueprint.masterPromptEn,
            rawPrompt = rawPrompt,
            styleHint = styleHint,
            genre = genre
        )

        val enrichedBlueprint = baseBlueprint.copy(
            masterPromptEn = enrichedPrompt,
            thinkingSummary = if (exactAuto) {
                baseBlueprint.thinkingSummary.take(200)
            } else {
                "[${genre.displayLabel}] ${baseBlueprint.thinkingSummary}".take(200)
            }
        )

        val routingOrder = selectModelOrder(
            genre = genre,
            thinkingLevel = thinkingLevel,
            hasReferenceImage = hasReferenceImage
        )

        return LuminaFusedDirection(
            blueprint = enrichedBlueprint,
            detectedGenre = genre,
            modelRoutingOrder = routingOrder,
            qualityRubric = masterPlan.qualityRubric,
            brainMode = masterPlan.brainMode
        )
    }

    companion object {
        const val MAX_USER_PROMPT_CHARS = 1_800

        private val ANIME_REGEX = Regex(
            """(?i)\b(?:anime|manga|sakuga|studio\s+ghibli|ghibli|2d\s+animation|cartoon)\b|অ্যানিমে|এনিমে"""
        )
        private val THREE_D_STRONG_REGEX = Regex(
            """(?i)\b(?:pixar|disney|blender|unreal\s+engine|octane|stylized\s+3d|3d\s+animation|3d\s+animated|3d\s+cartoon|3d\s+character|3d\s+movie)\b"""
        )
        private val THREE_D_WORD_REGEX = Regex("""(?i)(?<![a-z0-9])3d(?![a-z0-9])""")
        private val THREE_D_NEGATION_BEFORE = Regex(
            """(?i)\b(?:no|not|without|non-?|zero|realistic|photorealistic|hyperrealistic|detailed|natural|real|lifelike)\s+$"""
        )
        private val THREE_D_SURFACE_AFTER = Regex(
            """(?i)^\s+(?:fur|hair|texture|textures|depth|detail|details|surface|skin|shading|lighting|effect|volume|realism)\b"""
        )
        private val PHOTOREALISTIC_STRONG_REGEX = Regex(
            """(?i)\b(?:photorealistic|realistic|hyperrealistic|photograph|photo|wildlife|dslr|35mm|85mm|national\s+geographic|documentary|lifelike|raw\s+photo)\b"""
        )
        private val CYBERPUNK_REGEX = Regex(
            """(?i)\b(?:cyberpunk|sci-fi|scifi|neon|futuristic|vfx|spaceship|hologram|mecha)\b|সাই-ফাই"""
        )
        private val FANTASY_REGEX = Regex(
            """(?i)\b(?:fantasy|dragon|castle|magic|wizard|mythical|concept\s+art|poster)\b|ফ্যান্টাসি"""
        )
        private val PORTRAIT_REGEX = Regex(
            """(?i)\b(?:portrait|headshot|close-up\s+face|selfie|fashion\s+model)\b|পোর্ট্রেট"""
        )

        fun isAutoExactMode(styleHint: String?): Boolean {
            val clean = styleHint?.trim().orEmpty()
            return clean.isEmpty() ||
                clean.equals("Auto (Exact Prompt)", ignoreCase = true) ||
                clean.equals("Auto", ignoreCase = true)
        }

        fun resolveExplicitStyleHint(styleHint: String?, genre: LuminaAestheticGenre): String? {
            if (isAutoExactMode(styleHint)) return null
            val clean = styleHint!!.trim()
            return listOf(clean, genre.styleLockTokens)
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(", ")
        }

        private val MATERIAL_SURFACE_REGEX = Regex(
            """(?i)\b(?:paper|cardstock|parchment|vellum|cotton\s+rag|origami|watercolor\s+sheet|ultramarine|ultra\s+marine|cobalt|pigment|matte\s+sheet|linen|silk|velvet|leather|ceramic|porcelain|brushed\s+metal|metallic\s+foil|woodgrain|marble|granite|stone\s+slab|canvas\s+texture|fabric\s+swatch)\b"""
        )
        private val ULTRAMARINE_PIGMENT_REGEX = Regex(
            """(?i)\b(?:ultramarine|ultra\s*marine)\b"""
        )

        fun hasPhysicalMaterialIntent(prompt: String): Boolean =
            MATERIAL_SURFACE_REGEX.containsMatchIn(prompt)

        fun enrichPhysicalMaterialPbr(prompt: String): String {
            val clean = prompt.trim()
            if (clean.isEmpty() || !hasPhysicalMaterialIntent(clean)) return clean
            if (clean.contains("raking 35-degree softbox", ignoreCase = true) ||
                clean.contains("cellulose fiber", ignoreCase = true)
            ) {
                return clean.take(MAX_USER_PROMPT_CHARS)
            }
            val pigmentClause = if (ULTRAMARINE_PIGMENT_REGEX.containsMatchIn(clean)) {
                "rich deep Lapis Ultramarine pigment dispersion (#120A8F to #1D39C4), tactile 300gsm heavyweight cotton-rag cellulose fiber micro-texture, subtle natural sheet edge curl and organic deckled bevel"
            } else {
                "authentic tactile PBR micro-surface grain, crisp physical material bevels and natural surface roughness"
            }
            return "$clean, 85mm macro studio product photography, $pigmentClause, angled raking 35-degree softbox key light with gentle ambient occlusion tabletop contact shadow, crisp unclipped highlights, zero flat solid CGI color fill"
                .take(MAX_USER_PROMPT_CHARS)
        }

        fun buildEnrichedPrompt(
            baseMasterPrompt: String,
            rawPrompt: String,
            styleHint: String?,
            genre: LuminaAestheticGenre
        ): String {
            val chosen = baseMasterPrompt.trim().ifBlank { rawPrompt.trim() }
            if (isAutoExactMode(styleHint)) {
                val withPbr = if (hasPhysicalMaterialIntent(chosen) || hasPhysicalMaterialIntent(rawPrompt)) {
                    enrichPhysicalMaterialPbr(chosen)
                } else {
                    chosen
                }
                return withPbr.take(MAX_USER_PROMPT_CHARS)
            }
            if (genre == LuminaAestheticGenre.AUTO || genre.styleLockTokens.isBlank()) {
                return enrichPhysicalMaterialPbr(chosen).take(MAX_USER_PROMPT_CHARS)
            }
            // Keep user subject details FIRST in masterPromptEn
            val base = enrichPhysicalMaterialPbr(chosen)
            return if (base.contains(genre.displayLabel.take(6), ignoreCase = true)) {
                base
            } else {
                "$base, ${genre.styleLockTokens}"
            }.take(MAX_USER_PROMPT_CHARS)
        }

        private fun hasGenuineThreeDAnimationIntent(text: String): Boolean {
            if (THREE_D_STRONG_REGEX.containsMatchIn(text)) return true
            val match = THREE_D_WORD_REGEX.find(text) ?: return false
            val before = text.substring(0, match.range.first)
            val after = text.substring(match.range.last + 1)
            val negatedBefore = THREE_D_NEGATION_BEFORE.containsMatchIn(before)
            val surfaceAfter = THREE_D_SURFACE_AFTER.containsMatchIn(after)
            if (negatedBefore || surfaceAfter) return false
            if (PHOTOREALISTIC_STRONG_REGEX.containsMatchIn(text)) return false
            return true
        }

        fun detectGenre(prompt: String, styleHint: String? = null): LuminaAestheticGenre {
            val cleanHint = if (isAutoExactMode(styleHint)) "" else styleHint.orEmpty()
            val combined = "$cleanHint ${prompt.trim()}".trim()
            if (combined.isBlank()) return LuminaAestheticGenre.PHOTOREALISTIC_CINEMA
            val lower = combined.lowercase()
            return when {
                ANIME_REGEX.containsMatchIn(lower) -> LuminaAestheticGenre.ANIME_SAKUGA
                hasGenuineThreeDAnimationIntent(lower) -> LuminaAestheticGenre.THREE_D_ANIMATION
                CYBERPUNK_REGEX.containsMatchIn(lower) -> LuminaAestheticGenre.VFX_CYBERPUNK
                FANTASY_REGEX.containsMatchIn(lower) -> LuminaAestheticGenre.FANTASY_CONCEPT
                PORTRAIT_REGEX.containsMatchIn(lower) -> LuminaAestheticGenre.ULTRA_PORTRAIT
                PHOTOREALISTIC_STRONG_REGEX.containsMatchIn(lower) -> LuminaAestheticGenre.PHOTOREALISTIC_CINEMA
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

            // Auto / Thinking prioritizes FLUX.2-dev flagship and genre strength
            return listOf(
                genre.preferredCloudflareModel,
                ImageProviderRouter.CF_FLUX_2_DEV,
                ImageProviderRouter.CF_FLUX_KLEIN_9B,
                ImageProviderRouter.CF_LUCID_ORIGIN,
                ImageProviderRouter.CF_FLUX_KLEIN,
                ImageProviderRouter.CF_PHOENIX,
                ImageProviderRouter.CF_FLUX_SCHNELL
            ).distinct()
        }
    }
}
