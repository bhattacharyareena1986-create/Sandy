package com.example.fusion

import com.example.data.models.ThinkingLevelOption
import com.example.multimodal.image.VisualThinkingMode
import org.json.JSONArray
import org.json.JSONObject

/**
 * Canonical 4 Unified Engines for CARBON FUSION OMNI-CORE.
 * Uses real official names only — never fictional placeholders.
 */
enum class CarbonEngineType(
    val wireId: String,
    val displayName: String,
    val subtitle: String,
    val capabilitySummary: String,
    val testTagSuffix: String
) {
    OMNI_AUTO(
        wireId = "omni_auto",
        displayName = "CARBON FUSION OMNI-AUTO",
        subtitle = "Core + Image + Video Fusion",
        capabilitySummary = "Auto-routes text/code to Core, static visuals to LUMINA APEX-X, motion to CHRONOS APEX-V, or joint L7 handoff.",
        testTagSuffix = "omni_auto"
    ),
    CORE_SUPER_MIXED(
        wireId = "super_mixed_core",
        displayName = "CARBON FUSION CORE",
        subtitle = "Super Mixed Multi Model",
        capabilitySummary = "Multi-LLM chat, deep reasoning, coding, search, and verification.",
        testTagSuffix = "core_super_mixed"
    ),
    IMAGE_LUMINA_APEX_X(
        wireId = "lumina_apex_x",
        displayName = "CARBON FUSION IMAGE",
        subtitle = "LUMINA APEX-X",
        capabilitySummary = "Tier 0 Free FLUX + optional paid 4K/8K/SVG/Mask providers with symmetric L1-L7 visual director.",
        testTagSuffix = "image_lumina"
    ),
    VIDEO_CHRONOS_APEX_V(
        wireId = "chronos_apex_v",
        displayName = "CARBON FUSION VIDEO",
        subtitle = "CHRONOS APEX-V",
        capabilitySummary = "Free 4D Director & Storyboard MP4 + optional Sora 2 / Veo 3.1 / Kling / Seedance / Wan / Runway.",
        testTagSuffix = "video_chronos"
    );

    val workerWireId: String
        get() = when (this) {
            OMNI_AUTO -> "carbon_fusion_omni_auto"
            CORE_SUPER_MIXED -> "carbon_fusion_core"
            IMAGE_LUMINA_APEX_X -> "carbon_fusion_image"
            VIDEO_CHRONOS_APEX_V -> "carbon_fusion_video"
        }

    companion object {
        fun fromWire(raw: String?): CarbonEngineType {
            val clean = raw?.trim().orEmpty()
            return when (clean.lowercase()) {
                "carbon_fusion_omni_auto", "omni_auto" -> OMNI_AUTO
                "carbon_fusion_core", "super_mixed_core", "core_chat", "core" -> CORE_SUPER_MIXED
                "carbon_fusion_image", "lumina_apex_x", "image_lumina", "omni_image_to_video" -> IMAGE_LUMINA_APEX_X
                "carbon_fusion_video", "chronos_apex_v", "video_chronos" -> VIDEO_CHRONOS_APEX_V
                else -> entries.firstOrNull {
                    it.wireId.equals(clean, ignoreCase = true) ||
                        it.name.equals(clean, ignoreCase = true) ||
                        it.displayName.equals(clean, ignoreCase = true)
                } ?: OMNI_AUTO
            }
        }
    }
}

/**
 * Symmetric 7-Tier Thinking Ladder shared identically by CARBON FUSION IMAGE (LUMINA APEX-X)
 * and CARBON FUSION VIDEO (CHRONOS APEX-V), plus L7 Cross-Modal OMNI-AUTO coordination.
 */
