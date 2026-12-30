/**
 * Adapter H — Hugging Face Inference Video Engine (`HF_TOKEN`).
 *
 * Supports true neural motion video synthesis via:
 *  - `Lightricks/LTX-2.5` (Text-to-Video & Image-to-Video with synchronized native audio)
 *  - `Wan-AI/Wan2.2-I2V-A14B` (High-coherence Image-to-Video with first_frame conditioning)
 *  - `Wan-AI/Wan2.2-TI2V-5B` (Fast Text/Image-to-Video fallback)
 *
 * Enforces width/height divisible by 32 and num_frames % 8 === 1.
 * Avoids Cloudflare Worker / mobile 4 GB OOM on MP4s > 6 MB by caching raw bytes in
 * `caches.default` and streaming via `/v1/video/jobs/:id/content` without Base64 expansion.
 */

import { collectAllConfiguredSecrets, type GatewayEnv } from "../../providers.js";
import { redactSecrets } from "../../security.js";
import type { VideoAspectRatio, VideoResolutionTier } from "../types.js";
import {
  UpstreamVideoModelError,
  buildUpstreamVideoHttpError,
  type AdapterPollResult,
  type AdapterSubmitParams,
  type AdapterSubmitResult
} from "./adapterTypes.js";

export const HF_LTX_2_5_MODEL = "Lightricks/LTX-2.5";
export const HF_WAN_2_2_I2V_MODEL = "Wan-AI/Wan2.2-I2V-A14B";
export const HF_WAN_2_2_TI2V_MODEL = "Wan-AI/Wan2.2-TI2V-5B";
export const MAX_INLINE_HF_VIDEO_BYTES = 6 * 1024 * 1024;
const HF_BINARY_CACHE_BASE_URL = "https://sandy-hf-video-cache.internal/v1/video/content/";
const HF_BINARY_CACHE_TTL_SEC = 3600;
const MAX_LOCAL_TEST_BINARY_ENTRIES = 4;

export const HF_SUPPORTED_VIDEO_MODELS = [
  HF_LTX_2_5_MODEL,
  HF_WAN_2_2_I2V_MODEL,
  HF_WAN_2_2_TI2V_MODEL
] as const;

interface HfEdgeCache {
  match(request: Request | string): Promise<Response | undefined>;
  put(request: Request | string, response: Response): Promise<void>;
}

const localFallbackBinaryStore = new Map<string, Uint8Array>();

function bytesToBase64(bytes: Uint8Array): string {
  let binary = "";
  const chunk = 0x8000;
  for (let i = 0; i < bytes.byteLength; i += chunk) {
    binary += String.fromCharCode(...bytes.subarray(i, i + chunk));
  }
  return btoa(binary);
}

export function hfBinaryCacheKey(upstreamId: string): string {
  return `${HF_BINARY_CACHE_BASE_URL}${encodeURIComponent(upstreamId)}`;
}

function getEdgeBinaryCache(): HfEdgeCache | null {
  try {
    const candidate = (globalThis as unknown as { caches?: { default?: HfEdgeCache } }).caches?.default;
    if (candidate && typeof candidate.match === "function" && typeof candidate.put === "function") {
      return candidate;
    }
  } catch {
    // Non-Workers runtime (Node unit tests)
  }
  return null;
}

export async function cacheHfBinaryVideo(upstreamId: string, bytes: Uint8Array): Promise<string> {
  const key = hfBinaryCacheKey(upstreamId);
  const edgeCache = getEdgeBinaryCache();
  if (edgeCache) {
    try {
      const payloadCopy = new Uint8Array(bytes.byteLength);
      payloadCopy.set(bytes);
      await edgeCache.put(
        key,
        new Response(payloadCopy.buffer, {
          status: 200,
          headers: {
            "Content-Type": "video/mp4",
            "Content-Length": String(bytes.byteLength),
            "Cache-Control": `public, max-age=${HF_BINARY_CACHE_TTL_SEC}`
          }
        })
      );
      return key;
    } catch {
      // Fall back to bounded LRU below if Cache API put fails
    }
  }

  if (localFallbackBinaryStore.has(upstreamId)) {
    localFallbackBinaryStore.delete(upstreamId);
  }
  localFallbackBinaryStore.set(upstreamId, bytes);
  while (localFallbackBinaryStore.size > MAX_LOCAL_TEST_BINARY_ENTRIES) {
    const oldest = localFallbackBinaryStore.keys().next().value;
    if (oldest === undefined) break;
    localFallbackBinaryStore.delete(oldest);
  }
  return key;
}

