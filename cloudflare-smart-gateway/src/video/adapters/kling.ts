/**
 * Adapter B — Kling 4.5 Preview & Kling 4.0 Omni (`KLING_API_KEY`).
 *
 * Endpoints:
 *  - POST /text-to-video/kling-4.5-preview
 *  - POST /image-to-video/kling-4.5-preview
 *  - POST /draft-to-video/kling-4.5-preview
 *  - POST /omni-video/kling-4.0 (4K HDR / up to 10 keyframes & ref images)
 * Mandatory 2-Step Draft-to-Final Flow:
 *  - Draft renders at `480p`, extracts `data[].outputs[].id` as `draft_id`,
 *    and calls `/draft-to-video/kling-4.5-preview` ONLY after explicit user promotion approval.
 */

import { collectAllConfiguredSecrets, type GatewayEnv } from "../../providers.js";
import { redactSecrets } from "../../security.js";
import {
  buildUpstreamVideoHttpError,
  type AdapterPollResult,
  type AdapterSubmitParams,
  type AdapterSubmitResult
} from "./adapterTypes.js";

const DEFAULT_KLING_BASE = "https://api.klingai.com/v1";

export async function submitKlingJob(
  env: GatewayEnv,
  params: AdapterSubmitParams,
  fetchImpl: typeof fetch = fetch
): Promise<AdapterSubmitResult> {
  const apiKey = env.KLING_API_KEY?.trim();
  if (!apiKey) {
    throw new Error("KLING_API_KEY is not configured on Cloudflare Worker.");
  }
  const baseUrl = (env.KLING_BASE_URL?.trim() || DEFAULT_KLING_BASE).replace(/\/+$/, "");
  const imageRefs = params.references.filter((r) => r.type === "image");
  const videoRefs = params.references.filter((r) => r.type === "video");
  const useKling3Omni = params.modelId === "kling-3.0-omni";
  const useKling40 =
    !useKling3Omni &&
    (params.modelId === "kling-4.0" ||
      params.resolution === "4k" ||
      imageRefs.length > 2 ||
      videoRefs.length > 0);

  const envOverride = env.KLING_MODEL_ID?.trim();
  const modelId =
    envOverride || (useKling3Omni ? "kling-3.0-omni" : useKling40 ? "kling-4.0" : "kling-4.5-preview");
  const path = envOverride
    ? imageRefs.length > 0
      ? `/image-to-video/${encodeURIComponent(envOverride)}`
      : `/text-to-video/${encodeURIComponent(envOverride)}`
    : useKling3Omni
      ? "/omni-video/kling-3.0-omni"
      : useKling40
        ? "/omni-video/kling-4.0"
        : imageRefs.length > 0
          ? "/image-to-video/kling-4.5-preview"
          : "/text-to-video/kling-4.5-preview";

  const clampedDur = Math.max(3, Math.min(45, Math.round(params.durationSec)));
  const resolvedRes = params.isDraft ? "480p" : params.resolution === "360p" ? "480p" : params.resolution;

  const payload: Record<string, unknown> = {
    model: modelId,
    prompt: params.prompt.slice(0, 52_000),
    duration: clampedDur,
    aspect_ratio: params.aspectRatio,
    settings: {
      resolution: resolvedRes,
      audio: params.includeAudio
    }
  };
  if (imageRefs.length > 0) {
    payload.reference_images = imageRefs.slice(0, 10).map((r) => r.uri ?? (r.data_base64 ? `data:${r.mime_type || "image/jpeg"};base64,${r.data_base64}` : ""));
  }
  if (videoRefs.length > 0) {
    payload.reference_videos = videoRefs.slice(0, 5).map((r) => r.uri).filter(Boolean);
  }

  const resp = await fetchImpl(`${baseUrl}${path}`, {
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
      redactSecrets(`Kling HTTP ${resp.status}: ${rawText.slice(0, 260)}`, collectAllConfiguredSecrets(env)),
      "kling",
      modelId,
      resp.status,
      rawText
    );
  }

  const json = JSON.parse(rawText) as Record<string, unknown>;
  const dataObj = (Array.isArray(json.data) ? json.data[0] : json.data) as Record<string, unknown> | undefined;
  const outputsArr = Array.isArray(dataObj?.outputs) ? (dataObj!.outputs as Array<Record<string, unknown>>) : [];
  const draftId = params.isDraft && outputsArr[0]?.id ? String(outputsArr[0].id) : undefined;
  const taskId = String(json.task_id ?? dataObj?.task_id ?? json.id ?? draftId ?? "").trim();

  if (!taskId) {
    throw new Error("Kling API did not return a task_id or output id.");
  }

  return {
    upstream_id: taskId,
    model_id: modelId,
    status: params.isDraft ? "RENDERING_DRAFT" : "RENDERING_FINAL",
    draft_id: draftId,
    video_url: outputsArr[0]?.url ? String(outputsArr[0].url) : undefined,
    expires_at: new Date(Date.now() + 168 * 3_600_000).toISOString()
  };
}