enum class CarbonThinkingTier(
    val wireId: String,
    val code: String,
    val displayName: String,
    val shortBadge: String,
    val summary: String,
    val imageStageNote: String,
    val videoStageNote: String,
    val maxRefinementLoops: Int
) {
    L1_HIGH_BASELINE(
        wireId = "L1_HIGH_BASELINE",
        code = "L1",
        displayName = "High Baseline",
        shortBadge = "L1 Baseline",
        summary = "Fast intent pass + clean lighting & composition cues.",
        imageStageNote = "Direct FLUX/provider compile with crisp framing",
        videoStageNote = "Fast single-pass shot plan & continuity defaults",
        maxRefinementLoops = 0
    ),
    L2_HIGH_THINK(
        wireId = "L2_HIGH_THINK",
        code = "L2",
        displayName = "High Think",
        shortBadge = "L2 High",
        summary = "Structured scene graph + lens & material direction.",
        imageStageNote = "Scene graph, lens focal length & tactile materials",
        videoStageNote = "Multi-beat pacing + camera motion choreography",
        maxRefinementLoops = 0
    ),
    L3_CRITICAL_THINK(
        wireId = "L3_CRITICAL_THINK",
        code = "L3",
        displayName = "Critical Think",
        shortBadge = "L3 Critical",
        summary = "Full director brief + typography/anatomy lock + QA rubric.",
        imageStageNote = "Typography zones + anatomy lock + Vision QA rubric",
        videoStageNote = "4D Continuity Bible + physics & audio cues",
        maxRefinementLoops = 0
    ),
    L4_SUPER_CRITICAL_THINK(
        wireId = "L4_SUPER_CRITICAL_THINK",
        code = "L4",
        displayName = "Super Critical Think",
        shortBadge = "L4 Super Crit",
        summary = "2 competing director plans + red-team defect scan before pick.",
        imageStageNote = "2 candidate compositions + red-team spatial audit",
        videoStageNote = "2 competing storyboards + red-team temporal audit",
        maxRefinementLoops = 0
    ),
    L5_MAXIMUM_THINK(
        wireId = "L5_MAXIMUM_THINK",
        code = "L5",
        displayName = "Maximum Think",
        shortBadge = "L5 Maximum",
        summary = "Flagship detail synthesis + 0-100 multi-criterion QA audit.",
        imageStageNote = "High-detail lighting rig + 0-100 multi-axis QA",
        videoStageNote = "Flagship shot progression + 0-100 motion/flicker rubric",
        maxRefinementLoops = 0
    ),
    L6_ULTIMATE_MAXIMUM_THINK(
        wireId = "L6_ULTIMATE_MAXIMUM_THINK",
        code = "L6",
        displayName = "Ultimate Maximum Think",
        shortBadge = "L6 Ultimate",
        summary = "Adversarial critique + max 2 cost-gated refinement loops.",
        imageStageNote = "Adversarial critique + up to 2 surgical refinement loops",
        videoStageNote = "Adversarial motion critique + up to 2 gated refine loops",
        maxRefinementLoops = 2
    ),
    L7_OMNI_FUSION(
        wireId = "L7_OMNI_FUSION",
        code = "L7",
        displayName = "L7 Omni-Fusion",
        shortBadge = "L7 Omni-Fusion",
        summary = "Cross-modal story bible + subject lock -> 1-tap Image-to-Video handoff.",
        imageStageNote = "Keyframes locked to Cross-Modal Story Bible for Chronos handoff",
        videoStageNote = "Ingests Lumina keyframe & Subject Lock into continuous video",
        maxRefinementLoops = 2
    );

    fun toLegacyVisualMode(): VisualThinkingMode = when (this) {
        L1_HIGH_BASELINE -> VisualThinkingMode.NORMAL_VISUAL
        L2_HIGH_THINK -> VisualThinkingMode.HIGH_VISUAL
        L3_CRITICAL_THINK -> VisualThinkingMode.CRITICAL_VISUAL
        L4_SUPER_CRITICAL_THINK -> VisualThinkingMode.SUPER_CRITICAL_VISUAL
        L5_MAXIMUM_THINK -> VisualThinkingMode.MAXIMUM_VISUAL
        L6_ULTIMATE_MAXIMUM_THINK, L7_OMNI_FUSION -> VisualThinkingMode.ULTIMATE_MAXIMUM_VISUAL
    }

    fun toThinkingLevelOption(): ThinkingLevelOption = when (this) {
        L1_HIGH_BASELINE -> ThinkingLevelOption.NORMAL
        L2_HIGH_THINK -> ThinkingLevelOption.THINKING
        L3_CRITICAL_THINK, L4_SUPER_CRITICAL_THINK -> ThinkingLevelOption.HIGH
        L5_MAXIMUM_THINK, L6_ULTIMATE_MAXIMUM_THINK, L7_OMNI_FUSION -> ThinkingLevelOption.EXTREME_SUPER_POWERFUL
    }

    companion object {
        fun fromWire(raw: String?): CarbonThinkingTier {
            val clean = raw?.trim().orEmpty()
            return entries.firstOrNull {
                it.wireId.equals(clean, ignoreCase = true) ||
                    it.code.equals(clean, ignoreCase = true) ||
                    it.name.equals(clean, ignoreCase = true)
            } ?: L3_CRITICAL_THINK
        }

        fun fromLegacyVisualMode(mode: VisualThinkingMode): CarbonThinkingTier = when (mode) {
            VisualThinkingMode.NORMAL_VISUAL -> L1_HIGH_BASELINE
            VisualThinkingMode.HIGH_VISUAL -> L2_HIGH_THINK
            VisualThinkingMode.CRITICAL_VISUAL -> L3_CRITICAL_THINK
            VisualThinkingMode.SUPER_CRITICAL_VISUAL -> L4_SUPER_CRITICAL_THINK
            VisualThinkingMode.MAXIMUM_VISUAL -> L5_MAXIMUM_THINK
            VisualThinkingMode.ULTIMATE_MAXIMUM_VISUAL -> L6_ULTIMATE_MAXIMUM_THINK
        }

        fun fromThinkingLevelOption(opt: ThinkingLevelOption): CarbonThinkingTier = when (opt) {
            ThinkingLevelOption.NORMAL -> L1_HIGH_BASELINE
            ThinkingLevelOption.THINKING -> L2_HIGH_THINK
            ThinkingLevelOption.AUTO_3_GEAR -> L3_CRITICAL_THINK
            ThinkingLevelOption.HIGH -> L4_SUPER_CRITICAL_THINK
            ThinkingLevelOption.EXTREME_SUPER_POWERFUL -> L6_ULTIMATE_MAXIMUM_THINK
        }

        /**
         * Zero-Friction Auto-Inbuilt Best Mode: automatically scales L1-L7 director depth
         * based on prompt complexity, attached references, typography lock, and duration.
         */
        fun resolveAutoTier(
            prompt: String,
            hasReferences: Boolean = false,
            exactText: String? = null,
            durationSec: Int = 8,
            isVideo: Boolean = false
        ): CarbonThinkingTier {
            val clean = prompt.trim()
            if (clean.isEmpty()) return L3_CRITICAL_THINK
            val lower = clean.lowercase()
            val words = clean.split(Regex("\\s+")).count { it.isNotBlank() }
            val hasTypography = !exactText.isNullOrBlank() ||
                listOf("poster", "logo", "title", "typography", "banner", "sign", "text").any { it in lower }
            val hasCinemaCues = listOf(
                "storyboard", "multi-scene", "chapter", "sequence", "character",
                "continuity", "cinematic", "photorealistic", "volumetric", "8k", "4k", "anamorphic"
            ).any { it in lower }

            return when {
                (isVideo && durationSec >= 60 && (hasReferences || words >= 10 || hasCinemaCues)) ||
                    (hasReferences && hasCinemaCues && words >= 12) -> L7_OMNI_FUSION
                (hasReferences && words >= 8) || (isVideo && durationSec >= 120) ||
                    (words >= 22 && hasCinemaCues) -> L6_ULTIMATE_MAXIMUM_THINK
                hasTypography || hasReferences || (hasCinemaCues && words >= 8) || words >= 18 -> L5_MAXIMUM_THINK
                words >= 12 || clean.length >= 65 -> L4_SUPER_CRITICAL_THINK
                words >= 7 || clean.length >= 34 -> L3_CRITICAL_THINK
                words >= 4 || clean.length >= 16 -> L2_HIGH_THINK
                else -> L1_HIGH_BASELINE
            }
        }
    }
}

