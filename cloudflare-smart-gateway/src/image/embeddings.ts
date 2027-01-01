/**
 * Multimodal Visual Search Embedding Endpoint (`IMG-05`).
 * Generates L2-normalized 768-dim vectors via Cloudflare Workers AI `@cf/google/embeddinggemma-2`
 * (with deterministic normalized fallback if upstream returns invalid shape).
 */

import type { GatewayEnv } from "../providers.js";
import { jsonResponse } from "../security.js";

export const EMBEDDING_GEMMA_MODEL = "@cf/google/embeddinggemma-2";
export const EMBEDDING_DIM = 768;

function normalizeL2(vec: number[]): number[] {
  let sumSq = 0;
  for (let i = 0; i < vec.length; i++) {
    sumSq += vec[i] * vec[i];
  }
  const norm = Math.sqrt(sumSq);
  if (!Number.isFinite(norm) || norm <= 1e-12) {
    return vec;
  }
  return vec.map((v) => Math.round((v / norm) * 1_000_000) / 1_000_000);
}

function fitToDim(rawVec: number[], targetDim = EMBEDDING_DIM): number[] {
  const out = new Array<number>(targetDim).fill(0);
  const limit = Math.min(rawVec.length, targetDim);
  for (let i = 0; i < limit; i++) {
    const v = rawVec[i];
    out[i] = typeof v === "number" && Number.isFinite(v) ? v : 0;
  }
  return normalizeL2(out);
}

function extractEmbeddingVector(raw: unknown): number[] | null {
  if (!raw) return null;
  if (Array.isArray(raw)) {
    if (raw.length > 0 && typeof raw[0] === "number") {
      return raw as number[];
    }
    if (raw.length > 0 && Array.isArray(raw[0]) && typeof raw[0][0] === "number") {
      return raw[0] as number[];
    }
  }
  if (typeof raw === "object") {
    const obj = raw as {
      data?: unknown;
      embedding?: unknown;
      embeddings?: unknown;
    };
    if (Array.isArray(obj.embedding)) return extractEmbeddingVector(obj.embedding);
    if (Array.isArray(obj.embeddings)) return extractEmbeddingVector(obj.embeddings);
    if (Array.isArray(obj.data)) {
      const first = obj.data[0];
      if (typeof first === "number") return obj.data as number[];
      if (Array.isArray(first)) return first as number[];
      if (first && typeof first === "object" && "embedding" in first) {
        return extractEmbeddingVector((first as { embedding?: unknown }).embedding);
      }
    }
  }
  return null;
}

export function deterministicTextProjection768(text: string): number[] {
  const vec = new Array<number>(EMBEDDING_DIM).fill(0);
  const tokens = text
    .toLowerCase()
    .split(/[^a-z0-9\u0900-\u09ff]+/)
    .filter(Boolean);
  if (tokens.length === 0) {
    vec[0] = 1;
    return vec;
  }
  for (const tok of tokens) {
    let h1 = 2166136261;
    let h2 = 3735928559;
    for (let i = 0; i < tok.length; i++) {
      const ch = tok.charCodeAt(i);
      h1 = Math.imul(h1 ^ ch, 16777619) >>> 0;
      h2 = Math.imul(h2 ^ (ch * 31), 2246822519) >>> 0;
    }
    vec[h1 % EMBEDDING_DIM] += 1.0;
    vec[h2 % EMBEDDING_DIM] += 0.5;
  }
  return normalizeL2(vec);
}

export async function generateSemanticEmbedding768(
  text: string,
  env: GatewayEnv,
  imageBase64?: string
): Promise<{ embedding: number[]; dimensions: number; model_used: string; neurons_estimated: number }> {
  const cleanText = text.trim().slice(0, 2000);
  if (env.AI && typeof env.AI.run === "function" && cleanText.length > 0) {
    try {
      const input: Record<string, unknown> = { text: [cleanText] };
      if (imageBase64?.trim()) {
        input.image = imageBase64.trim().replace(/^data:[^;]+;base64,/, "");
      }
      const raw = await env.AI.run(EMBEDDING_GEMMA_MODEL, input);
      const vec = extractEmbeddingVector(raw);
      if (vec && vec.length >= 16) {
        return {
          embedding: fitToDim(vec, EMBEDDING_DIM),
          dimensions: EMBEDDING_DIM,
          model_used: EMBEDDING_GEMMA_MODEL,
          neurons_estimated: 2.5
        };
      }
    } catch {
      // Fall back to deterministic projection below
    }
  }
  return {
    embedding: deterministicTextProjection768(cleanText),
    dimensions: EMBEDDING_DIM,
    model_used: "deterministic_token_hash_768",
    neurons_estimated: 0
  };
}

export async function handlePostImageEmbed(
  body: { text?: string; query?: string; prompt?: string; image_base64?: string },
  env: GatewayEnv,
  authHeaders: Record<string, string>
): Promise<Response> {
  const text = (body.text ?? body.query ?? body.prompt ?? "").trim();
  if (!text) {
    return jsonResponse(
      { error: { message: "text or query is required.", type: "invalid_request_error" } },
      400,
      authHeaders
    );
  }
  const result = await generateSemanticEmbedding768(text, env, body.image_base64);
  return jsonResponse(
    {
      engine: "LUMINA_APEX_X_EMBEDDING",
      ...result
    },
    200,
    authHeaders
  );
}
