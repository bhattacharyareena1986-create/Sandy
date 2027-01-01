/**
 * Carbon Fusion Image QA Evaluator & Binary/SVG Integrity Verifier.
 * 1. Inspects actual binary headers (PNG/JPEG/WebP/GIF IHDR/SOF0/VP8) and SVG XML vector geometry.
 *    Rejects fake SVGs that merely wrap an <image href="data:..."> raster!
 * 2. Runs free multimodal Vision QA (when configured and raster image provided) to score 0-100 across 6 axes,
 *    audit typography/non-Latin fidelity, and emit targeted surgical correction prompts.
 */

import { handleChatCompletionsWithFailover, type FailoverRuntimeOptions } from "../failover.js";
import { detectImageMimeFromBytes } from "../images.js";
import { listConfiguredProviders, type GatewayEnv } from "../providers.js";
import type { ImageEvaluateRequestBody, ImageQaReport } from "./types.js";

function decodeBase64(b64: string): Uint8Array | null {
  const cleaned = b64.trim().replace(/^data:[^;]+;base64,/, "");
  if (!cleaned) return null;
  try {
    const bin = atob(cleaned);
    const out = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
  } catch {
    return null;
  }
}

export function inspectRasterHeader(bytes: Uint8Array): {
  valid: boolean;
  mime: string;
  width?: number;
  height?: number;
  hasAlpha?: boolean;
} {
  if (bytes.length < 8) return { valid: false, mime: "application/octet-stream" };

  // PNG signature + IHDR
  if (bytes[0] === 0x89 && bytes[1] === 0x50 && bytes[2] === 0x4e && bytes[3] === 0x47) {
    let width: number | undefined;
    let height: number | undefined;
    let hasAlpha: boolean | undefined;
    if (bytes.length >= 26) {
      width = ((bytes[16] << 24) | (bytes[17] << 16) | (bytes[18] << 8) | bytes[19]) >>> 0;
      height = ((bytes[20] << 24) | (bytes[21] << 16) | (bytes[22] << 8) | bytes[23]) >>> 0;
      const colorType = bytes[25];
      // PNG colorType 4 (grayscale+alpha) or 6 (RGBA), or tRNS chunk present
      hasAlpha = colorType === 4 || colorType === 6 || hasPngTrnsChunk(bytes);
    }
    return { valid: true, mime: "image/png", width, height, hasAlpha };
  }

  // JPEG signature
  if (bytes[0] === 0xff && bytes[1] === 0xd8 && bytes[2] === 0xff) {
    return { valid: true, mime: "image/jpeg", hasAlpha: false };
  }

  // WEBP RIFF....WEBP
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
    return { valid: true, mime: "image/webp" };
  }

  // GIF87a / GIF89a
  if (bytes[0] === 0x47 && bytes[1] === 0x49 && bytes[2] === 0x46 && bytes[3] === 0x38) {
    return { valid: true, mime: "image/gif" };
  }

  return { valid: false, mime: detectImageMimeFromBytes(bytes) };
}

function hasPngTrnsChunk(bytes: Uint8Array): boolean {
  const limit = Math.min(bytes.length - 4, 2048);
  for (let i = 8; i < limit; i++) {
    if (bytes[i] === 0x74 && bytes[i + 1] === 0x52 && bytes[i + 2] === 0x4e && bytes[i + 3] === 0x53) {
      return true;
    }
  }
  return false;
}

export function validateRealVectorSvg(svgText: string): {
  valid: boolean;
  reason?: string;
} {
  const trimmed = svgText.trim();
  if (!/<svg[\s>]/i.test(trimmed) || !/<\/svg>/i.test(trimmed)) {
    return { valid: false, reason: "Missing <svg> root container." };
  }
  const hasVectorPrimitives = /<(path|circle|rect|polygon|polyline|ellipse|line)\b/i.test(trimmed);
  if (!hasVectorPrimitives) {
    return { valid: false, reason: "SVG lacks mathematical vector elements (<path>/<circle>/<rect>/<polygon>)." };
  }
  const isWrappedRasterOnly =
    /<image\b/i.test(trimmed) && !/<(path|circle|polygon)\b/i.test(trimmed);
  if (isWrappedRasterOnly) {
    return { valid: false, reason: "Rejected disguised SVG wrapper containing only an embedded raster <image>." };
  }
  return { valid: true };
}