export async function readCachedHfBinaryVideo(upstreamId: string): Promise<Response | null> {
  const key = hfBinaryCacheKey(upstreamId);
  const edgeCache = getEdgeBinaryCache();
  if (edgeCache) {
    try {
      const hit = await edgeCache.match(key);
      if (hit) {
        return hit;
      }
    } catch {
      // Fall through to local test store
    }
  }
  const local = localFallbackBinaryStore.get(upstreamId);
  if (!local) return null;
  const copy = new Uint8Array(local.byteLength);
  copy.set(local);
  return new Response(copy.buffer, {
    status: 200,
    headers: {
      "Content-Type": "video/mp4",
      "Content-Length": String(local.byteLength)
    }
  });
}

export function clearHfBinaryCacheForTest(): void {
  localFallbackBinaryStore.clear();
}

export function resolveHfBaseUrl(env: GatewayEnv): string {
  const override = env.HF_VIDEO_BASE_URL?.trim();
  if (override && /^https:\/\/[a-z0-9.-]+/i.test(override)) {
    return override.replace(/\/+$/, "");
  }
  const providerSlug = env.HF_INFERENCE_PROVIDER?.trim().toLowerCase();
  if (
    providerSlug &&
    providerSlug !== "auto" &&
    /^[a-z0-9-]+$/.test(providerSlug)
  ) {
    return `https://router.huggingface.co/${providerSlug}/models`;
  }
  return "https://router.huggingface.co/hf-inference/models";
}

export function alignDimensionTo32(value: number): number {
  return Math.max(256, Math.round(value / 32) * 32);
}

export function resolveHfAlignedDimensions(
  aspectRatio: VideoAspectRatio,
  resolution: VideoResolutionTier
): { width: number; height: number } {
  const shortEdge =
    resolution === "360p" || resolution === "480p"
      ? 480
      : resolution === "1080p" || resolution === "4k"
        ? 1088
        : 704;
  let rawW: number;
  let rawH: number;
  switch (aspectRatio) {
    case "9:16":
      rawW = shortEdge;
      rawH = (shortEdge * 16) / 9;
      break;
    case "1:1":
      rawW = shortEdge;
      rawH = shortEdge;
      break;
    case "4:3":
      rawW = (shortEdge * 4) / 3;
      rawH = shortEdge;
      break;
    case "3:4":
      rawW = shortEdge;
      rawH = (shortEdge * 4) / 3;
      break;
    case "21:9":
      rawW = (shortEdge * 21) / 9;
      rawH = shortEdge;
      break;
    case "16:9":
    default:
      rawW = (shortEdge * 16) / 9;
      rawH = shortEdge;
      break;
  }
  return {
    width: alignDimensionTo32(rawW),
    height: alignDimensionTo32(rawH)
  };
}

export function alignNumFrames8Plus1(durationSec: number, fps = 16): number {
  const clampedDur = Math.max(2, Math.min(8, Math.round(durationSec)));
  const raw = Math.max(9, Math.min(121, clampedDur * fps + 1));
  return Math.max(9, Math.round((raw - 1) / 8) * 8 + 1);
}

export function selectHuggingFaceVideoModel(params: AdapterSubmitParams): string {
  const explicit = params.modelId?.trim();
  if (explicit && HF_SUPPORTED_VIDEO_MODELS.includes(explicit as (typeof HF_SUPPORTED_VIDEO_MODELS)[number])) {
    return explicit;
  }
  const hasImageRef = params.references.some((r) => r.type === "image");
  if (params.includeAudio) {
    return HF_LTX_2_5_MODEL;
  }
  return hasImageRef ? HF_WAN_2_2_I2V_MODEL : HF_LTX_2_5_MODEL;
}

