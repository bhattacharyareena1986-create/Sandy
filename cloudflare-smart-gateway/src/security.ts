/**
 * Security, constant-time bearer auth, redaction, CORS, and $0.00 Free-Only enforcement.
 */

export const MAX_ALLOWED_OUTPUT_TOKENS = 32_768;
export const DEFAULT_OUTPUT_TOKENS = 8_192;

export interface FreeGuardResult {
  allowed: boolean;
  reason?: string;
}

/**
 * Constant-time UTF-8 string comparison to prevent timing attacks on client tokens.
 */
export function constantTimeEqual(a: string, b: string): boolean {
  const encoder = new TextEncoder();
  const bufA = encoder.encode(a);
  const bufB = encoder.encode(b);
  const maxLen = Math.max(bufA.length, bufB.length);
  let diff = bufA.length ^ bufB.length;
  for (let i = 0; i < maxLen; i++) {
    diff |= (bufA[i] ?? 0) ^ (bufB[i] ?? 0);
  }
  return diff === 0;
}

/**
 * Verifies Authorization: Bearer <GATEWAY_CLIENT_TOKEN> strictly.
 */
export function verifyBearerToken(
  authHeader: string | null,
  expectedToken: string | undefined
): boolean {
  const cleanExpected = expectedToken?.trim() ?? "";
  if (!cleanExpected || !authHeader) return false;
  const match = /^Bearer\s+(.+)$/i.exec(authHeader.trim());
  if (!match) return false;
  const presented = match[1].trim();
  if (!presented) return false;
  return constantTimeEqual(presented, cleanExpected);
}

/**
 * Enforces the server-side $0.00 Free-Only spending invariant.
 * Rejects any OpenRouter model slug that does not end with `:free` (or equal `openrouter/free`).
 */
export function validateFreeOnlyModel(
  providerId: string,
  modelId: string
): FreeGuardResult {
  const cleanProvider = providerId.trim().toLowerCase();
  const cleanModel = modelId.trim();
  if (!cleanModel) {
    return { allowed: false, reason: "Model ID must not be empty." };
  }
  if (cleanProvider === "openrouter") {
    if (!cleanModel.endsWith(":free") && cleanModel !== "openrouter/free") {
      return {
        allowed: false,
        reason: `Rejected paid/non-free OpenRouter model '${cleanModel}'. Slug must end with ':free'.`
      };
    }
  }
  if (
    cleanProvider === "openai" ||
    cleanProvider === "anthropic" ||
    cleanProvider === "openai_direct" ||
    cleanProvider === "anthropic_direct"
  ) {
    return {
      allowed: false,
      reason: `Provider '${providerId}' is paid-only and blocked by the $0.00 Free-Only server guard.`
    };
  }
  return { allowed: true };
}

/**
 * Clamps max_tokens safely within free-tier Worker/upstream ceilings.
 */
export function clampMaxTokens(raw: unknown): number {
  if (typeof raw !== "number" || !Number.isFinite(raw)) {
    return DEFAULT_OUTPUT_TOKENS;
  }
  return Math.max(1, Math.min(Math.floor(raw), MAX_ALLOWED_OUTPUT_TOKENS));
}

/**
 * Strips any secret keys, bearer tokens, or sensitive header fragments before returning errors.
 */
