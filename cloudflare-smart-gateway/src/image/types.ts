/**
 * Carbon Fusion Image Intelligence Engine (LUMINA APEX-X) — Canonical Types.
 */

export type VisualThinkingMode =
  | "NORMAL_VISUAL"
  | "HIGH_VISUAL"
  | "CRITICAL_VISUAL"
  | "SUPER_CRITICAL_VISUAL"
  | "MAXIMUM_VISUAL"
  | "ULTIMATE_MAXIMUM_VISUAL";

export type ImageIntentCategory =
  | "portrait"
  | "wildlife"
  | "product"
  | "cinematic_still"
  | "architecture"
  | "poster_thumbnail"
  | "infographic"
  | "logo_icon"
  | "transparent_rgba"
  | "bg_remove"
  | "inpaint_outpaint"
  | "upscale"
  | "layer_decompose"
  | "editable_svg";

export type ImageRoutingMode =
  | "auto"
  | "cf_flux_schnell"
  | "cf_flux2_klein"
  | "cf_flux2_klein_9b"
  | "cf_flux2_dev"
  | "cf_lucid_origin"
  | "gpt_image_2_6"
  | "nano_banana_3"
  | "ideogram_4_6"
  | "flux_3_1"
  | "recraft_v4_1"
  | "meta_muse_image_2"
  | "kling_image_4"
  | "seedream_5_5"
  | "parallel_compare"
  | "super_mix_parallel"
  | "lumina_supermix";

export type ImageProviderId =
  | "cloudflare_flux"
  | "openai_gpt_image"
  | "nano_banana_3"
  | "ideogram_4_6"
  | "flux_bfl"
  | "recraft"
  | "meta_muse_image"
  | "kling_image"
  | "seedream";

export type ImageResolutionTier = "1K" | "2K" | "4K" | "8K";
export type ImageOutputFormat = "webp" | "png" | "jpeg" | "gif" | "svg";
export type ImageBackgroundMode = "opaque" | "transparent";
export type ImageReferenceRole =
  | "subject"
  | "face"
  | "style"
  | "pose"
  | "composition"
  | "product"
  | "garment"
  | "texture"
  | "lighting"
  | "background"
  | "mask";

export interface StructuredPromptBuilderInput {
  subject?: string;
  pose?: string;
  lighting?: string;
  lens?: string;
  camera_angle?: string;
  mood?: string;
}

export interface ImageReferenceInput {
  id: string;
  role: ImageReferenceRole;
  image_base64?: string;
  mime_type?: string;
  label?: string;
  subject_id?: string;
}

export interface SpatialSceneNode {
  id: string;
  label: string;
  role: "hero" | "secondary" | "background" | "typography" | "prop";
  x0: number;
  x1: number;
  y0: number;
  y1: number;
  z_order: number;
  occludes?: string[];
}

export interface SceneGraph {
  aspect_ratio: string;
  negative_space_zones: string[];
  nodes: SpatialSceneNode[];
  light_sources: Array<{ name: string; direction: string; color_temp: string; intensity: string }>;
  reflection_rules: string[];
  contact_shadow_rules: string[];
}

export interface SubjectContinuitySpec {
  subject_id: string;
  name: string;
  reference_image_ids: string[];
  preservation_constraints: string[];
  species_anatomy_lock?: string;
  compatible_with_chronos_video: boolean;
}

export interface MaterialLightingPlan {
  materials: string[];
  lighting_rig: string;
  lens_and_sensor: string;
  micro_texture_cues: string[];
  negative_constraints: string[];
}

export interface TypographyBlockSpec {
  exact_text: string;
  script_family: string;
  is_non_latin: boolean;
  placement_zone: string;
  style_direction: string;
  non_latin_risk: "low" | "medium" | "high";
  recommend_android_canvas_overlay: boolean;
}

export interface TypographyLayoutPlan {
  has_text_requirement: boolean;
  verbatim_preserve: boolean;
  blocks: TypographyBlockSpec[];
  audit_notes: string[];
}

export interface CompiledProviderPrompts {
  cloudflare_flux: string;
  openai_gpt_image: {
    prompt: string;
    complexity: "low" | "medium" | "high";
    quality: "low" | "medium" | "high" | "xhigh" | "max" | "auto";
  };
  nano_banana_3: string;
  ideogram_4_6: {
    prompt: string;
    magic_prompt: boolean;
  };
  flux_bfl: string;
  recraft: string;
  meta_muse_image: string;
  kling_image: string;
  seedream?: string;
}

export interface CarbonImageBlueprint {
  thinking_mode: VisualThinkingMode;
  thinking_tier?: import("../fusion/types.js").CarbonThinkingTier;
  thinking_trace?: import("../fusion/types.js").CarbonThinkingTrace;
  detected_language: string;
  intent: ImageIntentCategory;
  creative_brief: {
    title: string;
    subject_intent: string;
    style_direction: string;
    camera_framing: string;
    mood: string;
  };
  director_plan: string;
  scene_graph: SceneGraph;
  subjects: SubjectContinuitySpec[];
  material_lighting: MaterialLightingPlan;
  typography: TypographyLayoutPlan;
  master_prompt_en: string;
  negative_prompt: string;
  compiled_prompts: CompiledProviderPrompts;
  quality_rubric: string[];
  think_engine_used: string;
}

