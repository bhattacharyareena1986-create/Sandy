/**
 * Carbon Fusion Image Request Handlers (Cloudflare Worker endpoints /v1/image/*).
 *  - GET  /v1/image/providers
 *  - POST /v1/image/plan
 *  - POST /v1/image/generate
 *  - POST /v1/image/edit
 *  - POST /v1/image/evaluate
 */

import type { FailoverRuntimeOptions } from "../failover.js";
import { collectAllConfiguredSecrets, type GatewayEnv } from "../providers.js";
import { jsonResponse, redactSecrets } from "../security.js";
import { sha256Hex } from "../verificationPipeline.js";
import type { ImageAdapterEditParams, ImageAdapterGenerateParams, ImageAdapterResult } from "./adapters/adapterTypes.js";
import {
  CLOUDFLARE_NEURONS_EXHAUSTED_CODE,
  CloudflareNeuronsExhaustedError,
  generateWithCloudflareFlux,
  inpaintWithDreamShaperLcm,
  isCloudflareNeuronExhaustionError
} from "./adapters/cloudflareFlux.js";
import { recordDailyNeuronUsage } from "../quota.js";
import { editWithBflFlux, generateWithBflFlux } from "./adapters/fluxBfl.js";
import { editWithIdeogram46, generateWithIdeogram46 } from "./adapters/ideogram46.js";
import { generateWithKlingImage4 } from "./adapters/klingImage.js";
import { generateWithMetaMuseImage2 } from "./adapters/metaMuse.js";
import { editWithNanoBanana3, generateWithNanoBanana3, NanoBananaUpstreamError } from "./adapters/nanoBanana3.js";
import { editWithOpenAiGptImage26, generateWithOpenAiGptImage26 } from "./adapters/openaiImage.js";
import { editWithRecraft, generateWithRecraft } from "./adapters/recraft.js";
import { generateWithSeedream } from "./adapters/seedream.js";
import { estimateImageCost, validatePaidImageApproval } from "./costEstimator.js";
import { runVisualThinkingDirector } from "./director.js";
import { runImageQaAudit } from "./qaEvaluator.js";
import {
  buildImageProviderCatalog,
  classifyImageUpstreamFailure,
  resolveProviderFromRoutingMode,
  scoreImageProviders,
  sharedImageCircuitBreaker
} from "./router.js";
import type {
  CarbonImageBlueprint,
  GeneratedImageArtifact,
  ImageEditRequestBody,
  ImageEvaluateRequestBody,
  ImageGenerateRequestBody,
  ImagePlanRequestBody,
  ImageProviderId
} from "./types.js";

function buildLightweightVariants(
  modelId: string,
  latencyMs: number,
  artifacts: GeneratedImageArtifact[],
  requestMeta?: Record<string, unknown>
) {
  return artifacts.map((art, idx) => {
    const mime = art.mime_type || "image/png";
    return {
      id: `${modelId}:${idx}`,
      model: modelId,
      model_id: modelId,
      latency_ms: latencyMs,
      width: art.width ?? (typeof requestMeta?.width === "number" ? requestMeta.width : undefined),
      height: art.height ?? (typeof requestMeta?.height === "number" ? requestMeta.height : undefined),
      mime_type: mime,
      mimeType: mime,
      artifact_index: idx,
      artifactIndex: idx
    };
  });
}

function extractHttpStatusFromError(err: unknown): number | undefined {
  if (err instanceof NanoBananaUpstreamError && typeof err.httpStatus === "number") {
    return err.httpStatus;
  }
  if (err && typeof err === "object") {
    const anyErr = err as { httpStatus?: unknown; status?: unknown; statusCode?: unknown };
    for (const candidate of [anyErr.httpStatus, anyErr.status, anyErr.statusCode]) {
      if (typeof candidate === "number" && candidate >= 100 && candidate <= 599) return candidate;
    }
  }
  const msg = err instanceof Error ? err.message : String(err ?? "");
  const match = msg.match(/\bHTTP\s+([45]\d{2})\b/i) ?? msg.match(/\bstatus\s*[:=]\s*([45]\d{2})\b/i);
  if (match) {
    const parsed = Number(match[1]);
    if (Number.isFinite(parsed)) return parsed;
  }
  return undefined;
}

function isCascadeableImageFailure(err: unknown, httpStatus?: number): boolean {
  const msg = err instanceof Error ? err.message : String(err ?? "");
  if (httpStatus === 401) return false;
  if (/invalid api key|unauthorized|wrapped raster|fake svg|validation/i.test(msg)) return false;
  if (err instanceof CloudflareNeuronsExhaustedError || isCloudflareNeuronExhaustionError(err)) return true;
  if (httpStatus === 429 || httpStatus === 402 || httpStatus === 404 || httpStatus === 410) return true;
  if (typeof httpStatus === "number" && httpStatus >= 500 && httpStatus <= 599) return true;
  const cls = classifyImageUpstreamFailure(err, httpStatus);
  return cls === "QUOTA_EXHAUSTED" || cls === "DEPRECATED_OR_GONE";
}

function tierUsedForImageProvider(provider: ImageProviderId): string {
  if (provider === "cloudflare_flux") return "TIER_4_FREE_FLOOR";
  if (provider === "openai_gpt_image" || provider === "flux_bfl" || provider === "nano_banana_3") {
    return "TIER_1_FRONTIER_PRO";
  }
  return "TIER_2_SPECIALIST_CLOUD";
}

function buildNeuronsExhaustedResponse(
  modelId: string,
  message: string,
  env: GatewayEnv,
  authHeaders: Record<string, string>
): Response {
  const safeMsg = redactSecrets(message, collectAllConfiguredSecrets(env));
  return jsonResponse(
    {
      error: {
        code: CLOUDFLARE_NEURONS_EXHAUSTED_CODE,
        type: "rate_limit_exceeded",
        message: safeMsg,
        provider: "cloudflare_flux",
        model_id: modelId,
        reset_utc: "00:00 UTC",
        retryable_fallback: "pollinations_or_byok"
      }
    },
    429,
    authHeaders
  );
}

