package com.example.multimodal.image

import com.example.fusion.CarbonThinkingTier
import com.example.fusion.CarbonThinkingTrace
import org.json.JSONArray
import org.json.JSONObject

enum class VisualThinkingMode(
    val wireName: String,
    val displayLabel: String,
    val shortBadge: String,
    val summary: String
) {
    NORMAL_VISUAL(
        wireName = "NORMAL_VISUAL",
        displayLabel = "Normal Visual Mode",
        shortBadge = "Normal Visual",
        summary = "Fast intent pass + direct FLUX prompt compile."
    ),
    HIGH_VISUAL(
        wireName = "HIGH_VISUAL",
        displayLabel = "High Visual Mode",
        shortBadge = "High Visual",
        summary = "Enriched lighting, lens framing & anatomy cues."
    ),
    CRITICAL_VISUAL(
        wireName = "CRITICAL_VISUAL",
        displayLabel = "Critical Visual Mode",
        shortBadge = "Critical Visual",
        summary = "Full scene graph + typography layout + QA rubric."
    ),
    SUPER_CRITICAL_VISUAL(
        wireName = "SUPER_CRITICAL_VISUAL",
        displayLabel = "Super Critical Visual Mode",
        shortBadge = "Super Critical",
        summary = "Deep multi-layer spatial audit + subject lock + micro-texture."
    ),
    MAXIMUM_VISUAL(
        wireName = "MAXIMUM_VISUAL",
        displayLabel = "Maximum Visual Mode",
        shortBadge = "Maximum Visual",
        summary = "High-effort Visual Director + Vision QA verification."
    ),
    ULTIMATE_MAXIMUM_VISUAL(
        wireName = "ULTIMATE_MAXIMUM_VISUAL",
        displayLabel = "Ultimate Maximum Visual Mode",
        shortBadge = "Ultimate Max",
        summary = "Max Director depth + Vision QA + auto-refinement loop."
    );

    companion object {
        fun fromWire(raw: String?): VisualThinkingMode =
            entries.firstOrNull { it.wireName.equals(raw?.trim(), ignoreCase = true) }
                ?: CRITICAL_VISUAL
    }
}

enum class CarbonImageRoutingMode(
    val wireName: String,
    val displayLabel: String,
    val isPaidTier: Boolean
) {
    AUTO("auto", "Auto Carbon Fusion", false),
    CF_FLUX_SCHNELL("cf_flux_schnell", "FLUX 1 Schnell (Free)", false),
    CF_FLUX2_KLEIN("cf_flux2_klein", "FLUX.2 Klein (Free)", false),
    CF_FLUX2_KLEIN_9B("cf_flux2_klein_9b", "FLUX.2 Klein 9B (Deep)", false),
    CF_FLUX2_DEV("cf_flux2_dev", "FLUX.2 Dev (Free)", false),
    CF_LUCID_ORIGIN("cf_lucid_origin", "Lucid Origin (Free)", false),
    GPT_IMAGE_2_6("gpt_image_2_6", "GPT Image 2.6", true),
    NANO_BANANA_3("nano_banana_3", "Nano Banana 3", true),
    IDEOGRAM_4_6("ideogram_4_6", "Ideogram 4.6", true),
    FLUX_3_1("flux_3_1", "BFL FLUX 3.1", true),
    RECRAFT_V4_1("recraft_v4_1", "Recraft V4.1 Vector", true),
    META_MUSE_IMAGE_2("meta_muse_image_2", "Meta Muse 2", true),
    KLING_IMAGE_4("kling_image_4", "Kling Image 4.0", true),
    SEEDREAM_5_5("seedream_5_5", "Seedream 5.5", true),
    PARALLEL_COMPARE("parallel_compare", "Compare Free 2x/3x", false);

    companion object {
        fun fromWire(raw: String?): CarbonImageRoutingMode =
            entries.firstOrNull { it.wireName.equals(raw?.trim(), ignoreCase = true) } ?: AUTO
    }
}

