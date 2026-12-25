/**
 * Adapter C — Meta Muse Video 2 (`muse-video-2.0`).
 *
 * CRITICAL API CONTRACT RULES:
 *  - Base URL: `https://api.meta.ai/v1` | Model ID: `muse-video-2.0`
 *  - NEVER use OpenAI SDK's `videos.create` (sends multipart form which Meta rejects with 400).
 *    Use raw `fetch` with `Content-Type: application/json` + `Authorization: Bearer <key>`.
 *  - Track polling strictly by `status` (`queued` | `in_progress` | `completed` | `failed`),
 *    NEVER by `progress` (Meta keeps `progress = 0` until `100`).
 *  - Validate reference & previous videos: MP4/MOV, exact 720p dimensions, 24 FPS,
 *    no rotation metadata, >=4s each, <=30s total.
 *  - NEVER combine `previous_video` with `"Copy the audio from @Audio1 as is"`.
 *  - Pass privacy-preserving SHA-256 `safety_identifier` (<= 64 chars).
 */

import { collectAllConfiguredSecrets, type GatewayEnv } from "../../providers.js";
import { redactSecrets } from "../../security.js";
import type { ReferenceMediaInput, VideoAspectRatio } from "../types.js";
import {
  buildUpstreamVideoHttpError,
  type AdapterPollResult,
  type AdapterSubmitParams,
  type AdapterSubmitResult
} from "./adapterTypes.js";

export const META_MUSE_BASE = "https://api.meta.ai/v1";
export const META_MUSE_MODEL_ID = "muse-video-2.0";

const ALLOWED_720P_DIMENSIONS: Record<VideoAspectRatio, [number, number]> = {
  "16:9": [1280, 720],
  "9:16": [720, 1280],
  "1:1": [720, 720],
  "4:3": [960, 720],
  "3:4": [720, 960],
  "21:9": [1280, 720]
};

export function validateMetaMuseReferences(params: {
  prompt: string;
  aspectRatio: VideoAspectRatio;
  references: ReferenceMediaInput[];
}): void {
  const imageRefs = params.references.filter((r) => r.type === "image");
  const videoRefs = params.references.filter((r) => r.type === "video");
  const audioRefs = params.references.filter((r) => r.type === "audio");
  const hasPreviousVideo = videoRefs.some((r) => r.role === "previous_video");

  if (imageRefs.length > 20) {
    throw new Error(`Meta Muse Video 2 allows max 20 reference_images (got ${imageRefs.length}).`);
  }
  if (videoRefs.filter((r) => r.role !== "previous_video").length > 5) {
    throw new Error("Meta Muse Video 2 allows max 5 reference_videos.");
  }
  if (audioRefs.length > 5) {
    throw new Error(`Meta Muse Video 2 allows max 5 reference_audios (got ${audioRefs.length}).`);
  }

  if (hasPreviousVideo && /copy\s+the\s+audio\s+from\s+@Audio\d+\s+as\s+is/i.test(params.prompt)) {
    throw new Error(
      'invalid_request: Meta Muse Video 2 forbids combining previous_video with "Copy the audio from @Audio1 as is".'
    );
  }

  const [expectedW, expectedH] = ALLOWED_720P_DIMENSIONS[params.aspectRatio] ?? [1280, 720];
  let totalVideoSec = 0;

  for (const v of videoRefs) {
    if (v.mime_type && !/^video\/(mp4|quicktime)$/i.test(v.mime_type)) {
      throw new Error(`Meta Muse reference/previous video must be MP4 or MOV (got ${v.mime_type}).`);
    }
    if (v.has_rotation_metadata) {
      throw new Error("Meta Muse reference/previous video must be stripped of rotation metadata.");
    }
    if (typeof v.fps === "number" && v.fps !== 24) {
      throw new Error(`Meta Muse reference/previous video must be strictly 24 FPS (got ${v.fps}).`);
    }
    if (typeof v.width === "number" && typeof v.height === "number" && (v.width !== expectedW || v.height !== expectedH)) {
      throw new Error(
        `Meta Muse video must match exact 720p dimensions ${expectedW}x${expectedH} (got ${v.width}x${v.height}).`
      );
    }
    if (typeof v.duration_sec === "number") {
      if (v.duration_sec < 4) {
        throw new Error(`Meta Muse reference/previous video must be >= 4s (got ${v.duration_sec}s).`);
      }
      totalVideoSec += v.duration_sec;
    }
  }
  if (totalVideoSec > 30) {
    throw new Error(`Meta Muse total reference video duration exceeds 30s limit (${totalVideoSec}s).`);
  }
}

