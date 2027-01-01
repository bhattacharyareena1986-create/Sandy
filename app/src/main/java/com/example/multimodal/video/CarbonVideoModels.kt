package com.example.multimodal.video

import com.example.fusion.CarbonThinkingTier
import com.example.fusion.CarbonThinkingTrace
import org.json.JSONArray
import org.json.JSONObject

enum class CarbonExecutionMode(val wireName: String, val badgeLabel: String) {
    LIVE_VIDEO_RENDER("LIVE_VIDEO_RENDER", "LIVE CLOUD VIDEO"),
    FREE_DIRECTOR_STORYBOARD_MODE("FREE_DIRECTOR_STORYBOARD_MODE", "STORYBOARD & DIRECTOR PLAN (FREE MODE)");

    companion object {
        fun fromWire(value: String?): CarbonExecutionMode =
            entries.firstOrNull { it.wireName.equals(value?.trim(), ignoreCase = true) }
                ?: FREE_DIRECTOR_STORYBOARD_MODE
    }
}

enum class CarbonJobStatus(val wireName: String, val isTerminal: Boolean, val isActiveRender: Boolean) {
    PLANNING("PLANNING", isTerminal = false, isActiveRender = true),
    AWAITING_COST_APPROVAL("AWAITING_COST_APPROVAL", isTerminal = false, isActiveRender = false),
    QUEUED("QUEUED", isTerminal = false, isActiveRender = true),
    RENDERING_DRAFT("RENDERING_DRAFT", isTerminal = false, isActiveRender = true),
    AWAITING_UPSCALE_APPROVAL("AWAITING_UPSCALE_APPROVAL", isTerminal = false, isActiveRender = false),
    RENDERING_FINAL("RENDERING_FINAL", isTerminal = false, isActiveRender = true),
    AUDITING("AUDITING", isTerminal = false, isActiveRender = true),
    COMPLETED("COMPLETED", isTerminal = true, isActiveRender = false),
    FAILED("FAILED", isTerminal = true, isActiveRender = false),
    CANCELLED("CANCELLED", isTerminal = true, isActiveRender = false),
    CONTENT_BLOCKED("CONTENT_BLOCKED", isTerminal = true, isActiveRender = false);

    companion object {
        fun fromWire(value: String?): CarbonJobStatus =
            entries.firstOrNull { it.wireName.equals(value?.trim(), ignoreCase = true) } ?: QUEUED
    }
}

enum class CarbonReferenceType(val wireName: String) {
    IMAGE("image"),
    VIDEO("video"),
    AUDIO("audio");

    companion object {
        fun fromWire(value: String?): CarbonReferenceType =
            entries.firstOrNull { it.wireName.equals(value?.trim(), ignoreCase = true) } ?: IMAGE
    }
}

enum class CarbonReferenceRole(val wireName: String, val displayLabel: String) {
    GENERAL("general", "General Ref"),
    FIRST_FRAME("first_frame", "First Frame"),
    LAST_FRAME("last_frame", "Last Frame"),
    SUBJECT_CONSISTENCY("subject_consistency", "Subject Lock"),
    PREVIOUS_VIDEO("previous_video", "Prev Clip"),
    AUDIO_SYNC("audio_sync", "Audio Sync");

    companion object {
        fun fromWire(value: String?): CarbonReferenceRole =
            entries.firstOrNull { it.wireName.equals(value?.trim(), ignoreCase = true) } ?: GENERAL
    }
}

