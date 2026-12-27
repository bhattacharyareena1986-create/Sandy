/**
 * Cloudflare Worker entry point for SUPER MIXED MULTI MODEL Smart Proxy Server ($0.00 Free Tier).
 *
 * Routes:
 *   OPTIONS /*                  -> CORS preflight
 *   GET     /v1/health          -> Health + boolean provider availability (no secrets leaked)
 *   GET     /v1/models          -> Remote Dynamic Free-Tier Model Registry (auth required)
 *   POST    /v1/chat/completions -> OpenAI-compatible SSE/JSON proxy with auto-failover (auth required)
 */

import {
  handleChatCompletionsWithFailover,
  handleSuperMixedParallel,
  type FailoverRuntimeOptions
} from "./failover.js";
import {
  handleImageGeneration,
  handleMultiModelImageGeneration,
  handleSpeechSynthesis,
  type ImageGenerationRequestBody,
  type SpeechRequestBody
} from "./images.js";
import {
  listConfiguredProviders,
  probeProviderKeyPool,
  type ChatCompletionRequestBody,
  type GatewayEnv
} from "./providers.js";
import { discoverLiveModels, sharedDeadModelStore } from "./discovery.js";
import { DEFAULT_PRIORITY_ORDER, DEPRECATION_ALIASES } from "./registry.js";
import { buildCorsHeaders, jsonResponse } from "./security.js";
import {
  buildVerificationHeaders,
  failureToResponse,
  runVerificationPipeline,
  type JwksCache
} from "./verificationPipeline.js";

import {
  handleAuditVideoJob,
  handleCancelVideoJob,
  handleEditVideoJob,
  handleGetVideoJob,
  handleGetVideoProviders,
  handlePostVideoJob,
  handlePostVideoPlan,
  handlePromoteVideoDraft,
  handleProxyVideoContent
} from "./video/jobHandler.js";
import type {
  VideoAspectRatio,
  VideoCreateJobRequestBody,
  VideoPlanRequestBody,
  VideoResolutionTier
} from "./video/types.js";
import {
  handleGetImageProviders,
  handlePostImageEdit,
  handlePostImageEvaluate,
  handlePostImageGenerate,
  handlePostImagePlan
} from "./image/jobHandler.js";
import type {
  ImageEditRequestBody,
  ImageEvaluateRequestBody,
  ImageGenerateRequestBody,
  ImagePlanRequestBody
} from "./image/types.js";
import {
  handleGetFusionModels,
  handlePostFusionHandoff,
  handlePostFusionRoute
} from "./fusion/handlers.js";
import type { FusionHandoffRequestBody, OmniRouteRequestBody } from "./fusion/types.js";
import { handlePostQaAudit, type QaAuditRequestBody } from "./qa_audit.js";
import {
  handleGetQaAutoFixStatus,
  handlePostQaAutoFix,
  handlePostQaAutoFixStep,
  type AutoFixRequestBody,
  type AutoFixStepRequestBody
} from "./github_autofix.js";

export interface WorkerHandleOptions extends FailoverRuntimeOptions {
  jwksCache?: JwksCache;
}

function withExtraHeaders(response: Response, extraHeaders: Record<string, string>): Response {
  const headers = new Headers(response.headers);
  for (const [k, v] of Object.entries(extraHeaders)) {
    headers.set(k, v);
  }
  return new Response(response.body, {
    status: response.status,
    statusText: response.statusText,
    headers
  });
}

