/**
 * Cloudflare Workers AI Free Multimodal handlers ($0.00 / 10,000 daily Neurons).
 *  - LUMINA APEX-X :
 *      `@cf/black-forest-labs/flux-2-klein-4b` (multipart FormData wrapped in Response)
 *      `@cf/black-forest-labs/flux-2-dev` (multipart FormData wrapped in Response, steps 1..28)
 *      `@cf/leonardo/lucid-origin` & `@cf/leonardo/phoenix-1.0` (JSON with guidance, num_steps, seed)
 *      `@cf/black-forest-labs/flux-1-schnell` (JSON strictly { prompt, steps })
 *  - CHRONOS APEX-V: `@cf/myshell-ai/melotts` free TTS boost
 */

import type { GatewayEnv } from "./providers.js";
import { buildCorsHeaders, jsonResponse } from "./security.js";
import { estimateCloudflareImageNeurons } from "./image/costEstimator.js";
import {
  CLOUDFLARE_NEURONS_EXHAUSTED_CODE,
  isCloudflareNeuronExhaustionError
} from "./image/adapters/cloudflareFlux.js";

export interface ImageGenerationRequestBody {
  prompt?: string;
  model?: string;
  models?: string[];
  compare_mode?: boolean;
  strict_model?: boolean;
  width?: number;
  height?: number;
  steps?: number;
  guidance?: number;
  seed?: number;
  negative_prompt?: string;
  image?: string;
  images?: string[];
  input_images?: string[];
}

export interface SpeechRequestBody {
  input?: string;
  text?: string;
  lang?: string;
  language?: string;
}

export interface ImageHandlerOptions {
  returnRawBytes?: boolean;
  nowFn?: () => number;
}

export const IMAGE_MODEL_CHAIN = [
  "@cf/black-forest-labs/flux-2-dev",
  "@cf/black-forest-labs/flux-2-klein-9b",
  "@cf/black-forest-labs/flux-2-klein-4b",
  "@cf/leonardo/lucid-origin",
  "@cf/leonardo/phoenix-1.0",
  "@cf/black-forest-labs/flux-1-schnell"
] as const;

const TTS_MODEL = "@cf/myshell-ai/melotts";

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
    for (let i = 0; i < binary.length; i++) {
      out[i] = binary.charCodeAt(i);
    }
    return out;
  } catch {
    return null;
  }
}

function isReadableStreamLike(val: unknown): val is ReadableStream<unknown> {
  return Boolean(
    val &&
      typeof val === "object" &&
      (val instanceof ReadableStream ||
        typeof (val as { getReader?: unknown }).getReader === "function")
  );
}

async function readReadableStreamBytes(
  stream: ReadableStream<unknown>,
  maxBytes = 24 * 1024 * 1024
): Promise<Uint8Array | null> {
  const reader = stream.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (value == null) continue;
      let chunk: Uint8Array;
      if (value instanceof Uint8Array) {
        chunk = value;
      } else if (value instanceof ArrayBuffer) {
        chunk = new Uint8Array(value);
      } else if (ArrayBuffer.isView(value)) {
        chunk = new Uint8Array(value.buffer, value.byteOffset, value.byteLength);
      } else {
        continue;
      }
      if (chunk.byteLength === 0) continue;
      total += chunk.byteLength;
      if (total > maxBytes) {
        throw new Error(`Image stream exceeded max buffer limit of ${maxBytes} bytes.`);
      }
      chunks.push(chunk);
    }
  } finally {
    try {
      reader.releaseLock();
    } catch {
      // Ignore release errors when stream already closed
    }
  }
  if (total === 0) return null;
  const out = new Uint8Array(total);
  let offset = 0;
  for (const c of chunks) {
    out.set(c, offset);
    offset += c.byteLength;
  }
  return out;
}