data class CarbonReferenceMedia(
    val id: String = java.util.UUID.randomUUID().toString(),
    val localUri: String,
    val type: CarbonReferenceType,
    val role: CarbonReferenceRole = CarbonReferenceRole.GENERAL,
    val mimeType: String? = null,
    val label: String? = null,
    val remoteUri: String? = null,
    val dataBase64: String? = null,
    val durationSec: Int? = null,
    val fps: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
    val hasRotationMetadata: Boolean = false
) {
    fun toRequestJson(): JSONObject = JSONObject().apply {
        put("type", type.wireName)
        put("role", role.wireName)
        if (!remoteUri.isNullOrBlank()) put("uri", remoteUri)
        if (!dataBase64.isNullOrBlank()) put("data_base64", dataBase64)
        if (!mimeType.isNullOrBlank()) put("mime_type", mimeType)
        if (!label.isNullOrBlank()) put("label", label)
        if (durationSec != null) put("duration_sec", durationSec)
        if (fps != null) put("fps", fps)
        if (width != null) put("width", width)
        if (height != null) put("height", height)
        if (hasRotationMetadata) put("has_rotation_metadata", true)
    }

    fun toPersistedJson(): JSONObject = toRequestJson().apply {
        put("id", id)
        put("local_uri", localUri)
    }

    companion object {
        fun fromJson(obj: JSONObject): CarbonReferenceMedia = CarbonReferenceMedia(
            id = obj.optString("id").ifBlank { java.util.UUID.randomUUID().toString() },
            localUri = obj.optString("local_uri").ifBlank { obj.optString("uri") },
            type = CarbonReferenceType.fromWire(obj.optString("type")),
            role = CarbonReferenceRole.fromWire(obj.optString("role")),
            mimeType = obj.optString("mime_type").ifBlank { null },
            label = obj.optString("label").ifBlank { null },
            remoteUri = obj.optString("uri").ifBlank { null },
            dataBase64 = obj.optString("data_base64").ifBlank { null },
            durationSec = if (obj.has("duration_sec")) obj.optInt("duration_sec") else null,
            fps = if (obj.has("fps")) obj.optInt("fps") else null,
            width = if (obj.has("width")) obj.optInt("width") else null,
            height = if (obj.has("height")) obj.optInt("height") else null,
            hasRotationMetadata = obj.optBoolean("has_rotation_metadata", false)
        )
    }
}

data class CarbonProviderInfo(
    val provider: String,
    val displayName: String,
    val modelId: String,
    val secretEnvName: String,
    val configured: Boolean,
    val minDurationSec: Int,
    val maxDurationSec: Int,
    val resolutions: List<String>,
    val aspectRatios: List<String>,
    val maxReferenceImages: Int,
    val maxReferenceVideos: Int,
    val maxReferenceAudios: Int,
    val supportsDraftFirst: Boolean,
    val supportsConversationalEdit: Boolean,
    val supportsNativeAudio: Boolean,
    val supportsFirstLastFrame: Boolean,
    val firstLastFrameMaxSec: Int?,
    val retentionHours: Int,
    val notes: String,
    val availabilityStatus: String = "UNAVAILABLE_UNCONFIGURED",
    val modelSlugVerified: Boolean = true
) {
    companion object {
        fun fromJson(obj: JSONObject): CarbonProviderInfo {
            val configured = obj.optBoolean("configured", false)
            return CarbonProviderInfo(
                provider = obj.optString("provider"),
                displayName = obj.optString("display_name", obj.optString("provider")),
                modelId = obj.optString("model_id"),
                secretEnvName = obj.optString("secret_env_name"),
                configured = configured,
                minDurationSec = obj.optInt("min_duration_sec", 3),
                maxDurationSec = obj.optInt("max_duration_sec", 15),
                resolutions = obj.optJSONArray("resolutions").toStringList(),
                aspectRatios = obj.optJSONArray("aspect_ratios").toStringList(),
                maxReferenceImages = obj.optInt("max_reference_images", 0),
                maxReferenceVideos = obj.optInt("max_reference_videos", 0),
                maxReferenceAudios = obj.optInt("max_reference_audios", 0),
                supportsDraftFirst = obj.optBoolean("supports_draft_first", false),
                supportsConversationalEdit = obj.optBoolean("supports_conversational_edit", false),
                supportsNativeAudio = obj.optBoolean("supports_native_audio", false),
                supportsFirstLastFrame = obj.optBoolean("supports_first_last_frame", false),
                firstLastFrameMaxSec = if (obj.isNull("first_last_frame_max_sec") || !obj.has("first_last_frame_max_sec")) {
                    null
                } else {
                    obj.optInt("first_last_frame_max_sec")
                },
                retentionHours = obj.optInt("retention_hours", 48),
                notes = obj.optString("notes"),
                availabilityStatus = obj.optString(
                    "availability_status",
                    if (configured) "CONFIGURED_READY" else "UNAVAILABLE_UNCONFIGURED"
                ),
                modelSlugVerified = obj.optBoolean("model_slug_verified", true)
            )
        }
    }
}

