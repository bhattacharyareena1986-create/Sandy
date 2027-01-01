/**
 * Carbon Fusion AI — Unified Multi-Model Capability Registry (FUS-01)
 * & Strict 6-Slot Active Dropdown Builder (1 Combined SuperMix Flagship + Auto-Ranked Top 5 Live Models).
 * Virtual orchestration truth: never claims neural weight merging across models.
 */

import { buildImageProviderCatalog } from "../image/router.js";
import { listConfiguredProviders, type GatewayEnv } from "../providers.js";
import { buildVideoProviderCatalog } from "../video/router.js";

export type CarbonReadinessState =
  | "FREE_ZERO_COST_ACTIVE"
  | "CONFIGURED_LIVE"
  | "BYOK_REQUIRES_KEY"
  | "QUOTA_EXHAUSTED";

export type CarbonModelModality = "image" | "video" | "reasoning" | "audio" | "vision_qa";
export type CarbonCostTier = "FREE_ZERO_COST" | "LOW" | "STANDARD" | "PREMIUM";
export type CarbonDeprecationStatus = "ACTIVE" | "PREVIEW" | "DEPRECATED_BLOCKED";

export interface CarbonCapabilityEntry {
  id: string;
  provider: string;
  display_name: string;
  modality: CarbonModelModality;
  capabilities: string[];
  supported_aspect_ratios: string[];
  max_duration_sec: number | null;
  cost_tier: CarbonCostTier;
  auth_env_key: string;
  byok_header?: string;
  deprecation_status: CarbonDeprecationStatus;
  readiness_state: CarbonReadinessState;
  notes: string;
}

export interface UnifiedDropdownSlot {
  slot_number: number; // 1 = SuperMix flagship, 2..6 = Top 5 Live Models
  slot_id: string;
  provider: string;
  model_id: string;
  display_name: string;
  subtitle: string;
  modality: "image" | "video";
  tier: "SUPERMIX_FLAGSHIP" | "TIER_1_FRONTIER" | "TIER_2_SPECIALIST" | "TIER_3_FAST_CLOUD" | "TIER_4_FREE_FLOOR";
  cost_tier: CarbonCostTier;
  capability_score: number;
  readiness_state: CarbonReadinessState;
  is_free: boolean;
  auth_env_key?: string;
}

export interface UnifiedStudioDropdown {
  modality: "image" | "video";
  supermix: UnifiedDropdownSlot;
  top5_live_models: UnifiedDropdownSlot[];
  locked_pro_models: UnifiedDropdownSlot[];
}

const IMAGE_FRONTIER_RANK: Record<string, { score: number; label: string; slotId: string; tier: UnifiedDropdownSlot["tier"]; subtitle: string }> = {
  openai_gpt_image: {
    score: 99,
    label: "GPT-Image-2.6 Sunburst",
    slotId: "gpt_image_2_6",
    tier: "TIER_1_FRONTIER",
    subtitle: "Flagship photoreal, alpha transparency & instruction following"
  },
  flux_bfl: {
    score: 96,
    label: "BFL FLUX 3.1 / FLUX.2 Pro",
    slotId: "flux_3_1",
    tier: "TIER_1_FRONTIER",
    subtitle: "4K photorealism & 8-reference continuity"
  },
  nano_banana_3: {
    score: 94,
    label: "Nano Banana 3",
    slotId: "nano_banana_3",
    tier: "TIER_1_FRONTIER",
    subtitle: "Gemini native image generation & multi-ref editing"
  },
  ideogram_4_6: {
    score: 91,
    label: "Ideogram 4.6",
    slotId: "ideogram_4_6",
    tier: "TIER_2_SPECIALIST",
    subtitle: "Exact typography, posters & layer decomposition"
  },
  seedream: {
    score: 89,
    label: "Seedream 5.5",
    slotId: "seedream_5_5",
    tier: "TIER_2_SPECIALIST",
    subtitle: "ByteDance ModelArk photoreal & stylized synthesis"
  },
  recraft: {
    score: 87,
    label: "Recraft V4.1",
    slotId: "recraft_v4_1",
    tier: "TIER_2_SPECIALIST",
    subtitle: "Mathematical SVG vector & brand design"
  },
  kling_image: {
    score: 85,
    label: "Kling Image 4.0",
    slotId: "kling_image_4",
    tier: "TIER_3_FAST_CLOUD",
    subtitle: "Up to 8K & coherent multi-image series"
  },
  meta_muse_image: {
    score: 83,
    label: "Meta Muse Image 2",
    slotId: "meta_muse_image_2",
    tier: "TIER_3_FAST_CLOUD",
    subtitle: "Photorealistic optional adapter"
  }
};

