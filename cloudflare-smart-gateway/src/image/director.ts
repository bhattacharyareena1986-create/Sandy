/**
 * Carbon Fusion Visual Thinking Engine (6 Independent Modes).
 * Runs Intent Classifier -> Creative Brief -> Image Director -> Spatial Scene Graph ->
 * Subject Continuity -> Material/Lighting Planner -> Typography Engine -> Prompt Compiler.
 * Uses configured free LLM keys (Gemini / Groq / OpenRouter / NVIDIA) when present with
 * zero paid image-API spend, falling back deterministically offline or when JSON parsing fails.
 */

import { handleChatCompletionsWithFailover, type FailoverRuntimeOptions } from "../failover.js";
import { listConfiguredProviders, type GatewayEnv } from "../providers.js";
import { classifyImageIntent } from "./intent.js";
import { compileProviderPrompts } from "./promptCompiler.js";
import { detectIndicScript, translateIndicPromptToEnglish } from "./translator.js";
import { buildTypographyLayoutPlan } from "./typography.js";
import {
  buildSymmetricThinkingTrace,
  mapThinkingTierToLlmEffort,
  normalizeThinkingTier,
  thinkingTierToLegacyVisualMode
} from "../fusion/thinking.js";
import type { CarbonThinkingTier } from "../fusion/types.js";
import type {
  CarbonImageBlueprint,
  ImagePlanRequestBody,
  MaterialLightingPlan,
  SceneGraph,
  SubjectContinuitySpec,
  VisualThinkingMode
} from "./types.js";

function buildSpeciesAnatomyHint(prompt: string): string | undefined {
  const lower = prompt.toLowerCase();
  if (/wolf/.test(lower)) return "lupine snout, upright pointed ears, four-limbed quadruped stance, layered winter fur, amber eyes";
  if (/tiger|lion|leopard/.test(lower)) return "feline whiskers, retractable-paw anatomy, accurate stripes/mane silhouette, piercing binocular eyes";
  if (/eagle|owl|bird/.test(lower)) return "accurate primary flight feathers, hooked raptor beak, zygodactyl/anisodactyl talons";
  if (/horse/.test(lower)) return "equine proportion, muscular withers, single hoof anatomy per limb";
  if (/dragon/.test(lower)) return "coherent reptilian wing membrane attachment, articulated scales, balanced tetrapod + wing rig";
  return "species-accurate limb count, natural joint articulation, asymmetric fur/feather/skin micro-detail";
}

function resolveImageTierAndMode(body: ImagePlanRequestBody): {
  tier: CarbonThinkingTier;
  thinkingMode: VisualThinkingMode;
} {
  const explicitMode = body.thinking_mode;
  const tier = normalizeThinkingTier(body.thinking_tier, explicitMode ?? "CRITICAL_VISUAL");
  const thinkingMode = explicitMode ?? thinkingTierToLegacyVisualMode(tier);
  return { tier, thinkingMode };
}

