/**
 * Adapter A — Google Gemini Omni 1.2 Flash (`gemini-omni-1.2-flash`).
 *
 * CRITICAL CONTRACT RULES:
 *  - Uses Interactions API (`POST /v1beta/interactions`), NEVER `generateContent`.
 *  - Rejects deprecated `gemini-omni-1.1-flash`.
 *  - Supports 3-15s whole-second output (`"3s"`..`"15s"`), `360p`/`720p`/`1080p`/`4k` at 24 FPS.
 *  - Hard validation: First+Last frame interpolation requires `duration <= 10s`.
 *  - Up to 6 reference images (max 10 images per prompt).
 *  - Natural language ONLY: strips any `<FIRST_FRAME>` / `<IMAGE_REF_*>` control tags.
 *  - Captures URI from initial/SSE response using `delivery: "uri"`.
 *  - Conversational stateful editing passes `previous_interaction_id` directly.
 */

import { collectAllConfiguredSecrets, type GatewayEnv } from "../../providers.js";
import { redactSecrets } from "../../security.js";
import { sanitizeNaturalLanguagePrompt } from "../directorBrain.js";
import type { ReferenceMediaInput, VideoAspectRatio, VideoResolutionTier } from "../types.js";
import {
  buildUpstreamVideoHttpError,
  type AdapterPollResult,
  type AdapterSubmitParams,
  type AdapterSubmitResult
} from "./adapterTypes.js";

export const GEMINI_OMNI_MODEL_ID = "gemini-omni-1.2-flash";
export const GEMINI_V1BETA_INTERACTIONS_BASE = "https://generativelanguage.googleapis.com/v1beta";

function normalizeOmniResolution(res: VideoResolutionTier): "360p" | "720p" | "1080p" | "4k" {
  switch (res) {
    case "360p":
    case "480p":
      return "360p";
    case "1080p":
      return "1080p";
    case "4k":
      return "4k";
    default:
      return "720p";
  }
}

function normalizeOmniAspect(aspect: VideoAspectRatio): "16:9" | "9:16" {
  return aspect === "9:16" || aspect === "3:4" ? "9:16" : "16:9";
}

function extractOmniVideoUriOrInline(json: Record<string, unknown>): {
  videoUrl?: string;
  blockReasons?: string[];
} {
  const steps = Array.isArray(json.steps) ? (json.steps as Array<Record<string, unknown>>) : [];
  for (const step of steps) {
    if (String(step.type ?? "").toLowerCase() !== "model_output") continue;
    const content = Array.isArray(step.content) ? (step.content as Array<Record<string, unknown>>) : [];
    for (const part of content) {
      if (String(part.type ?? "").toLowerCase() !== "video") continue;
      const uri = typeof part.uri === "string" ? part.uri.trim() : "";
      if (uri) return { videoUrl: uri };
      const data = typeof part.data === "string" ? part.data.trim() : "";
      const mime = typeof part.mime_type === "string" ? part.mime_type : "video/mp4";
      if (data) return { videoUrl: `data:${mime};base64,${data}` };
    }
  }
  const outputs = Array.isArray(json.outputs) ? (json.outputs as Array<Record<string, unknown>>) : [];
  for (const out of outputs) {
    const uri = typeof out.uri === "string" ? out.uri.trim() : "";
    if (uri) return { videoUrl: uri };
  }
  const safetyReasons = Array.isArray(json.safety_block_reasons)
    ? json.safety_block_reasons.map(String)
    : undefined;
  return { blockReasons: safetyReasons };
}

export function buildGeminiOmniPayload(params: AdapterSubmitParams): Record<string, unknown> {
  if (params.modelId && params.modelId.trim() === "gemini-omni-1.1-flash") {
    throw new Error("Deprecated model gemini-omni-1.1-flash is forbidden. Use gemini-omni-1.2-flash.");
  }

  const imageRefs = params.references.filter((r: ReferenceMediaInput) => r.type === "image");
  const hasFirstFrame = imageRefs.some((r) => r.role === "first_frame");
  const hasLastFrame = imageRefs.some((r) => r.role === "last_frame");

  if (imageRefs.length > 6) {
    throw new Error("Gemini Omni 1.2 Flash accepts at most 6 reference images (max 10 images per prompt).");
  }
  if (hasFirstFrame && hasLastFrame && params.durationSec > 10) {
    throw new Error(
      `Gemini Omni 1.2 Flash first+last frame interpolation strictly requires duration <= 10s (received ${params.durationSec}s).`
    );
  }

  const isExtension = Boolean(params.previousInteractionId?.trim());
  const clampedDuration = isExtension
    ? Math.max(3, Math.min(10, Math.round(params.durationSec)))
    : Math.max(3, Math.min(15, Math.round(params.durationSec)));

  const cleanPrompt = sanitizeNaturalLanguagePrompt(params.prompt);
  const resTier = params.isDraft ? "360p" : normalizeOmniResolution(params.resolution);
  const aspectRatio = normalizeOmniAspect(params.aspectRatio);

  let input: unknown = cleanPrompt;
  if (imageRefs.length > 0) {
    const items: Array<Record<string, unknown>> = [{ type: "text", text: cleanPrompt }];
    for (const ref of imageRefs) {
      if (ref.uri) {
        items.push({
          type: "image",
          uri: ref.uri,
          mime_type: ref.mime_type || "image/jpeg"
        });
      } else if (ref.data_base64) {
        items.push({
          type: "image",
          data: ref.data_base64,
          mime_type: ref.mime_type || "image/jpeg"
        });
      }
    }
    input = items;
  }

  const resolvedModelId = params.modelId?.trim() || GEMINI_OMNI_MODEL_ID;
  const payload: Record<string, unknown> = {
    model: resolvedModelId,
    input,
    background: true,
    response_format: {
      type: "video",
      aspect_ratio: aspectRatio,
      resolution: resTier,
      duration: `${clampedDuration}s`,
      delivery: "uri"
    }
  };

  if (params.previousInteractionId?.trim()) {
    payload.previous_interaction_id = params.previousInteractionId.trim();
  }

  return payload;
}