const FREE_IMAGE_BACKFILL_POOL: Array<Omit<UnifiedDropdownSlot, "slot_number">> = [
  {
    slot_id: "cf_flux2_dev",
    provider: "cloudflare_flux",
    model_id: "@cf/black-forest-labs/flux-2-dev",
    display_name: "FLUX.2 Dev (Free $0.00)",
    subtitle: "High-detail Workers AI flagship",
    modality: "image",
    tier: "TIER_4_FREE_FLOOR",
    cost_tier: "FREE_ZERO_COST",
    capability_score: 79,
    readiness_state: "FREE_ZERO_COST_ACTIVE",
    is_free: true,
    auth_env_key: "env.AI (Built-in Binding)"
  },
  {
    slot_id: "cf_flux2_klein_9b",
    provider: "cloudflare_flux",
    model_id: "@cf/black-forest-labs/flux-2-klein-9b",
    display_name: "FLUX.2 Klein 9B (Free $0.00)",
    subtitle: "Deep reasoning multi-ref Workers AI",
    modality: "image",
    tier: "TIER_4_FREE_FLOOR",
    cost_tier: "FREE_ZERO_COST",
    capability_score: 77,
    readiness_state: "FREE_ZERO_COST_ACTIVE",
    is_free: true,
    auth_env_key: "env.AI (Built-in Binding)"
  },
  {
    slot_id: "cf_flux2_klein",
    provider: "cloudflare_flux",
    model_id: "@cf/black-forest-labs/flux-2-klein-4b",
    display_name: "FLUX.2 Klein 4B (Free $0.00)",
    subtitle: "Balanced fast multi-ref Workers AI",
    modality: "image",
    tier: "TIER_4_FREE_FLOOR",
    cost_tier: "FREE_ZERO_COST",
    capability_score: 75,
    readiness_state: "FREE_ZERO_COST_ACTIVE",
    is_free: true,
    auth_env_key: "env.AI (Built-in Binding)"
  },
  {
    slot_id: "cf_lucid_origin",
    provider: "cloudflare_flux",
    model_id: "@cf/leonardo/lucid-origin",
    display_name: "Lucid Origin (Free $0.00)",
    subtitle: "Anime, poster, neon & stylized art",
    modality: "image",
    tier: "TIER_4_FREE_FLOOR",
    cost_tier: "FREE_ZERO_COST",
    capability_score: 74,
    readiness_state: "FREE_ZERO_COST_ACTIVE",
    is_free: true,
    auth_env_key: "env.AI (Built-in Binding)"
  },
  {
    slot_id: "cf_flux_schnell",
    provider: "cloudflare_flux",
    model_id: "@cf/black-forest-labs/flux-1-schnell",
    display_name: "FLUX 1 Schnell (Free $0.00)",
    subtitle: "Ultra-fast guaranteed draft engine",
    modality: "image",
    tier: "TIER_4_FREE_FLOOR",
    cost_tier: "FREE_ZERO_COST",
    capability_score: 71,
    readiness_state: "FREE_ZERO_COST_ACTIVE",
    is_free: true,
    auth_env_key: "env.AI (Built-in Binding)"
  }
];