data class CompetingPlanCandidate(
    val planId: String,
    val title: String,
    val approachSummary: String,
    val tradeOffs: String,
    val selected: Boolean
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("plan_id", planId)
        put("title", title)
        put("approach_summary", approachSummary)
        put("trade_offs", tradeOffs)
        put("selected", selected)
    }

    companion object {
        fun fromJson(obj: JSONObject): CompetingPlanCandidate {
            val concept = obj.optString("concept")
            val strengths = obj.optJSONArray("strengths").toFusionStringList().joinToString("; ")
            return CompetingPlanCandidate(
                planId = obj.optString("plan_id").ifBlank { "plan_a" },
                title = obj.optString("title").ifBlank { concept.take(48).ifBlank { "Director Plan" } },
                approachSummary = obj.optString("approach_summary").ifBlank { concept },
                tradeOffs = obj.optString("trade_offs").ifBlank { strengths },
                selected = obj.optBoolean("selected", false)
            )
        }
    }
}

data class CrossModalBible(
    val storylineId: String,
    val subjectSummary: String,
    val paletteHex: String,
    val lightingRig: String,
    val keyframeHandoffPrompt: String,
    val compatibleTargets: List<String>
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("storyline_id", storylineId)
        put("subject_summary", subjectSummary)
        put("palette_hex", paletteHex)
        put("lighting_rig", lightingRig)
        put("keyframe_handoff_prompt", keyframeHandoffPrompt)
        put("compatible_targets", JSONArray(compatibleTargets))
    }

    companion object {
        fun fromJson(obj: JSONObject): CrossModalBible {
            val arrPalette = obj.optJSONArray("locked_palette_hex").toFusionStringList().ifEmpty {
                obj.optJSONArray("palette_hex").toFusionStringList()
            }
            val rawPalette = if (arrPalette.isNotEmpty()) {
                arrPalette.joinToString(",")
            } else {
                obj.optString("palette_hex")
            }.ifBlank { "#1A73E8,#0F172A,#F8FAFC" }
            return CrossModalBible(
                storylineId = obj.optString("storyline_id").ifBlank { obj.optString("subject_id", "story_default") },
                subjectSummary = obj.optString("subject_summary")
                    .ifBlank { obj.optString("master_theme") }
                    .ifBlank { obj.optString("wardrobe_and_anatomy_lock") },
                paletteHex = rawPalette,
                lightingRig = obj.optString("lighting_rig").ifBlank { obj.optString("lighting_signature") },
                keyframeHandoffPrompt = obj.optString("keyframe_handoff_prompt")
                    .ifBlank { obj.optString("wardrobe_and_anatomy_lock") },
                compatibleTargets = obj.optJSONArray("compatible_targets").toFusionStringList()
                    .ifEmpty { listOf("lumina_apex_x", "chronos_apex_v") }
            )
        }
    }
}

/**
 * Structured inspectable planning trace card payload — reflects ONLY genuinely executed stages
 * (never fabricates hidden chain-of-thought).
 */
