/**
 * Adapter E — Alibaba Wan 3.0 (`DASHSCOPE_API_KEY` + `DASHSCOPE_REGION`).
 *
 * Contract Rules:
 *  - Requires `X-DashScope-Async: enable` and strict region-matched endpoint.
 *  - Up to 30s at 30 FPS (1080p default), native `audio: true/false`, `prompt_extend`, `seed`.
 *  - Signed video URLs expire in 24 hours — emits explicit expiry timestamp for immediate Android download.
 */

import { collectAllConfiguredSecrets, type GatewayEnv } from "../../providers.js";
import { redactSecrets } from "../../security.js";
import {
  buildUpstreamVideoHttpError,
  type AdapterPollResult,
  type AdapterSubmitParams,
  type AdapterSubmitResult
} from "./adapterTypes.js";

export function resolveDashScopeBaseUrl(regionRaw: string | undefined): string {
  const region = (regionRaw ?? "intl").trim().toLowerCase();
  switch (region) {
    case "cn":
    case "cn-beijing":
    case "beijing":
      return "https://dashscope.aliyuncs.com/api/v1";
    case "us":
    case "us-east":
    case "virginia":
      return "https://dashscope-us.aliyuncs.com/api/v1";
    case "intl":
    case "ap-southeast-1":
    case "singapore":
    default:
      return "https://dashscope-intl.aliyuncs.com/api/v1";
  }
}

export async function submitWanJob(
  env: GatewayEnv,
  params: AdapterSubmitParams,
  fetchImpl: typeof fetch = fetch
): Promise<AdapterSubmitResult> {
  const apiKey = env.DASHSCOPE_API_KEY?.trim();
  if (!apiKey) {
    throw new Error("DASHSCOPE_API_KEY is not configured on Cloudflare Worker.");
  }
  const baseUrl = resolveDashScopeBaseUrl(env.DASHSCOPE_REGION);
  const durationSec = Math.max(4, Math.min(30, Math.round(params.durationSec)));
  const resolution = params.resolution === "720p" ? "720P" : "1080P";

  const firstFrame = params.references.find((r) => r.type === "image");
  const input: Record<string, unknown> = { prompt: params.prompt };
  if (firstFrame) {
    input.img_url = firstFrame.uri ?? (firstFrame.data_base64 ? `data:${firstFrame.mime_type || "image/jpeg"};base64,${firstFrame.data_base64}` : undefined);
  }

  const parameters: Record<string, unknown> = {
    resolution,
    duration: durationSec,
    fps: 30,
    audio: params.includeAudio,
    prompt_extend: params.promptExtend ?? true
  };
  if (typeof params.seed === "number" && Number.isFinite(params.seed)) {
    parameters.seed = Math.floor(params.seed);
  }

  const modelId = env.WAN_MODEL_ID?.trim() || "wan-3.0";
  const resp = await fetchImpl(`${baseUrl}/services/aigc/video-generation/video-synthesis`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Authorization: `Bearer ${apiKey}`,
      "X-DashScope-Async": "enable"
    },
    body: JSON.stringify({
      model: modelId,
      input,
      parameters
    })
  });

  const rawText = await resp.text();
  if (!resp.ok) {
    throw buildUpstreamVideoHttpError(
      redactSecrets(`Wan 3.0 HTTP ${resp.status}: ${rawText.slice(0, 260)}`, collectAllConfiguredSecrets(env)),
      "wan",
      modelId,
      resp.status,
      rawText
    );
  }

  const json = JSON.parse(rawText) as Record<string, unknown>;
  const output = json.output as Record<string, unknown> | undefined;
  const taskId = String(output?.task_id ?? json.task_id ?? "").trim();
  if (!taskId) {
    throw new Error("Alibaba Wan 3.0 did not return output.task_id.");
  }

  return {
    upstream_id: taskId,
    model_id: modelId,
    status: "QUEUED",
    expires_at: new Date(Date.now() + 24 * 3_600_000).toISOString(),
    metadata: { region: env.DASHSCOPE_REGION || "intl", fps: 30, retention_hours: 24 }
  };
}

export async function pollWanJob(
  env: GatewayEnv,
  taskId: string,
  options: { fetchImpl?: typeof fetch } = {}
): Promise<AdapterPollResult> {
  const apiKey = env.DASHSCOPE_API_KEY?.trim();
  if (!apiKey) {
    throw new Error("DASHSCOPE_API_KEY is not configured on Cloudflare Worker.");
  }
  const baseUrl = resolveDashScopeBaseUrl(env.DASHSCOPE_REGION);
  const fetchImpl = options.fetchImpl ?? fetch;

  const resp = await fetchImpl(`${baseUrl}/tasks/${encodeURIComponent(taskId)}`, {
    method: "GET",
    headers: {
      Accept: "application/json",
      Authorization: `Bearer ${apiKey}`
    }
  });

  const rawText = await resp.text();
  if (!resp.ok) {
    throw new Error(
      redactSecrets(`Wan 3.0 poll HTTP ${resp.status}: ${rawText.slice(0, 260)}`, collectAllConfiguredSecrets(env))
    );
  }

  const json = JSON.parse(rawText) as Record<string, unknown>;
  const output = (json.output as Record<string, unknown> | undefined) ?? json;
  const taskStatus = String(output.task_status ?? "PENDING").toUpperCase();
  const videoUrl = typeof output.video_url === "string" ? output.video_url : undefined;

  if (taskStatus === "SUCCEEDED") {
    return {
      status: "COMPLETED",
      upstream_id: taskId,
      video_url: videoUrl,
      expires_at: new Date(Date.now() + 24 * 3_600_000).toISOString()
    };
  }
  if (taskStatus === "FAILED" || taskStatus === "CANCELED" || taskStatus === "UNKNOWN") {
    const msg = String(output.message ?? json.message ?? "Wan 3.0 generation failed.");
    const blocked = /safety|sensitive|prohibited|blocked/i.test(msg);
    return {
      status: blocked ? "CONTENT_BLOCKED" : "FAILED",
      upstream_id: taskId,
      block_reasons: blocked ? [msg] : undefined,
      error_message: msg
    };
  }
  if (taskStatus === "RUNNING") {
    return { status: "RENDERING_FINAL", upstream_id: taskId };
  }
  return { status: "QUEUED", upstream_id: taskId };
}
