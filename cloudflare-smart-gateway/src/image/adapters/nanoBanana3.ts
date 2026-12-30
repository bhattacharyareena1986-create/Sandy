/**
 * Adapter 2: Google Gemini Image Generation (`v1beta/models/${modelId}:generateContent`).
 * Strictly gated behind explicit GEMINI_IMAGE_MODEL + API key.
 * Strips invalid fields (`locations/global`, `store`, `response_format`) and emits
 * standard `contents` + `generationConfig.responseModalities: ["IMAGE", "TEXT"]`.
 * Throws NanoBananaUpstreamError with HTTP status on 400/403/404 so jobHandler
 * falls back cleanly to Tier 0 Cloudflare Workers AI.
 */

import type { GatewayEnv } from "../../providers.js";
import type { GeneratedImageArtifact } from "../types.js";
import {
  stripDataUri,
  type ImageAdapterEditParams,
  type ImageAdapterGenerateParams,
  type ImageAdapterResult
} from "./adapterTypes.js";

export class NanoBananaUpstreamError extends Error {
  constructor(
    public readonly httpStatus: number,
    message: string
  ) {
    super(message);
    this.name = "NanoBananaUpstreamError";
  }
}

function resolveGeminiImageModelId(env: GatewayEnv, requestedModelId?: string): string {
  const configured = env.GEMINI_IMAGE_MODEL?.trim() ?? "";
  const candidate = requestedModelId?.trim() || configured;
  if (!candidate || (candidate === "gemini-nano-banana-3" && !configured)) {
    throw new NanoBananaUpstreamError(
      400,
      "GEMINI_IMAGE_MODEL is not configured on Cloudflare Worker."
    );
  }
  return candidate;
}

function resolveGeminiImageEndpoint(
  env: GatewayEnv,
  requestedModelId?: string
): { url: string; key: string; modelId: string } {
  const modelId = resolveGeminiImageModelId(env, requestedModelId);
  const key =
    env.GEMINI_NANO_BANANA_KEY?.trim() ||
    env.GEMINI_API_KEYS?.split(",")[0]?.trim() ||
    env.GEMINI_API_KEY?.trim() ||
    "";
  if (!key) {
    throw new NanoBananaUpstreamError(
      403,
      "GEMINI_NANO_BANANA_KEY / GEMINI_API_KEYS not configured on Cloudflare Worker."
    );
  }
  const customBase = env.GEMINI_NANO_BANANA_BASE_URL?.trim();
  const baseRoot = customBase
    ? customBase.replace(/\/+$/, "").replace(/\/locations\/global.*$/, "")
    : "https://generativelanguage.googleapis.com";
  const url = `${baseRoot}/v1beta/models/${encodeURIComponent(modelId)}:generateContent`;
  return { url, key, modelId };
}

function parseGeminiImageArtifacts(
  json: Record<string, unknown>,
  fallbackMime: string
): GeneratedImageArtifact[] {
  const artifacts: GeneratedImageArtifact[] = [];
  const candidates = Array.isArray(json.candidates)
    ? (json.candidates as Array<{ content?: { parts?: Array<Record<string, unknown>> } }>)
    : [];

  let idx = 0;
  for (const cand of candidates) {
    const parts = Array.isArray(cand.content?.parts) ? cand.content!.parts! : [];
    for (const part of parts) {
      const inline = (part.inlineData ?? part.inline_data) as
        | { mimeType?: string; mime_type?: string; data?: string }
        | undefined;
      if (inline?.data) {
        artifacts.push({
          index: idx++,
          mime_type: inline.mimeType || inline.mime_type || fallbackMime,
          b64_json: stripDataUri(inline.data),
          layer_role: typeof part.layer_role === "string" ? part.layer_role : undefined
        });
      }
      if (typeof part.text === "string" && part.text.includes("<svg")) {
        const s = part.text.indexOf("<svg");
        const e = part.text.lastIndexOf("</svg>");
        if (s >= 0 && e > s) {
          artifacts.push({
            index: idx++,
            mime_type: "image/svg+xml",
            svg_text: part.text.slice(s, e + 6),
            layer_role: "layered_svg"
          });
        }
      }
    }
  }
  return artifacts;
}

export async function generateWithNanoBanana3(
  env: GatewayEnv,
  params: ImageAdapterGenerateParams,
  fetchImpl: typeof fetch = fetch
): Promise<ImageAdapterResult> {
  const { url, key, modelId } = resolveGeminiImageEndpoint(env, params.modelId);
  const refs = params.references.slice(0, 14);
  const parts: Array<Record<string, unknown>> = [{ text: params.prompt }];

  for (const ref of refs) {
    if (ref.image_base64) {
      parts.push({
        inlineData: {
          mimeType: ref.mime_type || "image/png",
          data: stripDataUri(ref.image_base64)
        }
      });
    }
  }

  const body: Record<string, unknown> = {
    contents: [{ role: "user", parts }],
    generationConfig: {
      responseModalities: ["IMAGE", "TEXT"]
    },
    ...(params.useSearchGrounding ? { tools: [{ googleSearch: {} }] } : {})
  };

  const resp = await fetchImpl(`${url}?key=${encodeURIComponent(key)}`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body)
  });

  if (!resp.ok) {
    const errText = await resp.text().catch(() => "");
    throw new NanoBananaUpstreamError(
      resp.status,
      `Gemini image HTTP ${resp.status}: ${errText.slice(0, 280)}`
    );
  }

  const json = (await resp.json()) as Record<string, unknown>;
  const artifacts = parseGeminiImageArtifacts(
    json,
    params.outputFormat === "jpeg" ? "image/jpeg" : "image/png"
  );
  if (artifacts.length === 0) {
    throw new Error("Gemini image response contained no image artifacts.");
  }

  return {
    provider: "nano_banana_3",
    model_id: modelId,
    artifacts,
    request_metadata: {
      endpoint: url,
      resolution: params.resolution
    }
  };
}

export async function editWithNanoBanana3(
  env: GatewayEnv,
  params: ImageAdapterEditParams,
  fetchImpl: typeof fetch = fetch
): Promise<ImageAdapterResult> {
  const { url, key, modelId } = resolveGeminiImageEndpoint(env, params.modelId);

  const parts: Array<Record<string, unknown>> = [
    { text: params.prompt },
    {
      inlineData: {
        mimeType: "image/png",
        data: stripDataUri(params.baseImageBase64)
      }
    }
  ];
  if (params.maskImageBase64) {
    parts.push({
      inlineData: {
        mimeType: "image/png",
        data: stripDataUri(params.maskImageBase64)
      }
    });
  }

  const body: Record<string, unknown> = {
    contents: [{ role: "user", parts }],
    generationConfig: {
      responseModalities: ["IMAGE", "TEXT"]
    }
  };

  const resp = await fetchImpl(`${url}?key=${encodeURIComponent(key)}`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body)
  });

  if (!resp.ok) {
    const errText = await resp.text().catch(() => "");
    throw new NanoBananaUpstreamError(
      resp.status,
      `Gemini image edit HTTP ${resp.status}: ${errText.slice(0, 280)}`
    );
  }

  const json = (await resp.json()) as Record<string, unknown>;
  const artifacts = parseGeminiImageArtifacts(json, "image/png");
  if (artifacts.length === 0) {
    throw new Error("Gemini image edit returned zero image artifacts.");
  }

  return {
    provider: "nano_banana_3",
    model_id: modelId,
    artifacts,
    request_metadata: {
      endpoint: url,
      operation: params.operation
    }
  };
}