data class CarbonProvidersSnapshot(
    val engine: String = "CARBON_FUSION_VIDEO_INTELLIGENCE",
    val freeDirectorModeAvailable: Boolean = true,
    val hasPaidVideoProvider: Boolean = false,
    val configuredVideoProviderCount: Int = 0,
    val providers: List<CarbonProviderInfo> = emptyList(),
    val fetchedAtMs: Long = System.currentTimeMillis()
) {
    companion object {
        fun fromJson(obj: JSONObject): CarbonProvidersSnapshot {
            val arr = obj.optJSONArray("providers")
            val list = buildList {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { add(CarbonProviderInfo.fromJson(it)) }
                    }
                }
            }
            return CarbonProvidersSnapshot(
                engine = obj.optString("engine", "CARBON_FUSION_VIDEO_INTELLIGENCE"),
                freeDirectorModeAvailable = obj.optBoolean("free_director_mode_available", true),
                hasPaidVideoProvider = obj.optBoolean("has_paid_video_provider", list.any { it.configured }),
                configuredVideoProviderCount = obj.optInt("configured_video_provider_count", list.count { it.configured }),
                providers = list,
                fetchedAtMs = System.currentTimeMillis()
            )
        }
    }
}

data class CarbonContinuityBible(
    val characterSheets: List<String>,
    val creatureOrObjectAnatomy: List<String>,
    val environmentLighting: String,
    val colorPalette: String,
    val lensAndFilmLook: String
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("character_sheets", JSONArray(characterSheets))
        put("creature_or_object_anatomy", JSONArray(creatureOrObjectAnatomy))
        put("environment_lighting", environmentLighting)
        put("color_palette", colorPalette)
        put("lens_and_film_look", lensAndFilmLook)
    }

    companion object {
        fun fromJson(obj: JSONObject?): CarbonContinuityBible = CarbonContinuityBible(
            characterSheets = obj?.optJSONArray("character_sheets").toStringList(),
            creatureOrObjectAnatomy = obj?.optJSONArray("creature_or_object_anatomy").toStringList(),
            environmentLighting = obj?.optString("environment_lighting").orEmpty(),
            colorPalette = obj?.optString("color_palette").orEmpty(),
            lensAndFilmLook = obj?.optString("lens_and_film_look").orEmpty()
        )
    }
}

data class CarbonShotSpec(
    val shotId: Int,
    val durationSec: Int,
    val cameraMovement: String,
    val subjectAction: String,
    val physicsConstraints: String,
    val dialogueWithSpeaker: String,
    val sfxAndAmbience: String,
    val transitionToNext: String,
    val speakerName: String = "Narrator",
    val speedFactor: Float = 1.0f,
    val transitionDurationSec: Float = 0.6f
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("shot_id", shotId)
        put("duration_sec", durationSec)
        put("camera_movement", cameraMovement)
        put("subject_action", subjectAction)
        put("physics_constraints", physicsConstraints)
        put("dialogue_with_speaker", dialogueWithSpeaker)
        put("sfx_and_ambience", sfxAndAmbience)
        put("transition_to_next", transitionToNext)
        put("speaker_name", speakerName)
        put("speed_factor", speedFactor.toDouble())
        put("transition_duration_sec", transitionDurationSec.toDouble())
    }

    companion object {
        fun fromJson(obj: JSONObject): CarbonShotSpec = CarbonShotSpec(
            shotId = obj.optInt("shot_id", 1),
            durationSec = obj.optInt("duration_sec", 4),
            cameraMovement = obj.optString("camera_movement"),
            subjectAction = obj.optString("subject_action"),
            physicsConstraints = obj.optString("physics_constraints"),
            dialogueWithSpeaker = obj.optString("dialogue_with_speaker"),
            sfxAndAmbience = obj.optString("sfx_and_ambience"),
            transitionToNext = obj.optString("transition_to_next"),
            speakerName = obj.optString("speaker_name", "Narrator").ifBlank { "Narrator" },
            speedFactor = obj.optDouble("speed_factor", 1.0).toFloat().coerceIn(0.25f, 4.0f),
            transitionDurationSec = obj.optDouble("transition_duration_sec", 0.6).toFloat().coerceIn(0.2f, 1.5f)
        )
    }
}

