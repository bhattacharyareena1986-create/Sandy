/**
 * Adapter H — Hugging Face Inference Video Engine (`HF_TOKEN`).
 *
 * Supports true neural motion video synthesis via:
 *  - `Lightricks/LTX-2.5` (Text-to-Video & Image-to-Video with synchronized native audio)
 *  - `Wan-AI/Wan2.2-I2V-A14B` (High-coherence Image-to-Video with first_frame conditioning)
 *  - `Wan-AI/Wan2.2-TI2V-5B` (Fast Text/Image-to-Video fallback)
 *
 * Handles both synchronous binary MP4 (`video/mp4` / `application/octet-stream`)
 * and async JSON task responses (`task_id` / `video_url`), never leaking `HF_TOKEN`.
 */

import { collectAllConfiguredSecrets, type GatewayEnv } from "../../providers.js";
import { redactSecrets } from "../../security.js";
import {
  buildUpstreamVideoHttpError,
  type AdapterPollResult,
  type AdapterSubmitParams,
  type AdapterSubmitResult
} from "./adapterTypes.js";

export const HF_LTX_2_5_MODEL = "Lightricks/LTX-2.5";
export const HF_WAN_2_2_I2V_MODEL = "Wan-AI/Wan2.2-I2V-A14B";
export const HF_WAN_2_2_TI2V_MODEL = "Wan-AI/Wan2.2-TI2V-5B";

export const HF_SUPPORTED_VIDEO_MODELS = [
  HF_LTX_2_5_MODEL,
  HF_WAN_2_2_I2V_MODEL,
  HF_WAN_2_2_TI2V_MODEL
] as const;

function bytesToBase64(bytes: Uint8Array): string {
  let binary = "";
  const chunk = 0x8000;
  for (let i = 0; i < bytes.byteLength; i += chunk) {
    binary += String.fromCharCode(...bytes.subarray(i, i + chunk));
  }
  return btoa(binary);
}

function resolveHfBaseUrl(env: GatewayEnv): string {
  const override = env.HF_VIDEO_BASE_URL?.trim();
  if (override && /^https:\/\/[a-z0-9.-]+/i.test(override)) {
    return override.replace(/\/+$/, "");
  }
  return "https://router.huggingface.co/hf-inference/models";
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
    throw new Error("HF_TOKEN is not configured on Cloudflare Worker.");
  }

  const baseUrl = resolveHfBaseUrl(env);
  const firstImage = params.references.find((r) => r.type === "image");
  const primaryModel = selectHuggingFaceVideoModel(params);
  const candidateModels = [
    primaryModel,
    ...HF_SUPPORTED_VIDEO_MODELS.filter((m) => m !== primaryModel)
  ];

  let lastError: Error | null = null;
  for (const modelId of candidateModels) {
    const endpoint = `${baseUrl}/${modelId}`;
    const payload: Record<string, unknown> = {
      inputs: params.prompt.slice(0, 12_000),
      parameters: {
        duration_seconds: Math.max(4, Math.min(8, Math.round(params.durationSec))),
        aspect_ratio: params.aspectRatio,
        resolution: params.resolution === "4k" ? "1080p" : params.resolution,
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
      lastError = buildUpstreamVideoHttpError(
        redactSecrets(
          `HuggingFace Video (${modelId}) HTTP ${resp.status}: ${rawText.slice(0, 260)}`,
          collectAllConfiguredSecrets(env)
        ),
        "huggingface",
        modelId,
        resp.status,
        rawText
      );
      if (resp.status === 404 || resp.status === 422 || resp.status === 503 || resp.status === 429) {
        continue;
      }
      throw lastError;
    }

    if (contentType.includes("video/") || contentType.includes("application/octet-stream")) {
      const buf = new Uint8Array(await resp.arrayBuffer());
      if (buf.byteLength < 512) {
        lastError = new Error(`HuggingFace Video (${modelId}) returned empty MP4 payload (${buf.byteLength} bytes).`);
        continue;
      }
      const b64 = bytesToBase64(buf);
      return {
        upstream_id: `hf-sync-${modelId}-${Date.now()}`,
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
      return {
        upstream_id: String(json.id ?? `hf-sync-${modelId}-${Date.now()}`),
        model_id: modelId,
        status: "COMPLETED",
        video_url: `data:video/mp4;base64,${videoB64.replace(/^data:[^;]+;base64,/, "")}`,
        metadata: {
          sync_mp4: true,
          video_base64: videoB64.replace(/^data:[^;]+;base64,/, "")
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
    lastError = new Error(`HuggingFace Video (${modelId}) returned unrecognized response.`);
  }

  throw lastError ?? new Error("All HuggingFace video models failed.");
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
    throw new Error("HF_TOKEN is not configured on Cloudflare Worker.");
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
