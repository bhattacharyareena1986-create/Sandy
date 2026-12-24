/**
 * Adapter 6: Meta Muse Image 2 (optional adapter when META_MUSE_API_KEY configured).
 */

import type { GatewayEnv } from "../../providers.js";
import type { GeneratedImageArtifact } from "../types.js";
import {
  downloadRemoteAssetToBase64,
  resolveDimensionsForAspect,
  stripDataUri,
  type ImageAdapterGenerateParams,
  type ImageAdapterResult
} from "./adapterTypes.js";

const DEFAULT_MUSE_BASE = "https://api.muse.meta.com/v1";

export async function generateWithMetaMuseImage2(
  env: GatewayEnv,
  params: ImageAdapterGenerateParams,
  fetchImpl: typeof fetch = fetch
): Promise<ImageAdapterResult> {
  const apiKey = env.META_MUSE_API_KEY?.trim();
  if (!apiKey) throw new Error("META_MUSE_API_KEY not configured on Cloudflare Worker.");

  const baseUrl = (env.META_MUSE_BASE_URL?.trim() || DEFAULT_MUSE_BASE).replace(/\/+$/, "");
  const { width, height } = resolveDimensionsForAspect(params.aspectRatio, params.resolution === "2K" ? 1536 : 1024, 16);

  const resp = await fetchImpl(`${baseUrl}/images/generations`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${apiKey}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify({
      model: "muse-image-2.0",
      prompt: params.prompt,
      width,
      height,
      n: Math.max(1, Math.min(4, params.numberOfImages || 1)),
      response_format: "b64_json"
    })
  });

  if (!resp.ok) {
    const txt = await resp.text().catch(() => "");
    throw new Error(`Meta Muse Image 2 HTTP ${resp.status}: ${txt.slice(0, 260)}`);
  }

  const json = (await resp.json()) as {
    data?: Array<{ b64_json?: string; url?: string }>;
  };
  const artifacts: GeneratedImageArtifact[] = [];
  for (const [i, item] of (json.data ?? []).entries()) {
    if (item.b64_json) {
      artifacts.push({ index: i, mime_type: "image/png", b64_json: stripDataUri(item.b64_json), width, height });
    } else if (item.url) {
      const dl = await downloadRemoteAssetToBase64(item.url, fetchImpl);
      artifacts.push({ index: i, mime_type: dl.mime, b64_json: dl.b64, image_url: item.url, width, height });
    }
  }
  if (artifacts.length === 0) throw new Error("Meta Muse Image 2 returned zero images.");

  return {
    provider: "meta_muse_image",
    model_id: "muse-image-2.0",
    artifacts
  };
}
