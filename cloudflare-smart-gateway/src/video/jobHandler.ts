/**
 * Carbon Fusion Video API Request Handlers (Workers Endpoints /v1/video/*).
 * Enforces Zero-Spend Billing Guard, stateless cross-isolate job handles, circuit breaker updates,
 * secret redaction, and strict honesty between LIVE_VIDEO_RENDER vs FREE_DIRECTOR_STORYBOARD_MODE.
 */

import type { FailoverRuntimeOptions } from "../failover.js";
import { collectAllConfiguredSecrets, type GatewayEnv } from "../providers.js";
import { jsonResponse, redactSecrets } from "../security.js";
import { sha256Hex } from "../verificationPipeline.js";
import {
  UPSTREAM_MODEL_UNAVAILABLE_CODE,
  UpstreamVideoModelError,
  type AdapterPollResult,
  type AdapterSubmitParams
} from "./adapters/adapterTypes.js";
import { pollGeminiOmniJob, submitGeminiOmniJob } from "./adapters/geminiOmni.js";
import { pollKlingJob, promoteKlingDraftToFinal, submitKlingJob } from "./adapters/kling.js";
import { META_MUSE_BASE, pollMetaMuseJob, submitMetaMuseJob, validateMetaMuseReferences } from "./adapters/metaMuse.js";
import { pollRunwayJob, submitRunwayJob } from "./adapters/runway.js";
import { pollSeedanceJob, submitSeedanceJob } from "./adapters/seedance.js";
import { DEFAULT_OPENAI_VIDEO_BASE, pollSoraJob, submitSoraJob } from "./adapters/sora.js";
import { pollVeoJob, submitVeoJob } from "./adapters/veo.js";
import { pollWanJob, submitWanJob } from "./adapters/wan.js";
import {
  pollHuggingFaceVideoJob,
  readCachedHfBinaryVideo,
  submitHuggingFaceVideoJob
} from "./adapters/huggingFaceVideo.js";
import {
  estimateVideoCost,
  normalizeResolutionForProvider,
  validatePaidRenderApproval
} from "./costEstimator.js";
import { runVideoDirectorBrain } from "./directorBrain.js";
import { runVideoQaAudit, type VideoQaAuditRequest } from "./qaAuditor.js";
import {
  buildVideoProviderCatalog,
  classifyVideoUpstreamFailure,
  listConfiguredPaidVideoProviders,
  scoreVideoProviders,
  sharedVideoCircuitBreaker
} from "./router.js";
import type {
  CarbonVideoJob,
  NormalizedVideoJobStatus,
  VideoAspectRatio,
  VideoCreateJobRequestBody,
  VideoExecutionMode,
  VideoPlanRequestBody,
  VideoProviderId,
  VideoResolutionTier
} from "./types.js";

export type VideoJobRuntimeOptions = FailoverRuntimeOptions & {
  videoJobToken?: string;
};

interface StatelessJobEnvelope {
  v: 1;
  p: VideoProviderId;
  m: string;
  u: string;
  d?: boolean;
  dr?: string;
  i?: string;
  r: VideoResolutionTier;
  dur: number;
  ar: VideoAspectRatio;
  cost: number;
  c: string;
  exp?: string;
}

const MAX_IN_ISOLATE_JOBS = 256;
const CANCEL_CACHE_TTL_SEC = 3600;
const VIDEO_JOB_KV_TTL_SEC = 3600;
const VIDEO_JOB_TOKEN_TTL_MS = 24 * 60 * 60 * 1000;
const CANCEL_CACHE_BASE_URL = "https://sandy-cancel-cache.internal/v1/video/jobs/";
const VIDEO_JOB_KV_PREFIX = "video_job:";

interface VideoJobTokenPayload {
  v: 1;
  jobId: string;
  provider: VideoProviderId | "carbon_storyboard";
  modelId: string;
  providerJobId?: string;
  draftId?: string;
  interactionId?: string;
  mode: VideoExecutionMode;
  status?: NormalizedVideoJobStatus;
  resolution: VideoResolutionTier;
  durationSec: number;
  aspectRatio: VideoAspectRatio;
  estimatedCostUsd: number;
  videoUrl?: string;
  expiresAt?: string;
  isDraft?: boolean;
  createdAt: string;
  expMs: number;
}

interface EdgeCancelCache {
  match(request: Request | string): Promise<Response | undefined>;
  put(request: Request | string, response: Response): Promise<void>;
}

const inIsolateJobStore = new Map<string, CarbonVideoJob>();
let cancelCacheOverrideForTest: EdgeCancelCache | null | undefined = undefined;

