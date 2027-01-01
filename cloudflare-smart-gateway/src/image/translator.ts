/**
 * Multilingual Indic -> English Prompt Auto-Translator (`IMG-04`).
 * Uses Cloudflare Workers AI `@cf/ai4bharat/indictrans2-en-indic-1B` when Indic scripts
 * (Bengali, Hindi/Devanagari, Tamil, Telugu, Kannada, Malayalam, Gujarati, Gurmukhi, Odia)
 * are detected, preserving the original non-English text verbatim for UI & Canvas Typography (`IMG-10`).
 */

import type { GatewayEnv } from "../providers.js";
import { jsonResponse } from "../security.js";

export const INDICTRANS2_MODEL = "@cf/ai4bharat/indictrans2-en-indic-1B";

export interface IndicTranslationResult {
  original_text: string;
  translated_text: string;
  source_language: string;
  source_code: string;
  target_language: string;
  target_code: string;
  was_translated: boolean;
  preserved_exact_texts: string[];
  model_used: string;
}

const SCRIPT_RANGES: Array<{ regex: RegExp; name: string; code: string }> = [
  { regex: /[\u0980-\u09FF]/, name: "Bengali", code: "ben_Beng" },
  { regex: /[\u0900-\u097F]/, name: "Hindi", code: "hin_Deva" },
  { regex: /[\u0B80-\u0BFF]/, name: "Tamil", code: "tam_Taml" },
  { regex: /[\u0C00-\u0C7F]/, name: "Telugu", code: "tel_Telu" },
  { regex: /[\u0C80-\u0CFF]/, name: "Kannada", code: "kan_Knda" },
  { regex: /[\u0D00-\u0D7F]/, name: "Malayalam", code: "mal_Mlym" },
  { regex: /[\u0A80-\u0AFF]/, name: "Gujarati", code: "guj_Gujr" },
  { regex: /[\u0A00-\u0A7F]/, name: "Punjabi", code: "pan_Guru" },
  { regex: /[\u0B00-\u0B7F]/, name: "Odia", code: "ory_Orya" }
];

export function detectIndicScript(text: string): { name: string; code: string } | null {
  for (const entry of SCRIPT_RANGES) {
    if (entry.regex.test(text)) {
      return { name: entry.name, code: entry.code };
    }
  }
  return null;
}

function extractQuotedNonEnglishSegments(text: string): string[] {
  const matches: string[] = [];
  const rx = /"([^"\n]+)"|“([^”\n]+)”|'([^'\n]+)'/g;
  let m: RegExpExecArray | null;
  while ((m = rx.exec(text)) !== null) {
    const val = (m[1] ?? m[2] ?? m[3] ?? "").trim();
    if (val && detectIndicScript(val)) {
      matches.push(val);
    }
  }
  return Array.from(new Set(matches));
}

function parseIndicTransOutput(raw: unknown): string | null {
  if (typeof raw === "string" && raw.trim().length > 0) {
    return raw.trim();
  }
  if (Array.isArray(raw) && raw.length > 0) {
    const first = raw[0];
    if (typeof first === "string" && first.trim().length > 0) return first.trim();
    if (first && typeof first === "object") {
      const obj = first as Record<string, unknown>;
      const t = obj.translated_text ?? obj.translation_text ?? obj.text ?? obj.output;
      if (typeof t === "string" && t.trim().length > 0) return t.trim();
    }
  }
  if (raw && typeof raw === "object") {
    const obj = raw as Record<string, unknown>;
    const candidate = obj.translated_text ?? obj.translation_text ?? obj.text ?? obj.result;
    if (typeof candidate === "string" && candidate.trim().length > 0) {
      return candidate.trim();
    }
  }
  return null;
}

export async function translateIndicPromptToEnglish(
  text: string,
  env: GatewayEnv,
  options: { sourceLanguageCode?: string; targetLanguageCode?: string; preserveExactText?: string } = {}
): Promise<IndicTranslationResult> {
  const original = text.trim();
  const detected = detectIndicScript(original);
  const quoted = extractQuotedNonEnglishSegments(original);
  if (options.preserveExactText?.trim() && !quoted.includes(options.preserveExactText.trim())) {
    quoted.unshift(options.preserveExactText.trim());
  }

  const targetCode = options.targetLanguageCode?.trim() || "eng_Latn";
  const targetLangName = targetCode === "eng_Latn" ? "English" : targetCode;

  if (!original || (!detected && !options.sourceLanguageCode)) {
    return {
      original_text: original,
      translated_text: original,
      source_language: "English",
      source_code: "eng_Latn",
      target_language: targetLangName,
      target_code: targetCode,
      was_translated: false,
      preserved_exact_texts: quoted,
      model_used: "passthrough"
    };
  }

  const sourceCode = options.sourceLanguageCode?.trim() || detected?.code || "ben_Beng";
  const sourceName = detected?.name || sourceCode;

  if (env.AI && typeof env.AI.run === "function") {
    try {
      const raw = await env.AI.run(INDICTRANS2_MODEL, {
        text: original.slice(0, 1500),
        source_language: sourceCode,
        target_language: targetCode
      });
      const translated = parseIndicTransOutput(raw);
      if (translated && translated.length >= 2) {
        return {
          original_text: original,
          translated_text: translated,
          source_language: sourceName,
          source_code: sourceCode,
          target_language: targetLangName,
          target_code: targetCode,
          was_translated: true,
          preserved_exact_texts: quoted,
          model_used: INDICTRANS2_MODEL
        };
      }
    } catch {
      // Fall through cleanly preserving original prompt
    }
  }

  return {
    original_text: original,
    translated_text: original,
    source_language: sourceName,
    source_code: sourceCode,
    target_language: targetLangName,
    target_code: targetCode,
    was_translated: false,
    preserved_exact_texts: quoted,
    model_used: "original_preserved"
  };
}

export async function handlePostImageTranslate(
  body: {
    text?: string;
    prompt?: string;
    source_language?: string;
    target_language?: string;
    exact_text?: string;
  },
  env: GatewayEnv,
  authHeaders: Record<string, string>
): Promise<Response> {
  const input = (body.text ?? body.prompt ?? "").trim();
  if (!input) {
    return jsonResponse(
      { error: { message: "text or prompt is required.", type: "invalid_request_error" } },
      400,
      authHeaders
    );
  }
  const result = await translateIndicPromptToEnglish(input, env, {
    sourceLanguageCode: body.source_language,
    targetLanguageCode: body.target_language,
    preserveExactText: body.exact_text
  });
  return jsonResponse(
    {
      engine: "LUMINA_APEX_X_TRANSLATOR",
      ...result
    },
    200,
    authHeaders
  );
}
