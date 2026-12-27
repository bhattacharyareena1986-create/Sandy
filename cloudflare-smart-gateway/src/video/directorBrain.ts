/**
 * Carbon Fusion Video Thinking Brain (Stage 1 Intent Classifier + Stage 2 4D Spatio-Temporal Director).
 * Runs exclusively on FREE configured text/vision keys (Gemini / Groq / OpenRouter / NVIDIA)
 * with zero video-API spend and deterministic structural repair fallback.
 */

import { handleChatCompletionsWithFailover, type FailoverRuntimeOptions } from "../failover.js";
import { listConfiguredProviders, type GatewayEnv } from "../providers.js";
import {
  buildSymmetricThinkingTrace,
  mapThinkingTierToLlmEffort,
  normalizeThinkingTier
} from "../fusion/thinking.js";
import type {
  CompiledProviderPrompts,
  ContinuityBible,
  DirectorBlueprint,
  DirectorShot,
  ReferenceMediaInput,
  VideoAspectRatio,
  VideoIntent,
  VideoPlanRequestBody,
  VideoResolutionTier
} from "./types.js";

const VALID_ASPECTS: VideoAspectRatio[] = ["16:9", "9:16", "1:1", "4:3", "3:4", "21:9"];
const VALID_RES: VideoResolutionTier[] = ["360p", "480p", "720p", "1080p", "4k"];

export function sanitizeNaturalLanguagePrompt(raw: string): string {
  return raw
    .replace(/<\s*\/?\s*(?:FIRST_FRAME|LAST_FRAME|IMAGE_REF_\d+|VIDEO_REF_\d+|AUDIO_REF_\d+)\s*>/gi, " ")
    .replace(/\s+/g, " ")
    .trim();
}

export function classifyVideoIntent(req: VideoPlanRequestBody): {
  intent: VideoIntent;
  durationSec: number;
  aspectRatio: VideoAspectRatio;
  resolutionTier: VideoResolutionTier;
  includeAudio: boolean;
} {
  const refs = Array.isArray(req.references) ? req.references : [];
  const hasPreviousVideo =
    refs.some((r) => r.role === "previous_video" || r.type === "video") ||
    Boolean(req.previous_interaction_id?.trim());
  const hasFirstFrame = refs.some((r) => r.role === "first_frame");
  const hasLastFrame = refs.some((r) => r.role === "last_frame");
  const imageCount = refs.filter((r) => r.type === "image").length;
  const lower = (req.prompt ?? "").toLowerCase();

  const rawDuration =
    typeof req.duration_sec === "number" && Number.isFinite(req.duration_sec)
      ? Math.round(req.duration_sec)
      : hasFirstFrame && hasLastFrame
        ? 6
        : 10;
  const durationSec = Math.max(3, Math.min(60, rawDuration));

  const rawAspect = (req.aspect_ratio ?? "16:9").trim() as VideoAspectRatio;
  const aspectRatio: VideoAspectRatio = VALID_ASPECTS.includes(rawAspect) ? rawAspect : "16:9";

  const rawRes = (req.resolution ?? "720p").trim().toLowerCase() as VideoResolutionTier;
  const resolutionTier: VideoResolutionTier = VALID_RES.includes(rawRes) ? rawRes : "720p";

  const includeAudio =
    typeof req.include_audio === "boolean"
      ? req.include_audio
      : /\b(speak|says|dialogue|voice|music|sfx|roar|thunder|soundtrack|whisper)\b/.test(lower);

  let intent: VideoIntent;
  if (req.free_plan_mode) {
    intent = "FREE_STORYBOARD_PLAN";
  } else if (req.is_extension || (hasPreviousVideo && /\b(extend|continue|next shot|afterward)\b/.test(lower))) {
    intent = "VIDEO_EXTENSION";
  } else if (req.is_edit || (Boolean(req.previous_interaction_id?.trim()) && /\b(change|replace|remove|edit|adjust|make it)\b/.test(lower))) {
    intent = "CONVERSATIONAL_EDIT";
  } else if (hasFirstFrame && hasLastFrame) {
    intent = "FIRST_LAST_FRAME";
  } else if (imageCount >= 2 || refs.length >= 2) {
    intent = "MULTI_REF_CONSISTENCY";
  } else if (imageCount === 1) {
    intent = "IMAGE_TO_VIDEO";
  } else if (durationSec >= 18 || /\b(shot 1|scene 1|multi-shot|sequence|montage|chapter)\b/.test(lower)) {
    intent = "MULTI_SHOT_FILM";
  } else {
    intent = "TEXT_TO_VIDEO";
  }

  return { intent, durationSec, aspectRatio, resolutionTier, includeAudio };
}

