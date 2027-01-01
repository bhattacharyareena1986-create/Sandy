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
  sharedCooldownStore,
  type FailoverRuntimeOptions
} from "./failover.js";
import {
  handleImageGeneration,
  handleMultiModelImageGeneration,
  type ImageGenerationRequestBody
} from "./images.js";
import {
  handleGetVoices,
  handleMultiVoiceSpeech,
  type MultiVoiceSpeechRequestBody
} from "./audio/ttsRouter.js";
import { handlePostAudioAlign, type AudioAlignRequestBody } from "./audio/whisperAlign.js";
import { handlePostAudioSfx, type SfxGenerateRequestBody } from "./audio/sfxGenerator.js";
import { handlePostImageTranslate } from "./image/translator.js";
import { handlePostImageEmbed } from "./image/embeddings.js";
import { buildNeuronQuotaHeaders, getDailyNeuronSnapshot, handleGetQuota } from "./quota.js";
import {
  getProviderKeyPool,
  listConfiguredProviders,
  probeProviderKeyPool,
  SERVER_BRAND_NAME,
  SERVER_SERVICE_NAME,
  SERVER_VERSION,
  type ChatCompletionRequestBody,
  type GatewayEnv
} from "./providers.js";
import { discoverLiveModels, sharedDeadModelStore } from "./discovery.js";
import { DEFAULT_PRIORITY_ORDER, DEPRECATION_ALIASES, normalizeProviderKey } from "./registry.js";
import {
  buildCorsHeaders,
  checkEdgeRateLimit,
  jsonResponse,
  structuredErrorResponse
} from "./security.js";
import {
  buildVerificationHeaders,
  failureToResponse,
  runVerificationPipeline,
  sha256Hex,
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
  handleGetFusionRegistry,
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
  executionCtx?: { waitUntil(promise: Promise<unknown>): void };
}

const VERIFY_CACHE_TTL_MS = 60_000;
const VERIFY_FAST_PROBE_TIMEOUT_MS = 2_500;
const verifyProbeCache = new Map<string, { expiresAtMs: number; probes: Awaited<ReturnType<typeof probeProviderKeyPool>>[] }>();

