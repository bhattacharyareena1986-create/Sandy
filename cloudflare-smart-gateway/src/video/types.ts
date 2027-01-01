/**
 * Carbon Fusion Video Intelligence Engine — Core Type Definitions.
 */

export type VideoProviderId =
  | "gemini_omni"
  | "kling"
  | "meta_muse"
  | "seedance"
  | "wan"
  | "veo"
  | "huggingface"
  | "runway"
  | "sora";

export type VideoAudioMode =
  | "NATIVE_AUDIO"
  | "VOICE_ACTING_SCRIPT"
  | "PURE_SFX_AMBIENT"
  | "SILENT";

export type VideoEngineTier =
  | "NEURAL_VIDEO_TRUE_MOTION"
  | "STORYBOARD_CINEMA_FALLBACK";

export interface VideoGenerationRequest {
  prompt: string; // Full user prompt up to 12,000 chars (never sliced to 2,000)
  durationSec: number; // Supports 4s..60s (single-clip 4..15s or multi-clip chained up to 60s)
  aspectRatio: VideoAspectRatio;
  resolution: VideoResolutionTier;
  audioMode: VideoAudioMode;
  explicitSpokenScript?: string | null;
  sfxAndAmbientCues?: string | null;
  firstFrameBase64?: string | null;
  heroReferenceBase64?: string | null;
  previousInteractionId?: string | null;
  preferredProvider?: VideoProviderId;
  modelId?: string;
}

export interface VideoGenerationResult {
  engineTier: VideoEngineTier;
  providerUsed: VideoProviderId | "carbon_storyboard";
  modelUsed: string;
  actualDurationSec: number;
  clipCount: number;
  includesNativeAudio: boolean;
  fallbackReason?: string | null;
  providerErrors?: string[];
}

export type VideoIntent =
  | "TEXT_TO_VIDEO"
  | "IMAGE_TO_VIDEO"
  | "FIRST_LAST_FRAME"
  | "MULTI_REF_CONSISTENCY"
  | "CONVERSATIONAL_EDIT"
  | "VIDEO_EXTENSION"
  | "MULTI_SHOT_FILM"
  | "FREE_STORYBOARD_PLAN";

export type VideoExecutionMode =
  | "LIVE_VIDEO_RENDER"
  | "FREE_DIRECTOR_STORYBOARD_MODE";

export type NormalizedVideoJobStatus =
  | "QUEUED"
  | "PLANNING"
  | "RENDERING_DRAFT"
  | "AWAITING_UPSCALE_APPROVAL"
  | "RENDERING_FINAL"
  | "AUDITING"
  | "COMPLETED"
  | "FAILED"
  | "CANCELLED"
  | "CONTENT_BLOCKED";

export type VideoResolutionTier = "360p" | "480p" | "720p" | "1080p" | "4k";

export type VideoAspectRatio = "16:9" | "9:16" | "1:1" | "4:3" | "3:4" | "21:9";

export type ReferenceMediaRole =
  | "first_frame"
  | "last_frame"
  | "subject"
  | "style"
  | "voice"
  | "motion"
  | "previous_video";

export interface ReferenceMediaInput {
  type: "image" | "video" | "audio";
  uri?: string;
  data_base64?: string;
  mime_type?: string;
  role?: ReferenceMediaRole;
  duration_sec?: number;
  width?: number;
  height?: number;
  fps?: number;
  has_rotation_metadata?: boolean;
}

export interface ContinuityBible {
  character_sheets: string[];
  creature_or_object_anatomy: string[];
  environment_lighting: string;
  color_palette: string;
  lens_and_film_look: string;
}

export interface DirectorShot {
  shot_id: number;
  duration_sec: number;
  camera_movement: string;
  subject_action: string;
  physics_constraints: string;
  dialogue_with_speaker: string;
  sfx_and_ambience: string;
  transition_to_next: string;
}

export interface CompiledProviderPrompts {
  gemini_omni: string;
  kling: string;
  meta_muse: string;
  seedance: string;
  wan: string;
  veo: string;
  huggingface?: string;
  sora?: string;
}

export interface DirectorBlueprint {
  title: string;
  intent: VideoIntent;
  aspect_ratio: VideoAspectRatio;
  target_duration_sec: number;
  resolution_tier: VideoResolutionTier;
  include_audio: boolean;
  thinking_tier?: string;
  thinking_trace?: import("../fusion/types.js").CarbonThinkingTrace;
  continuity_bible: ContinuityBible;
  shots: DirectorShot[];
  compiled_prompts: CompiledProviderPrompts;
  planner_provider: string;
  planner_model: string;
  planner_mode: "LIVE_ENSEMBLE_LLM" | "DETERMINISTIC_BLUEPRINT";
}