export async function submitHuggingFaceVideoJob(
  env: GatewayEnv,
  params: AdapterSubmitParams,
  fetchImpl: typeof fetch = fetch
): Promise<AdapterSubmitResult> {
  const hfToken = env.HF_TOKEN?.trim();
  if (!hfToken) {
    throw new UpstreamVideoModelError(
      "HF_TOKEN is not configured on Cloudflare Worker.",
      "huggingface",
      HF_LTX_2_5_MODEL,
      503
    );
  }

  const baseUrl = resolveHfBaseUrl(env);
  const firstImage = params.references.find((r) => r.type === "image");
  const primaryModel = selectHuggingFaceVideoModel(params);
  const candidateModels = [
    primaryModel,
    ...HF_SUPPORTED_VIDEO_MODELS.filter((m) => m !== primaryModel)
  ];
  const dims = resolveHfAlignedDimensions(params.aspectRatio, params.resolution);
  const numFrames = alignNumFrames8Plus1(params.durationSec);

  let lastError: Error | null = null;
  for (const modelId of candidateModels) {
    const endpoint = `${baseUrl}/${modelId}`;
    const payload: Record<string, unknown> = {
      inputs: params.prompt.slice(0, 12_000),
      parameters: {
        duration_seconds: Math.max(4, Math.min(8, Math.round(params.durationSec))),
        aspect_ratio: params.aspectRatio,
        resolution: params.resolution === "4k" ? "1080p" : params.resolution,
        width: dims.width,
        height: dims.height,
        num_frames: numFrames,
        generate_audio: params.includeAudio && modelId === HF_LTX_2_5_MODEL,
        ...(typeof params.seed === "number" && Number.isFinite(params.seed)
          ? { seed: Math.floor(params.seed) }
          : {})
      }
    };
    if (firstImage?.data_base64) {
      payload.image = firstImage.data_base64.replace(/^data:[^;]+;base64,/, "");
    } else if (firstImage?.uri) {
      payload.image_url = firstImage.uri;
    }

    const resp = await fetchImpl(endpoint, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Accept: "video/mp4, application/json",
        Authorization: `Bearer ${hfToken}`,
        "x-wait-for-model": "true"
      },
      body: JSON.stringify(payload)
    });

    const contentType = (resp.headers.get("content-type") ?? "").toLowerCase();
    if (!resp.ok) {
      const rawText = await resp.text();
      const safeMsg = redactSecrets(
        `HuggingFace Video (${modelId}) HTTP ${resp.status}: ${rawText.slice(0, 260)}`,
        collectAllConfiguredSecrets(env)
      );
      if (resp.status === 402 || resp.status === 404 || resp.status === 422 || resp.status === 503 || resp.status === 429) {
        lastError = new UpstreamVideoModelError(safeMsg, "huggingface", modelId, resp.status);
        if (resp.status === 404 || resp.status === 422 || resp.status === 503 || resp.status === 429) {
          continue;
        }
        throw lastError;
      }
      throw buildUpstreamVideoHttpError(safeMsg, "huggingface", modelId, resp.status, rawText);
    }

    if (contentType.includes("video/") || contentType.includes("application/octet-stream")) {
      const buf = new Uint8Array(await resp.arrayBuffer());
      if (buf.byteLength < 512) {
        lastError = new UpstreamVideoModelError(
          `HuggingFace Video (${modelId}) returned empty MP4 payload (${buf.byteLength} bytes).`,
          "huggingface",
          modelId,
          502
        );
        continue;
      }
      const upstreamId = `hf-sync-${modelId}-${Date.now()}`;
      if (buf.byteLength > MAX_INLINE_HF_VIDEO_BYTES) {
        const cacheKey = await cacheHfBinaryVideo(upstreamId, buf);
        return {
          upstream_id: upstreamId,
          model_id: modelId,
          status: "COMPLETED",
          metadata: {
            sync_mp4: true,
            byte_length: buf.byteLength,
            binary_cached: true,
            large_payload_stream_only: true,
            cache_key: cacheKey
          }
        };
      }
      const b64 = bytesToBase64(buf);
      return {
        upstream_id: upstreamId,
        model_id: modelId,
        status: "COMPLETED",
        video_url: `data:video/mp4;base64,${b64}`,
        metadata: {
          sync_mp4: true,
          byte_length: buf.byteLength,
          video_base64: b64
        }
      };
    }

    const rawText = await resp.text();
    const json = JSON.parse(rawText) as Record<string, unknown>;
    const videoB64 = typeof json.video_base64 === "string"
      ? json.video_base64
      : typeof json.data === "string"
        ? json.data
        : undefined;
    if (videoB64 && videoB64.length > 64) {
      const cleanB64 = videoB64.replace(/^data:[^;]+;base64,/, "");
      const estimatedBytes = Math.floor((cleanB64.length * 3) / 4);
      const upstreamId = String(json.id ?? `hf-sync-${modelId}-${Date.now()}`);
      if (estimatedBytes > MAX_INLINE_HF_VIDEO_BYTES) {
        const bin = atob(cleanB64);
        const bytes = new Uint8Array(bin.length);
        for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
        const cacheKey = await cacheHfBinaryVideo(upstreamId, bytes);
        return {
          upstream_id: upstreamId,
          model_id: modelId,
          status: "COMPLETED",
          metadata: {
            sync_mp4: true,
            byte_length: bytes.byteLength,
            binary_cached: true,
            large_payload_stream_only: true,
            cache_key: cacheKey
          }
        };
      }
      return {
        upstream_id: upstreamId,
        model_id: modelId,
        status: "COMPLETED",
        video_url: `data:video/mp4;base64,${cleanB64}`,
        metadata: {
          sync_mp4: true,
          byte_length: estimatedBytes,
          video_base64: cleanB64
        }
      };
    }
    const videoUrl = typeof json.video_url === "string"
      ? json.video_url
      : typeof json.url === "string"
        ? json.url
        : undefined;
    const jobId = String(json.id ?? json.task_id ?? json.job_id ?? "").trim();
    if (videoUrl) {
      return {
        upstream_id: jobId || `hf-url-${Date.now()}`,
        model_id: modelId,
        status: "COMPLETED",
        video_url: videoUrl,
        metadata: { endpoint }
      };
    }
    if (jobId) {
      return {
        upstream_id: jobId,
        model_id: modelId,
        status: "QUEUED",
        metadata: {
          poll_url: typeof json.status_url === "string" ? json.status_url : `${baseUrl}/jobs/${encodeURIComponent(jobId)}`
        }
      };
    }
    lastError = new UpstreamVideoModelError(
      `HuggingFace Video (${modelId}) returned unrecognized response.`,
      "huggingface",
      modelId,
      502
    );
  }

  throw lastError ?? new UpstreamVideoModelError(
    "All HuggingFace video models failed.",
    "huggingface",
    primaryModel,
    503
  );
}

