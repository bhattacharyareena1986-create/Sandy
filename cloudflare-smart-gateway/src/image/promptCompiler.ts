/**
 * Carbon Fusion Provider-Specific Prompt Compiler.
 * Respects provider-specific control surfaces:
 *  - GPT Image 2.6: strictly separates complexity vs quality
 *  - Ideogram 4.6: sets magic_prompt=false when exact wording is locked
 *  - FLUX / Nano Banana / Recraft / Muse / Kling: tailored framing, anatomy, vector, and continuity directives
 */

import type {
  CompiledProviderPrompts,
  ImageIntentCategory,
  MaterialLightingPlan,
  SceneGraph,
  StructuredPromptBuilderInput,
  SubjectContinuitySpec,
  TypographyLayoutPlan,
  VisualThinkingMode
} from "./types.js";

export function normalizeBrandHexColors(raw?: string[]): string[] {
  if (!Array.isArray(raw)) return [];
  const valid: string[] = [];
  for (const c of raw) {
    const clean = String(c ?? "").trim().toUpperCase();
    if (/^#[0-9A-F]{6}$/.test(clean) && !valid.includes(clean)) {
      valid.push(clean);
      if (valid.length >= 3) break;
    }
  }
  return valid;
}

export function formatStructuredPromptClause(sp?: StructuredPromptBuilderInput): string {
  if (!sp) return "";
  const parts: string[] = [];
  if (sp.subject?.trim()) parts.push(`Subject: ${sp.subject.trim()}`);
  if (sp.pose?.trim()) parts.push(`Pose: ${sp.pose.trim()}`);
  if (sp.lighting?.trim()) parts.push(`Lighting setup: ${sp.lighting.trim()}`);
  if (sp.lens?.trim()) parts.push(`Optics: ${sp.lens.trim()}`);
  if (sp.camera_angle?.trim()) parts.push(`Camera angle: ${sp.camera_angle.trim()}`);
  if (sp.mood?.trim()) parts.push(`Mood: ${sp.mood.trim()}`);
  return parts.length > 0 ? ` ${parts.join(", ")}.` : "";
}

