/**
 * Smart Multi-Provider + Multi-Key Auto-Failover Engine with zero-buffering SSE pass-through
 * and HTTP 400 reasoning-parameter self-healing retry.
 */

import {
  buildUpstreamHeaders,
  buildUpstreamPayloadWithOptions,
  collectAllConfiguredSecrets,
  getProviderKeyPool,
  hasMultimodalImageContent,
  listConfiguredProviders,
  resolveChatEndpoint,
  type ChatCompletionRequestBody,
  type GatewayEnv
} from "./providers.js";
import {
  buildFailoverPlan,
  DEFAULT_PRIORITY_ORDER,
  FREE_MODEL_REGISTRY,
  normalizeProviderKey,
  type ProviderKey
} from "./registry.js";
import {
  buildCorsHeaders,
  jsonResponse,
  redactSecrets,
  validateFreeOnlyModel
} from "./security.js";

import { sharedDeadModelStore } from "./discovery.js";

const RETRYABLE_HTTP_STATUSES = new Set([401, 402, 403, 404, 408, 410, 429, 500, 502, 503, 504]);
const MODEL_RETIRED_STATUSES = new Set([404, 410]);
const PER_ATTEMPT_TIMEOUT_MS = 20_000;
const REASONING_PER_ATTEMPT_TIMEOUT_MS = 45_000;

interface CandidateFailureDetail {
  provider: ProviderKey;
  model: string;
  status: number;
  reason: string;
}

function parseUpstreamErrorReason(rawText: string, status: number, secrets: string[]): string {
  const trimmed = rawText.trim();
  let extracted = "";
  if (trimmed.startsWith("{")) {
    try {
      const parsed = JSON.parse(trimmed) as {
        error?: { message?: unknown } | string;
        message?: unknown;
      };
      if (typeof parsed.error === "string") {
        extracted = parsed.error;
      } else if (parsed.error && typeof parsed.error === "object" && typeof parsed.error.message === "string") {
        extracted = parsed.error.message;
      } else if (typeof parsed.message === "string") {
        extracted = parsed.message;
      }
    } catch {
      // Fallback to raw truncated text
    }
  }
  const base = (extracted || trimmed || `HTTP ${status}`).replace(/\s+/g, " ").trim().slice(0, 220);
  return redactSecrets(base, secrets);
}
const REASONING_PARAM_ERROR_PATTERN = /(reasoning(?:_[a-z]+)?|thinking(?:_[a-z]+)?|include_reasoning|\beffort\b)/i;

export interface FailoverRuntimeOptions {
  fetchFn?: typeof fetch;
  nowFn?: () => number;
  attemptTimeoutMs?: number;
  verificationHeaders?: Record<string, string>;
}

export interface KeyPoolHealthSummary {
  provider: ProviderKey;
  total_keys: number;
  healthy_keys: number;
  cooling_down_keys: number;
  avg_latency_ms: number | null;
  health_score: number;
}

/**
 * Parses upstream Retry-After header (seconds or HTTP date) and clamps to 30s..90s for 429 circuit breaking.
 */
export function parseRetryAfterMs(headerValue: string | null | undefined, defaultMs = 60_000, nowMs = Date.now()): number {
  if (!headerValue) return defaultMs;
  const trimmed = headerValue.trim();
  const asSeconds = Number(trimmed);
  if (Number.isFinite(asSeconds) && asSeconds > 0) {
    return Math.min(90_000, Math.max(30_000, Math.round(asSeconds * 1_000)));
  }
  const asDate = Date.parse(trimmed);
  if (Number.isFinite(asDate)) {
    const delta = asDate - nowMs;
    if (delta > 0) {
      return Math.min(90_000, Math.max(30_000, Math.round(delta)));
    }
  }
  return defaultMs;
}

class KeyCooldownStore {
  private readonly cooldownUntil = new Map<string, number>();
  private readonly ewmaLatencyMs = new Map<string, number>();
  private readonly rrCounters = new Map<ProviderKey, number>();
  private readonly ewmaAlpha = 0.3;

  private slotKey(provider: ProviderKey, keyIndex: number): string {
    return `${provider}:${keyIndex}`;
  }

  isCoolingDown(provider: ProviderKey, keyIndex: number, nowMs: number): boolean {
    const until = this.cooldownUntil.get(this.slotKey(provider, keyIndex)) ?? 0;
    return until > nowMs;
  }

  recordLatency(provider: ProviderKey, keyIndex: number, latencyMs: number): void {
    if (!Number.isFinite(latencyMs) || latencyMs < 0) return;
    const key = this.slotKey(provider, keyIndex);
    const prev = this.ewmaLatencyMs.get(key);
    const next = prev === undefined
      ? latencyMs
      : prev * (1 - this.ewmaAlpha) + latencyMs * this.ewmaAlpha;
    this.ewmaLatencyMs.set(key, Math.round(next));
  }