export async function pollHuggingFaceVideoJob(
  env: GatewayEnv,
  upstreamId: string,
  options: { fetchImpl?: typeof fetch; pollUrl?: string; syncVideoUrl?: string } = {}
): Promise<AdapterPollResult> {
  if (upstreamId.startsWith("hf-sync-") || options.syncVideoUrl?.startsWith("data:video/")) {
    return {
      status: "COMPLETED",
      upstream_id: upstreamId,
      video_url: options.syncVideoUrl,
      raw_progress: 100
    };
  }
  const hfToken = env.HF_TOKEN?.trim();
  if (!hfToken) {
    throw new UpstreamVideoModelError(
      "HF_TOKEN is not configured on Cloudflare Worker.",
      "huggingface",
      HF_LTX_2_5_MODEL,
      503
    );
  }
  const fetchImpl = options.fetchImpl ?? fetch;
  const pollUrl = options.pollUrl || `${resolveHfBaseUrl(env)}/jobs/${encodeURIComponent(upstreamId)}`;
  const resp = await fetchImpl(pollUrl, {
    method: "GET",
    headers: {
      Accept: "video/mp4, application/json",
      Authorization: `Bearer ${hfToken}`
    }
  });
  const contentType = (resp.headers.get("content-type") ?? "").toLowerCase();
  if (!resp.ok) {
    const rawText = await resp.text();
    throw new Error(
      redactSecrets(`HuggingFace poll HTTP ${resp.status}: ${rawText.slice(0, 260)}`, collectAllConfiguredSecrets(env))
    );
  }
  if (contentType.includes("video/") || contentType.includes("application/octet-stream")) {
    const buf = new Uint8Array(await resp.arrayBuffer());
    if (buf.byteLength > MAX_INLINE_HF_VIDEO_BYTES) {
      const cacheKey = await cacheHfBinaryVideo(upstreamId, buf);
      return {
        status: "COMPLETED",
        upstream_id: upstreamId,
        raw_progress: 100,
        metadata: {
          binary_cached: true,
          large_payload_stream_only: true,
          byte_length: buf.byteLength,
          cache_key: cacheKey
        }
      };
    }
    const b64 = bytesToBase64(buf);
    return {
      status: "COMPLETED",
      upstream_id: upstreamId,
      video_url: `data:video/mp4;base64,${b64}`,
      raw_progress: 100
    };
  }
  const json = (await resp.json()) as Record<string, unknown>;
  const rawStatus = String(json.status ?? "processing").toLowerCase();
  if (rawStatus === "failed" || rawStatus === "error") {
    return {
      status: "FAILED",
      upstream_id: upstreamId,
      error_message: String(json.error ?? "HuggingFace video generation failed.")
    };
  }
  const videoUrl = typeof json.video_url === "string"
    ? json.video_url
    : typeof json.url === "string"
      ? json.url
      : undefined;
  if (rawStatus === "completed" || rawStatus === "succeeded" || videoUrl) {
    return {
      status: "COMPLETED",
      upstream_id: upstreamId,
      video_url: videoUrl,
      raw_progress: 100
    };
  }
  return {
    status: "RENDERING_FINAL",
    upstream_id: upstreamId,
    raw_progress: typeof json.progress === "number" ? json.progress : 45
  };
}