function resolveCompiledPrompt(
  provider: ImageProviderId,
  rawPrompt: string,
  blueprint?: CarbonImageBlueprint
): { prompt: string; complexity?: "low" | "medium" | "high"; quality?: "low" | "medium" | "high" | "xhigh" | "max" | "auto"; magicPrompt?: boolean } {
  if (!blueprint) return { prompt: rawPrompt };
  switch (provider) {
    case "cloudflare_flux":
      return { prompt: blueprint.compiled_prompts.cloudflare_flux };
    case "openai_gpt_image":
      return {
        prompt: blueprint.compiled_prompts.openai_gpt_image.prompt,
        complexity: blueprint.compiled_prompts.openai_gpt_image.complexity,
        quality: blueprint.compiled_prompts.openai_gpt_image.quality
      };
    case "nano_banana_3":
      return { prompt: blueprint.compiled_prompts.nano_banana_3 };
    case "ideogram_4_6":
      return {
        prompt: blueprint.compiled_prompts.ideogram_4_6.prompt,
        magicPrompt: blueprint.compiled_prompts.ideogram_4_6.magic_prompt
      };
    case "flux_bfl":
      return { prompt: blueprint.compiled_prompts.flux_bfl };
    case "recraft":
      return { prompt: blueprint.compiled_prompts.recraft };
    case "meta_muse_image":
      return { prompt: blueprint.compiled_prompts.meta_muse_image };
    case "kling_image":
      return { prompt: blueprint.compiled_prompts.kling_image };
    case "seedream":
      return { prompt: blueprint.compiled_prompts.seedream ?? blueprint.master_prompt_en };
  }
}

async function dispatchGenerate(
  provider: ImageProviderId,
  env: GatewayEnv,
  params: ImageAdapterGenerateParams,
  fetchImpl: typeof fetch
): Promise<ImageAdapterResult> {
  switch (provider) {
    case "cloudflare_flux":
      return generateWithCloudflareFlux(env, params);
    case "openai_gpt_image":
      return generateWithOpenAiGptImage26(env, params, fetchImpl);
    case "nano_banana_3":
      return generateWithNanoBanana3(env, params, fetchImpl);
    case "ideogram_4_6":
      return generateWithIdeogram46(env, params, fetchImpl);
    case "flux_bfl":
      return generateWithBflFlux(env, params, fetchImpl);
    case "recraft":
      return generateWithRecraft(env, params, fetchImpl);
    case "meta_muse_image":
      return generateWithMetaMuseImage2(env, params, fetchImpl);
    case "kling_image":
      return generateWithKlingImage4(env, params, fetchImpl);
    case "seedream":
      return generateWithSeedream(env, params, fetchImpl);
  }
}

async function dispatchEdit(
  provider: ImageProviderId,
  env: GatewayEnv,
  params: ImageAdapterEditParams,
  fetchImpl: typeof fetch
): Promise<ImageAdapterResult> {
  switch (provider) {
    case "openai_gpt_image":
      return editWithOpenAiGptImage26(env, params, fetchImpl);
    case "nano_banana_3":
      return editWithNanoBanana3(env, params, fetchImpl);
    case "ideogram_4_6":
      return editWithIdeogram46(env, params, fetchImpl);
    case "flux_bfl":
      return editWithBflFlux(env, params, fetchImpl);
    case "recraft":
      return editWithRecraft(env, params, fetchImpl);
    case "cloudflare_flux": {
      const hasMask =
        Boolean(params.maskImageBase64?.trim()) ||
        (Array.isArray(params.maskGrayscale) && params.maskGrayscale.length > 0);
      if (hasMask || params.operation === "inpaint") {
        return inpaintWithDreamShaperLcm(env, params);
      }
      const editRefs = [
        { id: "base", role: "composition" as const, image_base64: params.baseImageBase64 },
        ...params.references
      ].slice(0, 10);
      const preferredEditModel =
        params.modelId?.trim().startsWith("@cf/") ? params.modelId.trim() : "@cf/black-forest-labs/flux-2-klein-9b";
      try {
        return await generateWithCloudflareFlux(env, {
          prompt: params.prompt,
          modelId: preferredEditModel,
          aspectRatio: "1:1",
          resolution: "1K",
          outputFormat: "png",
          background: "opaque",
          numberOfImages: 1,
          references: editRefs,
          strength: params.strength,
          negativePrompt: params.negativePrompt,
          disableInternalFallback: false
        });
      } catch (err) {
        if (err instanceof CloudflareNeuronsExhaustedError || isCloudflareNeuronExhaustionError(err)) {
          throw err;
        }
        return generateWithCloudflareFlux(env, {
          prompt: params.prompt,
          modelId: "@cf/black-forest-labs/flux-2-klein-4b",
          aspectRatio: "1:1",
          resolution: "1K",
          outputFormat: "png",
          background: "opaque",
          numberOfImages: 1,
          references: editRefs,
          strength: params.strength,
          negativePrompt: params.negativePrompt
        });
      }
    }
    default:
      throw new Error(`Provider '${provider}' does not support direct edit operation '${params.operation}'.`);
  }
}

export function handleGetImageProviders(
  env: GatewayEnv,
  authHeaders: Record<string, string>
): Response {
  const catalog = buildImageProviderCatalog(env);
  const configuredPaid = catalog.filter((c) => c.tier === "paid_api" && c.configured);
  const tier0Active = Boolean(catalog.find((c) => c.provider === "cloudflare_flux")?.configured);
  return jsonResponse(
    {
      engine: "CARBON_FUSION_IMAGE_INTELLIGENCE",
      tier_0_free_active: tier0Active,
      configured_paid_provider_count: configuredPaid.length,
      providers: catalog,
      billing_policy: {
        tier_0_cost_usd: 0,
        paid_requires_explicit_confirmation: true
      },
      timestamp: new Date().toISOString()
    },
    200,
    authHeaders
  );
}