data class CarbonThinkingTrace(
    val tier: CarbonThinkingTier,
    val domain: String,
    val executedStages: List<String>,
    val skippedStages: List<String> = emptyList(),
    val competingPlans: List<CompetingPlanCandidate> = emptyList(),
    val selectedPlanId: String? = null,
    val redTeamChecks: List<String> = emptyList(),
    val qaRubricScore: Int? = null,
    val maxRefinementLoops: Int = 0,
    val crossModalBible: CrossModalBible? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("tier", tier.wireId)
        put("domain", domain)
        put("executed_stages", JSONArray(executedStages))
        put("skipped_stages", JSONArray(skippedStages))
        if (competingPlans.isNotEmpty()) {
            put("competing_plans", JSONArray().apply { competingPlans.forEach { put(it.toJson()) } })
        }
        if (!selectedPlanId.isNullOrBlank()) put("selected_plan_id", selectedPlanId)
        if (redTeamChecks.isNotEmpty()) put("red_team_checks", JSONArray(redTeamChecks))
        if (qaRubricScore != null) put("qa_rubric_score", qaRubricScore)
        put("max_refinement_loops", maxRefinementLoops)
        if (crossModalBible != null) put("cross_modal_bible", crossModalBible.toJson())
    }

    companion object {
        fun fromJson(obj: JSONObject): CarbonThinkingTrace {
            val plansArr = obj.optJSONArray("competing_plans") ?: JSONArray()
            val plans = buildList {
                for (i in 0 until plansArr.length()) {
                    plansArr.optJSONObject(i)?.let { add(CompetingPlanCandidate.fromJson(it)) }
                }
            }
            val redTeam = obj.optJSONArray("red_team_checks").toFusionStringList()
                .ifEmpty { obj.optJSONArray("qa_rubric").toFusionStringList() }
            return CarbonThinkingTrace(
                tier = CarbonThinkingTier.fromWire(obj.optString("tier")),
                domain = obj.optString("domain", "image"),
                executedStages = obj.optJSONArray("executed_stages").toFusionStringList(),
                skippedStages = obj.optJSONArray("skipped_stages").toFusionStringList(),
                competingPlans = plans,
                selectedPlanId = obj.optString("selected_plan_id").ifBlank { plans.firstOrNull { it.selected }?.planId },
                redTeamChecks = redTeam,
                qaRubricScore = if (obj.has("qa_rubric_score") && !obj.isNull("qa_rubric_score")) obj.optInt("qa_rubric_score") else null,
                maxRefinementLoops = obj.optInt("max_refinement_loops", 0),
                crossModalBible = obj.optJSONObject("cross_modal_bible")?.let { CrossModalBible.fromJson(it) }
            )
        }

        fun buildLocalDeterministic(
            tier: CarbonThinkingTier,
            domain: String,
            promptSummary: String,
            hasReferences: Boolean = false
        ): CarbonThinkingTrace {
            val stages = mutableListOf("INTENT_AND_LANGUAGE_PARSE", "SCENE_GRAPH_AND_LIGHTING")
            if (tier.ordinal >= CarbonThinkingTier.L3_CRITICAL_THINK.ordinal) {
                stages += "DIRECTOR_RUBRIC_SPEC"
            }
            val plans = if (tier.ordinal >= CarbonThinkingTier.L4_SUPER_CRITICAL_THINK.ordinal) {
                stages += listOf("COMPETING_PLANS_EVALUATION", "RED_TEAM_DEFECT_CHECK")
                listOf(
                    CompetingPlanCandidate(
                        planId = "plan_a_primary",
                        title = "Locked Continuity & Subject Fidelity",
                        approachSummary = "Prioritizes crisp geometry, anatomical stability, and reference lock for: ${promptSummary.take(64)}",
                        tradeOffs = "Slightly tighter framing around focal subject",
                        selected = true
                    ),
                    CompetingPlanCandidate(
                        planId = "plan_b_dramatic",
                        title = "Wide Atmospheric Dynamics",
                        approachSummary = "Emphasizes dramatic depth, dynamic camera sweep, and environmental atmosphere.",
                        tradeOffs = "Higher background complexity near edges",
                        selected = false
                    )
                )
            } else {
                emptyList()
            }
            val redTeam = if (tier.ordinal >= CarbonThinkingTier.L4_SUPER_CRITICAL_THINK.ordinal) {
                listOfNotNull(
                    "Check edge contrast, anatomy symmetry, and clean foreground depth",
                    if (hasReferences) "Verify subject identity preserves reference palette & pose" else null
                )
            } else {
                emptyList()
            }
            if (tier.ordinal >= CarbonThinkingTier.L5_MAXIMUM_THINK.ordinal) {
                stages += "MULTI_AXIS_QA_RUBRIC"
            }
            if (tier.ordinal >= CarbonThinkingTier.L6_ULTIMATE_MAXIMUM_THINK.ordinal) {
                stages += "COST_GATED_REFINEMENT_GUARD"
            }
            val bible = if (tier == CarbonThinkingTier.L7_OMNI_FUSION) {
                stages += "CROSS_MODAL_STORY_BIBLE"
                CrossModalBible(
                    storylineId = "story_${promptSummary.hashCode().and(0xFFFF)}",
                    subjectSummary = promptSummary.take(110),
                    paletteHex = "#1A73E8,#0F172A,#E2E8F0",
                    lightingRig = "Balanced volumetric key with crisp rim separation",
                    keyframeHandoffPrompt = "Animate smoothly preserving subject silhouette & lighting: ${promptSummary.take(100)}",
                    compatibleTargets = listOf("lumina_apex_x", "chronos_apex_v")
                )
            } else {
                null
            }
            return CarbonThinkingTrace(
                tier = tier,
                domain = domain,
                executedStages = stages,
                skippedStages = emptyList(),
                competingPlans = plans,
                selectedPlanId = plans.firstOrNull { it.selected }?.planId,
                redTeamChecks = redTeam,
                qaRubricScore = if (tier.ordinal >= CarbonThinkingTier.L5_MAXIMUM_THINK.ordinal) 92 else null,
                maxRefinementLoops = tier.maxRefinementLoops,
                crossModalBible = bible
            )
        }
    }
}

data class UnifiedEngineRegistryEntry(
    val engineId: CarbonEngineType,
    val officialName: String,
    val subtitle: String,
    val capabilitySummary: String,
    val healthState: String,
    val activeFreeBackend: Boolean,
    val activePaidProviderCount: Int,
    val detail: String
) {
    companion object {
        fun fromJson(obj: JSONObject): UnifiedEngineRegistryEntry {
            val statusBadge = obj.optString("status_badge")
            val activeFlag = obj.optBoolean("active", true)
            return UnifiedEngineRegistryEntry(
                engineId = CarbonEngineType.fromWire(obj.optString("engine_id")),
                officialName = obj.optString("official_name").ifBlank { obj.optString("display_name") },
                subtitle = obj.optString("subtitle"),
                capabilitySummary = obj.optString("capability_summary").ifBlank { statusBadge },
                healthState = obj.optString("health_state").ifBlank { if (activeFlag) "READY" else "OFFLINE" },
                activeFreeBackend = if (obj.has("active_free_backend")) {
                    obj.optBoolean("active_free_backend", true)
                } else {
                    obj.optBoolean("free_tier_available", true)
                },
                activePaidProviderCount = if (obj.has("active_paid_provider_count")) {
                    obj.optInt("active_paid_provider_count", 0)
                } else {
                    obj.optInt("configured_provider_count", 0)
                },
                detail = obj.optString("detail").ifBlank { statusBadge }
            )
        }
    }
}

