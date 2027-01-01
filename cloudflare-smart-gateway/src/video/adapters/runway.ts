/**
 * Optional Runway Dev Aggregator Adapter (`RUNWAY_API_KEY`).
 * Unified fallback router supporting `Gen-4.5`, `seedance2_5`, `wan3`, `kling-4.0`.
 */

import { collectAllConfiguredSecrets, type GatewayEnv } from "../../providers.js";
import { redactSecrets } from "../../security.js";
import {
  buildUpstreamVideoHttpError,
  type AdapterPollResult,
  type AdapterSubmitParams,
  type AdapterSubmitResult
} from "./adapterTypes.js";

const DEFAULT_RUNWAY_BASE = "https://api.dev.runwayml.com/v1";
const RUNWAY_SUPPORTED_MODELS = new Set(["gen4.5", "gen4_turbo", "gen4_aleph"]);

function normalizeRunwayModelId(envOverride?: string, requested?: string): string {
  const raw = (envOverride?.trim() || requested?.trim() || "gen4.5").toLowerCase();
  if (raw === "gen-4.5" || raw === "gen4.5") return "gen4.5";
  if (raw === "gen4_turbo" || raw === "gen-4-turbo") return "gen4_turbo";
  if (raw === "gen4_aleph" || raw === "gen-4-aleph") return "gen4_aleph";
  return RUNWAY_SUPPORTED_MODELS.has(raw) ? raw : (envOverride?.trim() || requested?.trim() || "gen4.5");
}

function resolveRunwayRatio(aspectRatio: string): string {
  switch (aspectRatio) {
    case "9:16":
      return "720:1280";
    case "4:3":
      return "1104:832";
    case "1:1":
      return "960:960";
    case "3:4":
      return "832:1104";
    default:
      return "1280:720";
  }
}

function normalizeRunwayDuration(modelId: string, sec: number): number {
  const rounded = Math.round(sec);
  if (modelId === "gen4.5") {
    if (rounded <= 6) return 5;
    if (rounded <= 9) return 8;
    return 10;
  }
  return Math.max(4, Math.min(20, rounded));
}

export async function submitRunwayJob(
  env: GatewayEnv,
  params: AdapterSubmitParams,
  fetchImpl: typeof fetch = fetch
): Promise<AdapterSubmitResult> {
  const apiKey = env.RUNWAY_API_KEY?.trim();
  if (!apiKey) {
    throw new Error("RUNWAY_API_KEY is not configured on Cloudflare Worker.");
  }
  const baseUrl = (env.RUNWAY_BASE_URL?.trim() || DEFAULT_RUNWAY_BASE).replace(/\/+$/, "");
  const modelId = normalizeRunwayModelId(env.RUNWAY_MODEL_ID, params.modelId);
  const imageRef = params.references.find((r) => r.type === "image");

  const payload: Record<string, unknown> = {
    model: modelId,
    promptText: params.prompt,
    duration: normalizeRunwayDuration(modelId, params.durationSec),
    ratio: resolveRunwayRatio(params.aspectRatio)
  };
  if (imageRef?.uri || imageRef?.data_base64) {
    payload.promptImage = imageRef.uri ?? `data:${imageRef.mime_type || "image/jpeg"};base64,${imageRef.data_base64}`;
    if (typeof (params as { seed?: number }).seed === "number") {
      payload.seed = Math.max(0, Math.round((params as { seed?: number }).seed!));
    }
  }

  const endpoint = payload.promptImage ? "/image_to_video" : "/text_to_video";
  const resp = await fetchImpl(`${baseUrl}${endpoint}`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Authorization: `Bearer ${apiKey}`,
      "X-Runway-Version": "2024-11-06"
    },
    body: JSON.stringify(payload)
  });

  const rawText = await resp.text();
  if (!resp.ok) {
    throw buildUpstreamVideoHttpError(
      redactSecrets(`Runway HTTP ${resp.status}: ${rawText.slice(0, 260)}`, collectAllConfiguredSecrets(env)),
      "runway",
      modelId,
      resp.status,
      rawText
    );
  }
  const json = JSON.parse(rawText) as Record<string, unknown>;
  const taskId = String(json.id ?? "").trim();
  if (!taskId) {
    throw new Error("Runway API did not return a task id.");
  }

  return {
    upstream_id: taskId,
    model_id: modelId,
    status: "QUEUED",
    expires_at: new Date(Date.now() + 48 * 3_600_000).toISOString()
  };
}

export async function pollRunwayJob(
  env: GatewayEnv,
  taskId: string,
  options: { fetchImpl?: typeof fetch } = {}
): Promise<AdapterPollResult> {
  const apiKey = env.RUNWAY_API_KEY?.trim();
  if (!apiKey) {
    throw new Error("RUNWAY_API_KEY is not configured on Cloudflare Worker.");
  }
  const baseUrl = (env.RUNWAY_BASE_URL?.trim() || DEFAULT_RUNWAY_BASE).replace(/\/+$/, "");
  const fetchImpl = options.fetchImpl ?? fetch;

  const resp = await fetchImpl(`${baseUrl}/tasks/${encodeURIComponent(taskId)}`, {
    method: "GET",
    headers: {
      Accept: "application/json",
      Authorization: `Bearer ${apiKey}`,
      "X-Runway-Version": "2024-11-06"
    }
  });
  const rawText = await resp.text();
  if (!resp.ok) {
    throw new Error(
      redactSecrets(`Runway poll HTTP ${resp.status}: ${rawText.slice(0, 260)}`, collectAllConfiguredSecrets(env))
    );
  }
  const json = JSON.parse(rawText) as Record<string, unknown>;
  const status = String(json.status ?? "PENDING").toUpperCase();
  const output = Array.isArray(json.output) ? json.output.map(String) : [];

  if (status === "SUCCEEDED") {
    return {
      status: "COMPLETED",
      upstream_id: taskId,
      video_url: output[0],
      expires_at: new Date(Date.now() + 48 * 3_600_000).toISOString()
    };
  }
  if (status === "FAILED" || status === "CANCELED") {
    const msg = String(json.failure ?? json.error ?? "Runway task failed.");
    const blocked = /moderation|safety|blocked/i.test(msg);
    return {
      status: blocked ? "CONTENT_BLOCKED" : "FAILED",
      upstream_id: taskId,
      block_reasons: blocked ? [msg] : undefined,
      error_message: msg
    };
  }
  return { status: "RENDERING_FINAL", upstream_id: taskId };
}