export async function toBase64AndBytes(
  data: unknown,
  depth = 0
): Promise<{ b64: string; bytes: Uint8Array } | null> {
  if (depth > 3 || data == null) return null;
  if (typeof data === "string" && data.trim().length > 0) {
    const b64 = data.trim().replace(/^data:[^;]+;base64,/, "");
    const bytes = base64ToBytes(b64);
    if (bytes && bytes.byteLength > 0) return { b64, bytes };
    return null;
  }
  if (isReadableStreamLike(data)) {
    const bytes = await readReadableStreamBytes(data);
    if (!bytes || bytes.byteLength === 0) return null;
    return { b64: bytesToBase64(bytes), bytes };
  }
  if (data instanceof Uint8Array || data instanceof ArrayBuffer || ArrayBuffer.isView(data)) {
    const bytes =
      data instanceof Uint8Array
        ? data
        : data instanceof ArrayBuffer
          ? new Uint8Array(data)
          : new Uint8Array(data.buffer, data.byteOffset, data.byteLength);
    if (bytes.byteLength === 0) return null;
    return { b64: bytesToBase64(bytes), bytes };
  }
  if (typeof data === "object") {
    const obj = data as { image?: unknown; audio?: unknown };
    if (obj.image !== undefined) {
      const parsedImage = await toBase64AndBytes(obj.image, depth + 1);
      if (parsedImage) return parsedImage;
    }
    if (obj.audio !== undefined) {
      const parsedAudio = await toBase64AndBytes(obj.audio, depth + 1);
      if (parsedAudio) return parsedAudio;
    }
  }
  return null;
}

export function detectImageMimeFromBytes(bytes: Uint8Array): string {
  if (bytes.length >= 3 && bytes[0] === 0xff && bytes[1] === 0xd8 && bytes[2] === 0xff) {
    return "image/jpeg";
  }
  if (
    bytes.length >= 4 &&
    bytes[0] === 0x89 &&
    bytes[1] === 0x50 &&
    bytes[2] === 0x4e &&
    bytes[3] === 0x47
  ) {
    return "image/png";
  }
  if (
    bytes.length >= 12 &&
    bytes[0] === 0x52 &&
    bytes[1] === 0x49 &&
    bytes[2] === 0x46 &&
    bytes[3] === 0x46 &&
    bytes[8] === 0x57 &&
    bytes[9] === 0x45 &&
    bytes[10] === 0x42 &&
    bytes[11] === 0x50
  ) {
    return "image/webp";
  }
  return "image/png";
}

/**
 * Lightweight header-only PNG / JPEG / WebP dimension reader (zero full pixel decode).
 */
export function readImageDimensionsFromBytes(bytes: Uint8Array): { width: number; height: number } | null {
  if (bytes.length >= 24 && bytes[0] === 0x89 && bytes[1] === 0x50 && bytes[2] === 0x4e && bytes[3] === 0x47) {
    const width = ((bytes[16] << 24) | (bytes[17] << 16) | (bytes[18] << 8) | bytes[19]) >>> 0;
    const height = ((bytes[20] << 24) | (bytes[21] << 16) | (bytes[22] << 8) | bytes[23]) >>> 0;
    if (width > 0 && height > 0) return { width, height };
  }
  if (bytes.length >= 4 && bytes[0] === 0xff && bytes[1] === 0xd8) {
    let offset = 2;
    while (offset + 9 < bytes.length) {
      if (bytes[offset] !== 0xff) {
        offset += 1;
        continue;
      }
      const marker = bytes[offset + 1];
      if (marker === 0xd9 || marker === 0xda) break;
      const segLen = (bytes[offset + 2] << 8) | bytes[offset + 3];
      if (segLen < 2) break;
      const isSof =
        marker === 0xc0 || marker === 0xc1 || marker === 0xc2 || marker === 0xc3 ||
        marker === 0xc5 || marker === 0xc6 || marker === 0xc7 || marker === 0xc9 ||
        marker === 0xca || marker === 0xcb || marker === 0xcd || marker === 0xce || marker === 0xcf;
      if (isSof && offset + 8 < bytes.length) {
        const height = (bytes[offset + 5] << 8) | bytes[offset + 6];
        const width = (bytes[offset + 7] << 8) | bytes[offset + 8];
        if (width > 0 && height > 0) return { width, height };
      }
      offset += 2 + segLen;
    }
  }
  if (
    bytes.length >= 30 &&
    bytes[0] === 0x52 && bytes[1] === 0x49 && bytes[2] === 0x46 && bytes[3] === 0x46 &&
    bytes[8] === 0x57 && bytes[9] === 0x45 && bytes[10] === 0x42 && bytes[11] === 0x50
  ) {
    const chunkTag = String.fromCharCode(bytes[12], bytes[13], bytes[14], bytes[15]);
    if (chunkTag === "VP8X") {
      const width = 1 + (bytes[24] | (bytes[25] << 8) | (bytes[26] << 16));
      const height = 1 + (bytes[27] | (bytes[28] << 8) | (bytes[29] << 16));
      if (width > 0 && height > 0) return { width, height };
    } else if (chunkTag === "VP8 " && bytes.length >= 30) {
      const width = (bytes[26] | (bytes[27] << 8)) & 0x3fff;
      const height = (bytes[28] | (bytes[29] << 8)) & 0x3fff;
      if (width > 0 && height > 0) return { width, height };
    } else if (chunkTag === "VP8L" && bytes.length >= 25) {
      const b0 = bytes[21], b1 = bytes[22], b2 = bytes[23], b3 = bytes[24];
      const width = 1 + (((b1 & 0x3f) << 8) | b0);
      const height = 1 + (((b3 & 0x0f) << 10) | (b2 << 2) | ((b1 & 0xc0) >> 6));
      if (width > 0 && height > 0) return { width, height };
    }
  }
  return null;
}

