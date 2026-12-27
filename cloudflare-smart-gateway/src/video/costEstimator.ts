/**
 * Carbon Fusion Cost Estimator & Zero-Spend Billing Guard Calculations.
 * Rates represent verified December 2026 reference list pricing for itemized USD estimates.
 */

import type {
  CostEstimateBreakdown,
  VideoProviderId,
  VideoResolutionTier
} from "./types.js";

const DEFAULT_MODEL_BY_PROVIDER: Record<VideoProviderId, string> = {
  gemini_omni: "gemini-omni-1.2-flash",
  veo: "veo-3.1-generate-001",
  huggingface: "Lightricks/LTX-2.5",
  kling: "kling-4.5-preview",
  meta_muse: "muse-video-2.0",
  seedance: "dreamina-seedance-2-6-261215",
  wan: "wan-3.0",
  runway: "gen-4.5",
  sora: "sora-2"
};

const RATES_USD_PER_SEC: Record<VideoProviderId, Partial<Record<VideoResolutionTier, number>>> = {
  gemini_omni: {
    "360p": 0.023,
    "720p": 0.07,
    "1080p": 0.104,
    "4k": 0.209
  },
  huggingface: {
    "480p": 0,
    "720p": 0,
    "1080p": 0
  },
  kling: {
    "480p": 0.045,
    "720p": 0.075,
    "1080p": 0.11,
    "4k": 0.18
  },
  meta_muse: {
    "720p": 0.08
  },
  seedance: {
    "480p": 0.04,
    "720p": 0.07,
    "1080p": 0.10
  },
  wan: {
    "720p": 0.05,
    "1080p": 0.085
  },
  veo: {
    "720p": 0.09,
    "1080p": 0.14,
    "4k": 0.24
  },
  runway: {
    "720p": 0.09,
    "1080p": 0.13
  },
  sora: {
    "720p": 0.10,
    "1080p": 0.30,
    "4k": 0.50
  }
};

function roundUsd(value: number): number {
  return Math.round(value * 10_000) / 10_000;
}

export function normalizeResolutionForProvider(
  provider: VideoProviderId,
  requested: VideoResolutionTier
): VideoResolutionTier {
  const rates = RATES_USD_PER_SEC[provider];
  if (rates[requested] !== undefined) return requested;
  if (provider === "huggingface") return requested === "4k" ? "1080p" : requested === "360p" ? "480p" : "720p";
  if (provider === "meta_muse") return "720p";
  if (provider === "wan") return requested === "4k" ? "1080p" : "720p";
  if (provider === "seedance") return requested === "360p" ? "480p" : requested === "4k" ? "1080p" : "720p";
  if (provider === "kling") return requested === "360p" ? "480p" : requested;
  if (provider === "veo") return requested === "360p" || requested === "480p" ? "720p" : requested;
  if (provider === "sora") return requested === "360p" || requested === "480p" ? "720p" : requested;
  if (provider === "runway") return requested === "360p" || requested === "480p" ? "720p" : requested === "4k" ? "1080p" : requested;
  // gemini_omni supports 360p, 720p, 1080p, 4k
  return requested === "480p" ? "360p" : requested;
}

export function estimateVideoCost(params: {
  provider: VideoProviderId;
  modelId?: string;
  durationSec: number;
  finalResolution?: VideoResolutionTier;
  includeAudio?: boolean;
}): CostEstimateBreakdown {
  const { provider } = params;
  const modelId = params.modelId?.trim() || DEFAULT_MODEL_BY_PROVIDER[provider];
  const duration = Math.max(1, Math.round(params.durationSec));
  const finalRes = normalizeResolutionForProvider(provider, params.finalResolution ?? "1080p");
  const rates = RATES_USD_PER_SEC[provider];

  let draftRes: VideoResolutionTier | null = null;
  let supportsDraft = false;
  if (provider === "gemini_omni") {
    draftRes = "360p";
    supportsDraft = true;
  } else if (provider === "kling") {
    draftRes = "480p";
    supportsDraft = true;
  } else if (provider === "seedance") {
    draftRes = "480p";
    supportsDraft = true;
  }

  let finalRate = rates[finalRes] ?? 0.08;
  if (provider === "veo" && (modelId.includes("fast") || modelId.includes("lite")) && finalRes === "720p") {
    finalRate = 0.05;
  }
  const draftRate = draftRes ? (rates[draftRes] ?? finalRate) : 0;

  const audioSurcharge =
    params.includeAudio && (provider === "kling" || provider === "wan" || provider === "veo")
      ? roundUsd(duration * 0.01)
      : 0;

  const draftCost = supportsDraft ? roundUsd(duration * draftRate) : 0;
  const finalCost = roundUsd(duration * finalRate + audioSurcharge);
  const totalBoth = supportsDraft ? roundUsd(draftCost + finalCost) : finalCost;

  const billingWarning =
    provider === "huggingface"
      ? "Hugging Face Inference serverless ($0.00 with HF_TOKEN) renders true neural motion directly without Gemini/Runway paid billing."
      : provider === "kling"
        ? "480p draft and 1080p conversion are billed separately on Kling 4.5 Preview."
        : supportsDraft
          ? `Draft (${draftRes}) and final (${finalRes}) are separate paid API renders.`
          : `${modelId} renders directly at ${finalRes} without a separate low-res draft endpoint.`;

  const retentionWarning =
    provider === "huggingface"
      ? "Hugging Face LTX-2.5/Wan2.2 returns MP4 stream synchronously via /content proxy — Android saves immediately."
      : provider === "wan"
        ? "Wan 3.0 signed URLs expire in 24 hours — Android downloads MP4 immediately."
        : provider === "veo"
          ? "Veo 3.1 hosted videos expire after 2 days (48h) and carry SynthID watermarking."
          : provider === "meta_muse"
            ? "Meta Muse Video 2 assets retain for 30 days at 720p 24fps H.264 + AAC."
            : provider === "sora"
              ? "OpenAI Sora 2 download URLs expire in 1 hour — Android downloads MP4 immediately."
              : "Hosted remote clips should be downloaded to device storage immediately on completion.";

  return {
    provider,
    model_id: modelId,
    duration_sec: duration,
    supports_draft_first: supportsDraft,
    draft_resolution: draftRes,
    draft_rate_per_sec_usd: draftRate,
    draft_cost_usd: draftCost,
    final_resolution: finalRes,
    final_rate_per_sec_usd: finalRate,
    final_cost_usd: finalCost,
    audio_surcharge_usd: audioSurcharge,
    total_if_draft_then_final_usd: totalBoth,
    billing_warning: billingWarning,
    retention_warning: retentionWarning
  };
}

export function validatePaidRenderApproval(params: {
  confirmPaidRender?: unknown;
  maxApprovedCostUsd?: unknown;
  estimatedCostUsd: number;
}): { ok: boolean; errorMessage?: string } {
  if (params.confirmPaidRender !== true) {
    return {
      ok: false,
      errorMessage:
        "Zero-Spend Billing Guard: confirmPaidRender=true is required before dispatching any paid video render."
    };
  }
  const cap =
    typeof params.maxApprovedCostUsd === "number" && Number.isFinite(params.maxApprovedCostUsd)
      ? params.maxApprovedCostUsd
      : -1;
  if (cap <= 0 || params.estimatedCostUsd > cap + 0.0001) {
    return {
      ok: false,
      errorMessage: `Zero-Spend Billing Guard: estimated cost $${params.estimatedCostUsd.toFixed(4)} exceeds approved cap $${Math.max(0, cap).toFixed(4)}.`
    };
  }
  return { ok: true };
}
