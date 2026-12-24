/**
 * Adapter 4: BFL FLUX 3.1 / FLUX.2 (`flux-3.1-quality`, `flux-3.1-fast`, `flux-2-max`, `flux-2-pro`, `flux-2-flex`, `flux-2-klein-9b`).
 * Uses `x-key` auth header, up to 8 reference images, async `polling_url`, and immediate sample byte download.
 */

import type { GatewayEnv } from "../../providers.js";
import type { GeneratedImageArtifact } from "../types.js";
import {
  downloadRemoteAssetToBase64,
  resolveDimensionsForAspect,
  stripDataUri,
  type ImageAdapterEditParams,
  type ImageAdapterGenerateParams,
  type ImageAdapterResult
} from "./adapterTypes.js";

const DEFAULT_BFL_BASE = "https://api.bfl.ai/v1";

function resolveBflPath(modelId: string): string {
  switch (modelId) {
    case "flux-3.1-fast":
      return "/flux-3.1-fast";
    case "flux-2-max":
      return "/flux-2-max";
    case "flux-2-pro":
      return "/flux-2-pro";
    case "flux-2-flex":
      return "/flux-2-flex";
    case "flux-2-klein-9b":
      return "/flux-2-klein-9b";
    default:
      return "/flux-3.1-quality";
  }
}

async function pollBflResult(
  pollingUrl: string,
  apiKey: string,
  fetchImpl: typeof fetch
): Promise<{ url?: string; b64?: string }> {
  for (let attempt = 0; attempt < 20; attempt++) {
    const resp = await fetchImpl(pollingUrl, {
      method: "GET",
      headers: { "x-key": apiKey }
    });
    if (!resp.ok) {
      const txt = await resp.text().catch(() => "");
      throw new Error(`BFL poll HTTP ${resp.status}: ${txt.slice(0, 200)}`);
    }
    const json = (await resp.json()) as {
      status?: string;
      result?: { sample?: string; b64_json?: string };
      error?: string;
    };
    const st = (json.status ?? "").toLowerCase();
    if (st === "ready" || st === "succeeded" || st === "completed") {
      return { url: json.result?.sample, b64: json.result?.b64_json };
    }
    if (st === "error" || st === "failed" || st === "content moderated") {
      throw new Error(json.error || `BFL job ${json.status}`);
    }
    await new Promise((r) => setTimeout(r, 150));
  }
  throw new Error("BFL async image polling timed out.");
}

