/**
 * Tier 0 ($0.00 Free) Cloudflare Workers AI Image Adapter.
 * Uses env.AI binding directly for:
 *  - @cf/black-forest-labs/flux-1-schnell (JSON strictly: { prompt (<=2000 chars), steps 1..8 })
 *  - @cf/black-forest-labs/flux-2-klein-4b / 9b / flux-2-dev (multipart FormData wrapped in Response)
 *  - @cf/leonardo/lucid-origin / phoenix-1.0 (JSON with guidance, num_steps, seed)
 *
 * Partner models automatically fall back to @cf/black-forest-labs/flux-1-schnell on
 * Neurons/429/upstream error/empty bytes and surface `fallback_model_used` in metadata.
 */

import { buildFlux2MultipartInput, detectImageMimeFromBytes, readImageDimensionsFromBytes, sanitizePromptForModel, toBase64AndBytes } from "../../images.js";
import type { GatewayEnv } from "../../providers.js";
import type { GeneratedImageArtifact } from "../types.js";
import { resolveDimensionsForAspect, stripDataUri, type ImageAdapterEditParams, type ImageAdapterGenerateParams, type ImageAdapterResult } from "./adapterTypes.js";
import { estimateCloudflareImageNeurons } from "../costEstimator.js";

const SCHNELL_FALLBACK_MODEL = "@cf/black-forest-labs/flux-1-schnell";
export const CLOUDFLARE_NEURONS_EXHAUSTED_CODE = "CLOUDFLARE_NEURONS_EXHAUSTED";

export class CloudflareNeuronsExhaustedError extends Error {
  readonly code = CLOUDFLARE_NEURONS_EXHAUSTED_CODE;
  readonly httpStatus = 429;
  readonly modelId: string;
  readonly resetUtc = "00:00 UTC";
  readonly retryableFallback = "pollinations_or_byok";

  constructor(modelId: string, message: string) {
    super(message);
    this.name = "CloudflareNeuronsExhaustedError";
    this.modelId = modelId;
  }
}

export function isCloudflareNeuronExhaustionError(err: unknown): boolean {
  if (err instanceof CloudflareNeuronsExhaustedError) return true;
  const raw = err instanceof Error ? err.message : typeof err === "string" ? err : JSON.stringify(err ?? "");
  const lower = raw.toLowerCase();
  if (/\b3036\b/.test(lower)) return true;
  if (lower.includes("neuron") && (lower.includes("429") || lower.includes("exceed") || lower.includes("exhaust") || lower.includes("limit") || lower.includes("allocation") || lower.includes("quota"))) {
    return true;
  }
  if (lower.includes("429") && (lower.includes("quota") || lower.includes("daily allocation") || lower.includes("free allocation"))) {
    return true;
  }
  return false;
}

async function extractBytesAndB64(
  result: unknown
): Promise<{ b64: string; mime: string; width?: number; height?: number } | null> {
  const parsed = await toBase64AndBytes(result);
  if (!parsed || parsed.bytes.byteLength === 0) return null;
  const dims = readImageDimensionsFromBytes(parsed.bytes);
  return {
    b64: parsed.b64,
    mime: detectImageMimeFromBytes(parsed.bytes),
    width: dims?.width,
    height: dims?.height
  };
}

function buildPayloadForModel(
  modelId: string,
  params: ImageAdapterGenerateParams,
  width: number,
  height: number,
  iterSeed: number,
  refs: string[]
): Record<string, unknown> {
  const sanitizedPrompt = sanitizePromptForModel(params.prompt, modelId);

  if (modelId.includes("flux-2")) {
    const isKlein = modelId.includes("klein");
    const steps = Math.max(4, Math.min(28, params.steps ?? (isKlein ? 4 : 20)));
    return buildFlux2MultipartInput({
      prompt: sanitizedPrompt,
      width,
      height,
      seed: iterSeed,
      guidance: params.guidance ?? 4.5,
      includeSteps: !isKlein,
      steps,
      refImagesB64: refs
    });
  }
  if (modelId.includes("flux-1-schnell")) {
    const steps = Math.max(1, Math.min(8, params.steps ?? 4));
    return {
      prompt: sanitizedPrompt,
      steps
    };
  }
  // @cf/leonardo/lucid-origin or phoenix-1.0 (supports negative_prompt)
  const neg = params.negativePrompt?.trim();
  return {
    prompt: sanitizedPrompt,
    width,
    height,
    guidance: params.guidance ?? 6.5,
    num_steps: Math.max(8, Math.min(35, params.steps ?? 24)),
    seed: iterSeed,
    ...(neg ? { negative_prompt: neg.slice(0, 600) } : {})
  };
}

