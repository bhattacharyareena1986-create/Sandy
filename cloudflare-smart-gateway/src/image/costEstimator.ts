/**
 * Carbon Fusion Image Cost Estimator & Zero-Spend Billing Guard.
 * Tier 0 (Cloudflare Workers AI) = $0.00.
 * Tier 1+ paid APIs show transparent itemized USD estimates and block until confirmPaidRender=true.
 */

import type {
  ImageCostBreakdown,
  ImageOutputFormat,
  ImageProviderId,
  ImageResolutionTier
} from "./types.js";

const DEFAULT_MODEL_BY_PROVIDER: Record<ImageProviderId, string> = {
  cloudflare_flux: "@cf/black-forest-labs/flux-1-schnell",
  openai_gpt_image: "gpt-image-2.6-sunburst",
  nano_banana_3: "gemini-nano-banana-3",
  ideogram_4_6: "ideogram-4-6",
  flux_bfl: "flux-3.1-quality",
  recraft: "recraftv4_1",
  meta_muse_image: "muse-image-2.0",
  kling_image: "kling-image-4.0"
};

function roundUsd(value: number): number {
  return Math.round(value * 10_000) / 10_000;
}

export function normalizeResolutionForImageProvider(
  provider: ImageProviderId,
  requested: ImageResolutionTier
): ImageResolutionTier {
  switch (provider) {
    case "cloudflare_flux":
      return "1K";
    case "openai_gpt_image":
      return requested === "4K" || requested === "8K" ? "2K" : requested;
    case "nano_banana_3":
      return requested; // Supports 1K, 2K, 4K, 8K
    case "ideogram_4_6":
      return requested === "8K" ? "4K" : requested === "1K" ? "2K" : requested;
    case "flux_bfl":
      return requested === "8K" ? "4K" : requested;
    case "recraft":
      return requested === "4K" || requested === "8K" ? "2K" : requested;
    case "meta_muse_image":
      return requested === "4K" || requested === "8K" ? "2K" : requested;
    case "kling_image":
      return requested; // Supports up to native 8K
  }
}

