/**
 * Adapter 5: Recraft V4.1 Vector & Design (`recraftv4_1`, `recraftv4_1_vector`, `recraftv3`).
 * Enforces:
 *  - Base URL: https://external.api.recraft.ai/v1
 *  - Validates true SVG paths (<path>/<circle>/<rect>/<polygon>) and rejects wrapped raster SVG fakes
 *  - Downloads remote URLs immediately due to 24-hour signed retention window
 *  - Supports V3 vectorize, background removal, and inpainting
 */

import type { GatewayEnv } from "../../providers.js";
import { validateRealVectorSvg } from "../qaEvaluator.js";
import type { GeneratedImageArtifact } from "../types.js";
import {
  downloadRemoteAssetToBase64,
  resolveDimensionsForAspect,
  stripDataUri,
  type ImageAdapterEditParams,
  type ImageAdapterGenerateParams,
  type ImageAdapterResult
} from "./adapterTypes.js";

const DEFAULT_RECRAFT_BASE = "https://external.api.recraft.ai/v1";

export async function generateWithRecraft(
  env: GatewayEnv,
  params: ImageAdapterGenerateParams,
  fetchImpl: typeof fetch = fetch
): Promise<ImageAdapterResult> {
  const token = env.RECRAFT_API_TOKEN?.trim();
  if (!token) throw new Error("RECRAFT_API_TOKEN not configured on Cloudflare Worker.");

  const baseUrl = (env.RECRAFT_BASE_URL?.trim() || DEFAULT_RECRAFT_BASE).replace(/\/+$/, "");
  const wantsSvg = params.outputFormat === "svg" || params.modelId.includes("vector");
  const modelId = wantsSvg ? "recraftv4_1_vector" : params.modelId || "recraftv4_1";
  const { width, height } = resolveDimensionsForAspect(params.aspectRatio, 1024, 64);

  const body: Record<string, unknown> = {
    model: modelId,
    prompt: params.prompt,
    size: `${width}x${height}`,
    n: Math.max(1, Math.min(2, params.numberOfImages || 1)),
    response_format: "b64_json",
    ...(wantsSvg ? { style: "vector_illustration" } : {})
  };

  const resp = await fetchImpl(`${baseUrl}/images/generations`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${token}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify(body)
  });

  if (!resp.ok) {
    const errText = await resp.text().catch(() => "");
    throw new Error(`Recraft HTTP ${resp.status}: ${errText.slice(0, 280)}`);
  }

  const json = (await resp.json()) as {
    data?: Array<{ b64_json?: string; url?: string; svg?: string }>;
  };
  const items = Array.isArray(json.data) ? json.data : [];
  const artifacts: GeneratedImageArtifact[] = [];

  for (let i = 0; i < items.length; i++) {
    const item = items[i];
    if (wantsSvg) {
      let svgText = item.svg?.trim();
      if (!svgText && item.b64_json) {
        svgText = atob(stripDataUri(item.b64_json));
      } else if (!svgText && item.url) {
        const dl = await downloadRemoteAssetToBase64(item.url, fetchImpl);
        svgText = dl.svgText ?? (dl.b64 ? atob(dl.b64) : undefined);
      }
      if (!svgText) throw new Error("Recraft vector endpoint returned empty SVG.");
      const check = validateRealVectorSvg(svgText);
      if (!check.valid) {
        throw new Error(`Recraft vector validation failed: ${check.reason}`);
      }
      artifacts.push({
        index: i,
        mime_type: "image/svg+xml",
        svg_text: svgText,
        image_url: item.url,
        retention_warning: "Recraft URLs expire in 24 hours — vector saved locally."
      });
    } else if (item.b64_json) {
      artifacts.push({
        index: i,
        mime_type: "image/png",
        b64_json: stripDataUri(item.b64_json),
        width,
        height
      });
    } else if (item.url) {
      const dl = await downloadRemoteAssetToBase64(item.url, fetchImpl);
      artifacts.push({
        index: i,
        mime_type: dl.mime,
        b64_json: dl.b64,
        image_url: item.url,
        width,
        height,
        retention_warning: "Recraft signed URL downloaded immediately (24h retention limit)."
      });
    }
  }

  if (artifacts.length === 0) throw new Error("Recraft returned zero assets.");

  return {
    provider: "recraft",
    model_id: modelId,
    artifacts,
    request_metadata: { is_vector: wantsSvg, size: `${width}x${height}` }
  };
}

export async function editWithRecraft(
  env: GatewayEnv,
  params: ImageAdapterEditParams,
  fetchImpl: typeof fetch = fetch
): Promise<ImageAdapterResult> {
  const token = env.RECRAFT_API_TOKEN?.trim();
  if (!token) throw new Error("RECRAFT_API_TOKEN not configured on Cloudflare Worker.");

  const baseUrl = (env.RECRAFT_BASE_URL?.trim() || DEFAULT_RECRAFT_BASE).replace(/\/+$/, "");
  const path =
    params.operation === "vectorize"
      ? "/images/vectorize"
      : params.operation === "bg_remove"
        ? "/images/removeBackground"
        : "/images/inpaint";

  const body: Record<string, unknown> = {
    model: "recraftv3",
    image: stripDataUri(params.baseImageBase64),
    ...(params.maskImageBase64 ? { mask: stripDataUri(params.maskImageBase64) } : {}),
    ...(params.operation === "inpaint" || params.operation === "edit" ? { prompt: params.prompt } : {})
  };

  const resp = await fetchImpl(`${baseUrl}${path}`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${token}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify(body)
  });

  if (!resp.ok) {
    const errText = await resp.text().catch(() => "");
    throw new Error(`Recraft edit HTTP ${resp.status}: ${errText.slice(0, 280)}`);
  }

  const json = (await resp.json()) as {
    image?: { b64_json?: string; url?: string; svg?: string };
    data?: Array<{ b64_json?: string; url?: string; svg?: string }>;
  };
  const item = json.image ?? json.data?.[0];
  if (!item) throw new Error("Recraft edit returned empty payload.");

  if (params.operation === "vectorize") {
    const svgText = item.svg ?? (item.b64_json ? atob(stripDataUri(item.b64_json)) : "");
    const check = validateRealVectorSvg(svgText);
    if (!check.valid) throw new Error(`Recraft vectorize returned invalid SVG: ${check.reason}`);
    return {
      provider: "recraft",
      model_id: "recraftv3",
      artifacts: [{ index: 0, mime_type: "image/svg+xml", svg_text: svgText }]
    };
  }

  if (item.b64_json) {
    return {
      provider: "recraft",
      model_id: "recraftv3",
      artifacts: [{ index: 0, mime_type: "image/png", b64_json: stripDataUri(item.b64_json) }]
    };
  }
  if (item.url) {
    const dl = await downloadRemoteAssetToBase64(item.url, fetchImpl);
    return {
      provider: "recraft",
      model_id: "recraftv3",
      artifacts: [{ index: 0, mime_type: dl.mime, b64_json: dl.b64, image_url: item.url }]
    };
  }
  throw new Error("Recraft edit returned no image.");
}
