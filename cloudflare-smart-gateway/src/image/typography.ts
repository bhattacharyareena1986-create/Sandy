/**
 * Carbon Fusion Typography & Layout Engine.
 * Preserves verbatim quoted / requested text, detects non-Latin scripts cleanly,
 * and flags high-risk non-Latin typography for crisp Android Canvas overlay fallback.
 */

import type { ImageIntentCategory, TypographyBlockSpec, TypographyLayoutPlan } from "./types.js";

function hasNonLatinScript(text: string): { isNonLatin: boolean; family: string } {
  if (/[\u0980-\u09FF]/.test(text)) return { isNonLatin: true, family: "Bengali" };
  if (/[\u0900-\u097F]/.test(text)) return { isNonLatin: true, family: "Devanagari/Hindi" };
  if (/[\u0600-\u06FF]/.test(text)) return { isNonLatin: true, family: "Arabic" };
  if (/[\u4E00-\u9FFF]/.test(text)) return { isNonLatin: true, family: "CJK" };
  if (/[\u3040-\u30FF]/.test(text)) return { isNonLatin: true, family: "Japanese" };
  if (/[\uAC00-\uD7AF]/.test(text)) return { isNonLatin: true, family: "Korean" };
  if (/[\u0B80-\u0BFF\u0C00-\u0C7F\u0C80-\u0CFF\u0D00-\u0D7F]/.test(text)) {
    return { isNonLatin: true, family: "Indic" };
  }
  return { isNonLatin: false, family: "Latin" };
}

export function extractQuotedSegments(prompt: string, explicitExactText?: string): string[] {
  const found: string[] = [];
  if (explicitExactText && explicitExactText.trim().length > 0) {
    found.push(explicitExactText.trim());
  }
  const regex = /["\u201C\u201D']([^"\u201C\u201D']{2,90})["\u201C\u201D']/g;
  let match: RegExpExecArray | null;
  while ((match = regex.exec(prompt)) !== null) {
    const val = match[1]?.trim();
    if (val && !found.includes(val)) {
      found.push(val);
    }
  }
  return found.slice(0, 5);
}

export function buildTypographyLayoutPlan(params: {
  prompt: string;
  intent: ImageIntentCategory;
  exactText?: string;
}): TypographyLayoutPlan {
  const segments = extractQuotedSegments(params.prompt, params.exactText);
  const blocks: TypographyBlockSpec[] = segments.map((seg, idx) => {
    const script = hasNonLatinScript(seg);
    return {
      exact_text: seg,
      script_family: script.family,
      is_non_latin: script.isNonLatin,
      placement_zone: idx === 0 ? "top_third_safe_margin" : "lower_third_callout",
      style_direction:
        params.intent === "poster_thumbnail"
          ? "High-contrast bold display typography with clean outline separation"
          : "Crisp legible editorial sans-serif lettering",
      non_latin_risk: script.isNonLatin ? "high" : "low",
      recommend_android_canvas_overlay: script.isNonLatin
    };
  });

  const auditNotes: string[] = [];
  if (blocks.length > 0) {
    auditNotes.push(
      `Verbatim text locked (${blocks.map((b) => `"${b.exact_text}"`).join(", ")}); magic_prompt rewriting disabled on Ideogram.`
    );
  }
  if (blocks.some((b) => b.is_non_latin)) {
    auditNotes.push(
      "Non-Latin script detected inside requested typography. Vision QA will inspect glyph fidelity and offer 1-tap crisp Android Canvas text overlay fallback if diffusion spelling drifts."
    );
  }

  return {
    has_text_requirement:
      blocks.length > 0 || params.intent === "poster_thumbnail" || params.intent === "infographic",
    verbatim_preserve: blocks.length > 0,
    blocks,
    audit_notes: auditNotes
  };
}
