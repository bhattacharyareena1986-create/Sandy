/**
 * Adapter 7: Kling Image 4.0 (native up to 8K, up to 10 @id reference images, multi-panel series).
 */

import type { GatewayEnv } from "../../providers.js";
import type { GeneratedImageArtifact } from "../types.js";
import {
  downloadRemoteAssetToBase64,
  stripDataUri,
  type ImageAdapterGenerateParams,
  type ImageAdapterResult
} from "./adapterTypes.js";

const DEFAULT_KLING_BASE = "https://api-singapore.klingai.com/v1";

export async function generateWithKlingImage4(
  env: GatewayEnv,
  params: ImageAdapterGenerateParams,
  fetchImpl: typeof fetch = fetch
): Promise<ImageAdapterResult> {
  const apiKey = env.KLING_API_KEY?.trim();
  if (!apiKey) throw new Error("KLING_API_KEY not configured on Cloudflare Worker.");

  const baseUrl = (env.KLING_BASE_URL?.trim() || DEFAULT_KLING_BASE).replace(/\/+$/, "");
  const refs = params.references
    .filter((r) => r.role !== "mask" && r.image_base64)
    .slice(0, 10)
    .map((r) => ({
      id: r.id,
      role: r.role,
      image: stripDataUri(r.image_base64!)
    }));

  const body: Record<string, unknown> = {
    model_name: "kling-image-4.0",
    prompt: params.prompt,
    aspect_ratio: params.aspectRatio,
    resolution: params.resolution.toLowerCase(),
    n: Math.max(1, Math.min(10, params.numberOfImages || 1)),
    ...(refs.length > 0 ? { image_references: refs } : {})
  };

  const resp = await fetchImpl(`${baseUrl}/images/omni-image`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${apiKey}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify(body)
  });

  if (!resp.ok) {
    const txt = await resp.text().catch(() => "");
    throw new Error(`Kling Image 4.0 HTTP ${resp.status}: ${txt.slice(0, 260)}`);
  }

  const json = (await resp.json()) as {
    data?: Array<{ b64_json?: string; url?: string }>;
  };
  const artifacts: GeneratedImageArtifact[] = [];
  for (const [i, item] of (json.data ?? []).entries()) {
    if (item.b64_json) {
      artifacts.push({ index: i, mime_type: "image/png", b64_json: stripDataUri(item.b64_json) });
    } else if (item.url) {
      const dl = await downloadRemoteAssetToBase64(item.url, fetchImpl);
      artifacts.push({ index: i, mime_type: dl.mime, b64_json: dl.b64, image_url: item.url });
    }
  }
  if (artifacts.length === 0) throw new Error("Kling Image 4.0 returned zero images.");

  return {
    provider: "kling_image",
    model_id: "kling-image-4.0",
    artifacts,
    request_metadata: { resolution: params.resolution, refs_used: refs.length }
  };
}