export async function handlePostImagePlan(
  body: ImagePlanRequestBody,
  env: GatewayEnv,
  authHeaders: Record<string, string>,
  runtime: FailoverRuntimeOptions = {}
): Promise<Response> {
  if (!body || typeof body.prompt !== "string" || body.prompt.trim().length === 0) {
    return jsonResponse(
      { error: { message: "prompt is required and must be non-empty.", type: "invalid_request_error" } },
      400,
      authHeaders
    );
  }

  const nowFn = runtime.nowFn ?? Date.now;
  const blueprint = await runVisualThinkingDirector(body, env, runtime);
  const refs = Array.isArray(body.references) ? body.references : [];
  const resolution = body.resolution ?? "1K";
  const outputFormat = body.output_format ?? (blueprint.intent === "editable_svg" ? "svg" : "png");
  const background =
    body.background ?? (blueprint.intent === "transparent_rgba" ? "transparent" : "opaque");

  const ranked = scoreImageProviders({
    env,
    intent: blueprint.intent,
    resolution,
    outputFormat,
    background,
    references: refs,
    preferredProvider: body.preferred_provider,
    routingMode: body.routing_mode,
    nowMs: nowFn()
  });

  const configuredEligible = ranked.filter((r) => r.configured && r.eligible);
  const costMatrix = ranked.map((r) =>
    estimateImageCost({
      provider: r.provider,
      modelId: r.model_id,
      resolution,
      outputFormat,
      imageCount: body.number_of_images ?? 1
    })
  );

  return jsonResponse(
    {
      engine: "CARBON_FUSION_IMAGE_INTELLIGENCE",
      tier_0_free_available: Boolean(ranked.find((r) => r.provider === "cloudflare_flux" && r.eligible)),
      recommended_provider: configuredEligible[0]?.provider ?? null,
      blueprint,
      ranked_providers: ranked,
      cost_matrix: costMatrix,
      zero_spend_notice:
        configuredEligible[0]?.tier === "tier_0_free"
          ? "Tier 0 Cloudflare Workers AI FLUX & Lucid is active at $0.00. Paid providers require confirmPaidRender=true."
          : "Selected paid image provider requires confirmPaidRender=true before spending API credits."
    },
    200,
    authHeaders
  );
}

