/**
 * Adapter 3: Ideogram 4.6 (`ideogram-4-6`).
 * Uses `Api-Key: <key>` header.
 *  - Generate: POST /v2/image/generate/ideogram-4-6 (max 5 ref images, magic_prompt=false when exact text locked)
 *  - Precise Edit: POST /v2/image/precise-edit/ideogram-4-6
 *  - Design Layerize: POST /v2/design/layerize/ideogram-3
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

const DEFAULT_IDEOGRAM_BASE = "https://api.ideogram.ai";

export async function generateWithIdeogram46(
  env: GatewayEnv,
  params: ImageAdapterGenerateParams,
  fetchImpl: typeof fetch = fetch
): Promise<ImageAdapterResult> {
  const apiKey = env.IDEOGRAM_API_KEY?.trim();
  if (!apiKey) throw new Error("IDEOGRAM_API_KEY not configured on Cloudflare Worker.");

  const baseUrl = (env.IDEOGRAM_BASE_URL?.trim() || DEFAULT_IDEOGRAM_BASE).replace(/\/+$/, "");
  const refs = params.references
    .filter((r) => r.role !== "mask" && r.image_base64)
    .slice(0, 5)
    .map((r) => stripDataUri(r.image_base64!));

  const body: Record<string, unknown> = {
    prompt: params.prompt,
    aspect_ratio: params.aspectRatio,
    resolution: params.resolution === "4K" || params.resolution === "8K" ? "4K" : "2K",
    magic_prompt: params.magicPrompt ?? false,
    ...(params.seed !== undefined ? { seed: params.seed } : {}),
    ...(refs.length > 0 ? { reference_images: refs } : {})
  };

  const resp = await fetchImpl(`${baseUrl}/v2/image/generate/ideogram-4-6`, {
    method: "POST",
    headers: {
      "Api-Key": apiKey,
      "Content-Type": "application/json"
    },
    body: JSON.stringify(body)
  });

  if (!resp.ok) {
    const errText = await resp.text().catch(() => "");
    throw new Error(`Ideogram 4.6 HTTP ${resp.status}: ${errText.slice(0, 280)}`);
  }

  const json = (await resp.json()) as {
    data?: Array<{ b64_json?: string; url?: string }>;
  };
  const items = Array.isArray(json.data) ? json.data : [];
  const artifacts: GeneratedImageArtifact[] = [];
  for (let i = 0; i < items.length; i++) {
    const item = items[i];
    if (item.b64_json) {
      artifacts.push({ index: i, mime_type: "image/png", b64_json: stripDataUri(item.b64_json) });
    } else if (item.url) {
      const dl = await downloadRemoteAssetToBase64(item.url, fetchImpl);
      artifacts.push({ index: i, mime_type: dl.mime, b64_json: dl.b64, image_url: item.url });
    }
  }
  if (artifacts.length === 0) throw new Error("Ideogram 4.6 returned zero images.");

  return {
    provider: "ideogram_4_6",
    model_id: "ideogram-4-6",
    artifacts,
    request_metadata: { magic_prompt: body.magic_prompt, resolution: body.resolution }
  };
}

export async function editWithIdeogram46(
  env: GatewayEnv,
  params: ImageAdapterEditParams,
  fetchImpl: typeof fetch = fetch
): Promise<ImageAdapterResult> {
  const apiKey = env.IDEOGRAM_API_KEY?.trim();
  if (!apiKey) throw new Error("IDEOGRAM_API_KEY not configured on Cloudflare Worker.");

  const baseUrl = (env.IDEOGRAM_BASE_URL?.trim() || DEFAULT_IDEOGRAM_BASE).replace(/\/+$/, "");
  const isLayerize = params.operation === "layer_decompose";
  const path = isLayerize ? "/v2/design/layerize/ideogram-3" : "/v2/image/precise-edit/ideogram-4-6";

  const body: Record<string, unknown> = isLayerize
    ? {
        image: stripDataUri(params.baseImageBase64),
        prompt: params.prompt
      }
    : {
        prompt: params.prompt,
        base_image: stripDataUri(params.baseImageBase64),
        ...(params.maskImageBase64 ? { mask: stripDataUri(params.maskImageBase64) } : {}),
        magic_prompt: params.magicPrompt ?? false
      };

  const resp = await fetchImpl(`${baseUrl}${path}`, {
    method: "POST",
    headers: {
      "Api-Key": apiKey,
      "Content-Type": "application/json"
    },
    body: JSON.stringify(body)
  });

  if (!resp.ok) {
    const errText = await resp.text().catch(() => "");
    throw new Error(`Ideogram edit HTTP ${resp.status}: ${errText.slice(0, 280)}`);
  }

  const json = (await resp.json()) as {
    data?: Array<{ b64_json?: string; url?: string; layer_role?: string }>;
  };
  const items = Array.isArray(json.data) ? json.data : [];
  const artifacts: GeneratedImageArtifact[] = [];
  for (let i = 0; i < items.length; i++) {
    const item = items[i];
    if (item.b64_json) {
      artifacts.push({
        index: i,
        mime_type: "image/png",
        b64_json: stripDataUri(item.b64_json),
        layer_role: item.layer_role
      });
    } else if (item.url) {
      const dl = await downloadRemoteAssetToBase64(item.url, fetchImpl);
      artifacts.push({
        index: i,
        mime_type: dl.mime,
        b64_json: dl.b64,
        image_url: item.url,
        layer_role: item.layer_role
      });
    }
  }
  if (artifacts.length === 0) throw new Error("Ideogram edit returned zero assets.");

  return {
    provider: "ideogram_4_6",
    model_id: isLayerize ? "ideogram-3" : "ideogram-4-6",
    artifacts
  };
}