export interface ImageCostBreakdown {
  provider: ImageProviderId;
  model_id: string;
  tier: "tier_0_free" | "paid_api";
  resolution: ImageResolutionTier;
  image_count: number;
  unit_cost_usd: number;
  estimated_cost_usd: number;
  estimated_neurons?: number;
  daily_neuron_quota_pct?: number;
  billing_notes: string;
  retention_warning?: string;
}

export interface ImageProviderCatalogEntry {
  provider: ImageProviderId;
  display_name: string;
  default_model_id: string;
  models: string[];
  tier: "tier_0_free" | "paid_api";
  secret_env_name: string;
  configured: boolean;
  resolutions: ImageResolutionTier[];
  max_resolution: ImageResolutionTier;
  max_reference_images: number;
  supports_transparent_png: boolean;
  supports_svg_vector: boolean;
  supports_mask_edit: boolean;
  supports_layer_decompose: boolean;
  supports_upscale: boolean;
  supports_multi_image: boolean;
  retention_hours?: number;
  readiness_state?: "FREE_ZERO_COST_ACTIVE" | "CONFIGURED_LIVE" | "BYOK_REQUIRES_KEY" | "QUOTA_EXHAUSTED";
  notes: string;
}

export interface ImageProviderScoreBreakdown {
  provider: ImageProviderId;
  model_id: string;
  tier: "tier_0_free" | "paid_api";
  configured: boolean;
  eligible: boolean;
  circuit_open: boolean;
  score: number;
  reasons: string[];
  ineligible_reason?: string;
  requirement_warnings: string[];
  estimated_cost_usd: number;
}

export interface ImageQaReport {
  auditor_mode: "LIVE_MULTIMODAL_VISION" | "DETERMINISTIC_BINARY_AUDIT";
  binary_valid: boolean;
  mime_type: string;
  width?: number;
  height?: number;
  has_alpha_channel?: boolean;
  svg_vector_verified?: boolean;
  overall_score: number;
  sub_scores: {
    subject_clarity: number;
    anatomy_accuracy: number;
    typography_accuracy: number;
    composition_lighting: number;
    style_consistency: number;
    transparency_or_svg_integrity: number;
  };
  non_latin_text_detected: boolean;
  recommend_android_canvas_overlay: boolean;
  defects: string[];
  surgical_correction_prompt?: string;
  recommended_correction_mode?: "edit_prompt" | "inpaint_mask" | "canvas_text_overlay";
  detected_objects?: Array<{ label: string; box?: [number, number, number, number] }>;
  summary: string;
}

export interface GeneratedImageArtifact {
  index: number;
  mime_type: string;
  b64_json?: string;
  svg_text?: string;
  image_url?: string;
  width?: number;
  height?: number;
  layer_role?: string;
  retention_warning?: string;
}

export interface ImagePlanRequestBody {
  prompt: string;
  thinking_mode?: VisualThinkingMode;
  thinking_tier?: string;
  routing_mode?: ImageRoutingMode;
  preferred_provider?: ImageProviderId;
  aspect_ratio?: string;
  resolution?: ImageResolutionTier;
  output_format?: ImageOutputFormat;
  background?: ImageBackgroundMode;
  number_of_images?: number;
  exact_text?: string;
  references?: ImageReferenceInput[];
  subject_id?: string;
  brand_hex_colors?: string[];
  structured_prompt?: StructuredPromptBuilderInput;
  negative_prompt?: string;
}

export interface ImageGenerateRequestBody extends ImagePlanRequestBody {
  model_id?: string;
  provider?: ImageProviderId;
  complexity?: "low" | "medium" | "high";
  quality?: "low" | "medium" | "high" | "xhigh" | "max" | "auto";
  steps?: number;
  guidance?: number;
  seed?: number;
  strength?: number;
  magic_prompt?: boolean;
  use_search_grounding?: boolean;
  thinking_level?: "minimal" | "medium" | "high";
  confirmPaidRender?: boolean;
  maxApprovedCostUsd?: number;
  free_only?: boolean;
  allow_free_fallback?: boolean;
  auto_cascade?: boolean;
  blueprint?: CarbonImageBlueprint;
  compare_models?: string[];
  compare_mode?: boolean;
}

export interface ImageEditRequestBody {
  prompt: string;
  operation: "inpaint" | "outpaint" | "bg_remove" | "upscale" | "layer_decompose" | "vectorize" | "edit";
  provider?: ImageProviderId;
  routing_mode?: ImageRoutingMode;
  model_id?: string;
  base_image_base64: string;
  mask_image_base64?: string;
  mask_grayscale?: number[];
  negative_prompt?: string;
  strength?: number;
  references?: ImageReferenceInput[];
  output_format?: ImageOutputFormat;
  resolution?: ImageResolutionTier;
  background?: ImageBackgroundMode;
  upscale_factor?: "2x" | "4x" | "8k";
  magic_prompt?: boolean;
  confirmPaidRender?: boolean;
  maxApprovedCostUsd?: number;
}

export interface ImageEvaluateRequestBody {
  original_prompt: string;
  intent?: ImageIntentCategory;
  exact_text?: string;
  expect_transparent?: boolean;
  expect_svg?: boolean;
  image_base64?: string;
  svg_text?: string;
  blueprint?: CarbonImageBlueprint;
}