enum class AuraVoiceOption(
    val voiceId: String,
    val displayName: String,
    val bcp47Language: String,
    val auraModelId: String
) {
    ASTERIA_EN_IN("aria", "Aria (Asteria en-IN)", "en-IN", "@cf/deepgram/aura-2-en"),
    APOLLO_EN_US("vikram", "Vikram (Apollo en-US)", "en-US", "@cf/deepgram/aura-2-en"),
    ESTRELLA_ES("zara", "Zara (Estrella es-ES)", "es-ES", "@cf/deepgram/aura-2-es"),
    ANANYA_BN_IN("ananya", "Ananya (bn-IN / hi-IN)", "bn-IN", "@cf/myshell-ai/melotts"),
    KABIR_HI_IN("kabir", "Kabir (hi-IN Storyteller)", "hi-IN", "@cf/myshell-ai/melotts");

    companion object {
        fun fromId(raw: String?): AuraVoiceOption =
            entries.firstOrNull { it.voiceId.equals(raw?.trim(), ignoreCase = true) } ?: ASTERIA_EN_IN
    }
}

data class SfxGenerationResult(
    val mode: String,
    val source: String,
    val modelUsed: String,
    val durationSec: Int,
    val format: String,
    val localWavFilePath: String? = null,
    val integratedLufs: Double = -14.0,
    val truePeakDbtp: Double = -1.0
)

data class WordAlignmentTiming(
    val word: String,
    val startMs: Long,
    val endMs: Long
) {
    companion object {
        fun fromJson(obj: JSONObject): WordAlignmentTiming = WordAlignmentTiming(
            word = obj.optString("word"),
            startMs = obj.optLong("start_ms", 0L).coerceAtLeast(0L),
            endMs = obj.optLong("end_ms", 300L).coerceAtLeast(50L)
        )
    }
}

data class AlignedCaptionSegment(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val words: List<WordAlignmentTiming>
)

data class SpeedRampKeyframe(
    val startFrac: Float = 0f,
    val endFrac: Float = 1f,
    val speedMultiplier: Float = 1.0f,
    val easeCurve: Boolean = true
)

enum class TransitionShaderType(
    val wireId: String,
    val label: String,
    val shaderModeIndex: Int
) {
    DISSOLVE("dissolve", "Dissolve", 0),
    GLITCH_CUT("glitch_cut", "Glitch Cut", 1),
    WHIP_PAN("whip_pan", "Whip Pan", 2),
    FILM_BURN("film_burn", "Film Burn", 3),
    INK_BLEED("ink_bleed", "Ink Bleed", 4),
    ZOOM_THROUGH("zoom_through", "Zoom-Through", 5),
    CROSS_WARP("cross_warp", "Cross-Warp", 6);

    companion object {
        fun fromWire(raw: String?): TransitionShaderType =
            entries.firstOrNull {
                it.wireId.equals(raw?.trim(), ignoreCase = true) ||
                    it.label.equals(raw?.trim(), ignoreCase = true)
            } ?: DISSOLVE
    }
}

enum class VideoCameraRig(val wireId: String, val label: String) {
    DOLLY_IN("DOLLY_IN", "Dolly In"),
    DOLLY_OUT("DOLLY_OUT", "Dolly Out"),
    TRUCK_LEFT("TRUCK_LEFT", "Truck Left"),
    TRUCK_RIGHT("TRUCK_RIGHT", "Truck Right"),
    ORBIT_360("ORBIT_360", "Orbit 360"),
    DUTCH_TILT("DUTCH_TILT", "Dutch Tilt"),
    CRANE_UP("CRANE_UP", "Crane Up"),
    HANDHELD("HANDHELD", "Handheld");

    companion object {
        fun fromWire(raw: String?): VideoCameraRig =
            entries.firstOrNull { it.wireId.equals(raw?.trim(), ignoreCase = true) } ?: DOLLY_IN
    }
}

enum class VideoBitrateTier(val label: String, val targetBps: Int) {
    HIGH("High (8 Mbps)", 8_000_000),
    MEDIUM("Medium (4.5 Mbps)", 4_500_000),
    WEB_SAVER("Web-Saver (2.2 Mbps)", 2_200_000)
}