export function estimateImageCost(params: {
  provider: ImageProviderId;
  modelId?: string;
  resolution?: ImageResolutionTier;
  quality?: "low" | "medium" | "high" | "xhigh" | "max" | "auto";
  complexity?: "low" | "medium" | "high";
  outputFormat?: ImageOutputFormat;
  imageCount?: number;
  operation?: "generate" | "inpaint" | "outpaint" | "bg_remove" | "upscale" | "layer_decompose" | "vectorize" | "edit";
}): ImageCostBreakdown {
  const provider = params.provider;
  const modelId = params.modelId?.trim() || DEFAULT_MODEL_BY_PROVIDER[provider];
  const res = normalizeResolutionForImageProvider(provider, params.resolution ?? "1K");
  const count = Math.max(1, Math.min(10, Math.round(params.imageCount ?? 1)));

  if (provider === "cloudflare_flux") {
    return {
      provider,
      model_id: modelId,
      tier: "tier_0_free",
      resolution: "1K",
      image_count: count,
      unit_cost_usd: 0,
      estimated_cost_usd: 0,
      billing_notes: "Cloudflare Workers AI Tier 0 Free ($0.00 / included in daily Neurons quota)."
    };
  }

  let unitCost = 0.05;
  let billingNotes = "";
  let retentionWarning: string | undefined;

  switch (provider) {
    case "openai_gpt_image": {
      const q = params.quality ?? "high";
      const qBase =
        q === "low" ? 0.015 : q === "medium" ? 0.036 : q === "high" ? 0.08 : q === "xhigh" ? 0.13 : 0.17;
      const resMult = res === "2K" ? 1.5 : 1.0;
      const cMult = params.complexity === "high" ? 1.15 : params.complexity === "low" ? 0.9 : 1.0;
      unitCost = roundUsd(qBase * resMult * cMult);
      billingNotes = `GPT Image 2.6 (${modelId}, complexity=${params.complexity ?? "medium"}, quality=${q}, ${res}) estimated per image.`;
      break;
    }
    case "nano_banana_3": {
      const op = params.operation ?? "generate";
      if (op === "layer_decompose") {
        unitCost = 0.16;
      } else {
        unitCost =
          res === "8K"
            ? 0.22
            : res === "4K"
              ? 0.151
              : res === "2K"
                ? 0.101
                : 0.067;
      }
      billingNotes =
        params.outputFormat === "svg"
          ? "Nano Banana 3 native layered editable SVG generation + PNG raster preview."
          : `Gemini Nano Banana 3 (${res}, store=false) itemized rate.`;
      break;
    }
    case "ideogram_4_6": {
      const op = params.operation ?? "generate";
      if (op === "layer_decompose") {
        unitCost = 0.12;
        billingNotes = "Ideogram 3 design layer decomposition (/v2/design/layerize/ideogram-3).";
      } else if (op === "edit" || op === "inpaint") {
        unitCost = 0.09;
        billingNotes = "Ideogram 4.6 precise mask edit (/v2/image/precise-edit/ideogram-4-6).";
      } else {
        unitCost = res === "4K" ? 0.16 : 0.08;
        billingNotes = `Ideogram 4.6 ${res} typography-precision render (/v2/image/generate/ideogram-4-6).`;
      }
      break;
    }
    case "flux_bfl": {
      if (modelId.includes("fast") || modelId.includes("klein")) {
        unitCost = 0.04;
      } else if (modelId.includes("2-max") || modelId.includes("3.1-quality")) {
        unitCost = res === "4K" ? 0.12 : 0.08;
      } else {
        unitCost = res === "4K" ? 0.10 : 0.055;
      }
      billingNotes = `BFL (${modelId}, ${res}) async job rate.`;
      retentionWarning = "BFL signed sample URLs are short-lived — Gateway downloads bytes immediately.";
      break;
    }
    case "recraft": {
      const isVec =
        params.outputFormat === "svg" ||
        modelId.includes("vector") ||
        params.operation === "vectorize";
      unitCost = isVec ? 0.08 : 0.04;
      retentionWarning = "Recraft image URLs expire after 24 hours — Android persists locally right away.";
      billingNotes = isVec
        ? "Recraft V4.1 true SVG vector generation/vectorization ($0.08/asset)."
        : `Recraft (${modelId}) studio raster ($0.04/image).`;
      break;
    }
    case "meta_muse_image": {
      unitCost = 0.05;
      billingNotes = "Meta Muse Image 2 studio generation estimate.";
      break;
    }
    case "kling_image": {
      unitCost =
        res === "8K"
          ? 0.18
          : res === "4K"
            ? 0.12
            : res === "2K"
              ? 0.09
              : 0.07;
      billingNotes = `Kling Image 4.0 (${res}, series/multi-@id continuity) estimate.`;
      break;
    }
  }

  return {
    provider,
    model_id: modelId,
    tier: "paid_api",
    resolution: res,
    image_count: count,
    unit_cost_usd: unitCost,
    estimated_cost_usd: roundUsd(unitCost * count),
    billing_notes: billingNotes,
    retention_warning: retentionWarning
  };
}

export function validatePaidImageApproval(params: {
  provider: ImageProviderId;
  confirmPaidRender?: unknown;
  maxApprovedCostUsd?: unknown;
  estimatedCostUsd: number;
}): { ok: boolean; errorMessage?: string } {
  // Tier 0 Cloudflare Workers AI is always $0.00 free and NEVER requires paid render approval
  if (params.provider === "cloudflare_flux") {
    return { ok: true };
  }
  if (params.confirmPaidRender !== true) {
    return {
      ok: false,
      errorMessage:
        `Zero-Spend Billing Guard: Paid provider '${params.provider}' requires confirmPaidRender=true ` +
        `before spending ~$${params.estimatedCostUsd.toFixed(4)}. Switch to Cloudflare FLUX Tier 0 for $0.00 generation.`
    };
  }
  const cap =
    typeof params.maxApprovedCostUsd === "number" && Number.isFinite(params.maxApprovedCostUsd)
      ? params.maxApprovedCostUsd
      : -1;
  if (cap <= 0 || params.estimatedCostUsd > cap + 0.0001) {
    return {
      ok: false,
      errorMessage:
        `Zero-Spend Billing Guard: estimated cost $${params.estimatedCostUsd.toFixed(4)} exceeds approved cap $${Math.max(0, cap).toFixed(4)}.`
    };
  }
  return { ok: true };
}