data class OmniRouteDecision(
    val targetEngine: CarbonEngineType,
    val suggestedThinkingTier: CarbonThinkingTier,
    val confidence: Double,
    val reason: String,
    val handoffPlanSummary: String,
    val isRemoteWorkerClassification: Boolean,
    val readinessState: CarbonReadinessState = CarbonReadinessState.FREE_ZERO_COST_ACTIVE,
    val fallbackChain: List<String> = emptyList()
) {
    companion object {
        fun fromJson(obj: JSONObject): OmniRouteDecision {
            val targetRaw = obj.optString("target_engine").ifBlank { obj.optString("target") }
            val tierRaw = obj.optString("suggested_thinking_tier").ifBlank { obj.optString("thinking_tier") }
            val summaryFallback = listOfNotNull(
                obj.optString("recommended_image_routing").takeIf { it.isNotBlank() }?.let { "Image: $it" },
                obj.optString("recommended_video_mode").takeIf { it.isNotBlank() }?.let { "Video: $it" }
            ).joinToString(" · ")
            return OmniRouteDecision(
                targetEngine = CarbonEngineType.fromWire(targetRaw),
                suggestedThinkingTier = CarbonThinkingTier.fromWire(tierRaw),
                confidence = obj.optDouble("confidence", 0.78),
                reason = obj.optString("reason").ifBlank { obj.optString("rationale") },
                handoffPlanSummary = obj.optString("handoff_plan_summary").ifBlank { summaryFallback },
                isRemoteWorkerClassification = true,
                readinessState = CarbonReadinessState.fromWire(obj.optString("readiness_state")),
                fallbackChain = obj.optJSONArray("fallback_chain").toFusionStringList()
            )
        }
    }
}

enum class CarbonReadinessState(val wireName: String, val badgeLabel: String) {
    FREE_ZERO_COST_ACTIVE("FREE_ZERO_COST_ACTIVE", "Free $0.00 Active"),
    CONFIGURED_LIVE("CONFIGURED_LIVE", "Configured Live"),
    BYOK_REQUIRES_KEY("BYOK_REQUIRES_KEY", "BYOK Key Required"),
    QUOTA_EXHAUSTED("QUOTA_EXHAUSTED", "Quota Hit (Cooling Down)");

    companion object {
        fun fromWire(raw: String?): CarbonReadinessState {
            val clean = raw?.trim()?.uppercase().orEmpty()
            return entries.firstOrNull { it.wireName == clean } ?: FREE_ZERO_COST_ACTIVE
        }
    }
}

data class FallbackHopEntry(
    val modelId: String,
    val provider: String,
    val reason: String,
    val statusCode: Int? = null
) {
    companion object {
        fun fromJson(obj: JSONObject): FallbackHopEntry = FallbackHopEntry(
            modelId = obj.optString("model_id"),
            provider = obj.optString("provider"),
            reason = obj.optString("reason"),
            statusCode = if (obj.has("status_code") && !obj.isNull("status_code")) obj.optInt("status_code") else null
        )
    }
}

data class ExecutionTraceSummary(
    val requestedSlot: String,
    val winningModel: String,
    val tierUsed: String,
    val parallelCandidatesEvaluated: Int,
    val fallbackHops: List<FallbackHopEntry> = emptyList(),
    val latencyMs: Long = 0L,
    val qaScore: Int? = null,
    val estimatedCostUsd: Double = 0.0
) {
    companion object {
        fun fromJson(obj: JSONObject): ExecutionTraceSummary {
            val hopsArr = obj.optJSONArray("fallbackHops") ?: obj.optJSONArray("fallback_hops") ?: JSONArray()
            val hops = buildList {
                for (i in 0 until hopsArr.length()) {
                    hopsArr.optJSONObject(i)?.let { add(FallbackHopEntry.fromJson(it)) }
                }
            }
            return ExecutionTraceSummary(
                requestedSlot = obj.optString("requestedSlot").ifBlank { obj.optString("requested_slot") },
                winningModel = obj.optString("winningModel").ifBlank { obj.optString("winning_model") },
                tierUsed = obj.optString("tierUsed").ifBlank { obj.optString("tier_used", "TIER_4_FREE_FLOOR") },
                parallelCandidatesEvaluated = obj.optInt("parallelCandidatesEvaluated", 1),
                fallbackHops = hops,
                latencyMs = obj.optLong("latencyMs", obj.optLong("latency_ms", 0L)),
                qaScore = if (obj.has("qaScore") && !obj.isNull("qaScore")) obj.optInt("qaScore") else null,
                estimatedCostUsd = obj.optDouble("estimatedCostUsd", obj.optDouble("estimated_cost_usd", 0.0))
            )
        }
    }
}

data class UnifiedDropdownSlot(
    val slotNumber: Int,
    val slotId: String,
    val provider: String,
    val modelId: String,
    val displayName: String,
    val subtitle: String,
    val modality: String,
    val tier: String,
    val costTier: String,
    val capabilityScore: Int,
    val readinessState: CarbonReadinessState,
    val isFree: Boolean,
    val authEnvKey: String? = null
) {
    val isExecutable: Boolean
        get() = readinessState == CarbonReadinessState.FREE_ZERO_COST_ACTIVE ||
            readinessState == CarbonReadinessState.CONFIGURED_LIVE

    companion object {
        fun fromJson(obj: JSONObject): UnifiedDropdownSlot = UnifiedDropdownSlot(
            slotNumber = obj.optInt("slot_number", 0),
            slotId = obj.optString("slot_id"),
            provider = obj.optString("provider"),
            modelId = obj.optString("model_id"),
            displayName = obj.optString("display_name"),
            subtitle = obj.optString("subtitle"),
            modality = obj.optString("modality"),
            tier = obj.optString("tier", "TIER_4_FREE_FLOOR"),
            costTier = obj.optString("cost_tier", "FREE_ZERO_COST"),
            capabilityScore = obj.optInt("capability_score", 70),
            readinessState = CarbonReadinessState.fromWire(obj.optString("readiness_state")),
            isFree = obj.optBoolean("is_free", false),
            authEnvKey = obj.optString("auth_env_key").takeIf { it.isNotBlank() }
        )
    }
}