const VIDEO_FRONTIER_RANK: Record<string, { score: number; label: string; tier: UnifiedDropdownSlot["tier"]; subtitle: string }> = {
  veo: {
    score: 99,
    label: "Google Veo 3.1",
    tier: "TIER_1_FRONTIER",
    subtitle: "Cinema 4K + native audio (veo-2.0-generate-001 fallback)"
  },
  runway: {
    score: 96,
    label: "Runway Gen-4.5",
    tier: "TIER_1_FRONTIER",
    subtitle: "High-motion T2V/I2V studio flagship (gen4.5)"
  },
  seedance: {
    score: 94,
    label: "ByteDance Seedance 2.6 / 2.5",
    tier: "TIER_1_FRONTIER",
    subtitle: "Multi-shot cinema & native audio up to 30s"
  },
  gemini_omni: {
    score: 92,
    label: "Gemini Omni 1.2 Flash",
    tier: "TIER_2_SPECIALIST",
    subtitle: "Interactions API stateful edit & native audio"
  },
  sora: {
    score: 91,
    label: "OpenAI Sora 2",
    tier: "TIER_2_SPECIALIST",
    subtitle: "Synced audio & first/last frame cinema"
  },
  kling: {
    score: 89,
    label: "Kling Video 4.0 / 4.5",
    tier: "TIER_2_SPECIALIST",
    subtitle: "Draft-first promotion & multi-ref up to 45s"
  },
  wan: {
    score: 85,
    label: "Alibaba Wan 3.0",
    tier: "TIER_3_FAST_CLOUD",
    subtitle: "30fps 1080p DashScope async video"
  },
  meta_muse: {
    score: 83,
    label: "Meta Muse Video 2",
    tier: "TIER_3_FAST_CLOUD",
    subtitle: "Multi-image & audio conditioning"
  },
  huggingface: {
    score: 80,
    label: "HuggingFace LTX-2.5 Neural Video",
    tier: "TIER_3_FAST_CLOUD",
    subtitle: "Zero-billing inference with HF_TOKEN"
  }
};

const FREE_VIDEO_BACKFILL_POOL: Array<Omit<UnifiedDropdownSlot, "slot_number">> = [
  {
    slot_id: "chronos_cinema_1080p",
    provider: "android_media3_local",
    model_id: "chronos-hybrid-cinema-1080p",
    display_name: "CHRONOS Cinema 1080p GLSL (Free $0.00)",
    subtitle: "On-device Media3 + GLSL shaders + AI keyframes + TTS",
    modality: "video",
    tier: "TIER_4_FREE_FLOOR",
    cost_tier: "FREE_ZERO_COST",
    capability_score: 76,
    readiness_state: "FREE_ZERO_COST_ACTIVE",
    is_free: true,
    auth_env_key: "On-Device (No Key Needed)"
  },
  {
    slot_id: "chronos_anime_motion",
    provider: "android_media3_local",
    model_id: "chronos-hybrid-anime-motion",
    display_name: "CHRONOS Anime Keyframe Motion (Free $0.00)",
    subtitle: "Stylized parallax motion, LUTs & kinetic captions",
    modality: "video",
    tier: "TIER_4_FREE_FLOOR",
    cost_tier: "FREE_ZERO_COST",
    capability_score: 74,
    readiness_state: "FREE_ZERO_COST_ACTIVE",
    is_free: true,
    auth_env_key: "On-Device (No Key Needed)"
  },
  {
    slot_id: "chronos_reel_9_16",
    provider: "android_media3_local",
    model_id: "chronos-hybrid-fast-reel-9-16",
    display_name: "CHRONOS Fast Reel 9:16 (Free $0.00)",
    subtitle: "Vertical Shorts/Reels with karaoke captions",
    modality: "video",
    tier: "TIER_4_FREE_FLOOR",
    cost_tier: "FREE_ZERO_COST",
    capability_score: 72,
    readiness_state: "FREE_ZERO_COST_ACTIVE",
    is_free: true,
    auth_env_key: "On-Device (No Key Needed)"
  },
  {
    slot_id: "chronos_storyboard_doc",
    provider: "android_media3_local",
    model_id: "chronos-hybrid-storyboard-narrator",
    display_name: "CHRONOS Narrated Documentary (Free $0.00)",
    subtitle: "Chaptered multi-scene voiceover & crossfades",
    modality: "video",
    tier: "TIER_4_FREE_FLOOR",
    cost_tier: "FREE_ZERO_COST",
    capability_score: 70,
    readiness_state: "FREE_ZERO_COST_ACTIVE",
    is_free: true,
    auth_env_key: "On-Device (No Key Needed)"
  },
  {
    slot_id: "chronos_music_beat_sync",
    provider: "android_media3_local",
    model_id: "chronos-hybrid-beat-sync",
    display_name: "CHRONOS Beat-Sync Montage (Free $0.00)",
    subtitle: "Dynamic whip-pan transitions & audio ducking",
    modality: "video",
    tier: "TIER_4_FREE_FLOOR",
    cost_tier: "FREE_ZERO_COST",
    capability_score: 68,
    readiness_state: "FREE_ZERO_COST_ACTIVE",
    is_free: true,
    auth_env_key: "On-Device (No Key Needed)"
  }
];