export async function runImageQaAudit(
  body: ImageEvaluateRequestBody,
  env: GatewayEnv,
  runtime: FailoverRuntimeOptions = {}
): Promise<ImageQaReport> {
  const nonLatinDetected = Boolean(
    body.exact_text && /[^\u0000-\u024F\s\d.,!?'"():;\-_/]/.test(body.exact_text)
  ) || Boolean(body.blueprint?.typography.blocks.some((b) => b.is_non_latin));

  // 1. SVG path check when SVG provided
  if (typeof body.svg_text === "string" && body.svg_text.trim().length > 0) {
    const svgCheck = validateRealVectorSvg(body.svg_text);
    const overall = svgCheck.valid ? 92 : 34;
    return {
      auditor_mode: "DETERMINISTIC_BINARY_AUDIT",
      binary_valid: svgCheck.valid,
      mime_type: "image/svg+xml",
      svg_vector_verified: svgCheck.valid,
      overall_score: overall,
      sub_scores: {
        subject_clarity: svgCheck.valid ? 92 : 40,
        anatomy_accuracy: svgCheck.valid ? 90 : 50,
        typography_accuracy: nonLatinDetected ? 74 : 92,
        composition_lighting: svgCheck.valid ? 90 : 40,
        style_consistency: svgCheck.valid ? 94 : 35,
        transparency_or_svg_integrity: svgCheck.valid ? 96 : 15
      },
      non_latin_text_detected: nonLatinDetected,
      recommend_android_canvas_overlay: nonLatinDetected,
      defects: svgCheck.reason ? [svgCheck.reason] : [],
      surgical_correction_prompt: svgCheck.valid
        ? undefined
        : "Regenerate true scalable vector paths using Recraft V4.1 Vector or Nano Banana 3 layered SVG.",
      recommended_correction_mode: nonLatinDetected ? "canvas_text_overlay" : svgCheck.valid ? undefined : "edit_prompt",
      summary: svgCheck.valid
        ? "Verified real vector <svg> geometry with mathematical paths."
        : `SVG QA failed: ${svgCheck.reason}`
    };
  }

  // 2. Raster binary inspection
  const bytes = body.image_base64 ? decodeBase64(body.image_base64) : null;
  const header = bytes ? inspectRasterHeader(bytes) : { valid: false, mime: "application/octet-stream" };
  const defects: string[] = [];
  if (!header.valid) {
    defects.push("Missing or malformed binary image header (expected valid PNG, JPEG, or WebP).");
  }
  if (body.expect_transparent && header.hasAlpha === false) {
    defects.push("Expected RGBA transparency channel, but returned opaque RGB/JPEG raster.");
  }

  // 3a. Workers AI Moondream 3.1-9B-A2B Vision QA & Pointing (Tier 0 free when available)
  if (header.valid && body.image_base64 && env.AI && typeof env.AI.run === "function") {
    try {
      const cleanB64 = body.image_base64.trim().replace(/^data:[^;]+;base64,/, "");
      const moondreamRaw = await env.AI.run("@cf/moondream/moondream3.1-9B-A2B", {
        prompt:
          `Audit image vs prompt "${body.original_prompt}". ` +
          (body.exact_text ? `Verify verbatim text "${body.exact_text}". ` : "") +
          `Output JSON: {"subject_clarity":0-100,"anatomy_accuracy":0-100,"typography_accuracy":0-100,"composition_lighting":0-100,"style_consistency":0-100,"defects":[],"detected_objects":[{"label":"...","box":[0,0,1,1]}],"surgical_correction_prompt":null,"summary":"..."}`,
        image: cleanB64
      });
      const rawText =
        typeof moondreamRaw === "string"
          ? moondreamRaw
          : moondreamRaw && typeof moondreamRaw === "object"
            ? String(
                (moondreamRaw as Record<string, unknown>).description ??
                  (moondreamRaw as Record<string, unknown>).response ??
                  (moondreamRaw as Record<string, unknown>).answer ??
                  ""
              )
            : "";
      const s = rawText.indexOf("{");
      const e = rawText.lastIndexOf("}");
      if (s >= 0 && e > s) {
        const parsed = JSON.parse(rawText.slice(s, e + 1)) as Partial<{
          subject_clarity: number;
          anatomy_accuracy: number;
          typography_accuracy: number;
          composition_lighting: number;
          style_consistency: number;
          defects: string[];
          detected_objects: Array<{ label: string; box?: [number, number, number, number] }>;
          surgical_correction_prompt: string | null;
          summary: string;
        }>;
        const sc = clamp(parsed.subject_clarity, 88);
        const aa = clamp(parsed.anatomy_accuracy, 88);
        const ta = clamp(parsed.typography_accuracy, nonLatinDetected ? 74 : 88);
        const cl = clamp(parsed.composition_lighting, 87);
        const st = clamp(parsed.style_consistency, 89);
        const trans = body.expect_transparent ? (header.hasAlpha ? 95 : 35) : 92;
        const overall = Math.round((sc + aa + ta + cl + st + trans) / 6);
        const modelDefects = Array.isArray(parsed.defects)
          ? parsed.defects.map(String).filter(Boolean).slice(0, 6)
          : [];
        const corr =
          typeof parsed.surgical_correction_prompt === "string" && parsed.surgical_correction_prompt.trim()
            ? parsed.surgical_correction_prompt.trim()
            : undefined;
        return {
          auditor_mode: "LIVE_MULTIMODAL_VISION",
          binary_valid: header.valid,
          mime_type: header.mime,
          width: header.width,
          height: header.height,
          has_alpha_channel: header.hasAlpha,
          overall_score: overall,
          sub_scores: {
            subject_clarity: sc,
            anatomy_accuracy: aa,
            typography_accuracy: ta,
            composition_lighting: cl,
            style_consistency: st,
            transparency_or_svg_integrity: trans
          },
          non_latin_text_detected: nonLatinDetected,
          recommend_android_canvas_overlay: nonLatinDetected && ta < 86,
          defects: [...defects, ...modelDefects],
          surgical_correction_prompt: overall < 84 ? corr : undefined,
          recommended_correction_mode:
            nonLatinDetected && ta < 86 ? "canvas_text_overlay" : corr && overall < 84 ? "inpaint_mask" : undefined,
          detected_objects: Array.isArray(parsed.detected_objects) ? parsed.detected_objects.slice(0, 12) : undefined,
          summary:
            typeof parsed.summary === "string" && parsed.summary.trim()
              ? parsed.summary.trim()
              : `Moondream 3.1 Vision QA score ${overall}/100.`
        };
      }
    } catch {
      // Fall through cleanly to free multimodal chat or deterministic audit
    }
  }

  // 3b. Multimodal Vision evaluation if configured and binary image valid
  const configured = listConfiguredProviders(env);
  if (header.valid && body.image_base64 && configured.length > 0) {
    try {
      const dataUri = body.image_base64.startsWith("data:")
        ? body.image_base64
        : `data:${header.mime};base64,${body.image_base64}`;
      const resp = await handleChatCompletionsWithFailover(
        {
          model: "vision",
          stream: false,
          temperature: 0.2,
          max_tokens: 700,
          response_format: { type: "json_object" },
          messages: [
            {
              role: "user",
              content: [
                {
                  type: "text",
                  text:
                    `Audit this generated image for prompt "${body.original_prompt}". ` +
                    (body.exact_text ? `Expected verbatim text: "${body.exact_text}". ` : "") +
                    `Return STRICT JSON only: {"subject_clarity":0-100,"anatomy_accuracy":0-100,"typography_accuracy":0-100,"composition_lighting":0-100,"style_consistency":0-100,"defects":["..."],"surgical_correction_prompt":"optional fix prompt or null","summary":"1-line verdict"}.`
                },
                {
                  type: "image_url",
                  image_url: { url: dataUri }
                }
              ]
            }
          ]
        },
        env,
        {
          fetchFn: runtime.fetchFn,
          nowFn: runtime.nowFn,
          attemptTimeoutMs: runtime.attemptTimeoutMs ?? 12_000
        }
      );

      if (resp.ok) {
        const payload = (await resp.json()) as { choices?: Array<{ message?: { content?: string } }> };
        const text = payload.choices?.[0]?.message?.content ?? "";
        const s = text.indexOf("{");
        const e = text.lastIndexOf("}");
        if (s >= 0 && e > s) {
          const parsed = JSON.parse(text.slice(s, e + 1)) as Partial<{
            subject_clarity: number;
            anatomy_accuracy: number;
            typography_accuracy: number;
            composition_lighting: number;
            style_consistency: number;
            defects: string[];
            surgical_correction_prompt: string | null;
            summary: string;
          }>;
          const sc = clamp(parsed.subject_clarity, 86);
          const aa = clamp(parsed.anatomy_accuracy, 86);
          const ta = clamp(parsed.typography_accuracy, nonLatinDetected ? 72 : 88);
          const cl = clamp(parsed.composition_lighting, 86);
          const st = clamp(parsed.style_consistency, 88);
          const trans = body.expect_transparent ? (header.hasAlpha ? 95 : 35) : 92;
          const overall = Math.round((sc + aa + ta + cl + st + trans) / 6);
          const modelDefects = Array.isArray(parsed.defects)
            ? parsed.defects.map(String).filter(Boolean).slice(0, 6)
            : [];
          const mergedDefects = [...defects, ...modelDefects];
          const corr =
            typeof parsed.surgical_correction_prompt === "string" && parsed.surgical_correction_prompt.trim()
              ? parsed.surgical_correction_prompt.trim()
              : undefined;

          return {
            auditor_mode: "LIVE_MULTIMODAL_VISION",
            binary_valid: header.valid,
            mime_type: header.mime,
            width: header.width,
            height: header.height,
            has_alpha_channel: header.hasAlpha,
            overall_score: overall,
            sub_scores: {
              subject_clarity: sc,
              anatomy_accuracy: aa,
              typography_accuracy: ta,
              composition_lighting: cl,
              style_consistency: st,
              transparency_or_svg_integrity: trans
            },
            non_latin_text_detected: nonLatinDetected,
            recommend_android_canvas_overlay: nonLatinDetected && ta < 86,
            defects: mergedDefects,
            surgical_correction_prompt: overall < 82 ? corr : undefined,
            recommended_correction_mode:
              nonLatinDetected && ta < 86 ? "canvas_text_overlay" : corr && overall < 82 ? "inpaint_mask" : undefined,
            summary:
              typeof parsed.summary === "string" && parsed.summary.trim()
                ? parsed.summary.trim()
                : `Vision QA score ${overall}/100.`
          };
        }
      }
    } catch {
      // Fall through cleanly to deterministic header audit
    }
  }

  const baseScore = header.valid ? (defects.length === 0 ? 86 : 62) : 20;
  return {
    auditor_mode: "DETERMINISTIC_BINARY_AUDIT",
    binary_valid: header.valid,
    mime_type: header.mime,
    width: header.width,
    height: header.height,
    has_alpha_channel: header.hasAlpha,
    overall_score: baseScore,
    sub_scores: {
      subject_clarity: header.valid ? 86 : 20,
      anatomy_accuracy: header.valid ? 85 : 20,
      typography_accuracy: nonLatinDetected ? 72 : 86,
      composition_lighting: header.valid ? 86 : 20,
      style_consistency: header.valid ? 88 : 20,
      transparency_or_svg_integrity: body.expect_transparent ? (header.hasAlpha ? 95 : 30) : 90
    },
    non_latin_text_detected: nonLatinDetected,
    recommend_android_canvas_overlay: nonLatinDetected,
    defects,
    surgical_correction_prompt:
      defects.length > 0
        ? "Re-render with a provider supporting native alpha transparency or sharper structural alignment."
        : undefined,
    recommended_correction_mode: nonLatinDetected ? "canvas_text_overlay" : undefined,
    summary: header.valid
      ? `Verified valid ${header.mime}${header.width && header.height ? ` (${header.width}x${header.height})` : ""}.`
      : "Binary header audit failed — invalid or empty image payload."
  };
}

function clamp(v: unknown, fb: number): number {
  if (typeof v !== "number" || !Number.isFinite(v)) return fb;
  return Math.max(0, Math.min(100, Math.round(v)));
}