function collectReferenceImages(body: ImageGenerationRequestBody): string[] {
  const list: string[] = [];
  if (typeof body.image === "string" && body.image.trim().length > 0) {
    list.push(body.image.trim());
  }
  if (Array.isArray(body.images)) {
    for (const item of body.images) {
      if (typeof item === "string" && item.trim().length > 0) list.push(item.trim());
    }
  }
  if (Array.isArray(body.input_images)) {
    for (const item of body.input_images) {
      if (typeof item === "string" && item.trim().length > 0) list.push(item.trim());
    }
  }
  return list.slice(0, 10);
}

const FLUX_SCHNELL_MAX_PROMPT_CHARS = 2000;

/**
 * Normalizes prompt whitespace and enforces provider-specific hard prompt limits
 * (e.g., @cf/black-forest-labs/flux-1-schnell <= 2000 chars on a word boundary).
 */
export function sanitizePromptForModel(prompt: string, modelId: string): string {
  const normalized = prompt.replace(/\s+/g, " ").trim();
  if (!normalized) return "";
  if (modelId.toLowerCase().includes("flux-1-schnell") && normalized.length > FLUX_SCHNELL_MAX_PROMPT_CHARS) {
    const sliced = normalized.slice(0, FLUX_SCHNELL_MAX_PROMPT_CHARS);
    const lastSpace = sliced.lastIndexOf(" ");
    const safeCut = lastSpace >= Math.floor(FLUX_SCHNELL_MAX_PROMPT_CHARS * 0.6) ? lastSpace : FLUX_SCHNELL_MAX_PROMPT_CHARS;
    return sliced.slice(0, safeCut).trim();
  }
  return normalized;
}

function align16(val: number): number {
  const clamped = Math.max(256, Math.min(Math.floor(val), 1280));
  const rounded = Math.round(clamped / 16) * 16;
  return Math.max(256, Math.min(rounded, 1280));
}

function resolveUniqueSeed(rawSeed?: number): number {
  if (typeof rawSeed === "number" && Number.isFinite(rawSeed)) {
    const normalized = Math.floor(Math.abs(rawSeed)) & 0x7fffffff;
    return normalized > 0 ? normalized : 1;
  }
  const buf = new Uint32Array(1);
  if (typeof crypto !== "undefined" && typeof crypto.getRandomValues === "function") {
    crypto.getRandomValues(buf);
    return (buf[0] & 0x7fffffff) || 1;
  }
  return ((Date.now() ^ Math.floor(Math.random() * 0x7fffffff)) & 0x7fffffff) || 1;
}