function buildImageSixSlotDropdown(
  imageCatalog: ReturnType<typeof buildImageProviderCatalog>,
  workersAiBound: boolean
): UnifiedStudioDropdown {
  const supermix: UnifiedDropdownSlot = {
    slot_number: 1,
    slot_id: "lumina_supermix",
    provider: "lumina_supermix",
    model_id: "lumina-apex-x-supermix",
    display_name: "LUMINA APEX-X SuperMix (All-In-One)",
    subtitle: "Best-First Router + Parallel Racing + Vision QA + Auto Quota Waterfall",
    modality: "image",
    tier: "SUPERMIX_FLAGSHIP",
    cost_tier: "FREE_ZERO_COST",
    capability_score: 100,
    readiness_state: "FREE_ZERO_COST_ACTIVE",
    is_free: true
  };

  const livePaid: Array<Omit<UnifiedDropdownSlot, "slot_number">> = [];
  const lockedPro: UnifiedDropdownSlot[] = [];

  for (const img of imageCatalog) {
    if (img.tier === "tier_0_free") continue;
    const rankMeta = IMAGE_FRONTIER_RANK[img.provider] ?? {
      score: 80,
      label: img.display_name,
      slotId: img.provider,
      tier: "TIER_3_FAST_CLOUD" as const,
      subtitle: img.notes.slice(0, 64)
    };
    const state = img.readiness_state ?? (img.configured ? "CONFIGURED_LIVE" : "BYOK_REQUIRES_KEY");
    const slotBase: Omit<UnifiedDropdownSlot, "slot_number"> = {
      slot_id: rankMeta.slotId,
      provider: img.provider,
      model_id: img.default_model_id,
      display_name: rankMeta.label,
      subtitle: rankMeta.subtitle,
      modality: "image",
      tier: rankMeta.tier,
      cost_tier: img.max_resolution === "8K" ? "PREMIUM" : "STANDARD",
      capability_score: rankMeta.score,
      readiness_state: state,
      is_free: false,
      auth_env_key: img.secret_env_name
    };
    if (state === "CONFIGURED_LIVE") {
      livePaid.push(slotBase);
    } else {
      lockedPro.push({ slot_number: 0, ...slotBase });
    }
  }

  livePaid.sort((a, b) => b.capability_score - a.capability_score);
  lockedPro.sort((a, b) => b.capability_score - a.capability_score);

  const freeBackfill = FREE_IMAGE_BACKFILL_POOL.map((entry) => ({
    ...entry,
    readiness_state: "FREE_ZERO_COST_ACTIVE" as CarbonReadinessState,
    ...(workersAiBound ? {} : { subtitle: `${entry.subtitle} (Edge/Pollinations floor)` })
  }));

  const combinedTop5 = [...livePaid, ...freeBackfill]
    .slice(0, 5)
    .map((slot, idx) => ({ ...slot, slot_number: idx + 2 }));

  return {
    modality: "image",
    supermix,
    top5_live_models: combinedTop5,
    locked_pro_models: lockedPro
  };
}