export function compileProviderPrompts(params: {
  rawPrompt: string;
  bible: ContinuityBible;
  shots: DirectorShot[];
  references: ReferenceMediaInput[];
  includeAudio: boolean;
  isPreviousVideoContinuation: boolean;
}): CompiledProviderPrompts {
  const cleanPrompt = sanitizeNaturalLanguagePrompt(params.rawPrompt).slice(0, 12_000);
  const shotSummary = params.shots
    .map(
      (s) =>
        `[${s.duration_sec}s ${s.camera_movement}] ${s.subject_action}. Physics: ${s.physics_constraints}.${
          s.dialogue_with_speaker ? ` Dialogue: ${s.dialogue_with_speaker}.` : ""
        }${params.includeAudio && s.sfx_and_ambience ? ` Sound: ${s.sfx_and_ambience}.` : ""}`
    )
    .join(" ");

  const bibleNote = `Continuity: ${params.bible.character_sheets.concat(params.bible.creature_or_object_anatomy).join("; ")}. Lighting: ${params.bible.environment_lighting}. Palette: ${params.bible.color_palette}. Lens: ${params.bible.lens_and_film_look}.`;

  // 1. Gemini Omni 1.2 Flash — PURE natural language up to 12,000 chars (NO <FIRST_FRAME> / <IMAGE_REF_*> tags!)
  const hasFirstLast =
    params.references.some((r) => r.role === "first_frame") &&
    params.references.some((r) => r.role === "last_frame");
  const omniTransitionLead = hasFirstLast
    ? "Smoothly animate from the opening reference frame to the closing reference frame while preserving anatomy and lighting. "
    : params.references.some((r) => r.type === "image")
      ? "Use the attached reference images naturally to keep character identity, textures, and wardrobe locked. "
      : "";
  const gemini_omni = sanitizeNaturalLanguagePrompt(`${omniTransitionLead}${cleanPrompt}. ${bibleNote} ${shotSummary}`).slice(0, 12_000);

  // 2. Kling 4.5 Preview — Rich multi-beat script up to 52,000 English characters
  const kling = sanitizeNaturalLanguagePrompt(
    `Cinematic Master Direction: ${cleanPrompt}\n${bibleNote}\n` +
      params.shots
        .map(
          (s, idx) =>
            `Shot ${idx + 1} (${s.duration_sec}s): Camera=${s.camera_movement}; Action=${s.subject_action}; Physics=${s.physics_constraints}; Transition=${s.transition_to_next}${
              s.dialogue_with_speaker ? `; Dialogue=${s.dialogue_with_speaker}` : ""
            }${params.includeAudio && s.sfx_and_ambience ? `; Audio=${s.sfx_and_ambience}` : ""}`
        )
        .join("\n")
  ).slice(0, 52_000);

  // 3. Meta Muse Video 2 — @Image1.. / @Video1.. / @Audio1.. + "the previous video"
  const imgRefs = params.references.filter((r) => r.type === "image");
  const vidRefs = params.references.filter((r) => r.type === "video");
  const audRefs = params.references.filter((r) => r.type === "audio");
  const refTags: string[] = [];
  imgRefs.forEach((_, idx) => refTags.push(`preserving the subject and style of @Image${idx + 1}`));
  vidRefs.forEach((_, idx) => refTags.push(`referencing motion cues from @Video${idx + 1}`));
  if (params.isPreviousVideoContinuation) {
    refTags.unshift("continuing seamlessly from the previous video");
  } else if (audRefs.length > 0) {
    // Only mention @Audio1 safely when NOT combined with previous_video
    refTags.push(`synchronized to dialogue/sound in @Audio1`);
  }
  const museRaw =
    (refTags.length > 0 ? `${refTags.join(", ")}. ` : "") +
    `${cleanPrompt}. ${bibleNote} ${shotSummary}`;
  // Never emit the forbidden phrase alongside previous_video
  const meta_muse = (
    params.isPreviousVideoContinuation
      ? museRaw.replace(/copy the audio from @Audio\d+ as is/gi, "continue natural ambient sound")
      : museRaw
  ).slice(0, 4_000);

  // 4. ByteDance Seedance 2.6 — Multi-reference motion & choreography
  const seedance = sanitizeNaturalLanguagePrompt(
    `${cleanPrompt}. Fluid temporal choreography with high dynamic consistency. ${bibleNote} ${shotSummary}`
  ).slice(0, 4_000);

  // 5. Alibaba Wan 3.0 — Physical lens/lighting + native audio cue
  const wan = sanitizeNaturalLanguagePrompt(
    `${cleanPrompt}. ${bibleNote} ${shotSummary}`
  ).slice(0, 3_000);

  // 6. Google Veo 3.1 GA — High-precision 4/6/8s clip prompt
  const veo = sanitizeNaturalLanguagePrompt(
    `${cleanPrompt}. ${params.bible.lens_and_film_look}, ${params.bible.environment_lighting}. ${params.shots[0]?.camera_movement ?? "Cinematic dolly"}: ${params.shots[0]?.subject_action ?? cleanPrompt}.`
  ).slice(0, 4_000);

  // 7. Hugging Face LTX-2.5 / Wan2.2 — Native audio + temporal continuity
  const huggingface = sanitizeNaturalLanguagePrompt(
    `${cleanPrompt}. ${params.bible.lens_and_film_look}. ${params.bible.environment_lighting}. ${shotSummary}`
  ).slice(0, 12_000);

  // 8. OpenAI Sora 2 / Sora 2 Pro — Beat-aligned camera, lighting & synced sound cues
  const sora = sanitizeNaturalLanguagePrompt(
    `${cleanPrompt}. ${params.bible.lens_and_film_look}. ${params.bible.environment_lighting}. ${shotSummary}`
  ).slice(0, 4_000);

  return {
    gemini_omni,
    kling,
    meta_muse,
    seedance,
    wan,
    veo,
    huggingface,
    sora
  };
}