export function buildFlux2MultipartInput(params: {
  prompt: string;
  width: number;
  height: number;
  seed: number;
  guidance: number;
  includeSteps: boolean;
  steps: number;
  refImagesB64: string[];
}): { multipart: { body: ReadableStream<Uint8Array>; contentType: string } } {
  const form = new FormData();
  form.set("prompt", params.prompt);
  form.set("width", String(params.width));
  form.set("height", String(params.height));
  form.set("seed", String(params.seed));
  form.set("guidance", String(params.guidance));
  if (params.includeSteps) {
    form.set("steps", String(Math.max(1, Math.min(Math.floor(params.steps), 28))));
  }
  params.refImagesB64.slice(0, 10).forEach((b64, idx) => {
    const bytes = base64ToBytes(b64);
    if (bytes && bytes.byteLength > 0) {
      const mime = detectImageMimeFromBytes(bytes);
      const ext = mime === "image/jpeg" ? "jpg" : mime === "image/webp" ? "webp" : "png";
      const copy = new Uint8Array(bytes.byteLength);
      copy.set(bytes);
      form.set(`input_image_${idx}`, new Blob([copy], { type: mime }), `ref_${idx}.${ext}`);
    }
  });

  const formResponse = new Response(form);
  const contentType = formResponse.headers.get("content-type") ?? "multipart/form-data";
  if (!formResponse.body) {
    throw new Error("Failed to create multipart FormData body stream.");
  }
  return {
    multipart: {
      body: formResponse.body,
      contentType
    }
  };
}

