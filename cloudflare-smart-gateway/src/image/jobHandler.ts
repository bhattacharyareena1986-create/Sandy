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
import { generateWithCloudflareFlux } from "./adapters/cloudflareFlux.js";
import { editWithBflFlux, generateWithBflFlux } from "./adapters/fluxBfl.js";
import { editWithIdeogram46, generateWithIdeogram46 } from "./adapters/ideogram46.js";
import { generateWithKlingImage4 } from "./adapters/klingImage.js";
import { generateWithMetaMuseImage2 } from "./adapters/metaMuse.js";
import { editWithNanoBanana3, generateWithNanoBanana3 } from "./adapters/nanoBanana3.js";
import { editWithOpenAiGptImage26, generateWithOpenAiGptImage26 } from "./adapters/openaiImage.js";
import { editWithRecraft, generateWithRecraft } from "./adapters/recraft.js";
import { estimateImageCost, validatePaidImageApproval } from "./costEstimator.js";
import { runVisualThinkingDirector } from "./director.js";
import { runImageQaAudit } from "./qaEvaluator.js";
import {
  buildImageProviderCatalog,
  resolveProviderFromRoutingMode,
  scoreImageProviders,
  sharedImageCircuitBreaker
} from "./router.js";
import type {
  CarbonImageBlueprint,
  ImageEditRequestBody,
  ImageEvaluateRequestBody,
  ImageGenerateRequestBody,
  ImagePlanRequestBody,
  ImageProviderId
} from "./types.js";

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
    case "cloudflare_flux":
      // Tier 0 Workers AI FLUX.2 image-conditioned edit fallback (no binary mask support)
      return generateWithCloudflareFlux(env, {
        prompt: params.prompt,
        modelId: "@cf/black-forest-labs/flux-2-klein-4b",
        aspectRatio: "1:1",
        resolution: "1K",
        outputFormat: "png",
        background: "opaque",
        numberOfImages: 1,
        references: [{ id: "base", role: "composition", image_base64: params.baseImageBase64 }]
      });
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

  // Parallel Super-Mix / Compare mode (Tier 0 free multi-model fan-out across fast + heavyweight Workers AI models)
  if (body.routing_mode === "parallel_compare" || (Array.isArray(body.compare_models) && body.compare_models.length > 0)) {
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
        return { model_id: modelId, ok: true as const, artifacts: out.artifacts };
      })
    );
    const results = settled.map((entry, idx) => {
      if (entry.status === "fulfilled") {
        return entry.value;
      }
      const err = entry.reason;
      return {
        model_id: models[idx],
        ok: false as const,
        error: redactSecrets(err instanceof Error ? err.message : String(err), collectAllConfiguredSecrets(env))
      };
    });
    const anyOk = results.some((r) => r.ok);
    return jsonResponse(
      {
        engine: "CARBON_FUSION_IMAGE_INTELLIGENCE",
        provider: "cloudflare_flux",
        mode: "PARALLEL_COMPARE",
        estimated_cost_usd: 0,
        blueprint,
        results,
        artifacts: results.flatMap((r) => (r.ok && r.artifacts ? r.artifacts : []))
      },
      anyOk ? 200 : 502,
      authHeaders
    );
  }

  const routeOverride = resolveProviderFromRoutingMode(body.routing_mode);
  const preferred = body.provider ?? body.preferred_provider ?? routeOverride.provider;
  const ranked = scoreImageProviders({
    env,
    intent: blueprint.intent,
    resolution,
    outputFormat,
    background,
    references: refs,
    preferredProvider: preferred,
    routingMode: body.routing_mode,
    freeOnly: body.free_only,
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

  const isDualLaneSuperMix =
    provider === "cloudflare_flux" &&
    !body.model_id?.trim() &&
    (body.routing_mode === "super_mix_parallel" || body.routing_mode === "auto" || !body.routing_mode);

  if (isDualLaneSuperMix) {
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
      // Master lane wins whenever it succeeded without falling back; otherwise highest-quality available.
      const masterWin = successes.find(
        (s) => s.lane === "master" && !s.result.request_metadata?.fallback_model_used
      );
      const anyMaster = successes.find((s) => s.lane === "master");
      const winner = masterWin ?? anyMaster ?? successes[0];

      const variants = successes.map((s) => {
        const firstArt = s.result.artifacts[0];
        return {
          model_id: s.result.model_id,
          lane: s.lane,
          latency_ms: s.latency_ms,
          width: firstArt?.width ?? s.result.request_metadata?.width,
          height: firstArt?.height ?? s.result.request_metadata?.height,
          mime_type: firstArt?.mime_type ?? "image/png",
          b64_json: firstArt?.b64_json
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

  try {
    const out = await dispatchGenerate(
      provider,
      env,
      {
        prompt: compiled.prompt,
        modelId,
        aspectRatio: body.aspect_ratio ?? "1:1",
        resolution,
        outputFormat,
        background,
        numberOfImages: body.number_of_images ?? 1,
        references: refs,
        complexity: effectiveComplexity,
        quality: effectiveQuality,
        steps: body.steps,
        guidance: body.guidance,
        seed: body.seed,
        magicPrompt: body.magic_prompt ?? compiled.magicPrompt,
        useSearchGrounding: body.use_search_grounding,
        thinkingLevel: body.thinking_level,
        safetyIdentifier
      },
      fetchImpl
    );

    sharedImageCircuitBreaker.recordSuccess(provider);
    return jsonResponse(
      {
        engine: "CARBON_FUSION_IMAGE_INTELLIGENCE",
        provider: out.provider,
        model_id: out.model_id,
        tier: cost.tier,
        estimated_cost_usd: cost.estimated_cost_usd,
        requirement_warnings: chosen.requirement_warnings,
        blueprint,
        artifacts: out.artifacts,
        request_metadata: out.request_metadata
      },
      200,
      authHeaders
    );
  } catch (err) {
    sharedImageCircuitBreaker.recordFailure(provider, nowFn());
    const safeMsg = redactSecrets(
      err instanceof Error ? err.message : String(err),
      collectAllConfiguredSecrets(env)
    );
    return jsonResponse(
      {
        error: {
          message: safeMsg,
          type: "upstream_image_error",
          provider
        }
      },
      502,
      authHeaders
    );
  }
}

export async function handlePostImageEdit(
  body: ImageEditRequestBody,
  env: GatewayEnv,
  authHeaders: Record<string, string>,
  runtime: FailoverRuntimeOptions = {}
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
        references: Array.isArray(body.references) ? body.references : [],
        outputFormat,
        resolution,
        background,
        upscaleFactor: body.upscale_factor,
        magicPrompt: body.magic_prompt
      },
      fetchImpl
    );
    return jsonResponse(
      {
        engine: "CARBON_FUSION_IMAGE_INTELLIGENCE",
        provider: out.provider,
        model_id: out.model_id,
        operation: body.operation,
        estimated_cost_usd: cost.estimated_cost_usd,
        artifacts: out.artifacts,
        request_metadata: out.request_metadata
      },
      200,
      authHeaders
    );
  } catch (err) {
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