  getEwmaLatency(provider: ProviderKey, keyIndex: number): number | null {
    const val = this.ewmaLatencyMs.get(this.slotKey(provider, keyIndex));
    return val === undefined ? null : val;
  }

  markCooldown(
    provider: ProviderKey,
    keyIndex: number,
    status: number,
    nowMs: number,
    retryAfterHeader?: string | null
  ): void {
    const durationMs =
      status === 429
        ? parseRetryAfterMs(retryAfterHeader, 60_000, nowMs)
        : status === 401 || status === 402 || status === 403
          ? 300_000
          : 20_000;
    this.cooldownUntil.set(this.slotKey(provider, keyIndex), nowMs + durationMs);
  }

  orderKeyIndices(provider: ProviderKey, totalKeys: number, nowMs: number): number[] {
    if (totalKeys <= 0) return [];
    const start = (this.rrCounters.get(provider) ?? 0) % totalKeys;
    this.rrCounters.set(provider, (start + 1) % totalKeys);
    const ordered: Array<{ idx: number; rrPos: number; latency: number | null }> = [];
    for (let offset = 0; offset < totalKeys; offset++) {
      const idx = (start + offset) % totalKeys;
      if (!this.isCoolingDown(provider, idx, nowMs)) {
        ordered.push({ idx, rrPos: offset, latency: this.getEwmaLatency(provider, idx) });
      }
    }
    ordered.sort((a, b) => {
      if (a.latency !== null && b.latency !== null) {
        if (Math.abs(a.latency - b.latency) > 75) return a.latency - b.latency;
      }
      return a.rrPos - b.rrPos;
    });
    return ordered.map((e) => e.idx);
  }

  getKeyHealthSummary(provider: ProviderKey, totalKeys: number, nowMs: number): KeyPoolHealthSummary {
    if (totalKeys <= 0) {
      return {
        provider,
        total_keys: 0,
        healthy_keys: 0,
        cooling_down_keys: 0,
        avg_latency_ms: null,
        health_score: 0
      };
    }
    let cooling = 0;
    let latencySum = 0;
    let latencyCount = 0;
    for (let i = 0; i < totalKeys; i++) {
      if (this.isCoolingDown(provider, i, nowMs)) cooling += 1;
      const lat = this.getEwmaLatency(provider, i);
      if (lat !== null) {
        latencySum += lat;
        latencyCount += 1;
      }
    }
    const healthy = Math.max(0, totalKeys - cooling);
    const avgLatency = latencyCount > 0 ? Math.round(latencySum / latencyCount) : null;
    const availabilityRatio = healthy / totalKeys;
    const latencyPenalty = avgLatency === null ? 0 : Math.min(25, Math.max(0, Math.round((avgLatency - 400) / 160)));
    const score = healthy === 0 ? 0 : Math.max(5, Math.min(100, Math.round(availabilityRatio * 100) - latencyPenalty));
    return {
      provider,
      total_keys: totalKeys,
      healthy_keys: healthy,
      cooling_down_keys: cooling,
      avg_latency_ms: avgLatency,
      health_score: score
    };
  }

  clearAll(): void {
    this.cooldownUntil.clear();
    this.ewmaLatencyMs.clear();
    this.rrCounters.clear();
  }
}

export const sharedCooldownStore = new KeyCooldownStore();

const WORKERS_AI_CHAT_FALLBACK_MODEL = "@cf/meta/llama-3.3-70b-instruct-fp8-fast";

async function tryWorkersAiChatFallback(
  body: ChatCompletionRequestBody,
  env: GatewayEnv,
  startMs: number,
  nowFn: () => number,
  fallbackCount: number,
  vHeaders: Record<string, string>
): Promise<Response | null> {
  if (!env.AI || typeof env.AI.run !== "function") return null;
  try {
    const normalizedMessages = body.messages.map((m) => ({
      role: m.role,
      content: typeof m.content === "string"
        ? m.content
        : Array.isArray(m.content)
          ? m.content
              .map((part) => (part && typeof part === "object" && "text" in part ? String((part as { text?: unknown }).text ?? "") : ""))
              .join("\n")
          : String(m.content ?? "")
    }));
    const raw = (await env.AI.run(WORKERS_AI_CHAT_FALLBACK_MODEL, {
      messages: normalizedMessages,
      max_tokens: typeof body.max_tokens === "number" ? Math.min(body.max_tokens, 2048) : 1024
    })) as { response?: unknown; text?: unknown } | string | null;
    const text =
      typeof raw === "string"
        ? raw
        : raw && typeof raw.response === "string"
          ? raw.response
          : raw && typeof raw.text === "string"
            ? raw.text
            : "";
    if (!text.trim()) return null;
    const latencyMs = Math.max(0, nowFn() - startMs);
    return jsonResponse(
      {
        id: `chatcmpl-cf-${Date.now()}`,
        object: "chat.completion",
        created: Math.floor(nowFn() / 1000),
        model: WORKERS_AI_CHAT_FALLBACK_MODEL,
        choices: [
          {
            index: 0,
            message: { role: "assistant", content: text },
            finish_reason: "stop"
          }
        ]
      },
      200,
      {
        ...vHeaders,
        "X-Gateway-Provider": "cloudflare_workers_ai",
        "X-Upstream-Provider": "cloudflare_workers_ai",
        "X-Actual-Provider": "cloudflare_workers_ai",
        "X-Gateway-Model": WORKERS_AI_CHAT_FALLBACK_MODEL,
        "X-Upstream-Model": WORKERS_AI_CHAT_FALLBACK_MODEL,
        "X-Actual-Model": WORKERS_AI_CHAT_FALLBACK_MODEL,
        "X-Gateway-Fallback-Count": String(fallbackCount + 1),
        "X-Gateway-Latency-Ms": String(latencyMs),
        "X-Gateway-Cache-Status": "WORKERS_AI_FALLBACK"
      }
    );
  } catch {
    return null;
  }
}

