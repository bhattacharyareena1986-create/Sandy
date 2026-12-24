/**
 * Tier 0 ($0.00 Free) Cloudflare Workers AI Image Adapter.
 * Uses env.AI binding directly for:
 *  - @cf/black-forest-labs/flux-1-schnell (JSON in: { prompt, width, height, steps 4..8, seed }, divisible by 8)
 *  - @cf/black-forest-labs/flux-2-klein-4b / 9b / flux-2-dev (multipart FormData wrapped in Response)
 *  - @cf/leonardo/lucid-origin / phoenix-1.0 (JSON with guidance, num_steps, seed)
 */

import { buildFlux2MultipartInput, detectImageMimeFromBytes } from "../../images.js";
import type { GatewayEnv } from "../../providers.js";
import type { GeneratedImageArtifact } from "../types.js";
import { bytesToB64, resolveDimensionsForAspect, stripDataUri, type ImageAdapterGenerateParams, type ImageAdapterResult } from "./adapterTypes.js";

function extractBytesAndB64(result: unknown): { b64: string; mime: string } | null {
  if (typeof result === "string" && result.trim().length > 0) {
    const clean = stripDataUri(result);
    try {
      const bin = atob(clean);
      const bytes = new Uint8Array(bin.length);
      for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
      return { b64: clean, mime: detectImageMimeFromBytes(bytes) };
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
    return { b64: bytesToB64(bytes), mime: detectImageMimeFromBytes(bytes) };
  }
  return null;
}

export async function generateWithCloudflareFlux(
  env: GatewayEnv,
  params: ImageAdapterGenerateParams
): Promise<ImageAdapterResult> {
  if (!env.AI || typeof env.AI.run !== "function") {
    throw new Error("Cloudflare Workers AI binding (env.AI) is not attached.");
  }

  const requestedModel = params.modelId || "@cf/black-forest-labs/flux-1-schnell";
  const count = Math.max(1, Math.min(4, params.numberOfImages || 1));
  const { width, height } = resolveDimensionsForAspect(params.aspectRatio, 1024, 16);
  const refs = params.references
    .filter((r) => r.role !== "mask" && r.image_base64)
    .map((r) => stripDataUri(r.image_base64!))
    .slice(0, 4);

  const artifacts: GeneratedImageArtifact[] = [];

  for (let i = 0; i < count; i++) {
    const iterSeed = ((params.seed ?? (Date.now() & 0x7fffffff)) + i * 7919) & 0x7fffffff || 1;
    let payload: Record<string, unknown>;

    if (requestedModel.includes("flux-2")) {
      const steps = Math.max(4, Math.min(28, params.steps ?? (requestedModel.includes("klein") ? 4 : 20)));
      payload = buildFlux2MultipartInput({
        prompt: params.prompt,
        width,
        height,
        seed: iterSeed,
        guidance: params.guidance ?? 4.5,
        includeSteps: true,
        steps,
        refImagesB64: refs
      });
    } else if (requestedModel.includes("flux-1-schnell")) {
      const steps = Math.max(4, Math.min(8, params.steps ?? 6));
      payload = {
        prompt: params.prompt,
        width,
        height,
        steps,
        seed: iterSeed
      };
    } else {
      // @cf/leonardo/lucid-origin or phoenix-1.0
      payload = {
        prompt: params.prompt,
        width,
        height,
        guidance: params.guidance ?? 6.5,
        num_steps: Math.max(8, Math.min(35, params.steps ?? 24)),
        seed: iterSeed
      };
    }

    const raw = await env.AI.run(requestedModel, payload);
    const decoded = extractBytesAndB64(raw);
    if (!decoded) {
      throw new Error(`Workers AI (${requestedModel}) returned empty image bytes.`);
    }
    artifacts.push({
      index: i,
      mime_type: decoded.mime,
      b64_json: decoded.b64,
      width,
      height
    });
  }

  return {
    provider: "cloudflare_flux",
    model_id: requestedModel,
    artifacts,
    request_metadata: {
      tier: "tier_0_free",
      cost_usd: 0,
      width,
      height,
      divisible_by_8: width % 8 === 0 && height % 8 === 0,
      used_multipart_formdata: requestedModel.includes("flux-2")
    }
  };
}