export async function handlePostImageGenerate(
  body: ImageGenerateRequestBody,
  env: GatewayEnv,
  authUidHash: string,
  authHeaders: Record<string, string>,
  runtime: FailoverRuntimeOptions = {}
): Promise<Response> {
  if (!body || typeof body.prompt !== "string" || body.prompt.trim().length === 0) {
    return jsonResponse(
      { error: { message: "prompt is required and must be non-empty.", type: "invalid_request_error" } },
      400,
      authHeaders
    );
  }

  const nowFn = runtime.nowFn ?? Date.now;
  const fetchImpl = runtime.fetchFn ?? fetch;
  const refs = Array.isArray(body.references) ? body.references : [];
  const blueprint = body.blueprint ?? (await runVisualThinkingDirector(body, env, runtime));
  const resolution = body.resolution ?? "1K";
  const outputFormat = body.output_format ?? (blueprint.intent === "editable_svg" ? "svg" : "png");
  const background =
    body.background ?? (blueprint.intent === "transparent_rgba" ? "transparent" : "opaque");

  // Parallel Super-Mix / Compare mode (ONLY when explicitly requested via parallel_compare or compare_models)
  if (body.routing_mode === "parallel_compare" || (Array.isArray(body.compare_models) && body.compare_models.length > 0)) {
    const compareStartMs = nowFn();
    const models = (
      body.compare_models && body.compare_models.length > 0
        ? body.compare_models
        : [
            "@cf/black-forest-labs/flux-1-schnell",
            "@cf/black-forest-labs/flux-2-dev",
            "@cf/leonardo/lucid-origin"
          ]
    ).slice(0, 3);

    const settled = await Promise.allSettled(
      models.map(async (modelId) => {
        const mStart = nowFn();
        const out = await generateWithCloudflareFlux(env, {
          prompt: blueprint.compiled_prompts.cloudflare_flux,
          modelId,
          aspectRatio: body.aspect_ratio ?? "1:1",
          resolution: "1K",
          outputFormat: "png",
          background: "opaque",
          numberOfImages: 1,
          references: refs
        });
        return { model_id: modelId, ok: true as const, latency_ms: Math.max(0, nowFn() - mStart), artifacts: out.artifacts };
      })
    );
    const allArtifacts: GeneratedImageArtifact[] = [];
    const variants: Array<Record<string, unknown>> = [];
    const results = settled.map((entry, idx) => {
      if (entry.status === "fulfilled") {
        const firstArt = entry.value.artifacts[0];
        let artifactIndex = allArtifacts.length;
        if (firstArt) {
          artifactIndex = allArtifacts.length;
          allArtifacts.push({ ...firstArt, index: artifactIndex });
          const mime = firstArt.mime_type || "image/png";
          variants.push({
            id: `${entry.value.model_id}:${artifactIndex}`,
            model: entry.value.model_id,
            model_id: entry.value.model_id,
            latency_ms: entry.value.latency_ms,
            width: firstArt.width,
            height: firstArt.height,
            mime_type: mime,
            mimeType: mime,
            artifact_index: artifactIndex,
            artifactIndex
          });
        }
        return {
          model_id: entry.value.model_id,
          ok: true as const,
          latency_ms: entry.value.latency_ms,
          artifact_index: artifactIndex
        };
      }
      const err = entry.reason;
      return {
        model_id: models[idx],
        ok: false as const,
        error: redactSecrets(err instanceof Error ? err.message : String(err), collectAllConfiguredSecrets(env))
      };
    });
    const anyOk = results.some((r) => r.ok);
    const allNeuronsExhausted =
      !anyOk &&
      settled.length > 0 &&
      settled.every((entry) => entry.status === "rejected" && isCloudflareNeuronExhaustionError(entry.reason));
    if (allNeuronsExhausted) {
      const firstReason = settled[0]?.status === "rejected" ? settled[0].reason : null;
      return buildNeuronsExhaustedResponse(
        models[0] ?? "@cf/black-forest-labs/flux-2-klein-4b",
        firstReason instanceof Error ? firstReason.message : "Cloudflare Workers AI daily Neurons quota exhausted.",
        env,
        authHeaders
      );
    }
    return jsonResponse(
      {
        engine: "CARBON_FUSION_IMAGE_INTELLIGENCE",
        provider: "cloudflare_flux",
        mode: "PARALLEL_COMPARE",
        latency_ms: Math.max(0, nowFn() - compareStartMs),
        estimated_cost_usd: 0,
        blueprint,
        results,
        artifacts: allArtifacts,
        variants
      },
      anyOk ? 200 : 502,
      authHeaders
    );
  }

  const isSuperMixSlot = body.routing_mode === "lumina_supermix" || body.routing_mode === "super_mix_parallel";
  const isAutoOrSuperMix = !body.routing_mode || body.routing_mode === "auto" || isSuperMixSlot;
  const allowAutoCascade =
    body.auto_cascade === true ||
    body.allow_free_fallback === true ||
    isAutoOrSuperMix;
  const effectiveFreeOnly =
    body.free_only === true ||
    (isSuperMixSlot && body.confirmPaidRender !== true && body.allow_free_fallback !== false);
  const requestedSlot = body.routing_mode ?? body.preferred_provider ?? body.provider ?? "lumina_supermix";

  const routeOverride = resolveProviderFromRoutingMode(body.routing_mode);
  const explicitProvider = body.provider ?? body.preferred_provider ?? routeOverride.provider;
  const preferred =
    effectiveFreeOnly && isAutoOrSuperMix && !body.provider && !body.preferred_provider
      ? undefined
      : explicitProvider;
  const ranked = scoreImageProviders({
    env,
    intent: blueprint.intent,
    resolution,
    outputFormat,
    background,
    references: refs,
    preferredProvider: preferred,
    routingMode: body.routing_mode,
    freeOnly: effectiveFreeOnly,
    nowMs: nowFn()
  });

  const chosen =
    (preferred ? ranked.find((r) => r.provider === preferred && r.eligible) : undefined) ??
    (!preferred ? ranked.find((r) => r.eligible) : undefined);

  if (!chosen) {
    const requestedEntry = preferred ? ranked.find((r) => r.provider === preferred) : undefined;
    return jsonResponse(
      {
        error: {
          message:
            requestedEntry?.ineligible_reason ||
            "No eligible configured image provider available for this request.",
          type: "image_provider_unavailable",
          ranked_providers: ranked
        }
      },
      400,
      authHeaders
    );
  }

  const provider = chosen.provider;
  const modelId = body.model_id?.trim() || routeOverride.modelId || chosen.model_id;
  const compiled = resolveCompiledPrompt(provider, body.prompt, blueprint);
  const effectiveComplexity = body.complexity ?? compiled.complexity ?? "medium";
  const effectiveQuality = body.quality ?? compiled.quality ?? "high";

  const isExplicitSuperMixParallel =
    provider === "cloudflare_flux" &&
    !body.model_id?.trim() &&
    (body.routing_mode === "super_mix_parallel" || body.routing_mode === "lumina_supermix");

  if (isExplicitSuperMixParallel) {
    const styleSignals = `${body.prompt} ${blueprint.intent}`.toLowerCase();
    const useLucidMaster =
      /(anime|manga|illustration|cartoon|vector|typography|poster|logo|vfx|cyberpunk|neon|comic|fantasy art|sticker)/.test(
        styleSignals
      ) || blueprint.intent === "poster_thumbnail" || blueprint.intent === "logo_icon" || blueprint.intent === "infographic";
    const fastModel = "@cf/black-forest-labs/flux-2-klein-4b";
    const masterModel = useLucidMaster
      ? "@cf/leonardo/lucid-origin"
      : "@cf/black-forest-labs/flux-2-dev";
    const lanes = [
      { lane: "fast", modelId: fastModel },
      { lane: "master", modelId: masterModel }
    ];

    const settledLanes = await Promise.allSettled(
      lanes.map(async ({ lane, modelId: laneModel }) => {
        const laneStart = nowFn();
        const out = await generateWithCloudflareFlux(env, {
          prompt: compiled.prompt,
          modelId: laneModel,
          aspectRatio: body.aspect_ratio ?? "1:1",
          resolution,
          outputFormat,
          background,
          numberOfImages: 1,
          references: refs,
          steps: body.steps,
          guidance: body.guidance,
          seed: body.seed
        });
        return {
          lane,
          requested_model: laneModel,
          ok: true as const,
          latency_ms: Math.max(0, nowFn() - laneStart),
          result: out
        };
      })
    );

    const successes: Array<{
      lane: string;
      requested_model: string;
      latency_ms: number;
      result: ImageAdapterResult;
    }> = [];
    const laneErrors: Array<{ lane: string; model_id: string; error: string }> = [];

    settledLanes.forEach((entry, idx) => {
      if (entry.status === "fulfilled") {
        successes.push({
          lane: entry.value.lane,
          requested_model: entry.value.requested_model,
          latency_ms: entry.value.latency_ms,
          result: entry.value.result
        });
      } else {
        laneErrors.push({
          lane: lanes[idx].lane,
          model_id: lanes[idx].modelId,
          error: redactSecrets(
            entry.reason instanceof Error ? entry.reason.message : String(entry.reason),
            collectAllConfiguredSecrets(env)
          )
        });
      }
    });

    if (successes.length > 0) {
      const masterWin = successes.find(
        (s) => s.lane === "master" && !s.result.request_metadata?.fallback_model_used
      );
      const anyMaster = successes.find((s) => s.lane === "master");
      const winner = masterWin ?? anyMaster ?? successes[0];

      // Put winner artifact at index 0; secondary lane artifact omitted or lightweight metadata only in variants[]
      const variants = successes.map((s, vIdx) => {
        const firstArt = s.result.artifacts[0];
        const mime = firstArt?.mime_type ?? "image/png";
        return {
          id: `${s.result.model_id}:${vIdx}`,
          model: s.result.model_id,
          model_id: s.result.model_id,
          lane: s.lane,
          latency_ms: s.latency_ms,
          width: firstArt?.width ?? s.result.request_metadata?.width,
          height: firstArt?.height ?? s.result.request_metadata?.height,
          mime_type: mime,
          mimeType: mime,
          artifact_index: s === winner ? 0 : -1,
          artifactIndex: s === winner ? 0 : -1
        };
      });

      const fallbackUsedModels = successes
        .map((s) => s.result.request_metadata?.fallback_model_used)
        .filter((m): m is string => typeof m === "string" && m.length > 0);

      sharedImageCircuitBreaker.recordSuccess(provider);
      return jsonResponse(
        {
          engine: "CARBON_FUSION_IMAGE_INTELLIGENCE",
          mode: "SUPER_MIX_DUAL_LANE",
          provider: winner.result.provider,
          model_id: winner.result.model_id,
          tier: "tier_0_free",
          estimated_cost_usd: 0,
          requirement_warnings: chosen.requirement_warnings,
          blueprint,
          artifacts: winner.result.artifacts,
          variants,
          request_metadata: {
            ...winner.result.request_metadata,
            super_mix_parallel: true,
            lanes_attempted: lanes.map((l) => l.modelId),
            lanes_succeeded: successes.length,
            ...(fallbackUsedModels.length > 0 ? { fallback_model_used: fallbackUsedModels[0] } : {}),
            ...(laneErrors.length > 0 ? { lane_errors: laneErrors } : {})
          }
        },
        200,
        authHeaders
      );
    }

    const allNeuronsExhausted =
      settledLanes.length > 0 &&
      settledLanes.every((entry) => entry.status === "rejected" && isCloudflareNeuronExhaustionError(entry.reason));
    if (allNeuronsExhausted) {
      const firstReason = settledLanes[0]?.status === "rejected" ? settledLanes[0].reason : null;
      return buildNeuronsExhaustedResponse(
        lanes[0]?.modelId ?? "@cf/black-forest-labs/flux-2-klein-4b",
        firstReason instanceof Error ? firstReason.message : "Cloudflare Workers AI daily Neurons quota exhausted.",
        env,
        authHeaders
      );
    }

    sharedImageCircuitBreaker.recordFailure(provider, nowFn());
    return jsonResponse(
      {
        error: {
          message: laneErrors.map((e) => `${e.lane}(${e.model_id}): ${e.error}`).join(" | "),
          type: "upstream_image_error",
          provider
        }
      },
      502,
      authHeaders
    );
  }

  // Default / "auto" routing runs strictly ONE primary model first, falling back sequentially ONLY on non-quota failure.
  const isSingleAutoCloudflare =
    provider === "cloudflare_flux" &&
    !body.model_id?.trim() &&
    (!body.routing_mode || body.routing_mode === "auto");

  if (isSingleAutoCloudflare) {
    const styleSignals = `${body.prompt} ${blueprint.intent}`.toLowerCase();
    const useLucidMaster =
      /(anime|manga|illustration|cartoon|vector|typography|poster|logo|vfx|cyberpunk|neon|comic|fantasy art|sticker)/.test(
        styleSignals
      ) || blueprint.intent === "poster_thumbnail" || blueprint.intent === "logo_icon" || blueprint.intent === "infographic";
    const wantsKlein9bThinking =
      body.thinking_level === "high" ||
      body.thinking_tier === "L2_CRITICAL_FUSION" ||
      body.thinking_tier === "L3_DEEP_THINK" ||
      body.thinking_tier === "L4_ULTRA_THINK" ||
      body.thinking_tier === "L5_MAX_REASONING" ||
      body.thinking_tier === "L6_APEX_OMNI" ||
      body.thinking_mode === "CRITICAL_VISUAL" ||
      body.thinking_mode === "SUPER_CRITICAL_VISUAL" ||
      body.thinking_mode === "MAXIMUM_VISUAL" ||
      body.thinking_mode === "ULTIMATE_MAXIMUM_VISUAL" ||
      (refs.length > 0 && body.thinking_mode !== "NORMAL_VISUAL");
    const isHighPhotoreal =
      body.thinking_mode === "HIGH_VISUAL" ||
      resolution === "2K" ||
      resolution === "4K" ||
      resolution === "8K";

    const sequentialChain = wantsKlein9bThinking
      ? [
          "@cf/black-forest-labs/flux-2-klein-9b",
          "@cf/black-forest-labs/flux-2-klein-4b",
          "@cf/black-forest-labs/flux-1-schnell"
        ]
      : useLucidMaster
        ? [
            "@cf/leonardo/lucid-origin",
            "@cf/leonardo/phoenix-1.0",
            "@cf/black-forest-labs/flux-1-schnell"
          ]
        : isHighPhotoreal
          ? [
              "@cf/black-forest-labs/flux-2-dev",
              "@cf/black-forest-labs/flux-2-klein-4b",
              "@cf/leonardo/lucid-origin",
              "@cf/black-forest-labs/flux-1-schnell"
            ]
          : [
              "@cf/black-forest-labs/flux-2-klein-4b",
              "@cf/leonardo/lucid-origin",
              "@cf/black-forest-labs/flux-1-schnell"
            ];

    const primaryModel = sequentialChain[0];
    const startMs = nowFn();
    const errors: Array<{ model_id: string; error: string }> = [];

    for (const candidateModel of sequentialChain) {
      const attemptStart = nowFn();
      try {
        const out = await generateWithCloudflareFlux(env, {
          prompt: compiled.prompt,
          modelId: candidateModel,
          aspectRatio: body.aspect_ratio ?? "1:1",
          resolution,
          outputFormat,
          background,
          numberOfImages: body.number_of_images ?? 1,
          references: refs,
          steps: body.steps,
          guidance: body.guidance,
          seed: body.seed,
          strength: body.strength,
          negativePrompt: body.negative_prompt ?? blueprint.negative_prompt,
          disableInternalFallback: true
        });
        const latencyMs = Math.max(0, nowFn() - attemptStart);
        const fallbackUsed = candidateModel !== primaryModel;
        sharedImageCircuitBreaker.recordSuccess(provider);
        const estNeurons =
          typeof out.request_metadata?.estimated_neurons === "number" ? out.request_metadata.estimated_neurons : 0;
        if (estNeurons > 0) {
          await recordDailyNeuronUsage(authUidHash, estNeurons, out.model_id, env, nowFn());
        }
        return jsonResponse(
          {
            engine: "CARBON_FUSION_IMAGE_INTELLIGENCE",
            mode: "SINGLE_MODEL_AUTO",
            provider: out.provider,
            model_id: out.model_id,
            tier: "tier_0_free",
            estimated_cost_usd: 0,
            requirement_warnings: chosen.requirement_warnings,
            blueprint,
            artifacts: out.artifacts,
            variants: buildLightweightVariants(out.model_id, latencyMs, out.artifacts, out.request_metadata),
            request_metadata: {
              ...out.request_metadata,
              primary_model: primaryModel,
              total_latency_ms: Math.max(0, nowFn() - startMs),
              sequential_attempts: errors.length + 1,
              ...(fallbackUsed
                ? {
                    fallback_used: true,
                    fallback_model_used: out.model_id,
                    fallback_reason: errors.map((e) => `${e.model_id}: ${e.error}`).join(" | ")
                  }
                : {})
            }
          },
          200,
          authHeaders
        );
      } catch (err) {
        if (err instanceof CloudflareNeuronsExhaustedError || isCloudflareNeuronExhaustionError(err)) {
          return buildNeuronsExhaustedResponse(
            candidateModel,
            err instanceof Error ? err.message : String(err),
            env,
            authHeaders
          );
        }
        errors.push({
          model_id: candidateModel,
          error: redactSecrets(err instanceof Error ? err.message : String(err), collectAllConfiguredSecrets(env))
        });
      }
    }

    sharedImageCircuitBreaker.recordFailure(provider, nowFn());
    return jsonResponse(
      {
        error: {
          message: errors.map((e) => `${e.model_id}: ${e.error}`).join(" | "),
          type: "upstream_image_error",
          provider
        }
      },
      502,
      authHeaders
    );
  }

  const cost = estimateImageCost({
    provider,
    modelId,
    resolution,
    quality: effectiveQuality,
    complexity: effectiveComplexity,
    outputFormat,
    imageCount: body.number_of_images ?? 1
  });

  const approval = validatePaidImageApproval({
    provider,
    confirmPaidRender: body.confirmPaidRender,
    maxApprovedCostUsd: body.maxApprovedCostUsd,
    estimatedCostUsd: cost.estimated_cost_usd
  });
  if (!approval.ok) {
    return jsonResponse(
      {
        error: {
          message: approval.errorMessage,
          type: "billing_guard_required",
          estimated_cost_usd: cost.estimated_cost_usd,
          cost_breakdown: cost
        }
      },
      402,
      authHeaders
    );
  }

  const safetyIdentifier = (await sha256Hex(`${authUidHash}:image`)).slice(0, 48);
  const startGenMs = nowFn();

  // Build ordered waterfall candidate list (primary first, then remaining eligible backups if cascade allowed).
  const cascadeCandidates = allowAutoCascade
    ? [
        chosen,
        ...ranked.filter(
          (r) =>
            r.provider !== chosen.provider &&
            r.eligible &&
            r.configured &&
            (r.tier === "tier_0_free" || body.confirmPaidRender === true)
        )
      ]
    : [chosen];

  const fallbackHops: Array<{ model_id: string; provider: string; reason: string; status_code?: number }> = [];
  let lastError: unknown = null;
  let lastProvider: ImageProviderId = provider;
  let lastModelId = modelId;

  for (let idx = 0; idx < cascadeCandidates.length; idx++) {
    const candidate = cascadeCandidates[idx];
    const candProvider = candidate.provider;
    const candModelId = idx === 0 ? modelId : candidate.model_id;
    const candCompiled = resolveCompiledPrompt(candProvider, body.prompt, blueprint);
    const candComplexity = idx === 0 ? effectiveComplexity : (candCompiled.complexity ?? "medium");
    const candQuality = idx === 0 ? effectiveQuality : (candCompiled.quality ?? "high");
    const candCost =
      idx === 0
        ? cost
        : estimateImageCost({
            provider: candProvider,
            modelId: candModelId,
            resolution,
            quality: candQuality,
            complexity: candComplexity,
            outputFormat,
            imageCount: body.number_of_images ?? 1
          });

    lastProvider = candProvider;
    lastModelId = candModelId;

    try {
      const out = await dispatchGenerate(
        candProvider,
        env,
        {
          prompt: candCompiled.prompt,
          modelId: candModelId,
          aspectRatio: body.aspect_ratio ?? "1:1",
          resolution: candProvider === "cloudflare_flux" && idx > 0 ? "1K" : resolution,
          outputFormat: candProvider === "cloudflare_flux" && idx > 0 ? "png" : outputFormat,
          background: candProvider === "cloudflare_flux" && idx > 0 ? "opaque" : background,
          numberOfImages: body.number_of_images ?? 1,
          references: refs,
          complexity: candComplexity,
          quality: candQuality,
          steps: body.steps,
          guidance: body.guidance,
          seed: body.seed,
          strength: body.strength,
          negativePrompt: body.negative_prompt ?? blueprint.negative_prompt,
          magicPrompt: body.magic_prompt ?? candCompiled.magicPrompt,
          useSearchGrounding: body.use_search_grounding,
          thinkingLevel: body.thinking_level,
          safetyIdentifier
        },
        fetchImpl
      );

      const latencyMs = Math.max(0, nowFn() - startGenMs);
      sharedImageCircuitBreaker.recordSuccess(candProvider);
      if (candProvider === "cloudflare_flux" && typeof out.request_metadata?.estimated_neurons === "number") {
        await recordDailyNeuronUsage(authUidHash, out.request_metadata.estimated_neurons, out.model_id, env, nowFn());
      }
      const rescued = fallbackHops.length > 0;
      const firstHop = fallbackHops[0];
      const rescueBanner = rescued
        ? `${firstHop.provider} hit ${firstHop.status_code ?? "limit"} — auto-switched seamlessly to ${out.model_id}`
        : null;
      const executionTrace = {
        requestedSlot,
        winningModel: out.model_id,
        tierUsed: tierUsedForImageProvider(candProvider),
        parallelCandidatesEvaluated: idx + 1,
        fallbackHops,
        latencyMs,
        qaScore: null,
        estimatedCostUsd: candCost.estimated_cost_usd
      };
      return jsonResponse(
        {
          engine: "CARBON_FUSION_IMAGE_INTELLIGENCE",
          provider: out.provider,
          model_id: out.model_id,
          tier: candCost.tier,
          estimated_cost_usd: candCost.estimated_cost_usd,
          ...(rescued
            ? {
                fallback_used: true,
                fallback_provider: out.provider,
                rescue_banner: rescueBanner,
                fallback_hops: fallbackHops
              }
            : { fallback_hops: [] }),
          execution_trace: executionTrace,
          requirement_warnings: [
            ...candidate.requirement_warnings,
            ...(rescued ? [rescueBanner as string] : [])
          ],
          blueprint,
          artifacts: out.artifacts,
          variants: buildLightweightVariants(out.model_id, latencyMs, out.artifacts, out.request_metadata),
          request_metadata: {
            ...out.request_metadata,
            ...(rescued
              ? {
                  fallback_used: true,
                  fallback_from_provider: firstHop.provider,
                  fallback_reason: firstHop.reason,
                  fallback_hops: fallbackHops
                }
              : {}),
            execution_trace: executionTrace
          }
        },
        200,
        authHeaders
      );
    } catch (err) {
      lastError = err;
      const httpStatus = extractHttpStatusFromError(err);
      const failureClass = classifyImageUpstreamFailure(err, httpStatus);
      const safeReason = redactSecrets(
        err instanceof Error ? err.message : String(err),
        collectAllConfiguredSecrets(env)
      );
      sharedImageCircuitBreaker.recordFailure(candProvider, nowFn(), failureClass, { reason: safeReason });

      const hasMoreCandidates = idx + 1 < cascadeCandidates.length;
      const canCascade = allowAutoCascade && hasMoreCandidates && isCascadeableImageFailure(err, httpStatus);
      if (canCascade) {
        fallbackHops.push({
          model_id: candModelId,
          provider: candProvider,
          reason: safeReason,
          ...(httpStatus ? { status_code: httpStatus } : {})
        });
        continue;
      }

      // Preserve existing nano_banana_3 -> cloudflare_flux fallback on 400/403/404 when env.AI is bound.
      if (
        candProvider === "nano_banana_3" &&
        err instanceof NanoBananaUpstreamError &&
        (err.httpStatus === 400 || err.httpStatus === 403 || err.httpStatus === 404) &&
        env.AI &&
        typeof env.AI.run === "function"
      ) {
        try {
          const cfPrompt = blueprint.compiled_prompts.cloudflare_flux || body.prompt;
          const cfOut = await generateWithCloudflareFlux(env, {
            prompt: cfPrompt,
            modelId: "@cf/black-forest-labs/flux-2-dev",
            aspectRatio: body.aspect_ratio ?? "1:1",
            resolution: "1K",
            outputFormat: "png",
            background: "opaque",
            numberOfImages: body.number_of_images ?? 1,
            references: refs,
            steps: body.steps,
            guidance: body.guidance,
            seed: body.seed
          });
          const latencyMs = Math.max(0, nowFn() - startGenMs);
          fallbackHops.push({
            model_id: candModelId,
            provider: candProvider,
            reason: safeReason,
            status_code: err.httpStatus
          });
          const rescueBanner = `${candProvider} hit ${err.httpStatus} — auto-switched seamlessly to ${cfOut.model_id}`;
          return jsonResponse(
            {
              engine: "CARBON_FUSION_IMAGE_INTELLIGENCE",
              provider: cfOut.provider,
              model_id: cfOut.model_id,
              tier: "tier_0_free",
              estimated_cost_usd: 0,
              fallback_used: true,
              fallback_provider: "cloudflare_flux",
              rescue_banner: rescueBanner,
              fallback_hops: fallbackHops,
              execution_trace: {
                requestedSlot,
                winningModel: cfOut.model_id,
                tierUsed: "TIER_4_FREE_FLOOR",
                parallelCandidatesEvaluated: idx + 2,
                fallbackHops,
                latencyMs,
                qaScore: null,
                estimatedCostUsd: 0
              },
              requirement_warnings: [...candidate.requirement_warnings, safeReason],
              blueprint,
              artifacts: cfOut.artifacts,
              variants: buildLightweightVariants(cfOut.model_id, latencyMs, cfOut.artifacts, cfOut.request_metadata),
              request_metadata: {
                ...cfOut.request_metadata,
                fallback_used: true,
                fallback_from_provider: "nano_banana_3",
                fallback_reason: safeReason,
                fallback_hops: fallbackHops
              }
            },
            200,
            authHeaders
          );
        } catch {
          // Fall through to error response
        }
      }

      if (err instanceof CloudflareNeuronsExhaustedError || isCloudflareNeuronExhaustionError(err)) {
        return buildNeuronsExhaustedResponse(
          candModelId,
          err instanceof Error ? err.message : String(err),
          env,
          authHeaders
        );
      }

      return jsonResponse(
        {
          error: {
            message: safeReason,
            type: "upstream_image_error",
            provider: candProvider,
            ...(fallbackHops.length > 0 ? { fallback_hops: fallbackHops } : {})
          }
        },
        502,
        authHeaders
      );
    }
  }

  if (lastError instanceof CloudflareNeuronsExhaustedError || isCloudflareNeuronExhaustionError(lastError)) {
    return buildNeuronsExhaustedResponse(
      lastModelId,
      lastError instanceof Error ? lastError.message : String(lastError),
      env,
      authHeaders
    );
  }
  const safeMsg = redactSecrets(
    lastError instanceof Error ? lastError.message : String(lastError ?? "All image providers failed."),
    collectAllConfiguredSecrets(env)
  );
  return jsonResponse(
    {
      error: {
        message: safeMsg,
        type: "upstream_image_error",
        provider: lastProvider,
        fallback_hops: fallbackHops
      }
    },
    502,
    authHeaders
  );
}