enum class CarbonImageReferenceRole(val wireName: String, val displayLabel: String) {
    SUBJECT("subject", "Subject"),
    FACE("face", "Face"),
    GARMENT("garment", "Garment"),
    STYLE("style", "Style"),
    POSE("pose", "Pose"),
    COMPOSITION("composition", "Composition"),
    TEXTURE("texture", "Texture"),
    LIGHTING("lighting", "Lighting"),
    BACKGROUND("background", "Background"),
    PRODUCT("product", "Product"),
    MASK("mask", "Mask");

    companion object {
        fun fromWire(raw: String?): CarbonImageReferenceRole =
            entries.firstOrNull { it.wireName.equals(raw?.trim(), ignoreCase = true) } ?: SUBJECT
    }
}

data class StructuredPromptSpec(
    val subject: String = "",
    val pose: String = "",
    val lighting: String = "",
    val lens: String = "",
    val cameraAngle: String = "",
    val mood: String = ""
) {
    val isEmpty: Boolean
        get() = subject.isBlank() && pose.isBlank() && lighting.isBlank() &&
            lens.isBlank() && cameraAngle.isBlank() && mood.isBlank()

    fun toRequestJson(): JSONObject = JSONObject().apply {
        if (subject.isNotBlank()) put("subject", subject.trim())
        if (pose.isNotBlank()) put("pose", pose.trim())
        if (lighting.isNotBlank()) put("lighting", lighting.trim())
        if (lens.isNotBlank()) put("lens", lens.trim())
        if (cameraAngle.isNotBlank()) put("camera_angle", cameraAngle.trim())
        if (mood.isNotBlank()) put("mood", mood.trim())
    }

    fun toComposerPrompt(): String = listOfNotNull(
        subject.trim().takeIf { it.isNotEmpty() },
        pose.trim().takeIf { it.isNotEmpty() }?.let { "pose: $it" },
        lighting.trim().takeIf { it.isNotEmpty() }?.let { "lighting: $it" },
        lens.trim().takeIf { it.isNotEmpty() }?.let { "lens: $it" },
        cameraAngle.trim().takeIf { it.isNotEmpty() }?.let { "camera angle: $it" },
        mood.trim().takeIf { it.isNotEmpty() }?.let { "mood: $it" }
    ).joinToString(", ")

    companion object {
        fun fromJson(obj: JSONObject?): StructuredPromptSpec = if (obj == null) {
            StructuredPromptSpec()
        } else {
            StructuredPromptSpec(
                subject = obj.optString("subject"),
                pose = obj.optString("pose"),
                lighting = obj.optString("lighting"),
                lens = obj.optString("lens"),
                cameraAngle = obj.optString("camera_angle"),
                mood = obj.optString("mood")
            )
        }
    }
}

data class ProTuningConfig(
    val seed: Long? = null,
    val seedLocked: Boolean = false,
    val steps: Int = 8,
    val guidance: Float = 4.5f,
    val strength: Float = 0.72f,
    val negativePrompt: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        if (seed != null) put("seed", seed)
        put("seed_locked", seedLocked)
        put("steps", steps)
        put("guidance", guidance.toDouble())
        put("strength", strength.toDouble())
        put("negative_prompt", negativePrompt)
    }

    companion object {
        fun fromJson(obj: JSONObject?): ProTuningConfig = if (obj == null) {
            ProTuningConfig()
        } else {
            ProTuningConfig(
                seed = if (obj.has("seed") && !obj.isNull("seed")) obj.optLong("seed") else null,
                seedLocked = obj.optBoolean("seed_locked", false),
                steps = obj.optInt("steps", 8).coerceIn(1, 50),
                guidance = obj.optDouble("guidance", 4.5).toFloat().coerceIn(1f, 20f),
                strength = obj.optDouble("strength", 0.72).toFloat().coerceIn(0.05f, 1f),
                negativePrompt = obj.optString("negative_prompt")
            )
        }
    }
}

data class IndicTranslationResult(
    val originalText: String,
    val translatedText: String,
    val sourceLanguage: String,
    val sourceCode: String,
    val targetLanguage: String,
    val wasTranslated: Boolean,
    val preservedExactTexts: List<String>,
    val modelUsed: String
) {
    companion object {
        fun fromJson(obj: JSONObject): IndicTranslationResult = IndicTranslationResult(
            originalText = obj.optString("original_text"),
            translatedText = obj.optString("translated_text"),
            sourceLanguage = obj.optString("source_language", "English"),
            sourceCode = obj.optString("source_code", "eng_Latn"),
            targetLanguage = obj.optString("target_language", "English"),
            wasTranslated = obj.optBoolean("was_translated", false),
            preservedExactTexts = obj.optJSONArray("preserved_exact_texts").toStrings(),
            modelUsed = obj.optString("model_used", "passthrough")
        )
    }
}