function hasRequestedReasoning(body: ChatCompletionRequestBody): boolean {
  const hasStr =
    (typeof body.reasoning_effort === "string" &&
      body.reasoning_effort.trim().length > 0 &&
      !["none", "off"].includes(body.reasoning_effort.trim().toLowerCase())) ||
    (typeof body.thinking_level === "string" &&
      body.thinking_level.trim().length > 0 &&
      !["none", "off"].includes(body.thinking_level.trim().toLowerCase()));
  if (hasStr) return true;
  if (body.reasoning && typeof body.reasoning === "object" && !Array.isArray(body.reasoning)) {
    const r = body.reasoning as Record<string, unknown>;
    return r.enabled !== false && r.exclude !== true;
  }
  return false;
}

export async function handleChatCompletionsWithFailover(
  body: ChatCompletionRequestBody,
  env: GatewayEnv,
  runtime: FailoverRuntimeOptions = {},
  cooldownStore: KeyCooldownStore = sharedCooldownStore
): Promise<Response> {
  const fetchImpl = runtime.fetchFn ?? fetch;
  const nowFn = runtime.nowFn ?? Date.now;
  const reasoningRequested = hasRequestedReasoning(body);
  const attemptTimeoutMs =
    runtime.attemptTimeoutMs ??
    (reasoningRequested ? REASONING_PER_ATTEMPT_TIMEOUT_MS : PER_ATTEMPT_TIMEOUT_MS);
  const startMs = nowFn();
  const secrets = collectAllConfiguredSecrets(env);
  const vHeaders = runtime.verificationHeaders ?? {};

  if (!Array.isArray(body.messages) || body.messages.length === 0) {
    return jsonResponse(
      { error: { message: "messages array is required and must be non-empty.", type: "invalid_request_error" } },
      400,
      vHeaders
    );
  }

  const configuredProviders = listConfiguredProviders(env);
  if (configuredProviders.length === 0) {
    if (body.strict_provider !== true && body.stream !== true) {
      const cfFallback = await tryWorkersAiChatFallback(body, env, startMs, nowFn, 0, vHeaders);
      if (cfFallback) return cfFallback;
    }
    return jsonResponse(
      {
        error: {
          code: "KEY_POOL_EXHAUSTED",
          message: "No upstream provider API keys configured in Wrangler secrets.",
          type: "configuration_error"
        }
      },
      503,
      vHeaders
    );
  }

  const strictProvider = body.strict_provider === true;
  const resolveRequestedProvider = (): ProviderKey | null => {
    if (typeof body.preferred_provider === "string" && body.preferred_provider.trim().length > 0) {
      return normalizeProviderKey(body.preferred_provider);
    }
    const rawModel = (body.model ?? "").trim();
    const slashIdx = rawModel.indexOf("/");
    if (slashIdx > 0 && !["auto", "coding", "fast", "vision"].includes(rawModel.toLowerCase())) {
      const byPrefix = normalizeProviderKey(rawModel.slice(0, slashIdx));
      if (byPrefix) return byPrefix;
    }
    if (rawModel.length > 0 && !["auto", "coding", "fast", "vision"].includes(rawModel.toLowerCase())) {
      const match = FREE_MODEL_REGISTRY.find(
        (m) => m.id === rawModel || m.aliases?.includes(rawModel)
      );
      if (match) return match.provider;
    }
    return null;
  };
  const requestedProvider = resolveRequestedProvider();

  const requiresVision = hasMultimodalImageContent(body.messages);
  const plan = buildFailoverPlan({
    requestedModel: body.model,
    preferredProvider: body.preferred_provider,
    excludeProviders: body.exclude_providers,
    requiresVision,
    configuredProviders,
    strictProvider,
    isModelDead: (provider, modelId) => sharedDeadModelStore.isDead(provider, modelId, nowFn())
  });

  if (plan.length === 0) {
    if (strictProvider && requestedProvider) {
      return jsonResponse(
        {
          error: {
            message: `Requested provider '${requestedProvider}' is unavailable on the Smart Gateway.`,
            type: "provider_unavailable_on_gateway",
            requested_provider: requestedProvider
          }
        },
        424,
        {
          ...vHeaders,
          "X-Requested-Provider": requestedProvider
        }
      );
    }
    return jsonResponse(
      {
        error: {
          message: requiresVision
            ? "No configured vision-capable free provider is available."
            : "No eligible free-tier provider matched your request.",
          type: "no_eligible_provider"
        }
      },
      400,
      vHeaders
    );
  }

  // Strictly enforce $0.00 Free-Only guard BEFORE dispatching any upstream request.
  const explicitBlockedErrors: string[] = [];
  const safePlan = plan.filter((candidate) => {
    const check = validateFreeOnlyModel(candidate.provider, candidate.modelId);
    if (!check.allowed) {
      explicitBlockedErrors.push(check.reason ?? "Blocked by $0.00 free-tier guard.");
      return false;
    }
    return true;
  });

  if (safePlan.length === 0) {
    return jsonResponse(
      {
        error: {
          message: explicitBlockedErrors[0] ?? "Request blocked by $0.00 Free-Only server guard.",
          type: "free_tier_violation",
          failed_stage: 4,
          stage_name: "FREE_TIER_POLICY_GATE"
        }
      },
      403,
      vHeaders
    );
  }

  // If the caller explicitly named a paid/invalid OpenRouter slug, fail fast with HTTP 403 instead of silently rewriting.
  if (explicitBlockedErrors.length > 0 && body.model && body.model.includes("/")) {
    return jsonResponse(
      {
        error: {
          message: explicitBlockedErrors[0],
          type: "free_tier_violation",
          failed_stage: 4,
          stage_name: "FREE_TIER_POLICY_GATE"
        }
      },
      403,
      vHeaders
    );
  }

  let fallbackCount = 0;
  const failureNotes: string[] = [];
  const candidateFailures: CandidateFailureDetail[] = [];

  for (const candidate of safePlan) {
    if (sharedDeadModelStore.isDead(candidate.provider, candidate.modelId, nowFn())) {
      continue;
    }
    const keys = getProviderKeyPool(env, candidate.provider);
    if (keys.length === 0) continue;

    const nowMs = nowFn();
    const keyIndices = cooldownStore.orderKeyIndices(candidate.provider, keys.length, nowMs);
    if (keyIndices.length === 0) {
      failureNotes.push(`${candidate.provider}: all keys cooling down`);
      fallbackCount += 1;
      continue;
    }

    const { url, viaAiGateway } = resolveChatEndpoint(env, candidate.provider);
    const primaryBuilt = buildUpstreamPayloadWithOptions(body, candidate.provider, candidate.modelId);
    let currentBuilt = primaryBuilt;
    let payloadJson = JSON.stringify(currentBuilt.payload);
    let selfHealedReasoning = false;

    for (const keyIndex of keyIndices) {
      const apiKey = keys[keyIndex];

      while (true) {
        const controller = new AbortController();
        const timer = setTimeout(() => controller.abort("TTFB timeout"), attemptTimeoutMs);

        try {
          const upstream = await fetchImpl(url, {
            method: "POST",
            headers: buildUpstreamHeaders(candidate.provider, apiKey),
            body: payloadJson,
            signal: controller.signal
          });
          clearTimeout(timer);

          if (upstream.ok) {
            const latencyMs = Math.max(0, nowFn() - startMs);
            cooldownStore.recordLatency(candidate.provider, keyIndex, latencyMs);
            const cfCacheStatus =
              upstream.headers.get("cf-cache-status") ??
              upstream.headers.get("cf-aig-cache-status") ??
              (viaAiGateway ? "MISS" : "BYPASS");

            const responseHeaders = new Headers(buildCorsHeaders());
            const contentType =
              upstream.headers.get("Content-Type") ??
              (body.stream ? "text/event-stream; charset=utf-8" : "application/json; charset=utf-8");
            responseHeaders.set("Content-Type", contentType);
            responseHeaders.set("Cache-Control", body.stream ? "no-cache, no-transform" : "no-store");
            responseHeaders.set("X-Gateway-Provider", candidate.provider);
            responseHeaders.set("X-Upstream-Provider", candidate.provider);
            responseHeaders.set("X-Actual-Provider", candidate.provider);
            responseHeaders.set("X-Gateway-Model", candidate.modelId);
            responseHeaders.set("X-Upstream-Model", candidate.modelId);
            responseHeaders.set("X-Actual-Model", candidate.modelId);
            if (requestedProvider) {
              responseHeaders.set("X-Requested-Provider", requestedProvider);
            }
            responseHeaders.set("X-Gateway-Reasoning-Applied", currentBuilt.reasoningApplied);
            responseHeaders.set("X-Reasoning-Passed", currentBuilt.hasReasoning ? "true" : "false");
            responseHeaders.set("X-Reasoning-Effort", currentBuilt.reasoningApplied);
            responseHeaders.set("X-Gateway-Max-Tokens", String(currentBuilt.maxTokens));
            responseHeaders.set("X-Max-Tokens-Applied", String(currentBuilt.maxTokens));
            responseHeaders.set("X-Gateway-Fallback-Count", String(fallbackCount));
            responseHeaders.set("X-Gateway-Cache-Status", cfCacheStatus);
            responseHeaders.set("X-Gateway-Latency-Ms", String(latencyMs));
            for (const [hk, hv] of Object.entries(vHeaders)) {
              responseHeaders.set(hk, hv);
            }

            // ZERO-BUFFERING PASS-THROUGH: pipe ReadableStream directly (minimal CPU & memory).
            return new Response(upstream.body, {
              status: upstream.status,
              headers: responseHeaders
            });
          }

          const errStatus = upstream.status;

          // Self-healing retry ONCE on HTTP 400 when upstream rejects reasoning/thinking parameter format.
          if (errStatus === 400 && !selfHealedReasoning && currentBuilt.hasReasoning) {
            const errBodyText = await upstream.text().catch(() => "");
            if (REASONING_PARAM_ERROR_PATTERN.test(errBodyText)) {
              selfHealedReasoning = true;
              currentBuilt = buildUpstreamPayloadWithOptions(body, candidate.provider, candidate.modelId, {
                stripReasoning: true
              });
              payloadJson = JSON.stringify(currentBuilt.payload);
              failureNotes.push(`${candidate.provider}[k${keyIndex}]: self-healed HTTP 400 reasoning param`);
              fallbackCount += 1;
              continue; // Retry same provider/model/key immediately without reasoning fields
            }
            return jsonResponse(
              {
                error: {
                  message: redactSecrets(
                    `Upstream ${candidate.provider} returned HTTP 400: ${errBodyText || "bad request"}`,
                    secrets
                  ),
                  type: "upstream_error",
                  code: 400
                }
              },
              400,
              {
                ...vHeaders,
                "X-Gateway-Provider": candidate.provider,
                "X-Actual-Provider": candidate.provider,
                "X-Gateway-Model": candidate.modelId,
                "X-Actual-Model": candidate.modelId,
                ...(requestedProvider ? { "X-Requested-Provider": requestedProvider } : {}),
                "X-Gateway-Reasoning-Applied": currentBuilt.reasoningApplied,
                "X-Gateway-Max-Tokens": String(currentBuilt.maxTokens),
                "X-Gateway-Fallback-Count": String(fallbackCount),
                "X-Gateway-Latency-Ms": String(Math.max(0, nowFn() - startMs))
              }
            );
          }

          // Model retired / removed (HTTP 404 or 410): cool down ONLY this provider:modelId for 6 hours.
          // Do NOT penalize the API key — immediately advance to the next model / provider candidate!
          if (MODEL_RETIRED_STATUSES.has(errStatus)) {
            const errBodyText = await upstream.text().catch(() => "");
            const reason = parseUpstreamErrorReason(errBodyText, errStatus, secrets);
            sharedDeadModelStore.markDead(candidate.provider, candidate.modelId, errStatus, nowFn(), reason);
            failureNotes.push(`${candidate.provider}/${candidate.modelId}: HTTP ${errStatus} (${reason})`);
            candidateFailures.push({
              provider: candidate.provider,
              model: candidate.modelId,
              status: errStatus,
              reason
            });
            fallbackCount += 1;
            break; // Exit key loop immediately to try next model/provider
          }

          const retryAfterHeader = upstream.headers.get("Retry-After");
          // Cancel failed body immediately to free Cloudflare's 6-connection slot.
          await upstream.body?.cancel().catch(() => {});

          if (RETRYABLE_HTTP_STATUSES.has(errStatus)) {
            cooldownStore.markCooldown(candidate.provider, keyIndex, errStatus, nowFn(), retryAfterHeader);
            failureNotes.push(`${candidate.provider}[k${keyIndex}]: HTTP ${errStatus}`);
            candidateFailures.push({
              provider: candidate.provider,
              model: candidate.modelId,
              status: errStatus,
              reason: `HTTP ${errStatus}`
            });
            fallbackCount += 1;
            break; // Advance to next key in pool
          }

          // Non-retryable client error -> return redacted error directly.
          return jsonResponse(
            {
              error: {
                message: redactSecrets(
                  `Upstream ${candidate.provider} returned HTTP ${errStatus}.`,
                  secrets
                ),
                type: "upstream_error",
                code: errStatus
              }
            },
            errStatus,
            {
              ...vHeaders,
              "X-Gateway-Provider": candidate.provider,
              "X-Actual-Provider": candidate.provider,
              "X-Gateway-Model": candidate.modelId,
              "X-Actual-Model": candidate.modelId,
              ...(requestedProvider ? { "X-Requested-Provider": requestedProvider } : {}),
              "X-Gateway-Reasoning-Applied": currentBuilt.reasoningApplied,
              "X-Gateway-Max-Tokens": String(currentBuilt.maxTokens),
              "X-Gateway-Fallback-Count": String(fallbackCount),
              "X-Gateway-Latency-Ms": String(Math.max(0, nowFn() - startMs))
            }
          );
        } catch (err) {
          clearTimeout(timer);
          const rawMsg = err instanceof Error ? err.message : String(err);
          const safeMsg = redactSecrets(rawMsg, secrets);
          cooldownStore.markCooldown(candidate.provider, keyIndex, 504, nowFn());
          failureNotes.push(`${candidate.provider}[k${keyIndex}]: ${safeMsg}`);
          candidateFailures.push({
            provider: candidate.provider,
            model: candidate.modelId,
            status: 504,
            reason: safeMsg.slice(0, 220)
          });
          fallbackCount += 1;
          break; // Advance to next key in pool
        }
      }
      if (sharedDeadModelStore.isDead(candidate.provider, candidate.modelId, nowFn())) {
        break; // Skip remaining keys for a retired/404 model
      }
    }
  }

  if (strictProvider && requestedProvider) {
    const saw429 = candidateFailures.some((f) => f.status === 429);
    return jsonResponse(
      {
        error: {
          code: saw429 ? "UPSTREAM_RATE_LIMITED" : "KEY_POOL_EXHAUSTED",
          message: redactSecrets(
            `Requested provider '${requestedProvider}' failed on the Smart Gateway (${failureNotes.join("; ")}).`,
            secrets
          ),
          type: "provider_unavailable_on_gateway",
          requested_provider: requestedProvider,
          candidates: candidateFailures
        }
      },
      424,
      {
        ...vHeaders,
        "X-Requested-Provider": requestedProvider,
        "X-Gateway-Fallback-Count": String(fallbackCount),
        "X-Gateway-Latency-Ms": String(Math.max(0, nowFn() - startMs))
      }
    );
  }

  if (body.stream !== true) {
    const cfFallback = await tryWorkersAiChatFallback(body, env, startMs, nowFn, fallbackCount, vHeaders);
    if (cfFallback) return cfFallback;
  }

  const sawRateLimit = candidateFailures.some((f) => f.status === 429);
  return jsonResponse(
    {
      error: {
        code: sawRateLimit ? "UPSTREAM_RATE_LIMITED" : "KEY_POOL_EXHAUSTED",
        message: redactSecrets(
          `All configured free-tier providers failed (${failureNotes.join("; ")}).`,
          secrets
        ),
        type: "all_providers_failed",
        candidates: candidateFailures
      }
    },
    502,
    {
      ...vHeaders,
      "X-Gateway-Fallback-Count": String(fallbackCount),
      "X-Gateway-Latency-Ms": String(Math.max(0, nowFn() - startMs))
    }
  );
}

