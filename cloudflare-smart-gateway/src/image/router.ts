/**
 * Carbon Fusion Capability-Aware Image Provider Router & Circuit Breaker.
 * Tier 0 (Cloudflare Workers AI Free FLUX & Lucid) is always active by default when env.AI is bound.
 * Paid providers never fabricate access and report explicit capability mismatch warnings when constrained.
 */

import type { GatewayEnv } from "../providers.js";
import { estimateImageCost } from "./costEstimator.js";
import type {
  ImageBackgroundMode,
  ImageIntentCategory,
  ImageOutputFormat,
  ImageProviderCatalogEntry,
  ImageProviderId,
  ImageProviderScoreBreakdown,
  ImageReferenceInput,
  ImageResolutionTier,
  ImageRoutingMode
} from "./types.js";

class ImageProviderCircuitBreaker {
  private readonly failures = new Map<ImageProviderId, { count: number; openUntilMs: number }>();

  isOpen(provider: ImageProviderId, nowMs: number): boolean {
    const state = this.failures.get(provider);
    if (!state) return false;
    return state.openUntilMs > nowMs;
  }

  recordSuccess(provider: ImageProviderId): void {
    this.failures.delete(provider);
  }

  recordFailure(provider: ImageProviderId, nowMs: number): void {
    const prev = this.failures.get(provider)?.count ?? 0;
    const count = prev + 1;
    const cooldownMs = count >= 2 ? 120_000 : 15_000;
    this.failures.set(provider, { count, openUntilMs: nowMs + cooldownMs });
  }

  clear(): void {
    this.failures.clear();
  }
}

export const sharedImageCircuitBreaker = new ImageProviderCircuitBreaker();

export function hasConfiguredImageProviderSecret(
  env: GatewayEnv,
  provider: ImageProviderId
): boolean {
  switch (provider) {
    case "cloudflare_flux":
      return Boolean(env.AI && typeof env.AI.run === "function");
    case "openai_gpt_image":
      return Boolean(env.OPENAI_API_KEY?.trim());
    case "nano_banana_3":
      return Boolean(
        env.GEMINI_IMAGE_MODEL?.trim() &&
          (env.GEMINI_NANO_BANANA_KEY?.trim() ||
            env.GEMINI_API_KEYS?.trim() ||
            env.GEMINI_API_KEY?.trim())
      );
    case "ideogram_4_6":
      return Boolean(env.IDEOGRAM_API_KEY?.trim());
    case "flux_bfl":
      return Boolean(env.BFL_API_KEY?.trim());
    case "recraft":
      return Boolean(env.RECRAFT_API_TOKEN?.trim());
    case "meta_muse_image":
      return Boolean(env.META_MUSE_API_KEY?.trim());
    case "kling_image":
      return Boolean(env.KLING_API_KEY?.trim());
  }
}

export function resolveProviderFromRoutingMode(mode?: ImageRoutingMode): {
  provider?: ImageProviderId;
  modelId?: string;
} {
  switch (mode) {
    case "cf_flux_schnell":
      return { provider: "cloudflare_flux", modelId: "@cf/black-forest-labs/flux-1-schnell" };
    case "cf_flux2_klein":
      return { provider: "cloudflare_flux", modelId: "@cf/black-forest-labs/flux-2-klein-4b" };
    case "cf_flux2_dev":
      return { provider: "cloudflare_flux", modelId: "@cf/black-forest-labs/flux-2-dev" };
    case "cf_lucid_origin":
      return { provider: "cloudflare_flux", modelId: "@cf/leonardo/lucid-origin" };
    case "gpt_image_2_6":
      return { provider: "openai_gpt_image", modelId: "gpt-image-2.6-sunburst" };
    case "nano_banana_3":
      return { provider: "nano_banana_3" };
    case "ideogram_4_6":
      return { provider: "ideogram_4_6", modelId: "ideogram-4-6" };
    case "flux_3_1":
      return { provider: "flux_bfl", modelId: "flux-3.1-quality" };
    case "recraft_v4_1":
      return { provider: "recraft", modelId: "recraftv4_1" };
    case "meta_muse_image_2":
      return { provider: "meta_muse_image", modelId: "muse-image-2.0" };
    case "kling_image_4":
      return { provider: "kling_image", modelId: "kling-image-4.0" };
    default:
      return {};
  }
}