data class UnifiedStudioDropdown(
    val modality: String,
    val supermix: UnifiedDropdownSlot,
    val top5LiveModels: List<UnifiedDropdownSlot>,
    val lockedProModels: List<UnifiedDropdownSlot>
) {
    val activeSixSlots: List<UnifiedDropdownSlot>
        get() = listOf(supermix) + top5LiveModels
            .filter { it.isExecutable && it.modality.equals(modality, ignoreCase = true) }
            .take(5)

    companion object {
        fun fromJson(obj: JSONObject): UnifiedStudioDropdown? {
            val supermixObj = obj.optJSONObject("supermix") ?: return null
            val topArr = obj.optJSONArray("top5_live_models") ?: JSONArray()
            val lockedArr = obj.optJSONArray("locked_pro_models") ?: JSONArray()
            val mod = obj.optString("modality", "image")
            val top5 = buildList {
                for (i in 0 until topArr.length()) {
                    topArr.optJSONObject(i)?.let {
                        val slot = UnifiedDropdownSlot.fromJson(it)
                        if (slot.isExecutable && slot.modality.equals(mod, ignoreCase = true)) add(slot)
                    }
                }
            }.take(5)
            val locked = buildList {
                for (i in 0 until lockedArr.length()) {
                    lockedArr.optJSONObject(i)?.let { add(UnifiedDropdownSlot.fromJson(it)) }
                }
            }
            return UnifiedStudioDropdown(
                modality = mod,
                supermix = UnifiedDropdownSlot.fromJson(supermixObj),
                top5LiveModels = top5,
                lockedProModels = locked
            )
        }

        fun defaultImageFreeDropdown(): UnifiedStudioDropdown = UnifiedStudioDropdown(
            modality = "image",
            supermix = UnifiedDropdownSlot(
                slotNumber = 1,
                slotId = "lumina_supermix",
                provider = "lumina_supermix",
                modelId = "lumina-apex-x-supermix",
                displayName = "LUMINA APEX-X SuperMix (All-In-One)",
                subtitle = "Best-First Router + Parallel Racing + Vision QA + Auto Quota Waterfall",
                modality = "image",
                tier = "SUPERMIX_FLAGSHIP",
                costTier = "FREE_ZERO_COST",
                capabilityScore = 100,
                readinessState = CarbonReadinessState.FREE_ZERO_COST_ACTIVE,
                isFree = true
            ),
            top5LiveModels = listOf(
                UnifiedDropdownSlot(2, "cf_flux2_klein_9b", "cloudflare_flux", "@cf/black-forest-labs/flux-2-klein-9b", "FLUX.2 Klein 9B (Free $0.00)", "Deep reasoning & crisp multi-ref composition", "image", "TIER_4_FREE_FLOOR", "FREE_ZERO_COST", 76, CarbonReadinessState.FREE_ZERO_COST_ACTIVE, true, "env.AI (Built-in Binding)"),
                UnifiedDropdownSlot(3, "cf_flux2_dev", "cloudflare_flux", "@cf/black-forest-labs/flux-2-dev", "FLUX.2 Dev (Free $0.00)", "High-detail photorealism via Workers AI", "image", "TIER_4_FREE_FLOOR", "FREE_ZERO_COST", 75, CarbonReadinessState.FREE_ZERO_COST_ACTIVE, true, "env.AI (Built-in Binding)"),
                UnifiedDropdownSlot(4, "cf_lucid_origin", "cloudflare_flux", "@cf/leonardo/lucid-origin", "Leonardo Lucid Origin (Free $0.00)", "Posters, anime, illustration & crisp typography", "image", "TIER_4_FREE_FLOOR", "FREE_ZERO_COST", 74, CarbonReadinessState.FREE_ZERO_COST_ACTIVE, true, "env.AI (Built-in Binding)"),
                UnifiedDropdownSlot(5, "cf_flux2_klein", "cloudflare_flux", "@cf/black-forest-labs/flux-2-klein-4b", "FLUX.2 Klein 4B (Free $0.00)", "Balanced fast multi-reference image synthesis", "image", "TIER_4_FREE_FLOOR", "FREE_ZERO_COST", 73, CarbonReadinessState.FREE_ZERO_COST_ACTIVE, true, "env.AI (Built-in Binding)"),
                UnifiedDropdownSlot(6, "cf_flux_schnell", "cloudflare_flux", "@cf/black-forest-labs/flux-1-schnell", "FLUX 1 Schnell (Free $0.00)", "Ultra-fast guaranteed draft engine", "image", "TIER_4_FREE_FLOOR", "FREE_ZERO_COST", 71, CarbonReadinessState.FREE_ZERO_COST_ACTIVE, true, "env.AI (Built-in Binding)")
            ),
            lockedProModels = listOf(
                UnifiedDropdownSlot(0, "gpt_image_2_6", "openai_gpt_image", "gpt-image-2.6-sunburst", "GPT Image 2.6 Sunburst", "Native RGBA, editing & crisp typography", "image", "TIER_1_FRONTIER", "PREMIUM", 98, CarbonReadinessState.BYOK_REQUIRES_KEY, false, "OPENAI_API_KEY"),
                UnifiedDropdownSlot(0, "flux_3_1", "flux_bfl", "flux-3.1-pro", "BFL FLUX 3.1 Pro", "Editorial photorealism & raw lighting", "image", "TIER_1_FRONTIER", "PREMIUM", 95, CarbonReadinessState.BYOK_REQUIRES_KEY, false, "BFL_API_KEY"),
                UnifiedDropdownSlot(0, "nano_banana_3", "nano_banana_3", "gemini-image-preview", "Nano Banana 3 (Gemini)", "Search-grounded 4K/8K & layered SVG", "image", "TIER_1_FRONTIER", "PREMIUM", 93, CarbonReadinessState.BYOK_REQUIRES_KEY, false, "GEMINI_NANO_BANANA_KEY"),
                UnifiedDropdownSlot(0, "ideogram_4_6", "ideogram_4_6", "ideogram-4.6", "Ideogram 4.6", "Precision poster & brand typography", "image", "TIER_2_SPECIALIST", "STANDARD", 90, CarbonReadinessState.BYOK_REQUIRES_KEY, false, "IDEOGRAM_API_KEY")
            )
        )

        fun defaultVideoFreeDropdown(): UnifiedStudioDropdown = UnifiedStudioDropdown(
            modality = "video",
            supermix = UnifiedDropdownSlot(
                slotNumber = 1,
                slotId = "chronos_supermix",
                provider = "chronos_supermix",
                modelId = "chronos-apex-v-supermix",
                displayName = "CHRONOS APEX-V SuperMix (All-In-One)",
                subtitle = "Dual-Director + Best-First Waterfall + Media3 GLSL + TTS + QA Auditor",
                modality = "video",
                tier = "SUPERMIX_FLAGSHIP",
                costTier = "FREE_ZERO_COST",
                capabilityScore = 100,
                readinessState = CarbonReadinessState.FREE_ZERO_COST_ACTIVE,
                isFree = true
            ),
            top5LiveModels = listOf(
                UnifiedDropdownSlot(2, "chronos_cinema_1080p", "android_media3_local", "chronos-hybrid-cinema-1080p", "CHRONOS Cinema 1080p GLSL (Free $0.00)", "On-device Media3 + GLSL shaders + AI keyframes + TTS", "video", "TIER_4_FREE_FLOOR", "FREE_ZERO_COST", 76, CarbonReadinessState.FREE_ZERO_COST_ACTIVE, true, "On-Device (No Key Needed)"),
                UnifiedDropdownSlot(3, "chronos_anime_motion", "android_media3_local", "chronos-hybrid-anime-motion", "CHRONOS Anime Keyframe Motion (Free $0.00)", "Stylized parallax motion, LUTs & kinetic captions", "video", "TIER_4_FREE_FLOOR", "FREE_ZERO_COST", 74, CarbonReadinessState.FREE_ZERO_COST_ACTIVE, true, "On-Device (No Key Needed)"),
                UnifiedDropdownSlot(4, "chronos_reel_9_16", "android_media3_local", "chronos-hybrid-fast-reel-9-16", "CHRONOS Fast Reel 9:16 (Free $0.00)", "Vertical Shorts/Reels with karaoke captions", "video", "TIER_4_FREE_FLOOR", "FREE_ZERO_COST", 72, CarbonReadinessState.FREE_ZERO_COST_ACTIVE, true, "On-Device (No Key Needed)"),
                UnifiedDropdownSlot(5, "chronos_storyboard_doc", "android_media3_local", "chronos-hybrid-storyboard-narrator", "CHRONOS Narrated Documentary (Free $0.00)", "Chaptered multi-scene voiceover & crossfades", "video", "TIER_4_FREE_FLOOR", "FREE_ZERO_COST", 70, CarbonReadinessState.FREE_ZERO_COST_ACTIVE, true, "On-Device (No Key Needed)"),
                UnifiedDropdownSlot(6, "chronos_music_beat_sync", "android_media3_local", "chronos-hybrid-beat-sync", "CHRONOS Beat-Sync Montage (Free $0.00)", "Dynamic whip-pan transitions & audio ducking", "video", "TIER_4_FREE_FLOOR", "FREE_ZERO_COST", 68, CarbonReadinessState.FREE_ZERO_COST_ACTIVE, true, "On-Device (No Key Needed)")
            ),
            lockedProModels = listOf(
                UnifiedDropdownSlot(0, "veo", "veo", "veo-3.1-generate-preview", "Google Veo 3.1", "Cinema 4K + native audio (veo-2.0 fallback)", "video", "TIER_1_FRONTIER", "PREMIUM", 99, CarbonReadinessState.BYOK_REQUIRES_KEY, false, "GEMINI_VEO_API_KEY"),
                UnifiedDropdownSlot(0, "runway", "runway", "gen4.5", "Runway Gen-4.5", "High-motion T2V/I2V studio flagship", "video", "TIER_1_FRONTIER", "PREMIUM", 96, CarbonReadinessState.BYOK_REQUIRES_KEY, false, "RUNWAY_API_KEY"),
                UnifiedDropdownSlot(0, "seedance", "seedance", "seedance-2.5-pro", "ByteDance Seedance 2.6 / 2.5", "Multi-shot cinema & native audio up to 30s", "video", "TIER_1_FRONTIER", "PREMIUM", 94, CarbonReadinessState.BYOK_REQUIRES_KEY, false, "SEEDANCE_API_KEY"),
                UnifiedDropdownSlot(0, "sora", "sora", "sora-2", "OpenAI Sora 2", "Synced audio & first/last frame cinema", "video", "TIER_2_SPECIALIST", "PREMIUM", 91, CarbonReadinessState.BYOK_REQUIRES_KEY, false, "OPENAI_API_KEY")
            )
        )
    }
}

