/**
 * Multi-Voice Neural TTS Gateway Router for Apex AI Smart Gateway.
 *
 * Priority Neural TTS Failover Chain (Zero Outage):
 *   1. Google Cloud TTS — Chirp 3: HD voices (when GOOGLE_TTS_API_KEY is configured)
 *   2. Gemini-TTS (when GEMINI_API_KEYS / GEMINI_API_KEY is configured; supports style_prompt)
 *   3. ElevenLabs / OpenAI Audio Speech (when ELEVENLABS_API_KEY / OPENAI_API_KEY is configured)
 *   4. Always-Free Cloudflare Workers AI @cf/myshell-ai/melotts ($0.00 fallback)
 *
 * Zero secret leakage: never exposes keys or raw upstream error tokens.
 */

import {
  collectAllConfiguredSecrets,
  getProviderKeyPool,
  SERVER_BRAND_NAME,
  type GatewayEnv
} from "../providers.js";
import { jsonResponse, redactSecrets } from "../security.js";

export type SpeechOutputFormat = "mp3" | "wav_pcm16" | "ogg_opus" | "aac";

export interface VoicePersona {
  voice_id: string;
  display_name: string;
  gender: "female" | "male";
  style: string;
  description: string;
  languages: string[];
  default_language: string;
  preview_text: string;
  chirp3_voice: string;
  gemini_voice: string;
  openai_voice: string;
  elevenlabs_voice_hint: string;
  melotts_lang: string;
}

export interface MultiVoiceSpeechRequestBody {
  input?: string;
  text?: string;
  voice_id?: string;
  voice?: string;
  lang?: string;
  language?: string;
  style_prompt?: string;
  format?: SpeechOutputFormat | string;
  speed?: number;
  tts_model?: string;
}

const MELO_TTS_MODEL = "@cf/myshell-ai/melotts";
const TTS_UPSTREAM_TIMEOUT_MS = 8_000;

