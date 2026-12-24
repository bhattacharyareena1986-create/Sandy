/**
 * Adapter 2: Google Gemini Nano Banana 3 (`gemini-nano-banana-3`).
 * Enforces:
 *  - locations/global endpoint strictly when using Google Global endpoint URL
 *  - store: false privacy setting
 *  - 1K / 2K / 4K / 8K tiers
 *  - background: "transparent" via response_format
 *  - svg_layering, layer_decompose, upscale, hard binary-mask editing (base_image & mask),
 *    up to 14 reference images, Web/Image search grounding, thinking minimal/medium/high.
 */

import type { GatewayEnv } from "../../providers.js";
import type { GeneratedImageArtifact } from "../types.js";
import {
  stripDataUri,
  type ImageAdapterEditParams,
  type ImageAdapterGenerateParams,
  type ImageAdapterResult
} from "./adapterTypes.js";

const DEFAULT_NANO_BANANA_GLOBAL_URL =
  "https://generativelanguage.googleapis.com/v1beta/locations/global/models/gemini-nano-banana-3:generateContent";

function resolveNanoBananaEndpoint(env: GatewayEnv): { url: string; key: string } {
  const key = env.GEMINI_NANO_BANANA_KEY?.trim() || env.GEMINI_API_KEYS?.split(",")[0]?.trim() || "";
  if (!key) throw new Error("GEMINI_NANO_BANANA_KEY not configured on Cloudflare Worker.");
  const customBase = env.GEMINI_NANO_BANANA_BASE_URL?.trim();
  const url = customBase
    ? customBase.includes("locations/global")
      ? customBase.replace(/\/+$/, "")
      : `${customBase.replace(/\/+$/, "")}/locations/global/models/gemini-nano-banana-3:generateContent`
    : DEFAULT_NANO_BANANA_GLOBAL_URL;
  return { url, key };
}

function parseNanoBananaArtifacts(json: Record<string, unknown>, fallbackMime: string): GeneratedImageArtifact[] {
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
  const { url, key } = resolveNanoBananaEndpoint(env);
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

  const wantsSvg = params.outputFormat === "svg";
  const body: Record<string, unknown> = {
    store: false,
    location: "global",
    contents: [{ role: "user", parts }],
    generationConfig: {
      aspectRatio: params.aspectRatio,
      imageSize: params.resolution,
      thinkingLevel: params.thinkingLevel ?? "medium",
      response_format: {
        mimeType: wantsSvg ? "image/svg+xml" : `image/${params.outputFormat === "jpeg" ? "jpeg" : "png"}`,
        background: params.background === "transparent" ? "transparent" : "opaque",
        ...(wantsSvg ? { svg_layering: true } : {})
      }
    },
    ...(params.useSearchGrounding
      ? { tools: [{ googleSearch: {} }] }
      : {})
  };

  const resp = await fetchImpl(`${url}?key=${encodeURIComponent(key)}`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body)
  });

  if (!resp.ok) {
    const errText = await resp.text().catch(() => "");
    throw new Error(`Gemini Nano Banana 3 HTTP ${resp.status}: ${errText.slice(0, 280)}`);
  }

  const json = (await resp.json()) as Record<string, unknown>;
  const artifacts = parseNanoBananaArtifacts(
    json,
    params.outputFormat === "jpeg" ? "image/jpeg" : "image/png"
  );
  if (artifacts.length === 0) {
    throw new Error("Gemini Nano Banana 3 returned no image/SVG artifacts.");
  }

  return {
    provider: "nano_banana_3",
    model_id: "gemini-nano-banana-3",
    artifacts,
    request_metadata: {
      endpoint: url,
      store: false,
      resolution: params.resolution,
      svg_layering: wantsSvg
    }
  };
}

export async function editWithNanoBanana3(
  env: GatewayEnv,
  params: ImageAdapterEditParams,
  fetchImpl: typeof fetch = fetch
): Promise<ImageAdapterResult> {
  const { url, key } = resolveNanoBananaEndpoint(env);

  const editMode =
    params.operation === "layer_decompose"
      ? "layer_decompose"
      : params.operation === "upscale"
        ? "upscale"
        : params.operation === "bg_remove"
          ? "object_segmentation"
          : "binary_mask_edit";

  const body: Record<string, unknown> = {
    store: false,
    location: "global",
    editMode,
    prompt: params.prompt,
    base_image: {
      mimeType: "image/png",
      data: stripDataUri(params.baseImageBase64)
    },
    ...(params.maskImageBase64
      ? {
          mask: {
            mimeType: "image/png",
            data: stripDataUri(params.maskImageBase64)
          }
        }
      : {}),
    ...(params.operation === "upscale"
      ? { upscale_target: params.upscaleFactor ?? params.resolution }
      : {}),
    response_format: {
      mimeType: params.outputFormat === "svg" ? "image/svg+xml" : "image/png",
      background:
        params.operation === "bg_remove" || params.background === "transparent"
          ? "transparent"
          : "opaque",
      ...(params.operation === "layer_decompose" ? { multi_layer_decomposition: true } : {})
    }
  };

  const resp = await fetchImpl(`${url}?key=${encodeURIComponent(key)}`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body)
  });

  if (!resp.ok) {
    const errText = await resp.text().catch(() => "");
    throw new Error(`Gemini Nano Banana 3 edit HTTP ${resp.status}: ${errText.slice(0, 280)}`);
  }

  const json = (await resp.json()) as Record<string, unknown>;
  const artifacts = parseNanoBananaArtifacts(json, "image/png");
  if (artifacts.length === 0) {
    throw new Error("Gemini Nano Banana 3 edit returned zero layers/images.");
  }

  return {
    provider: "nano_banana_3",
    model_id: "gemini-nano-banana-3",
    artifacts,
    request_metadata: {
      endpoint: url,
      store: false,
      editMode
    }
  };
}