export function clearVerifyProbeCacheForTest(): void {
  verifyProbeCache.clear();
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

  // Ultra-light warm-up ping for Android OkHttp connection pool
  if (method === "HEAD" && path === "/v1/health") {
    return new Response(null, {
      status: 200,
      headers: {
        ...buildCorsHeaders(),
        "X-Server-Brand": SERVER_BRAND_NAME,
        "X-Server-Version": SERVER_VERSION,
        "Cache-Control": "no-store"
      }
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
      brand_name: SERVER_BRAND_NAME,
      service: SERVER_SERVICE_NAME,
      version: SERVER_VERSION,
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
    path === "/v1/quota" ||
    path === "/v1/keys/pool" ||
    path === "/v1/voices" ||
    path === "/v1/models" ||
    path === "/v1/chat/completions" ||
    path === "/v1/chat/super-mixed" ||
    path === "/v1/images/generations" ||
    path === "/v1/images/generate" ||
    path === "/v1/images/multi" ||
    path === "/v1/audio/speech" ||
    path === "/v1/audio/align" ||
    path === "/v1/audio/sfx" ||
    path === "/v1/video/providers" ||
    path === "/v1/video/plan" ||
    path === "/v1/video/jobs" ||
    path === "/v1/image/providers" ||
    path === "/v1/image/plan" ||
    path === "/v1/image/generate" ||
    path === "/v1/image/edit" ||
    path === "/v1/image/evaluate" ||
    path === "/v1/image/translate" ||
    path === "/v1/image/embed" ||
    path === "/v1/fusion/models" ||
    path === "/v1/fusion/registry" ||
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
      path === "/v1/audio/align" ||
      path === "/v1/audio/sfx" ||
      path === "/v1/video/plan" ||
      path === "/v1/video/jobs" ||
      path === "/v1/image/plan" ||
      path === "/v1/image/generate" ||
      path === "/v1/image/edit" ||
      path === "/v1/image/evaluate" ||
      path === "/v1/image/translate" ||
      path === "/v1/image/embed" ||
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

  // Optional edge rate limiter keyed by verified uidHash (fails open if unbound).
  if (path !== "/v1/auth/verify" && path !== "/v1/verify") {
    const allowed = await checkEdgeRateLimit(env.MY_RATE_LIMITER ?? env.RATE_LIMITER, authResult.uidHash);
    if (!allowed) {
      return structuredErrorResponse(
        "UPSTREAM_RATE_LIMITED",
        "Rate limit exceeded on edge gateway. Please retry shortly.",
        429,
        { ...authHeaders, "Retry-After": "30" }
      );
    }
  }

  // Zero-secret key pool health & instant activation readout
  if (method === "GET" && path === "/v1/keys/pool") {
    const providerQuery = (url.searchParams.get("provider") ?? "all").trim().toLowerCase();
    const nowMs = (options.nowFn ?? Date.now)();
    const targetProviders =
      providerQuery === "all" || !providerQuery
        ? DEFAULT_PRIORITY_ORDER
        : (() => {
            const norm = normalizeProviderKey(providerQuery);
            return norm ? [norm] : [];
          })();
    if (targetProviders.length === 0) {
      return structuredErrorResponse(
        "KEY_POOL_EXHAUSTED",
        `Unknown provider '${providerQuery}'.`,
        400,
        authHeaders
      );
    }
    const pools = targetProviders.map((provider) => {
      const totalKeys = getProviderKeyPool(env, provider).length;
      const summary = sharedCooldownStore.getKeyHealthSummary(provider, totalKeys, nowMs);
      return {
        ...summary,
        configured: totalKeys > 0
      };
    });
    const activeProviderCount = pools.filter((p) => p.configured).length;
    const totalActiveKeys = pools.reduce((acc, p) => acc + p.healthy_keys, 0);
    return jsonResponse(
      {
        brand_name: SERVER_BRAND_NAME,
        service: SERVER_SERVICE_NAME,
        version: SERVER_VERSION,
        timestamp_utc: new Date(nowMs).toISOString(),
        active_provider_count: activeProviderCount,
        total_healthy_keys: totalActiveKeys,
        providers: pools
      },
      200,
      { ...authHeaders, "Cache-Control": "no-store" }
    );
  }

  if (method === "GET" && path === "/v1/quota") {
    return handleGetQuota(authResult.uidHash, env, authHeaders, (options.nowFn ?? Date.now)());
  }

  if (method === "GET" && path === "/v1/voices") {
    return handleGetVoices(authHeaders);
  }

  if ((method === "GET" || method === "POST") && (path === "/v1/auth/verify" || path === "/v1/verify")) {
    const activeProviders = listConfiguredProviders(env);
    const configuredMap: Record<string, boolean> = {};
    for (const p of DEFAULT_PRIORITY_ORDER) {
      configuredMap[p] = activeProviders.includes(p);
    }

    const modeParam = (url.searchParams.get("mode") ?? "").trim().toLowerCase();
    let wantsLiveProbe = url.searchParams.get("live_probe") === "true" || modeParam === "live";
    const isFastMode = modeParam === "fast";
    if (!wantsLiveProbe && !isFastMode && method === "POST") {
      try {
        const rawText = await request.text();
        if (rawText.trim().length > 0) {
          const parsed = JSON.parse(rawText) as { live_probe?: unknown; mode?: unknown };
          wantsLiveProbe = parsed.live_probe === true || String(parsed.mode ?? "").toLowerCase() === "live";
        }
      } catch {
        // Optional body; ignore invalid JSON on verify probe.
      }
    }

    const nowFn = options.nowFn ?? Date.now;
    const nowMs = nowFn();
    const keySignature = activeProviders
      .slice()
      .sort()
      .map((p) => `${p}:${getProviderKeyPool(env, p).join(",")}`)
      .join("|");
    const cacheKey = await sha256Hex(keySignature);
    const runFastProbes = async () => {
      const settled = await Promise.allSettled(
        activeProviders.map((provider) =>
          probeProviderKeyPool(env, provider, options.fetchFn ?? fetch, nowFn, VERIFY_FAST_PROBE_TIMEOUT_MS)
        )
      );
      return settled.map((res, idx) =>
        res.status === "fulfilled"
          ? res.value
          : {
              provider: activeProviders[idx],
              ok: false,
              http_status: 504,
              latency_ms: VERIFY_FAST_PROBE_TIMEOUT_MS,
              working_keys: 0,
              total_keys: getProviderKeyPool(env, activeProviders[idx]).length,
              error: res.reason instanceof Error ? res.reason.message : "Probe failed"
            }
      );
    };

    let liveProbeResults: Awaited<ReturnType<typeof probeProviderKeyPool>>[] = [];
    let verifyCacheStatus = "BYPASS";
    if (wantsLiveProbe) {
      const cached = verifyProbeCache.get(cacheKey);
      if (cached && cached.expiresAtMs > nowMs && url.searchParams.get("refresh") !== "true") {
        liveProbeResults = cached.probes;
        verifyCacheStatus = "HIT";
        if (cached.expiresAtMs - nowMs < VERIFY_CACHE_TTL_MS / 2 && options.executionCtx?.waitUntil) {
          options.executionCtx.waitUntil(
            runFastProbes().then((fresh) => {
              verifyProbeCache.set(cacheKey, { expiresAtMs: nowFn() + VERIFY_CACHE_TTL_MS, probes: fresh });
            })
          );
          verifyCacheStatus = "SWR";
        }
      } else {
        liveProbeResults = await runFastProbes();
        verifyProbeCache.set(cacheKey, { expiresAtMs: nowMs + VERIFY_CACHE_TTL_MS, probes: liveProbeResults });
        verifyCacheStatus = "MISS";
      }
    } else if (isFastMode) {
      const cached = verifyProbeCache.get(cacheKey);
      if (cached) {
        liveProbeResults = cached.probes;
        verifyCacheStatus = cached.expiresAtMs > nowMs ? "HIT" : "STALE";
        if (cached.expiresAtMs <= nowMs && options.executionCtx?.waitUntil) {
          options.executionCtx.waitUntil(
            runFastProbes().then((fresh) => {
              verifyProbeCache.set(cacheKey, { expiresAtMs: nowFn() + VERIFY_CACHE_TTL_MS, probes: fresh });
            })
          );
        }
      }
    }

    const workersAiBound = Boolean(env.AI && typeof env.AI.run === "function");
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
          brand_name: SERVER_BRAND_NAME,
          service: SERVER_SERVICE_NAME,
          version: SERVER_VERSION,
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
            code: "KEY_POOL_EXHAUSTED",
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
          "X-Gateway-Auth-Stage": "3/5-STAGE4-FAILED",
          "X-Gateway-Cache-Status": verifyCacheStatus
        }
      );
    }

    return jsonResponse(
      {
        verified: true,
        brand_name: SERVER_BRAND_NAME,
        service: SERVER_SERVICE_NAME,
        version: SERVER_VERSION,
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
      { ...authHeaders, "X-Gateway-Cache-Status": verifyCacheStatus }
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
    const ifNoneMatch = request.headers.get("If-None-Match");
    if (!forceRefresh && ifNoneMatch && ifNoneMatch.trim() === discovery.etag) {
      return new Response(null, {
        status: 304,
        headers: {
          ...buildCorsHeaders(),
          ...authHeaders,
          ETag: discovery.etag,
          "Cache-Control": `private, max-age=${Math.min(3600, discovery.cacheTtlSeconds)}`
        }
      });
    }
    const visibleModels = includeDead
      ? discovery.models
      : discovery.models.filter((entry) => !sharedDeadModelStore.isDead(entry.provider, entry.id, nowMs));
    return jsonResponse(
      {
        object: "list",
        brand_name: SERVER_BRAND_NAME,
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
      {
        ...authHeaders,
        ETag: discovery.etag,
        "Cache-Control": `private, max-age=${Math.min(3600, discovery.cacheTtlSeconds)}`
      }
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
    let body: MultiVoiceSpeechRequestBody;
    try {
      body = (await request.json()) as MultiVoiceSpeechRequestBody;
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
    const resp = await handleMultiVoiceSpeech(body, env, { fetchFn: options.fetchFn, authHeaders });
    const quotaSnap = await getDailyNeuronSnapshot(authResult.uidHash, env, (options.nowFn ?? Date.now)());
    return withExtraHeaders(resp, buildNeuronQuotaHeaders(quotaSnap));
  }

  if (method === "POST" && path === "/v1/audio/align") {
    let body: AudioAlignRequestBody;
    try {
      body = (await request.json()) as AudioAlignRequestBody;
    } catch {
      return jsonResponse(
        { error: { message: "Request body must be valid JSON.", type: "invalid_request_error" } },
        400,
        authHeaders
      );
    }
    return handlePostAudioAlign(body, env, authHeaders);
  }

  if (method === "POST" && path === "/v1/audio/sfx") {
    let body: SfxGenerateRequestBody;
    try {
      body = (await request.json()) as SfxGenerateRequestBody;
    } catch {
      return jsonResponse(
        { error: { message: "Request body must be valid JSON.", type: "invalid_request_error" } },
        400,
        authHeaders
      );
    }
    return handlePostAudioSfx(body, env, authHeaders, options.fetchFn ?? fetch);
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
    const headerOrQueryToken =
      request.headers.get("X-Video-Job-Token")?.trim() ||
      url.searchParams.get("job_token")?.trim() ||
      undefined;

    if (method === "GET" && segments.length === 1 && jobId) {
      return handleGetVideoJob(jobId, env, authHeaders, {
        ...options,
        videoJobToken: headerOrQueryToken
      });
    }
    if (method === "GET" && segments.length === 2 && action === "content" && jobId) {
      return handleProxyVideoContent(jobId, env, authHeaders, {
        ...options,
        videoJobToken: headerOrQueryToken
      });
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
      const bodyJobToken =
        typeof body.job_token === "string" && body.job_token.trim().length > 0
          ? body.job_token.trim()
          : headerOrQueryToken;
      const videoRuntime = {
        ...options,
        videoJobToken: bodyJobToken
      };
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
            job_token?: string;
          },
          env,
          authHeaders,
          videoRuntime
        );
      }
      if (action === "edit") {
        return handleEditVideoJob(
          jobId,
          body as unknown as VideoCreateJobRequestBody & { edit_instruction?: string },
          env,
          authResult.uidHash,
          authHeaders,
          videoRuntime
        );
      }
      if (action === "audit") {
        return handleAuditVideoJob(jobId, body, env, authHeaders, options);
      }
      if (action === "cancel") {
        return handleCancelVideoJob(jobId, env, authHeaders, videoRuntime);
      }
    }
  }

  if (method === "GET" && path === "/v1/fusion/models") {
    return handleGetFusionModels(env, authHeaders);
  }
  if (method === "GET" && path === "/v1/fusion/registry") {
    return handleGetFusionRegistry(env, authHeaders);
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
    const resp = await handlePostImageGenerate(body, env, authResult.uidHash, authHeaders, options);
    const quotaSnap = await getDailyNeuronSnapshot(authResult.uidHash, env, (options.nowFn ?? Date.now)());
    return withExtraHeaders(resp, buildNeuronQuotaHeaders(quotaSnap));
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
    const resp = await handlePostImageEdit(body, env, authHeaders, options, authResult.uidHash);
    const quotaSnap = await getDailyNeuronSnapshot(authResult.uidHash, env, (options.nowFn ?? Date.now)());
    return withExtraHeaders(resp, buildNeuronQuotaHeaders(quotaSnap));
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

  if (method === "POST" && path === "/v1/image/translate") {
    let body: { text?: string; prompt?: string; source_language?: string; target_language?: string; exact_text?: string };
    try {
      body = (await request.json()) as typeof body;
    } catch {
      return jsonResponse(
        { error: { message: "Request body must be valid JSON.", type: "invalid_request_error" } },
        400,
        authHeaders
      );
    }
    return handlePostImageTranslate(body, env, authHeaders);
  }

  if (method === "POST" && path === "/v1/image/embed") {
    let body: { text?: string; query?: string; prompt?: string; image_base64?: string };
    try {
      body = (await request.json()) as typeof body;
    } catch {
      return jsonResponse(
        { error: { message: "Request body must be valid JSON.", type: "invalid_request_error" } },
        400,
        authHeaders
      );
    }
    return handlePostImageEmbed(body, env, authHeaders);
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
  async fetch(
    request: Request,
    env: GatewayEnv,
    ctx?: { waitUntil(promise: Promise<unknown>): void }
  ): Promise<Response> {
    return handleGatewayRequest(request, env, { executionCtx: ctx });
  }
};