function buildDeterministicShots(
  cleanPrompt: string,
  durationSec: number,
  includeAudio: boolean
): DirectorShot[] {
  const shotCount = durationSec <= 8 ? 2 : durationSec <= 18 ? 3 : 4;
  const baseDur = Math.floor(durationSec / shotCount);
  const remainder = durationSec - baseDur * shotCount;
  const movements = [
    "24mm wide establishing push-in",
    "50mm eye-level lateral tracking dolly",
    "85mm shallow-depth close-up orbit",
    "crane rise revealing full environment scale"
  ];
  const physics = [
    "natural gravity, drifting atmospheric dust motes, subtle wind cloth/foliage drag",
    "coherent weight transfer, realistic surface specular highlights, fluid fur/hair micro-motion",
    "crisp eye-line lock, natural breathing cadence, continuous directional shadows",
    "sweeping depth parallax, lingering atmospheric mist, smooth motion blur"
  ];

  const shots: DirectorShot[] = [];
  for (let i = 0; i < shotCount; i++) {
    const dur = baseDur + (i === shotCount - 1 ? remainder : 0);
    shots.push({
      shot_id: i + 1,
      duration_sec: Math.max(1, dur),
      camera_movement: movements[i % movements.length],
      subject_action:
        i === 0
          ? `Opening beat establishing core scene: ${cleanPrompt}`
          : i === shotCount - 1
            ? `Climax & lingering hero resolve completing: ${cleanPrompt}`
            : `Continuous mid-action beat advancing: ${cleanPrompt}`,
      physics_constraints: physics[i % physics.length],
      dialogue_with_speaker: "",
      sfx_and_ambience: includeAudio ? "Natural environmental foley and subtle cinematic underscore" : "Silent",
      transition_to_next: i === shotCount - 1 ? "Hold final frame cleanly" : "Seamless match-cut motion bridge"
    });
  }
  return shots;
}

function tryParseDirectorJson(raw: string): Partial<{
  title: string;
  continuity_bible: Partial<ContinuityBible>;
  shots: Array<Partial<DirectorShot>>;
}> | null {
  const trimmed = raw.trim();
  const start = trimmed.indexOf("{");
  const end = trimmed.lastIndexOf("}");
  if (start < 0 || end <= start) return null;
  try {
    return JSON.parse(trimmed.slice(start, end + 1));
  } catch {
    return null;
  }
}

