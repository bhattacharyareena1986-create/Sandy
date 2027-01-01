/**
 * Foley SFX & BGM Generation Adapter (`VID-03`).
 * Routes optional Hugging Face Inference audio synthesis (HunyuanVideo-Foley / MMAudio / ACE-Step)
 * when HF_TOKEN is configured, gracefully signaling `offline_pcm_dsp_fallback` when unconfigured or sleeping
 * so the Android ChronosAudioMixer renders 100% locally at 48kHz Stereo 16-bit PCM (-14 LUFS).
 */

import { collectAllConfiguredSecrets, type GatewayEnv } from "../providers.js";
import { jsonResponse, redactSecrets } from "../security.js";

export const HF_FOLEY_MODEL = "tencent/HunyuanVideo-Foley";
export const HF_MMAUDIO_MODEL = "hkchengrex/MMAudio";
export const HF_BGM_ACESTEP_MODEL = "ACE-Step/ACE-Step-v1-3.5B";

export interface SfxGenerateRequestBody {
  mode?: "foley" | "bgm";
  prompt?: string;
  duration_sec?: number;
  bpm?: number;
  mood?: string;
}

function bytesToBase64(bytes: Uint8Array): string {
  let bin = "";
  const chunk = 0x8000;
  for (let i = 0; i < bytes.byteLength; i += chunk) {
    bin += String.fromCharCode(...bytes.subarray(i, i + chunk));
  }
  return btoa(bin);
}

export async function handlePostAudioSfx(
  body: SfxGenerateRequestBody,
  env: GatewayEnv,
  authHeaders: Record<string, string>,
  fetchImpl: typeof fetch = fetch
): Promise<Response> {
  const prompt = (body.prompt ?? "").trim();
  if (!prompt) {
    return jsonResponse(
      { error: { message: "prompt is required for SFX/BGM synthesis.", type: "invalid_request_error" } },
      400,
      authHeaders
    );
  }

  const mode = body.mode === "bgm" ? "bgm" : "foley";
  const durationSec = Math.max(2, Math.min(30, Math.round(body.duration_sec ?? (mode === "bgm" ? 12 : 6))));
  const hfToken = env.HF_TOKEN?.trim();

  if (hfToken) {
    const baseOverride = env.HF_VIDEO_BASE_URL?.trim();
    const baseUrl =
      baseOverride && /^https:\/\/[a-z0-9.-]+/i.test(baseOverride)
        ? baseOverride.replace(/\/+$/, "")
        : "https://router.huggingface.co/hf-inference/models";
    const candidates =
      mode === "bgm"
        ? [HF_BGM_ACESTEP_MODEL, HF_MMAUDIO_MODEL]
        : [HF_FOLEY_MODEL, HF_MMAUDIO_MODEL];

    for (const modelId of candidates) {
      try {
        const resp = await fetchImpl(`${baseUrl}/${modelId}`, {
          method: "POST",
          headers: {
            "Content-Type": "application/json",
            Accept: "audio/wav, audio/mpeg, application/json",
            Authorization: `Bearer ${hfToken}`,
            "x-wait-for-model": "true"
          },
          body: JSON.stringify({
            inputs: prompt.slice(0, 600),
            parameters: {
              duration_seconds: durationSec,
              ...(typeof body.bpm === "number" ? { bpm: Math.max(60, Math.min(200, Math.round(body.bpm))) } : {}),
              ...(body.mood?.trim() ? { mood: body.mood.trim().slice(0, 80) } : {})
            }
          })
        });
        if (!resp.ok) {
          await resp.body?.cancel().catch(() => {});
          continue;
        }
        const ct = (resp.headers.get("content-type") ?? "").toLowerCase();
        if (ct.includes("audio/") || ct.includes("application/octet-stream")) {
          const bytes = new Uint8Array(await resp.arrayBuffer());
          if (bytes.byteLength >= 256) {
            return jsonResponse(
              {
                engine: "CHRONOS_APEX_V_AUDIO",
                mode,
                source: "huggingface_inference",
                model_used: modelId,
                duration_sec: durationSec,
                format: ct.includes("mpeg") || ct.includes("mp3") ? "mp3" : "wav",
                audio_b64: bytesToBase64(bytes)
              },
              200,
              authHeaders
            );
          }
        } else {
          const json = (await resp.json()) as { audio_b64?: string; audio?: string };
          const b64 = (json.audio_b64 ?? json.audio ?? "").replace(/^data:[^;]+;base64,/, "").trim();
          if (b64.length > 64) {
            return jsonResponse(
              {
                engine: "CHRONOS_APEX_V_AUDIO",
                mode,
                source: "huggingface_inference",
                model_used: modelId,
                duration_sec: durationSec,
                format: "wav",
                audio_b64: b64
              },
              200,
              authHeaders
            );
          }
        }
      } catch (err) {
        redactSecrets(err instanceof Error ? err.message : String(err), collectAllConfiguredSecrets(env));
      }
    }
  }

  return jsonResponse(
    {
      engine: "CHRONOS_APEX_V_AUDIO",
      mode,
      source: "offline_pcm_dsp_fallback",
      model_used: "android_chronos_pcm_dsp_48khz",
      duration_sec: durationSec,
      bpm: body.bpm ?? 116,
      mood: body.mood ?? "cinematic",
      use_android_pcm_synthesizer: true
    },
    200,
    authHeaders
  );
}