function buildVideoSixSlotDropdown(
  videoCatalog: ReturnType<typeof buildVideoProviderCatalog>
): UnifiedStudioDropdown {
  const supermix: UnifiedDropdownSlot = {
    slot_number: 1,
    slot_id: "chronos_supermix",
    provider: "chronos_supermix",
    model_id: "chronos-apex-v-supermix",
    display_name: "CHRONOS APEX-V SuperMix (All-In-One)",
    subtitle: "Dual-Director + Best-First Waterfall + Media3 GLSL + TTS + QA Auditor",
    modality: "video",
    tier: "SUPERMIX_FLAGSHIP",
    cost_tier: "FREE_ZERO_COST",
    capability_score: 100,
    readiness_state: "FREE_ZERO_COST_ACTIVE",
    is_free: true
  };

  const livePaid: Array<Omit<UnifiedDropdownSlot, "slot_number">> = [];
  const lockedPro: UnifiedDropdownSlot[] = [];

  for (const vid of videoCatalog) {
    const rankMeta = VIDEO_FRONTIER_RANK[vid.provider] ?? {
      score: 79,
      label: vid.display_name,
      tier: "TIER_3_FAST_CLOUD" as const,
      subtitle: vid.notes.slice(0, 64)
    };
    const state = vid.readiness_state ?? (vid.configured ? "CONFIGURED_LIVE" : "BYOK_REQUIRES_KEY");
    const slotBase: Omit<UnifiedDropdownSlot, "slot_number"> = {
      slot_id: vid.provider,
      provider: vid.provider,
      model_id: vid.model_id,
      display_name: rankMeta.label,
      subtitle: rankMeta.subtitle,
      modality: "video",
      tier: rankMeta.tier,
      cost_tier: vid.provider === "huggingface" ? "LOW" : "PREMIUM",
      capability_score: rankMeta.score,
      readiness_state: state,
      is_free: false,
      auth_env_key: vid.secret_env_name
    };
    if (state === "CONFIGURED_LIVE") {
      livePaid.push(slotBase);
    } else {
      lockedPro.push({ slot_number: 0, ...slotBase });
    }
  }

  livePaid.sort((a, b) => b.capability_score - a.capability_score);
  lockedPro.sort((a, b) => b.capability_score - a.capability_score);

  const combinedTop5 = [...livePaid, ...FREE_VIDEO_BACKFILL_POOL]
    .slice(0, 5)
    .map((slot, idx) => ({ ...slot, slot_number: idx + 2 }));

  return {
    modality: "video",
    supermix,
    top5_live_models: combinedTop5,
    locked_pro_models: lockedPro
  };
}