export async function generateWithCloudflareFlux(
  env: GatewayEnv,
  params: ImageAdapterGenerateParams
): Promise<ImageAdapterResult> {
  if (!env.AI || typeof env.AI.run !== "function") {
    throw new Error("Cloudflare Workers AI binding (env.AI) is not attached.");
  }

  const requestedModel = params.modelId || SCHNELL_FALLBACK_MODEL;
  const count = Math.max(1, Math.min(4, params.numberOfImages || 1));
  const { width, height } = resolveDimensionsForAspect(params.aspectRatio, 1024, 16);
  const refs = params.references
    .filter((r) => r.role !== "mask" && r.image_base64)
    .map((r) => stripDataUri(r.image_base64!))
    .slice(0, 10);

  const artifacts: GeneratedImageArtifact[] = [];
  let activeModel = requestedModel;
  let fallbackModelUsed: string | undefined;
  let fallbackReason: string | undefined;

  for (let i = 0; i < count; i++) {
    const iterSeed = ((params.seed ?? (Date.now() & 0x7fffffff)) + i * 7919) & 0x7fffffff || 1;
    let decoded: { b64: string; mime: string; width?: number; height?: number } | null = null;

    try {
      const payload = buildPayloadForModel(activeModel, params, width, height, iterSeed, refs);
      const raw = await env.AI.run(activeModel, payload);
      decoded = await extractBytesAndB64(raw);
      if (!decoded) {
        throw new Error(`Workers AI (${activeModel}) returned empty image bytes.`);
      }
    } catch (primaryErr) {
      if (isCloudflareNeuronExhaustionError(primaryErr)) {
        const msg = primaryErr instanceof Error ? primaryErr.message : String(primaryErr);
        throw new CloudflareNeuronsExhaustedError(
          activeModel,
          `Cloudflare Workers AI daily 10,000 Neurons quota exhausted (${msg.slice(0, 180)}). Resets at 00:00 UTC.`
        );
      }
      if (params.disableInternalFallback || activeModel.includes("flux-1-schnell")) {
        throw primaryErr;
      }
      fallbackReason = primaryErr instanceof Error ? primaryErr.message : String(primaryErr);
      activeModel = SCHNELL_FALLBACK_MODEL;
      fallbackModelUsed = SCHNELL_FALLBACK_MODEL;
      const fallbackPayload = buildPayloadForModel(activeModel, params, width, height, iterSeed, refs);
      let fallbackRaw: unknown;
      try {
        fallbackRaw = await env.AI.run(activeModel, fallbackPayload);
      } catch (fallbackErr) {
        if (isCloudflareNeuronExhaustionError(fallbackErr)) {
          const msg = fallbackErr instanceof Error ? fallbackErr.message : String(fallbackErr);
          throw new CloudflareNeuronsExhaustedError(
            activeModel,
            `Cloudflare Workers AI daily 10,000 Neurons quota exhausted (${msg.slice(0, 180)}). Resets at 00:00 UTC.`
          );
        }
        throw fallbackErr;
      }
      decoded = await extractBytesAndB64(fallbackRaw);
      if (!decoded) {
        throw new Error(`Workers AI fallback (${activeModel}) returned empty image bytes after ${requestedModel} failed: ${fallbackReason}`);
      }
    }

    artifacts.push({
      index: i,
      mime_type: decoded.mime,
      b64_json: decoded.b64,
      width: decoded.width ?? (activeModel.includes("flux-1-schnell") ? undefined : width),
      height: decoded.height ?? (activeModel.includes("flux-1-schnell") ? undefined : height)
    });
  }

  const neuronEst = estimateCloudflareImageNeurons({
    modelId: activeModel,
    width,
    height,
    steps: params.steps,
    imageCount: artifacts.length,
    inputImageCount: refs.length
  });

  return {
    provider: "cloudflare_flux",
    model_id: activeModel,
    artifacts,
    request_metadata: {
      tier: "tier_0_free",
      cost_usd: 0,
      estimated_neurons: neuronEst.estimated_neurons,
      daily_neuron_quota_pct: neuronEst.estimated_daily_quota_pct,
      width,
      height,
      divisible_by_8: width % 8 === 0 && height % 8 === 0,
      used_multipart_formdata: activeModel.includes("flux-2"),
      original_requested_model: requestedModel,
      ...(fallbackModelUsed ? { fallback_model_used: fallbackModelUsed, fallback_reason: fallbackReason } : {})
    }
  };
}

