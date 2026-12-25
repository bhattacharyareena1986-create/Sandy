/**
 * Adapter G — OpenAI Sora 2 / Sora 2 Pro (`OPENAI_API_KEY`).
 *
 * Endpoints:
 *  - POST /v1/videos (models: `sora-2`, `sora-2-pro`)
 *  - GET  /v1/videos/{video_id}
 *  - GET  /v1/videos/{video_id}/content (1-hour expiry retention guard)
 */

import { collectAllConfiguredSecrets, type GatewayEnv } from "../../providers.js";
import { redactSecrets } from "../../security.js";
import {
  buildUpstreamVideoHttpError,
  type AdapterPollResult,
  type AdapterSubmitParams,
  type AdapterSubmitResult
} from "./adapterTypes.js";

export const DEFAULT_OPENAI_VIDEO_BASE = "https://api.openai.com/v1";

function normalizeSoraSeconds(sec: number): string {
  if (sec <= 6) return "4";
  if (sec <= 10) return "8";
  return "12";
}

function normalizeSoraSize(aspectRatio: string, resolution: string): string {
  const isVertical = aspectRatio === "9:16" || aspectRatio === "3:4";
  const is1080 = resolution === "1080p" || resolution === "4k";
  if (isVertical) {
    return is1080 ? "1024x1792" : "720x1280";
  }
  return is1080 ? "1792x1024" : "1280x720";
}

export async function submitSoraJob(
  env: GatewayEnv,
  params: AdapterSubmitParams,
  fetchImpl: typeof fetch = fetch
): Promise<AdapterSubmitResult> {
  const apiKey = env.OPENAI_API_KEY?.trim();
  if (!apiKey) {
    throw new Error("OPENAI_API_KEY is not configured on Cloudflare Worker.");
  }
  const baseUrl = (env.OPENAI_BASE_URL?.trim() || DEFAULT_OPENAI_VIDEO_BASE).replace(/\/+$/, "");
  const envOverride = env.SORA_MODEL_ID?.trim();
  const modelId =
    envOverride ||
    (params.modelId === "sora-2-pro" || params.resolution === "4k" || params.resolution === "1080p"
      ? "sora-2-pro"
      : "sora-2");

  const payload: Record<string, unknown> = {
    model: modelId,
    prompt: params.prompt.slice(0, 4000),
    seconds: normalizeSoraSeconds(params.durationSec),
    size: normalizeSoraSize(params.aspectRatio, params.resolution)
  };
  const firstRef = params.references.find((r) => r.type === "image");
  if (firstRef?.uri) {
    payload.input_reference = firstRef.uri;
  } else if (firstRef?.data_base64) {
    payload.input_reference = `data:${firstRef.mime_type || "image/png"};base64,${firstRef.data_base64}`;
  }

  const resp = await fetchImpl(`${baseUrl}/videos`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Authorization: `Bearer ${apiKey}`
    },
    body: JSON.stringify(payload)
  });
  const rawText = await resp.text();
  if (!resp.ok) {
    throw buildUpstreamVideoHttpError(
      redactSecrets(`Sora HTTP ${resp.status}: ${rawText.slice(0, 260)}`, collectAllConfiguredSecrets(env)),
      "sora",
      modelId,
      resp.status,
      rawText
    );
  }
  const json = JSON.parse(rawText) as Record<string, unknown>;
  const videoId = String(json.id ?? "").trim();
  if (!videoId) {
    throw new Error("OpenAI Sora did not return a video job id.");
  }

  return {
    upstream_id: videoId,
    model_id: modelId,
    status: params.isDraft ? "RENDERING_DRAFT" : "RENDERING_FINAL",
    expires_at: new Date(Date.now() + 3_600_000).toISOString(),
    metadata: {
      retention_warning: "OpenAI Sora download URL expires in 1 hour — download immediately.",
      audio_supported: true
    }
  };
}

export async function pollSoraJob(
  env: GatewayEnv,
  videoId: string,
  options: { isDraft?: boolean; fetchImpl?: typeof fetch } = {}
): Promise<AdapterPollResult> {
  const apiKey = env.OPENAI_API_KEY?.trim();
  if (!apiKey) {
    throw new Error("OPENAI_API_KEY is not configured on Cloudflare Worker.");
  }
  const baseUrl = (env.OPENAI_BASE_URL?.trim() || DEFAULT_OPENAI_VIDEO_BASE).replace(/\/+$/, "");
  const fetchImpl = options.fetchImpl ?? fetch;

  const resp = await fetchImpl(`${baseUrl}/videos/${encodeURIComponent(videoId)}`, {
    method: "GET",
    headers: {
      Accept: "application/json",
      Authorization: `Bearer ${apiKey}`
    }
  });
  const rawText = await resp.text();
  if (!resp.ok) {
    throw new Error(
      redactSecrets(`Sora poll HTTP ${resp.status}: ${rawText.slice(0, 260)}`, collectAllConfiguredSecrets(env))
    );
  }

  const json = JSON.parse(rawText) as Record<string, unknown>;
  const statusLower = String(json.status ?? "queued").toLowerCase();
  const progress = typeof json.progress === "number" ? json.progress : undefined;

  if (statusLower === "completed" || statusLower === "succeeded") {
    const contentUrl =
      typeof json.video_url === "string"
        ? json.video_url
        : `${baseUrl}/videos/${encodeURIComponent(videoId)}/content`;
    return {
      status: options.isDraft ? "AWAITING_UPSCALE_APPROVAL" : "COMPLETED",
      upstream_id: videoId,
      video_url: contentUrl,
      raw_progress: 100,
      expires_at: new Date(Date.now() + 3_600_000).toISOString()
    };
  }
  if (statusLower === "failed" || statusLower === "cancelled") {
    const errObj = json.error as Record<string, unknown> | undefined;
    const msg = String(errObj?.message ?? json.error ?? "OpenAI Sora generation failed.");
    const blocked = /safety|policy|blocked|moderation/i.test(msg);
    return {
      status: blocked ? "CONTENT_BLOCKED" : "FAILED",
      upstream_id: videoId,
      block_reasons: blocked ? [msg] : undefined,
      error_message: msg
    };
  }

  return {
    status: options.isDraft ? "RENDERING_DRAFT" : "RENDERING_FINAL",
    upstream_id: videoId,
    raw_progress: progress
  };
}
