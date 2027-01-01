/**
 * Adapter F — Google Veo 3.1 (`VEO_API_KEY`).
 *
 * Models: `veo-3.1-generate-001` / `veo-3.1-fast-generate-001` / `veo-3.1-lite-generate-001`
 * Specs: 4/6/8s durations, 720p/1080p/4K, 24 FPS, 2-day (48h) retention, SynthID watermark.
 */

import { collectAllConfiguredSecrets, type GatewayEnv } from "../../providers.js";
import { redactSecrets } from "../../security.js";
import {
  buildUpstreamVideoHttpError,
  type AdapterPollResult,
  type AdapterSubmitParams,
  type AdapterSubmitResult
} from "./adapterTypes.js";

const DEFAULT_VEO_BASE = "https://generativelanguage.googleapis.com/v1beta";

function normalizeVeoDuration(sec: number): 4 | 6 | 8 {
  if (sec <= 5) return 4;
  if (sec <= 7) return 6;
  return 8;
}

export async function submitVeoJob(
  env: GatewayEnv,
  params: AdapterSubmitParams,
  fetchImpl: typeof fetch = fetch
): Promise<AdapterSubmitResult> {
  const apiKey = env.GEMINI_VEO_API_KEY?.trim() || env.VEO_API_KEY?.trim();
  if (!apiKey) {
    throw new Error("GEMINI_VEO_API_KEY (or VEO_API_KEY) is not configured on Cloudflare Worker.");
  }
  const baseUrl = (env.VEO_BASE_URL?.trim() || DEFAULT_VEO_BASE).replace(/\/+$/, "");
  const envOverride = env.VEO_MODEL_ID?.trim();
  const normalizedRequested =
    params.modelId === "veo-3.1-fast-generate-preview"
      ? "veo-3.1-fast-generate-001"
      : params.modelId === "veo-3.1-generate-preview"
        ? "veo-3.1-generate-001"
        : params.modelId;
  const modelId =
    envOverride ||
    (normalizedRequested === "veo-2.0-generate-001" ||
    normalizedRequested === "veo-3.1-fast-generate-001" ||
    normalizedRequested === "veo-3.1-lite-generate-001" ||
    normalizedRequested === "veo-3.1-generate-001"
      ? normalizedRequested
      : "veo-3.1-generate-001");

  const isVeo2 = modelId.startsWith("veo-2.0");
  const durationSeconds = normalizeVeoDuration(params.durationSec);
  const aspectRatio = params.aspectRatio === "9:16" || params.aspectRatio === "3:4" ? "9:16" : "16:9";
  const resolution =
    isVeo2 && params.resolution === "4k"
      ? "1080p"
      : params.resolution === "4k"
        ? "4k"
        : params.resolution === "1080p"
          ? "1080p"
          : "720p";

  const imgRefs = params.references.filter((r) => r.type === "image");
  const instance: Record<string, unknown> = { prompt: params.prompt };
  const firstFrame = imgRefs.find((r) => r.role === "first_frame") ?? imgRefs[0];
  const lastFrame = imgRefs.find((r) => r.role === "last_frame");
  if (firstFrame?.data_base64) {
    instance.image = {
      bytesBase64Encoded: firstFrame.data_base64,
      mimeType: firstFrame.mime_type || "image/png"
    };
  }
  if (lastFrame?.data_base64) {
    instance.lastFrame = {
      bytesBase64Encoded: lastFrame.data_base64,
      mimeType: lastFrame.mime_type || "image/png"
    };
  }

  const resp = await fetchImpl(`${baseUrl}/models/${encodeURIComponent(modelId)}:predictLongRunning`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "x-goog-api-key": apiKey
    },
    body: JSON.stringify({
      instances: [instance],
      parameters: {
        aspectRatio,
        durationSeconds,
        resolution,
        ...(isVeo2 ? {} : { generateAudio: params.includeAudio })
      }
    })
  });

  const rawText = await resp.text();
  if (!resp.ok) {
    throw buildUpstreamVideoHttpError(
      redactSecrets(`Veo 3.1 HTTP ${resp.status}: ${rawText.slice(0, 260)}`, collectAllConfiguredSecrets(env)),
      "veo",
      modelId,
      resp.status,
      rawText
    );
  }
  const json = JSON.parse(rawText) as Record<string, unknown>;
  const opName = String(json.name ?? json.id ?? "").trim();
  if (!opName) {
    throw new Error("Veo 3.1 did not return an operation name.");
  }

  return {
    upstream_id: opName,
    model_id: modelId,
    status: "QUEUED",
    expires_at: new Date(Date.now() + 48 * 3_600_000).toISOString(),
    metadata: { synthid_watermark: true, retention_hours: 48, fps: 24 }
  };
}

export async function pollVeoJob(
  env: GatewayEnv,
  operationName: string,
  options: { fetchImpl?: typeof fetch } = {}
): Promise<AdapterPollResult> {
  const apiKey = env.GEMINI_VEO_API_KEY?.trim() || env.VEO_API_KEY?.trim();
  if (!apiKey) {
    throw new Error("GEMINI_VEO_API_KEY (or VEO_API_KEY) is not configured on Cloudflare Worker.");
  }
  const baseUrl = (env.VEO_BASE_URL?.trim() || DEFAULT_VEO_BASE).replace(/\/+$/, "");
  const fetchImpl = options.fetchImpl ?? fetch;

  const normalizedPath = operationName.startsWith("operations/") || operationName.includes("/operations/")
    ? operationName.replace(/^\/+/, "")
    : `operations/${encodeURIComponent(operationName)}`;

  const resp = await fetchImpl(`${baseUrl}/${normalizedPath}`, {
    method: "GET",
    headers: {
      Accept: "application/json",
      "x-goog-api-key": apiKey
    }
  });
  const rawText = await resp.text();
  if (!resp.ok) {
    throw new Error(
      redactSecrets(`Veo 3.1 poll HTTP ${resp.status}: ${rawText.slice(0, 260)}`, collectAllConfiguredSecrets(env))
    );
  }

  const json = JSON.parse(rawText) as Record<string, unknown>;
  if (json.error) {
    const errObj = json.error as Record<string, unknown>;
    const msg = String(errObj.message ?? "Veo 3.1 generation failed.");
    const blocked = /safety|rai|policy|blocked/i.test(msg);
    return {
      status: blocked ? "CONTENT_BLOCKED" : "FAILED",
      upstream_id: operationName,
      block_reasons: blocked ? [msg] : undefined,
      error_message: msg
    };
  }
  if (json.done === true) {
    const responseObj = json.response as Record<string, unknown> | undefined;
    const genResp = responseObj?.generateVideoResponse as Record<string, unknown> | undefined;
    const samples = Array.isArray(genResp?.generatedSamples)
      ? (genResp!.generatedSamples as Array<Record<string, unknown>>)
      : [];
    const videoObj = samples[0]?.video as Record<string, unknown> | undefined;
    const uri = typeof videoObj?.uri === "string" ? videoObj.uri : undefined;
    return {
      status: "COMPLETED",
      upstream_id: operationName,
      video_url: uri,
      expires_at: new Date(Date.now() + 48 * 3_600_000).toISOString()
    };
  }
  return { status: "RENDERING_FINAL", upstream_id: operationName };
}