function buildDeterministicBlueprint(body: ImagePlanRequestBody): CarbonImageBlueprint {
  const rawPrompt = body.prompt.trim();
  const { tier, thinkingMode } = resolveImageTierAndMode(body);
  const aspectRatio = body.aspect_ratio?.trim() || "1:1";
  const refs = Array.isArray(body.references) ? body.references : [];

  const cls = classifyImageIntent({
    prompt: rawPrompt,
    outputFormat: body.output_format,
    background: body.background,
    references: refs,
    exactText: body.exact_text
  });
  const typography = buildTypographyLayoutPlan({
    prompt: rawPrompt,
    intent: cls.intent,
    exactText: body.exact_text
  });

  const isGraphic =
    cls.intent === "logo_icon" ||
    cls.intent === "editable_svg" ||
    cls.intent === "infographic" ||
    cls.intent === "poster_thumbnail";

  const styleDirection = isGraphic
    ? "Crisp graphic design hierarchy, high figure-ground contrast, clean geometric silhouette"
    : cls.intent === "product"
      ? "Commercial luxury studio tabletop look, controlled specular roll-off, crisp label legibility"
      : cls.intent === "architecture"
        ? "Tilt-shift architectural clarity, golden-hour glass reflections, structural straight verticals"
        : "Photorealistic cinematic composition, natural skin/surface micro-texture, calibrated 35mm depth";

  const cameraFraming =
    cls.intent === "portrait"
      ? "85mm f/1.8 portrait lens, rule-of-thirds eye-line framing, shallow background bokeh"
      : cls.intent === "wildlife"
        ? "200mm f/2.8 telephoto wildlife glass, eye-level subject isolation, crisp motion freeze"
        : isGraphic
          ? "Orthographic balanced design canvas with generous outer safe margins"
          : "35mm anamorphic prime, clean foreground-midground-background separation";

  const sceneGraph: SceneGraph = {
    aspect_ratio: aspectRatio,
    negative_space_zones: typography.has_text_requirement
      ? ["top_band_headline_safe_area", "outer_8pct_print_margin"]
      : ["upper_sky_or_backdrop_breathing_room"],
    nodes: [
      {
        id: "hero_subject",
        label: rawPrompt.slice(0, 80),
        role: "hero",
        x0: 0.2,
        x1: 0.8,
        y0: typography.has_text_requirement ? 0.24 : 0.14,
        y1: 0.86,
        z_order: 2,
        occludes: ["env_backdrop"]
      },
      {
        id: "env_backdrop",
        label: `${cls.intent.replace("_", " ")} atmospheric environment`,
        role: "background",
        x0: 0,
        x1: 1,
        y0: 0,
        y1: 1,
        z_order: 0
      },
      ...(typography.blocks.length > 0
        ? [
            {
              id: "typography_lock",
              label: typography.blocks.map((b) => `"${b.exact_text}"`).join(" / "),
              role: "typography" as const,
              x0: 0.1,
              x1: 0.9,
              y0: 0.05,
              y1: 0.22,
              z_order: 3
            }
          ]
        : [])
    ],
    light_sources: [
      {
        name: "Key Light",
        direction: "45deg upper camera-left",
        color_temp: isGraphic ? "5600K clean neutral daylight" : "5200K golden-neutral softbox",
        intensity: "dominant sculpting key"
      },
      {
        name: "Rim Separation Light",
        direction: "back-right edge",
        color_temp: "6500K cool atmosphere",
        intensity: "subtle crisp silhouette separation"
      }
    ],
    reflection_rules: ["Match specular highlights on eyes/metal/glass cleanly to Key Light angle"],
    contact_shadow_rules: ["Anchor hero subject with tight ambient-occlusion contact shadows on ground plane"]
  };

  const subjectId = body.subject_id?.trim() || (refs.find((r) => r.subject_id)?.subject_id ?? "subj_primary");
  const subjects: SubjectContinuitySpec[] = [
    {
      subject_id: subjectId,
      name: "Primary Subject",
      reference_image_ids: refs.map((r) => r.id),
      preservation_constraints:
        refs.length > 0
          ? ["Preserve facial silhouette/product geometry", "Match color palette & surface markings from reference"]
          : ["Maintain consistent silhouette and distinct lighting readability"],
      species_anatomy_lock: cls.requires_species_anatomy_lock ? buildSpeciesAnatomyHint(rawPrompt) : undefined,
      compatible_with_chronos_video: true
    }
  ];

  const negativeList = body.negative_prompt?.trim()
    ? [
        ...body.negative_prompt
          .split(",")
          .map((s) => s.trim())
          .filter(Boolean),
        "deformed hands",
        "extra limbs",
        "warped anatomy"
      ].filter((v, idx, arr) => arr.indexOf(v) === idx)
    : [
        "deformed hands",
        "extra limbs",
        "warped anatomy",
        "gibberish watermark text",
        "muddy over-sharpened halo"
      ];

  const materialLighting: MaterialLightingPlan = {
    materials: isGraphic
      ? ["Crisp vector matte ink", "Subtle tonal gradient", "High-contrast typography edges"]
      : ["Tactile organic micro-grain", "Realistic specular highlights", "Subsurface depth"],
    lighting_rig: body.structured_prompt?.lighting?.trim() || "Sculpted 45deg key light paired with cool atmospheric rim separation",
    lens_and_sensor: body.structured_prompt?.lens?.trim() || cameraFraming,
    micro_texture_cues: ["Zero plastic smoothing", "Authentic surface pores/weave/grain"],
    negative_constraints: negativeList
  };

  const masterPromptEn =
    cls.detected_language === "English"
      ? `${rawPrompt}. ${styleDirection}. Framed with ${cameraFraming}.`
      : `High-detail visual realization of (${cls.detected_language} prompt: ${rawPrompt}). ${styleDirection}. ${cameraFraming}.`;

  const compiled = compileProviderPrompts({
    masterPromptEn,
    thinkingMode,
    intent: cls.intent,
    sceneGraph,
    subjects,
    materialLighting,
    typography,
    brandHexColors: body.brand_hex_colors,
    structuredPrompt: body.structured_prompt
  });

  const directorPlan =
    `[${thinkingMode}] Intent=${cls.intent} (${cls.detected_language}) | Framing=${cameraFraming} | ` +
    `Light=${sceneGraph.light_sources[0].direction} | NegativeSpace=${sceneGraph.negative_space_zones.join(", ")}`;

  const rubric = [
    "Subject silhouette and focal clarity match prompt intent",
    cls.requires_species_anatomy_lock ? "Species anatomy, limb count, and natural proportions are accurate" : "Natural proportions and zero distorted hands/features",
    typography.has_text_requirement ? "All requested headline/label wording is spelled verbatim without gibberish" : "Zero unwanted text, watermarks, or signatures",
    "Key light, reflections, and grounded contact shadows agree physically",
    body.background === "transparent" ? "True alpha transparency with clean foreground edge matte" : "Rich dynamic range without clipped highlights"
  ];

  const trace = buildSymmetricThinkingTrace({
    modality: "image",
    prompt: rawPrompt,
    tier,
    plannerEngineUsed: "Deterministic Visual Director",
    subjectId,
    lightingSummary: materialLighting.lighting_rig,
    extraBrief: directorPlan
  });

  return {
    thinking_mode: thinkingMode,
    thinking_tier: tier,
    thinking_trace: trace,
    detected_language: cls.detected_language,
    intent: cls.intent,
    creative_brief: {
      title: rawPrompt.slice(0, 64),
      subject_intent: rawPrompt,
      style_direction: styleDirection,
      camera_framing: cameraFraming,
      mood: "Calibrated visual impact"
    },
    director_plan: directorPlan,
    scene_graph: sceneGraph,
    subjects,
    material_lighting: materialLighting,
    typography,
    master_prompt_en: masterPromptEn,
    negative_prompt: materialLighting.negative_constraints.join(", "),
    compiled_prompts: compiled,
    quality_rubric: rubric,
    think_engine_used: "Deterministic Visual Director"
  };
}