export const DREAMSHAPER_INPAINT_MODEL = "@cf/lykon/dreamshaper-8-lcm";

function decodeMaskBytesToGrayscale(maskB64: string): number[] {
  const cleaned = stripDataUri(maskB64);
  if (!cleaned) return [];
  try {
    const bin = atob(cleaned);
    const out = new Array<number>(bin.length);
    for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i) & 0xff;
    return out;
  } catch {
    return [];
  }
}

export async function inpaintWithDreamShaperLcm(
  env: GatewayEnv,
  params: ImageAdapterEditParams
): Promise<ImageAdapterResult> {
  if (!env.AI || typeof env.AI.run !== "function") {
    throw new Error("Cloudflare Workers AI binding (env.AI) is not attached.");
  }
  const baseClean = stripDataUri(params.baseImageBase64);
  const maskGray =
    Array.isArray(params.maskGrayscale) && params.maskGrayscale.length > 0
      ? params.maskGrayscale.map((v) => Math.max(0, Math.min(255, Math.round(v))))
      : params.maskImageBase64
        ? decodeMaskBytesToGrayscale(params.maskImageBase64)
        : [];
  const strength =
    typeof params.strength === "number" && Number.isFinite(params.strength)
      ? Math.max(0.1, Math.min(1.0, params.strength))
      : 0.78;
  const neg = params.negativePrompt?.trim();
  const payload: Record<string, unknown> = {
    prompt: sanitizePromptForModel(params.prompt, DREAMSHAPER_INPAINT_MODEL),
    image_b64: baseClean,
    mask: maskGray,
    strength,
    ...(neg ? { negative_prompt: neg.slice(0, 600) } : {})
  };

  let raw: unknown;
  try {
    raw = await env.AI.run(DREAMSHAPER_INPAINT_MODEL, payload);
  } catch (err) {
    if (isCloudflareNeuronExhaustionError(err)) {
      const msg = err instanceof Error ? err.message : String(err);
      throw new CloudflareNeuronsExhaustedError(
        DREAMSHAPER_INPAINT_MODEL,
        `Cloudflare Workers AI daily 10,000 Neurons quota exhausted (${msg.slice(0, 180)}). Resets at 00:00 UTC.`
      );
    }
    throw err;
  }
  const decoded = await extractBytesAndB64(raw);
  if (!decoded) {
    throw new Error("Workers AI DreamShaper 8 LCM inpaint returned empty image bytes.");
  }
  const neuronEst = estimateCloudflareImageNeurons({
    modelId: DREAMSHAPER_INPAINT_MODEL,
    width: decoded.width ?? 1024,
    height: decoded.height ?? 1024,
    imageCount: 1,
    hasInputReferenceImage: true
  });
  return {
    provider: "cloudflare_flux",
    model_id: DREAMSHAPER_INPAINT_MODEL,
    artifacts: [
      {
        index: 0,
        mime_type: decoded.mime,
        b64_json: decoded.b64,
        width: decoded.width ?? 1024,
        height: decoded.height ?? 1024
      }
    ],
    request_metadata: {
      tier: "tier_0_free",
      cost_usd: 0,
      estimated_neurons: neuronEst.estimated_neurons,
      daily_neuron_quota_pct: neuronEst.estimated_daily_quota_pct,
      inpaint_model: DREAMSHAPER_INPAINT_MODEL,
      mask_samples: maskGray.length,
      strength
    }
  };
}