export function redactSecrets(message: string, secrets: string[]): string {
  let out = message || "Upstream request failed.";
  out = out.replace(/Bearer\s+[A-Za-z0-9._\-]+/gi, "Bearer [REDACTED]");
  out = out.replace(/Basic\s+[A-Za-z0-9+/=]{6,}/gi, "Basic [REDACTED]");
  out = out.replace(/x-goog-api-key['":\s=]+[A-Za-z0-9._\-]+/gi, "x-goog-api-key: [REDACTED]");
  out = out.replace(/([?&](?:key|api_key|apiKey)=)[^&\s"'<>]+/gi, "$1[REDACTED]");
  out = out.replace(/\b(gsk_|sk-or-|sk-|nvapi-|csk-|AIza|ghp_|gho_|github_pat_)[A-Za-z0-9._\-]{6,}\b/g, "[REDACTED_KEY]");
  for (const rawSecret of secrets) {
    const secret = rawSecret.trim();
    if (secret.length >= 6 && out.includes(secret)) {
      out = out.split(secret).join("[REDACTED]");
    }
  }
  return out.slice(0, 500);
}

/**
 * Standard CORS headers for optional web/PWA testing against the gateway.
 */
export function buildCorsHeaders(): Record<string, string> {
  return {
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
    "Access-Control-Allow-Headers":
      "Authorization, Content-Type, X-Requested-With, X-App-Package, X-App-Version, X-Verify-Nonce, X-GitHub-Token",
    "Access-Control-Expose-Headers":
      "X-Gateway-Provider, X-Gateway-Model, X-Gateway-Fallback-Count, X-Gateway-Cache-Status, X-Gateway-Latency-Ms, X-Gateway-Auth-Stage, X-Gateway-Auth-Mode, X-Gateway-Reasoning-Applied, X-Gateway-Max-Tokens, X-Verify-Nonce-Echo, X-Gateway-Verified, X-Upstream-Provider, X-Upstream-Model, X-Actual-Provider, X-Actual-Model, X-Requested-Provider, X-Reasoning-Passed, X-Reasoning-Effort, X-Max-Tokens-Applied"
  };
}

export function jsonResponse(
  body: unknown,
  status = 200,
  extraHeaders: Record<string, string> = {}
): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      ...buildCorsHeaders(),
      ...extraHeaders
    }
  });
}

export type GatewayErrorCode =
  | "KEY_POOL_EXHAUSTED"
  | "UPSTREAM_RATE_LIMITED"
  | "TTS_FALLBACK_ACTIVE"
  | "AUTH_EXPIRED";

export function structuredErrorResponse(
  code: GatewayErrorCode,
  message: string,
  status: number,
  extraHeaders: Record<string, string> = {}
): Response {
  return jsonResponse(
    {
      error: {
        code,
        type: code.toLowerCase(),
        message
      }
    },
    status,
    extraHeaders
  );
}

const FALLBACK_RATE_WINDOW_MS = 60_000;
const FALLBACK_RATE_MAX_REQUESTS = 60;
const FALLBACK_RATE_MAX_KEYS = 1024;
const fallbackRateBuckets = new Map<string, { windowStartMs: number; count: number }>();

function consumeFallbackRateLimit(key: string, nowMs: number = Date.now()): boolean {
  const existing = fallbackRateBuckets.get(key);
  if (!existing || nowMs - existing.windowStartMs >= FALLBACK_RATE_WINDOW_MS) {
    if (fallbackRateBuckets.has(key)) {
      fallbackRateBuckets.delete(key);
    }
    fallbackRateBuckets.set(key, { windowStartMs: nowMs, count: 1 });
    while (fallbackRateBuckets.size > FALLBACK_RATE_MAX_KEYS) {
      const oldest = fallbackRateBuckets.keys().next().value;
      if (oldest === undefined) break;
      fallbackRateBuckets.delete(oldest);
    }
    return true;
  }
  if (existing.count >= FALLBACK_RATE_MAX_REQUESTS) {
    return false;
  }
  existing.count += 1;
  return true;
}

export function clearFallbackRateLimitForTest(): void {
  fallbackRateBuckets.clear();
}

/**
 * Checks Cloudflare Workers Rate Limiting binding keyed by verified uidHash.
 * Falls back to a bounded in-isolate fixed-window limiter (60 req / 60s, max 1024 keys)
 * when the optional dashboard binding is not attached.
 */
export async function checkEdgeRateLimit(
  rateLimiter: { limit(input: { key: string }): Promise<{ success: boolean }> } | undefined,
  uidHash: string
): Promise<boolean> {
  const key = (uidHash || "anon").slice(0, 64);
  if (!rateLimiter || typeof rateLimiter.limit !== "function") {
    return consumeFallbackRateLimit(key);
  }
  try {
    const result = await rateLimiter.limit({ key });
    return result?.success !== false;
  } catch {
    return consumeFallbackRateLimit(key);
  }
}