export const VOICE_LIBRARY_CATALOG: readonly VoicePersona[] = [
  {
    voice_id: "aria",
    display_name: "Aria",
    gender: "female",
    style: "Warm & Natural",
    description: "Expressive conversational companion for daily voice chat and explainers.",
    languages: ["auto", "en-IN", "en-US", "hi-IN", "bn-IN"],
    default_language: "en-IN",
    preview_text: "Hi, I'm Aria. Ready to think through anything together with natural clarity.",
    chirp3_voice: "en-IN-Chirp3-HD-Aoede",
    gemini_voice: "Aoede",
    openai_voice: "nova",
    elevenlabs_voice_hint: "21m00Tcm4TlvDq8ikWAM",
    melotts_lang: "EN"
  },
  {
    voice_id: "rohan",
    display_name: "Rohan",
    gender: "male",
    style: "Clear Bilingual IN",
    description: "Balanced Indian English, Hindi, and Bengali presenter voice.",
    languages: ["auto", "en-IN", "hi-IN", "bn-IN"],
    default_language: "en-IN",
    preview_text: "Hello! I'm Rohan, built for crisp bilingual answers in English, Hindi, and Bengali.",
    chirp3_voice: "en-IN-Chirp3-HD-Charon",
    gemini_voice: "Charon",
    openai_voice: "onyx",
    elevenlabs_voice_hint: "pNInz6obpgDQGcFmaJgB",
    melotts_lang: "EN"
  },
  {
    voice_id: "maya",
    display_name: "Maya",
    gender: "female",
    style: "Expressive Conversational",
    description: "Lively, empathetic cadence ideal for tutoring and storytelling.",
    languages: ["auto", "en-IN", "hi-IN", "bn-IN", "en-US"],
    default_language: "en-IN",
    preview_text: "Hey! I'm Maya. Let's make complex ideas feel simple and human.",
    chirp3_voice: "en-IN-Chirp3-HD-Kore",
    gemini_voice: "Kore",
    openai_voice: "shimmer",
    elevenlabs_voice_hint: "EXAVITQu4vr4xnSDxMaL",
    melotts_lang: "EN"
  },
  {
    voice_id: "vikram",
    display_name: "Vikram",
    gender: "male",
    style: "Deep Cinematic Narrator",
    description: "Rich baritone narration tailored for documentary and video voiceovers.",
    languages: ["auto", "en-IN", "hi-IN", "en-US"],
    default_language: "en-IN",
    preview_text: "In a world shaped by intelligence, every story deserves a timeless voice.",
    chirp3_voice: "en-IN-Chirp3-HD-Orus",
    gemini_voice: "Orus",
    openai_voice: "echo",
    elevenlabs_voice_hint: "VR6AewLTigWG4xSOukaG",
    melotts_lang: "EN"
  },
  {
    voice_id: "nova",
    display_name: "Nova",
    gender: "female",
    style: "Energetic & Crisp",
    description: "Upbeat modern delivery great for quick summaries and reels.",
    languages: ["auto", "en-US", "en-IN"],
    default_language: "en-US",
    preview_text: "I'm Nova! Fast, sharp, and energized for your next big idea.",
    chirp3_voice: "en-US-Chirp3-HD-Leda",
    gemini_voice: "Leda",
    openai_voice: "alloy",
    elevenlabs_voice_hint: "AZnzlk1XvdvUeBnXmlld",
    melotts_lang: "EN"
  },
  {
    voice_id: "kira",
    display_name: "Kira",
    gender: "female",
    style: "Calm Companion",
    description: "Soothing, unhurried tone for late-night brainstorming and read-aloud.",
    languages: ["auto", "en-IN", "en-US", "bn-IN"],
    default_language: "en-IN",
    preview_text: "Take your time. I'm Kira, here whenever you want to reflect calmly.",
    chirp3_voice: "en-US-Chirp3-HD-Zephyr",
    gemini_voice: "Zephyr",
    openai_voice: "fable",
    elevenlabs_voice_hint: "MF3mGyEYCl7XYWbV9V6O",
    melotts_lang: "EN"
  },
  {
    voice_id: "dev",
    display_name: "Dev",
    gender: "male",
    style: "Studio Tech Host",
    description: "Confident technical explainer suited for coding walkthroughs and demos.",
    languages: ["auto", "en-IN", "en-US", "hi-IN"],
    default_language: "en-IN",
    preview_text: "I'm Dev. Let's walk through your architecture step by step.",
    chirp3_voice: "en-IN-Chirp3-HD-Fenrir",
    gemini_voice: "Fenrir",
    openai_voice: "onyx",
    elevenlabs_voice_hint: "ErXwobaYiN019PkySvjV",
    melotts_lang: "EN"
  },
  {
    voice_id: "ananya",
    display_name: "Ananya",
    gender: "female",
    style: "Bengali & Hindi Warm",
    description: "Natural South Asian warmth optimized for bn-IN and hi-IN scripts.",
    languages: ["auto", "bn-IN", "hi-IN", "en-IN"],
    default_language: "bn-IN",
    preview_text: "নমস্কার, আমি অনন্যা। বাংলা, হিন্দি এবং ইংরেজিতে আমি আপনার সাথে কথা বলতে পারি।",
    chirp3_voice: "hi-IN-Chirp3-HD-Aoede",
    gemini_voice: "Aoede",
    openai_voice: "nova",
    elevenlabs_voice_hint: "21m00Tcm4TlvDq8ikWAM",
    melotts_lang: "EN"
  },
  {
    voice_id: "kabir",
    display_name: "Kabir",
    gender: "male",
    style: "Storyteller & Podcast",
    description: "Conversational pacing ideal for long-form scripts and video chapters.",
    languages: ["auto", "hi-IN", "en-IN", "bn-IN"],
    default_language: "hi-IN",
    preview_text: "नमस्ते, मैं कबीर हूँ। आइए आज एक बेहतरीन कहानी और आइडिया पर बात करते हैं।",
    chirp3_voice: "hi-IN-Chirp3-HD-Charon",
    gemini_voice: "Puck",
    openai_voice: "echo",
    elevenlabs_voice_hint: "TxGEqnHWrfWFTfGW9XjX",
    melotts_lang: "EN"
  },
  {
    voice_id: "leo",
    display_name: "Leo",
    gender: "male",
    style: "Bright & Friendly",
    description: "Approachable, youthful voice for tutorials and interactive Q&A.",
    languages: ["auto", "en-US", "en-IN"],
    default_language: "en-US",
    preview_text: "Hey there, I'm Leo! Let's jump right in and build something awesome.",
    chirp3_voice: "en-US-Chirp3-HD-Puck",
    gemini_voice: "Puck",
    openai_voice: "alloy",
    elevenlabs_voice_hint: "VR6AewLTigWG4xSOukaG",
    melotts_lang: "EN"
  },
  {
    voice_id: "zara",
    display_name: "Zara",
    gender: "female",
    style: "Editorial Broadcast",
    description: "Polished newsroom clarity for briefs, research reports, and updates.",
    languages: ["auto", "en-IN", "en-US"],
    default_language: "en-IN",
    preview_text: "Good day, I'm Zara bringing you clear, structured insights in seconds.",
    chirp3_voice: "en-IN-Chirp3-HD-Leda",
    gemini_voice: "Kore",
    openai_voice: "shimmer",
    elevenlabs_voice_hint: "EXAVITQu4vr4xnSDxMaL",
    melotts_lang: "EN"
  },
  {
    voice_id: "elena",
    display_name: "Elena",
    gender: "female",
    style: "Documentary Soft",
    description: "Gentle cinematic storyteller voice with poised breathing pauses.",
    languages: ["auto", "en-US", "en-IN", "hi-IN"],
    default_language: "en-US",
    preview_text: "Every remarkable breakthrough begins with a quiet moment of curiosity.",
    chirp3_voice: "en-US-Chirp3-HD-Aoede",
    gemini_voice: "Zephyr",
    openai_voice: "fable",
    elevenlabs_voice_hint: "MF3mGyEYCl7XYWbV9V6O",
    melotts_lang: "EN"
  }
];