data class VideoExportProfile(
    val aspectRatio: String = "16:9",
    val fps: Int = 30,
    val bitrateTier: VideoBitrateTier = VideoBitrateTier.MEDIUM,
    val hdrMode: Boolean = false,
    val lowRamAutoCapped: Boolean = false
) {
    fun effectiveDimensions(isLowRamDevice: Boolean): Pair<Int, Int> {
        val base = when (aspectRatio) {
            "9:16" -> 720 to 1280
            "1:1" -> 720 to 720
            "4:5" -> 720 to 900
            "2.39:1" -> 1280 to 536
            else -> 1280 to 720
        }
        return if (isLowRamDevice) {
            // Safe ceiling for 4 GB RAM MediaTek Dimensity 6300 / Mali-G57 MC2
            val w = base.first.coerceAtMost(960)
            val h = base.second.coerceAtMost(960)
            ((w + 15) / 16 * 16).coerceAtMost(960) to ((h + 15) / 16 * 16).coerceAtMost(960)
        } else {
            base
        }
    }
}

data class CarbonCompiledPrompts(
    val geminiOmni: String = "",
    val kling: String = "",
    val metaMuse: String = "",
    val seedance: String = "",
    val wan: String = "",
    val veo: String = "",
    val sora: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("gemini_omni", geminiOmni)
        put("kling", kling)
        put("meta_muse", metaMuse)
        put("seedance", seedance)
        put("wan", wan)
        put("veo", veo)
        put("sora", sora)
    }

    fun asDisplayPairs(): List<Pair<String, String>> = listOf(
        "Gemini Omni 1.2" to geminiOmni,
        "Kling 4.5 Preview" to kling,
        "Meta Muse Video 2" to metaMuse,
        "Seedance 2.6" to seedance,
        "Alibaba Wan 3.0" to wan,
        "Google Veo 3.1" to veo,
        "OpenAI Sora 2" to sora
    ).filter { it.second.isNotBlank() }

    companion object {
        fun fromJson(obj: JSONObject?): CarbonCompiledPrompts = if (obj == null) {
            CarbonCompiledPrompts()
        } else {
            CarbonCompiledPrompts(
                geminiOmni = obj.optString("gemini_omni"),
                kling = obj.optString("kling"),
                metaMuse = obj.optString("meta_muse"),
                seedance = obj.optString("seedance"),
                wan = obj.optString("wan"),
                veo = obj.optString("veo"),
                sora = obj.optString("sora")
            )
        }
    }
}

data class CarbonDirectorBlueprint(
    val title: String,
    val intent: String,
    val aspectRatio: String,
    val targetDurationSec: Int,
    val resolutionTier: String,
    val includeAudio: Boolean,
    val continuityBible: CarbonContinuityBible,
    val shots: List<CarbonShotSpec>,
    val compiledPrompts: CarbonCompiledPrompts,
    val plannerProvider: String,
    val plannerModel: String,
    val plannerMode: String,
    val thinkingTier: CarbonThinkingTier = CarbonThinkingTier.L3_CRITICAL_THINK,
    val thinkingTrace: CarbonThinkingTrace? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("title", title)
        put("intent", intent)
        put("aspect_ratio", aspectRatio)
        put("target_duration_sec", targetDurationSec)
        put("resolution_tier", resolutionTier)
        put("include_audio", includeAudio)
        put("continuity_bible", continuityBible.toJson())
        put("shots", JSONArray().apply { shots.forEach { put(it.toJson()) } })
        put("compiled_prompts", compiledPrompts.toJson())
        put("planner_provider", plannerProvider)
        put("planner_model", plannerModel)
        put("planner_mode", plannerMode)
        put("thinking_tier", thinkingTier.wireId)
        if (thinkingTrace != null) put("thinking_trace", thinkingTrace.toJson())
    }

    companion object {
        fun fromJson(obj: JSONObject): CarbonDirectorBlueprint {
            val shotsArr = obj.optJSONArray("shots")
            val shots = buildList {
                if (shotsArr != null) {
                    for (i in 0 until shotsArr.length()) {
                        shotsArr.optJSONObject(i)?.let { add(CarbonShotSpec.fromJson(it)) }
                    }
                }
            }
            return CarbonDirectorBlueprint(
                title = obj.optString("title", "Carbon Fusion Sequence"),
                intent = obj.optString("intent", "TEXT_TO_VIDEO"),
                aspectRatio = obj.optString("aspect_ratio", "16:9"),
                targetDurationSec = obj.optInt("target_duration_sec", 8),
                resolutionTier = obj.optString("resolution_tier", "720p"),
                includeAudio = obj.optBoolean("include_audio", true),
                continuityBible = CarbonContinuityBible.fromJson(obj.optJSONObject("continuity_bible")),
                shots = shots,
                compiledPrompts = CarbonCompiledPrompts.fromJson(obj.optJSONObject("compiled_prompts")),
                plannerProvider = obj.optString("planner_provider", "carbon-deterministic"),
                plannerModel = obj.optString("planner_model", "4d-director-blueprint-v1"),
                plannerMode = obj.optString("planner_mode", "DETERMINISTIC_BLUEPRINT"),
                thinkingTier = CarbonThinkingTier.fromWire(obj.optString("thinking_tier")),
                thinkingTrace = obj.optJSONObject("thinking_trace")?.let { CarbonThinkingTrace.fromJson(it) }
            )
        }
    }
}