export async function submitGeminiOmniJob(
  env: GatewayEnv,
  params: AdapterSubmitParams,
  fetchImpl: typeof fetch = fetch
): Promise<AdapterSubmitResult> {
  const apiKey = env.GEMINI_OMNI_API_KEY?.trim();
  if (!apiKey) {
    throw new Error("GEMINI_OMNI_API_KEY is not configured on Cloudflare Worker.");
  }

  const resolvedModelId = env.GEMINI_OMNI_MODEL_ID?.trim() || GEMINI_OMNI_MODEL_ID;
  const payload = buildGeminiOmniPayload({ ...params, modelId: env.GEMINI_OMNI_MODEL_ID?.trim() || params.modelId });
  const resp = await fetchImpl(`${GEMINI_V1BETA_INTERACTIONS_BASE}/interactions`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "x-goog-api-key": apiKey
    },
    body: JSON.stringify(payload)
  });

  const rawText = await resp.text();
  if (!resp.ok) {
    throw buildUpstreamVideoHttpError(
      redactSecrets(`Gemini Omni HTTP ${resp.status}: ${rawText.slice(0, 260)}`, collectAllConfiguredSecrets(env)),
      "gemini_omni",
      resolvedModelId,
      resp.status,
      rawText
    );
  }

  const json = JSON.parse(rawText) as Record<string, unknown>;
  const interactionId = String(json.id ?? String(json.name ?? "").split("/").pop() ?? "").trim();
  if (!interactionId) {
    throw new Error("Gemini Omni Interactions API did not return an interaction id.");
  }

  const extracted = extractOmniVideoUriOrInline(json);
  const rawStatus = String(json.status ?? "in_progress").toLowerCase();
  const status =
    extracted.videoUrl && (rawStatus === "completed" || rawStatus === "succeeded")
      ? "COMPLETED"
      : params.isDraft
        ? "RENDERING_DRAFT"
        : "RENDERING_FINAL";

  return {
    upstream_id: interactionId,
    model_id: resolvedModelId,
    status,
    interaction_id: interactionId,
    video_url: extracted.videoUrl,
    expires_at: new Date(Date.now() + 48 * 3_600_000).toISOString(),
    metadata: {
      resolution: params.isDraft ? "360p" : normalizeOmniResolution(params.resolution),
      delivery: "uri"
    }
  };
}

export async function pollGeminiOmniJob(
  env: GatewayEnv,
  interactionId: string,
  options: { isDraft?: boolean; fetchImpl?: typeof fetch } = {}
): Promise<AdapterPollResult> {
  const apiKey = env.GEMINI_OMNI_API_KEY?.trim();
  if (!apiKey) {
    throw new Error("GEMINI_OMNI_API_KEY is not configured on Cloudflare Worker.");
  }
  const fetchImpl = options.fetchImpl ?? fetch;
  const resp = await fetchImpl(
    `${GEMINI_V1BETA_INTERACTIONS_BASE}/interactions/${encodeURIComponent(interactionId)}`,
    {
      method: "GET",
      headers: {
        Accept: "application/json",
        "x-goog-api-key": apiKey
      }
    }
  );
  const rawText = await resp.text();
  if (!resp.ok) {
    throw new Error(
      redactSecrets(`Gemini Omni poll HTTP ${resp.status}: ${rawText.slice(0, 260)}`, collectAllConfiguredSecrets(env))
    );
  }
  const json = JSON.parse(rawText) as Record<string, unknown>;
  const rawStatus = String(json.status ?? "in_progress").toLowerCase();
  const extracted = extractOmniVideoUriOrInline(json);

  if (rawStatus === "completed" || rawStatus === "succeeded") {
    return {
      status: options.isDraft ? "AWAITING_UPSCALE_APPROVAL" : "COMPLETED",
      upstream_id: interactionId,
      interaction_id: interactionId,
      video_url: extracted.videoUrl,
      expires_at: new Date(Date.now() + 48 * 3_600_000).toISOString()
    };
  }
  if (rawStatus === "failed" || rawStatus === "error" || rawStatus === "cancelled") {
    const errObj = json.error as Record<string, unknown> | undefined;
    const msg = String(errObj?.message ?? json.error ?? "Gemini Omni render failed.");
    const isBlocked = /safety|policy|blocked|prohibit/i.test(msg) || Boolean(extracted.blockReasons?.length);
    return {
      status: isBlocked ? "CONTENT_BLOCKED" : "FAILED",
      upstream_id: interactionId,
      interaction_id: interactionId,
      block_reasons: extracted.blockReasons ?? (isBlocked ? [msg] : undefined),
      error_message: msg
    };
  }

  return {
    status: options.isDraft ? "RENDERING_DRAFT" : "RENDERING_FINAL",
    upstream_id: interactionId,
    interaction_id: interactionId
  };
}