export async function handleImageGeneration(
  body: ImageGenerationRequestBody,
  env: GatewayEnv,
  options: ImageHandlerOptions = {}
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

  const hasExplicitSteps = typeof body.steps === "number" && Number.isFinite(body.steps);
  const rawSteps = hasExplicitSteps ? Math.floor(body.steps!) : 4;
  const schnellSteps = Math.max(1, Math.min(rawSteps, 8));
  const flux2DevSteps = hasExplicitSteps
    ? Math.max(1, Math.min(rawSteps <= 6 ? rawSteps * 4 : rawSteps, 28))
    : 20;
  const guidance =
    typeof body.guidance === "number" && Number.isFinite(body.guidance)
      ? Math.max(1, Math.min(body.guidance, 15))
      : 4.0;
  const alignedWidth =
    typeof body.width === "number" && Number.isFinite(body.width)
      ? align16(body.width)
      : 1024;
  const alignedHeight =
    typeof body.height === "number" && Number.isFinite(body.height)
      ? align16(body.height)
      : 1024;
  const seed = resolveUniqueSeed(body.seed);
  const negativePrompt = (body.negative_prompt ?? "").trim();
  const refImages = collectReferenceImages(body);
  const preferred = (body.model ?? "").trim();
  const strictModel = body.strict_model === true && preferred.startsWith("@cf/");

  const candidates = strictModel
    ? [preferred]
    : (
        refImages.length > 0
          ? [
              preferred,
              "@cf/black-forest-labs/flux-2-klein-9b",
              "@cf/black-forest-labs/flux-2-klein-4b",
              "@cf/black-forest-labs/flux-2-dev",
              ...IMAGE_MODEL_CHAIN
            ]
          : [preferred, ...IMAGE_MODEL_CHAIN]
      )
        .filter((m) => m && m.startsWith("@cf/"))
        .filter((m, idx, arr) => arr.indexOf(m) === idx);

  const buildInputsForModel = (model: string, modelSeed: number): Record<string, unknown> => {
    const modelPrompt = sanitizePromptForModel(prompt, model);
    if (model.includes("flux-1-schnell")) {
      return {
        prompt: modelPrompt,
        steps: schnellSteps
      };
    }
    if (model.includes("flux-2-dev")) {
      return buildFlux2MultipartInput({
        prompt: modelPrompt,
        width: alignedWidth,
        height: alignedHeight,
        seed: modelSeed,
        guidance,
        includeSteps: true,
        steps: flux2DevSteps,
        refImagesB64: refImages
      });
    }
    if (model.includes("flux-2-klein")) {
      return buildFlux2MultipartInput({
        prompt: modelPrompt,
        width: alignedWidth,
        height: alignedHeight,
        seed: modelSeed,
        guidance,
        includeSteps: false,
        steps: 4,
        refImagesB64: refImages
      });
    }
    return {
      prompt: modelPrompt,
      width: alignedWidth,
      height: alignedHeight,
      guidance,
      num_steps: Math.max(8, Math.min(rawSteps * 3, 25)),
      seed: modelSeed,
      ...(negativePrompt ? { negative_prompt: negativePrompt } : {})
    };
  };

  let lastError = "Image generation failed.";
  for (const model of candidates) {
    try {
      const inputs = buildInputsForModel(model, seed);
      const result = await aiBinding.run(model, inputs);
      const parsed = await toBase64AndBytes(result);
      if (parsed) {
        const mimeType = detectImageMimeFromBytes(parsed.bytes);
        const actualDims = readImageDimensionsFromBytes(parsed.bytes);
        const reportedWidth = actualDims?.width ?? alignedWidth;
        const reportedHeight = actualDims?.height ?? alignedHeight;
        const resolutionMatched = actualDims
          ? actualDims.width >= alignedWidth - 16 && actualDims.height >= alignedHeight - 16
          : !model.includes("flux-1-schnell");
        const requestedModel = preferred.startsWith("@cf/") ? preferred : model;
        const fallbackUsed = Boolean(preferred.startsWith("@cf/") && model !== preferred);
        const extraHeaders: Record<string, string> = {
          "X-Sandy-Image-Model": model,
          "X-Sandy-Requested-Model": requestedModel,
          "X-Sandy-Image-Fallback-Used": fallbackUsed ? "true" : "false",
          "X-Sandy-Image-Seed": String(seed),
          "X-Sandy-Image-Mime": mimeType,
          "X-Sandy-Image-Width": String(reportedWidth),
          "X-Sandy-Image-Height": String(reportedHeight),
          "X-Sandy-Requested-Width": String(alignedWidth),
          "X-Sandy-Requested-Height": String(alignedHeight),
          "X-Sandy-Resolution-Matched": resolutionMatched ? "true" : "false"
        };
        if (options.returnRawBytes) {
          const outCopy = new Uint8Array(parsed.bytes.byteLength);
          outCopy.set(parsed.bytes);
          return new Response(outCopy, {
            status: 200,
            headers: {
              ...buildCorsHeaders(),
              ...extraHeaders,
              "Content-Type": mimeType
            }
          });
        }
        return jsonResponse(
          {
            created: Math.floor(Date.now() / 1000),
            engine: "LUMINA APEX-X",
            requested_model: requestedModel,
            backend_model: model,
            model_used: model,
            fallback_used: fallbackUsed,
            seed,
            mime_type: mimeType,
            width: reportedWidth,
            height: reportedHeight,
            requested_width: alignedWidth,
            requested_height: alignedHeight,
            resolution_matched: resolutionMatched,
            free_tier: true,
            estimated_neurons: estimateCloudflareImageNeurons({
              modelId: model,
              width: reportedWidth,
              height: reportedHeight,
              steps: model.includes("flux-1-schnell") ? schnellSteps : model.includes("flux-2-dev") ? flux2DevSteps : undefined,
              inputImageCount: refImages.length
            }).estimated_neurons,
            data: [{ b64_json: parsed.b64, width: reportedWidth, height: reportedHeight }]
          },
          200,
          extraHeaders
        );
      }
      lastError = `Model ${model} returned an empty image payload.`;
    } catch (err) {
      if (isCloudflareNeuronExhaustionError(err)) {
        const errMsg = err instanceof Error ? err.message : String(err);
        return jsonResponse(
          {
            error: {
              code: CLOUDFLARE_NEURONS_EXHAUSTED_CODE,
              type: "rate_limit_exceeded",
              message: `Cloudflare Workers AI daily 10,000 Neurons quota exhausted (${errMsg.slice(0, 180)}). Resets at 00:00 UTC.`,
              provider: "cloudflare_flux",
              model_id: model,
              reset_utc: "00:00 UTC",
              retryable_fallback: "pollinations_or_byok"
            }
          },
          429
        );
      }
      lastError = `Model ${model} failed: ${err instanceof Error ? err.message : String(err)}`;
    }
  }

  return jsonResponse(
    { error: { message: lastError.slice(0, 400), type: "image_generation_error" } },
    502
  );
}