export function buildImageProviderCatalog(env: GatewayEnv): ImageProviderCatalogEntry[] {
  return [
    {
      provider: "cloudflare_flux",
      display_name: "Cloudflare Workers AI Free FLUX & Lucid (Tier 0)",
      default_model_id: "@cf/black-forest-labs/flux-1-schnell",
      models: [
        "@cf/black-forest-labs/flux-1-schnell",
        "@cf/black-forest-labs/flux-2-klein-4b",
        "@cf/black-forest-labs/flux-2-klein-9b",
        "@cf/black-forest-labs/flux-2-dev",
        "@cf/leonardo/lucid-origin",
        "@cf/leonardo/phoenix-1.0"
      ],
      tier: "tier_0_free",
      secret_env_name: "env.AI (Built-in Binding)",
      configured: hasConfiguredImageProviderSecret(env, "cloudflare_flux"),
      resolutions: ["1K"],
      max_resolution: "1K",
      max_reference_images: 4,
      supports_transparent_png: false,
      supports_svg_vector: false,
      supports_mask_edit: false,
      supports_layer_decompose: false,
      supports_upscale: false,
      supports_multi_image: true,
      notes: "Active by default at $0.00 using Cloudflare Workers AI Neuron free quota. Raster PNG/JPEG up to ~1280px."
    },
    {
      provider: "openai_gpt_image",
      display_name: "OpenAI GPT Image 2.6",
      default_model_id: "gpt-image-2.6-sunburst",
      models: ["gpt-image-2.6-sunburst", "gpt-image-2.6-flare"],
      tier: "paid_api",
      secret_env_name: "OPENAI_API_KEY",
      configured: hasConfiguredImageProviderSecret(env, "openai_gpt_image"),
      resolutions: ["1K", "2K"],
      max_resolution: "2K",
      max_reference_images: 8,
      supports_transparent_png: true,
      supports_svg_vector: false,
      supports_mask_edit: true,
      supports_layer_decompose: false,
      supports_upscale: false,
      supports_multi_image: true,
      notes: "Supports independent complexity + quality knobs, background=transparent (PNG/WebP), and up to 10 output variations."
    },
    {
      provider: "nano_banana_3",
      display_name: "Google Gemini Image (Explicit Model)",
      default_model_id: env.GEMINI_IMAGE_MODEL?.trim() || "unconfigured",
      models: env.GEMINI_IMAGE_MODEL?.trim() ? [env.GEMINI_IMAGE_MODEL.trim()] : [],
      tier: "paid_api",
      secret_env_name: "GEMINI_IMAGE_MODEL + GEMINI_NANO_BANANA_KEY",
      configured: hasConfiguredImageProviderSecret(env, "nano_banana_3"),
      resolutions: ["1K", "2K", "4K"],
      max_resolution: "4K",
      max_reference_images: 14,
      supports_transparent_png: false,
      supports_svg_vector: false,
      supports_mask_edit: true,
      supports_layer_decompose: false,
      supports_upscale: false,
      supports_multi_image: false,
      notes: "Requires explicit GEMINI_IMAGE_MODEL env var + Gemini API key; calls standard v1beta generateContent with IMAGE+TEXT modalities."
    },
    {
      provider: "ideogram_4_6",
      display_name: "Ideogram 4.6 Typography & Layout",
      default_model_id: "ideogram-4-6",
      models: ["ideogram-4-6", "ideogram-3"],
      tier: "paid_api",
      secret_env_name: "IDEOGRAM_API_KEY",
      configured: hasConfiguredImageProviderSecret(env, "ideogram_4_6"),
      resolutions: ["2K", "4K"],
      max_resolution: "4K",
      max_reference_images: 5,
      supports_transparent_png: false,
      supports_svg_vector: false,
      supports_mask_edit: true,
      supports_layer_decompose: true,
      supports_upscale: false,
      supports_multi_image: false,
      notes: "Best-in-class exact typography (magic_prompt=false for literal text), precise-edit, and 3.0 design layerization."
    },
    {
      provider: "flux_bfl",
      display_name: "BFL FLUX 3.1 / FLUX.2 Pro & Max",
      default_model_id: "flux-3.1-quality",
      models: ["flux-3.1-quality", "flux-3.1-fast", "flux-2-max", "flux-2-pro", "flux-2-flex", "flux-2-klein-9b"],
      tier: "paid_api",
      secret_env_name: "BFL_API_KEY",
      configured: hasConfiguredImageProviderSecret(env, "flux_bfl"),
      resolutions: ["1K", "2K", "4K"],
      max_resolution: "4K",
      max_reference_images: 8,
      supports_transparent_png: false,
      supports_svg_vector: false,
      supports_mask_edit: true,
      supports_layer_decompose: false,
      supports_upscale: false,
      supports_multi_image: false,
      notes: "Async polling photorealism & 8-reference continuity up to 4K."
    },
    {
      provider: "recraft",
      display_name: "Recraft V4.1 Vector SVG & Design",
      default_model_id: "recraftv4_1",
      models: ["recraftv4_1", "recraftv4_1_vector", "recraftv3"],
      tier: "paid_api",
      secret_env_name: "RECRAFT_API_TOKEN",
      configured: hasConfiguredImageProviderSecret(env, "recraft"),
      resolutions: ["1K", "2K"],
      max_resolution: "2K",
      max_reference_images: 2,
      supports_transparent_png: true,
      supports_svg_vector: true,
      supports_mask_edit: true,
      supports_layer_decompose: false,
      supports_upscale: false,
      supports_multi_image: false,
      retention_hours: 24,
      notes: "True mathematical SVG vector output (<path>/<circle>/<g>), brand style consistency, and V3 vectorizer / bg-remove."
    },
    {
      provider: "meta_muse_image",
      display_name: "Meta Muse Image 2",
      default_model_id: "muse-image-2.0",
      models: ["muse-image-2.0"],
      tier: "paid_api",
      secret_env_name: "META_MUSE_API_KEY",
      configured: hasConfiguredImageProviderSecret(env, "meta_muse_image"),
      resolutions: ["1K", "2K"],
      max_resolution: "2K",
      max_reference_images: 4,
      supports_transparent_png: false,
      supports_svg_vector: false,
      supports_mask_edit: false,
      supports_layer_decompose: false,
      supports_upscale: false,
      supports_multi_image: true,
      notes: "Photorealistic Meta Muse Image 2 optional adapter."
    },
    {
      provider: "kling_image",
      display_name: "Kling Image 4.0",
      default_model_id: "kling-image-4.0",
      models: ["kling-image-4.0"],
      tier: "paid_api",
      secret_env_name: "KLING_API_KEY",
      configured: hasConfiguredImageProviderSecret(env, "kling_image"),
      resolutions: ["1K", "2K", "4K", "8K"],
      max_resolution: "8K",
      max_reference_images: 10,
      supports_transparent_png: false,
      supports_svg_vector: false,
      supports_mask_edit: true,
      supports_layer_decompose: false,
      supports_upscale: true,
      supports_multi_image: true,
      notes: "Native up to 8K, 10 @id character/scene references, and coherent multi-image series (2-10 panels)."
    }
  ];
}