export interface CostEstimateBreakdown {
  provider: VideoProviderId;
  model_id: string;
  duration_sec: number;
  supports_draft_first: boolean;
  draft_resolution: VideoResolutionTier | null;
  draft_rate_per_sec_usd: number;
  draft_cost_usd: number;
  final_resolution: VideoResolutionTier;
  final_rate_per_sec_usd: number;
  final_cost_usd: number;
  audio_surcharge_usd: number;
  total_if_draft_then_final_usd: number;
  billing_warning: string;
  retention_warning: string;
}

export interface ProviderScoreBreakdown {
  provider: VideoProviderId;
  model_id: string;
  configured: boolean;
  eligible: boolean;
  ineligible_reason?: string;
  total_score: number;
  dimensions: {
    duration_fit: number;
    reference_count_fit: number;
    audio_dialogue_fit: number;
    draft_mode_support: number;
    iterative_edit_fit: number;
    cost_efficiency: number;
    health_circuit_breaker: number;
  };
  rationale: string;
  availability_status?: "CONFIGURED_READY" | "UNVERIFIED_PREVIEW_SLUG" | "UNAVAILABLE_UNCONFIGURED";
  model_slug_verified?: boolean;
}

export interface VideoProviderCatalogEntry {
  provider: VideoProviderId;
  display_name: string;
  model_id: string;
  secret_env_name: string;
  configured: boolean;
  min_duration_sec: number;
  max_duration_sec: number;
  resolutions: VideoResolutionTier[];
  aspect_ratios: VideoAspectRatio[];
  max_reference_images: number;
  max_reference_videos: number;
  max_reference_audios: number;
  supports_draft_first: boolean;
  supports_conversational_edit: boolean;
  supports_native_audio: boolean;
  supports_first_last_frame: boolean;
  first_last_frame_max_sec: number | null;
  retention_hours: number;
  notes: string;
  availability_status?: "CONFIGURED_READY" | "UNVERIFIED_PREVIEW_SLUG" | "UNAVAILABLE_UNCONFIGURED";
  readiness_state?: "FREE_ZERO_COST_ACTIVE" | "CONFIGURED_LIVE" | "BYOK_REQUIRES_KEY" | "QUOTA_EXHAUSTED";
  model_slug_verified?: boolean;
}

export interface CarbonVideoJob {
  job_id: string;
  provider: VideoProviderId | "carbon_storyboard";
  model_id: string;
  mode: VideoExecutionMode;
  engine_tier?: VideoEngineTier;
  fallback_reason?: string | null;
  rescue_banner?: string | null;
  fallback_hops?: Array<{ model_id: string; provider: string; reason: string; status_code?: number }>;
  execution_trace?: Record<string, unknown>;
  provider_errors?: string[];
  status: NormalizedVideoJobStatus;
  upstream_id?: string;
  draft_id?: string;
  interaction_id?: string;
  video_url?: string;
  video_base64?: string;
  download_proxy_path?: string;
  expires_at?: string;
  estimated_cost_usd: number;
  resolution: VideoResolutionTier;
  duration_sec: number;
  aspect_ratio: VideoAspectRatio;
  block_reasons?: string[];
  error_message?: string;
  safety_identifier?: string;
  blueprint?: DirectorBlueprint;
  created_at: string;
  updated_at: string;
  job_token?: string;
  cancelled_job_token?: string;
  metadata?: Record<string, unknown>;
}

export interface VideoQaReport {
  job_id: string;
  auditor_mode: "LIVE_MULTIMODAL_VISION" | "HEURISTIC_STATIC_AUDIT";
  subject_identity_score: number;
  temporal_motion_score: number;
  prompt_adherence_score: number;
  overall_score: number;
  artifacts_detected: string[];
  surgical_edit_prompt: string | null;
  recommend_upscale: boolean;
  summary: string;
}

export interface VideoPlanRequestBody {
  prompt: string;
  duration_sec?: number;
  aspect_ratio?: string;
  resolution?: string;
  include_audio?: boolean;
  audio_mode?: VideoAudioMode;
  explicit_spoken_script?: string;
  sfx_and_ambient_cues?: string;
  global_identity_anchor?: string;
  thinking_tier?: string;
  preferred_provider?: string;
  free_plan_mode?: boolean;
  previous_interaction_id?: string;
  is_edit?: boolean;
  is_extension?: boolean;
  references?: ReferenceMediaInput[];
}

export interface VideoCreateJobRequestBody extends VideoPlanRequestBody {
  provider?: string;
  model_id?: string;
  render_stage?: "DRAFT" | "FINAL";
  confirmPaidRender?: boolean;
  maxApprovedCostUsd?: number;
  safety_seed?: string;
  blueprint?: DirectorBlueprint;
  seed?: number;
  prompt_extend?: boolean;
  auto_cascade?: boolean;
  allow_free_fallback?: boolean;
}