export async function handleMultiModelImageGeneration(
  body: ImageGenerationRequestBody,
  env: GatewayEnv,
  options: ImageHandlerOptions = {}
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

  const nowFn = options.nowFn ?? Date.now;
  const startMs = nowFn();
  const hasExplicitSteps = typeof body.steps === "number" && Number.isFinite(body.steps);
  const rawSteps = hasExplicitSteps ? Math.floor(body.steps!) : 4;
  const schnellSteps = Math.max(1, Math.min(rawSteps, 8));
  const flux2DevSteps = hasExplicitSteps
    ? Math.max(1, Math.min(rawSteps <= 6 ? rawSteps * 4 : rawSteps, 28))
    : 20;
  const guidance =
    typeof body.guidance === "number" && Number.isFinite(body.guidance)
      ? Math.max(1, Math.min(body.guidance, 15))
      : 4.0;
  const alignedWidth =
    typeof body.width === "number" && Number.isFinite(body.width)
      ? align16(body.width)
      : 1024;
  const alignedHeight =
    typeof body.height === "number" && Number.isFinite(body.height)
      ? align16(body.height)
      : 1024;
  const baseSeed = resolveUniqueSeed(body.seed);
  const negativePrompt = (body.negative_prompt ?? "").trim();
  const refImages = collectReferenceImages(body);

  const compareMode = body.compare_mode === true;
  const requestedModels = Array.isArray(body.models) && body.models.length > 0
    ? body.models.map((m) => String(m).trim()).filter((m) => m.startsWith("@cf/"))
    : compareMode
      ? [
          "@cf/black-forest-labs/flux-2-klein-4b",
          "@cf/black-forest-labs/flux-2-dev",
          "@cf/leonardo/lucid-origin",
          "@cf/black-forest-labs/flux-1-schnell"
        ]
      : [
          "@cf/black-forest-labs/flux-2-klein-4b",
          "@cf/black-forest-labs/flux-1-schnell"
        ];
  const maxMultiFanout = compareMode ? 6 : 2;
  const uniqueModels = requestedModels.filter((m, idx, arr) => arr.indexOf(m) === idx).slice(0, maxMultiFanout);
  if (uniqueModels.length === 0) {
    return jsonResponse(
      { error: { message: "At least one valid @cf/ model id is required in models[].", type: "invalid_request_error" } },
      400
    );
  }

  const MAX_MULTI_CONCURRENCY = 2;
  const workerResults: Array<
    | {
        model: string;
        ok: true;
        seed: number;
        mime_type: string;
        width: number;
        height: number;
        latency_ms: number;
        b64_json: string;
      }
    | {
        model: string;
        ok: false;
        latency_ms: number;
        error: string;
      }
  > = new Array(uniqueModels.length);

  let nextIdx = 0;
  const workerCount = Math.min(MAX_MULTI_CONCURRENCY, uniqueModels.length);
  await Promise.all(
    Array.from({ length: workerCount }, async () => {
      while (true) {
        const idx = nextIdx++;
        if (idx >= uniqueModels.length) break;
        const model = uniqueModels[idx];
        const mStart = nowFn();
        try {
          const modelSeed = ((baseSeed + idx * 977) & 0x7fffffff) || 1;
          const modelPrompt = sanitizePromptForModel(prompt, model);
          let inputs: Record<string, unknown>;
          if (model.includes("flux-1-schnell")) {
            inputs = { prompt: modelPrompt, steps: schnellSteps };
          } else if (model.includes("flux-2-dev")) {
            inputs = buildFlux2MultipartInput({
              prompt: modelPrompt,
              width: alignedWidth,
              height: alignedHeight,
              seed: modelSeed,
              guidance,
              includeSteps: true,
              steps: flux2DevSteps,
              refImagesB64: refImages
            });
          } else if (model.includes("flux-2-klein")) {
            inputs = buildFlux2MultipartInput({
              prompt: modelPrompt,
              width: alignedWidth,
              height: alignedHeight,
              seed: modelSeed,
              guidance,
              includeSteps: false,
              steps: 4,
              refImagesB64: refImages
            });
          } else {
            inputs = {
              prompt: modelPrompt,
              width: alignedWidth,
              height: alignedHeight,
              guidance,
              num_steps: Math.max(8, Math.min(rawSteps * 3, 25)),
              seed: modelSeed,
              ...(negativePrompt ? { negative_prompt: negativePrompt } : {})
            };
          }

          const timeoutMs = 30_000;
          const runPromise = aiBinding.run(model, inputs);
          const timeoutPromise = new Promise<never>((_, reject) => {
            setTimeout(() => reject(new Error(`Model ${model} timed out after ${timeoutMs}ms`)), timeoutMs);
          });
          const result = await Promise.race([runPromise, timeoutPromise]);
          const parsed = await toBase64AndBytes(result);
          if (!parsed) {
            workerResults[idx] = {
              model,
              ok: false as const,
              latency_ms: Math.max(0, nowFn() - mStart),
              error: `Model ${model} returned an empty image payload.`
            };
            continue;
          }
          const mimeType = detectImageMimeFromBytes(parsed.bytes);
          const dims = readImageDimensionsFromBytes(parsed.bytes);
          workerResults[idx] = {
            model,
            ok: true as const,
            seed: modelSeed,
            mime_type: mimeType,
            width: dims?.width ?? alignedWidth,
            height: dims?.height ?? alignedHeight,
            latency_ms: Math.max(0, nowFn() - mStart),
            b64_json: parsed.b64
          };
        } catch (err) {
          const msg = err instanceof Error ? err.message : String(err);
          workerResults[idx] = {
            model,
            ok: false as const,
            latency_ms: Math.max(0, nowFn() - mStart),
            error: msg.slice(0, 260)
          };
        }
      }
    })
  );

  const results = workerResults;
  const okResults = results.filter((r): r is Extract<typeof r, { ok: true }> => r.ok);
  const rankModel = (modelId: string): number => {
    if (modelId.includes("flux-2-dev")) return 0;
    if (modelId.includes("lucid-origin")) return 1;
    if (modelId.includes("flux-2-klein-9b")) return 2;
    if (modelId.includes("flux-2-klein-4b")) return 3;
    if (modelId.includes("phoenix-1.0")) return 4;
    if (modelId.includes("flux-1-schnell")) return 5;
    return 6;
  };
  const sortedOk = [...okResults].sort((a, b) => rankModel(a.model) - rankModel(b.model));
  const primaryWinner = sortedOk[0] ?? null;
  const resultIndexByModel = new Map<string, number>();
  results.forEach((r, idx) => resultIndexByModel.set(r.model, idx));
  const variants = sortedOk.map((r, variantIdx) => ({
    id: `${r.model}:${variantIdx}`,
    model: r.model,
    model_id: r.model,
    latency_ms: r.latency_ms,
    width: r.width,
    height: r.height,
    mime_type: r.mime_type,
    mimeType: r.mime_type,
    artifact_index: resultIndexByModel.get(r.model) ?? variantIdx,
    artifactIndex: resultIndexByModel.get(r.model) ?? variantIdx
  }));

  const succeededCount = okResults.length;
  const neuronExhaustedFailure =
    succeededCount === 0 &&
    results.length > 0 &&
    results.every((r) => !r.ok && isCloudflareNeuronExhaustionError(r.error));
  if (neuronExhaustedFailure) {
    return jsonResponse(
      {
        error: {
          code: CLOUDFLARE_NEURONS_EXHAUSTED_CODE,
          type: "rate_limit_exceeded",
          message: `Cloudflare Workers AI daily 10,000 Neurons quota exhausted. Resets at 00:00 UTC.`,
          provider: "cloudflare_flux",
          model_id: results[0]?.model ?? "@cf/black-forest-labs/flux-2-klein-4b",
          reset_utc: "00:00 UTC",
          retryable_fallback: "pollinations_or_byok"
        }
      },
      429
    );
  }
  const status = succeededCount > 0 ? 200 : 502;
  return jsonResponse(
    {
      created: Math.floor(Date.now() / 1000),
      engine: "LUMINA APEX-X",
      parallel: true,
      requested_models: uniqueModels,
      models_attempted: results.length,
      models_succeeded: succeededCount,
      latency_ms: Math.max(0, nowFn() - startMs),
      free_tier: true,
      primary_model: primaryWinner?.model ?? null,
      primary_artifact: primaryWinner
        ? {
            index: 0,
            model_id: primaryWinner.model,
            mime_type: primaryWinner.mime_type,
            width: primaryWinner.width,
            height: primaryWinner.height,
            b64_json: primaryWinner.b64_json
          }
        : null,
      variants,
      results
    },
    status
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
    const parsed = await toBase64AndBytes(result);
    if (!parsed) {
      return jsonResponse({ error: { message: "TTS returned empty audio payload." } }, 502);
    }
    return jsonResponse({
      created: Math.floor(Date.now() / 1000),
      engine: "CHRONOS APEX-V",
      backend_model: TTS_MODEL,
      audio_b64: parsed.b64,
      format: "mp3"
    });
  } catch (err) {
    const msg = err instanceof Error ? err.message : String(err);
    return jsonResponse({ error: { message: msg.slice(0, 400), type: "tts_error" } }, 502);
  }
}
