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
import { buildFailoverPlan, type ProviderKey } from "./registry.js";
import {
  buildCorsHeaders,
  jsonResponse,
  redactSecrets,
  validateFreeOnlyModel
} from "./security.js";

const RETRYABLE_HTTP_STATUSES = new Set([401, 402, 403, 408, 429, 500, 502, 503, 504]);
const PER_ATTEMPT_TIMEOUT_MS = 20_000;
const REASONING_PER_ATTEMPT_TIMEOUT_MS = 45_000;
const REASONING_PARAM_ERROR_PATTERN = /(reasoning(?:_[a-z]+)?|thinking(?:_[a-z]+)?|include_reasoning|\beffort\b)/i;

export interface FailoverRuntimeOptions {
  fetchFn?: typeof fetch;
  nowFn?: () => number;
  attemptTimeoutMs?: number;
  verificationHeaders?: Record<string, string>;
}

class KeyCooldownStore {
  private readonly cooldownUntil = new Map<string, number>();
  private readonly rrCounters = new Map<ProviderKey, number>();

  isCoolingDown(provider: ProviderKey, keyIndex: number, nowMs: number): boolean {
    const until = this.cooldownUntil.get(`${provider}:${keyIndex}`) ?? 0;
    return until > nowMs;
  }

  markCooldown(provider: ProviderKey, keyIndex: number, status: number, nowMs: number): void {
    const durationMs =
      status === 429
        ? 60_000
        : status === 401 || status === 402 || status === 403
          ? 300_000
          : 20_000;
    this.cooldownUntil.set(`${provider}:${keyIndex}`, nowMs + durationMs);
  }

  orderKeyIndices(provider: ProviderKey, totalKeys: number, nowMs: number): number[] {
    if (totalKeys <= 0) return [];
    const start = (this.rrCounters.get(provider) ?? 0) % totalKeys;
    this.rrCounters.set(provider, (start + 1) % totalKeys);
    const ordered: number[] = [];
    for (let offset = 0; offset < totalKeys; offset++) {
      ordered.push((start + offset) % totalKeys);
    }
    return ordered.filter((idx) => !this.isCoolingDown(provider, idx, nowMs));
  }

  clearAll(): void {
    this.cooldownUntil.clear();
    this.rrCounters.clear();
  }
}

export const sharedCooldownStore = new KeyCooldownStore();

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

  const requiresVision = hasMultimodalImageContent(body.messages);
  const plan = buildFailoverPlan({
    requestedModel: body.model,
    preferredProvider: body.preferred_provider,
    excludeProviders: body.exclude_providers,
    requiresVision,
    configuredProviders
  });

  if (plan.length === 0) {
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

  for (const candidate of safePlan) {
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
            responseHeaders.set("X-Gateway-Model", candidate.modelId);
            responseHeaders.set("X-Upstream-Model", candidate.modelId);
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
                "X-Gateway-Model": candidate.modelId,
                "X-Gateway-Reasoning-Applied": currentBuilt.reasoningApplied,
                "X-Gateway-Max-Tokens": String(currentBuilt.maxTokens),
                "X-Gateway-Fallback-Count": String(fallbackCount),
                "X-Gateway-Latency-Ms": String(Math.max(0, nowFn() - startMs))
              }
            );
          }

          // Cancel failed body immediately to free Cloudflare's 6-connection slot.
          await upstream.body?.cancel().catch(() => {});

          if (RETRYABLE_HTTP_STATUSES.has(errStatus)) {
            cooldownStore.markCooldown(candidate.provider, keyIndex, errStatus, nowFn());
            failureNotes.push(`${candidate.provider}[k${keyIndex}]: HTTP ${errStatus}`);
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
              "X-Gateway-Model": candidate.modelId,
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
          fallbackCount += 1;
          break; // Advance to next key in pool
        }
      }
    }
  }

  return jsonResponse(
    {
      error: {
        message: redactSecrets(
          `All configured free-tier providers failed (${failureNotes.join("; ")}).`,
          secrets
        ),
        type: "all_providers_failed"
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

export { KeyCooldownStore };
