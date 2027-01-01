/**
 * Adapter 1: OpenAI GPT Image 2.6 (`gpt-image-2.6-sunburst` / `gpt-image-2.6-flare`).
 * Strictly preserves `complexity` separate from `quality`, supports `output_format`,
 * `background: "transparent"` (for PNG/WebP), `number_of_images` (1-10), `input_images`, and binary-mask edits.
 */

import type { GatewayEnv } from "../../providers.js";
import type { GeneratedImageArtifact } from "../types.js";
import {
  downloadRemoteAssetToBase64,
  stripDataUri,
  type ImageAdapterEditParams,
  type ImageAdapterGenerateParams,
  type ImageAdapterResult
} from "./adapterTypes.js";

const DEFAULT_OPENAI_BASE = "https://api.openai.com/v1";
export const OPENAI_DEFAULT_IMAGE_MODEL = "gpt-image-2.6-sunburst";
export const DEPRECATED_OPENAI_IMAGE_MODELS = new Set([
  "gpt-image-1",
  "gpt-image-1.5",
  "dall-e-2",
  "dall-e-3"
]);

export function resolveOpenAiImageModel(
  env: GatewayEnv,
  requestedModelId?: string
): string {
  const candidate = (
    env.OPENAI_IMAGE_MODEL_ID?.trim() ||
    requestedModelId?.trim() ||
    OPENAI_DEFAULT_IMAGE_MODEL
  );
  if (DEPRECATED_OPENAI_IMAGE_MODELS.has(candidate.toLowerCase())) {
    throw new Error(
      `Deprecated OpenAI image model "${candidate}" is shut down and blocked. Use "${OPENAI_DEFAULT_IMAGE_MODEL}" or "gpt-image-2.6-flare".`
    );
  }
  if (candidate === "gpt-image-2.6-flare") return "gpt-image-2.6-flare";
  return candidate;
}

function resolveSizeString(aspectRatio: string, resolution: string): string {
  const is2k = resolution === "2K" || resolution === "4K" || resolution === "8K";
  switch (aspectRatio) {
    case "16:9":
      return is2k ? "1536x1024" : "1536x1024";
    case "9:16":
      return "1024x1536";
    case "4:3":
      return "1408x1024";
    case "3:4":
      return "1024x1408";
    default:
      return is2k ? "1536x1536" : "1024x1024";
  }
}

export async function generateWithOpenAiGptImage26(
  env: GatewayEnv,
  params: ImageAdapterGenerateParams,
  fetchImpl: typeof fetch = fetch
): Promise<ImageAdapterResult> {
  const apiKey = env.OPENAI_API_KEY?.trim();
  if (!apiKey) throw new Error("OPENAI_API_KEY not configured on Cloudflare Worker.");

  const baseUrl = (env.OPENAI_BASE_URL?.trim() || DEFAULT_OPENAI_BASE).replace(/\/+$/, "");
  const modelId = resolveOpenAiImageModel(env, params.modelId);
  const outputFormat = params.outputFormat === "svg" ? "png" : params.outputFormat;
  const allowTransparent = outputFormat === "png" || outputFormat === "webp";
  const background =
    params.background === "transparent" && allowTransparent ? "transparent" : "opaque";

  const n = Math.max(1, Math.min(10, params.numberOfImages || 1));
  const inputImages = params.references
    .filter((r) => r.role !== "mask" && r.image_base64)
    .slice(0, 8)
    .map((r) => `data:${r.mime_type || "image/png"};base64,${stripDataUri(r.image_base64!)}`);

  const body: Record<string, unknown> = {
    model: modelId,
    prompt: params.prompt,
    size: resolveSizeString(params.aspectRatio, params.resolution),
    complexity: params.complexity ?? "medium",
    quality: params.quality ?? "high",
    output_format: outputFormat,
    background,
    n,
    ...(inputImages.length > 0 ? { input_images: inputImages } : {}),
    ...(params.safetyIdentifier ? { user: params.safetyIdentifier } : {})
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
    throw new Error(`OpenAI GPT Image 2.6 HTTP ${resp.status}: ${errText.slice(0, 280)}`);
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
        mime_type: `image/${outputFormat}`,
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
    throw new Error("OpenAI GPT Image 2.6 returned zero images.");
  }

  return {
    provider: "openai_gpt_image",
    model_id: modelId,
    artifacts,
    request_metadata: {
      complexity: body.complexity,
      quality: body.quality,
      background,
      output_format: outputFormat
    }
  };
}

export async function editWithOpenAiGptImage26(
  env: GatewayEnv,
  params: ImageAdapterEditParams,
  fetchImpl: typeof fetch = fetch
): Promise<ImageAdapterResult> {
  const apiKey = env.OPENAI_API_KEY?.trim();
  if (!apiKey) throw new Error("OPENAI_API_KEY not configured on Cloudflare Worker.");

  const baseUrl = (env.OPENAI_BASE_URL?.trim() || DEFAULT_OPENAI_BASE).replace(/\/+$/, "");
  const modelId = resolveOpenAiImageModel(env, params.modelId);
  const outputFormat = params.outputFormat === "svg" ? "png" : params.outputFormat;

  const body: Record<string, unknown> = {
    model: modelId,
    prompt: params.prompt,
    image: `data:image/png;base64,${stripDataUri(params.baseImageBase64)}`,
    ...(params.maskImageBase64
      ? { mask: `data:image/png;base64,${stripDataUri(params.maskImageBase64)}` }
      : {}),
    output_format: outputFormat,
    background: params.background === "transparent" ? "transparent" : "opaque"
  };

  const resp = await fetchImpl(`${baseUrl}/images/edits`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${apiKey}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify(body)
  });

  if (!resp.ok) {
    const errText = await resp.text().catch(() => "");
    throw new Error(`OpenAI GPT Image 2.6 edit HTTP ${resp.status}: ${errText.slice(0, 280)}`);
  }

  const json = (await resp.json()) as { data?: Array<{ b64_json?: string; url?: string }> };
  const first = json.data?.[0];
  if (!first) throw new Error("OpenAI GPT Image 2.6 edit returned empty payload.");
  if (first.b64_json) {
    return {
      provider: "openai_gpt_image",
      model_id: modelId,
      artifacts: [{ index: 0, mime_type: `image/${outputFormat}`, b64_json: stripDataUri(first.b64_json) }]
    };
  }
  if (first.url) {
    const dl = await downloadRemoteAssetToBase64(first.url, fetchImpl);
    return {
      provider: "openai_gpt_image",
      model_id: modelId,
      artifacts: [{ index: 0, mime_type: dl.mime, b64_json: dl.b64, image_url: first.url }]
    };
  }
  throw new Error("OpenAI GPT Image 2.6 edit returned neither b64_json nor url.");
}