export async function handleGatewayRequest(
  request: Request,
  env: GatewayEnv,
  options: WorkerHandleOptions = {}
): Promise<Response> {
  const url = new URL(request.url);
  const path = url.pathname.replace(/\/+$/, "") || "/";
  const method = request.method.toUpperCase();

  // CORS preflight
  if (method === "OPTIONS") {
    return new Response(null, {
      status: 204,
      headers: buildCorsHeaders()
    });
  }

  // Public health endpoint (booleans only — NEVER exposes keys or prefixes)
  if (method === "GET" && path === "/v1/health") {
    const configured = listConfiguredProviders(env);
    const workersAiBound = Boolean(env.AI && typeof env.AI.run === "function");
    const providerAvailability: Record<string, boolean> = {};
    for (const p of DEFAULT_PRIORITY_ORDER) {
      providerAvailability[p] = configured.includes(p);
    }
    return jsonResponse({
      status: "ok",
      service: "super-mixed-smart-gateway",
      free_tier_only: true,
      unlimited_free_access: true,
      ai_gateway_enabled: Boolean(env.CF_ACCOUNT_ID?.trim() && env.CF_GATEWAY_ID?.trim()),
      dual_auth_enabled: Boolean(env.GATEWAY_CLIENT_TOKEN?.trim() && env.FIREBASE_PROJECT_ID?.trim()),
      firebase_jwt_enabled: Boolean(env.FIREBASE_PROJECT_ID?.trim()),
      workers_ai_bound: workersAiBound,
      configured_providers: providerAvailability,
      failover_chain: DEFAULT_PRIORITY_ORDER,
      active_provider_count: configured.length,
      timestamp: new Date().toISOString()
    });
  }

  // Protected routes require the full 5-stage server verification pipeline.
  const isVideoJobRoute = path.startsWith("/v1/video/jobs/");
  const isProtectedRoute =
    path === "/v1/auth/verify" ||
    path === "/v1/verify" ||
    path === "/v1/models" ||
    path === "/v1/chat/completions" ||
    path === "/v1/chat/super-mixed" ||
    path === "/v1/images/generations" ||
    path === "/v1/images/generate" ||
    path === "/v1/images/multi" ||
    path === "/v1/audio/speech" ||
    path === "/v1/video/providers" ||
    path === "/v1/video/plan" ||
    path === "/v1/video/jobs" ||
    path === "/v1/image/providers" ||
    path === "/v1/image/plan" ||
    path === "/v1/image/generate" ||
    path === "/v1/image/edit" ||
    path === "/v1/image/evaluate" ||
    path === "/v1/fusion/models" ||
    path === "/v1/fusion/route" ||
    path === "/v1/fusion/handoff" ||
    path === "/v1/qa/audit" ||
    path === "/v1/qa/autofix" ||
    path === "/v1/qa/autofix/start" ||
    path === "/v1/qa/autofix/step" ||
    path === "/v1/qa/autofix/status" ||
    isVideoJobRoute;

  if (!isProtectedRoute) {
    return jsonResponse(
      { error: { message: `Route not found: ${method} ${path}`, type: "not_found" } },
      404
    );
  }

  const requiresJsonBody =
    method === "POST" &&
    (path === "/v1/chat/completions" ||
      path === "/v1/chat/super-mixed" ||
      path === "/v1/images/generations" ||
      path === "/v1/images/generate" ||
      path === "/v1/images/multi" ||
      path === "/v1/audio/speech" ||
      path === "/v1/video/plan" ||
      path === "/v1/video/jobs" ||
      path === "/v1/image/plan" ||
      path === "/v1/image/generate" ||
      path === "/v1/image/edit" ||
      path === "/v1/image/evaluate" ||
      path === "/v1/fusion/route" ||
      path === "/v1/fusion/handoff" ||
      path === "/v1/qa/audit" ||
      path === "/v1/qa/autofix" ||
      path === "/v1/qa/autofix/start" ||
      path === "/v1/qa/autofix/step" ||
      isVideoJobRoute);

  const authResult = await runVerificationPipeline(request, env, {
    fetchFn: options.fetchFn,
    nowFn: options.nowFn,
    jwksCache: options.jwksCache,
    requireJsonContentType: requiresJsonBody
  });
  if (!authResult.ok) {
    return failureToResponse(authResult);
  }

  const authHeaders = buildVerificationHeaders(authResult.authMode, authResult.serverNonceEcho);

  if ((method === "GET" || method === "POST") && (path === "/v1/auth/verify" || path === "/v1/verify")) {
    const activeProviders = listConfiguredProviders(env);
    const configuredMap: Record<string, boolean> = {};
    for (const p of DEFAULT_PRIORITY_ORDER) {
      configuredMap[p] = activeProviders.includes(p);
    }

    let wantsLiveProbe = url.searchParams.get("live_probe") === "true";
    if (!wantsLiveProbe && method === "POST") {
      try {
        const rawText = await request.text();
        if (rawText.trim().length > 0) {
          const parsed = JSON.parse(rawText) as { live_probe?: unknown };
          wantsLiveProbe = parsed.live_probe === true;
        }
      } catch {
        // Optional body; ignore invalid JSON on verify probe.
      }
    }

    const liveProbeResults = wantsLiveProbe
      ? await Promise.all(
          activeProviders.map((provider) =>
            probeProviderKeyPool(
              env,
              provider,
              options.fetchFn ?? fetch,
              options.nowFn ?? Date.now,
              8_000
            )
          )
        )
      : [];

    const workersAiBound = Boolean(env.AI && typeof env.AI.run === "function");
    const nowMs = (options.nowFn ?? Date.now)();
    if (wantsLiveProbe && (activeProviders.length === 0 || liveProbeResults.every((p) => !p.ok))) {
      const failMessage =
        activeProviders.length === 0
          ? "Stage 4 canary failed: zero upstream provider API keys are configured."
          : "Stage 4 canary failed: all configured upstream provider key probes failed.";
      const failStages = authResult.stages.map((s) =>
        s.stage === 4
          ? { ...s, passed: false, detail: failMessage }
          : s.stage === 5
            ? { ...s, passed: false, detail: "Blocked because Stage 4 live canary probe failed." }
            : s
      );
      return jsonResponse(
        {
          verified: false,
          stages_passed: 3,
          stages: failStages,
          auth_mode: authResult.authMode,
          uid: authResult.uid,
          uid_hash: authResult.uidHash,
          ...(authResult.serverNonceEcho ? { server_nonce_echo: authResult.serverNonceEcho } : {}),
          server_timestamp_utc: new Date(nowMs).toISOString(),
          unlimited_free_access: true,
          workers_ai_bound: workersAiBound,
          configured_providers: configuredMap,
          active_providers: activeProviders,
          active_provider_count: activeProviders.length,
          live_probe: liveProbeResults,
          error: {
            message: failMessage,
            type: "upstream_canary_failed",
            failed_stage: 4,
            stage_name: "LIVE_UPSTREAM_CANARY_PROBE"
          }
        },
        503,
        {
          ...authHeaders,
          "X-Gateway-Verified": "false",
          "X-Gateway-Auth-Stage": "3/5-STAGE4-FAILED"
        }
      );
    }

    return jsonResponse(
      {
        verified: true,
        stages_passed: 5,
        stages: authResult.stages,
        auth_mode: authResult.authMode,
        uid: authResult.uid,
        uid_hash: authResult.uidHash,
        ...(authResult.serverNonceEcho ? { server_nonce_echo: authResult.serverNonceEcho } : {}),
        server_timestamp_utc: new Date(nowMs).toISOString(),
        unlimited_free_access: true,
        workers_ai_bound: workersAiBound,
        configured_providers: configuredMap,
        active_providers: activeProviders,
        active_provider_count: activeProviders.length,
        live_probe: liveProbeResults
      },
      200,
      authHeaders
    );
  }

  if (method === "GET" && path === "/v1/models") {
    const forceRefresh = url.searchParams.get("refresh") === "true";
    const includeDead = url.searchParams.get("include_dead") === "true";
    const configuredSet = new Set(listConfiguredProviders(env));
    const nowMs = (options.nowFn ?? Date.now)();
    const discovery = await discoverLiveModels(env, {
      forceRefresh,
      fetchFn: options.fetchFn,
      nowFn: options.nowFn
    });
    const visibleModels = includeDead
      ? discovery.models
      : discovery.models.filter((entry) => !sharedDeadModelStore.isDead(entry.provider, entry.id, nowMs));
    return jsonResponse(
      {
        object: "list",
        free_tier_only: true,
        unlimited_free_access: true,
        updated_at: discovery.updatedAt,
        discovery_mode: discovery.cacheHit ? "cached_live" : "live_merged",
        cache_hit: discovery.cacheHit,
        cache_ttl_seconds: discovery.cacheTtlSeconds,
        added_models: discovery.addedModels,
        pruned_models: discovery.prunedModels,
        dead_cooldown_models: discovery.deadCooldownModels,
        provider_discovery: discovery.providerStatuses,
        failover_chain: DEFAULT_PRIORITY_ORDER,
        deprecation_aliases: DEPRECATION_ALIASES,
        data: visibleModels.map((entry) => ({
          id: entry.id,
          object: "model",
          owned_by: entry.provider,
          provider: entry.provider,
          display_name: entry.displayName,
          priority: entry.priority,
          capabilities: entry.capabilities,
          context_window: entry.contextWindow,
          free_tier: true,
          available: configuredSet.has(entry.provider),
          dead_cooldown: sharedDeadModelStore.isDead(entry.provider, entry.id, nowMs),
          aliases: entry.aliases ?? []
        }))
      },
      200,
      authHeaders
    );
  }

  if (method === "POST" && (path === "/v1/chat/completions" || path === "/v1/chat/super-mixed")) {
    let body: ChatCompletionRequestBody;
    try {
      body = (await request.json()) as ChatCompletionRequestBody;
    } catch {
      return jsonResponse(
        {
          error: {
            message: "Request body must be valid JSON.",
            type: "invalid_request_error",
            failed_stage: 1,
            stage_name: "TRANSPORT_HEADER_ENVELOPE"
          }
        },
        400,
        authHeaders
      );
    }
    const wantsParallel =
      path === "/v1/chat/super-mixed" ||
      ((body.model?.trim().toLowerCase() === "super-mixed" || body.parallel === true) && body.stream !== true);
    if (wantsParallel) {
      return handleSuperMixedParallel(body, env, {
        ...options,
        verificationHeaders: authHeaders
      });
    }
    return handleChatCompletionsWithFailover(body, env, {
      ...options,
      verificationHeaders: authHeaders
    });
  }

  if (method === "POST" && (path === "/v1/images/generations" || path === "/v1/images/generate" || path === "/v1/images/multi")) {
    let body: ImageGenerationRequestBody;
    try {
      body = (await request.json()) as ImageGenerationRequestBody;
    } catch {
      return jsonResponse(
        {
          error: {
            message: "Request body must be valid JSON.",
            type: "invalid_request_error",
            failed_stage: 1,
            stage_name: "TRANSPORT_HEADER_ENVELOPE"
          }
        },
        400,
        authHeaders
      );
    }
    if (path === "/v1/images/multi" || (Array.isArray(body.models) && body.models.length > 0)) {
      const resp = await handleMultiModelImageGeneration(body, env, { nowFn: options.nowFn });
      return withExtraHeaders(resp, authHeaders);
    }
    const wantsRawImage = (request.headers.get("Accept") ?? "").toLowerCase().includes("image/");
    const resp = await handleImageGeneration(body, env, { returnRawBytes: wantsRawImage, nowFn: options.nowFn });
    return withExtraHeaders(resp, authHeaders);
  }

  if (method === "POST" && path === "/v1/audio/speech") {
    let body: SpeechRequestBody;
    try {
      body = (await request.json()) as SpeechRequestBody;
    } catch {
      return jsonResponse(
        {
          error: {
            message: "Request body must be valid JSON.",
            type: "invalid_request_error",
            failed_stage: 1,
            stage_name: "TRANSPORT_HEADER_ENVELOPE"
          }
        },
        400,
        authHeaders
      );
    }
    const resp = await handleSpeechSynthesis(body, env);
    return withExtraHeaders(resp, authHeaders);
  }

  if (method === "GET" && path === "/v1/video/providers") {
    return handleGetVideoProviders(env, authHeaders);
  }

  if (method === "POST" && path === "/v1/video/plan") {
    let body: VideoPlanRequestBody;
    try {
      body = (await request.json()) as VideoPlanRequestBody;
    } catch {
      return jsonResponse(
        { error: { message: "Request body must be valid JSON.", type: "invalid_request_error" } },
        400,
        authHeaders
      );
    }
    return handlePostVideoPlan(body, env, authHeaders, options);
  }

  if (method === "POST" && path === "/v1/video/jobs") {
    let body: VideoCreateJobRequestBody;
    try {
      body = (await request.json()) as VideoCreateJobRequestBody;
    } catch {
      return jsonResponse(
        { error: { message: "Request body must be valid JSON.", type: "invalid_request_error" } },
        400,
        authHeaders
      );
    }
    return handlePostVideoJob(body, env, authResult.uidHash, authHeaders, options);
  }

  if (isVideoJobRoute) {
    const rest = path.slice("/v1/video/jobs/".length);
    const segments = rest.split("/").filter(Boolean);
    const jobId = segments[0] ? decodeURIComponent(segments[0]) : "";
    const action = segments[1] ?? "";

    if (method === "GET" && segments.length === 1 && jobId) {
      return handleGetVideoJob(jobId, env, authHeaders, options);
    }
    if (method === "GET" && segments.length === 2 && action === "content" && jobId) {
      return handleProxyVideoContent(jobId, env, authHeaders, options);
    }
    if (method === "POST" && segments.length === 2 && jobId) {
      let body: Record<string, unknown> = {};
      try {
        body = (await request.json()) as Record<string, unknown>;
      } catch {
        return jsonResponse(
          { error: { message: "Request body must be valid JSON.", type: "invalid_request_error" } },
          400,
          authHeaders
        );
      }
      if (action === "promote-draft") {
        return handlePromoteVideoDraft(
          jobId,
          body as {
            target_resolution?: VideoResolutionTier;
            prompt?: string;
            confirmPaidRender?: boolean;
            maxApprovedCostUsd?: number;
            draft_id?: string;
            interaction_id?: string;
            duration_sec?: number;
            aspect_ratio?: VideoAspectRatio;
          },
          env,
          authHeaders,
          options
        );
      }
      if (action === "edit") {
        return handleEditVideoJob(
          jobId,
          body as unknown as VideoCreateJobRequestBody & { edit_instruction?: string },
          env,
          authResult.uidHash,
          authHeaders,
          options
        );
      }
      if (action === "audit") {
        return handleAuditVideoJob(jobId, body, env, authHeaders, options);
      }
      if (action === "cancel") {
        return handleCancelVideoJob(jobId, env, authHeaders, options);
      }
    }
  }

  if (method === "GET" && path === "/v1/fusion/models") {
    return handleGetFusionModels(env, authHeaders);
  }

  if (method === "POST" && path === "/v1/fusion/route") {
    let body: OmniRouteRequestBody;
    try {
      body = (await request.json()) as OmniRouteRequestBody;
    } catch {
      return jsonResponse(
        { error: { message: "Request body must be valid JSON.", type: "invalid_request_error" } },
        400,
        authHeaders
      );
    }
    return handlePostFusionRoute(body, env, authHeaders);
  }

  if (method === "POST" && path === "/v1/fusion/handoff") {
    let body: FusionHandoffRequestBody;
    try {
      body = (await request.json()) as FusionHandoffRequestBody;
    } catch {
      return jsonResponse(
        { error: { message: "Request body must be valid JSON.", type: "invalid_request_error" } },
        400,
        authHeaders
      );
    }
    return handlePostFusionHandoff(body, env, authHeaders, options);
  }

  if (method === "GET" && path === "/v1/image/providers") {
    return handleGetImageProviders(env, authHeaders);
  }

  if (method === "POST" && path === "/v1/image/plan") {
    let body: ImagePlanRequestBody;
    try {
      body = (await request.json()) as ImagePlanRequestBody;
    } catch {
      return jsonResponse(
        { error: { message: "Request body must be valid JSON.", type: "invalid_request_error" } },
        400,
        authHeaders
      );
    }
    return handlePostImagePlan(body, env, authHeaders, options);
  }

  if (method === "POST" && path === "/v1/image/generate") {
    let body: ImageGenerateRequestBody;
    try {
      body = (await request.json()) as ImageGenerateRequestBody;
    } catch {
      return jsonResponse(
        { error: { message: "Request body must be valid JSON.", type: "invalid_request_error" } },
        400,
        authHeaders
      );
    }
    return handlePostImageGenerate(body, env, authResult.uidHash, authHeaders, options);
  }

  if (method === "POST" && path === "/v1/image/edit") {
    let body: ImageEditRequestBody;
    try {
      body = (await request.json()) as ImageEditRequestBody;
    } catch {
      return jsonResponse(
        { error: { message: "Request body must be valid JSON.", type: "invalid_request_error" } },
        400,
        authHeaders
      );
    }
    return handlePostImageEdit(body, env, authHeaders, options);
  }

  if (method === "POST" && path === "/v1/image/evaluate") {
    let body: ImageEvaluateRequestBody;
    try {
      body = (await request.json()) as ImageEvaluateRequestBody;
    } catch {
      return jsonResponse(
        { error: { message: "Request body must be valid JSON.", type: "invalid_request_error" } },
        400,
        authHeaders
      );
    }
    return handlePostImageEvaluate(body, env, authHeaders, options);
  }

  if (method === "POST" && path === "/v1/qa/audit") {
    let body: QaAuditRequestBody;
    try {
      body = (await request.json()) as QaAuditRequestBody;
    } catch {
      return jsonResponse(
        { error: { message: "Request body must be valid JSON.", type: "invalid_request_error" } },
        400,
        authHeaders
      );
    }
    return handlePostQaAudit(body, env, authHeaders, options);
  }

  if (method === "POST" && (path === "/v1/qa/autofix" || path === "/v1/qa/autofix/start")) {
    let body: AutoFixRequestBody;
    try {
      body = (await request.json()) as AutoFixRequestBody;
    } catch {
      return jsonResponse(
        { error: { message: "Request body must be valid JSON.", type: "invalid_request_error" } },
        400,
        authHeaders
      );
    }
    return handlePostQaAutoFix(
      body,
      env,
      request.headers.get("X-GitHub-Token"),
      authHeaders,
      options
    );
  }

  if (method === "POST" && path === "/v1/qa/autofix/step") {
    let body: AutoFixStepRequestBody;
    try {
      body = (await request.json()) as AutoFixStepRequestBody;
    } catch {
      return jsonResponse(
        { error: { message: "Request body must be valid JSON.", type: "invalid_request_error" } },
        400,
        authHeaders
      );
    }
    return handlePostQaAutoFixStep(
      body,
      env,
      request.headers.get("X-GitHub-Token"),
      authHeaders,
      options
    );
  }

  if (method === "GET" && path === "/v1/qa/autofix/status") {
    return handleGetQaAutoFixStatus(
      url,
      env,
      request.headers.get("X-GitHub-Token"),
      authHeaders,
      options
    );
  }

  return jsonResponse(
    { error: { message: `Route not found: ${method} ${path}`, type: "not_found" } },
    404,
    authHeaders
  );
}

export default {
  async fetch(request: Request, env: GatewayEnv): Promise<Response> {
    return handleGatewayRequest(request, env);
  }
};