data class CarbonCostEstimate(
    val provider: String,
    val modelId: String,
    val draftResolution: String?,
    val finalResolution: String,
    val draftRatePerSecUsd: Double,
    val finalRatePerSecUsd: Double,
    val draftCostUsd: Double,
    val finalCostUsd: Double,
    val supportsDraftFirst: Boolean,
    val notes: String,
    val billingWarnings: List<String>
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("provider", provider)
        put("model_id", modelId)
        if (draftResolution != null) put("draft_resolution", draftResolution)
        put("final_resolution", finalResolution)
        put("draft_rate_per_sec_usd", draftRatePerSecUsd)
        put("final_rate_per_sec_usd", finalRatePerSecUsd)
        put("draft_cost_usd", draftCostUsd)
        put("final_cost_usd", finalCostUsd)
        put("supports_draft_first", supportsDraftFirst)
        put("notes", notes)
        put("billing_warnings", JSONArray(billingWarnings))
    }

    companion object {
        fun fromJson(obj: JSONObject): CarbonCostEstimate = CarbonCostEstimate(
            provider = obj.optString("provider"),
            modelId = obj.optString("model_id"),
            draftResolution = if (obj.isNull("draft_resolution") || !obj.has("draft_resolution")) null else obj.optString("draft_resolution"),
            finalResolution = obj.optString("final_resolution", "720p"),
            draftRatePerSecUsd = obj.optDouble("draft_rate_per_sec_usd", 0.0),
            finalRatePerSecUsd = obj.optDouble("final_rate_per_sec_usd", 0.0),
            draftCostUsd = obj.optDouble("draft_cost_usd", 0.0),
            finalCostUsd = obj.optDouble("final_cost_usd", 0.0),
            supportsDraftFirst = obj.optBoolean("supports_draft_first", false),
            notes = obj.optString("notes"),
            billingWarnings = obj.optJSONArray("billing_warnings").toStringList()
        )
    }
}

data class CarbonProviderScore(
    val provider: String,
    val modelId: String,
    val configured: Boolean,
    val eligible: Boolean,
    val ineligibleReason: String?,
    val totalScore: Int,
    val rationale: String
) {
    companion object {
        fun fromJson(obj: JSONObject): CarbonProviderScore = CarbonProviderScore(
            provider = obj.optString("provider"),
            modelId = obj.optString("model_id"),
            configured = obj.optBoolean("configured", false),
            eligible = obj.optBoolean("eligible", false),
            ineligibleReason = obj.optString("ineligible_reason").ifBlank { null },
            totalScore = obj.optInt("total_score", 0),
            rationale = obj.optString("rationale")
        )
    }
}