export function buildUnifiedCapabilityRegistry(env: GatewayEnv): {
  engine: "CARBON_FUSION_AI_4_LAYER_ORCHESTRATOR";
  orchestration_truth: string;
  summary: {
    total_models: number;
    free_zero_cost_active: number;
    configured_live: number;
    byok_requires_key: number;
    quota_exhausted: number;
  };
  image_dropdown: UnifiedStudioDropdown;
  video_dropdown: UnifiedStudioDropdown;
  models: CarbonCapabilityEntry[];
} {
  const workersAiBound = Boolean(env.AI && typeof env.AI.run === "function");
  const coreProviders = listConfiguredProviders(env);
  const imageCatalog = buildImageProviderCatalog(env);
  const videoCatalog = buildVideoProviderCatalog(env);

  const models: CarbonCapabilityEntry[] = [];

  // Image Studio (LUMINA APEX-X)
  for (const img of imageCatalog) {
    const caps = ["T2I"];
    if (img.max_reference_images > 0) caps.push("I2I");
    if (img.supports_mask_edit) caps.push("Inpaint");
    if (img.supports_svg_vector || img.provider === "ideogram_4_6" || img.provider === "cloudflare_flux") {
      caps.push("Typography");
    }
    if (img.supports_upscale) caps.push("Upscale");
    if (img.supports_transparent_png) caps.push("TransparentRGBA");

    const readiness: CarbonReadinessState =
      img.readiness_state ??
      (img.tier === "tier_0_free" && img.configured
        ? "FREE_ZERO_COST_ACTIVE"
        : img.configured
          ? "CONFIGURED_LIVE"
          : "BYOK_REQUIRES_KEY");

    models.push({
      id: img.default_model_id,
      provider: img.provider,
      display_name: img.display_name,
      modality: "image",
      capabilities: caps,
      supported_aspect_ratios: ["1:1", "16:9", "9:16", "4:3", "3:4"],
      max_duration_sec: null,
      cost_tier: img.tier === "tier_0_free" ? "FREE_ZERO_COST" : img.max_resolution === "8K" ? "PREMIUM" : "STANDARD",
      auth_env_key: img.secret_env_name,
      byok_header: img.tier === "tier_0_free" ? undefined : "X-BYOK-Image-Key",
      deprecation_status: "ACTIVE",
      readiness_state: readiness,
      notes: img.notes
    });
  }

  // Video Studio (CHRONOS APEX-V)
  for (const vid of videoCatalog) {
    const caps = ["T2V"];
    if (vid.max_reference_images > 0) caps.push("I2V");
    if (vid.supports_native_audio) caps.push("NativeAudio");
    if (vid.max_duration_sec >= 12 || vid.provider === "seedance" || vid.provider === "kling") {
      caps.push("MultiShot");
    }
    if (vid.supports_conversational_edit) caps.push("Extension");

    const readiness: CarbonReadinessState =
      vid.readiness_state ?? (vid.configured ? "CONFIGURED_LIVE" : "BYOK_REQUIRES_KEY");

    models.push({
      id: vid.model_id,
      provider: vid.provider,
      display_name: vid.display_name,
      modality: "video",
      capabilities: caps,
      supported_aspect_ratios: vid.aspect_ratios,
      max_duration_sec: vid.max_duration_sec,
      cost_tier: vid.provider === "huggingface" ? "LOW" : "PREMIUM",
      auth_env_key: vid.secret_env_name,
      byok_header: "X-BYOK-Video-Key",
      deprecation_status: vid.model_slug_verified === false ? "PREVIEW" : "ACTIVE",
      readiness_state: readiness,
      notes: vid.notes
    });
  }

  // Guaranteed $0.00 Hybrid On-Device Video Engine
  models.push({
    id: "chronos-hybrid-media3-ondevice",
    provider: "android_media3_local",
    display_name: "CHRONOS Hybrid On-Device Media3 Render",
    modality: "video",
    capabilities: ["T2V", "I2V", "MultiShot", "NativeAudio", "Captions", "GLSL_VFX"],
    supported_aspect_ratios: ["16:9", "9:16", "1:1"],
    max_duration_sec: 300,
    cost_tier: "FREE_ZERO_COST",
    auth_env_key: "On-Device (No Key Needed)",
    deprecation_status: "ACTIVE",
    readiness_state: "FREE_ZERO_COST_ACTIVE",
    notes: "Guaranteed $0.00 fallback using AI keyframes + Media3 Transformer H.264/AAC + GLSL shaders + TTS."
  });

  // Audio / TTS & Vision QA (Cloudflare Workers AI Free Tier)
  models.push(
    {
      id: "@cf/deepgram/aura-2-en",
      provider: "cloudflare_workers_ai",
      display_name: "Deepgram Aura-2 TTS (+ MeloTTS fallback)",
      modality: "audio",
      capabilities: ["TTS", "Voiceover"],
      supported_aspect_ratios: [],
      max_duration_sec: 120,
      cost_tier: "FREE_ZERO_COST",
      auth_env_key: "env.AI (Built-in Binding)",
      deprecation_status: "ACTIVE",
      readiness_state: workersAiBound ? "FREE_ZERO_COST_ACTIVE" : "BYOK_REQUIRES_KEY",
      notes: "Narration synthesis at $0.00 with Android TTS offline fallback."
    },
    {
      id: "@cf/openai/whisper-large-v3-turbo",
      provider: "cloudflare_workers_ai",
      display_name: "Whisper Large v3 Turbo Alignment",
      modality: "audio",
      capabilities: ["ASR", "WordAlignment"],
      supported_aspect_ratios: [],
      max_duration_sec: 300,
      cost_tier: "FREE_ZERO_COST",
      auth_env_key: "env.AI (Built-in Binding)",
      deprecation_status: "ACTIVE",
      readiness_state: workersAiBound ? "FREE_ZERO_COST_ACTIVE" : "BYOK_REQUIRES_KEY",
      notes: "Word-level timestamps for karaoke captions."
    },
    {
      id: "@cf/moondream/moondream3.1-9B-A2B",
      provider: "cloudflare_workers_ai",
      display_name: "Moondream 3.1 Vision QA Auditor",
      modality: "vision_qa",
      capabilities: ["VisionQA", "ObjectDetection", "SurgicalRefinement"],
      supported_aspect_ratios: ["1:1", "16:9", "9:16", "4:3", "3:4"],
      max_duration_sec: null,
      cost_tier: "FREE_ZERO_COST",
      auth_env_key: "env.AI (Built-in Binding)",
      deprecation_status: "ACTIVE",
      readiness_state: workersAiBound ? "FREE_ZERO_COST_ACTIVE" : "BYOK_REQUIRES_KEY",
      notes: "Layer 4 automated quality inspection and surgical defect feedback."
    }
  );

  // Core Reasoning Pool Summary Entry
  models.push({
    id: coreProviders.length > 0 ? "carbon-fusion-llm-pool" : "unconfigured-llm-pool",
    provider: "super_mixed_core",
    display_name: "CARBON FUSION Core Reasoning Pool",
    modality: "reasoning",
    capabilities: ["Reasoning", "Coding", "JsonMode", "StoryboardPlanning"],
    supported_aspect_ratios: [],
    max_duration_sec: null,
    cost_tier: "FREE_ZERO_COST",
    auth_env_key: "GROQ/GEMINI/CEREBRAS/OPENROUTER/MISTRAL/NVIDIA_API_KEY",
    deprecation_status: "ACTIVE",
    readiness_state: coreProviders.length > 0 ? "FREE_ZERO_COST_ACTIVE" : "BYOK_REQUIRES_KEY",
    notes: `${coreProviders.length} free-tier LLM provider pool(s) currently active (${coreProviders.join(", ") || "none configured"}).`
  });

  const summary = {
    total_models: models.length,
    free_zero_cost_active: models.filter((m) => m.readiness_state === "FREE_ZERO_COST_ACTIVE").length,
    configured_live: models.filter((m) => m.readiness_state === "CONFIGURED_LIVE").length,
    byok_requires_key: models.filter((m) => m.readiness_state === "BYOK_REQUIRES_KEY").length,
    quota_exhausted: models.filter((m) => m.readiness_state === "QUOTA_EXHAUSTED").length
  };

  return {
    engine: "CARBON_FUSION_AI_4_LAYER_ORCHESTRATOR",
    orchestration_truth:
      "Virtual 4-layer orchestration router across independent provider adapters — neural weights are never merged.",
    summary,
    image_dropdown: buildImageSixSlotDropdown(imageCatalog, workersAiBound),
    video_dropdown: buildVideoSixSlotDropdown(videoCatalog),
    models
  };
}