export async function handlePostImageEdit(
  body: ImageEditRequestBody,
  env: GatewayEnv,
  authHeaders: Record<string, string>,
  runtime: FailoverRuntimeOptions = {},
  authUidHash = "anonymous"
): Promise<Response> {
  if (!body || typeof body.base_image_base64 !== "string" || body.base_image_base64.trim().length < 8) {
    return jsonResponse(
      { error: { message: "base_image_base64 is required.", type: "invalid_request_error" } },
      400,
      authHeaders
    );
  }

  const fetchImpl = runtime.fetchFn ?? fetch;
  const routeOverride = resolveProviderFromRoutingMode(body.routing_mode);
  const provider: ImageProviderId = body.provider ?? routeOverride.provider ?? "cloudflare_flux";
  const modelId = body.model_id?.trim() || routeOverride.modelId || "";
  const resolution = body.resolution ?? "1K";
  const outputFormat = body.output_format ?? (body.operation === "vectorize" ? "svg" : "png");
  const background =
    body.background ?? (body.operation === "bg_remove" ? "transparent" : "opaque");

  const cost = estimateImageCost({
    provider,
    modelId,
    resolution,
    outputFormat,
    operation: body.operation
  });
  const approval = validatePaidImageApproval({
    provider,
    confirmPaidRender: body.confirmPaidRender,
    maxApprovedCostUsd: body.maxApprovedCostUsd,
    estimatedCostUsd: cost.estimated_cost_usd
  });
  if (!approval.ok) {
    return jsonResponse(
      {
        error: {
          message: approval.errorMessage,
          type: "billing_guard_required",
          estimated_cost_usd: cost.estimated_cost_usd,
          cost_breakdown: cost
        }
      },
      402,
      authHeaders
    );
  }

  try {
    const out = await dispatchEdit(
      provider,
      env,
      {
        prompt: body.prompt?.trim() || `Perform ${body.operation}`,
        operation: body.operation,
        modelId,
        baseImageBase64: body.base_image_base64,
        maskImageBase64: body.mask_image_base64,
        maskGrayscale: body.mask_grayscale,
        negativePrompt: body.negative_prompt,
        strength: body.strength,
        references: Array.isArray(body.references) ? body.references : [],
        outputFormat,
        resolution,
        background,
        upscaleFactor: body.upscale_factor,
        magicPrompt: body.magic_prompt
      },
      fetchImpl
    );
    const editNeurons =
      provider === "cloudflare_flux" && typeof out.request_metadata?.estimated_neurons === "number"
        ? out.request_metadata.estimated_neurons
        : 0;
    if (editNeurons > 0) {
      await recordDailyNeuronUsage(authUidHash, editNeurons, out.model_id, env, (runtime.nowFn ?? Date.now)());
    }
    return jsonResponse(
      {
        engine: "CARBON_FUSION_IMAGE_INTELLIGENCE",
        provider: out.provider,
        model_id: out.model_id,
        operation: body.operation,
        estimated_cost_usd: cost.estimated_cost_usd,
        artifacts: out.artifacts,
        variants: buildLightweightVariants(out.model_id, 0, out.artifacts, out.request_metadata),
        request_metadata: out.request_metadata
      },
      200,
      authHeaders
    );
  } catch (err) {
    if (
      provider === "nano_banana_3" &&
      err instanceof NanoBananaUpstreamError &&
      (err.httpStatus === 400 || err.httpStatus === 403 || err.httpStatus === 404) &&
      env.AI &&
      typeof env.AI.run === "function"
    ) {
      const safeReason = redactSecrets(err.message, collectAllConfiguredSecrets(env));
      try {
        const cfOut = await dispatchEdit(
          "cloudflare_flux",
          env,
          {
            prompt: body.prompt?.trim() || `Perform ${body.operation}`,
            operation: body.operation,
            modelId: "@cf/black-forest-labs/flux-2-klein-4b",
            baseImageBase64: body.base_image_base64,
            maskImageBase64: body.mask_image_base64,
            references: Array.isArray(body.references) ? body.references : [],
            outputFormat: "png",
            resolution: "1K",
            background: "opaque"
          },
          fetchImpl
        );
        return jsonResponse(
          {
            engine: "CARBON_FUSION_IMAGE_INTELLIGENCE",
            provider: cfOut.provider,
            model_id: cfOut.model_id,
            operation: body.operation,
            estimated_cost_usd: 0,
            fallback_used: true,
            fallback_provider: "cloudflare_flux",
            artifacts: cfOut.artifacts,
            variants: buildLightweightVariants(cfOut.model_id, 0, cfOut.artifacts, cfOut.request_metadata),
            request_metadata: {
              ...cfOut.request_metadata,
              fallback_used: true,
              fallback_from_provider: "nano_banana_3",
              fallback_reason: safeReason
            }
          },
          200,
          authHeaders
        );
      } catch {
        // Fall through to 502 error response
      }
    }
    if (err instanceof CloudflareNeuronsExhaustedError || isCloudflareNeuronExhaustionError(err)) {
      return buildNeuronsExhaustedResponse(
        modelId || "@cf/black-forest-labs/flux-2-klein-4b",
        err instanceof Error ? err.message : String(err),
        env,
        authHeaders
      );
    }
    const safeMsg = redactSecrets(
      err instanceof Error ? err.message : String(err),
      collectAllConfiguredSecrets(env)
    );
    return jsonResponse(
      { error: { message: safeMsg, type: "upstream_image_edit_error", provider } },
      502,
      authHeaders
    );
  }
}

export async function handlePostImageEvaluate(
  body: ImageEvaluateRequestBody,
  env: GatewayEnv,
  authHeaders: Record<string, string>,
  runtime: FailoverRuntimeOptions = {}
): Promise<Response> {
  if (!body || typeof body.original_prompt !== "string" || body.original_prompt.trim().length === 0) {
    return jsonResponse(
      { error: { message: "original_prompt is required.", type: "invalid_request_error" } },
      400,
      authHeaders
    );
  }
  const report = await runImageQaAudit(body, env, runtime);
  return jsonResponse(report, 200, authHeaders);
}

export function clearImageCircuitBreakerForTest(): void {
  sharedImageCircuitBreaker.clear();
}
