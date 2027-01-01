/**
 * Shared adapter interfaces and binary/dimension utilities for Carbon Fusion Image Engine.
 */

import { detectImageMimeFromBytes } from "../../images.js";
import type {
  GeneratedImageArtifact,
  ImageBackgroundMode,
  ImageOutputFormat,
  ImageProviderId,
  ImageReferenceInput,
  ImageResolutionTier
} from "../types.js";

export interface ImageAdapterGenerateParams {
  prompt: string;
  modelId: string;
  aspectRatio: string;
  resolution: ImageResolutionTier;
  outputFormat: ImageOutputFormat;
  background: ImageBackgroundMode;
  numberOfImages: number;
  references: ImageReferenceInput[];
  complexity?: "low" | "medium" | "high";
  quality?: "low" | "medium" | "high" | "xhigh" | "max" | "auto";
  steps?: number;
  guidance?: number;
  seed?: number;
  strength?: number;
  negativePrompt?: string;
  magicPrompt?: boolean;
  useSearchGrounding?: boolean;
  thinkingLevel?: "minimal" | "medium" | "high";
  safetyIdentifier?: string;
  disableInternalFallback?: boolean;
}

export interface ImageAdapterEditParams {
  prompt: string;
  operation: "inpaint" | "outpaint" | "bg_remove" | "upscale" | "layer_decompose" | "vectorize" | "edit";
  modelId: string;
  baseImageBase64: string;
  maskImageBase64?: string;
  maskGrayscale?: number[];
  negativePrompt?: string;
  strength?: number;
  references: ImageReferenceInput[];
  outputFormat: ImageOutputFormat;
  resolution: ImageResolutionTier;
  background: ImageBackgroundMode;
  upscaleFactor?: "2x" | "4x" | "8k";
  magicPrompt?: boolean;
  safetyIdentifier?: string;
}

export interface ImageAdapterResult {
  provider: ImageProviderId;
  model_id: string;
  artifacts: GeneratedImageArtifact[];
  request_metadata?: Record<string, unknown>;
}

export function resolveDimensionsForAspect(
  aspectRatio: string,
  maxLongEdge: number,
  alignStep = 16
): { width: number; height: number } {
  const norm = aspectRatio.trim();
  let rx = 1;
  let ry = 1;
  switch (norm) {
    case "16:9":
      rx = 16;
      ry = 9;
      break;
    case "9:16":
      rx = 9;
      ry = 16;
      break;
    case "4:3":
      rx = 4;
      ry = 3;
      break;
    case "3:4":
      rx = 3;
      ry = 4;
      break;
    case "4:5":
      rx = 4;
      ry = 5;
      break;
    case "21:9":
      rx = 21;
      ry = 9;
      break;
    default:
      rx = 1;
      ry = 1;
      break;
  }

  let w: number;
  let h: number;
  if (rx >= ry) {
    w = maxLongEdge;
    h = (maxLongEdge * ry) / rx;
  } else {
    h = maxLongEdge;
    w = (maxLongEdge * rx) / ry;
  }
  const snap = (v: number) => Math.max(256, Math.round(v / alignStep) * alignStep);
  return { width: snap(w), height: snap(h) };
}

export function stripDataUri(b64: string): string {
  return b64.trim().replace(/^data:[^;]+;base64,/, "");
}

export function bytesToB64(bytes: Uint8Array): string {
  let bin = "";
  const chunk = 0x8000;
  for (let i = 0; i < bytes.byteLength; i += chunk) {
    bin += String.fromCharCode(...bytes.subarray(i, i + chunk));
  }
  return btoa(bin);
}

export async function downloadRemoteAssetToBase64(
  url: string,
  fetchImpl: typeof fetch
): Promise<{ b64?: string; svgText?: string; mime: string }> {
  const resp = await fetchImpl(url, { method: "GET" });
  if (!resp.ok) {
    throw new Error(`Failed to fetch remote asset HTTP ${resp.status}`);
  }
  const ct = (resp.headers.get("Content-Type") ?? "").toLowerCase();
  if (ct.includes("svg")) {
    const svgText = await resp.text();
    return { svgText, mime: "image/svg+xml" };
  }
  const buf = new Uint8Array(await resp.arrayBuffer());
  const mime = ct.startsWith("image/") ? ct.split(";")[0] : detectImageMimeFromBytes(buf);
  if (mime === "image/png" || mime === "image/jpeg" || mime === "image/webp" || mime === "image/gif") {
    return { b64: bytesToB64(buf), mime };
  }
  const maybeText = new TextDecoder().decode(buf);
  if (maybeText.includes("<svg")) {
    return { svgText: maybeText, mime: "image/svg+xml" };
  }
  return { b64: bytesToB64(buf), mime: detectImageMimeFromBytes(buf) };
}
