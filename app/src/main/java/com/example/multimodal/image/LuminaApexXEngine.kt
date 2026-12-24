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
    private val gatewayBaseUrlProvider: () -> String,
    private val authCredentialProvider: (suspend (forceRefresh: Boolean) -> com.example.providers.GatewayAuthCredential?)? = null
) {
    private val director = LuminaSuperMixedFusionDirector(context)
    private val router = ImageProviderRouter(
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
    private val refiner = VisionQualityRefiner(context)

    suspend fun generate(
        rawPrompt: String,
        aspectRatioLabel: String,
        styleHint: String? = null,
        referenceImagePath: String? = null,
        thinkingLevel: com.example.data.models.ThinkingLevelOption = com.example.data.models.ThinkingLevelOption.AUTO_3_GEAR,
        selectedModelId: String = ImageProviderRouter.LUMINA_MODEL_AUTO,
        onStage: suspend (progress: Int, statusLabel: String, thinkingBrief: String?) -> Unit = { _, _, _ -> }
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

        // Stage 2: Multi-Engine Routing (Nano Banana :generateContent -> Cloudflare 2026 Roster -> Pollinations Flux)
        var routed = router.routeAndGenerate(
            blueprint = blueprint,
            aspect = aspect,
            referenceImagePath = referenceImagePath,
            preferredModelOrder = fused.modelRoutingOrder,
            thinkingLevel = thinkingLevel,
            selectedModelId = selectedModelId,
            onStage = { pct, label -> onStage(pct, label, blueprint.thinkingSummary) }
        )

        // Stage 3: Vision self-audit + strict max 1 auto-retry on HIGH / EXTREME_SUPER_POWERFUL
        var activeBlueprint = blueprint
        val shouldSelfAudit = routed.isSuccess &&
            (thinkingLevel == com.example.data.models.ThinkingLevelOption.HIGH ||
                thinkingLevel == com.example.data.models.ThinkingLevelOption.EXTREME_SUPER_POWERFUL) &&
            fused.qualityRubric.isNotBlank()
        if (shouldSelfAudit) {
            val firstOut = routed.getOrThrow()
            var retriesUsed = 0
            if (retriesUsed < VisionQualityRefiner.MAX_AUTO_RETRIES) {
                val critique = refiner.critiqueAndUpgrade(
                    imageFile = firstOut.file,
                    originalPrompt = activeBlueprint.masterPromptEn,
                    qualityRubric = fused.qualityRubric
                )
                val usedRealVision = critique.auditorUsed != "Local Refiner"
                if (usedRealVision && (!critique.passesRubric || critique.qualityScore < VisionQualityRefiner.AUTO_RETRY_SCORE_THRESHOLD)) {
                    retriesUsed++
                    onStage(88, "Refining image via Vision Audit (score ${critique.qualityScore}/10)...", critique.detectedDefects)
                    val upgradedBlueprint = activeBlueprint.copy(
                        masterPromptEn = critique.upgradedPrompt,
                        thinkingSummary = "${activeBlueprint.thinkingSummary} • Audit fix: ${critique.detectedDefects}".take(200)
                    )
                    val retryOut = router.routeAndGenerate(
                        blueprint = upgradedBlueprint,
                        aspect = aspect,
                        referenceImagePath = referenceImagePath,
                        preferredModelOrder = fused.modelRoutingOrder,
                        thinkingLevel = thinkingLevel,
                        selectedModelId = selectedModelId,
                        onStage = { pct, label -> onStage(maxOf(88, pct), label, upgradedBlueprint.thinkingSummary) }
                    )
                    if (retryOut.isSuccess) {
                        routed = retryOut
                        activeBlueprint = upgradedBlueprint
                    }
                }
            }
        }

        return routed.map { out ->
            val tierSuffix = if (out.tierLabel.isNotBlank()) " • ${out.tierLabel}" else ""
            LuminaGenerationResult(
                file = out.file,
                blueprint = activeBlueprint,
                backendModel = out.backendModel,
                tierLabel = out.tierLabel,
                provenanceChip = "${out.backendModel}$tierSuffix",
                usedSilentQuotaFallback = out.usedSilentQuotaFallback
            )
        }
    }

    suspend fun auditAndUpgradePrompt(
        imageFile: File,
        originalPrompt: String,
        qualityRubric: String? = null
    ): VisionAuditCritique = refiner.critiqueAndUpgrade(imageFile, originalPrompt, qualityRubric)

    companion object {
        const val ENGINE_ID = "lumina_apex_x"
        const val DISPLAY_NAME = "LUMINA APEX-X"
        const val SUBTITLE = "Super Mixed Vision Engine • Deep-Think + Multi-Engine"
    }
}