export function findVoicePersona(rawVoiceId?: string): VoicePersona {
  const clean = (rawVoiceId ?? "").trim().toLowerCase();
  if (!clean) return VOICE_LIBRARY_CATALOG[0];
  return (
    VOICE_LIBRARY_CATALOG.find(
      (v) => v.voice_id === clean || v.display_name.toLowerCase() === clean
    ) ?? VOICE_LIBRARY_CATALOG[0]
  );
}

/**
 * Strips markdown, fenced code blocks, inline code, URLs, and raw symbol runs so
 * neural TTS voices speak natural human prose rather than punctuation noise.
 */
export function sanitizeSpeechText(raw: string): string {
  if (!raw) return "";
  return raw
    .replace(/```[\s\S]*?```/g, " code block. ")
    .replace(/\[([^\]]+)\]\((https?:\/\/[^)]+)\)/g, "$1")
    .replace(/https?:\/\/\S+/g, "")
    .replace(/\[\d+(?:,\s*\d+)*]/g, "")
    .replace(/`([^`]+)`/g, "$1")
    .replace(/^#{1,6}\s+/gm, "")
    .replace(/^\s*[-*•+]\s+/gm, "")
    .replace(/[*_~>|]+/g, " ")
    .replace(/\s+/g, " ")
    .trim();
}

export function detectLanguageCode(text: string, requested?: string): string {
  const raw = (requested ?? "").trim();
  if (raw && raw.toLowerCase() !== "auto") {
    const lower = raw.toLowerCase();
    if (lower === "bn" || lower.startsWith("bn-")) return "bn-IN";
    if (lower === "hi" || lower.startsWith("hi-")) return "hi-IN";
    if (lower === "en-us") return "en-US";
    if (lower === "en" || lower.startsWith("en-")) return "en-IN";
    return raw;
  }
  if (/[\u0980-\u09FF]/.test(text)) return "bn-IN";
  if (/[\u0900-\u097F]/.test(text)) return "hi-IN";
  return "en-IN";
}

function bytesToBase64(bytes: Uint8Array): string {
  let binary = "";
  const chunk = 0x8000;
  for (let i = 0; i < bytes.byteLength; i += chunk) {
    binary += String.fromCharCode(...bytes.subarray(i, i + chunk));
  }
  return btoa(binary);
}

function base64ToBytes(b64: string): Uint8Array | null {
  const cleaned = b64.trim().replace(/^data:[^;]+;base64,/, "");
  if (!cleaned) return null;
  try {
    const binary = atob(cleaned);
    const out = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) out[i] = binary.charCodeAt(i);
    return out;
  } catch {
    return null;
  }
}

function wrapPcm16AsWav(pcmBytes: Uint8Array, sampleRate = 24_000, channels = 1): Uint8Array {
  const wav = new Uint8Array(44 + pcmBytes.byteLength);
  const view = new DataView(wav.buffer);
  const writeAscii = (offset: number, s: string) => {
    for (let i = 0; i < s.length; i++) wav[offset + i] = s.charCodeAt(i);
  };
  writeAscii(0, "RIFF");
  view.setUint32(4, 36 + pcmBytes.byteLength, true);
  writeAscii(8, "WAVE");
  writeAscii(12, "fmt ");
  view.setUint32(16, 16, true);
  view.setUint16(20, 1, true); // PCM
  view.setUint16(22, channels, true);
  view.setUint32(24, sampleRate, true);
  view.setUint32(28, sampleRate * channels * 2, true);
  view.setUint16(32, channels * 2, true);
  view.setUint16(34, 16, true);
  writeAscii(36, "data");
  view.setUint32(40, pcmBytes.byteLength, true);
  wav.set(pcmBytes, 44);
  return wav;
}

function extractAudioBase64(data: unknown): string | null {
  if (typeof data === "string" && data.trim().length > 0) {
    return data.trim().replace(/^data:[^;]+;base64,/, "");
  }
  if (data && typeof data === "object") {
    const obj = data as { audio?: unknown };
    if (typeof obj.audio === "string" && obj.audio.trim().length > 0) {
      return obj.audio.trim().replace(/^data:[^;]+;base64,/, "");
    }
  }
  if (data instanceof Uint8Array || data instanceof ArrayBuffer) {
    const bytes = data instanceof Uint8Array ? data : new Uint8Array(data);
    if (bytes.byteLength === 0) return null;
    return bytesToBase64(bytes);
  }
  return null;
}

export function handleGetVoices(authHeaders: Record<string, string> = {}): Response {
  return jsonResponse(
    {
      brand_name: SERVER_BRAND_NAME,
      count: VOICE_LIBRARY_CATALOG.length,
      voices: VOICE_LIBRARY_CATALOG.map((v) => ({
        voice_id: v.voice_id,
        display_name: v.display_name,
        gender: v.gender,
        style: v.style,
        description: v.description,
        languages: v.languages,
        default_language: v.default_language,
        preview_text: v.preview_text
      }))
    },
    200,
    authHeaders
  );
}

interface TtsAttemptOutcome {
  ok: boolean;
  audioB64?: string;
  format?: SpeechOutputFormat;
  backendModel?: string;
  provider?: string;
  error?: string;
}

async function tryGoogleChirp3Hd(
  text: string,
  persona: VoicePersona,
  langCode: string,
  format: SpeechOutputFormat,
  speed: number,
  apiKey: string,
  fetchImpl: typeof fetch
): Promise<TtsAttemptOutcome> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort("chirp3 timeout"), TTS_UPSTREAM_TIMEOUT_MS);
  try {
    const encoding =
      format === "wav_pcm16"
        ? "LINEAR16"
        : format === "ogg_opus"
          ? "OGG_OPUS"
          : "MP3";
    const resolvedVoice = langCode.startsWith("bn")
      ? persona.chirp3_voice.replace(/^(en-IN|en-US|hi-IN)-/, "bn-IN-")
      : langCode.startsWith("hi")
        ? persona.chirp3_voice.replace(/^(en-IN|en-US|bn-IN)-/, "hi-IN-")
        : persona.chirp3_voice;
    const resp = await fetchImpl("https://texttospeech.googleapis.com/v1/text:synthesize", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "X-Goog-Api-Key": apiKey
      },
      body: JSON.stringify({
        input: { text: text.slice(0, 2_000) },
        voice: {
          languageCode: langCode,
          name: resolvedVoice
        },
        audioConfig: {
          audioEncoding: encoding,
          speakingRate: speed,
          ...(format === "wav_pcm16" ? { sampleRateHertz: 24_000 } : {})
        }
      }),
      signal: controller.signal
    });
    clearTimeout(timer);
    if (!resp.ok) {
      await resp.body?.cancel().catch(() => {});
      return { ok: false, provider: "google_chirp3_hd", error: `HTTP ${resp.status}` };
    }
    const json = (await resp.json()) as { audioContent?: unknown };
    const b64 = typeof json.audioContent === "string" ? json.audioContent.trim() : "";
    if (!b64) {
      return { ok: false, provider: "google_chirp3_hd", error: "Empty audioContent" };
    }
    return {
      ok: true,
      audioB64: b64,
      format,
      provider: "google_chirp3_hd",
      backendModel: resolvedVoice
    };
  } catch (err) {
    clearTimeout(timer);
    return {
      ok: false,
      provider: "google_chirp3_hd",
      error: err instanceof Error ? err.message : String(err)
    };
  }
}

async function tryGeminiTts(
  text: string,
  persona: VoicePersona,
  stylePrompt: string | undefined,
  format: SpeechOutputFormat,
  apiKey: string,
  fetchImpl: typeof fetch
): Promise<TtsAttemptOutcome> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort("gemini-tts timeout"), TTS_UPSTREAM_TIMEOUT_MS);
  try {
    const promptLine = stylePrompt?.trim()
      ? `Read the following aloud in a ${stylePrompt.trim()} natural human tone:\n${text.slice(0, 1_800)}`
      : `Read the following aloud naturally and expressively:\n${text.slice(0, 1_800)}`;
    const resp = await fetchImpl(
      "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-preview-tts:generateContent",
      {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "x-goog-api-key": apiKey
        },
        body: JSON.stringify({
          contents: [{ parts: [{ text: promptLine }] }],
          generationConfig: {
            responseModalities: ["AUDIO"],
            speechConfig: {
              voiceConfig: {
                prebuiltVoiceConfig: {
                  voiceName: persona.gemini_voice
                }
              }
            }
          }
        }),
        signal: controller.signal
      }
    );
    clearTimeout(timer);
    if (!resp.ok) {
      await resp.body?.cancel().catch(() => {});
      return { ok: false, provider: "gemini_tts", error: `HTTP ${resp.status}` };
    }
    const json = (await resp.json()) as {
      candidates?: Array<{
        content?: {
          parts?: Array<{ inlineData?: { data?: string; mimeType?: string } }>;
        };
      }>;
    };
    const inline = json.candidates?.[0]?.content?.parts?.find((p) => p.inlineData?.data)?.inlineData;
    const rawB64 = inline?.data?.trim() ?? "";
    if (!rawB64) return { ok: false, provider: "gemini_tts", error: "Empty inlineData audio" };
    const mime = (inline?.mimeType ?? "").toLowerCase();
    if (mime.includes("l16") || mime.includes("pcm")) {
      const pcm = base64ToBytes(rawB64);
      if (pcm && pcm.byteLength > 0) {
        const rateMatch = /rate=(\d+)/i.exec(mime);
        const sampleRate = rateMatch ? Number(rateMatch[1]) || 24_000 : 24_000;
        const wav = wrapPcm16AsWav(pcm, sampleRate, 1);
        return {
          ok: true,
          audioB64: bytesToBase64(wav),
          format: "wav_pcm16",
          provider: "gemini_tts",
          backendModel: `gemini-2.5-flash-preview-tts:${persona.gemini_voice}`
        };
      }
    }
    const derivedFormat: SpeechOutputFormat =
      mime.includes("wav") ? "wav_pcm16" : mime.includes("ogg") || mime.includes("opus") ? "ogg_opus" : mime.includes("mpeg") || mime.includes("mp3") ? "mp3" : format === "wav_pcm16" ? "wav_pcm16" : "mp3";
    return {
      ok: true,
      audioB64: rawB64,
      format: derivedFormat,
      provider: "gemini_tts",
      backendModel: `gemini-2.5-flash-preview-tts:${persona.gemini_voice}`
    };
  } catch (err) {
    clearTimeout(timer);
    return {
      ok: false,
      provider: "gemini_tts",
      error: err instanceof Error ? err.message : String(err)
    };
  }
}

async function tryOpenAiSpeech(
  text: string,
  persona: VoicePersona,
  format: SpeechOutputFormat,
  speed: number,
  apiKey: string,
  fetchImpl: typeof fetch
): Promise<TtsAttemptOutcome> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort("openai-tts timeout"), TTS_UPSTREAM_TIMEOUT_MS);
  try {
    const respFormat = format === "wav_pcm16" ? "wav" : format === "ogg_opus" ? "opus" : "mp3";
    const resp = await fetchImpl("https://api.openai.com/v1/audio/speech", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: `Bearer ${apiKey}`
      },
      body: JSON.stringify({
        model: "gpt-4o-mini-tts",
        input: text.slice(0, 2_000),
        voice: persona.openai_voice,
        response_format: respFormat,
        speed
      }),
      signal: controller.signal
    });
    clearTimeout(timer);
    if (!resp.ok) {
      await resp.body?.cancel().catch(() => {});
      return { ok: false, provider: "openai_tts", error: `HTTP ${resp.status}` };
    }
    const buf = new Uint8Array(await resp.arrayBuffer());
    if (buf.byteLength === 0) return { ok: false, provider: "openai_tts", error: "Empty audio bytes" };
    return {
      ok: true,
      audioB64: bytesToBase64(buf),
      format,
      provider: "openai_tts",
      backendModel: `gpt-4o-mini-tts:${persona.openai_voice}`
    };
  } catch (err) {
    clearTimeout(timer);
    return {
      ok: false,
      provider: "openai_tts",
      error: err instanceof Error ? err.message : String(err)
    };
  }
}

async function tryElevenLabsSpeech(
  text: string,
  persona: VoicePersona,
  format: SpeechOutputFormat,
  apiKey: string,
  fetchImpl: typeof fetch
): Promise<TtsAttemptOutcome> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort("elevenlabs timeout"), TTS_UPSTREAM_TIMEOUT_MS);
  try {
    const outputFormat = format === "wav_pcm16" ? "pcm_24000" : "mp3_44100_128";
    const resp = await fetchImpl(
      `https://api.elevenlabs.io/v1/text-to-speech/${encodeURIComponent(persona.elevenlabs_voice_hint)}?output_format=${outputFormat}`,
      {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "xi-api-key": apiKey
        },
        body: JSON.stringify({
          text: text.slice(0, 2_000),
          model_id: "eleven_multilingual_v2"
        }),
        signal: controller.signal
      }
    );
    clearTimeout(timer);
    if (!resp.ok) {
      await resp.body?.cancel().catch(() => {});
      return { ok: false, provider: "elevenlabs", error: `HTTP ${resp.status}` };
    }
    const bytes = new Uint8Array(await resp.arrayBuffer());
    if (bytes.byteLength === 0) return { ok: false, provider: "elevenlabs", error: "Empty audio" };
    if (format === "wav_pcm16") {
      return {
        ok: true,
        audioB64: bytesToBase64(wrapPcm16AsWav(bytes, 24_000, 1)),
        format: "wav_pcm16",
        provider: "elevenlabs",
        backendModel: `eleven_multilingual_v2:${persona.voice_id}`
      };
    }
    return {
      ok: true,
      audioB64: bytesToBase64(bytes),
      format: "mp3",
      provider: "elevenlabs",
      backendModel: `eleven_multilingual_v2:${persona.voice_id}`
    };
  } catch (err) {
    clearTimeout(timer);
    return {
      ok: false,
      provider: "elevenlabs",
      error: err instanceof Error ? err.message : String(err)
    };
  }
}

