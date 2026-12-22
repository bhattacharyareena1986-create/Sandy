/**
 * Cloudflare Workers AI Free Multimodal handlers ($0.00 / 10,000 daily Neurons).
 *  - LUMINA APEX-X : `@cf/black-forest-labs/flux-1-schnell` -> `flux-2-klein-4b` -> `@cf/leonardo/phoenix-1.0`
 *  - CHRONOS APEX-V: `@cf/myshell-ai/melotts` free TTS boost
 */

import type { GatewayEnv } from "./providers.js";
import { jsonResponse } from "./security.js";

export interface ImageGenerationRequestBody {
  prompt?: string;
  model?: string;
  width?: number;
  height?: number;
  steps?: number;
  negative_prompt?: string;
  image?: string;
}

export interface SpeechRequestBody {
  input?: string;
  text?: string;
  lang?: string;
  language?: string;
}

const IMAGE_MODEL_CHAIN = [
  "@cf/black-forest-labs/flux-1-schnell",
  "@cf/black-forest-labs/flux-2-klein-4b",
  "@cf/leonardo/phoenix-1.0"
] as const;

const TTS_MODEL = "@cf/myshell-ai/melotts";

function toBase64(data: unknown): string | null {
  if (typeof data === "string" && data.trim().length > 0) {
    return data.trim();
  }
  if (data && typeof data === "object") {
    const obj = data as { image?: unknown; audio?: unknown };
    if (typeof obj.image === "string" && obj.image.trim().length > 0) return obj.image.trim();
    if (typeof obj.audio === "string" && obj.audio.trim().length > 0) return obj.audio.trim();
  }
  if (data instanceof Uint8Array || data instanceof ArrayBuffer) {
    const bytes = data instanceof Uint8Array ? data : new Uint8Array(data);
    let binary = "";
    const chunk = 0x8000;
    for (let i = 0; i < bytes.byteLength; i += chunk) {
      binary += String.fromCharCode(...bytes.subarray(i, i + chunk));
    }
    return btoa(binary);
  }
  return null;
}

export async function handleImageGeneration(
  body: ImageGenerationRequestBody,
  env: GatewayEnv
): Promise<Response> {
  const prompt = (body.prompt ?? "").trim();
  if (!prompt) {
    return jsonResponse(
      { error: { message: "prompt is required.", type: "invalid_request_error" } },
      400
    );
  }

  const aiBinding = env.AI;
  if (!aiBinding || typeof aiBinding.run !== "function") {
    return jsonResponse(
      {
        error: {
          message: "Workers AI binding 'AI' is not configured. Add [ai] binding = \"AI\" in wrangler.toml.",
          type: "configuration_error"
        }
      },
      503
    );
  }

  const safeSteps =
    typeof body.steps === "number" && Number.isFinite(body.steps)
      ? Math.max(4, Math.min(Math.floor(body.steps), 8))
      : 4;
  const requestedWidth =
    typeof body.width === "number" && Number.isFinite(body.width)
      ? Math.max(256, Math.min(Math.floor(body.width), 1280))
      : 1024;
  const requestedHeight =
    typeof body.height === "number" && Number.isFinite(body.height)
      ? Math.max(256, Math.min(Math.floor(body.height), 1280))
      : 1024;
  const negativePrompt = (body.negative_prompt ?? "").trim();
  const refImageB64 = (body.image ?? "").trim();
  const preferred = (body.model ?? "").trim();

  const ordered = refImageB64
    ? [preferred, "@cf/black-forest-labs/flux-2-klein-4b", ...IMAGE_MODEL_CHAIN]
    : [preferred, ...IMAGE_MODEL_CHAIN];
  const candidates = ordered
    .filter((m) => m && m.startsWith("@cf/"))
    .filter((m, idx, arr) => arr.indexOf(m) === idx);

  let lastError = "Image generation failed.";
  for (const model of candidates) {
    try {
      const inputs: Record<string, unknown> = {
        prompt,
        width: requestedWidth,
        height: requestedHeight
      };
      if (model.includes("flux-1-schnell") || model.includes("flux-2")) {
        inputs.num_steps = safeSteps;
      } else {
        inputs.num_steps = Math.min(safeSteps * 3, 25);
        if (negativePrompt) inputs.negative_prompt = negativePrompt;
      }
      if (refImageB64 && model.includes("flux-2")) {
        inputs.image = refImageB64;
      }
      const result = await aiBinding.run(model, inputs);
      const b64 = toBase64(result);
      if (b64) {
        return jsonResponse({
          created: Math.floor(Date.now() / 1000),
          engine: "LUMINA APEX-X",
          backend_model: model,
          model_used: model,
          free_tier: true,
          data: [{ b64_json: b64 }]
        });
      }
      lastError = `Model ${model} returned an empty image payload.`;
    } catch (err) {
      lastError = err instanceof Error ? err.message : String(err);
    }
  }

  return jsonResponse(
    { error: { message: lastError.slice(0, 400), type: "image_generation_error" } },
    502
  );
}

export async function handleSpeechSynthesis(
  body: SpeechRequestBody,
  env: GatewayEnv
): Promise<Response> {
  const text = (body.input ?? body.text ?? "").trim();
  if (!text) {
    return jsonResponse(
      { error: { message: "input text is required.", type: "invalid_request_error" } },
      400
    );
  }

  const aiBinding = env.AI;
  if (!aiBinding || typeof aiBinding.run !== "function") {
    return jsonResponse(
      { error: { message: "Workers AI binding 'AI' is not configured.", type: "configuration_error" } },
      503
    );
  }

  const langRaw = (body.lang ?? body.language ?? "EN").toUpperCase();
  const allowedLang = ["EN", "ES", "FR", "ZH", "JP", "KR"].includes(langRaw) ? langRaw : "EN";

  try {
    const result = await aiBinding.run(TTS_MODEL, {
      prompt: text.slice(0, 600),
      lang: allowedLang
    });
    const b64 = toBase64(result);
    if (!b64) {
      return jsonResponse({ error: { message: "TTS returned empty audio payload." } }, 502);
    }
    return jsonResponse({
      created: Math.floor(Date.now() / 1000),
      engine: "CHRONOS APEX-V",
      backend_model: TTS_MODEL,
      audio_b64: b64,
      format: "mp3"
    });
  } catch (err) {
    const msg = err instanceof Error ? err.message : String(err);
    return jsonResponse({ error: { message: msg.slice(0, 400), type: "tts_error" } }, 502);
  }
}