function encodeB64Url(bytes: Uint8Array): string {
  let bin = "";
  for (const b of bytes) bin += String.fromCharCode(b);
  return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

function decodeB64UrlToBytes(seg: string): Uint8Array | null {
  if (!/^[A-Za-z0-9\-_]+$/.test(seg)) return null;
  const padded = seg.replace(/-/g, "+").replace(/_/g, "/");
  const mod = padded.length % 4;
  const norm = mod === 0 ? padded : padded + "=".repeat(4 - mod);
  try {
    const bin = atob(norm);
    const bytes = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
    return bytes;
  } catch {
    return null;
  }
}

async function getVideoTokenHmacKey(env: GatewayEnv, usage: "sign" | "verify"): Promise<CryptoKey | null> {
  if (typeof crypto === "undefined" || !crypto.subtle) return null;
  const secretMaterial =
    env.GATEWAY_CLIENT_TOKEN?.trim() ||
    `${env.FIREBASE_PROJECT_ID?.trim() || "sandy"}:video-job-hmac-v1`;
  const keyBytes = new TextEncoder().encode(`sandy-video-job-token:${secretMaterial}`);
  return crypto.subtle.importKey(
    "raw",
    keyBytes,
    { name: "HMAC", hash: "SHA-256" },
    false,
    [usage]
  );
}

async function issueSignedVideoJobToken(
  env: GatewayEnv,
  job: CarbonVideoJob,
  nowMs: number,
  isDraft?: boolean
): Promise<string | undefined> {
  try {
    const key = await getVideoTokenHmacKey(env, "sign");
    if (!key) return undefined;
    const payload: VideoJobTokenPayload = {
      v: 1,
      jobId: job.job_id,
      provider: job.provider,
      modelId: job.model_id,
      providerJobId: job.upstream_id,
      draftId: job.draft_id,
      interactionId: job.interaction_id,
      mode: job.mode,
      status: job.status,
      resolution: job.resolution,
      durationSec: job.duration_sec,
      aspectRatio: job.aspect_ratio,
      estimatedCostUsd: job.estimated_cost_usd,
      videoUrl: job.video_url,
      expiresAt: job.expires_at,
      isDraft: isDraft ?? job.status === "RENDERING_DRAFT",
      createdAt: job.created_at,
      expMs: nowMs + VIDEO_JOB_TOKEN_TTL_MS
    };
    const payloadB64 = encodeB64Url(new TextEncoder().encode(JSON.stringify(payload)));
    const sigBuf = await crypto.subtle.sign(
      "HMAC",
      key,
      new TextEncoder().encode(payloadB64)
    );
    const sigB64 = encodeB64Url(new Uint8Array(sigBuf));
    return `vjt1_${payloadB64}.${sigB64}`;
  } catch {
    return undefined;
  }
}

async function verifySignedVideoJobToken(
  env: GatewayEnv,
  token: string,
  expectedJobId: string,
  nowMs: number
): Promise<VideoJobTokenPayload | null> {
  const trimmed = token.trim();
  if (!trimmed.startsWith("vjt1_")) return null;
  const body = trimmed.slice(5);
  const dotIdx = body.indexOf(".");
  if (dotIdx <= 0 || dotIdx >= body.length - 1) return null;
  const payloadB64 = body.slice(0, dotIdx);
  const sigB64 = body.slice(dotIdx + 1);
  const sigBytes = decodeB64UrlToBytes(sigB64);
  const payloadBytes = decodeB64UrlToBytes(payloadB64);
  if (!sigBytes || !payloadBytes) return null;
  try {
    const key = await getVideoTokenHmacKey(env, "verify");
    if (!key) return null;
    const sigArrayBuffer = sigBytes.slice().buffer as ArrayBuffer;
    const ok = await crypto.subtle.verify(
      "HMAC",
      key,
      sigArrayBuffer,
      new TextEncoder().encode(payloadB64)
    );
    if (!ok) return null;
    const parsed = JSON.parse(new TextDecoder().decode(payloadBytes)) as VideoJobTokenPayload;
    if (!parsed || parsed.v !== 1 || parsed.jobId !== expectedJobId || parsed.expMs <= nowMs) {
      return null;
    }
    return parsed;
  } catch {
    return null;
  }
}

function reconstructJobFromToken(
  tokenPayload: VideoJobTokenPayload,
  nowIso: string
): CarbonVideoJob {
  return {
    job_id: tokenPayload.jobId,
    provider: tokenPayload.provider,
    model_id: tokenPayload.modelId,
    mode: tokenPayload.mode,
    engine_tier:
      tokenPayload.mode === "FREE_DIRECTOR_STORYBOARD_MODE"
        ? "STORYBOARD_CINEMA_FALLBACK"
        : "NEURAL_VIDEO_TRUE_MOTION",
    status: tokenPayload.status ?? "QUEUED",
    upstream_id: tokenPayload.providerJobId,
    draft_id: tokenPayload.draftId,
    interaction_id: tokenPayload.interactionId,
    video_url: tokenPayload.videoUrl,
    expires_at: tokenPayload.expiresAt,
    estimated_cost_usd: tokenPayload.estimatedCostUsd,
    resolution: tokenPayload.resolution,
    duration_sec: tokenPayload.durationSec,
    aspect_ratio: tokenPayload.aspectRatio,
    created_at: tokenPayload.createdAt,
    updated_at: nowIso,
    metadata: { recovered_from_job_token: true }
  };
}

async function readJobFromKv(env: GatewayEnv, jobId: string): Promise<CarbonVideoJob | null> {
  const kv = env.VIDEO_JOBS_KV;
  if (!kv || typeof kv.get !== "function") return null;
  try {
    const raw = await kv.get(`${VIDEO_JOB_KV_PREFIX}${jobId}`, "text");
    if (!raw) return null;
    const parsed = JSON.parse(raw) as CarbonVideoJob;
    if (parsed && parsed.job_id === jobId) return parsed;
    return null;
  } catch {
    return null;
  }
}

async function writeJobToKv(env: GatewayEnv, job: CarbonVideoJob): Promise<void> {
  const kv = env.VIDEO_JOBS_KV;
  if (!kv || typeof kv.put !== "function") return;
  try {
    await kv.put(`${VIDEO_JOB_KV_PREFIX}${job.job_id}`, JSON.stringify(job), {
      expirationTtl: VIDEO_JOB_KV_TTL_SEC
    });
  } catch {
    // Ignore transient KV write errors; RAM + signed job_token remain intact.
  }
}

function jobStateUnavailableResponse(
  jobId: string,
  authHeaders: Record<string, string>,
  reason?: string
): Response {
  return jsonResponse(
    {
      status: "JOB_STATE_UNAVAILABLE",
      job_id: jobId,
      error: {
        code: "JOB_STATE_UNAVAILABLE",
        type: "job_state_unavailable",
        message:
          reason ??
          `Video job '${jobId}' state is unavailable (missing from isolate store, KV, and valid signed job_token).`
      }
    },
    410,
    authHeaders
  );
}

function getEdgeCancelCache(): EdgeCancelCache | null {
  if (cancelCacheOverrideForTest !== undefined) {
    return cancelCacheOverrideForTest;
  }
  try {
    const candidate = (globalThis as unknown as { caches?: { default?: EdgeCancelCache } }).caches?.default;
    if (candidate && typeof candidate.match === "function" && typeof candidate.put === "function") {
      return candidate;
    }
  } catch {
    // Non-Workers runtime (Node unit tests) — fall back to in-isolate store.
  }
  return null;
}

function cancelCacheKey(jobId: string): string {
  return `${CANCEL_CACHE_BASE_URL}${encodeURIComponent(jobId)}`;
}

function getJobFromStore(jobId: string): CarbonVideoJob | undefined {
  const existing = inIsolateJobStore.get(jobId);
  if (!existing) return undefined;
  // Refresh LRU recency by moving key to insertion tail.
  inIsolateJobStore.delete(jobId);
  inIsolateJobStore.set(jobId, existing);
  return existing;
}

function setJobInStore(jobId: string, job: CarbonVideoJob): void {
  if (inIsolateJobStore.has(jobId)) {
    inIsolateJobStore.delete(jobId);
  }
  inIsolateJobStore.set(jobId, job);
  while (inIsolateJobStore.size > MAX_IN_ISOLATE_JOBS) {
    const oldestKey = inIsolateJobStore.keys().next().value;
    if (oldestKey === undefined) break;
    inIsolateJobStore.delete(oldestKey);
  }
}

async function persistCancellationMarker(cancelledJob: CarbonVideoJob): Promise<void> {
  const cache = getEdgeCancelCache();
  if (!cache) return;
  try {
    const key = cancelCacheKey(cancelledJob.job_id);
    const resp = new Response(JSON.stringify(cancelledJob), {
      status: 200,
      headers: {
        "Content-Type": "application/json; charset=utf-8",
        "Cache-Control": `public, max-age=${CANCEL_CACHE_TTL_SEC}`
      }
    });
    await cache.put(key, resp);
  } catch {
    // Safe fallback if Cache API rejects or is unavailable in the current isolate/runtime.
  }
}

async function readCancellationMarker(jobId: string): Promise<CarbonVideoJob | null> {
  const cache = getEdgeCancelCache();
  if (!cache) return null;
  try {
    const hit = await cache.match(cancelCacheKey(jobId));
    if (!hit) return null;
    const parsed = (await hit.json()) as CarbonVideoJob;
    if (parsed && parsed.job_id === jobId && parsed.status === "CANCELLED") {
      return parsed;
    }
  } catch {
    // Ignore cache read failures and continue to regular lookup.
  }
  return null;
}

function buildCancelledFallbackJob(
  jobId: string,
  envelope: StatelessJobEnvelope,
  nowIso: string
): CarbonVideoJob {
  return {
    job_id: jobId,
    provider: envelope.p,
    model_id: envelope.m,
    mode: "LIVE_VIDEO_RENDER",
    status: "CANCELLED",
    upstream_id: envelope.u,
    draft_id: envelope.dr,
    interaction_id: envelope.i,
    estimated_cost_usd: envelope.cost,
    resolution: envelope.r,
    duration_sec: envelope.dur,
    aspect_ratio: envelope.ar,
    created_at: envelope.c,
    updated_at: nowIso,
    metadata: { cancelled_by_user: true, cross_isolate_cache_hit: true }
  };
}

function encodeJobHandle(env: StatelessJobEnvelope): string {
  const bytes = new TextEncoder().encode(JSON.stringify(env));
  const b64url = encodeB64Url(bytes);
  return `cfj1_${b64url}`;
}

function decodeJobHandle(jobId: string): StatelessJobEnvelope | null {
  if (!jobId.startsWith("cfj1_")) return null;
  const seg = jobId.slice(5);
  const bytes = decodeB64UrlToBytes(seg);
  if (!bytes) return null;
  try {
    const parsed = JSON.parse(new TextDecoder().decode(bytes)) as StatelessJobEnvelope;
    if (parsed && parsed.v === 1 && parsed.p && parsed.u) return parsed;
    return null;
  } catch {
    return null;
  }
}

function resolveProviderPrompt(
  provider: VideoProviderId,
  rawPrompt: string,
  blueprint?: CarbonVideoJob["blueprint"]
): string {
  if (!blueprint) return rawPrompt;
  switch (provider) {
    case "gemini_omni":
      return blueprint.compiled_prompts.gemini_omni;
    case "kling":
      return blueprint.compiled_prompts.kling;
    case "meta_muse":
      return blueprint.compiled_prompts.meta_muse;
    case "seedance":
      return blueprint.compiled_prompts.seedance;
    case "wan":
      return blueprint.compiled_prompts.wan;
    case "veo":
      return blueprint.compiled_prompts.veo;
    case "huggingface":
      return blueprint.compiled_prompts.huggingface ?? blueprint.compiled_prompts.veo;
    case "sora":
      return blueprint.compiled_prompts.sora ?? blueprint.compiled_prompts.veo;
    case "runway":
      return blueprint.compiled_prompts.kling.slice(0, 2000);
  }
}

async function dispatchSubmit(
  provider: VideoProviderId,
  env: GatewayEnv,
  params: AdapterSubmitParams,
  fetchImpl: typeof fetch
) {
  switch (provider) {
    case "gemini_omni":
      return submitGeminiOmniJob(env, params, fetchImpl);
    case "kling":
      return submitKlingJob(env, params, fetchImpl);
    case "meta_muse":
      return submitMetaMuseJob(env, params, fetchImpl);
    case "seedance":
      return submitSeedanceJob(env, params, fetchImpl);
    case "wan":
      return submitWanJob(env, params, fetchImpl);
    case "veo":
      return submitVeoJob(env, params, fetchImpl);
    case "huggingface":
      return submitHuggingFaceVideoJob(env, params, fetchImpl);
    case "sora":
      return submitSoraJob(env, params, fetchImpl);
    case "runway":
      return submitRunwayJob(env, params, fetchImpl);
  }
}

async function dispatchPoll(
  provider: VideoProviderId,
  env: GatewayEnv,
  upstreamId: string,
  isDraft: boolean,
  fetchImpl: typeof fetch
): Promise<AdapterPollResult> {
  switch (provider) {
    case "gemini_omni":
      return pollGeminiOmniJob(env, upstreamId, { isDraft, fetchImpl });
    case "kling":
      return pollKlingJob(env, upstreamId, { isDraft, fetchImpl });
    case "meta_muse":
      return pollMetaMuseJob(env, upstreamId, { fetchImpl });
    case "seedance":
      return pollSeedanceJob(env, upstreamId, { isDraft, fetchImpl });
    case "wan":
      return pollWanJob(env, upstreamId, { fetchImpl });
    case "veo":
      return pollVeoJob(env, upstreamId, { fetchImpl });
    case "huggingface":
      return pollHuggingFaceVideoJob(env, upstreamId, { fetchImpl });
    case "sora":
      return pollSoraJob(env, upstreamId, { isDraft, fetchImpl });
    case "runway":
      return pollRunwayJob(env, upstreamId, { fetchImpl });
  }
}

export function handleGetVideoProviders(
  env: GatewayEnv,
  authHeaders: Record<string, string>
): Response {
  const catalog = buildVideoProviderCatalog(env);
  const configured = catalog.filter((c) => c.configured);
  return jsonResponse(
    {
      engine: "CARBON_FUSION_VIDEO_INTELLIGENCE",
      free_director_mode_available: true,
      has_paid_video_provider: configured.length > 0,
      configured_video_provider_count: configured.length,
      providers: catalog,
      billing_policy: {
        draft_first_default: true,
        requires_explicit_user_confirmation: true
      },
      timestamp: new Date().toISOString()
    },
    200,
    authHeaders
  );
}

export async function handlePostVideoPlan(
  body: VideoPlanRequestBody,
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
  const blueprint = await runVideoDirectorBrain(body, env, runtime);
  const refs = Array.isArray(body.references) ? body.references : [];
  const preferred = body.preferred_provider?.trim().toLowerCase() as VideoProviderId | undefined;
  const ranked = scoreVideoProviders({
    env,
    intent: blueprint.intent,
    durationSec: blueprint.target_duration_sec,
    aspectRatio: blueprint.aspect_ratio,
    resolutionTier: blueprint.resolution_tier,
    includeAudio: blueprint.include_audio,
    references: refs,
    preferredProvider: preferred,
    nowMs: nowFn()
  });

  const configuredEligible = ranked.filter(
    (r) => r.configured && r.eligible && r.model_slug_verified !== false
  );
  const hasOnlyUnverifiedPreview =
    configuredEligible.length === 0 &&
    ranked.some((r) => r.configured && r.eligible && r.model_slug_verified === false);
  const hasPaidProvider = configuredEligible.length > 0;
  const mode =
    body.free_plan_mode === true || !hasPaidProvider
      ? "FREE_DIRECTOR_STORYBOARD_MODE"
      : "LIVE_VIDEO_RENDER";

  const costMatrix = ranked.map((r) =>
    estimateVideoCost({
      provider: r.provider,
      modelId: r.model_id,
      durationSec: blueprint.target_duration_sec,
      finalResolution: blueprint.resolution_tier,
      includeAudio: blueprint.include_audio
    })
  );

  return jsonResponse(
    {
      engine: "CARBON_FUSION_VIDEO_INTELLIGENCE",
      mode,
      free_director_mode_available: true,
      has_paid_video_provider: hasPaidProvider,
      blueprint,
      recommended_provider: configuredEligible[0]?.provider ?? null,
      ranked_providers: ranked,
      cost_matrix: costMatrix,
      zero_spend_notice:
        mode === "FREE_DIRECTOR_STORYBOARD_MODE"
          ? hasOnlyUnverifiedPreview
            ? "Configured video provider uses an unverified preview model slug. Set its *_MODEL_ID env override to enable auto-routing, or use Free 4D Director & Storyboard Mode ($0.00)."
            : "No paid video API key configured or Free Plan Mode selected. Zero video-API spend ($0.00): use the 4D Director Blueprint, Storyboard Panels, and compiled prompts."
          : "Draft-First billing guard active. No paid video job is dispatched until confirmPaidRender=true."
    },
    200,
    authHeaders
  );
}

export async function handlePostVideoJob(
  body: VideoCreateJobRequestBody,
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
  const nowIso = new Date(nowFn()).toISOString();
  const refs = Array.isArray(body.references) ? body.references : [];
  const blueprint = body.blueprint ?? (await runVideoDirectorBrain(body, env, runtime));
  const configuredPaid = listConfiguredPaidVideoProviders(env);

  // Honest FREE_DIRECTOR_STORYBOARD_MODE when zero paid keys OR explicitly requested free mode
  if (body.free_plan_mode === true || configuredPaid.length === 0) {
    const freeJobId = `cf_free_${authUidHash.slice(0, 8)}_${nowFn().toString(36)}`;
    const freeJob: CarbonVideoJob = {
      job_id: freeJobId,
      provider: "carbon_storyboard",
      model_id: "4d-director-blueprint-v1",
      mode: "FREE_DIRECTOR_STORYBOARD_MODE",
      engine_tier: "STORYBOARD_CINEMA_FALLBACK",
      fallback_reason:
        body.free_plan_mode === true
          ? "Free Storyboard Plan Mode requested."
          : "No neural video provider API key or HF_TOKEN configured on Cloudflare Worker.",
      status: "COMPLETED",
      estimated_cost_usd: 0,
      resolution: blueprint.resolution_tier,
      duration_sec: blueprint.target_duration_sec,
      aspect_ratio: blueprint.aspect_ratio,
      blueprint,
      created_at: nowIso,
      updated_at: nowIso,
      metadata: {
        storyboard_only: true,
        paid_video_providers_configured: configuredPaid.length
      }
    };
    setJobInStore(freeJobId, freeJob);
    const jobToken = await issueSignedVideoJobToken(env, freeJob, nowFn(), false);
    const freeJobWithToken: CarbonVideoJob = jobToken ? { ...freeJob, job_token: jobToken } : freeJob;
    setJobInStore(freeJobId, freeJobWithToken);
    await writeJobToKv(env, freeJobWithToken);
    return jsonResponse(freeJobWithToken, 200, authHeaders);
  }

  const rawPreferred = (body.provider ?? body.preferred_provider)?.trim().toLowerCase();
  const isSuperMixSlot = rawPreferred === "chronos_supermix" || rawPreferred === "auto";
  const allowAutoCascade =
    body.auto_cascade === true ||
    body.allow_free_fallback === true ||
    !rawPreferred ||
    isSuperMixSlot;
  const preferred =
    isSuperMixSlot || !rawPreferred ? undefined : (rawPreferred as VideoProviderId);
  const requestedSlot = rawPreferred || "chronos_supermix";

  if (preferred === "huggingface" && !env.HF_TOKEN?.trim()) {
    return jsonResponse(
      {
        error: {
          code: UPSTREAM_MODEL_UNAVAILABLE_CODE,
          message: "HF_TOKEN is not configured on Cloudflare Worker.",
          type: "upstream_model_unavailable",
          provider: "huggingface",
          model_id: body.model_id?.trim() || "Lightricks/LTX-2.5",
          upstream_status: 503,
          fallback_recommended: "free_storyboard"
        }
      },
      502,
      authHeaders
    );
  }
  const ranked = scoreVideoProviders({
    env,
    intent: blueprint.intent,
    durationSec: blueprint.target_duration_sec,
    aspectRatio: blueprint.aspect_ratio,
    resolutionTier: blueprint.resolution_tier,
    includeAudio: blueprint.include_audio,
    references: refs,
    preferredProvider: preferred,
    nowMs: nowFn()
  });

  const chosenScore =
    (preferred ? ranked.find((r) => r.provider === preferred && r.configured) : undefined) ??
    ranked.find((r) => r.configured && r.eligible);

  if (!chosenScore || !chosenScore.eligible) {
    return jsonResponse(
      {
        error: {
          message:
            chosenScore?.ineligible_reason ||
            "No configured paid video provider matched duration/aspect/reference constraints.",
          type: "video_validation_error",
          fallback_recommended: "free_storyboard",
          ranked_providers: ranked
        }
      },
      400,
      authHeaders
    );
  }

  const provider = chosenScore.provider;
  const modelId = body.model_id?.trim() || chosenScore.model_id;
  const costBreakdown = estimateVideoCost({
    provider,
    modelId,
    durationSec: blueprint.target_duration_sec,
    finalResolution: blueprint.resolution_tier,
    includeAudio: blueprint.include_audio
  });

  const renderStage =
    body.render_stage === "FINAL"
      ? "FINAL"
      : costBreakdown.supports_draft_first
        ? "DRAFT"
        : "FINAL";
  const isDraft = renderStage === "DRAFT";
  const estimatedCost = isDraft ? costBreakdown.draft_cost_usd : costBreakdown.final_cost_usd;

  // Enforce Zero-Spend Billing Guard BEFORE dispatching to ANY paid provider (tier_0_free huggingface is $0.00).
  const isZeroCostHf = provider === "huggingface" && estimatedCost === 0;
  const approval = isZeroCostHf
    ? { ok: true }
    : validatePaidRenderApproval({
        confirmPaidRender: body.confirmPaidRender,
        maxApprovedCostUsd: body.maxApprovedCostUsd,
        estimatedCostUsd: estimatedCost
      });
  if (!approval.ok) {
    return jsonResponse(
      {
        error: {
          message: approval.errorMessage,
          type: "billing_guard_required",
          estimated_cost_usd: estimatedCost,
          cost_breakdown: costBreakdown
        }
      },
      402,
      authHeaders
    );
  }

  const startSubmitMs = nowFn();
  const safetyIdentifier = (await sha256Hex(`${authUidHash}:${body.safety_seed ?? "sandy"}`)).slice(0, 48);

  const cascadeCandidates = allowAutoCascade
    ? [
        chosenScore,
        ...ranked.filter(
          (r) =>
            r.provider !== chosenScore.provider &&
            r.configured &&
            r.eligible &&
            r.model_slug_verified !== false
        )
      ]
    : [chosenScore];

  const fallbackHops: Array<{ model_id: string; provider: string; reason: string; status_code?: number }> = [];
  let lastError: unknown = null;
  let lastProvider: VideoProviderId = provider;

  for (let idx = 0; idx < cascadeCandidates.length; idx++) {
    const candidate = cascadeCandidates[idx];
    const candProvider = candidate.provider;
    const candModelId = idx === 0 ? modelId : candidate.model_id;
    const candBreakdown =
      idx === 0
        ? costBreakdown
        : estimateVideoCost({
            provider: candProvider,
            modelId: candModelId,
            durationSec: blueprint.target_duration_sec,
            finalResolution: blueprint.resolution_tier,
            includeAudio: blueprint.include_audio
          });
    const candRenderStage =
      body.render_stage === "FINAL"
        ? "FINAL"
        : candBreakdown.supports_draft_first
          ? "DRAFT"
          : "FINAL";
    const candIsDraft = candRenderStage === "DRAFT";
    const candResolution =
      candIsDraft && candBreakdown.draft_resolution
        ? candBreakdown.draft_resolution
        : normalizeResolutionForProvider(candProvider, blueprint.resolution_tier);
    const candCost = candIsDraft ? candBreakdown.draft_cost_usd : candBreakdown.final_cost_usd;
    const compiledPrompt = resolveProviderPrompt(candProvider, body.prompt, blueprint);
    lastProvider = candProvider;

    try {
      if (candProvider === "meta_muse") {
        validateMetaMuseReferences({
          prompt: body.prompt,
          aspectRatio: blueprint.aspect_ratio,
          references: refs
        });
      }
      const submitted = await dispatchSubmit(
        candProvider,
        env,
        {
          prompt: compiledPrompt,
          modelId: candModelId,
          durationSec: blueprint.target_duration_sec,
          aspectRatio: blueprint.aspect_ratio,
          resolution: candResolution,
          includeAudio: blueprint.include_audio,
          isDraft: candIsDraft,
          references: refs,
          previousInteractionId: body.previous_interaction_id,
          safetyIdentifier,
          seed: body.seed,
          promptExtend: body.prompt_extend
        },
        fetchImpl
      );

      sharedVideoCircuitBreaker.recordSuccess(candProvider);
      const latencyMs = Math.max(0, nowFn() - startSubmitMs);
      const jobId = encodeJobHandle({
        v: 1,
        p: candProvider,
        m: submitted.model_id,
        u: submitted.upstream_id,
        d: candIsDraft,
        dr: submitted.draft_id,
        i: submitted.interaction_id,
        r: candResolution,
        dur: blueprint.target_duration_sec,
        ar: blueprint.aspect_ratio,
        cost: candCost,
        c: nowIso,
        exp: submitted.expires_at
      });

      const hfInlineB64 =
        typeof submitted.metadata?.video_base64 === "string" ? submitted.metadata.video_base64 : undefined;
      const hfBinaryCached = submitted.metadata?.binary_cached === true;
      const rescued = fallbackHops.length > 0;
      const firstHop = fallbackHops[0];
      const rescueBanner = rescued
        ? `${firstHop.provider} hit ${firstHop.status_code ?? "limit"} — auto-switched seamlessly to ${submitted.model_id}`
        : null;
      const executionTrace = {
        requestedSlot,
        winningModel: submitted.model_id,
        tierUsed: candProvider === "huggingface" ? "TIER_4_FREE_CLOUD" : "TIER_1_FRONTIER_PRO",
        parallelCandidatesEvaluated: idx + 1,
        fallbackHops,
        latencyMs,
        qaScore: null,
        estimatedCostUsd: candCost
      };
      const baseJob: CarbonVideoJob = {
        job_id: jobId,
        provider: candProvider,
        model_id: submitted.model_id,
        mode: "LIVE_VIDEO_RENDER",
        engine_tier: "NEURAL_VIDEO_TRUE_MOTION",
        fallback_reason: rescued ? rescueBanner : null,
        rescue_banner: rescueBanner,
        fallback_hops: fallbackHops,
        execution_trace: executionTrace,
        status: submitted.status,
        upstream_id: submitted.upstream_id,
        draft_id: submitted.draft_id,
        interaction_id: submitted.interaction_id,
        video_url: submitted.video_url,
        video_base64: hfInlineB64,
        download_proxy_path:
          (candProvider === "meta_muse" || candProvider === "sora" || (candProvider === "huggingface" && (hfInlineB64 || hfBinaryCached)))
            ? `/v1/video/jobs/${encodeURIComponent(jobId)}/content`
            : undefined,
        expires_at: submitted.expires_at,
        estimated_cost_usd: candCost,
        resolution: candResolution,
        duration_sec: blueprint.target_duration_sec,
        aspect_ratio: blueprint.aspect_ratio,
        safety_identifier: safetyIdentifier,
        blueprint,
        created_at: nowIso,
        updated_at: nowIso,
        metadata: {
          ...(submitted.metadata ?? {}),
          execution_trace: executionTrace,
          ...(rescued ? { fallback_hops: fallbackHops } : {})
        }
      };
      const jobToken = await issueSignedVideoJobToken(env, baseJob, nowFn(), candIsDraft);
      const job: CarbonVideoJob = jobToken ? { ...baseJob, job_token: jobToken } : baseJob;
      setJobInStore(jobId, job);
      await writeJobToKv(env, job);
      return jsonResponse(job, 202, authHeaders);
    } catch (err) {
      lastError = err;
      const rawMsg = err instanceof Error ? err.message : String(err);
      const httpStatus =
        err instanceof UpstreamVideoModelError
          ? err.httpStatus
          : (() => {
              const m = rawMsg.match(/\bHTTP\s+([45]\d{2})\b/i);
              return m ? Number(m[1]) : undefined;
            })();
      const isClientValidation =
        !(err instanceof UpstreamVideoModelError) &&
        /requires duration <= 10s|invalid_request|forbids combining|deprecated model|must be|allows max/i.test(rawMsg);
      const isInvalidKey = httpStatus === 401 || /invalid api key|unauthorized/i.test(rawMsg);
      const safeMsg = redactSecrets(rawMsg, collectAllConfiguredSecrets(env));

      if (!isClientValidation) {
        const failureClass =
          !allowAutoCascade && candProvider === "huggingface"
            ? "TRANSIENT"
            : classifyVideoUpstreamFailure(err, httpStatus);
        sharedVideoCircuitBreaker.recordFailure(candProvider, nowFn(), failureClass, { reason: safeMsg });
      }

      const canCascade = allowAutoCascade && !isClientValidation && !isInvalidKey;
      if (canCascade) {
        fallbackHops.push({
          model_id: candModelId,
          provider: candProvider,
          reason: safeMsg,
          ...(httpStatus ? { status_code: httpStatus } : {})
        });
        if (idx + 1 < cascadeCandidates.length) {
          continue;
        }
        // All cloud video providers exhausted quota/failed in auto/supermix/allow_free_fallback mode -> rescue into $0.00 Free Director Storyboard!
        const firstHop = fallbackHops[0];
        const rescueBanner = `${firstHop.provider} hit ${firstHop.status_code ?? "limit"} — auto-switched seamlessly to CHRONOS Free Director & Storyboard ($0.00)`;
        const freeJobId = `cf_free_${authUidHash.slice(0, 8)}_${nowFn().toString(36)}`;
        const executionTrace = {
          requestedSlot,
          winningModel: "chronos-hybrid-media3-ondevice",
          tierUsed: "TIER_4_FREE_FLOOR",
          parallelCandidatesEvaluated: fallbackHops.length + 1,
          fallbackHops,
          latencyMs: Math.max(0, nowFn() - startSubmitMs),
          qaScore: null,
          estimatedCostUsd: 0
        };
        const freeJob: CarbonVideoJob = {
          job_id: freeJobId,
          provider: "carbon_storyboard",
          model_id: "chronos-hybrid-media3-ondevice",
          mode: "FREE_DIRECTOR_STORYBOARD_MODE",
          engine_tier: "STORYBOARD_CINEMA_FALLBACK",
          fallback_reason: rescueBanner,
          rescue_banner: rescueBanner,
          fallback_hops: fallbackHops,
          execution_trace: executionTrace,
          status: "COMPLETED",
          estimated_cost_usd: 0,
          resolution: blueprint.resolution_tier,
          duration_sec: blueprint.target_duration_sec,
          aspect_ratio: blueprint.aspect_ratio,
          blueprint,
          created_at: nowIso,
          updated_at: nowIso,
          metadata: {
            storyboard_only: true,
            auto_rescued: true,
            fallback_hops: fallbackHops,
            execution_trace: executionTrace
          }
        };
        setJobInStore(freeJobId, freeJob);
        const jobToken = await issueSignedVideoJobToken(env, freeJob, nowFn(), false);
        const freeJobWithToken: CarbonVideoJob = jobToken ? { ...freeJob, job_token: jobToken } : freeJob;
        setJobInStore(freeJobId, freeJobWithToken);
        await writeJobToKv(env, freeJobWithToken);
        return jsonResponse(freeJobWithToken, 200, authHeaders);
      }

      if (err instanceof UpstreamVideoModelError) {
        return jsonResponse(
          {
            error: {
              code: UPSTREAM_MODEL_UNAVAILABLE_CODE,
              message: safeMsg,
              type: "upstream_model_unavailable",
              provider: err.provider,
              model_id: err.modelId,
              upstream_status: err.httpStatus,
              fallback_recommended: "free_storyboard"
            }
          },
          502,
          authHeaders
        );
      }
      return jsonResponse(
        {
          error: {
            message: safeMsg,
            type: isClientValidation ? "invalid_request_error" : "upstream_video_error",
            provider: candProvider
          }
        },
        isClientValidation ? 400 : 502,
        authHeaders
      );
    }
  }

  const safeMsg = redactSecrets(
    lastError instanceof Error ? lastError.message : String(lastError ?? "All video providers failed."),
    collectAllConfiguredSecrets(env)
  );
  return jsonResponse(
    {
      error: {
        message: safeMsg,
        type: "upstream_video_error",
        provider: lastProvider,
        fallback_hops: fallbackHops
      }
    },
    502,
    authHeaders
  );
}

export async function handleGetVideoJob(
  jobId: string,
  env: GatewayEnv,
  authHeaders: Record<string, string>,
  runtime: VideoJobRuntimeOptions = {}
): Promise<Response> {
  const fetchImpl = runtime.fetchFn ?? fetch;
  const nowFn = runtime.nowFn ?? Date.now;
  const nowMs = nowFn();
  const nowIso = new Date(nowMs).toISOString();

  let tokenPayload: VideoJobTokenPayload | null = null;
  if (runtime.videoJobToken && runtime.videoJobToken.trim().length > 0) {
    tokenPayload = await verifySignedVideoJobToken(env, runtime.videoJobToken, jobId, nowMs);
    if (!tokenPayload) {
      return jobStateUnavailableResponse(jobId, authHeaders, "Invalid, expired, or tampered video job_token.");
    }
  }

  const cached = getJobFromStore(jobId);

  if (cached && (cached.mode === "FREE_DIRECTOR_STORYBOARD_MODE" || cached.status === "CANCELLED")) {
    return jsonResponse(cached, 200, authHeaders);
  }

  const edgeCancelled = await readCancellationMarker(jobId);
  if (edgeCancelled) {
    setJobInStore(jobId, edgeCancelled);
    return jsonResponse(edgeCancelled, 200, authHeaders);
  }

  const kvJob = cached ? null : await readJobFromKv(env, jobId);
  const effectiveCached =
    cached ?? kvJob ?? (tokenPayload ? reconstructJobFromToken(tokenPayload, nowIso) : undefined);

  if (
    effectiveCached &&
    (effectiveCached.mode === "FREE_DIRECTOR_STORYBOARD_MODE" || effectiveCached.status === "CANCELLED")
  ) {
    setJobInStore(jobId, effectiveCached);
    return jsonResponse(effectiveCached, 200, authHeaders);
  }

  const envelope = decodeJobHandle(jobId);
  const provider =
    (effectiveCached && effectiveCached.provider !== "carbon_storyboard" ? effectiveCached.provider : undefined) ??
    (tokenPayload && tokenPayload.provider !== "carbon_storyboard" ? tokenPayload.provider : undefined) ??
    envelope?.p;
  const upstreamId = effectiveCached?.upstream_id ?? tokenPayload?.providerJobId ?? envelope?.u;

  if (!provider || !upstreamId) {
    return jobStateUnavailableResponse(jobId, authHeaders);
  }

  const isDraft =
    envelope?.d ?? tokenPayload?.isDraft ?? (effectiveCached?.status === "RENDERING_DRAFT");

  try {
    const polled = await dispatchPoll(provider, env, upstreamId, isDraft, fetchImpl);
    const updatedBase: CarbonVideoJob = {
      job_id: jobId,
      provider,
      model_id: effectiveCached?.model_id ?? envelope?.m ?? provider,
      mode: "LIVE_VIDEO_RENDER",
      engine_tier: "NEURAL_VIDEO_TRUE_MOTION",
      status: polled.status,
      upstream_id: polled.upstream_id,
      draft_id: polled.draft_id ?? effectiveCached?.draft_id ?? envelope?.dr,
      interaction_id: polled.interaction_id ?? effectiveCached?.interaction_id ?? envelope?.i,
      video_url: polled.video_url ?? effectiveCached?.video_url,
      video_base64: effectiveCached?.video_base64,
      download_proxy_path:
        ((provider === "meta_muse" || provider === "sora") && (polled.video_url ?? effectiveCached?.video_url)) ||
        (provider === "huggingface" &&
          (effectiveCached?.video_base64 ||
            effectiveCached?.metadata?.binary_cached === true ||
            polled.metadata?.binary_cached === true))
          ? `/v1/video/jobs/${encodeURIComponent(jobId)}/content`
          : undefined,
      expires_at: polled.expires_at ?? effectiveCached?.expires_at ?? envelope?.exp,
      estimated_cost_usd: effectiveCached?.estimated_cost_usd ?? envelope?.cost ?? 0,
      resolution: effectiveCached?.resolution ?? envelope?.r ?? "720p",
      duration_sec: effectiveCached?.duration_sec ?? envelope?.dur ?? 10,
      aspect_ratio: effectiveCached?.aspect_ratio ?? envelope?.ar ?? "16:9",
      block_reasons: polled.block_reasons,
      error_message: polled.error_message,
      blueprint: effectiveCached?.blueprint,
      created_at: effectiveCached?.created_at ?? envelope?.c ?? nowIso,
      updated_at: nowIso,
      metadata: {
        ...(effectiveCached?.metadata ?? {}),
        ...(polled.metadata ?? {}),
        ...(polled.raw_progress !== undefined ? { raw_progress: polled.raw_progress } : {})
      }
    };
    const refreshedToken = await issueSignedVideoJobToken(env, updatedBase, nowMs, isDraft);
    const updated: CarbonVideoJob = refreshedToken
      ? { ...updatedBase, job_token: refreshedToken }
      : updatedBase;
    setJobInStore(jobId, updated);
    await writeJobToKv(env, updated);
    return jsonResponse(updated, 200, authHeaders);
  } catch (err) {
    const msg = redactSecrets(err instanceof Error ? err.message : String(err), collectAllConfiguredSecrets(env));
    return jsonResponse(
      { error: { message: msg, type: "upstream_poll_error" } },
      502,
      authHeaders
    );
  }
}

export async function handleProxyVideoContent(
  jobId: string,
  env: GatewayEnv,
  authHeaders: Record<string, string>,
  runtime: VideoJobRuntimeOptions = {}
): Promise<Response> {
  const fetchImpl = runtime.fetchFn ?? fetch;
  const nowFn = runtime.nowFn ?? Date.now;
  let tokenPayload: VideoJobTokenPayload | null = null;
  if (runtime.videoJobToken && runtime.videoJobToken.trim().length > 0) {
    tokenPayload = await verifySignedVideoJobToken(env, runtime.videoJobToken, jobId, nowFn());
    if (!tokenPayload) {
      return jobStateUnavailableResponse(jobId, authHeaders, "Invalid, expired, or tampered video job_token.");
    }
  }
  const cached = getJobFromStore(jobId) ?? (await readJobFromKv(env, jobId));
  const envelope = decodeJobHandle(jobId);
  const provider =
    (cached && cached.provider !== "carbon_storyboard" ? cached.provider : undefined) ??
    (tokenPayload && tokenPayload.provider !== "carbon_storyboard" ? tokenPayload.provider : undefined) ??
    envelope?.p;
  const upstreamId = cached?.upstream_id ?? tokenPayload?.providerJobId ?? envelope?.u;

  if (!provider || !upstreamId) {
    return jobStateUnavailableResponse(jobId, authHeaders);
  }

  if (provider === "huggingface") {
    const cachedBinary = await readCachedHfBinaryVideo(upstreamId);
    if (cachedBinary) {
      const headers = new Headers(authHeaders);
      headers.set("Content-Type", cachedBinary.headers.get("Content-Type") || "video/mp4");
      const contentLen = cachedBinary.headers.get("Content-Length");
      if (contentLen) headers.set("Content-Length", contentLen);
      return new Response(cachedBinary.body, { status: 200, headers });
    }
    if (cached?.video_base64) {
      try {
        const clean = cached.video_base64.replace(/^data:[^;]+;base64,/, "").replace(/\s+/g, "");
        const bin = atob(clean);
        const bytes = new Uint8Array(bin.length);
        for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
        const headers = new Headers(authHeaders);
        headers.set("Content-Type", "video/mp4");
        return new Response(bytes, { status: 200, headers });
      } catch {
        return jsonResponse(
          { error: { message: "Corrupted inline Hugging Face video payload.", type: "invalid_upstream_media" } },
          502,
          authHeaders
        );
      }
    }
  }

  if (provider === "sora" && upstreamId && env.OPENAI_API_KEY?.trim()) {
    const soraBase = (env.OPENAI_BASE_URL?.trim() || DEFAULT_OPENAI_VIDEO_BASE).replace(/\/+$/, "");
    const upstream = await fetchImpl(`${soraBase}/videos/${encodeURIComponent(upstreamId)}/content`, {
      method: "GET",
      headers: { Authorization: `Bearer ${env.OPENAI_API_KEY.trim()}` }
    });
    if (!upstream.ok) {
      const txt = await upstream.text().catch(() => "");
      return jsonResponse(
        { error: { message: redactSecrets(`Sora content HTTP ${upstream.status}: ${txt}`, collectAllConfiguredSecrets(env)), type: "upstream_error" } },
        upstream.status,
        authHeaders
      );
    }
    const headers = new Headers(authHeaders);
    headers.set("Content-Type", upstream.headers.get("Content-Type") || "video/mp4");
    return new Response(upstream.body, { status: 200, headers });
  }

  if (provider !== "meta_muse" || !upstreamId || !env.META_MUSE_API_KEY?.trim()) {
    return jsonResponse(
      { error: { message: "Content proxy is only available for configured Meta Muse Video, Hugging Face, or Sora jobs.", type: "not_found" } },
      404,
      authHeaders
    );
  }
  const baseUrl = (env.META_MUSE_BASE_URL?.trim() || META_MUSE_BASE).replace(/\/+$/, "");
  const upstream = await fetchImpl(`${baseUrl}/videos/${encodeURIComponent(upstreamId)}/content`, {
    method: "GET",
    headers: { Authorization: `Bearer ${env.META_MUSE_API_KEY.trim()}` }
  });
  if (!upstream.ok) {
    const txt = await upstream.text().catch(() => "");
    return jsonResponse(
      { error: { message: redactSecrets(`Meta Muse content HTTP ${upstream.status}: ${txt}`, collectAllConfiguredSecrets(env)), type: "upstream_error" } },
      upstream.status,
      authHeaders
    );
  }
  const headers = new Headers(authHeaders);
  headers.set("Content-Type", upstream.headers.get("Content-Type") || "video/mp4");
  return new Response(upstream.body, { status: 200, headers });
}

export async function handlePromoteVideoDraft(
  jobId: string,
  body: {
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
  env: GatewayEnv,
  authHeaders: Record<string, string>,
  runtime: VideoJobRuntimeOptions = {}
): Promise<Response> {
  const fetchImpl = runtime.fetchFn ?? fetch;
  const nowFn = runtime.nowFn ?? Date.now;
  const nowMs = nowFn();
  const nowIso = new Date(nowMs).toISOString();
  const effectiveToken = runtime.videoJobToken || body.job_token;
  let tokenPayload: VideoJobTokenPayload | null = null;
  if (effectiveToken && effectiveToken.trim().length > 0) {
    tokenPayload = await verifySignedVideoJobToken(env, effectiveToken, jobId, nowMs);
    if (!tokenPayload) {
      return jobStateUnavailableResponse(jobId, authHeaders, "Invalid, expired, or tampered video job_token.");
    }
  }
  const cached = getJobFromStore(jobId) ?? (await readJobFromKv(env, jobId));
  const envelope = decodeJobHandle(jobId);

  const provider =
    (cached && cached.provider !== "carbon_storyboard" ? cached.provider : undefined) ??
    (tokenPayload && tokenPayload.provider !== "carbon_storyboard" ? tokenPayload.provider : undefined) ??
    envelope?.p;
  if (!provider) {
    return jobStateUnavailableResponse(jobId, authHeaders);
  }

  const durationSec = body.duration_sec ?? cached?.duration_sec ?? tokenPayload?.durationSec ?? envelope?.dur ?? 10;
  const aspectRatio = body.aspect_ratio ?? cached?.aspect_ratio ?? tokenPayload?.aspectRatio ?? envelope?.ar ?? "16:9";
  const targetRes = normalizeResolutionForProvider(provider, body.target_resolution ?? "1080p");
  const cost = estimateVideoCost({
    provider,
    durationSec,
    finalResolution: targetRes,
    includeAudio: false
  }).final_cost_usd;

  const approval = validatePaidRenderApproval({
    confirmPaidRender: body.confirmPaidRender,
    maxApprovedCostUsd: body.maxApprovedCostUsd,
    estimatedCostUsd: cost
  });
  if (!approval.ok) {
    return jsonResponse(
      { error: { message: approval.errorMessage, type: "billing_guard_required", estimated_cost_usd: cost } },
      402,
      authHeaders
    );
  }

  try {
    let submitted;
    if (provider === "kling") {
      const draftId = body.draft_id ?? cached?.draft_id ?? envelope?.dr ?? cached?.upstream_id ?? envelope?.u;
      if (!draftId) {
        return jsonResponse({ error: { message: "Missing Kling draft_id to promote.", type: "invalid_request_error" } }, 400, authHeaders);
      }
      submitted = await promoteKlingDraftToFinal(
        env,
        draftId,
        targetRes === "720p" ? "720p" : "1080p",
        fetchImpl
      );
    } else if (provider === "gemini_omni") {
      const interactionId = body.interaction_id ?? cached?.interaction_id ?? envelope?.i ?? envelope?.u;
      submitted = await submitGeminiOmniJob(
        env,
        {
          prompt: body.prompt || `Render the exact previous scene faithfully at sharp ${targetRes} high resolution.`,
          durationSec,
          aspectRatio,
          resolution: targetRes,
          includeAudio: true,
          isDraft: false,
          references: [],
          previousInteractionId: interactionId
        },
        fetchImpl
      );
    } else {
      submitted = await dispatchSubmit(
        provider,
        env,
        {
          prompt: body.prompt || cached?.blueprint?.title || "High resolution final render",
          durationSec,
          aspectRatio,
          resolution: targetRes,
          includeAudio: true,
          isDraft: false,
          references: []
        },
        fetchImpl
      );
    }

    const promotedId = encodeJobHandle({
      v: 1,
      p: provider,
      m: submitted.model_id,
      u: submitted.upstream_id,
      d: false,
      dr: submitted.draft_id,
      i: submitted.interaction_id,
      r: targetRes,
      dur: durationSec,
      ar: aspectRatio,
      cost,
      c: nowIso,
      exp: submitted.expires_at
    });

    const promotedBase: CarbonVideoJob = {
      job_id: promotedId,
      provider,
      model_id: submitted.model_id,
      mode: "LIVE_VIDEO_RENDER",
      status: submitted.status,
      upstream_id: submitted.upstream_id,
      draft_id: submitted.draft_id,
      interaction_id: submitted.interaction_id,
      video_url: submitted.video_url,
      expires_at: submitted.expires_at,
      estimated_cost_usd: cost,
      resolution: targetRes,
      duration_sec: durationSec,
      aspect_ratio: aspectRatio,
      created_at: nowIso,
      updated_at: nowIso
    };
    const jobToken = await issueSignedVideoJobToken(env, promotedBase, nowMs, false);
    const job: CarbonVideoJob = jobToken ? { ...promotedBase, job_token: jobToken } : promotedBase;
    setJobInStore(promotedId, job);
    await writeJobToKv(env, job);
    return jsonResponse(job, 202, authHeaders);
  } catch (err) {
    const msg = redactSecrets(err instanceof Error ? err.message : String(err), collectAllConfiguredSecrets(env));
    return jsonResponse({ error: { message: msg, type: "upstream_promote_error" } }, 502, authHeaders);
  }
}

export async function handleEditVideoJob(
  jobId: string,
  body: VideoCreateJobRequestBody & { edit_instruction?: string },
  env: GatewayEnv,
  authUidHash: string,
  authHeaders: Record<string, string>,
  runtime: FailoverRuntimeOptions = {}
): Promise<Response> {
  const instruction = (body.edit_instruction ?? body.prompt ?? "").trim();
  if (!instruction) {
    return jsonResponse(
      { error: { message: "edit_instruction or prompt is required.", type: "invalid_request_error" } },
      400,
      authHeaders
    );
  }
  const cached = getJobFromStore(jobId);
  const envelope = decodeJobHandle(jobId);
  const provider =
    (cached && cached.provider !== "carbon_storyboard" ? cached.provider : undefined) ??
    envelope?.p ??
    (body.provider as VideoProviderId | undefined);

  if (!provider) {
    return jsonResponse({ error: { message: "Source video job not found.", type: "not_found" } }, 404, authHeaders);
  }

  return handlePostVideoJob(
    {
      ...body,
      prompt: instruction,
      provider,
      is_edit: true,
      previous_interaction_id:
        body.previous_interaction_id ?? cached?.interaction_id ?? envelope?.i ?? (provider === "gemini_omni" ? envelope?.u : undefined),
      duration_sec: body.duration_sec ?? cached?.duration_sec ?? envelope?.dur,
      aspect_ratio: body.aspect_ratio ?? cached?.aspect_ratio ?? envelope?.ar,
      resolution: body.resolution ?? cached?.resolution ?? envelope?.r
    },
    env,
    authUidHash,
    authHeaders,
    runtime
  );
}

export async function handleAuditVideoJob(
  jobId: string,
  body: Partial<VideoQaAuditRequest>,
  env: GatewayEnv,
  authHeaders: Record<string, string>,
  runtime: FailoverRuntimeOptions = {}
): Promise<Response> {
  const cached = getJobFromStore(jobId);
  const envelope = decodeJobHandle(jobId);
  const report = await runVideoQaAudit(
    {
      job_id: jobId,
      original_prompt: body.original_prompt || cached?.blueprint?.title || "Carbon Fusion video render",
      provider: body.provider || (cached?.provider ?? envelope?.p ?? "carbon_storyboard"),
      resolution: body.resolution || (cached?.resolution ?? envelope?.r ?? "720p"),
      duration_sec: body.duration_sec || (cached?.duration_sec ?? envelope?.dur ?? 10),
      is_draft: body.is_draft ?? envelope?.d,
      sampled_frames_base64: body.sampled_frames_base64,
      blueprint: body.blueprint ?? cached?.blueprint
    },
    env,
    runtime
  );
  return jsonResponse(report, 200, authHeaders);
}

export async function handleCancelVideoJob(
  jobId: string,
  env: GatewayEnv,
  authHeaders: Record<string, string>,
  runtime: VideoJobRuntimeOptions = {}
): Promise<Response> {
  const nowFn = runtime.nowFn ?? Date.now;
  const nowMs = nowFn();
  const nowIso = new Date(nowMs).toISOString();

  let tokenPayload: VideoJobTokenPayload | null = null;
  if (runtime.videoJobToken && runtime.videoJobToken.trim().length > 0) {
    tokenPayload = await verifySignedVideoJobToken(env, runtime.videoJobToken, jobId, nowMs);
    if (!tokenPayload) {
      return jobStateUnavailableResponse(jobId, authHeaders, "Invalid, expired, or tampered video job_token.");
    }
  }

  const cached = getJobFromStore(jobId) ?? (await readJobFromKv(env, jobId));
  const envelope = decodeJobHandle(jobId);
  if (!cached && !envelope && !tokenPayload) {
    return jobStateUnavailableResponse(jobId, authHeaders);
  }

  const cancelledTokenSeed = await sha256Hex(`cancelled:${jobId}:${nowIso}`);
  const cancelledJobToken = `cjtx_${cancelledTokenSeed.slice(0, 24)}`;

  const recoveredFromToken = tokenPayload ? reconstructJobFromToken(tokenPayload, nowIso) : undefined;
  const sourceJob = cached ?? recoveredFromToken;
  const baseCancelled: CarbonVideoJob = sourceJob
    ? {
        ...sourceJob,
        status: "CANCELLED",
        updated_at: nowIso,
        metadata: { ...(sourceJob.metadata ?? {}), cancelled_by_user: true }
      }
    : buildCancelledFallbackJob(jobId, envelope!, nowIso);

  const cancelledBase: CarbonVideoJob = {
    ...baseCancelled,
    cancelled_job_token: cancelledJobToken,
    metadata: {
      ...(baseCancelled.metadata ?? {}),
      cancelled_by_user: true,
      cross_isolate_cache_hit: false
    }
  };
  const refreshedToken = await issueSignedVideoJobToken(env, cancelledBase, nowMs, false);
  const cancelledJob: CarbonVideoJob = refreshedToken
    ? { ...cancelledBase, job_token: refreshedToken }
    : cancelledBase;

  setJobInStore(jobId, cancelledJob);
  await persistCancellationMarker(cancelledJob);
  await writeJobToKv(env, cancelledJob);
  return jsonResponse(cancelledJob, 200, authHeaders);
}

export function clearVideoJobStoreForTest(): void {
  inIsolateJobStore.clear();
  sharedVideoCircuitBreaker.clear();
  cancelCacheOverrideForTest = undefined;
}

export function clearInIsolateVideoJobStoreOnlyForTest(): void {
  inIsolateJobStore.clear();
}

export function getVideoJobStoreSizeForTest(): number {
  return inIsolateJobStore.size;
}

export function setVideoJobStoreEntryForTest(job: CarbonVideoJob): void {
  setJobInStore(job.job_id, job);
}

export function getVideoJobStoreEntryForTest(jobId: string): CarbonVideoJob | undefined {
  return inIsolateJobStore.get(jobId);
}

export function setVideoCancelCacheForTest(cacheImpl: EdgeCancelCache | null | undefined): void {
  cancelCacheOverrideForTest = cacheImpl;
}

export { MAX_IN_ISOLATE_JOBS };
