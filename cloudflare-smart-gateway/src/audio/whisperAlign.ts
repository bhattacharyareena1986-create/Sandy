/**
 * Word-Level ASR Karaoke Alignment Endpoint (`VID-04`).
 * Calls Cloudflare Workers AI `@cf/openai/whisper-large-v3-turbo` to extract timestamped segments
 * and word-level `{ word, start_ms, end_ms }` timings for burned-in animated karaoke captions.
 */

import type { GatewayEnv } from "../providers.js";
import { jsonResponse } from "../security.js";

export const WHISPER_ALIGN_MODEL = "@cf/openai/whisper-large-v3-turbo";

export interface WordTimingCue {
  word: string;
  start_ms: number;
  end_ms: number;
}

export interface AlignedCaptionSegment {
  text: string;
  start_ms: number;
  end_ms: number;
  words: WordTimingCue[];
}

export interface AudioAlignRequestBody {
  audio_b64?: string;
  audio?: number[];
  transcript_hint?: string;
  duration_ms?: number;
  language?: string;
}

function base64ToNumberArray(b64: string): number[] | null {
  const clean = b64.trim().replace(/^data:[^;]+;base64,/, "");
  if (!clean) return null;
  try {
    const bin = atob(clean);
    const out = new Array<number>(bin.length);
    for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
  } catch {
    return null;
  }
}

export function buildProportionalWordTimings(
  text: string,
  startMs: number,
  endMs: number
): WordTimingCue[] {
  const words = text.trim().split(/\s+/).filter(Boolean);
  if (words.length === 0) return [];
  const totalSpan = Math.max(250, endMs - startMs);
  const totalWeight = words.reduce((acc, w) => acc + Math.max(2, w.length), 0);
  let cursor = startMs;
  return words.map((word, idx) => {
    const weight = Math.max(2, word.length);
    const slice = idx === words.length - 1 ? Math.max(80, endMs - cursor) : Math.round((weight / totalWeight) * totalSpan);
    const wStart = Math.round(cursor);
    const wEnd = Math.max(wStart + 80, Math.round(cursor + slice));
    cursor = wEnd;
    return { word, start_ms: wStart, end_ms: wEnd };
  });
}

function parseWhisperWords(raw: unknown, durationMsHint?: number, transcriptHint?: string): {
  transcript: string;
  words: WordTimingCue[];
  segments: AlignedCaptionSegment[];
} {
  const obj = (raw && typeof raw === "object" ? raw : {}) as {
    text?: string;
    words?: Array<{ word?: string; start?: number; end?: number }>;
    segments?: Array<{ text?: string; start?: number; end?: number; words?: Array<{ word?: string; start?: number; end?: number }> }>;
  };

  const transcript = (obj.text ?? transcriptHint ?? "").trim();
  const explicitWords: WordTimingCue[] = [];

  if (Array.isArray(obj.words)) {
    for (const w of obj.words) {
      const label = (w.word ?? "").trim();
      if (!label) continue;
      const startSec = typeof w.start === "number" && Number.isFinite(w.start) ? w.start : 0;
      const endSec = typeof w.end === "number" && Number.isFinite(w.end) ? w.end : startSec + 0.3;
      explicitWords.push({
        word: label,
        start_ms: Math.max(0, Math.round(startSec * 1000)),
        end_ms: Math.max(Math.round(startSec * 1000) + 50, Math.round(endSec * 1000))
      });
    }
  }

  const segments: AlignedCaptionSegment[] = [];
  if (Array.isArray(obj.segments) && obj.segments.length > 0) {
    for (const seg of obj.segments) {
      const sText = (seg.text ?? "").trim();
      if (!sText) continue;
      const sMs = Math.max(0, Math.round((typeof seg.start === "number" ? seg.start : 0) * 1000));
      const eMs = Math.max(sMs + 250, Math.round((typeof seg.end === "number" ? seg.end : (sMs / 1000) + 2) * 1000));
      const segWords = Array.isArray(seg.words) && seg.words.length > 0
        ? seg.words
            .filter((w) => (w.word ?? "").trim().length > 0)
            .map((w) => ({
              word: (w.word ?? "").trim(),
              start_ms: Math.max(0, Math.round((w.start ?? sMs / 1000) * 1000)),
              end_ms: Math.max(50, Math.round((w.end ?? ((w.start ?? sMs / 1000) + 0.25)) * 1000))
            }))
        : buildProportionalWordTimings(sText, sMs, eMs);
      segments.push({ text: sText, start_ms: sMs, end_ms: eMs, words: segWords });
      if (explicitWords.length === 0) {
        explicitWords.push(...segWords);
      }
    }
  }

  if (explicitWords.length === 0 && transcript) {
    const totalMs = Math.max(1000, Math.round(durationMsHint ?? Math.max(1500, transcript.split(/\s+/).length * 420)));
    const fallbackWords = buildProportionalWordTimings(transcript, 0, totalMs);
    explicitWords.push(...fallbackWords);
    segments.push({
      text: transcript,
      start_ms: 0,
      end_ms: totalMs,
      words: fallbackWords
    });
  }

  return { transcript, words: explicitWords, segments };
}

export async function handlePostAudioAlign(
  body: AudioAlignRequestBody,
  env: GatewayEnv,
  authHeaders: Record<string, string>
): Promise<Response> {
  const hint = (body.transcript_hint ?? "").trim();
  const audioArr =
    Array.isArray(body.audio) && body.audio.length > 0
      ? body.audio
      : typeof body.audio_b64 === "string"
        ? base64ToNumberArray(body.audio_b64)
        : null;

  if ((!audioArr || audioArr.length === 0) && !hint) {
    return jsonResponse(
      { error: { message: "audio_b64, audio[], or transcript_hint is required.", type: "invalid_request_error" } },
      400,
      authHeaders
    );
  }

  if (audioArr && audioArr.length > 0 && env.AI && typeof env.AI.run === "function") {
    try {
      const payload: Record<string, unknown> = {
        audio: audioArr,
        task: "transcribe",
        vad_filter: true
      };
      if (body.language?.trim()) payload.language = body.language.trim();
      const raw = await env.AI.run(WHISPER_ALIGN_MODEL, payload);
      const parsed = parseWhisperWords(raw, body.duration_ms, hint);
      return jsonResponse(
        {
          engine: "CHRONOS_APEX_V_ASR_ALIGN",
          model_used: WHISPER_ALIGN_MODEL,
          transcript: parsed.transcript,
          word_count: parsed.words.length,
          words: parsed.words,
          segments: parsed.segments,
          neurons_estimated: 18
        },
        200,
        authHeaders
      );
    } catch {
      // Fall through to transcript hint proportional alignment if hint exists
      if (!hint) {
        return jsonResponse(
          { error: { message: "Whisper alignment upstream failed and no transcript_hint provided.", type: "asr_error" } },
          502,
          authHeaders
        );
      }
    }
  }

  const parsedFallback = parseWhisperWords({}, body.duration_ms, hint);
  return jsonResponse(
    {
      engine: "CHRONOS_APEX_V_ASR_ALIGN",
      model_used: "proportional_duration_fallback",
      transcript: parsedFallback.transcript,
      word_count: parsedFallback.words.length,
      words: parsedFallback.words,
      segments: parsedFallback.segments,
      neurons_estimated: 0
    },
    200,
    authHeaders
  );
}