data class DetectedObjectBox(
    val label: String,
    val xMin: Float,
    val yMin: Float,
    val xMax: Float,
    val yMax: Float
) {
    val centerX: Float get() = ((xMin + xMax) * 0.5f).coerceIn(0f, 1f)
    val centerY: Float get() = ((yMin + yMax) * 0.5f).coerceIn(0f, 1f)
}

data class CarbonImageReference(
    val id: String = java.util.UUID.randomUUID().toString(),
    val localPath: String,
    val role: CarbonImageReferenceRole = CarbonImageReferenceRole.SUBJECT,
    val mimeType: String = "image/png",
    val label: String? = null,
    val subjectId: String? = null,
    val dataBase64: String? = null
) {
    fun toRequestJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("role", role.wireName)
        put("mime_type", mimeType)
        if (!label.isNullOrBlank()) put("label", label)
        if (!subjectId.isNullOrBlank()) put("subject_id", subjectId)
        if (!dataBase64.isNullOrBlank()) put("image_base64", dataBase64)
    }
}

data class CarbonImageProviderInfo(
    val provider: String,
    val displayName: String,
    val defaultModelId: String,
    val tier: String,
    val secretEnvName: String,
    val configured: Boolean,
    val resolutions: List<String>,
    val maxResolution: String,
    val maxReferenceImages: Int,
    val supportsTransparentPng: Boolean,
    val supportsSvgVector: Boolean,
    val supportsMaskEdit: Boolean,
    val supportsLayerDecompose: Boolean,
    val notes: String
) {
    val isTier0Free: Boolean get() = tier == "tier_0_free"

    companion object {
        fun fromJson(obj: JSONObject): CarbonImageProviderInfo = CarbonImageProviderInfo(
            provider = obj.optString("provider"),
            displayName = obj.optString("display_name", obj.optString("provider")),
            defaultModelId = obj.optString("default_model_id"),
            tier = obj.optString("tier", "paid_api"),
            secretEnvName = obj.optString("secret_env_name"),
            configured = obj.optBoolean("configured", false),
            resolutions = obj.optJSONArray("resolutions").toStrings(),
            maxResolution = obj.optString("max_resolution", "1K"),
            maxReferenceImages = obj.optInt("max_reference_images", 1),
            supportsTransparentPng = obj.optBoolean("supports_transparent_png", false),
            supportsSvgVector = obj.optBoolean("supports_svg_vector", false),
            supportsMaskEdit = obj.optBoolean("supports_mask_edit", false),
            supportsLayerDecompose = obj.optBoolean("supports_layer_decompose", false),
            notes = obj.optString("notes")
        )
    }
}

data class CarbonImageProvidersSnapshot(
    val tier0FreeActive: Boolean,
    val configuredPaidProviderCount: Int,
    val providers: List<CarbonImageProviderInfo>
) {
    companion object {
        fun fromJson(obj: JSONObject): CarbonImageProvidersSnapshot {
            val arr = obj.optJSONArray("providers") ?: JSONArray()
            val list = buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(CarbonImageProviderInfo.fromJson(it)) }
                }
            }
            return CarbonImageProvidersSnapshot(
                tier0FreeActive = obj.optBoolean("tier_0_free_active", true),
                configuredPaidProviderCount = obj.optInt("configured_paid_provider_count", 0),
                providers = list
            )
        }
    }
}

