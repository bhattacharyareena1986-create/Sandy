/**
 * Adapter: ByteDance Seedream 5.5 (`SEEDREAM_API_KEY` / `BYTEPLUS_API_KEY` / `SEEDANCE_API_KEY`).
 * Calls BytePlus ModelArk OpenAI-compatible `/images/generations` endpoint with configurable model override.
 */

import { collectAllConfiguredSecrets, type GatewayEnv } from "../../providers.js";
import { redactSecrets } from "../../security.js";
import type { GeneratedImageArtifact } from "../types.js";
import {
  downloadRemoteAssetToBase64,
  resolveDimensionsForAspect,
  stripDataUri,
  type ImageAdapterGenerateParams,
  type ImageAdapterResult
} from "./adapterTypes.js";

const DEFAULT_SEEDREAM_BASE = "https://ark.ap-southeast.bytepluses.com/api/v3";
export const SEEDREAM_DEFAULT_MODEL = "seedream-5-5-261101";

const DEPRECATED_SEEDREAM_MODELS = new Set([
  "seedream-2",
  "seedream-3.0",
  "doubao-seedream-3-0-t2i-250415"
]);

function resolveSeedreamSize(aspectRatio: string, resolution: string): string {
  const maxLongEdge =
    resolution === "4K" || resolution === "8K"
      ? 2048
      : resolution === "2K"
        ? 1536
        : 1024;
  const dims = resolveDimensionsForAspect(aspectRatio, maxLongEdge, 16);
  return `${dims.width}x${dims.height}`;
}

export async function generateWithSeedream(
  env: GatewayEnv,
  params: ImageAdapterGenerateParams,
  fetchImpl: typeof fetch = fetch
): Promise<ImageAdapterResult> {
  const apiKey =
    env.SEEDREAM_API_KEY?.trim() ||
    env.BYTEPLUS_API_KEY?.trim() ||
    env.SEEDANCE_API_KEY?.trim();
  if (!apiKey) {
    throw new Error(
      "SEEDREAM_API_KEY (or BYTEPLUS_API_KEY) not configured on Cloudflare Worker."
    );
  }

  const requestedModel = (
    env.SEEDREAM_MODEL_ID?.trim() ||
    params.modelId?.trim() ||
    SEEDREAM_DEFAULT_MODEL
  );
  if (DEPRECATED_SEEDREAM_MODELS.has(requestedModel.toLowerCase())) {
    throw new Error(
      `Deprecated Seedream model "${requestedModel}" is blocked. Use "${SEEDREAM_DEFAULT_MODEL}".`
    );
  }

  const baseUrl = (
    env.SEEDREAM_BASE_URL?.trim() ||
    env.BYTEPLUS_BASE_URL?.trim() ||
    DEFAULT_SEEDREAM_BASE
  ).replace(/\/+$/, "");

  const imageRefs = params.references
    .filter((r) => r.role !== "mask" && r.image_base64)
    .slice(0, 4)
    .map(
      (r) =>
        `data:${r.mime_type || "image/png"};base64,${stripDataUri(r.image_base64!)}`
    );

  const responseFormat = params.outputFormat === "jpeg" ? "b64_json" : "b64_json";
  const body: Record<string, unknown> = {
    model: requestedModel,
    prompt: params.prompt,
    size: resolveSeedreamSize(params.aspectRatio, params.resolution),
    response_format: responseFormat,
    watermark: false,
    ...(typeof params.seed === "number" ? { seed: Math.round(params.seed) } : {}),
    ...(typeof params.guidance === "number" ? { guidance_scale: params.guidance } : {}),
    ...(imageRefs.length > 0 ? { image: imageRefs.length === 1 ? imageRefs[0] : imageRefs } : {})
  };

  const resp = await fetchImpl(`${baseUrl}/images/generations`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${apiKey}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify(body)
  });

  if (!resp.ok) {
    const errText = await resp.text().catch(() => "");
    throw new Error(
      redactSecrets(
        `Seedream 5.5 HTTP ${resp.status}: ${errText.slice(0, 280)}`,
        collectAllConfiguredSecrets(env)
      )
    );
  }

  const json = (await resp.json()) as {
    data?: Array<{ b64_json?: string; url?: string }>;
  };
  const items = Array.isArray(json.data) ? json.data : [];
  const artifacts: GeneratedImageArtifact[] = [];

  for (let i = 0; i < items.length; i++) {
    const entry = items[i];
    if (entry.b64_json) {
      artifacts.push({
        index: i,
        mime_type: "image/png",
        b64_json: stripDataUri(entry.b64_json)
      });
    } else if (entry.url) {
      const dl = await downloadRemoteAssetToBase64(entry.url, fetchImpl);
      artifacts.push({
        index: i,
        mime_type: dl.mime,
        b64_json: dl.b64,
        image_url: entry.url
      });
    }
  }

  if (artifacts.length === 0) {
    throw new Error("Seedream 5.5 returned zero images.");
  }

  return {
    provider: "seedream",
    model_id: requestedModel,
    artifacts,
    request_metadata: {
      size: body.size,
      ref_count: imageRefs.length
    }
  };
}