data class CarbonVideoPlanResult(
    val mode: CarbonExecutionMode,
    val freeDirectorModeAvailable: Boolean,
    val hasPaidVideoProvider: Boolean,
    val blueprint: CarbonDirectorBlueprint,
    val recommendedProvider: String?,
    val rankedProviders: List<CarbonProviderScore>,
    val costMatrix: List<CarbonCostEstimate>,
    val zeroSpendNotice: String
) {
    fun costFor(provider: String?): CarbonCostEstimate? =
        costMatrix.firstOrNull { it.provider == provider }
            ?: costMatrix.firstOrNull { it.provider == recommendedProvider }
            ?: costMatrix.firstOrNull()

    companion object {
        fun fromJson(obj: JSONObject): CarbonVideoPlanResult {
            val rankedArr = obj.optJSONArray("ranked_providers")
            val ranked = buildList {
                if (rankedArr != null) {
                    for (i in 0 until rankedArr.length()) {
                        rankedArr.optJSONObject(i)?.let { add(CarbonProviderScore.fromJson(it)) }
                    }
                }
            }
            val costArr = obj.optJSONArray("cost_matrix")
            val costs = buildList {
                if (costArr != null) {
                    for (i in 0 until costArr.length()) {
                        costArr.optJSONObject(i)?.let { add(CarbonCostEstimate.fromJson(it)) }
                    }
                }
            }
            return CarbonVideoPlanResult(
                mode = CarbonExecutionMode.fromWire(obj.optString("mode")),
                freeDirectorModeAvailable = obj.optBoolean("free_director_mode_available", true),
                hasPaidVideoProvider = obj.optBoolean("has_paid_video_provider", false),
                blueprint = CarbonDirectorBlueprint.fromJson(obj.optJSONObject("blueprint") ?: JSONObject()),
                recommendedProvider = obj.optString("recommended_provider").ifBlank { null },
                rankedProviders = ranked,
                costMatrix = costs,
                zeroSpendNotice = obj.optString("zero_spend_notice")
            )
        }
    }
}

data class CarbonVideoDualFusionPlan(
    val fastTrackPlan: CarbonVideoPlanResult,
    val deepTrackPlan: CarbonVideoPlanResult?,
    val mergedPlan: CarbonVideoPlanResult,
    val usedDeepFallback: Boolean,
    val fastLatencyMs: Long,
    val deepLatencyMs: Long,
    val fusedDirectorLabel: String
)

data class CarbonVideoQaReport(
    val overallScore: Int,
    val passed: Boolean,
    val motionPhysicsScore: Int,
    val promptAdherenceScore: Int,
    val characterConsistencyScore: Int,
    val flickerRisk: String,
    val findings: List<String>,
    val recommendedFix: String?,
    val auditorMode: String
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("overall_score", overallScore)
        put("passed", passed)
        put("motion_physics_score", motionPhysicsScore)
        put("prompt_adherence_score", promptAdherenceScore)
        put("character_consistency_score", characterConsistencyScore)
        put("flicker_risk", flickerRisk)
        put("findings", JSONArray(findings))
        if (!recommendedFix.isNullOrBlank()) put("recommended_fix", recommendedFix)
        put("auditor_mode", auditorMode)
    }

    companion object {
        fun fromJson(obj: JSONObject): CarbonVideoQaReport = CarbonVideoQaReport(
            overallScore = obj.optInt("overall_score", 85),
            passed = obj.optBoolean("passed", true),
            motionPhysicsScore = obj.optInt("motion_physics_score", 85),
            promptAdherenceScore = obj.optInt("prompt_adherence_score", 85),
            characterConsistencyScore = obj.optInt("character_consistency_score", 85),
            flickerRisk = obj.optString("flicker_risk", "LOW"),
            findings = obj.optJSONArray("findings").toStringList(),
            recommendedFix = obj.optString("recommended_fix").ifBlank { null },
            auditorMode = obj.optString("auditor_mode", "STRUCTURAL_FALLBACK")
        )
    }
}

