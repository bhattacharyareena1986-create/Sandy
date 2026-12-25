/**
 * Adapter D — ByteDance Seedance 2.6 / 2.5 (`BYTEPLUS_API_KEY`).
 *
 * Primary: `dreamina-seedance-2-6-261215`
 * Fallback: `dreamina-seedance-2-5-260628` (up to 30s, 30 ref images, 10 ref audios, 10 ref videos)
 */

import { collectAllConfiguredSecrets, type GatewayEnv } from "../../providers.js";
import { redactSecrets } from "../../security.js";
import {
  buildUpstreamVideoHttpError,
  type AdapterPollResult,
  type AdapterSubmitParams,
  type AdapterSubmitResult
} from "./adapterTypes.js";

const DEFAULT_BYTEPLUS_BASE = "https://ark.ap-southeast.bytepluses.com/api/v3";
export const SEEDANCE_PRIMARY_MODEL = "dreamina-seedance-2-6-261215";
export const SEEDANCE_FALLBACK_MODEL = "dreamina-seedance-2-5-260628";

export async function submitSeedanceJob(
  env: GatewayEnv,
  params: AdapterSubmitParams,
  fetchImpl: typeof fetch = fetch
): Promise<AdapterSubmitResult> {
  const apiKey = env.SEEDANCE_API_KEY?.trim() || env.BYTEPLUS_API_KEY?.trim();
  if (!apiKey) {
    throw new Error("SEEDANCE_API_KEY (or BYTEPLUS_API_KEY) is not configured on Cloudflare Worker.");
  }
  const baseUrl = (env.BYTEPLUS_BASE_URL?.trim() || DEFAULT_BYTEPLUS_BASE).replace(/\/+$/, "");

  const imageRefs = params.references.filter((r) => r.type === "image");
  const videoRefs = params.references.filter((r) => r.type === "video");
  const audioRefs = params.references.filter((r) => r.type === "audio");

  if (imageRefs.length > 30 || videoRefs.length > 10 || audioRefs.length > 10) {
    throw new Error("Seedance supports max 30 reference images, 10 videos, and 10 audio tracks.");
  }

  const envOverride = env.SEEDANCE_MODEL_ID?.trim();
  const needs25Fallback =
    params.modelId === SEEDANCE_FALLBACK_MODEL ||
    imageRefs.length > 10 ||
    videoRefs.length > 3 ||
    audioRefs.length > 3;
  const chosenModel = envOverride || (needs25Fallback ? SEEDANCE_FALLBACK_MODEL : SEEDANCE_PRIMARY_MODEL);

  const durationSec = Math.max(3, Math.min(30, Math.round(params.durationSec)));
  const resolution = params.isDraft
    ? "480p"
    : params.resolution === "1080p" || params.resolution === "4k"
      ? "1080p"
      : "720p";

  const payload: Record<string, unknown> = {
    model: chosenModel,
    prompt: params.prompt,
    duration: durationSec,
    aspect_ratio: params.aspectRatio,
    resolution,
    generate_audio: params.includeAudio
  };
  if (imageRefs.length > 0) {
    payload.reference_images = imageRefs.map((r) => r.uri ?? r.data_base64).filter(Boolean);
  }
  if (videoRefs.length > 0) {
    payload.reference_videos = videoRefs.map((r) => r.uri).filter(Boolean);
  }
  if (audioRefs.length > 0) {
    payload.reference_audios = audioRefs.map((r) => r.uri).filter(Boolean);
  }

  const post = async (modelToSend: string): Promise<Response> =>
    fetchImpl(`${baseUrl}/contents/generations/tasks`, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: `Bearer ${apiKey}`
      },
      body: JSON.stringify({ ...payload, model: modelToSend })
    });

  let modelUsed = chosenModel;
  let resp = await post(modelUsed);
  if (!resp.ok && modelUsed === SEEDANCE_PRIMARY_MODEL && (resp.status === 404 || resp.status === 400 || resp.status === 429)) {
    await resp.body?.cancel().catch(() => {});
    modelUsed = SEEDANCE_FALLBACK_MODEL;
    resp = await post(modelUsed);
  }

  const rawText = await resp.text();
  if (!resp.ok) {
    throw buildUpstreamVideoHttpError(
      redactSecrets(`Seedance HTTP ${resp.status}: ${rawText.slice(0, 260)}`, collectAllConfiguredSecrets(env)),
      "seedance",
      modelUsed,
      resp.status,
      rawText
    );
  }
  const json = JSON.parse(rawText) as Record<string, unknown>;
  const taskId = String(json.id ?? json.task_id ?? "").trim();
  if (!taskId) {
    throw new Error("Seedance API did not return a task id.");
  }

  return {
    upstream_id: taskId,
    model_id: modelUsed,
    status: params.isDraft ? "RENDERING_DRAFT" : "RENDERING_FINAL",
    expires_at: new Date(Date.now() + 72 * 3_600_000).toISOString()
  };
}

export async function pollSeedanceJob(
  env: GatewayEnv,
  taskId: string,
  options: { isDraft?: boolean; fetchImpl?: typeof fetch } = {}
): Promise<AdapterPollResult> {
  const apiKey = env.SEEDANCE_API_KEY?.trim() || env.BYTEPLUS_API_KEY?.trim();
  if (!apiKey) {
    throw new Error("SEEDANCE_API_KEY (or BYTEPLUS_API_KEY) is not configured on Cloudflare Worker.");
  }
  const baseUrl = (env.BYTEPLUS_BASE_URL?.trim() || DEFAULT_BYTEPLUS_BASE).replace(/\/+$/, "");
  const fetchImpl = options.fetchImpl ?? fetch;

  const resp = await fetchImpl(`${baseUrl}/contents/generations/tasks/${encodeURIComponent(taskId)}`, {
    method: "GET",
    headers: {
      Accept: "application/json",
      Authorization: `Bearer ${apiKey}`
    }
  });
  const rawText = await resp.text();
  if (!resp.ok) {
    throw new Error(
      redactSecrets(`Seedance poll HTTP ${resp.status}: ${rawText.slice(0, 260)}`, collectAllConfiguredSecrets(env))
    );
  }

  const json = JSON.parse(rawText) as Record<string, unknown>;
  const status = String(json.status ?? "running").toLowerCase();
  const contentObj = json.content as Record<string, unknown> | undefined;
  const videoUrl = typeof contentObj?.video_url === "string"
    ? contentObj.video_url
    : typeof json.video_url === "string"
      ? json.video_url
      : undefined;

  if (status === "succeeded" || status === "completed") {
    return {
      status: options.isDraft ? "AWAITING_UPSCALE_APPROVAL" : "COMPLETED",
      upstream_id: taskId,
      video_url: videoUrl,
      expires_at: new Date(Date.now() + 72 * 3_600_000).toISOString()
    };
  }
  if (status === "failed" || status === "cancelled") {
    const errObj = json.error as Record<string, unknown> | undefined;
    const msg = String(errObj?.message ?? json.error ?? "Seedance render failed.");
    const blocked = /safety|policy|blocked|censor/i.test(msg);
    return {
      status: blocked ? "CONTENT_BLOCKED" : "FAILED",
      upstream_id: taskId,
      block_reasons: blocked ? [msg] : undefined,
      error_message: msg
    };
  }

  return {
    status: options.isDraft ? "RENDERING_DRAFT" : "RENDERING_FINAL",
    upstream_id: taskId
  };
}
