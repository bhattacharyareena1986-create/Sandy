/**
 * Carbon Fusion Omni-Core — Unified Tri-Core Router & Cross-Modal Handoff Orchestrator.
 * Fuses Core 1 (Super Mixed Multi Model), Core 2 (LUMINA APEX-X Image), and Core 3 (CHRONOS APEX-V Video).
 */

import type { FailoverRuntimeOptions } from "../failover.js";
import { buildImageProviderCatalog } from "../image/router.js";
import { listConfiguredProviders, type GatewayEnv } from "../providers.js";
import { buildVideoProviderCatalog } from "../video/router.js";
import { buildSymmetricThinkingTrace, normalizeThinkingTier } from "./thinking.js";
import type {
  CarbonEngineId,
  CarbonThinkingTier,
  FusionHandoffRequestBody,
  OmniAutoTarget,
  OmniRouteRequestBody,
  OmniRouteResponse,
  UnifiedEngineRegistryEntry
} from "./types.js";

function normalizeRequestedEngine(raw?: string): CarbonEngineId {
  const clean = (raw ?? "").trim().toLowerCase();
  if (clean === "carbon_fusion_core" || clean === "super_mixed_core" || clean === "core_super_mixed") {
    return "carbon_fusion_core";
  }
  if (clean === "carbon_fusion_image" || clean === "lumina_apex_x" || clean === "image_lumina_apex_x") {
    return "carbon_fusion_image";
  }
  if (clean === "carbon_fusion_video" || clean === "chronos_apex_v" || clean === "video_chronos_apex_v") {
    return "carbon_fusion_video";
  }
  return "carbon_fusion_omni_auto";
}

export function buildUnifiedEngineRegistry(env: GatewayEnv): UnifiedEngineRegistryEntry[] {
  const coreProviders = listConfiguredProviders(env);
  const workersAiBound = Boolean(env.AI && typeof env.AI.run === "function");
  const coreActiveCount = coreProviders.length + (workersAiBound ? 1 : 0);

  const imageCatalog = buildImageProviderCatalog(env);
  const configuredImages = imageCatalog.filter((c) => c.configured);

  const videoCatalog = buildVideoProviderCatalog(env);
  const configuredVideos = videoCatalog.filter((c) => c.configured);

  const imageBadge =
    configuredImages.length > 1
      ? `Tier 0 Free FLUX (${configuredImages.length} active)`
      : workersAiBound
        ? "Tier 0 Free FLUX Active ($0.00)"
        : "Waiting for Workers AI / Key";

  const videoBadge =
    configuredVideos.length > 0
      ? `${configuredVideos.length} Paid API Ready + Free 4D Director`
      : "Free 4D Director & Storyboard ($0.00)";

  const omniActive = coreActiveCount > 0 || configuredImages.length > 0;

  return [
    {
      engine_id: "carbon_fusion_omni_auto",
      display_name: "CARBON FUSION OMNI-AUTO",
      subtitle: "Core + Image + Video Fusion",
      status_badge: omniActive
        ? `Tri-Core Live (${coreActiveCount} Chat · ${configuredImages.length} Img · ${configuredVideos.length} Vid)`
        : "Deterministic Director Ready ($0.00)",
      active: true,
      free_tier_available: true,
      configured_provider_count: coreActiveCount + configuredImages.length + configuredVideos.length,
      active_providers: [
        ...coreProviders,
        ...configuredImages.map((i) => i.provider),
        ...configuredVideos.map((v) => v.provider)
      ],
      supports_manual_override: true
    },
    {
      engine_id: "carbon_fusion_core",
      display_name: "CARBON FUSION CORE",
      subtitle: "Super Mixed Multi Model",
      status_badge:
        coreActiveCount > 0
          ? `${coreActiveCount} Free LLM Providers Active ($0.00)`
          : "No Free LLM Keys Configured",
      active: coreActiveCount > 0,
      free_tier_available: true,
      configured_provider_count: coreActiveCount,
      active_providers: [...coreProviders, ...(workersAiBound ? ["workers_ai"] : [])],
      supports_manual_override: true
    },
    {
      engine_id: "carbon_fusion_image",
      display_name: "CARBON FUSION IMAGE",
      subtitle: "LUMINA APEX-X",
      status_badge: imageBadge,
      active: configuredImages.length > 0,
      free_tier_available: workersAiBound,
      configured_provider_count: configuredImages.length,
      active_providers: configuredImages.map((i) => i.provider),
      supports_manual_override: true
    },
    {
      engine_id: "carbon_fusion_video",
      display_name: "CARBON FUSION VIDEO",
      subtitle: "CHRONOS APEX-V",
      status_badge: videoBadge,
      active: true,
      free_tier_available: true,
      configured_provider_count: configuredVideos.length,
      active_providers: configuredVideos.map((v) => v.provider),
      supports_manual_override: true
    }
  ];
}