data class CarbonImageCostEstimate(
    val provider: String,
    val modelId: String,
    val tier: String,
    val resolution: String,
    val imageCount: Int,
    val unitCostUsd: Double,
    val estimatedCostUsd: Double,
    val billingNotes: String,
    val retentionWarning: String? = null
) {
    val isFree: Boolean get() = tier == "tier_0_free" || estimatedCostUsd <= 0.0

    companion object {
        fun fromJson(obj: JSONObject): CarbonImageCostEstimate = CarbonImageCostEstimate(
            provider = obj.optString("provider"),
            modelId = obj.optString("model_id"),
            tier = obj.optString("tier", "tier_0_free"),
            resolution = obj.optString("resolution", "1K"),
            imageCount = obj.optInt("image_count", 1),
            unitCostUsd = obj.optDouble("unit_cost_usd", 0.0),
            estimatedCostUsd = obj.optDouble("estimated_cost_usd", 0.0),
            billingNotes = obj.optString("billing_notes"),
            retentionWarning = obj.optString("retention_warning").ifBlank { null }
        )
    }
}

data class CarbonImageBlueprint(
    val thinkingMode: VisualThinkingMode,
    val detectedLanguage: String,
    val intent: String,
    val title: String,
    val styleDirection: String,
    val cameraFraming: String,
    val directorPlan: String,
    val lightingRig: String,
    val materials: List<String>,
    val negativeSpaceZones: List<String>,
    val exactTypographyTexts: List<String>,
    val nonLatinTypographyDetected: Boolean,
    val masterPromptEn: String,
    val negativePrompt: String,
    val qualityRubric: List<String>,
    val thinkEngineUsed: String,
    val rawJson: String,
    val thinkingTier: CarbonThinkingTier = CarbonThinkingTier.fromLegacyVisualMode(thinkingMode),
    val thinkingTrace: CarbonThinkingTrace? = null
) {
    companion object {
        fun fromJson(obj: JSONObject): CarbonImageBlueprint {
            val brief = obj.optJSONObject("creative_brief") ?: JSONObject()
            val scene = obj.optJSONObject("scene_graph") ?: JSONObject()
            val mat = obj.optJSONObject("material_lighting") ?: JSONObject()
            val typo = obj.optJSONObject("typography") ?: JSONObject()
            val blocks = typo.optJSONArray("blocks") ?: JSONArray()
            val exactTexts = buildList {
                for (i in 0 until blocks.length()) {
                    blocks.optJSONObject(i)?.optString("exact_text")?.takeIf { it.isNotBlank() }?.let { add(it) }
                }
            }
            var hasNonLatin = false
            for (i in 0 until blocks.length()) {
                if (blocks.optJSONObject(i)?.optBoolean("is_non_latin", false) == true) {
                    hasNonLatin = true
                }
            }
            val parsedMode = VisualThinkingMode.fromWire(obj.optString("thinking_mode"))
            val parsedTier = obj.optString("thinking_tier").takeIf { it.isNotBlank() }
                ?.let { CarbonThinkingTier.fromWire(it) }
                ?: CarbonThinkingTier.fromLegacyVisualMode(parsedMode)
            val parsedTrace = obj.optJSONObject("thinking_trace")?.let { CarbonThinkingTrace.fromJson(it) }
            return CarbonImageBlueprint(
                thinkingMode = parsedMode,
                detectedLanguage = obj.optString("detected_language", "English"),
                intent = obj.optString("intent", "cinematic_still"),
                title = brief.optString("title"),
                styleDirection = brief.optString("style_direction"),
                cameraFraming = brief.optString("camera_framing"),
                directorPlan = obj.optString("director_plan"),
                lightingRig = mat.optString("lighting_rig"),
                materials = mat.optJSONArray("materials").toStrings(),
                negativeSpaceZones = scene.optJSONArray("negative_space_zones").toStrings(),
                exactTypographyTexts = exactTexts,
                nonLatinTypographyDetected = hasNonLatin,
                masterPromptEn = obj.optString("master_prompt_en"),
                negativePrompt = obj.optString("negative_prompt"),
                qualityRubric = obj.optJSONArray("quality_rubric").toStrings(),
                thinkEngineUsed = obj.optString("think_engine_used", "Visual Director"),
                rawJson = obj.toString(),
                thinkingTier = parsedTier,
                thinkingTrace = parsedTrace
            )
        }
    }
}