export interface SuperMixedProviderResult {
  provider: ProviderKey;
  model: string;
  ok: boolean;
  http_status: number;
  latency_ms: number;
  reasoning_applied: string;
  content?: string;
  error?: string;
}

function pickParallelModelForProvider(
  provider: ProviderKey,
  requiresVision: boolean,
  requestedModel?: string,
  nowMs = Date.now()
): string | null {
  const models = FREE_MODEL_REGISTRY.filter(
    (m) => m.provider === provider && !sharedDeadModelStore.isDead(provider, m.id, nowMs)
  ).sort((a, b) => a.priority - b.priority);
  if (models.length === 0) return null;
  if (requiresVision) {
    return models.find((m) => m.capabilities.includes("vision"))?.id ?? null;
  }
  const modeLower = (requestedModel ?? "").trim().toLowerCase();
  if (modeLower === "coding") {
    return (models.find((m) => m.capabilities.includes("coding")) ?? models[0]).id;
  }
  if (modeLower === "fast") {
    return (
      models.find((m) => m.id.includes("instant") || m.id.includes("lite") || m.id.includes("8b")) ??
      models[0]
    ).id;
  }
  return models[0].id;
}

function extractChatContent(rawText: string): string {
  try {
    const parsed = JSON.parse(rawText) as {
      choices?: Array<{ message?: { content?: unknown; reasoning?: unknown }; text?: unknown }>;
    };
    const first = parsed.choices?.[0];
    const content = first?.message?.content;
    if (typeof content === "string") return content;
    if (Array.isArray(content)) {
      return content
        .map((part) => {
          if (typeof part === "string") return part;
          if (part && typeof part === "object" && "text" in part) {
            return String((part as { text?: unknown }).text ?? "");
          }
          return "";
        })
        .join("");
    }
    if (typeof first?.text === "string") return first.text;
  } catch {
    // Non-JSON upstream payload
  }
  return "";
}