data class CarbonVideoJob(
    val jobId: String,
    val localJobId: String = jobId,
    val prompt: String = "",
    val provider: String,
    val modelId: String,
    val mode: CarbonExecutionMode,
    val status: CarbonJobStatus,
    val upstreamId: String? = null,
    val draftId: String? = null,
    val interactionId: String? = null,
    val videoUrl: String? = null,
    val downloadProxyPath: String? = null,
    val localFilePath: String? = null,
    val expiresAt: String? = null,
    val estimatedCostUsd: Double = 0.0,
    val resolution: String = "720p",
    val durationSec: Int = 8,
    val aspectRatio: String = "16:9",
    val blockReasons: List<String> = emptyList(),
    val errorMessage: String? = null,
    val blueprint: CarbonDirectorBlueprint? = null,
    val qaReport: CarbonVideoQaReport? = null,
    val thinkingTier: CarbonThinkingTier? = null,
    val jobToken: String? = null,
    val createdAt: String = "",
    val updatedAt: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("job_id", jobId)
        put("local_job_id", localJobId)
        put("prompt", prompt)
        put("provider", provider)
        put("model_id", modelId)
        put("mode", mode.wireName)
        put("status", status.wireName)
        if (!upstreamId.isNullOrBlank()) put("upstream_id", upstreamId)
        if (!draftId.isNullOrBlank()) put("draft_id", draftId)
        if (!interactionId.isNullOrBlank()) put("interaction_id", interactionId)
        if (!videoUrl.isNullOrBlank()) put("video_url", videoUrl)
        if (!downloadProxyPath.isNullOrBlank()) put("download_proxy_path", downloadProxyPath)
        if (!localFilePath.isNullOrBlank()) put("local_file_path", localFilePath)
        if (!expiresAt.isNullOrBlank()) put("expires_at", expiresAt)
        put("estimated_cost_usd", estimatedCostUsd)
        put("resolution", resolution)
        put("duration_sec", durationSec)
        put("aspect_ratio", aspectRatio)
        if (blockReasons.isNotEmpty()) put("block_reasons", JSONArray(blockReasons))
        if (!errorMessage.isNullOrBlank()) put("error_message", errorMessage)
        if (blueprint != null) put("blueprint", blueprint.toJson())
        if (qaReport != null) put("qa_report", qaReport.toJson())
        if (thinkingTier != null) put("thinking_tier", thinkingTier.wireId)
        if (!jobToken.isNullOrBlank()) put("job_token", jobToken)
        put("created_at", createdAt)
        put("updated_at", updatedAt)
    }

    companion object {
        fun fromJson(obj: JSONObject, promptFallback: String = "", localJobIdFallback: String? = null): CarbonVideoJob {
            val jid = obj.optString("job_id")
            val parsedTier = obj.optString("thinking_tier").takeIf { it.isNotBlank() }
                ?.let { CarbonThinkingTier.fromWire(it) }
            return CarbonVideoJob(
                jobId = jid,
                localJobId = obj.optString("local_job_id").ifBlank { localJobIdFallback ?: jid },
                prompt = obj.optString("prompt").ifBlank { promptFallback },
                provider = obj.optString("provider", "carbon_storyboard"),
                modelId = obj.optString("model_id", "4d-director-blueprint-v1"),
                mode = CarbonExecutionMode.fromWire(obj.optString("mode")),
                status = CarbonJobStatus.fromWire(obj.optString("status")),
                upstreamId = obj.optString("upstream_id").ifBlank { null },
                draftId = obj.optString("draft_id").ifBlank { null },
                interactionId = obj.optString("interaction_id").ifBlank { null },
                videoUrl = obj.optString("video_url").ifBlank { null },
                downloadProxyPath = obj.optString("download_proxy_path").ifBlank { null },
                localFilePath = obj.optString("local_file_path").ifBlank { null },
                expiresAt = obj.optString("expires_at").ifBlank { null },
                estimatedCostUsd = obj.optDouble("estimated_cost_usd", 0.0),
                resolution = obj.optString("resolution", "720p"),
                durationSec = obj.optInt("duration_sec", 8),
                aspectRatio = obj.optString("aspect_ratio", "16:9"),
                blockReasons = obj.optJSONArray("block_reasons").toStringList(),
                errorMessage = obj.optString("error_message").ifBlank { null },
                blueprint = obj.optJSONObject("blueprint")?.let { CarbonDirectorBlueprint.fromJson(it) },
                qaReport = obj.optJSONObject("qa_report")?.let { CarbonVideoQaReport.fromJson(it) },
                thinkingTier = parsedTier,
                jobToken = obj.optString("job_token").ifBlank { null },
                createdAt = obj.optString("created_at"),
                updatedAt = obj.optString("updated_at")
            )
        }
    }
}

private fun JSONArray?.toStringList(): List<String> {
    if (this == null) return emptyList()
    return buildList {
        for (i in 0 until length()) {
            val v = optString(i).trim()
            if (v.isNotBlank()) add(v)
        }
    }
}