export async function submitMetaMuseJob(
  env: GatewayEnv,
  params: AdapterSubmitParams,
  fetchImpl: typeof fetch = fetch
): Promise<AdapterSubmitResult> {
  const apiKey = env.META_MUSE_API_KEY?.trim();
  if (!apiKey) {
    throw new Error("META_MUSE_API_KEY is not configured on Cloudflare Worker.");
  }

  validateMetaMuseReferences({
    prompt: params.prompt,
    aspectRatio: params.aspectRatio,
    references: params.references
  });

  const baseUrl = (env.META_MUSE_BASE_URL?.trim() || META_MUSE_BASE).replace(/\/+$/, "");
  const durationSec = Math.max(4, Math.min(30, Math.round(params.durationSec)));
  const imageRefs = params.references.filter((r) => r.type === "image");
  const prevVideoRef = params.references.find((r) => r.type === "video" && r.role === "previous_video");
  const otherVideoRefs = params.references.filter((r) => r.type === "video" && r.role !== "previous_video");
  const audioRefs = params.references.filter((r) => r.type === "audio");

  const modelId = env.META_MUSE_MODEL_ID?.trim() || META_MUSE_MODEL_ID;
  const payload: Record<string, unknown> = {
    model: modelId,
    prompt: params.prompt,
    duration_seconds: durationSec,
    resolution: "720p",
    aspect_ratio: params.aspectRatio === "21:9" ? "16:9" : params.aspectRatio,
    safety_identifier: (params.safetyIdentifier || "sandy_anon_safety_id").slice(0, 64)
  };
  if (imageRefs.length > 0) {
    payload.reference_images = imageRefs.map((r) => r.uri ?? (r.data_base64 ? `data:${r.mime_type || "image/jpeg"};base64,${r.data_base64}` : "")).filter(Boolean);
  }
  if (otherVideoRefs.length > 0) {
    payload.reference_videos = otherVideoRefs.map((r) => r.uri).filter(Boolean);
  }
  if (audioRefs.length > 0) {
    payload.reference_audios = audioRefs.map((r) => r.uri).filter(Boolean);
  }
  if (prevVideoRef?.uri) {
    payload.previous_video = prevVideoRef.uri;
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
      redactSecrets(`Meta Muse HTTP ${resp.status}: ${rawText.slice(0, 260)}`, collectAllConfiguredSecrets(env)),
      "meta_muse",
      modelId,
      resp.status,
      rawText
    );
  }

  const json = JSON.parse(rawText) as Record<string, unknown>;
  const videoId = String(json.id ?? json.video_id ?? "").trim();
  if (!videoId) {
    throw new Error("Meta Muse POST /v1/videos did not return a video id.");
  }

  return {
    upstream_id: videoId,
    model_id: modelId,
    status: String(json.status ?? "").toLowerCase() === "completed" ? "COMPLETED" : "QUEUED",
    video_url:
      String(json.status ?? "").toLowerCase() === "completed"
        ? `${baseUrl}/videos/${encodeURIComponent(videoId)}/content`
        : undefined,
    expires_at: new Date(Date.now() + 30 * 24 * 3_600_000).toISOString()
  };
}

export async function pollMetaMuseJob(
  env: GatewayEnv,
  videoId: string,
  options: { fetchImpl?: typeof fetch } = {}
): Promise<AdapterPollResult> {
  const apiKey = env.META_MUSE_API_KEY?.trim();
  if (!apiKey) {
    throw new Error("META_MUSE_API_KEY is not configured on Cloudflare Worker.");
  }
  const baseUrl = (env.META_MUSE_BASE_URL?.trim() || META_MUSE_BASE).replace(/\/+$/, "");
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
      redactSecrets(`Meta Muse poll HTTP ${resp.status}: ${rawText.slice(0, 260)}`, collectAllConfiguredSecrets(env))
    );
  }

  const json = JSON.parse(rawText) as Record<string, unknown>;
  // CRITICAL: Track strictly by status, NEVER by progress (Meta keeps progress=0 until 100!)
  const statusLower = String(json.status ?? "queued").toLowerCase();
  const rawProgress = typeof json.progress === "number" ? json.progress : undefined;

  if (statusLower === "completed") {
    return {
      status: "COMPLETED",
      upstream_id: videoId,
      video_url: `${baseUrl}/videos/${encodeURIComponent(videoId)}/content`,
      expires_at: new Date(Date.now() + 30 * 24 * 3_600_000).toISOString(),
      raw_progress: rawProgress ?? 100
    };
  }
  if (statusLower === "failed") {
    const errObj = json.error as Record<string, unknown> | undefined;
    const msg = String(errObj?.message ?? json.error ?? "Meta Muse generation failed.");
    const blocked = /safety|policy|blocked|moderation/i.test(msg);
    return {
      status: blocked ? "CONTENT_BLOCKED" : "FAILED",
      upstream_id: videoId,
      block_reasons: blocked ? [msg] : undefined,
      error_message: msg,
      raw_progress: rawProgress ?? 0
    };
  }
  if (statusLower === "in_progress") {
    return {
      status: "RENDERING_FINAL",
      upstream_id: videoId,
      raw_progress: rawProgress ?? 0
    };
  }

  return {
    status: "QUEUED",
    upstream_id: videoId,
    raw_progress: rawProgress ?? 0
  };
}