export function scoreImageProviders(params: {
  env: GatewayEnv;
  intent: ImageIntentCategory;
  resolution: ImageResolutionTier;
  outputFormat: ImageOutputFormat;
  background: ImageBackgroundMode;
  references: ImageReferenceInput[];
  preferredProvider?: ImageProviderId;
  routingMode?: ImageRoutingMode;
  freeOnly?: boolean;
  nowMs?: number;
}): ImageProviderScoreBreakdown[] {
  const nowMs = params.nowMs ?? Date.now();
  const catalog = buildImageProviderCatalog(params.env);
  const routeOverride = resolveProviderFromRoutingMode(params.routingMode);
  const explicitProvider = params.preferredProvider ?? routeOverride.provider;
  const needsTransparent = params.background === "transparent" || params.intent === "transparent_rgba";
  const needsSvg = params.outputFormat === "svg" || params.intent === "editable_svg";
  const needsMask = params.references.some((r) => r.role === "mask") || params.intent === "inpaint_outpaint";
  const needsLayers = params.intent === "layer_decompose";
  const needsHighRes = params.resolution === "4K" || params.resolution === "8K";
  const isTypography = params.intent === "poster_thumbnail" || params.intent === "infographic";
  const isPhotoreal =
    params.intent === "portrait" ||
    params.intent === "wildlife" ||
    params.intent === "product" ||
    params.intent === "cinematic_still" ||
    params.intent === "architecture";

  const scored: ImageProviderScoreBreakdown[] = catalog.map((entry) => {
    const circuitOpen = sharedImageCircuitBreaker.isOpen(entry.provider, nowMs);
    const warnings: string[] = [];
    const reasons: string[] = [];
    let eligible = entry.configured && !circuitOpen;
    let ineligibleReason: string | undefined;

    if (!entry.configured) {
      eligible = false;
      ineligibleReason = `${entry.secret_env_name} not configured on Cloudflare Worker.`;
    } else if (circuitOpen) {
      eligible = false;
      ineligibleReason = `Circuit breaker temporarily cooling down for ${entry.provider}.`;
    }

    if (params.freeOnly && entry.tier !== "tier_0_free") {
      eligible = false;
      ineligibleReason = "Free-only mode selected; paid provider skipped.";
    }

    if (params.references.length > entry.max_reference_images) {
      warnings.push(
        `Requested ${params.references.length} references; ${entry.display_name} accepts max ${entry.max_reference_images}.`
      );
    }

    if (needsSvg && !entry.supports_svg_vector) {
      warnings.push(
        `${entry.display_name} does not output native vector SVG paths (only Recraft V4.1 Vector or Nano Banana 3 layered SVG do).`
      );
    }
    if (needsTransparent && !entry.supports_transparent_png) {
      warnings.push(
        `${entry.display_name} outputs opaque rasters — native alpha transparency requires GPT Image 2.6, Nano Banana 3, or Recraft.`
      );
    }
    if (needsHighRes && entry.max_resolution !== "4K" && entry.max_resolution !== "8K") {
      warnings.push(
        `${entry.display_name} max output is ${entry.max_resolution}; ${params.resolution} requested.`
      );
    }
    if (needsLayers && !entry.supports_layer_decompose) {
      warnings.push(`${entry.display_name} lacks native layer decomposition (available on Nano Banana 3 & Ideogram 3).`);
    }
    if (needsMask && !entry.supports_mask_edit) {
      warnings.push(`${entry.display_name} lacks dedicated binary mask inpainting endpoint.`);
    }

    let score = entry.tier === "tier_0_free" ? 74 : 62;
    if (explicitProvider === entry.provider) {
      score += 40;
      reasons.push("Explicitly selected routing mode/provider");
    }

    if (entry.provider === "cloudflare_flux") {
      reasons.push("Tier 0 $0.00 Free active default via Workers AI");
      if (params.references.length > 0) {
        reasons.push("Supports multi-ref conditioning on FLUX.2 Klein/Dev");
      }
    }
    if (needsSvg && entry.supports_svg_vector) {
      score += entry.provider === "recraft" ? 30 : 22;
      reasons.push("Native SVG vector synthesis");
    }
    if (needsTransparent && entry.supports_transparent_png) {
      score += 22;
      reasons.push("Native RGBA transparency support");
    }
    if (isTypography && (entry.provider === "ideogram_4_6" || entry.provider === "nano_banana_3")) {
      score += entry.provider === "ideogram_4_6" ? 28 : 20;
      reasons.push("High-accuracy typography & poster layout specialist");
    }
    if (isPhotoreal && (entry.provider === "flux_bfl" || entry.provider === "openai_gpt_image" || entry.provider === "cloudflare_flux")) {
      score += entry.provider === "flux_bfl" ? 24 : 18;
      reasons.push("Photorealistic lighting & anatomy specialist");
    }
    if (params.resolution === "8K" && (entry.provider === "nano_banana_3" || entry.provider === "kling_image")) {
      score += 26;
      reasons.push("Native 8K tier support");
    }

    const modelId =
      explicitProvider === entry.provider && routeOverride.modelId
        ? routeOverride.modelId
        : params.references.length > 0 && entry.provider === "cloudflare_flux"
          ? "@cf/black-forest-labs/flux-2-klein-4b"
          : isTypography && entry.provider === "cloudflare_flux"
            ? "@cf/leonardo/lucid-origin"
            : entry.provider === "cloudflare_flux"
              ? isPhotoreal && (params.resolution === "2K" || params.resolution === "4K" || params.resolution === "8K")
                ? "@cf/black-forest-labs/flux-2-dev"
                : "@cf/black-forest-labs/flux-2-klein-4b"
              : entry.default_model_id;

    const cost = estimateImageCost({
      provider: entry.provider,
      modelId,
      resolution: params.resolution,
      outputFormat: params.outputFormat
    });

    return {
      provider: entry.provider,
      model_id: modelId,
      tier: entry.tier,
      configured: entry.configured,
      eligible,
      circuit_open: circuitOpen,
      score,
      reasons,
      ineligible_reason: ineligibleReason,
      requirement_warnings: warnings,
      estimated_cost_usd: cost.estimated_cost_usd
    };
  });

  return scored.sort((a, b) => {
    if (a.eligible !== b.eligible) return a.eligible ? -1 : 1;
    // By default prefer explicit user choice first, otherwise free Tier 0 before unrequested paid spend
    if (explicitProvider === a.provider && explicitProvider !== b.provider) return -1;
    if (explicitProvider === b.provider && explicitProvider !== a.provider) return 1;
    if (!explicitProvider && a.tier !== b.tier) return a.tier === "tier_0_free" ? -1 : 1;
    return b.score - a.score;
  });
}