export function compileProviderPrompts(params: {
  masterPromptEn: string;
  thinkingMode: VisualThinkingMode;
  intent: ImageIntentCategory;
  sceneGraph: SceneGraph;
  subjects: SubjectContinuitySpec[];
  materialLighting: MaterialLightingPlan;
  typography: TypographyLayoutPlan;
  brandHexColors?: string[];
  structuredPrompt?: StructuredPromptBuilderInput;
  requestedQuality?: "low" | "medium" | "high" | "xhigh" | "max" | "auto";
  requestedComplexity?: "low" | "medium" | "high";
}): CompiledProviderPrompts {
  const hero = params.sceneGraph.nodes.find((n) => n.role === "hero")?.label ?? params.masterPromptEn;
  const lightingClause = params.materialLighting.lighting_rig;
  const materialClause = params.materialLighting.materials.slice(0, 4).join(", ");
  const paletteColors = normalizeBrandHexColors(params.brandHexColors);
  const paletteClause =
    paletteColors.length > 0
      ? ` Strict brand color palette lock: primary/accent swatches ${paletteColors.join(", ")} with cohesive color grading.`
      : "";
  const structuredClause = formatStructuredPromptClause(params.structuredPrompt);
  const textClause =
    params.typography.blocks.length > 0
      ? ` Render exact literal text verbatim: ${params.typography.blocks.map((b) => `"${b.exact_text}" in ${b.placement_zone}`).join("; ")}.`
      : "";
  const anatomyClause = params.subjects.some((s) => Boolean(s.species_anatomy_lock))
    ? ` Strict species anatomy fidelity: ${params.subjects
        .map((s) => s.species_anatomy_lock)
        .filter(Boolean)
        .join("; ")}.`
    : "";
  const subjectContinuityClause =
    params.subjects.length > 0 && params.subjects[0].reference_image_ids.length > 0
      ? ` Preserve identity [${params.subjects[0].subject_id}]: ${params.subjects[0].preservation_constraints.join(", ")}.`
      : "";

  const complexity: "low" | "medium" | "high" =
    params.requestedComplexity ??
    (params.sceneGraph.nodes.length >= 4 ||
    params.thinkingMode === "MAXIMUM_VISUAL" ||
    params.thinkingMode === "ULTIMATE_MAXIMUM_VISUAL"
      ? "high"
      : params.thinkingMode === "NORMAL_VISUAL"
        ? "low"
        : "medium");

  const quality: "low" | "medium" | "high" | "xhigh" | "max" | "auto" =
    params.requestedQuality ??
    (params.thinkingMode === "ULTIMATE_MAXIMUM_VISUAL"
      ? "max"
      : params.thinkingMode === "MAXIMUM_VISUAL"
        ? "xhigh"
        : params.thinkingMode === "NORMAL_VISUAL"
          ? "medium"
          : "high");

  const lowerPrompt = params.masterPromptEn.toLowerCase();
  const isMaterialOrPaperStudy =
    /\b(paper|parchment|cardstock|vellum|rag|sheet|origami|fabric|linen|silk|velvet|leather|canvas|watercolor|ultramarine|pigment|matte texture|brushed metal|ceramic|porcelain)\b/.test(
      lowerPrompt
    );
  const pbrMaterialClause = isMaterialOrPaperStudy
    ? (() => {
        const pigmentHint = /\b(ultramarine|ultra\s*marine|cobalt blue|klein blue)\b/.test(lowerPrompt)
          ? " deep vivid ultramarine blue pigment calibration (#120A8F to #1D39C4), pure spectral richness without washed pastel fade,"
          : "";
        return ` Physical PBR material study:${pigmentHint} fine cotton-rag cellulose fiber micro-grain, crisp deckled or bevel-cut paper edges, subtle 3D organic sheet curvature, 35-degree raking studio softbox light revealing tactile relief, natural tabletop contact shadow.`;
      })()
    : "";

  const naturalMaster = `${params.masterPromptEn}.${structuredClause} Lighting: ${lightingClause}. Materials: ${materialClause}.${paletteClause}${pbrMaterialClause}${anatomyClause}${subjectContinuityClause}${textClause}`
    .replace(/\s+/g, " ")
    .trim();

  const cfFluxPrompt = `${params.masterPromptEn},${structuredClause} ${lightingClause}, ${materialClause},${paletteClause}${pbrMaterialClause} crisp micro-detail, coherent spatial depth${anatomyClause}${textClause}`
    .replace(/\s+/g, " ")
    .trim()
    .slice(0, 1800);

  const recraftPrompt =
    params.intent === "editable_svg" || params.intent === "logo_icon"
      ? `Clean vector graphic design for ${hero}:${structuredClause} crisp mathematical Bezier curves, balanced negative space (${params.sceneGraph.negative_space_zones.join(", ")}), flat geometric precision, zero raster grain.${paletteClause}${textClause}`
      : `${naturalMaster} Commercial editorial studio finish.`;

  const klingRefs = params.subjects
    .flatMap((s) => s.reference_image_ids.map((id) => `@${id}`))
    .slice(0, 10)
    .join(" ");

  return {
    cloudflare_flux: cfFluxPrompt,
    openai_gpt_image: {
      prompt: `${naturalMaster} Spatial zones: ${params.sceneGraph.nodes.map((n) => `${n.label}[${n.x0.toFixed(1)}-${n.x1.toFixed(1)}]`).join(", ")}.`,
      complexity,
      quality
    },
    nano_banana_3: `${naturalMaster} Lens & sensor: ${params.materialLighting.lens_and_sensor}. Negative space reserved: ${params.sceneGraph.negative_space_zones.join(", ")}.`,
    ideogram_4_6: {
      prompt: params.typography.verbatim_preserve
        ? `${params.masterPromptEn}. Exact typography placement: ${params.typography.blocks.map((b) => `"${b.exact_text}" (${b.style_direction})`).join(", ")}. ${lightingClause}.`
        : cfFluxPrompt,
      magic_prompt: !params.typography.verbatim_preserve
    },
    flux_bfl: `${params.masterPromptEn}. Camera & optic physics: ${params.materialLighting.lens_and_sensor}, ${lightingClause}, tactile surfaces (${materialClause}).${anatomyClause}`,
    recraft: recraftPrompt,
    meta_muse_image: naturalMaster,
    kling_image: `${klingRefs ? `${klingRefs} ` : ""}${naturalMaster} Grounded contact shadows and multi-panel continuity.`,
    seedream: naturalMaster
  };
}