export async function generateWithBflFlux(
  env: GatewayEnv,
  params: ImageAdapterGenerateParams,
  fetchImpl: typeof fetch = fetch
): Promise<ImageAdapterResult> {
  const apiKey = env.BFL_API_KEY?.trim();
  if (!apiKey) throw new Error("BFL_API_KEY not configured on Cloudflare Worker.");

  const baseUrl = (env.BFL_BASE_URL?.trim() || DEFAULT_BFL_BASE).replace(/\/+$/, "");
  const modelId = params.modelId || "flux-3.1-quality";
  const path = resolveBflPath(modelId);
  const longEdge = params.resolution === "4K" || params.resolution === "8K" ? 2048 : params.resolution === "2K" ? 1536 : 1024;
  const { width, height } = resolveDimensionsForAspect(params.aspectRatio, longEdge, 16);

  const refs = params.references
    .filter((r) => r.role !== "mask" && r.image_base64)
    .slice(0, 8);
  const refPayload: Record<string, unknown> = {};
  refs.forEach((r, idx) => {
    refPayload[idx === 0 ? "input_image" : `input_image_${idx + 1}`] = stripDataUri(r.image_base64!);
  });

  const body: Record<string, unknown> = {
    prompt: params.prompt,
    width,
    height,
    output_format: params.outputFormat === "jpeg" ? "jpeg" : "png",
    ...(params.seed !== undefined ? { seed: params.seed } : {}),
    ...refPayload
  };

  const resp = await fetchImpl(`${baseUrl}${path}`, {
    method: "POST",
    headers: {
      "x-key": apiKey,
      "Content-Type": "application/json"
    },
    body: JSON.stringify(body)
  });

  if (!resp.ok) {
    const errText = await resp.text().catch(() => "");
    throw new Error(`BFL FLUX HTTP ${resp.status}: ${errText.slice(0, 280)}`);
  }

  const submitted = (await resp.json()) as {
    id?: string;
    polling_url?: string;
    result?: { sample?: string; b64_json?: string };
  };

  let sampleUrl = submitted.result?.sample;
  let b64 = submitted.result?.b64_json;

  if (!sampleUrl && !b64) {
    const pollUrl = submitted.polling_url || (submitted.id ? `${baseUrl}/get_result?id=${encodeURIComponent(submitted.id)}` : "");
    if (!pollUrl) throw new Error("BFL FLUX response omitted polling_url.");
    const polled = await pollBflResult(pollUrl, apiKey, fetchImpl);
    sampleUrl = polled.url;
    b64 = polled.b64;
  }

  const artifacts: GeneratedImageArtifact[] = [];
  if (b64) {
    artifacts.push({ index: 0, mime_type: "image/png", b64_json: stripDataUri(b64), width, height });
  } else if (sampleUrl) {
    const dl = await downloadRemoteAssetToBase64(sampleUrl, fetchImpl);
    artifacts.push({
      index: 0,
      mime_type: dl.mime,
      b64_json: dl.b64,
      image_url: sampleUrl,
      width,
      height,
      retention_warning: "BFL signed sample downloaded immediately before expiration."
    });
  }

  if (artifacts.length === 0) throw new Error("BFL FLUX returned empty sample.");

  return {
    provider: "flux_bfl",
    model_id: modelId,
    artifacts,
    request_metadata: { width, height, ref_count: refs.length }
  };
}

export async function editWithBflFlux(
  env: GatewayEnv,
  params: ImageAdapterEditParams,
  fetchImpl: typeof fetch = fetch
): Promise<ImageAdapterResult> {
  const apiKey = env.BFL_API_KEY?.trim();
  if (!apiKey) throw new Error("BFL_API_KEY not configured on Cloudflare Worker.");

  const baseUrl = (env.BFL_BASE_URL?.trim() || DEFAULT_BFL_BASE).replace(/\/+$/, "");
  const endpoint = params.maskImageBase64 ? "/flux-pro-1.0-fill" : "/flux-2-pro";

  const body: Record<string, unknown> = {
    prompt: params.prompt,
    image: stripDataUri(params.baseImageBase64),
    ...(params.maskImageBase64 ? { mask: stripDataUri(params.maskImageBase64) } : {}),
    output_format: "png"
  };

  const resp = await fetchImpl(`${baseUrl}${endpoint}`, {
    method: "POST",
    headers: {
      "x-key": apiKey,
      "Content-Type": "application/json"
    },
    body: JSON.stringify(body)
  });

  if (!resp.ok) {
    const errText = await resp.text().catch(() => "");
    throw new Error(`BFL edit HTTP ${resp.status}: ${errText.slice(0, 280)}`);
  }

  const submitted = (await resp.json()) as {
    polling_url?: string;
    result?: { sample?: string; b64_json?: string };
  };
  let sampleUrl = submitted.result?.sample;
  let b64 = submitted.result?.b64_json;
  if (!sampleUrl && !b64 && submitted.polling_url) {
    const polled = await pollBflResult(submitted.polling_url, apiKey, fetchImpl);
    sampleUrl = polled.url;
    b64 = polled.b64;
  }

  if (b64) {
    return {
      provider: "flux_bfl",
      model_id: endpoint.slice(1),
      artifacts: [{ index: 0, mime_type: "image/png", b64_json: stripDataUri(b64) }]
    };
  }
  if (sampleUrl) {
    const dl = await downloadRemoteAssetToBase64(sampleUrl, fetchImpl);
    return {
      provider: "flux_bfl",
      model_id: endpoint.slice(1),
      artifacts: [{ index: 0, mime_type: dl.mime, b64_json: dl.b64, image_url: sampleUrl }]
    };
  }
  throw new Error("BFL edit returned empty sample.");
}