export function classifyOmniRoute(
  body: OmniRouteRequestBody,
  env: GatewayEnv
): OmniRouteResponse {
  const rawPrompt = (body.prompt ?? "").trim();
  const lower = rawPrompt.toLowerCase();
  const attachments = Array.isArray(body.attachments) ? body.attachments : [];
  const hasImageAttach = attachments.some((a) => a.type === "image");
  const hasVideoAttach = attachments.some((a) => a.type === "video");
  const hasAudioAttach = attachments.some((a) => a.type === "audio");

  const requestedEngine = normalizeRequestedEngine(body.selected_engine ?? body.preferred_engine);
  const videoVerbPattern =
    /\b(video|animate|animation|cinematic|clip|film|movie|camera\s+(?:pan|dolly|orbit|zoom)|motion|fps|timelapse|storyboard|reel|shorts)\b/i;
  const imageVerbPattern =
    /\b(image|picture|photo|poster|logo|svg|illustration|portrait|wallpaper|draw|render\s+an?\s+image|thumbnail|transparent\s+png|sketch)\b/i;
  const jointHandoffPattern =
    /\b(first\s+create\s+(?:an?\s+)?image|generate\s+keyframe\s+(?:and|then)\s+animate|image\s+to\s+video|character\s+sheet\s+then\s+video|poster\s+then\s+video)\b/i;

  let target: OmniAutoTarget;
  let confidence = 0.86;
  let rationale = "Auto-routed via Tri-Core semantic & attachment classifier.";
  let defaultTier: CarbonThinkingTier = normalizeThinkingTier(body.thinking_tier, "CRITICAL_VISUAL");

  if (requestedEngine === "carbon_fusion_core") {
    target = "CORE_CHAT";
    confidence = 0.99;
    rationale = "Locked explicitly to CARBON FUSION CORE (Super Mixed Multi Model).";
  } else if (requestedEngine === "carbon_fusion_image") {
    target = "IMAGE_LUMINA";
    confidence = 0.99;
    rationale = "Locked explicitly to CARBON FUSION IMAGE (LUMINA APEX-X).";
  } else if (requestedEngine === "carbon_fusion_video") {
    target = "VIDEO_CHRONOS";
    confidence = 0.99;
    rationale = "Locked explicitly to CARBON FUSION VIDEO (CHRONOS APEX-V).";
  } else if (jointHandoffPattern.test(lower) || (imageVerbPattern.test(lower) && videoVerbPattern.test(lower))) {
    target = "OMNI_IMAGE_TO_VIDEO";
    confidence = 0.94;
    rationale =
      "Detected joint visual design + motion intent: author locked keyframe in LUMINA APEX-X then hand off at L7 to CHRONOS APEX-V.";
    if (!body.thinking_tier) {
      defaultTier = "L7_OMNI_FUSION";
    }
  } else if (hasVideoAttach || hasAudioAttach || videoVerbPattern.test(lower)) {
    target = "VIDEO_CHRONOS";
    confidence = 0.91;
    rationale = hasVideoAttach
      ? "Video attachment present -> routed to CHRONOS APEX-V."
      : "Temporal/camera motion verbs detected -> routed to CHRONOS APEX-V.";
  } else if (hasImageAttach || imageVerbPattern.test(lower)) {
    target = "IMAGE_LUMINA";
    confidence = 0.9;
    rationale = hasImageAttach
      ? "Image attachment present -> routed to LUMINA APEX-X."
      : "Static visual/design verbs detected -> routed to LUMINA APEX-X.";
  } else {
    target = "CORE_CHAT";
    confidence = 0.89;
    rationale = "Text/coding/reasoning intent -> routed to CARBON FUSION CORE (Super Mixed Multi Model).";
  }

  const configuredImages = buildImageProviderCatalog(env).filter((p) => p.configured);
  const configuredVideos = buildVideoProviderCatalog(env).filter((p) => p.configured);

  const trace = buildSymmetricThinkingTrace({
    modality: target === "IMAGE_LUMINA" ? "image" : target === "VIDEO_CHRONOS" ? "video" : "omni",
    prompt: rawPrompt,
    tier: defaultTier,
    plannerEngineUsed: "Carbon Omni-Auto Classifier",
    extraBrief: rationale
  });

  const hasAnyFreeFallback = Boolean(env.AI && typeof env.AI.run === "function");
  const readinessState =
    target === "VIDEO_CHRONOS"
      ? configuredVideos.length > 0
        ? "CONFIGURED_LIVE"
        : "FREE_ZERO_COST_ACTIVE"
      : target === "IMAGE_LUMINA"
        ? configuredImages.some((i) => i.tier === "tier_0_free")
          ? "FREE_ZERO_COST_ACTIVE"
          : configuredImages.length > 0
            ? "CONFIGURED_LIVE"
            : "BYOK_REQUIRES_KEY"
        : hasAnyFreeFallback
          ? "FREE_ZERO_COST_ACTIVE"
          : "BYOK_REQUIRES_KEY";

  const imageRank = new Map<string, number>([
    ["openai_gpt_image", 98],
    ["flux_bfl", 95],
    ["nano_banana_3", 93],
    ["ideogram_4_6", 90],
    ["seedream", 88],
    ["recraft", 86],
    ["kling_image", 84],
    ["meta_muse_image", 82],
    ["cloudflare_flux", 72]
  ]);
  const videoRank = new Map<string, number>([
    ["sora", 98],
    ["veo", 96],
    ["runway", 94],
    ["kling", 91],
    ["seedance", 88],
    ["gemini_omni", 86],
    ["meta_muse", 84],
    ["wan", 82],
    ["huggingface", 74]
  ]);
  const rankedImages = [...configuredImages].sort(
    (a, b) => (imageRank.get(b.provider) ?? 70) - (imageRank.get(a.provider) ?? 70)
  );
  const rankedVideos = [...configuredVideos].sort(
    (a, b) => (videoRank.get(b.provider) ?? 70) - (videoRank.get(a.provider) ?? 70)
  );

  const fallbackChain =
    target === "VIDEO_CHRONOS"
      ? [...rankedVideos.map((v) => v.model_id), "chronos-hybrid-media3-ondevice"]
      : target === "IMAGE_LUMINA"
        ? [
            ...rankedImages.map((i) => i.default_model_id),
            "@cf/black-forest-labs/flux-1-schnell"
          ].filter((v, idx, arr) => arr.indexOf(v) === idx)
        : ["super_mixed_core", "chronos-hybrid-media3-ondevice"];

  return {
    selected_engine: requestedEngine,
    target,
    thinking_tier: defaultTier,
    confidence,
    rationale,
    requires_joint_handoff: target === "OMNI_IMAGE_TO_VIDEO",
    recommended_image_routing: rankedImages[0]?.default_model_id ?? "@cf/black-forest-labs/flux-1-schnell",
    recommended_video_mode: rankedVideos.length > 0 ? "LIVE_VIDEO_RENDER" : "FREE_DIRECTOR_STORYBOARD_MODE",
    readiness_state: readinessState,
    fallback_chain: fallbackChain,
    thinking_trace: trace
  };
}

