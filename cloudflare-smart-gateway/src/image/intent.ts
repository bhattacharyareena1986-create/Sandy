/**
 * Carbon Fusion Image Intent Classifier & Script Detector.
 * Supports multilingual prompts (Bengali, Hindi, Devanagari, Arabic, CJK, English, Banglish/Hinglish).
 */

import type {
  ImageBackgroundMode,
  ImageIntentCategory,
  ImageOutputFormat,
  ImageReferenceInput
} from "./types.js";

export interface IntentClassificationResult {
  intent: ImageIntentCategory;
  detected_language: string;
  requires_species_anatomy_lock: boolean;
  requires_exact_typography: boolean;
}

export function detectPromptLanguage(prompt: string): string {
  if (/[\u0980-\u09FF]/.test(prompt)) return "Bengali";
  if (/[\u0900-\u097F]/.test(prompt)) return "Hindi";
  if (/[\u0600-\u06FF]/.test(prompt)) return "Arabic";
  if (/[\u4E00-\u9FFF]/.test(prompt)) return "Chinese";
  if (/[\u3040-\u30FF]/.test(prompt)) return "Japanese";
  if (/[\uAC00-\uD7AF]/.test(prompt)) return "Korean";
  if (/[\u0400-\u04FF]/.test(prompt)) return "Cyrillic";
  return "English";
}

export function classifyImageIntent(params: {
  prompt: string;
  outputFormat?: ImageOutputFormat;
  background?: ImageBackgroundMode;
  references?: ImageReferenceInput[];
  exactText?: string;
}): IntentClassificationResult {
  const lower = params.prompt.toLowerCase();
  const refs = params.references ?? [];
  const hasMask = refs.some((r) => r.role === "mask");

  let intent: ImageIntentCategory = "cinematic_still";

  if (params.outputFormat === "svg" || /\b(svg|vector|scalable path|bezier)\b/i.test(lower)) {
    intent = "editable_svg";
  } else if (/\b(decompose|layerize|separate layers|layered psd|split background)\b/i.test(lower)) {
    intent = "layer_decompose";
  } else if (/\b(remove background|remove bg|cutout|isolate subject|erase background)\b/i.test(lower)) {
    intent = "bg_remove";
  } else if (/\b(upscale|super resolution|4k enhance|8k enhance|sharpen resolution)\b/i.test(lower)) {
    intent = "upscale";
  } else if (hasMask || /\b(inpaint|outpaint|extend canvas|replace only|edit mask)\b/i.test(lower)) {
    intent = "inpaint_outpaint";
  } else if (
    params.background === "transparent" ||
    /\b(transparent png|transparent background|rgba|alpha channel|sticker cutout)\b/i.test(lower)
  ) {
    intent = "transparent_rgba";
  } else if (/\b(logo|app icon|monogram|emblem|brand mark|mascot icon|badge)\b/i.test(lower)) {
    intent = "logo_icon";
  } else if (/\b(infographic|chart|diagram|timeline|comparison table|flowchart)\b/i.test(lower)) {
    intent = "infographic";
  } else if (/\b(poster|thumbnail|youtube|banner|flyer|book cover|magazine cover|headline)\b/i.test(lower)) {
    intent = "poster_thumbnail";
  } else if (/\b(architecture|building|skyscraper|interior design|villa|facade|penthouse)\b/i.test(lower)) {
    intent = "architecture";
  } else if (/\b(product|perfume|bottle|watch|sneaker|packaging|studio packshot|ecommerce)\b/i.test(lower)) {
    intent = "product";
  } else if (
    /\b(wolf|tiger|lion|eagle|owl|elephant|horse|dog|cat|bird|whale|dragon|fox|deer|leopard|wildlife|animal|species)\b/i.test(
      lower
    )
  ) {
    intent = "wildlife";
  } else if (/\b(portrait|headshot|face|woman|man|girl|boy|character|fashion model|close-up)\b/i.test(lower)) {
    intent = "portrait";
  }

  const requiresSpeciesAnatomy = intent === "wildlife";
  const hasQuoted = /["'\u201C\u201D]([^"'\u201C\u201D]{2,80})["'\u201C\u201D]/.test(params.prompt);
  const requiresExactTypography =
    Boolean(params.exactText?.trim()) ||
    intent === "poster_thumbnail" ||
    intent === "infographic" ||
    hasQuoted;

  return {
    intent,
    detected_language: detectPromptLanguage(params.prompt),
    requires_species_anatomy_lock: requiresSpeciesAnatomy,
    requires_exact_typography: requiresExactTypography
  };
}