data class CarbonImageQaReport(
    val auditorMode: String,
    val binaryValid: Boolean,
    val mimeType: String,
    val overallScore: Int,
    val subjectClarity: Int,
    val anatomyAccuracy: Int,
    val typographyAccuracy: Int,
    val compositionLighting: Int,
    val nonLatinTextDetected: Boolean,
    val recommendAndroidCanvasOverlay: Boolean,
    val defects: List<String>,
    val surgicalCorrectionPrompt: String? = null,
    val recommendedCorrectionMode: String? = null,
    val detectedObjects: List<DetectedObjectBox> = emptyList(),
    val summary: String
) {
    companion object {
        fun fromJson(obj: JSONObject): CarbonImageQaReport {
            val sub = obj.optJSONObject("sub_scores") ?: JSONObject()
            val objArr = obj.optJSONArray("detected_objects") ?: JSONArray()
            val detected = buildList {
                for (i in 0 until objArr.length()) {
                    val item = objArr.optJSONObject(i) ?: continue
                    val label = item.optString("label").trim().ifBlank { continue }
                    val box = item.optJSONArray("box")
                    val x0 = box?.optDouble(0, 0.2)?.toFloat()?.coerceIn(0f, 1f) ?: 0.2f
                    val y0 = box?.optDouble(1, 0.2)?.toFloat()?.coerceIn(0f, 1f) ?: 0.2f
                    val x1 = box?.optDouble(2, 0.8)?.toFloat()?.coerceIn(0f, 1f) ?: 0.8f
                    val y1 = box?.optDouble(3, 0.8)?.toFloat()?.coerceIn(0f, 1f) ?: 0.8f
                    add(DetectedObjectBox(label = label, xMin = x0, yMin = y0, xMax = x1, yMax = y1))
                }
            }
            return CarbonImageQaReport(
                auditorMode = obj.optString("auditor_mode", "DETERMINISTIC_BINARY_AUDIT"),
                binaryValid = obj.optBoolean("binary_valid", true),
                mimeType = obj.optString("mime_type", "image/png"),
                overallScore = obj.optInt("overall_score", 85),
                subjectClarity = sub.optInt("subject_clarity", 85),
                anatomyAccuracy = sub.optInt("anatomy_accuracy", 85),
                typographyAccuracy = sub.optInt("typography_accuracy", 85),
                compositionLighting = sub.optInt("composition_lighting", 85),
                nonLatinTextDetected = obj.optBoolean("non_latin_text_detected", false),
                recommendAndroidCanvasOverlay = obj.optBoolean("recommend_android_canvas_overlay", false),
                defects = obj.optJSONArray("defects").toStrings(),
                surgicalCorrectionPrompt = obj.optString("surgical_correction_prompt").ifBlank { null },
                recommendedCorrectionMode = obj.optString("recommended_correction_mode").ifBlank { null },
                detectedObjects = detected,
                summary = obj.optString("summary")
            )
        }
    }
}

data class CarbonImagePlanResult(
    val tier0FreeAvailable: Boolean,
    val recommendedProvider: String?,
    val blueprint: CarbonImageBlueprint,
    val costMatrix: List<CarbonImageCostEstimate>,
    val requirementWarnings: List<String>,
    val zeroSpendNotice: String
)

data class CarbonImageSavedArtifact(
    val localPath: String,
    val mimeType: String,
    val isSvg: Boolean,
    val svgPath: String? = null,
    val layerRole: String? = null,
    val retentionWarning: String? = null
)

data class CarbonImageGenerateResult(
    val provider: String,
    val modelId: String,
    val tier: String,
    val estimatedCostUsd: Double,
    val requirementWarnings: List<String>,
    val blueprint: CarbonImageBlueprint?,
    val savedArtifacts: List<CarbonImageSavedArtifact>,
    val parallelCandidates: List<SuperMixRenderCandidate> = emptyList(),
    val fusedEngineSummary: String = ""
)

data class CarbonImageDualFusionPlan(
    val fastPlan: CarbonImagePlanResult,
    val deepPlan: CarbonImagePlanResult?,
    val mergedPlan: CarbonImagePlanResult,
    val usedDeepFallback: Boolean,
    val fastLatencyMs: Long,
    val deepLatencyMs: Long,
    val fusedBrainLabel: String
)