export async function runVisualThinkingDirector(
  body: ImagePlanRequestBody,
  env: GatewayEnv,
  runtime: FailoverRuntimeOptions = {}
): Promise<CarbonImageBlueprint> {
  let baseline = buildDeterministicBlueprint(body);
  const indicDetected = detectIndicScript(body.prompt);
  if (indicDetected) {
    const tr = await translateIndicPromptToEnglish(body.prompt, env, {
      preserveExactText: body.exact_text
    });
    if (tr.was_translated && tr.translated_text) {
      const translatedMaster = `${tr.translated_text}. ${baseline.creative_brief.style_direction}. ${baseline.creative_brief.camera_framing}.`;
      baseline = {
        ...baseline,
        master_prompt_en: translatedMaster,
        compiled_prompts: compileProviderPrompts({
          masterPromptEn: translatedMaster,
          thinkingMode: baseline.thinking_mode,
          intent: baseline.intent,
          sceneGraph: baseline.scene_graph,
          subjects: baseline.subjects,
          materialLighting: baseline.material_lighting,
          typography: baseline.typography,
          brandHexColors: body.brand_hex_colors,
          structuredPrompt: body.structured_prompt
        })
      };
    }
  }
  const configured = listConfiguredProviders(env);
  if (configured.length === 0) {
    return baseline;
  }

  const thinkingMode = baseline.thinking_mode;
  const tier = normalizeThinkingTier(body.thinking_tier, thinkingMode);
  const effort = mapThinkingTierToLlmEffort(tier);

  try {
    const resp = await handleChatCompletionsWithFailover(
      {
        model: "auto",
        stream: false,
        temperature: tier === "L1_HIGH_BASELINE" ? 0.35 : 0.45,
        max_tokens: effort === "high" ? 1300 : 800,
        reasoning_effort: effort,
        response_format: { type: "json_object" },
        messages: [
          {
            role: "system",
            content:
              "You are the Carbon Fusion Image Director & 7-Tier Visual Thinking Brain inside LUMINA APEX-X. " +
              "Translate non-English prompts cleanly into rich English visual specifications while keeping any quoted exact_text verbatim in its original script. " +
              "Never use paid image APIs—output STRICT JSON only matching this schema: " +
              '{"master_prompt_en":"...","director_plan":"...","style_direction":"...","camera_framing":"...","lighting_rig":"...","materials":["..."],"negative_prompt":"..."}'
          },
          {
            role: "user",
            content:
              `ThinkingTier=${tier} (${thinkingMode}), Intent=${baseline.intent}, Aspect=${body.aspect_ratio ?? "1:1"}, ` +
              `Resolution=${body.resolution ?? "1K"}, Background=${body.background ?? "opaque"}, ` +
              `ExactText=${JSON.stringify(baseline.typography.blocks.map((b) => b.exact_text))}, ` +
              `Prompt=${JSON.stringify(body.prompt.trim())}`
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

    if (!resp.ok) return baseline;
    const data = (await resp.json()) as {
      provider?: string;
      choices?: Array<{ message?: { content?: string } }>;
    };
    const raw = data.choices?.[0]?.message?.content ?? "";
    const s = raw.indexOf("{");
    const e = raw.lastIndexOf("}");
    if (s < 0 || e <= s) return baseline;

    const parsed = JSON.parse(raw.slice(s, e + 1)) as Partial<{
      master_prompt_en: string;
      director_plan: string;
      style_direction: string;
      camera_framing: string;
      lighting_rig: string;
      materials: string[];
      negative_prompt: string;
    }>;

    const masterPromptEn =
      typeof parsed.master_prompt_en === "string" && parsed.master_prompt_en.trim().length >= 16
        ? parsed.master_prompt_en.trim().slice(0, 1800)
        : baseline.master_prompt_en;

    const materialLighting: MaterialLightingPlan = {
      ...baseline.material_lighting,
      lighting_rig:
        typeof parsed.lighting_rig === "string" && parsed.lighting_rig.trim()
          ? parsed.lighting_rig.trim().slice(0, 220)
          : baseline.material_lighting.lighting_rig,
      materials:
        Array.isArray(parsed.materials) && parsed.materials.length > 0
          ? parsed.materials.map(String).filter(Boolean).slice(0, 6)
          : baseline.material_lighting.materials
    };

    const compiled = compileProviderPrompts({
      masterPromptEn,
      thinkingMode,
      intent: baseline.intent,
      sceneGraph: baseline.scene_graph,
      subjects: baseline.subjects,
      materialLighting,
      typography: baseline.typography,
      brandHexColors: body.brand_hex_colors,
      structuredPrompt: body.structured_prompt
    });

    const resolvedDirectorPlan =
      typeof parsed.director_plan === "string" && parsed.director_plan.trim()
        ? parsed.director_plan.trim().slice(0, 320)
        : baseline.director_plan;
    const thinkEngineUsed = `Free LLM (${data.provider ?? "failover"}) + Visual Director`;
    const trace = buildSymmetricThinkingTrace({
      modality: "image",
      prompt: body.prompt.trim(),
      tier,
      plannerEngineUsed: thinkEngineUsed,
      subjectId: baseline.subjects[0]?.subject_id,
      lightingSummary: materialLighting.lighting_rig,
      extraBrief: resolvedDirectorPlan
    });

    return {
      ...baseline,
      thinking_tier: tier,
      thinking_trace: trace,
      creative_brief: {
        ...baseline.creative_brief,
        style_direction:
          typeof parsed.style_direction === "string" && parsed.style_direction.trim()
            ? parsed.style_direction.trim().slice(0, 220)
            : baseline.creative_brief.style_direction,
        camera_framing:
          typeof parsed.camera_framing === "string" && parsed.camera_framing.trim()
            ? parsed.camera_framing.trim().slice(0, 220)
            : baseline.creative_brief.camera_framing
      },
      director_plan: resolvedDirectorPlan,
      material_lighting: materialLighting,
      master_prompt_en: masterPromptEn,
      negative_prompt:
        typeof parsed.negative_prompt === "string" && parsed.negative_prompt.trim()
          ? parsed.negative_prompt.trim().slice(0, 360)
          : baseline.negative_prompt,
      compiled_prompts: compiled,
      think_engine_used: thinkEngineUsed
    };
  } catch {
    return baseline;
  }
}