/**
 * Runs ALL configured free-tier providers concurrently via Promise.allSettled with
 * bounded per-provider timeouts, zero premature quorum cancellation, partial-failure tolerance,
 * $0.00 Free-Only guard, and full per-provider telemetry.
 */
export async function handleSuperMixedParallel(
  body: ChatCompletionRequestBody,
  env: GatewayEnv,
  runtime: FailoverRuntimeOptions = {},
  cooldownStore: KeyCooldownStore = sharedCooldownStore
): Promise<Response> {
  const fetchImpl = runtime.fetchFn ?? fetch;
  const nowFn = runtime.nowFn ?? Date.now;
  const reasoningRequested = hasRequestedReasoning(body);
  const perProviderTimeoutMs =
    runtime.attemptTimeoutMs ?? (reasoningRequested ? 24_000 : 18_000);
  const startMs = nowFn();
  const secrets = collectAllConfiguredSecrets(env);
  const vHeaders = runtime.verificationHeaders ?? {};

  if (!Array.isArray(body.messages) || body.messages.length === 0) {
    return jsonResponse(
      { error: { message: "messages array is required and must be non-empty.", type: "invalid_request_error" } },
      400,
      vHeaders
    );
  }

  const configuredProviders = listConfiguredProviders(env);
  if (configuredProviders.length === 0) {
    return jsonResponse(
      {
        error: {
          message: "No upstream provider API keys configured in Wrangler secrets.",
          type: "configuration_error"
        }
      },
      503,
      vHeaders
    );
  }

  const excluded = new Set(
    (body.exclude_providers ?? [])
      .map((p) => normalizeProviderKey(p))
      .filter((p): p is ProviderKey => p !== null)
  );
  const requestedProviders = Array.isArray(body.providers) && body.providers.length > 0
    ? body.providers
        .map((p) => normalizeProviderKey(p))
        .filter((p): p is ProviderKey => p !== null && configuredProviders.includes(p) && !excluded.has(p))
    : DEFAULT_PRIORITY_ORDER.filter((p) => configuredProviders.includes(p) && !excluded.has(p));

  const distinctProviders = Array.from(new Set(requestedProviders));
  const requiresVision = hasMultimodalImageContent(body.messages);

  const candidates: Array<{ provider: ProviderKey; modelId: string }> = [];
  for (const provider of distinctProviders) {
    const modelId = pickParallelModelForProvider(provider, requiresVision, body.model, nowFn());
    if (!modelId) continue;
    const guard = validateFreeOnlyModel(provider, modelId);
    if (!guard.allowed) continue;
    candidates.push({ provider, modelId });
  }

  if (candidates.length === 0) {
    return jsonResponse(
      {
        error: {
          message: requiresVision
            ? "No configured vision-capable free provider is available."
            : "No eligible free-tier provider matched your parallel request.",
          type: "no_eligible_provider"
        }
      },
      400,
      vHeaders
    );
  }

  const settled = await Promise.allSettled(
    candidates.map(async (candidate): Promise<SuperMixedProviderResult> => {
      const pStart = nowFn();
      const keys = getProviderKeyPool(env, candidate.provider);
      if (keys.length === 0) {
        return {
          provider: candidate.provider,
          model: candidate.modelId,
          ok: false,
          http_status: 503,
          latency_ms: Math.max(0, nowFn() - pStart),
          reasoning_applied: "none",
          error: `${candidate.provider}: no keys configured`
        };
      }

      const keyIndices = cooldownStore.orderKeyIndices(candidate.provider, keys.length, nowFn());
      if (keyIndices.length === 0) {
        return {
          provider: candidate.provider,
          model: candidate.modelId,
          ok: false,
          http_status: 429,
          latency_ms: Math.max(0, nowFn() - pStart),
          reasoning_applied: "none",
          error: `${candidate.provider}: all keys cooling down`
        };
      }

      const { url } = resolveChatEndpoint(env, candidate.provider);
      const nonStreamBody: ChatCompletionRequestBody = { ...body, stream: false };
      let currentBuilt = buildUpstreamPayloadWithOptions(
        nonStreamBody,
        candidate.provider,
        candidate.modelId
      );
      let payloadJson = JSON.stringify(currentBuilt.payload);
      let selfHealedReasoning = false;
      let lastStatus = 502;
      let lastError = "Upstream request failed.";

      for (const keyIndex of keyIndices) {
        const apiKey = keys[keyIndex];
        while (true) {
          const remainingBudget = perProviderTimeoutMs - (nowFn() - pStart);
          if (remainingBudget <= 200) {
            lastStatus = 504;
            lastError = `Timed out after ${perProviderTimeoutMs}ms`;
            break;
          }
          const controller = new AbortController();
          const timer = setTimeout(() => controller.abort("Provider timeout"), remainingBudget);
          try {
            const upstream = await fetchImpl(url, {
              method: "POST",
              headers: buildUpstreamHeaders(candidate.provider, apiKey),
              body: payloadJson,
              signal: controller.signal
            });
            clearTimeout(timer);
            const rawText = await upstream.text().catch(() => "");
            if (upstream.ok) {
              const content = extractChatContent(rawText);
              const reqLatencyMs = Math.max(0, nowFn() - pStart);
              if (content.trim().length > 0) {
                cooldownStore.recordLatency(candidate.provider, keyIndex, reqLatencyMs);
                return {
                  provider: candidate.provider,
                  model: candidate.modelId,
                  ok: true,
                  http_status: upstream.status,
                  latency_ms: reqLatencyMs,
                  reasoning_applied: currentBuilt.reasoningApplied,
                  content
                };
              }
              lastStatus = 502;
              lastError = `Provider ${candidate.provider} returned empty content`;
              break;
            }

            lastStatus = upstream.status;
            if (lastStatus === 400 && !selfHealedReasoning && currentBuilt.hasReasoning &&
              REASONING_PARAM_ERROR_PATTERN.test(rawText)
            ) {
              selfHealedReasoning = true;
              currentBuilt = buildUpstreamPayloadWithOptions(
                nonStreamBody,
                candidate.provider,
                candidate.modelId,
                { stripReasoning: true }
              );
              payloadJson = JSON.stringify(currentBuilt.payload);
              continue;
            }

            lastError = redactSecrets(
              `HTTP ${lastStatus}${rawText ? `: ${rawText.slice(0, 200)}` : ""}`,
              secrets
            );
            if (RETRYABLE_HTTP_STATUSES.has(lastStatus)) {
              cooldownStore.markCooldown(
                candidate.provider,
                keyIndex,
                lastStatus,
                nowFn(),
                upstream.headers.get("Retry-After")
              );
              break; // try next backup key for this provider
            }
            return {
              provider: candidate.provider,
              model: candidate.modelId,
              ok: false,
              http_status: lastStatus,
              latency_ms: Math.max(0, nowFn() - pStart),
              reasoning_applied: currentBuilt.reasoningApplied,
              error: lastError
            };
          } catch (err) {
            clearTimeout(timer);
            const rawMsg = err instanceof Error ? err.message : String(err);
            lastStatus = rawMsg.toLowerCase().includes("abort") || rawMsg.toLowerCase().includes("timeout") ? 504 : 502;
            lastError = redactSecrets(rawMsg, secrets);
            cooldownStore.markCooldown(candidate.provider, keyIndex, lastStatus, nowFn());
            break;
          }
        }
      }

      return {
        provider: candidate.provider,
        model: candidate.modelId,
        ok: false,
        http_status: lastStatus,
        latency_ms: Math.max(0, nowFn() - pStart),
        reasoning_applied: currentBuilt.reasoningApplied,
        error: redactSecrets(lastError, secrets)
      };
    })
  );

  const results: SuperMixedProviderResult[] = settled.map((item, idx) => {
    if (item.status === "fulfilled") return item.value;
    const msg = item.reason instanceof Error ? item.reason.message : String(item.reason);
    return {
      provider: candidates[idx].provider,
      model: candidates[idx].modelId,
      ok: false,
      http_status: 500,
      latency_ms: Math.max(0, nowFn() - startMs),
      reasoning_applied: "none",
      error: redactSecrets(msg, secrets)
    };
  });

  const succeededProviders = results.filter((r) => r.ok).map((r) => r.provider);
  const totalLatencyMs = Math.max(0, nowFn() - startMs);
  const responseHeaders: Record<string, string> = {
    ...vHeaders,
    "X-Gateway-Parallel": "true",
    "X-Gateway-Parallel-Providers": succeededProviders.length > 0 ? succeededProviders.join(",") : "none",
    "X-Gateway-Latency-Ms": String(totalLatencyMs),
    "X-Gateway-Fallback-Count": String(results.length - succeededProviders.length)
  };

  if (succeededProviders.length === 0) {
    return jsonResponse(
      {
        engine: "SUPER MIXED MULTI MODEL",
        parallel: true,
        free_tier_only: true,
        providers_attempted: results.length,
        providers_succeeded: 0,
        latency_ms: totalLatencyMs,
        results,
        error: {
          message: redactSecrets(
            `All ${results.length} parallel free providers failed (${results.map((r) => `${r.provider}:${r.error}`).join("; ")}).`,
            secrets
          ),
          type: "all_providers_failed"
        }
      },
      502,
      responseHeaders
    );
  }

  return jsonResponse(
    {
      engine: "SUPER MIXED MULTI MODEL",
      parallel: true,
      free_tier_only: true,
      providers_attempted: results.length,
      providers_succeeded: succeededProviders.length,
      latency_ms: totalLatencyMs,
      results
    },
    200,
    responseHeaders
  );
}

export { KeyCooldownStore };