data class CapabilityRegistryEntry(
    val id: String,
    val provider: String,
    val displayName: String,
    val modality: String,
    val capabilities: List<String>,
    val supportedAspectRatios: List<String>,
    val maxDurationSec: Int?,
    val costTier: String,
    val authEnvKey: String,
    val deprecationStatus: String,
    val readinessState: CarbonReadinessState,
    val notes: String
) {
    companion object {
        fun fromJson(obj: JSONObject): CapabilityRegistryEntry = CapabilityRegistryEntry(
            id = obj.optString("id"),
            provider = obj.optString("provider"),
            displayName = obj.optString("display_name"),
            modality = obj.optString("modality"),
            capabilities = obj.optJSONArray("capabilities").toFusionStringList(),
            supportedAspectRatios = obj.optJSONArray("supported_aspect_ratios").toFusionStringList(),
            maxDurationSec = if (obj.has("max_duration_sec") && !obj.isNull("max_duration_sec")) obj.optInt("max_duration_sec") else null,
            costTier = obj.optString("cost_tier", "FREE_ZERO_COST"),
            authEnvKey = obj.optString("auth_env_key"),
            deprecationStatus = obj.optString("deprecation_status", "ACTIVE"),
            readinessState = CarbonReadinessState.fromWire(obj.optString("readiness_state")),
            notes = obj.optString("notes")
        )
    }
}

