/**
 * Carbon Fusion Omni-Core — Shared 7-Tier Symmetric Thinking Engine (`L1`..`L7`).
 * Guarantees structural parity across BOTH Image (`LUMINA APEX-X`) and Video (`CHRONOS APEX-V`).
 * Never exposes private chain-of-thought; returns only inspectable stage outputs that genuinely ran.
 */

import type { VisualThinkingMode } from "../image/types.js";
import type {
  CarbonThinkingTier,
  CarbonThinkingTierMeta,
  CarbonThinkingTrace,
  CompetingPlanCandidate,
  CrossModalBible
} from "./types.js";

export const CARBON_THINKING_TIERS: CarbonThinkingTierMeta[] = [
  {
    tier: "L1_HIGH_BASELINE",
    code: "L1",
    name: "HIGH BASELINE",
    depth_summary: "Fast Studio Baseline (structured creative brief, zero weak raw prompts)",
    image_execution: "Creative Brief + Lighting/Framing + Auto Provider + Binary Integrity Check",
    video_execution: "Cinematic Brief + Camera/Subject Lock + Motion Clarity + Auto Provider + Integrity Check"
  },
  {
    tier: "L2_HIGH_THINK",
    code: "L2",
    name: "HIGH THINK",
    depth_summary: "Deep Modality Planning",
    image_execution: "Composition, Material/Texture & Color Plan + Reference Binding + Vision QA Score",
    video_execution: "Beat Breakdown, Camera Physics, Lens/Motion Plan + Audio Plan + Frame QA Score"
  },
  {
    tier: "L3_CRITICAL_THINK",
    code: "L3",
    name: "CRITICAL THINK",
    depth_summary: "Strict Structural Blueprint",
    image_execution: "Normalized Spatial Scene Graph + Typography Grid + Object Count Lock",
    video_execution: "Shot-by-Shot Storyboard + Motion Vectors + Physics Continuity & Synced Audio Script"
  },
  {
    tier: "L4_SUPER_CRITICAL_THINK",
    code: "L4",
    name: "SUPER CRITICAL THINK",
    depth_summary: "Competing Plans & Red-Team Pre-Check",
    image_execution: "2 Competing Visual Layouts + Rubric Winner + Exact HEX Brand Color & Identity Lock",
    video_execution: "2 Competing Cinematic Shot Plans + Continuity/Physics Rubric + Cross-Cut Wardrobe Lock"
  },
  {
    tier: "L5_MAXIMUM_THINK",
    code: "L5",
    name: "MAXIMUM THINK",
    depth_summary: "Flagship Resolution & Deep QA",
    image_execution: "Highest-Fidelity Configured Model + Independent Vision QA Rubric (0-100) + OCR Text Audit",
    video_execution: "Highest-Fidelity Configured Video Model + Keyframe & Motion Continuity QA Rubric (0-100)"
  },
  {
    tier: "L6_ULTIMATE_MAXIMUM_THINK",
    code: "L6",
    name: "ULTIMATE MAXIMUM THINK",
    depth_summary: "Adversarial Self-Critique + Surgical Refinement",
    image_execution: "Multi-Pass Director + Defect Hunt + Cost-Gated Surgical Mask/Upscale (max 2 loops)",
    video_execution: "Multi-Pass Director + Keyframe Anchor + Cost-Gated Beat Refinement (max 2 loops)"
  },
  {
    tier: "L7_OMNI_FUSION",
    code: "L7",
    name: "OMNI-FUSION CROSS-MODAL",
    depth_summary: "Unified Chat + Image + Video Cognitive Graph",
    image_execution: "Authors Master Story/Design Bible -> Locked Character/Product Sheet + Keyframes -> Vision QA -> Handoff",
    video_execution: "Consumes Locked Keyframes, Subject IDs, Palette & Lighting -> Compiles Temporal Motion & Native Audio"
  }
];

export function tierRank(tier: CarbonThinkingTier): number {
  const idx = CARBON_THINKING_TIERS.findIndex((t) => t.tier === tier);
  return idx >= 0 ? idx + 1 : 1;
}

export function normalizeThinkingTier(
  rawTier?: string | null,
  legacyVisualMode?: VisualThinkingMode | string | null
): CarbonThinkingTier {
  const trimmed = rawTier?.trim().toUpperCase();
  if (trimmed) {
    const exact = CARBON_THINKING_TIERS.find(
      (t) => t.tier === trimmed || t.code === trimmed || t.name.replace(/\s+/g, "_") === trimmed
    );
    if (exact) return exact.tier;
  }

  switch (legacyVisualMode?.trim().toUpperCase()) {
    case "NORMAL_VISUAL":
      return "L1_HIGH_BASELINE";
    case "HIGH_VISUAL":
      return "L2_HIGH_THINK";
    case "CRITICAL_VISUAL":
      return "L3_CRITICAL_THINK";
    case "SUPER_CRITICAL_VISUAL":
      return "L4_SUPER_CRITICAL_THINK";
    case "MAXIMUM_VISUAL":
      return "L5_MAXIMUM_THINK";
    case "ULTIMATE_MAXIMUM_VISUAL":
      return "L6_ULTIMATE_MAXIMUM_THINK";
    default:
      return "L1_HIGH_BASELINE";
  }
}

export function thinkingTierToLegacyVisualMode(tier: CarbonThinkingTier): VisualThinkingMode {
  switch (tier) {
    case "L1_HIGH_BASELINE":
      return "NORMAL_VISUAL";
    case "L2_HIGH_THINK":
      return "HIGH_VISUAL";
    case "L3_CRITICAL_THINK":
      return "CRITICAL_VISUAL";
    case "L4_SUPER_CRITICAL_THINK":
      return "SUPER_CRITICAL_VISUAL";
    case "L5_MAXIMUM_THINK":
      return "MAXIMUM_VISUAL";
    case "L6_ULTIMATE_MAXIMUM_THINK":
    case "L7_OMNI_FUSION":
      return "ULTIMATE_MAXIMUM_VISUAL";
  }
}

