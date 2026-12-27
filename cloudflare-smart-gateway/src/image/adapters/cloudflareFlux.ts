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

import { buildFlux2MultipartInput, detectImageMimeFromBytes, readImageDimensionsFromBytes, sanitizePromptForModel } from "../../images.js";
import type { GatewayEnv } from "../../providers.js";
import type { GeneratedImageArtifact } from "../types.js";
import { bytesToB64, resolveDimensionsForAspect, stripDataUri, type ImageAdapterGenerateParams, type ImageAdapterResult } from "./adapterTypes.js";

const SCHNELL_FALLBACK_MODEL = "@cf/black-forest-labs/flux-1-schnell";

function extractBytesAndB64(result: unknown): { b64: string; mime: string; width?: number; height?: number } | null {
  if (typeof result === "string" && result.trim().length > 0) {
    const clean = stripDataUri(result);
    try {
      const bin = atob(clean);
      const bytes = new Uint8Array(bin.length);
      for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
      const dims = readImageDimensionsFromBytes(bytes);
      return { b64: clean, mime: detectImageMimeFromBytes(bytes), width: dims?.width, height: dims?.height };
    } catch {
      return null;
    }
  }
  if (result && typeof result === "object") {
    const obj = result as { image?: unknown };
    if (typeof obj.image === "string") {
      return extractBytesAndB64(obj.image);
    }
  }
  if (result instanceof Uint8Array || result instanceof ArrayBuffer) {
    const bytes = result instanceof Uint8Array ? result : new Uint8Array(result);
    if (bytes.byteLength === 0) return null;
    const dims = readImageDimensionsFromBytes(bytes);
    return { b64: bytesToB64(bytes), mime: detectImageMimeFromBytes(bytes), width: dims?.width, height: dims?.height };
  }
  return null;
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
    const steps = Math.max(4, Math.min(28, params.steps ?? (isKlein ? 4 : 26)));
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
  // @cf/leonardo/lucid-origin or phoenix-1.0
  return {
    prompt: sanitizedPrompt,
    width,
    height,
    guidance: params.guidance ?? 6.5,
    num_steps: Math.max(8, Math.min(35, params.steps ?? 24)),
    seed: iterSeed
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
    .slice(0, 4);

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
      decoded = extractBytesAndB64(raw);
      if (!decoded) {
        throw new Error(`Workers AI (${activeModel}) returned empty image bytes.`);
      }
    } catch (primaryErr) {
      if (activeModel.includes("flux-1-schnell")) {
        throw primaryErr;
      }
      fallbackReason = primaryErr instanceof Error ? primaryErr.message : String(primaryErr);
      activeModel = SCHNELL_FALLBACK_MODEL;
      fallbackModelUsed = SCHNELL_FALLBACK_MODEL;
      const fallbackPayload = buildPayloadForModel(activeModel, params, width, height, iterSeed, refs);
      const fallbackRaw = await env.AI.run(activeModel, fallbackPayload);
      decoded = extractBytesAndB64(fallbackRaw);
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

  return {
    provider: "cloudflare_flux",
    model_id: activeModel,
    artifacts,
    request_metadata: {
      tier: "tier_0_free",
      cost_usd: 0,
      width,
      height,
      divisible_by_8: width % 8 === 0 && height % 8 === 0,
      used_multipart_formdata: activeModel.includes("flux-2"),
      original_requested_model: requestedModel,
      ...(fallbackModelUsed ? { fallback_model_used: fallbackModelUsed, fallback_reason: fallbackReason } : {})
    }
  };
}
