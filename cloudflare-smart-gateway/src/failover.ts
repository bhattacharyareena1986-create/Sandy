/**
 * Smart Multi-Provider + Multi-Key Auto-Failover Engine with zero-buffering SSE pass-through.
 */

import {
  buildUpstreamHeaders,
  buildUpstreamPayload,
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
const PER_ATTEMPT_TIMEOUT_MS = 15_000;

export interface FailoverRuntimeOptions {
  fetchFn?: typeof fetch;
  nowFn?: () => number;
  attemptTimeoutMs?: number;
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

export async function handleChatCompletionsWithFailover(
  body: ChatCompletionRequestBody,
  env: GatewayEnv,
  runtime: FailoverRuntimeOptions = {},
  cooldownStore: KeyCooldownStore = sharedCooldownStore
): Promise<Response> {
  const fetchImpl = runtime.fetchFn ?? fetch;
  const nowFn = runtime.nowFn ?? Date.now;
  const attemptTimeoutMs = runtime.attemptTimeoutMs ?? PER_ATTEMPT_TIMEOUT_MS;
  const startMs = nowFn();
  const secrets = collectAllConfiguredSecrets(env);

  if (!Array.isArray(body.messages) || body.messages.length === 0) {
    return jsonResponse(
      { error: { message: "messages array is required and must be non-empty.", type: "invalid_request_error" } },
      400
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
      503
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
      400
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
          type: "free_tier_violation"
        }
      },
      403
    );
  }

  // If the caller explicitly named a paid/invalid OpenRouter slug, fail fast with HTTP 403 instead of silently rewriting.
  if (explicitBlockedErrors.length > 0 && body.model && body.model.includes("/")) {
    return jsonResponse(
      {
        error: {
          message: explicitBlockedErrors[0],
          type: "free_tier_violation"
        }
      },
      403
    );
  }

  let fallbackCount = 0;
  const failureNotes: string[] = [];

  for (const candidate of safePlan) {
    const keys = getProviderKeyPool(env, candidate.provider);
    if (keys.length === 0) continue;

    const nowMs = nowFn();
    let keyIndices = cooldownStore.orderKeyIndices(candidate.provider, keys.length, nowMs);
    if (keyIndices.length === 0) {
      // If all keys are cooling down, record and move to next provider first.
      failureNotes.push(`${candidate.provider}: all keys cooling down`);
      fallbackCount += 1;
      continue;
    }

    const { url, viaAiGateway } = resolveChatEndpoint(env, candidate.provider);
    const payloadJson = JSON.stringify(
      buildUpstreamPayload(body, candidate.provider, candidate.modelId)
    );

    for (const keyIndex of keyIndices) {
      const apiKey = keys[keyIndex];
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
          responseHeaders.set("X-Gateway-Model", candidate.modelId);
          responseHeaders.set("X-Gateway-Fallback-Count", String(fallbackCount));
          responseHeaders.set("X-Gateway-Cache-Status", cfCacheStatus);
          responseHeaders.set("X-Gateway-Latency-Ms", String(latencyMs));

          // ZERO-BUFFERING PASS-THROUGH: pipe ReadableStream directly (minimal CPU & memory).
          return new Response(upstream.body, {
            status: upstream.status,
            headers: responseHeaders
          });
        }

        // Cancel failed body immediately to free Cloudflare's 6-connection slot.
        const errStatus = upstream.status;
        await upstream.body?.cancel().catch(() => {});

        if (RETRYABLE_HTTP_STATUSES.has(errStatus)) {
          cooldownStore.markCooldown(candidate.provider, keyIndex, errStatus, nowFn());
          failureNotes.push(`${candidate.provider}[k${keyIndex}]: HTTP ${errStatus}`);
          fallbackCount += 1;
          continue;
        }

        // Non-retryable client error (e.g., HTTP 400 bad schema) -> return redacted error directly.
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
            "X-Gateway-Provider": candidate.provider,
            "X-Gateway-Model": candidate.modelId,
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
      "X-Gateway-Fallback-Count": String(fallbackCount),
      "X-Gateway-Latency-Ms": String(Math.max(0, nowFn() - startMs))
    }
  );
}

export { KeyCooldownStore };