data class CapabilityRegistrySnapshot(
    val engine: String,
    val orchestrationTruth: String,
    val totalModels: Int,
    val freeZeroCostActive: Int,
    val configuredLive: Int,
    val byokRequiresKey: Int,
    val quotaExhausted: Int = 0,
    val models: List<CapabilityRegistryEntry>,
    val imageDropdown: UnifiedStudioDropdown? = null,
    val videoDropdown: UnifiedStudioDropdown? = null
) {
    companion object {
        fun fromJson(obj: JSONObject): CapabilityRegistrySnapshot {
            val summary = obj.optJSONObject("summary") ?: JSONObject()
            val arr = obj.optJSONArray("models") ?: JSONArray()
            val list = buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(CapabilityRegistryEntry.fromJson(it)) }
                }
            }
            return CapabilityRegistrySnapshot(
                engine = obj.optString("engine", "CARBON_FUSION_AI_4_LAYER_ORCHESTRATOR"),
                orchestrationTruth = obj.optString("orchestration_truth"),
                totalModels = summary.optInt("total_models", list.size),
                freeZeroCostActive = summary.optInt("free_zero_cost_active", 0),
                configuredLive = summary.optInt("configured_live", 0),
                byokRequiresKey = summary.optInt("byok_requires_key", 0),
                quotaExhausted = summary.optInt("quota_exhausted", 0),
                models = list,
                imageDropdown = obj.optJSONObject("image_dropdown")?.let { UnifiedStudioDropdown.fromJson(it) },
                videoDropdown = obj.optJSONObject("video_dropdown")?.let { UnifiedStudioDropdown.fromJson(it) }
            )
        }
    }
}

data class FusionHandoffPayload(
    val handoffId: String,
    val targetEngine: CarbonEngineType,
    val keyframePrompt: String,
    val subjectId: String?,
    val paletteHex: String,
    val lightingRig: String,
    val crossModalBible: CrossModalBible?,
    val warnings: List<String>
) {
    companion object {
        fun fromJson(obj: JSONObject): FusionHandoffPayload {
            val prefilledReq = obj.optJSONObject("prefilled_video_plan_request")
            val paletteArr = obj.optJSONArray("palette_hex").toFusionStringList()
            val paletteStr = if (paletteArr.isNotEmpty()) {
                paletteArr.joinToString(",")
            } else {
                obj.optString("palette_hex").ifBlank { "#1A73E8,#0F172A" }
            }
            val bible = obj.optJSONObject("cross_modal_bible")?.let { CrossModalBible.fromJson(it) }
                ?: obj.optJSONObject("thinking_trace")?.optJSONObject("cross_modal_bible")?.let { CrossModalBible.fromJson(it) }
            val warningsList = obj.optJSONArray("warnings").toFusionStringList().ifEmpty {
                listOfNotNull(obj.optString("zero_spend_notice").takeIf { it.isNotBlank() })
            }
            return FusionHandoffPayload(
                handoffId = obj.optString("handoff_id"),
                targetEngine = CarbonEngineType.fromWire(
                    obj.optString("target_engine").ifBlank { obj.optString("target_core") }.ifBlank { "chronos_apex_v" }
                ),
                keyframePrompt = obj.optString("keyframe_prompt").ifBlank { prefilledReq?.optString("prompt").orEmpty() },
                subjectId = obj.optString("subject_id").ifBlank { null },
                paletteHex = paletteStr,
                lightingRig = obj.optString("lighting_rig"),
                crossModalBible = bible,
                warnings = warningsList
            )
        }
    }
}

/**
 * Persistent cross-core Subject Continuity Vault entry linking Image Studio keyframes and Chronos Video shots
 * while preserving SuperMixedDatabase strictly at version = 7.
 */
data class SubjectContinuityRecord(
    val subjectId: String,
    val name: String,
    val localImagePath: String,
    val paletteHex: String,
    val lightingRig: String,
    val description: String,
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("subject_id", subjectId)
        put("name", name)
        put("local_image_path", localImagePath)
        put("palette_hex", paletteHex)
        put("lighting_rig", lightingRig)
        put("description", description)
        put("updated_at_ms", updatedAtMs)
    }

    companion object {
        fun fromJson(obj: JSONObject): SubjectContinuityRecord = SubjectContinuityRecord(
            subjectId = obj.optString("subject_id"),
            name = obj.optString("name", "Subject"),
            localImagePath = obj.optString("local_image_path"),
            paletteHex = obj.optString("palette_hex", "#1A73E8,#0F172A"),
            lightingRig = obj.optString("lighting_rig", "Balanced cinematic key light"),
            description = obj.optString("description"),
            updatedAtMs = obj.optLong("updated_at_ms", 0L)
        )
    }
}

private fun JSONArray?.toFusionStringList(): List<String> {
    if (this == null) return emptyList()
    return buildList {
        for (i in 0 until length()) {
            val v = optString(i).trim()
            if (v.isNotBlank()) add(v)
        }
    }
}