export async function promoteKlingDraftToFinal(
  env: GatewayEnv,
  draftId: string,
  targetResolution: "720p" | "1080p" = "1080p",
  fetchImpl: typeof fetch = fetch
): Promise<AdapterSubmitResult> {
  const apiKey = env.KLING_API_KEY?.trim();
  if (!apiKey) {
    throw new Error("KLING_API_KEY is not configured on Cloudflare Worker.");
  }
  const baseUrl = (env.KLING_BASE_URL?.trim() || DEFAULT_KLING_BASE).replace(/\/+$/, "");

  const resp = await fetchImpl(`${baseUrl}/draft-to-video/kling-4.5-preview`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Authorization: `Bearer ${apiKey}`
    },
    body: JSON.stringify({
      draft_id: draftId,
      settings: { resolution: targetResolution }
    })
  });

  const rawText = await resp.text();
  if (!resp.ok) {
    throw new Error(
      redactSecrets(`Kling draft-to-video HTTP ${resp.status}: ${rawText.slice(0, 260)}`, collectAllConfiguredSecrets(env))
    );
  }
  const json = JSON.parse(rawText) as Record<string, unknown>;
  const dataObj = (Array.isArray(json.data) ? json.data[0] : json.data) as Record<string, unknown> | undefined;
  const taskId = String(json.task_id ?? dataObj?.task_id ?? json.id ?? "").trim();
  if (!taskId) {
    throw new Error("Kling draft-to-video did not return a task_id.");
  }

  return {
    upstream_id: taskId,
    model_id: "kling-4.5-preview",
    status: "RENDERING_FINAL",
    draft_id: draftId,
    expires_at: new Date(Date.now() + 168 * 3_600_000).toISOString()
  };
}

export async function pollKlingJob(
  env: GatewayEnv,
  upstreamId: string,
  options: { isDraft?: boolean; fetchImpl?: typeof fetch } = {}
): Promise<AdapterPollResult> {
  const apiKey = env.KLING_API_KEY?.trim();
  if (!apiKey) {
    throw new Error("KLING_API_KEY is not configured on Cloudflare Worker.");
  }
  const baseUrl = (env.KLING_BASE_URL?.trim() || DEFAULT_KLING_BASE).replace(/\/+$/, "");
  const fetchImpl = options.fetchImpl ?? fetch;

  const resp = await fetchImpl(`${baseUrl}/videos/tasks/${encodeURIComponent(upstreamId)}`, {
    method: "GET",
    headers: {
      Accept: "application/json",
      Authorization: `Bearer ${apiKey}`
    }
  });

  const rawText = await resp.text();
  if (!resp.ok) {
    throw new Error(
      redactSecrets(`Kling poll HTTP ${resp.status}: ${rawText.slice(0, 260)}`, collectAllConfiguredSecrets(env))
    );
  }

  const json = JSON.parse(rawText) as Record<string, unknown>;
  const dataArr = Array.isArray(json.data) ? (json.data as Array<Record<string, unknown>>) : json.data ? [json.data as Record<string, unknown>] : [];
  const firstData = dataArr[0] ?? json;
  const outputs = Array.isArray(firstData.outputs) ? (firstData.outputs as Array<Record<string, unknown>>) : [];
  const firstOut = outputs[0];

  const statusLower = String(firstData.status ?? json.status ?? "processing").toLowerCase();
  const outputId = firstOut?.id ? String(firstOut.id) : undefined;
  const videoUrl = firstOut?.url ? String(firstOut.url) : typeof firstData.video_url === "string" ? firstData.video_url : undefined;

  if (statusLower === "completed" || statusLower === "succeed" || statusLower === "succeeded") {
    return {
      status: options.isDraft ? "AWAITING_UPSCALE_APPROVAL" : "COMPLETED",
      upstream_id: upstreamId,
      draft_id: options.isDraft ? outputId ?? upstreamId : undefined,
      video_url: videoUrl,
      expires_at: new Date(Date.now() + 168 * 3_600_000).toISOString()
    };
  }
  if (statusLower === "failed" || statusLower === "rejected" || statusLower === "error") {
    const msg = String(firstData.message ?? json.message ?? "Kling generation failed.");
    const isBlocked = /safety|moderat|nsfw|blocked/i.test(msg);
    return {
      status: isBlocked ? "CONTENT_BLOCKED" : "FAILED",
      upstream_id: upstreamId,
      block_reasons: isBlocked ? [msg] : undefined,
      error_message: msg
    };
  }

  return {
    status: options.isDraft ? "RENDERING_DRAFT" : "RENDERING_FINAL",
    upstream_id: upstreamId,
    draft_id: options.isDraft ? outputId : undefined
  };
}
