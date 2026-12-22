package com.example.multimodal.image

import android.content.Context
import com.example.security.SecureCredentialStore
import java.io.File

data class LuminaGenerationResult(
    val file: File,
    val blueprint: VisualBlueprint,
    val backendModel: String,
    val tierLabel: String,
    val provenanceChip: String,
    val usedSilentQuotaFallback: Boolean
)

/**
 * LUMINA APEX-X — Unified Super-Mixed Image Meta-Model.
 * Fuses:
 *  - Stage 1: SUPER MIXED MULTI MODEL Deep-Thinking Visual Architect (`VisualPromptArchitect`)
 *  - Stage 2: Multi-Engine Free & BYOK Image Router (`ImageProviderRouter`)
 *  - Stage 3: Vision Quality Auditor (`VisionQualityRefiner`)
 */
class LuminaApexXEngine(
    private val context: Context,
    private val credentialStore: SecureCredentialStore,
    private val gatewayBaseUrlProvider: () -> String
) {
    private val director = LuminaSuperMixedFusionDirector(context)
    private val router = ImageProviderRouter(context, credentialStore, gatewayBaseUrlProvider)
    private val refiner = VisionQualityRefiner(context)

    suspend fun generate(
        rawPrompt: String,
        aspectRatioLabel: String,
        styleHint: String? = null,
        referenceImagePath: String? = null,
        thinkingLevel: com.example.data.models.ThinkingLevelOption = com.example.data.models.ThinkingLevelOption.AUTO_3_GEAR,
        onStage: (progress: Int, statusLabel: String, thinkingBrief: String?) -> Unit = { _, _, _ -> }
    ): Result<LuminaGenerationResult> {
        val aspect = LuminaAspectSpec.fromLabel(aspectRatioLabel)

        // Stage 1: Fused Super-Mixed + LUMINA Visual Thinking Director
        onStage(10, "Lumina ${thinkingLevel.shortLabel} Fusion Thinking...", null)
        val fused = director.directFused(
            rawPrompt = rawPrompt,
            styleHint = styleHint,
            aspectRatioLabel = aspect.label,
            hasReferenceImage = !referenceImagePath.isNullOrBlank(),
            thinkingLevel = thinkingLevel
        )
        val blueprint = fused.blueprint
        onStage(24, "Sketching ${fused.detectedGenre.displayLabel}...", blueprint.thinkingSummary)

        // Stage 2: Multi-Engine Routing (BYOK Nano Banana 3 -> Silent Quota Fallback -> $0.00 Cloudflare 2026 Roster)
        val routed = router.routeAndGenerate(
            blueprint = blueprint,
            aspect = aspect,
            referenceImagePath = referenceImagePath,
            preferredModelOrder = fused.modelRoutingOrder,
            onStage = { pct, label -> onStage(pct, label, blueprint.thinkingSummary) }
        )

        return routed.map { out ->
            LuminaGenerationResult(
                file = out.file,
                blueprint = blueprint,
                backendModel = out.backendModel,
                tierLabel = out.tierLabel,
                provenanceChip = "Engine: $DISPLAY_NAME • Core: ${out.backendModel}",
                usedSilentQuotaFallback = out.usedSilentQuotaFallback
            )
        }
    }

    suspend fun auditAndUpgradePrompt(
        imageFile: File,
        originalPrompt: String
    ): VisionAuditCritique = refiner.critiqueAndUpgrade(imageFile, originalPrompt)

    companion object {
        const val ENGINE_ID = "lumina_apex_x"
        const val DISPLAY_NAME = "LUMINA APEX-X"
        const val SUBTITLE = "Super Mixed Vision Engine • Deep-Think + Multi-Engine"
    }
}
