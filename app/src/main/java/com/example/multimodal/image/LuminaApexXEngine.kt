package com.example.multimodal.image

import android.content.Context
import com.example.security.SecureCredentialStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

data class LuminaGenerationResult(
    val file: File,
    val blueprint: VisualBlueprint,
    val backendModel: String,
    val tierLabel: String,
    val provenanceChip: String,
    val usedSilentQuotaFallback: Boolean,
    val parallelCandidates: List<SuperMixRenderCandidate> = emptyList(),
    val fusedSummary: String = "",
    val actualWidth: Int = 0,
    val actualHeight: Int = 0,
    val requestedWidth: Int = 0,
    val requestedHeight: Int = 0,
    val latencyMs: Long = 0L,
    val polishApplied: Boolean = false,
    val usedNeuronsQuotaFallback: Boolean = false,
    val quotaFallbackNotice: String? = null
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
        resolutionTier: String = "1K",
        outputFormat: String = "png",
        transparentBg: Boolean = false,
        exactText: String? = null,
        autoAdaptiveThinking: Boolean = true,
        enableMultiEngineCompare: Boolean = false,
        studioPolishEnabled: Boolean? = null,
        onStage: suspend (progress: Int, statusLabel: String, thinkingBrief: String?) -> Unit = { _, _, _ -> }
    ): Result<LuminaGenerationResult> {
        val genStartMs = System.currentTimeMillis()
        val aspect = LuminaAspectSpec.fromLabel(aspectRatioLabel)
        val effectiveLevel = if (autoAdaptiveThinking || thinkingLevel == com.example.data.models.ThinkingLevelOption.AUTO_3_GEAR) {
            com.example.fusion.CarbonThinkingTier.resolveAutoTier(
                prompt = rawPrompt,
                hasReferences = !referenceImagePath.isNullOrBlank(),
                exactText = exactText
            ).toThinkingLevelOption()
        } else {
            thinkingLevel
        }

        val enrichedPrompt = buildString {
            append(rawPrompt.trim())
            if (!exactText.isNullOrBlank()) {
                append(", include exact crisp legible text \"")
                append(exactText.trim())
                append("\"")
            }
            if (transparentBg) {
                append(", isolated centered subject on clean solid neutral background for easy cutout")
            }
            if (outputFormat.equals("svg", ignoreCase = true)) {
                append(", clean minimalist flat vector illustration with crisp geometric edges")
            }
        }

        val scaledAspect = when (resolutionTier.uppercase()) {
            "4K" -> aspect.copy(
                width = ImageProviderRouter.alignMultipleOf16((aspect.width * 1.5f).toInt(), maxDim = 1536),
                height = ImageProviderRouter.alignMultipleOf16((aspect.height * 1.5f).toInt(), maxDim = 1536)
            )
            "2K" -> aspect.copy(
                width = ImageProviderRouter.alignMultipleOf16((aspect.width * 1.25f).toInt(), maxDim = 1408),
                height = ImageProviderRouter.alignMultipleOf16((aspect.height * 1.25f).toInt(), maxDim = 1408)
            )
            else -> aspect
        }
        val effectiveAspect = if (selectedModelId == ImageProviderRouter.GEMINI_BYOK_MODEL_SELECTION) {
            scaledAspect
        } else {
            ImageProviderRouter.capAspectForFreeTier(scaledAspect, effectiveLevel)
        }

        // Stage 1: Parallel Dual-Depth Visual Brain (Fast L1-L2 || Deep L5-L7 Omni-Fusion)
        onStage(10, "Dual-Depth Visual Fusion (L1–L2 || ${effectiveLevel.shortLabel})...", null)
        val fused = supervisorScope {
            val fastDeferred = async {
                director.directFused(
                    rawPrompt = enrichedPrompt,
                    styleHint = styleHint,
                    aspectRatioLabel = aspect.label,
                    hasReferenceImage = !referenceImagePath.isNullOrBlank(),
                    thinkingLevel = com.example.data.models.ThinkingLevelOption.NORMAL
                )
            }
            val deepDeferred = async {
                try {
                    withTimeoutOrNull(14_000L) {
                        director.directFused(
                            rawPrompt = enrichedPrompt,
                            styleHint = styleHint,
                            aspectRatioLabel = aspect.label,
                            hasReferenceImage = !referenceImagePath.isNullOrBlank(),
                            thinkingLevel = effectiveLevel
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
                    blueprint = deepDir.blueprint.copy(
                        thinkingSummary = "${deepDir.blueprint.thinkingSummary} • Dual-Brain fused".take(200)
                    ),
                    modelRoutingOrder = (deepDir.modelRoutingOrder + fastDir.modelRoutingOrder).distinct()
                )
            } else {
                fastDir
            }
        }
        val blueprint = fused.blueprint
        onStage(24, "Sketching ${fused.detectedGenre.displayLabel}...", blueprint.thinkingSummary)

        // Stage 2: Single-Model Auto Routing by default; 2-Engine Compare ONLY when opted in
        val useMultiCompare = enableMultiEngineCompare ||
            selectedModelId == ImageProviderRouter.LUMINA_MODEL_PARALLEL_COMPARE
        var capturedCandidates: List<SuperMixRenderCandidate> = emptyList()
        var capturedSummary = ""
        var routed: Result<RoutedImageOutput> = if (useMultiCompare) {
            val superMix = router.routeAndGenerateSuperMix(
                blueprint = blueprint,
                aspect = effectiveAspect,
                referenceImagePath = referenceImagePath,
                preferredModelOrder = fused.modelRoutingOrder,
                thinkingLevel = effectiveLevel,
                enableMultiEngineCompare = true,
                onStage = { pct, label -> onStage(pct, label, blueprint.thinkingSummary) }
            )
            superMix.map { sm ->
                capturedCandidates = sm.candidates
                capturedSummary = sm.fusedSummary
                sm.winner
            }
        } else {
            router.routeAndGenerate(
                blueprint = blueprint,
                aspect = effectiveAspect,
                referenceImagePath = referenceImagePath,
                preferredModelOrder = fused.modelRoutingOrder,
                thinkingLevel = effectiveLevel,
                selectedModelId = selectedModelId,
                onStage = { pct, label -> onStage(pct, label, blueprint.thinkingSummary) }
            )
        }

        // Stage 3: Vision self-audit retry disabled in NORMAL/THINKING/AUTO; max 1 retry ONLY in EXTREME_SUPER_POWERFUL
        var activeBlueprint = blueprint
        val allowVisionAutoRetry = effectiveLevel == com.example.data.models.ThinkingLevelOption.EXTREME_SUPER_POWERFUL
        val hasReferenceCheck = !referenceImagePath.isNullOrBlank()
        if (routed.isSuccess && (allowVisionAutoRetry || hasReferenceCheck)) {
            val firstOut = routed.getOrThrow()
            val duplicateDetected = hasReferenceCheck && isByteIdenticalEnhance(referenceImagePath, firstOut.file)
            var retriesUsed = 0
            if (retriesUsed < 1 && (allowVisionAutoRetry || duplicateDetected)) {
                val critique = if (allowVisionAutoRetry && !firstOut.usedNeuronsQuotaFallback) {
                    val auditRubric = fused.qualityRubric.ifBlank { VisionQualityRefiner.FIVE_POINT_CRITIQUE_RUBRIC }
                    refiner.critiqueAndUpgrade(
                        imageFile = firstOut.file,
                        originalPrompt = activeBlueprint.masterPromptEn,
                        qualityRubric = auditRubric
                    )
                } else {
                    null
                }
                val usedRealVision = critique != null && critique.auditorUsed != "Local Refiner"
                val needsVisionRetry = usedRealVision &&
                    (!critique.passesRubric || critique.qualityScore < VisionQualityRefiner.AUTO_RETRY_SCORE_THRESHOLD)
                if (duplicateDetected || needsVisionRetry) {
                    retriesUsed++
                    val retryReason = if (duplicateDetected) {
                        "Output matched reference bytes identically — running corrective 2nd pass..."
                    } else {
                        "Refining image via 5-Point Vision Audit (score ${critique?.qualityScore}/10)..."
                    }
                    onStage(88, retryReason, critique?.detectedDefects ?: activeBlueprint.thinkingSummary)
                    val upgradedBlueprint = activeBlueprint.copy(
                        masterPromptEn = critique?.upgradedPrompt ?: activeBlueprint.masterPromptEn,
                        recommendedSteps = maxOf(activeBlueprint.recommendedSteps, ImageProviderRouter.FLUX_2_DEV_DEFAULT_STEPS).coerceIn(4, 28),
                        thinkingSummary = if (critique != null) {
                            "${activeBlueprint.thinkingSummary} • Audit fix: ${critique.detectedDefects}".take(200)
                        } else {
                            activeBlueprint.thinkingSummary
                        }
                    )
                    val retrySeed = (((System.nanoTime() xor upgradedBlueprint.masterPromptEn.hashCode().toLong()) and 0x7FFFFFFFL).toInt())
                        .coerceAtLeast(1)
                    val retryOut = router.routeAndGenerate(
                        blueprint = upgradedBlueprint,
                        aspect = effectiveAspect,
                        referenceImagePath = if (duplicateDetected) null else referenceImagePath,
                        preferredModelOrder = fused.modelRoutingOrder,
                        thinkingLevel = effectiveLevel,
                        seed = retrySeed,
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
            val convertedFile = convertOutputFormatIfNeeded(
                sourceFile = out.file,
                outputFormat = outputFormat,
                resolutionTier = resolutionTier
            )
            val shouldPolish = LocalImagePostEnhancer.shouldDefaultPolish(out.rawModelId, studioPolishEnabled)
            val polishOutcome = LocalImagePostEnhancer.polishIfEnabled(
                sourceFile = convertedFile,
                enabled = shouldPolish,
                outputFormat = outputFormat
            )
            val finalFile = polishOutcome.file
            val totalLatencyMs = (System.currentTimeMillis() - genStartMs).coerceAtLeast(out.latencyMs).coerceAtLeast(1L)
            val tierSuffix = if (out.tierLabel.isNotBlank()) " • ${out.tierLabel}" else ""
            val bounds = BoundedBitmapDecoder.readBounds(finalFile)
            val actualW = bounds.outWidth.coerceAtLeast(0)
            val actualH = bounds.outHeight.coerceAtLeast(0)
            val dimSuffix = if (actualW > 0 && actualH > 0) " • ${actualW}x${actualH}" else ""
            val latencySuffix = if (totalLatencyMs >= 1000L) {
                " • ${String.format(java.util.Locale.US, "%.1fs", totalLatencyMs / 1000.0)}"
            } else {
                " • ${totalLatencyMs}ms"
            }
            val polishSuffix = if (polishOutcome.applied) " • Polish" else ""
            LuminaGenerationResult(
                file = finalFile,
                blueprint = activeBlueprint,
                backendModel = out.backendModel,
                tierLabel = out.tierLabel,
                provenanceChip = "${out.backendModel}$tierSuffix$dimSuffix$latencySuffix$polishSuffix",
                usedSilentQuotaFallback = out.usedSilentQuotaFallback,
                parallelCandidates = capturedCandidates,
                fusedSummary = capturedSummary,
                actualWidth = actualW,
                actualHeight = actualH,
                requestedWidth = effectiveAspect.width,
                requestedHeight = effectiveAspect.height,
                latencyMs = totalLatencyMs,
                polishApplied = polishOutcome.applied,
                usedNeuronsQuotaFallback = out.usedNeuronsQuotaFallback,
                quotaFallbackNotice = out.quotaFallbackNotice
            )
        }
    }

    private fun convertOutputFormatIfNeeded(
        sourceFile: File,
        outputFormat: String,
        resolutionTier: String
    ): File {
        val normFmt = outputFormat.trim().lowercase()
        val needsScale = resolutionTier.equals("2K", ignoreCase = true) || resolutionTier.equals("4K", ignoreCase = true)
        if (!sourceFile.exists() || (!needsScale && normFmt == "png" && sourceFile.extension.equals("png", ignoreCase = true))) {
            return sourceFile
        }
        return runCatching {
            val decoded = BoundedBitmapDecoder.decodeBoundedFile(sourceFile, maxEdgePx = 2560)
                ?: return@runCatching sourceFile
            var targetBmp = decoded
            val targetMaxDim = when (resolutionTier.uppercase()) {
                "4K" -> 2560
                "2K" -> 1600
                else -> 0
            }
            if (targetMaxDim > 0 && maxOf(decoded.width, decoded.height) < targetMaxDim) {
                val scale = targetMaxDim.toFloat() / maxOf(decoded.width, decoded.height).toFloat()
                val newW = (decoded.width * scale).toInt().coerceAtLeast(1)
                val newH = (decoded.height * scale).toInt().coerceAtLeast(1)
                val scaled = android.graphics.Bitmap.createScaledBitmap(decoded, newW, newH, true)
                if (scaled !== decoded) {
                    decoded.recycle()
                    targetBmp = scaled
                }
            }
            if (normFmt == "svg") {
                val pngBaos = java.io.ByteArrayOutputStream()
                targetBmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, pngBaos)
                val pngBytes = pngBaos.toByteArray()
                val b64 = android.util.Base64.encodeToString(pngBytes, android.util.Base64.NO_WRAP)
                val svgOut = File(sourceFile.parentFile, "${sourceFile.nameWithoutExtension}.svg")
                svgOut.writeText(
                    """<svg xmlns="http://www.w3.org/2000/svg" width="${targetBmp.width}" height="${targetBmp.height}" viewBox="0 0 ${targetBmp.width} ${targetBmp.height}"><image width="100%" height="100%" href="data:image/png;base64,$b64"/></svg>"""
                )
                if (needsScale) {
                    runCatching { sourceFile.writeBytes(pngBytes) }
                }
                targetBmp.recycle()
                return@runCatching sourceFile
            }
            val (ext, compressFmt, quality) = when (normFmt) {
                "jpeg", "jpg" -> Triple("jpg", android.graphics.Bitmap.CompressFormat.JPEG, HIGH_ENTROPY_EXPORT_QUALITY)
                "webp" -> Triple(
                    "webp",
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                        android.graphics.Bitmap.CompressFormat.WEBP_LOSSY
                    } else {
                        @Suppress("DEPRECATION")
                        android.graphics.Bitmap.CompressFormat.WEBP
                    },
                    HIGH_ENTROPY_EXPORT_QUALITY
                )
                else -> Triple("png", android.graphics.Bitmap.CompressFormat.PNG, 100)
            }
            val outFile = File(sourceFile.parentFile, "${sourceFile.nameWithoutExtension}.$ext")
            java.io.FileOutputStream(outFile).use { fos ->
                targetBmp.compress(compressFmt, quality, fos)
            }
            targetBmp.recycle()
            if (outFile.absolutePath != sourceFile.absolutePath) {
                runCatching { sourceFile.delete() }
            }
            outFile
        }.getOrDefault(sourceFile)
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
        const val HIGH_ENTROPY_EXPORT_QUALITY = 95

        internal fun computeFileSha256(file: File): String? {
            if (!file.exists() || !file.isFile || file.length() <= 0L) return null
            return runCatching {
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                file.inputStream().use { input ->
                    val buf = ByteArray(8192)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        digest.update(buf, 0, read)
                    }
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            }.getOrNull()
        }

        internal fun isByteIdenticalEnhance(referencePath: String?, outputFile: File): Boolean {
            if (referencePath.isNullOrBlank()) return false
            val refFile = File(referencePath)
            if (!refFile.exists() || !outputFile.exists()) return false
            val refHash = computeFileSha256(refFile) ?: return false
            val outHash = computeFileSha256(outputFile) ?: return false
            return refHash == outHash
        }
    }
}