data class CarbonImageVersion(
    val versionId: String,
    val label: String,
    val prompt: String,
    val provider: String,
    val modelId: String,
    val localImagePath: String,
    val svgFilePath: String? = null,
    val mimeType: String = "image/png",
    val estimatedCostUsd: Double = 0.0,
    val qaScore: Int? = null,
    val qaSummary: String? = null,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("version_id", versionId)
        put("label", label)
        put("prompt", prompt)
        put("provider", provider)
        put("model_id", modelId)
        put("local_image_path", localImagePath)
        if (!svgFilePath.isNullOrBlank()) put("svg_file_path", svgFilePath)
        put("mime_type", mimeType)
        put("estimated_cost_usd", estimatedCostUsd)
        if (qaScore != null) put("qa_score", qaScore)
        if (!qaSummary.isNullOrBlank()) put("qa_summary", qaSummary)
        put("created_at_ms", createdAtMs)
    }

    companion object {
        fun fromJson(obj: JSONObject): CarbonImageVersion = CarbonImageVersion(
            versionId = obj.optString("version_id"),
            label = obj.optString("label", "v1"),
            prompt = obj.optString("prompt"),
            provider = obj.optString("provider"),
            modelId = obj.optString("model_id"),
            localImagePath = obj.optString("local_image_path"),
            svgFilePath = obj.optString("svg_file_path").ifBlank { null },
            mimeType = obj.optString("mime_type", "image/png"),
            estimatedCostUsd = obj.optDouble("estimated_cost_usd", 0.0),
            qaScore = if (obj.has("qa_score")) obj.optInt("qa_score") else null,
            qaSummary = obj.optString("qa_summary").ifBlank { null },
            createdAtMs = obj.optLong("created_at_ms", 0L)
        )
    }
}

data class CarbonSubjectSheet(
    val subjectId: String,
    val name: String,
    val primaryImagePath: String,
    val description: String,
    val compatibleWithChronosVideo: Boolean = true,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("subject_id", subjectId)
        put("name", name)
        put("primary_image_path", primaryImagePath)
        put("description", description)
        put("compatible_with_chronos_video", compatibleWithChronosVideo)
        put("created_at_ms", createdAtMs)
    }

    companion object {
        fun fromJson(obj: JSONObject): CarbonSubjectSheet = CarbonSubjectSheet(
            subjectId = obj.optString("subject_id"),
            name = obj.optString("name"),
            primaryImagePath = obj.optString("primary_image_path"),
            description = obj.optString("description"),
            compatibleWithChronosVideo = obj.optBoolean("compatible_with_chronos_video", true),
            createdAtMs = obj.optLong("created_at_ms", 0L)
        )
    }
}

data class CarbonImageProject(
    val projectId: String,
    val title: String,
    val aspectRatio: String,
    val totalSpentUsd: Double,
    val versions: List<CarbonImageVersion>,
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    val latestVersion: CarbonImageVersion? get() = versions.lastOrNull()

    fun toJson(): JSONObject = JSONObject().apply {
        put("project_id", projectId)
        put("title", title)
        put("aspect_ratio", aspectRatio)
        put("total_spent_usd", totalSpentUsd)
        put("updated_at_ms", updatedAtMs)
        put("versions", JSONArray().apply { versions.forEach { put(it.toJson()) } })
    }

    companion object {
        fun fromJson(obj: JSONObject): CarbonImageProject {
            val vArr = obj.optJSONArray("versions") ?: JSONArray()
            val vers = buildList {
                for (i in 0 until vArr.length()) {
                    vArr.optJSONObject(i)?.let { add(CarbonImageVersion.fromJson(it)) }
                }
            }
            return CarbonImageProject(
                projectId = obj.optString("project_id"),
                title = obj.optString("title"),
                aspectRatio = obj.optString("aspect_ratio", "1:1"),
                totalSpentUsd = obj.optDouble("total_spent_usd", 0.0),
                versions = vers,
                updatedAtMs = obj.optLong("updated_at_ms", 0L)
            )
        }
    }
}

class CarbonImageBillingGuardException(
    val estimatedCostUsd: Double,
    val costEstimate: CarbonImageCostEstimate?,
    message: String
) : Exception(message)

internal fun JSONArray?.toStrings(): List<String> {
    if (this == null) return emptyList()
    return buildList {
        for (i in 0 until length()) {
            val v = optString(i)
            if (v.isNotBlank()) add(v)
        }
    }
}