export async function runVideoDirectorBrain(
  req: VideoPlanRequestBody,
  env: GatewayEnv,
  runtime: FailoverRuntimeOptions = {}
): Promise<DirectorBlueprint> {
  const classified = classifyVideoIntent(req);
  const refs = Array.isArray(req.references) ? req.references : [];
  const cleanPrompt = sanitizeNaturalLanguagePrompt(req.prompt ?? "Cinematic AI video scene");
  const isPrevVideo =
    refs.some((r) => r.role === "previous_video") || Boolean(req.previous_interaction_id?.trim());

  let title = cleanPrompt.slice(0, 64) || "Carbon Fusion Sequence";
  let bible: ContinuityBible = {
    character_sheets: ["Primary subject anatomy, proportions, expression, and wardrobe remain locked across all beats."],
    creature_or_object_anatomy: ["Consistent texture topology, fur/surface detail, and physical silhouettes across frames."],
    environment_lighting: "Golden cinematic volumetric key light with subtle cool rim separation",
    color_palette: "Rich filmic shadows, natural skin/fur tones, luminous highlights",
    lens_and_film_look: "35mm anamorphic cinema lens, T2.0 shallow depth of field, 24fps film grain"
  };
  let shots = buildDeterministicShots(cleanPrompt, classified.durationSec, classified.includeAudio);
  let plannerProvider = "carbon-deterministic";
  let plannerModel = "4d-director-blueprint-v1";
  let plannerMode: "LIVE_ENSEMBLE_LLM" | "DETERMINISTIC_BLUEPRINT" = "DETERMINISTIC_BLUEPRINT";

  const thinkingTier = normalizeThinkingTier(req.thinking_tier, "CRITICAL_VISUAL");
  const reasoningEffort = mapThinkingTierToLlmEffort(thinkingTier);
  const configuredFreeProviders = listConfiguredProviders(env);
  if (configuredFreeProviders.length > 0 && req.prompt?.trim()) {
    try {
      const systemPrompt =
        "You are the Carbon Fusion 7-Tier 4D Spatio-Temporal Video Director Brain for Sandy OS (CHRONOS APEX-V). " +
        "Return STRICT JSON ONLY (no markdown, no explanation) matching: " +
        '{"title":"short title","continuity_bible":{"character_sheets":["..."],"creature_or_object_anatomy":["..."],"environment_lighting":"...","color_palette":"...","lens_and_film_look":"..."},"shots":[{"shot_id":1,"duration_sec":4,"camera_movement":"...","subject_action":"...","physics_constraints":"...","dialogue_with_speaker":"...","sfx_and_ambience":"...","transition_to_next":"..."}]}. ' +
        "Never include XML tags like <FIRST_FRAME>. Keep exact sum of shot duration_sec equal to target duration.";

      const userPrompt =
        `Prompt: ${cleanPrompt}\nThinkingTier: ${thinkingTier}\nIntent: ${classified.intent}\nTarget Duration: ${classified.durationSec}s\n` +
        `Aspect Ratio: ${classified.aspectRatio}\nInclude Audio: ${classified.includeAudio}\n` +
        `Reference Count: ${refs.length} (images=${refs.filter((r) => r.type === "image").length}, videos=${refs.filter((r) => r.type === "video").length}, audio=${refs.filter((r) => r.type === "audio").length}).`;

      const llmResp = await handleChatCompletionsWithFailover(
        {
          model: "auto",
          stream: false,
          temperature: thinkingTier === "L1_HIGH_BASELINE" ? 0.35 : 0.45,
          max_tokens: reasoningEffort === "high" ? 2400 : 1800,
          reasoning_effort: reasoningEffort,
          response_format: { type: "json_object" },
          messages: [
            { role: "system", content: systemPrompt },
            { role: "user", content: userPrompt }
          ]
        },
        env,
        {
          fetchFn: runtime.fetchFn,
          nowFn: runtime.nowFn,
          attemptTimeoutMs: runtime.attemptTimeoutMs ?? 12_000
        }
      );

      if (llmResp.ok) {
        const rawJson = (await llmResp.json()) as {
          choices?: Array<{ message?: { content?: string } }>;
        };
        const content = rawJson.choices?.[0]?.message?.content ?? "";
        const parsed = tryParseDirectorJson(content);
        if (parsed) {
          if (typeof parsed.title === "string" && parsed.title.trim()) {
            title = sanitizeNaturalLanguagePrompt(parsed.title).slice(0, 80);
          }
          if (parsed.continuity_bible) {
            const cb = parsed.continuity_bible;
            bible = {
              character_sheets:
                Array.isArray(cb.character_sheets) && cb.character_sheets.length > 0
                  ? cb.character_sheets.map((x) => String(x)).slice(0, 6)
                  : bible.character_sheets,
              creature_or_object_anatomy:
                Array.isArray(cb.creature_or_object_anatomy) && cb.creature_or_object_anatomy.length > 0
                  ? cb.creature_or_object_anatomy.map((x) => String(x)).slice(0, 6)
                  : bible.creature_or_object_anatomy,
              environment_lighting:
                typeof cb.environment_lighting === "string" && cb.environment_lighting.trim()
                  ? cb.environment_lighting.trim()
                  : bible.environment_lighting,
              color_palette:
                typeof cb.color_palette === "string" && cb.color_palette.trim()
                  ? cb.color_palette.trim()
                  : bible.color_palette,
              lens_and_film_look:
                typeof cb.lens_and_film_look === "string" && cb.lens_and_film_look.trim()
                  ? cb.lens_and_film_look.trim()
                  : bible.lens_and_film_look
            };
          }
          if (Array.isArray(parsed.shots) && parsed.shots.length > 0) {
            const cleanedShots: DirectorShot[] = parsed.shots.slice(0, 8).map((s, idx) => ({
              shot_id: idx + 1,
              duration_sec:
                typeof s.duration_sec === "number" && Number.isFinite(s.duration_sec) && s.duration_sec >= 1
                  ? Math.round(s.duration_sec)
                  : Math.max(2, Math.round(classified.durationSec / parsed.shots!.length)),
              camera_movement:
                typeof s.camera_movement === "string" && s.camera_movement.trim()
                  ? sanitizeNaturalLanguagePrompt(s.camera_movement)
                  : "Cinematic smooth dolly",
              subject_action:
                typeof s.subject_action === "string" && s.subject_action.trim()
                  ? sanitizeNaturalLanguagePrompt(s.subject_action)
                  : cleanPrompt,
              physics_constraints:
                typeof s.physics_constraints === "string" && s.physics_constraints.trim()
                  ? sanitizeNaturalLanguagePrompt(s.physics_constraints)
                  : "Natural physical motion & lighting consistency",
              dialogue_with_speaker:
                typeof s.dialogue_with_speaker === "string" ? s.dialogue_with_speaker.trim() : "",
              sfx_and_ambience:
                typeof s.sfx_and_ambience === "string" && s.sfx_and_ambience.trim()
                  ? s.sfx_and_ambience.trim()
                  : classified.includeAudio
                    ? "Natural cinematic soundscape"
                    : "Silent",
              transition_to_next:
                typeof s.transition_to_next === "string" && s.transition_to_next.trim()
                  ? s.transition_to_next.trim()
                  : "Smooth visual bridge"
            }));
            shots = cleanedShots;
          }
          plannerProvider = llmResp.headers.get("X-Gateway-Provider") ?? configuredFreeProviders[0];
          plannerModel = llmResp.headers.get("X-Gateway-Model") ?? "free-llm-director";
          plannerMode = "LIVE_ENSEMBLE_LLM";
        }
      }
    } catch {
      // Deterministic blueprint fallback remains intact with $0.00 cost.
    }
  }

  const compiled_prompts = compileProviderPrompts({
    rawPrompt: cleanPrompt,
    bible,
    shots,
    references: refs,
    includeAudio: classified.includeAudio,
    isPreviousVideoContinuation: isPrevVideo
  });

  const thinking_trace = buildSymmetricThinkingTrace({
    modality: "video",
    prompt: cleanPrompt,
    tier: thinkingTier,
    plannerEngineUsed: `${plannerMode} (${plannerProvider})`,
    lightingSummary: bible.environment_lighting,
    extraBrief: `${title} • ${shots.length} shots • ${classified.durationSec}s @ ${classified.resolutionTier}`
  });

  return {
    title,
    intent: classified.intent,
    aspect_ratio: classified.aspectRatio,
    target_duration_sec: classified.durationSec,
    resolution_tier: classified.resolutionTier,
    include_audio: classified.includeAudio,
    thinking_tier: thinkingTier,
    thinking_trace,
    continuity_bible: bible,
    shots,
    compiled_prompts,
    planner_provider: plannerProvider,
    planner_model: plannerModel,
    planner_mode: plannerMode
  };
}