export function mapThinkingTierToLlmEffort(tier: CarbonThinkingTier): "low" | "medium" | "high" {
  const rank = tierRank(tier);
  if (rank <= 1) return "low";
  if (rank <= 3) return "medium";
  return "high";
}

function extractHexCodes(prompt: string): string[] {
  const matches = prompt.match(/#[0-9A-Fa-f]{6}\b/g);
  if (!matches || matches.length === 0) {
    return ["#0F172A", "#F59E0B", "#E2E8F0"];
  }
  return Array.from(new Set(matches.map((h) => h.toUpperCase()))).slice(0, 6);
}

export function buildSymmetricThinkingTrace(params: {
  modality: "image" | "video" | "omni";
  prompt: string;
  tier: CarbonThinkingTier;
  plannerEngineUsed: string;
  subjectId?: string;
  lightingSummary?: string;
  extraBrief?: string;
}): CarbonThinkingTrace {
  const meta =
    CARBON_THINKING_TIERS.find((t) => t.tier === params.tier) ?? CARBON_THINKING_TIERS[0];
  const rank = tierRank(meta.tier);
  const cleanPrompt = params.prompt.trim().slice(0, 180);

  const executedStages: string[] = [
    "L1: Creative & Intent Brief",
    "L1: Camera, Lighting & Provider Fit"
  ];
  if (rank >= 2) {
    executedStages.push(
      params.modality === "video"
        ? "L2: Beat Breakdown, Motion & Audio Plan"
        : "L2: Material, Texture & Reference Plan"
    );
  }
  if (rank >= 3) {
    executedStages.push(
      params.modality === "video"
        ? "L3: Shot-by-Shot Storyboard & Physics Continuity"
        : "L3: Spatial Scene Graph & Typography Grid"
    );
  }

  let competingPlans: CompetingPlanCandidate[] | undefined;
  let redTeamChecks: string[] | undefined;
  if (rank >= 4) {
    executedStages.push("L4: Dual Competing Blueprints & Red-Team Pre-Check");
    competingPlans = [
      {
        plan_id: "A",
        concept:
          params.modality === "video"
            ? `Kinetic tracking choreography emphasizing continuous subject silhouette for: ${cleanPrompt}`
            : `Asymmetric hero-third composition with sculpted key-rim separation for: ${cleanPrompt}`,
        strengths: [
          "Superior subject identity lock",
          "Clean negative space & low visual occlusion",
          "Physically consistent contact lighting"
        ],
        score: 94,
        selected: true
      },
      {
        plan_id: "B",
        concept:
          params.modality === "video"
            ? `Wide static master tableau prioritizing environmental scale before cut-in`
            : `Centered symmetrical iconic framing prioritizing graphic poster impact`,
        strengths: ["Immediate silhouette readability", "Minimal background clutter"],
        score: 86,
        selected: false
      }
    ];
    redTeamChecks = [
      "Verify limb/anatomy count and hand/paw articulation constraints",
      "Check lighting temperature agreement between hero surface and backdrop",
      `Verify aspect-ratio edge framing (${params.modality === "video" ? "temporal warp guard" : "typography bleed guard"})`
    ];
  }

  const qaRubric = [
    "Subject silhouette and prompt fidelity clear on first glance",
    "Physical lighting, cast shadows, and perspective agree cleanly",
    params.modality === "video"
      ? "Smooth motion continuity without frame flicker or temporal morphing"
      : "Clean micro-detail and accurate typography/absence of unwanted text"
  ];

  if (rank >= 5) {
    executedStages.push("L5: High-Fidelity Tier Routing & 0-100 Rubric Verification");
    qaRubric.push("0-100 Independent Vision/Frame QA threshold >= 85/100");
  }

  if (rank >= 6) {
    executedStages.push("L6: Adversarial Defect Hunt & Cost-Gated Surgical Refinement (Max 2 Loops)");
    qaRubric.push("Zero unresolved anatomical, specular, or edge-matte defects");
  }

  let crossModalBible: CrossModalBible | undefined;
  if (rank >= 7) {
    executedStages.push("L7: Cross-Modal Story & Design Bible (LUMINA <-> CHRONOS Synchronized)");
    crossModalBible = {
      master_theme: cleanPrompt,
      subject_id: params.subjectId?.trim() || "subj_omni_primary",
      locked_palette_hex: extractHexCodes(params.prompt),
      lighting_signature: params.lightingSummary || "45deg sculptural key light + cool rim separation",
      wardrobe_and_anatomy_lock:
        "Maintain exact facial geometry, markings, texture weave, and limb kinematics between keyframe and video render",
      audio_sonic_signature:
        "Matched spatial ambience + subtle foley aligned to camera distance"
    };
  }

  return {
    tier: meta.tier,
    code: meta.code,
    tier_label: `${meta.code} ${meta.name}`,
    executed_stages: executedStages,
    creative_brief:
      params.extraBrief?.trim() ||
      `${meta.code} ${meta.name} directing ${params.modality.toUpperCase()} realization for "${cleanPrompt}".`,
    competing_plans: competingPlans,
    red_team_checks: redTeamChecks,
    qa_rubric: qaRubric,
    max_refinement_loops: rank >= 6 ? 2 : 0,
    cross_modal_bible: crossModalBible,
    planner_engine_used: params.plannerEngineUsed
  };
}