export async function buildFusionHandoffPayload(
  body: FusionHandoffRequestBody,
  env: GatewayEnv,
  _runtime: FailoverRuntimeOptions = {}
) {
  const tier = normalizeThinkingTier(body.thinking_tier ?? "L7_OMNI_FUSION", "ULTIMATE_MAXIMUM_VISUAL");
  const subjectId = body.subject_id?.trim() || "subj_lumina_to_chronos_01";
  const rawPalette = Array.isArray(body.palette_hex)
    ? body.palette_hex
    : typeof body.palette_hex === "string"
      ? body.palette_hex.split(",").map((s) => s.trim()).filter(Boolean)
      : [];
  const palette = rawPalette.length > 0
    ? rawPalette.slice(0, 6)
    : ["#0F172A", "#F59E0B", "#E2E8F0"];
  const lighting = body.lighting_rig?.trim() || "45deg sculptural key light + cool rim separation";
  const cleanPrompt = body.prompt.trim();

  const videoPrompt =
    `${cleanPrompt}. Continuity lock [${subjectId}]: maintain exact wardrobe, face/anatomy silhouette, ` +
    `palette ${palette.join("/")}, and lighting (${lighting}) from locked LUMINA keyframe.` +
    (body.director_brief?.trim() ? ` Director Brief: ${body.director_brief.trim()}` : "");

  const references = [];
  if (body.image_url?.trim()) {
    references.push({
      type: "image" as const,
      role: "first_frame" as const,
      uri: body.image_url.trim()
    });
  } else if (body.image_base64?.trim()) {
    references.push({
      type: "image" as const,
      role: "first_frame" as const,
      data_base64: body.image_base64.trim(),
      mime_type: body.image_mime_type?.trim() || "image/png"
    });
  }

  const configuredVideos = buildVideoProviderCatalog(env).filter((v) => v.configured);
  const trace = buildSymmetricThinkingTrace({
    modality: "omni",
    prompt: cleanPrompt,
    tier,
    plannerEngineUsed: "L7 Omni-Fusion Handoff Bridge",
    subjectId,
    lightingSummary: lighting,
    extraBrief: `Lumina Keyframe -> Chronos Video Job (${references.length} locked ref frame)`
  });

  return {
    handoff_id: `omni_hf_${Date.now().toString(36)}`,
    source_core: "carbon_fusion_image",
    target_core: "carbon_fusion_video",
    thinking_tier: tier,
    subject_id: subjectId,
    palette_hex: palette,
    lighting_rig: lighting,
    video_execution_mode: configuredVideos.length > 0 ? "LIVE_VIDEO_RENDER" : "FREE_DIRECTOR_STORYBOARD_MODE",
    prefilled_video_plan_request: {
      prompt: videoPrompt,
      duration_sec: body.duration_sec ?? 8,
      aspect_ratio: body.aspect_ratio ?? "16:9",
      resolution: body.resolution ?? "720p",
      include_audio: body.include_audio ?? true,
      thinking_tier: tier,
      free_plan_mode: configuredVideos.length === 0,
      references
    },
    thinking_trace: trace,
    zero_spend_notice:
      configuredVideos.length === 0
        ? "Free 4D Director & Storyboard mode ready ($0.00). Paid renders still require confirmPaidRender=true."
        : "Keyframe locked for Chronos. Paid video dispatch still enforces Zero-Spend Billing Guard (confirmPaidRender=true)."
  };
}