export async function handleMultiVoiceSpeech(
  body: MultiVoiceSpeechRequestBody,
  env: GatewayEnv,
  options: { fetchFn?: typeof fetch; authHeaders?: Record<string, string> } = {}
): Promise<Response> {
  const fetchImpl = options.fetchFn ?? fetch;
  const authHeaders = options.authHeaders ?? {};
  const secrets = collectAllConfiguredSecrets(env);
  const rawInput = body.input ?? body.text ?? "";
  const cleanedText = sanitizeSpeechText(rawInput);

  if (!cleanedText) {
    return jsonResponse(
      { error: { code: "INVALID_INPUT", message: "input text is required.", type: "invalid_request_error" } },
      400,
      authHeaders
    );
  }

  const persona = findVoicePersona(body.voice_id ?? body.voice);
  const langCode = detectLanguageCode(cleanedText, body.lang ?? body.language);
  const requestedFormatRaw = String(body.format ?? "mp3").trim().toLowerCase();
  const format: SpeechOutputFormat =
    requestedFormatRaw === "wav_pcm16" || requestedFormatRaw === "wav"
      ? "wav_pcm16"
      : requestedFormatRaw === "ogg_opus" || requestedFormatRaw === "opus"
        ? "ogg_opus"
        : requestedFormatRaw === "aac" || requestedFormatRaw === "m4a"
          ? "aac"
          : "mp3";
  const speed = typeof body.speed === "number" && Number.isFinite(body.speed)
    ? Math.max(0.7, Math.min(body.speed, 1.8))
    : 1.0;

  let hadPrimaryAttemptFailure = false;
  const errors: string[] = [];

  // 1a. Google Cloud TTS — Chirp 3: HD
  const googleTtsKey = env.GOOGLE_TTS_API_KEY?.trim();
  if (googleTtsKey) {
    const res = await tryGoogleChirp3Hd(cleanedText, persona, langCode, format, speed, googleTtsKey, fetchImpl);
    if (res.ok && res.audioB64) {
      return jsonResponse(
        {
          created: Math.floor(Date.now() / 1000),
          brand_name: SERVER_BRAND_NAME,
          engine: "CHRONOS APEX-V",
          tts_provider: res.provider,
          backend_model: res.backendModel,
          voice_id: persona.voice_id,
          language: langCode,
          fallback_active: false,
          audio_b64: res.audioB64,
          format: res.format ?? format
        },
        200,
        authHeaders
      );
    }
    hadPrimaryAttemptFailure = true;
    errors.push(`chirp3:${redactSecrets(res.error ?? "failed", secrets)}`);
  }

  // 1b. Gemini-TTS (supports style_prompt)
  const geminiKeys = getProviderKeyPool(env, "gemini");
  if (geminiKeys.length > 0) {
    const res = await tryGeminiTts(cleanedText, persona, body.style_prompt, format, geminiKeys[0], fetchImpl);
    if (res.ok && res.audioB64) {
      return jsonResponse(
        {
          created: Math.floor(Date.now() / 1000),
          brand_name: SERVER_BRAND_NAME,
          engine: "CHRONOS APEX-V",
          tts_provider: res.provider,
          backend_model: res.backendModel,
          voice_id: persona.voice_id,
          language: langCode,
          fallback_active: hadPrimaryAttemptFailure,
          ...(hadPrimaryAttemptFailure ? { code: "TTS_FALLBACK_ACTIVE" } : {}),
          audio_b64: res.audioB64,
          format: res.format ?? format
        },
        200,
        authHeaders
      );
    }
    hadPrimaryAttemptFailure = true;
    errors.push(`gemini_tts:${redactSecrets(res.error ?? "failed", secrets)}`);
  }

  // 2a. ElevenLabs (if configured)
  const elevenKey = env.ELEVENLABS_API_KEY?.trim();
  if (elevenKey) {
    const res = await tryElevenLabsSpeech(cleanedText, persona, format, elevenKey, fetchImpl);
    if (res.ok && res.audioB64) {
      return jsonResponse(
        {
          created: Math.floor(Date.now() / 1000),
          brand_name: SERVER_BRAND_NAME,
          engine: "CHRONOS APEX-V",
          tts_provider: res.provider,
          backend_model: res.backendModel,
          voice_id: persona.voice_id,
          language: langCode,
          fallback_active: hadPrimaryAttemptFailure,
          ...(hadPrimaryAttemptFailure ? { code: "TTS_FALLBACK_ACTIVE" } : {}),
          audio_b64: res.audioB64,
          format: res.format ?? format
        },
        200,
        authHeaders
      );
    }
    hadPrimaryAttemptFailure = true;
    errors.push(`elevenlabs:${redactSecrets(res.error ?? "failed", secrets)}`);
  }

  // 2b. OpenAI Audio Speech (if configured)
  const openAiKey = env.OPENAI_API_KEY?.trim();
  if (openAiKey) {
    const res = await tryOpenAiSpeech(cleanedText, persona, format, speed, openAiKey, fetchImpl);
    if (res.ok && res.audioB64) {
      return jsonResponse(
        {
          created: Math.floor(Date.now() / 1000),
          brand_name: SERVER_BRAND_NAME,
          engine: "CHRONOS APEX-V",
          tts_provider: res.provider,
          backend_model: res.backendModel,
          voice_id: persona.voice_id,
          language: langCode,
          fallback_active: hadPrimaryAttemptFailure,
          ...(hadPrimaryAttemptFailure ? { code: "TTS_FALLBACK_ACTIVE" } : {}),
          audio_b64: res.audioB64,
          format: res.format ?? format
        },
        200,
        authHeaders
      );
    }
    hadPrimaryAttemptFailure = true;
    errors.push(`openai_tts:${redactSecrets(res.error ?? "failed", secrets)}`);
  }

  // 3. Always-Free Cloudflare Workers AI (Deepgram Aura-2 for named voices/BCP-47 locales -> MeloTTS fallback)
  const aiBinding = env.AI;
  if (aiBinding && typeof aiBinding.run === "function") {
    const isSpanish = langCode.toLowerCase().startsWith("es");
    const isEnglish = langCode.toLowerCase().startsWith("en");
    const wantsAura2 =
      Boolean(body.voice_id?.trim() || body.voice?.trim() || body.tts_model?.trim()) ||
      String(body.language ?? body.lang ?? "").includes("-");
    if ((isSpanish || isEnglish) && wantsAura2) {
      const auraModel = isSpanish ? "@cf/deepgram/aura-2-es" : "@cf/deepgram/aura-2-en";
      const auraSpeaker = isSpanish
        ? "estrella"
        : persona.gender === "female"
          ? "asteria"
          : "apollo";
      try {
        const auraResult = await aiBinding.run(auraModel, {
          text: cleanedText.slice(0, 1200),
          speaker: auraSpeaker,
          encoding: format === "wav_pcm16" ? "linear16" : "mp3"
        });
        const auraB64 = extractAudioBase64(auraResult);
        if (auraB64) {
          return jsonResponse(
            {
              created: Math.floor(Date.now() / 1000),
              brand_name: SERVER_BRAND_NAME,
              engine: "CHRONOS APEX-V",
              tts_provider: "cloudflare_deepgram_aura2",
              backend_model: `${auraModel}:${auraSpeaker}`,
              voice_id: persona.voice_id,
              language: langCode,
              fallback_active: hadPrimaryAttemptFailure,
              ...(hadPrimaryAttemptFailure ? { code: "TTS_FALLBACK_ACTIVE" } : {}),
              audio_b64: auraB64,
              format: format === "wav_pcm16" ? "wav_pcm16" : "mp3"
            },
            200,
            authHeaders
          );
        }
      } catch (err) {
        errors.push(`aura2:${redactSecrets(err instanceof Error ? err.message : String(err), secrets)}`);
      }
    }

    const langUpper = (body.lang ?? body.language ?? persona.melotts_lang).toUpperCase();
    const allowedLang = ["EN", "ES", "FR", "ZH", "JP", "KR"].includes(langUpper) ? langUpper : "EN";
    try {
      const result = await aiBinding.run(MELO_TTS_MODEL, {
        prompt: cleanedText.slice(0, 600),
        lang: allowedLang
      });
      const b64 = extractAudioBase64(result);
      if (b64) {
        return jsonResponse(
          {
            created: Math.floor(Date.now() / 1000),
            brand_name: SERVER_BRAND_NAME,
            engine: "CHRONOS APEX-V",
            tts_provider: "cloudflare_melotts",
            backend_model: MELO_TTS_MODEL,
            voice_id: persona.voice_id,
            language: langCode,
            fallback_active: hadPrimaryAttemptFailure,
            ...(hadPrimaryAttemptFailure ? { code: "TTS_FALLBACK_ACTIVE" } : {}),
            audio_b64: b64,
            format: "mp3"
          },
          200,
          authHeaders
        );
      }
      errors.push("melotts:empty_audio");
    } catch (err) {
      errors.push(`melotts:${redactSecrets(err instanceof Error ? err.message : String(err), secrets)}`);
    }
  }

  return jsonResponse(
    {
      error: {
        code: "TTS_UNAVAILABLE",
        message: redactSecrets(
          errors.length > 0
            ? `Neural TTS synthesis unavailable (${errors.join("; ")}).`
            : "No TTS provider or Workers AI binding is configured.",
          secrets
        ),
        type: "tts_error"
      }
    },
    503,
    authHeaders
  );
}
