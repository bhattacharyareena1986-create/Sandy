/**
 * Carbon Fusion Omni-Core — Unified Tri-Core & 7-Tier Symmetric Thinking Types.
 */

export type CarbonEngineId =
  | "carbon_fusion_omni_auto"
  | "carbon_fusion_core"
  | "carbon_fusion_image"
  | "carbon_fusion_video";

export type CarbonThinkingTier =
  | "L1_HIGH_BASELINE"
  | "L2_HIGH_THINK"
  | "L3_CRITICAL_THINK"
  | "L4_SUPER_CRITICAL_THINK"
  | "L5_MAXIMUM_THINK"
  | "L6_ULTIMATE_MAXIMUM_THINK"
  | "L7_OMNI_FUSION";

export interface CarbonThinkingTierMeta {
  tier: CarbonThinkingTier;
  code: "L1" | "L2" | "L3" | "L4" | "L5" | "L6" | "L7";
  name: string;
  depth_summary: string;
  image_execution: string;
  video_execution: string;
}

export interface CompetingPlanCandidate {
  plan_id: "A" | "B";
  concept: string;
  strengths: string[];
  score: number;
  selected: boolean;
}

export interface CrossModalBible {
  master_theme: string;
  subject_id: string;
  locked_palette_hex: string[];
  lighting_signature: string;
  wardrobe_and_anatomy_lock: string;
  audio_sonic_signature: string;
}

export interface CarbonThinkingTrace {
  tier: CarbonThinkingTier;
  code: "L1" | "L2" | "L3" | "L4" | "L5" | "L6" | "L7";
  tier_label: string;
  executed_stages: string[];
  creative_brief: string;
  competing_plans?: CompetingPlanCandidate[];
  red_team_checks?: string[];
  qa_rubric: string[];
  max_refinement_loops: number;
  cross_modal_bible?: CrossModalBible;
  planner_engine_used: string;
}

export interface UnifiedEngineRegistryEntry {
  engine_id: CarbonEngineId;
  display_name: string;
  subtitle: string;
  status_badge: string;
  active: boolean;
  free_tier_available: boolean;
  configured_provider_count: number;
  active_providers: string[];
  supports_manual_override: boolean;
}

export type OmniAutoTarget =
  | "CORE_CHAT"
  | "IMAGE_LUMINA"
  | "VIDEO_CHRONOS"
  | "OMNI_IMAGE_TO_VIDEO";

export interface OmniRouteAttachmentHint {
  type: "image" | "video" | "audio" | "code" | "document";
  mime_type?: string;
}

export interface OmniRouteRequestBody {
  prompt: string;
  selected_engine?: CarbonEngineId | string;
  preferred_engine?: CarbonEngineId | string;
  thinking_tier?: CarbonThinkingTier | string;
  attachments?: OmniRouteAttachmentHint[];
  attachments_count?: number;
  preferred_aspect_ratio?: string;
}

export interface OmniRouteResponse {
  selected_engine: CarbonEngineId;
  target: OmniAutoTarget;
  thinking_tier: CarbonThinkingTier;
  confidence: number;
  rationale: string;
  requires_joint_handoff: boolean;
  recommended_image_routing: string;
  recommended_video_mode: string;
  readiness_state?: "FREE_ZERO_COST_ACTIVE" | "CONFIGURED_LIVE" | "BYOK_REQUIRES_KEY" | "QUOTA_EXHAUSTED";
  fallback_chain?: string[];
  thinking_trace: CarbonThinkingTrace;
}

export interface FusionHandoffRequestBody {
  prompt: string;
  thinking_tier?: CarbonThinkingTier | string;
  subject_id?: string;
  image_url?: string;
  image_base64?: string;
  image_mime_type?: string;
  palette_hex?: string[] | string;
  lighting_rig?: string;
  director_brief?: string;
  aspect_ratio?: string;
  duration_sec?: number;
  resolution?: string;
  include_audio?: boolean;
}
