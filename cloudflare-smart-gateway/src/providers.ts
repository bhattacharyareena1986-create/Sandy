/**
 * Provider endpoints, multi-key pool parsing, optional Cloudflare AI Gateway routing,
 * and zero-heavy-processing payload builders.
 */

import type { ProviderKey } from "./registry.js";
import { clampMaxTokens } from "./security.js";

export const SERVER_BRAND_NAME = "Apex AI";
export const SERVER_SERVICE_NAME = "apex-ai-smart-gateway";
export const SERVER_VERSION = "2.0.0";

export interface RateLimiterBinding {
  limit(input: { key: string }): Promise<{ success: boolean }>;
}

export interface GatewayEnv {
  GATEWAY_CLIENT_TOKEN?: string;
  FIREBASE_PROJECT_ID?: string;
  ALLOWED_APP_PACKAGES?: string;
  GROQ_API_KEYS?: string;
  GROQ_API_KEY?: string;
  GEMINI_API_KEYS?: string;
  GEMINI_API_KEY?: string;
  OPENROUTER_API_KEYS?: string;
  OPENROUTER_API_KEY?: string;
  MISTRAL_API_KEYS?: string;
  MISTRAL_API_KEY?: string;
  CEREBRAS_API_KEYS?: string;
  CEREBRAS_API_KEY?: string;
  NVIDIA_NIM_API_KEYS?: string;
  NVIDIA_NIM_API_KEY?: string;
  NVIDIA_API_KEYS?: string;
  NVIDIA_API_KEY?: string;
  CF_ACCOUNT_ID?: string;
  CF_GATEWAY_ID?: string;
  // Optional Carbon Fusion Video Provider Secrets (wrangler secret put)
  GEMINI_OMNI_API_KEY?: string;
  KLING_API_KEY?: string;
  KLING_BASE_URL?: string;
  META_MUSE_API_KEY?: string;
  META_MUSE_BASE_URL?: string;
  BYTEPLUS_API_KEY?: string;
  BYTEPLUS_BASE_URL?: string;
  SEEDANCE_API_KEY?: string;
  DASHSCOPE_API_KEY?: string;
  DASHSCOPE_REGION?: string;
  VEO_API_KEY?: string;
  GEMINI_VEO_API_KEY?: string;
  VEO_BASE_URL?: string;
  RUNWAY_API_KEY?: string;
  RUNWAY_BASE_URL?: string;
  HF_TOKEN?: string;
  HF_VIDEO_BASE_URL?: string;
  HF_INFERENCE_PROVIDER?: string;
  // Optional Video Model-ID Overrides (prevent hard-404 breakages when upstream IDs rotate)
  VEO_MODEL_ID?: string;
  HF_VIDEO_MODEL_ID?: string;
  KLING_MODEL_ID?: string;
  SORA_MODEL_ID?: string;
  RUNWAY_MODEL_ID?: string;
  META_MUSE_MODEL_ID?: string;
  GEMINI_OMNI_MODEL_ID?: string;
  WAN_MODEL_ID?: string;
  SEEDANCE_MODEL_ID?: string;
  // Optional Carbon Fusion Image Provider Secrets (Tier 1+ Paid APIs — Tier 0 Workers AI needs none)
  OPENAI_API_KEY?: string;
  OPENAI_BASE_URL?: string;
  OPENAI_IMAGE_MODEL_ID?: string;
  SEEDREAM_API_KEY?: string;
  SEEDREAM_MODEL_ID?: string;
  SEEDREAM_BASE_URL?: string;
  GEMINI_IMAGE_MODEL?: string;
  GEMINI_NANO_BANANA_KEY?: string;
  GEMINI_NANO_BANANA_BASE_URL?: string;
  IDEOGRAM_API_KEY?: string;
  IDEOGRAM_BASE_URL?: string;
  BFL_API_KEY?: string;
  BFL_BASE_URL?: string;
  RECRAFT_API_TOKEN?: string;
  RECRAFT_BASE_URL?: string;
  GOOGLE_TTS_API_KEY?: string;
  ELEVENLABS_API_KEY?: string;
  VIDEO_JOBS_KV?: KVNamespace;
  RATE_LIMITER?: RateLimiterBinding;
  MY_RATE_LIMITER?: RateLimiterBinding;
  AI?: {
    run(model: string, input: Record<string, unknown>): Promise<unknown>;
  };
}

export interface ChatCompletionRequestBody {
  model?: string;
  messages: Array<{
    role: string;
    content: unknown;
  }>;
  stream?: boolean;
  temperature?: number;
  max_tokens?: number;
  top_p?: number;
  response_format?: unknown;
  preferred_provider?: string;
  exclude_providers?: string[];
  reasoning_effort?: string;
  reasoning?: unknown;
  reasoning_format?: string;
  thinking_level?: string;
  thinking_budget?: number;
  thinkingLevel?: string;
  thinkingBudget?: number;
  thinkingConfig?: Record<string, unknown>;
  thinking_config?: Record<string, unknown>;
  include_reasoning?: boolean;
  parallel?: boolean;
  providers?: string[];
  strict_provider?: boolean;
}

interface ProviderDefinition {
  directBaseUrl: string;
  cfGatewaySlug?: string;
  chatPath: string;
  secretFields: Array<keyof GatewayEnv>;
  extraHeaders?: (apiKey: string) => Record<string, string>;
}

const PROVIDER_DEFS: Record<ProviderKey, ProviderDefinition> = {
  groq: {
    directBaseUrl: "https://api.groq.com/openai/v1",
    cfGatewaySlug: "groq",
    chatPath: "/chat/completions",
    secretFields: ["GROQ_API_KEYS", "GROQ_API_KEY"]
  },
  gemini: {
    // Official Google AI Studio OpenAI-compatible endpoint (preserves streaming & vision)
    directBaseUrl: "https://generativelanguage.googleapis.com/v1beta/openai",
    cfGatewaySlug: "google-ai-studio",
    chatPath: "/chat/completions",
    secretFields: ["GEMINI_API_KEYS", "GEMINI_API_KEY"]
  },
  cerebras: {
    directBaseUrl: "https://api.cerebras.ai/v1",
    chatPath: "/chat/completions",
    secretFields: ["CEREBRAS_API_KEYS", "CEREBRAS_API_KEY"]
  },
  openrouter: {
    directBaseUrl: "https://openrouter.ai/api/v1",
    cfGatewaySlug: "openrouter",
    chatPath: "/chat/completions",
    secretFields: ["OPENROUTER_API_KEYS", "OPENROUTER_API_KEY"],
    extraHeaders: () => ({
      "HTTP-Referer": "https://super-mixed-multi-model.local",
      "X-Title": "SUPER MIXED MULTI MODEL"
    })
  },
  mistral: {
    directBaseUrl: "https://api.mistral.ai/v1",
    cfGatewaySlug: "mistral",
    chatPath: "/chat/completions",
    secretFields: ["MISTRAL_API_KEYS", "MISTRAL_API_KEY"]
  },
  nvidia_nim: {
    directBaseUrl: "https://integrate.api.nvidia.com/v1",
    chatPath: "/chat/completions",
    secretFields: ["NVIDIA_NIM_API_KEYS", "NVIDIA_NIM_API_KEY", "NVIDIA_API_KEYS", "NVIDIA_API_KEY"]
  }
};

export function getProviderDirectBaseUrl(provider: ProviderKey): string {
  return PROVIDER_DEFS[provider].directBaseUrl;
}

export function getProviderExtraHeaders(provider: ProviderKey, apiKey: string): Record<string, string> {
  const def = PROVIDER_DEFS[provider];
  return def.extraHeaders ? def.extraHeaders(apiKey) : {};
}

/**
 * Parses comma-separated backup API keys from a Wrangler secret value.
 */
export function parseKeyPool(rawCsv: string | undefined): string[] {
  if (!rawCsv) return [];
  return rawCsv
    .split(",")
    .map((k) => k.trim())
    .filter((k) => k.length > 0 && !k.includes("YOUR_") && !k.endsWith("_DEFAULT_VALUE"));
}

export function getProviderKeyPool(env: GatewayEnv, provider: ProviderKey): string[] {
  const def = PROVIDER_DEFS[provider];
  const merged: string[] = [];
  for (const field of def.secretFields) {
    const raw = env[field];
    if (typeof raw === "string") {
      merged.push(...parseKeyPool(raw));
    }
  }
  return Array.from(new Set(merged));
}

export function listConfiguredProviders(env: GatewayEnv): ProviderKey[] {
  return (Object.keys(PROVIDER_DEFS) as ProviderKey[]).filter(
    (p) => getProviderKeyPool(env, p).length > 0
  );
}

export function collectAllConfiguredSecrets(env: GatewayEnv): string[] {
  const secrets: string[] = [];
  if (env.GATEWAY_CLIENT_TOKEN) secrets.push(env.GATEWAY_CLIENT_TOKEN);
  for (const provider of Object.keys(PROVIDER_DEFS) as ProviderKey[]) {
    secrets.push(...getProviderKeyPool(env, provider));
  }
  const videoKeyFields = [
    env.GEMINI_OMNI_API_KEY,
    env.KLING_API_KEY,
    env.META_MUSE_API_KEY,
    env.BYTEPLUS_API_KEY,
    env.SEEDANCE_API_KEY,
    env.DASHSCOPE_API_KEY,
    env.VEO_API_KEY,
    env.GEMINI_VEO_API_KEY,
    env.RUNWAY_API_KEY,
    env.HF_TOKEN,
    env.OPENAI_API_KEY,
    env.SEEDREAM_API_KEY,
    env.GEMINI_NANO_BANANA_KEY,
    env.IDEOGRAM_API_KEY,
    env.BFL_API_KEY,
    env.RECRAFT_API_TOKEN,
    env.GOOGLE_TTS_API_KEY,
    env.ELEVENLABS_API_KEY
  ];
  for (const csv of videoKeyFields) {
    secrets.push(...parseKeyPool(csv));
  }
  return secrets;
}

/**
 * Resolves the upstream chat/completions endpoint.
 * When BOTH CF_ACCOUNT_ID and CF_GATEWAY_ID are provided, routes supported providers
 * through Cloudflare AI Gateway for free caching, analytics, and rate-limiting.
 */
export function resolveChatEndpoint(env: GatewayEnv, provider: ProviderKey): {
  url: string;
  viaAiGateway: boolean;
} {
  const def = PROVIDER_DEFS[provider];
  const accountId = env.CF_ACCOUNT_ID?.trim();
  const gatewayId = env.CF_GATEWAY_ID?.trim();

  if (accountId && gatewayId && def.cfGatewaySlug) {
    if (provider === "gemini") {
      return {
        url: `https://gateway.ai.cloudflare.com/v1/${encodeURIComponent(accountId)}/${encodeURIComponent(gatewayId)}/${def.cfGatewaySlug}/v1beta/openai${def.chatPath}`,
        viaAiGateway: true
      };
    }
    return {
      url: `https://gateway.ai.cloudflare.com/v1/${encodeURIComponent(accountId)}/${encodeURIComponent(gatewayId)}/${def.cfGatewaySlug}${def.chatPath}`,
      viaAiGateway: true
    };
  }
  return {
    url: `${def.directBaseUrl}${def.chatPath}`,
    viaAiGateway: false
  };
}

export function buildUpstreamHeaders(provider: ProviderKey, apiKey: string): Record<string, string> {
  const def = PROVIDER_DEFS[provider];
  return {
    "Content-Type": "application/json",
    Authorization: `Bearer ${apiKey}`,
    ...(def.extraHeaders ? def.extraHeaders(apiKey) : {})
  };
}

export function hasMultimodalImageContent(messages: ChatCompletionRequestBody["messages"]): boolean {
  for (const msg of messages) {
    if (Array.isArray(msg.content)) {
      for (const part of msg.content) {
        if (
          part &&
          typeof part === "object" &&
          "type" in part &&
          (part as { type?: unknown }).type === "image_url"
        ) {
          return true;
        }
      }
    }
  }
  return false;
}

export interface UpstreamPayloadResult {
  payload: Record<string, unknown>;
  reasoningApplied: string;
  maxTokens: number;
  hasReasoning: boolean;
}

export interface LiveProviderProbeResult {
  provider: ProviderKey;
  ok: boolean;
  http_status: number;
  latency_ms: number;
  working_keys: number;
  total_keys: number;
  error?: string;
}

function extractRequestedEffort(body: ChatCompletionRequestBody): {
  explicitlyOff: boolean;
  effort: string | null;
} {
  const rawEffort = (
    (typeof body.reasoning_effort === "string" && body.reasoning_effort.trim()) ||
    (typeof body.thinking_level === "string" && body.thinking_level.trim()) ||
    ""
  ).toLowerCase();

  const reasoningObj =
    body.reasoning && typeof body.reasoning === "object" && !Array.isArray(body.reasoning)
      ? (body.reasoning as Record<string, unknown>)
      : null;

  if (
    body.include_reasoning === false ||
    reasoningObj?.exclude === true ||
    reasoningObj?.enabled === false ||
    rawEffort === "none" ||
    rawEffort === "off"
  ) {
    return { explicitlyOff: true, effort: rawEffort || "none" };
  }

  if (rawEffort) {
    return { explicitlyOff: false, effort: rawEffort };
  }

  const objEffort =
    typeof reasoningObj?.effort === "string" ? reasoningObj.effort.trim().toLowerCase() : "";
  if (objEffort) {
    return { explicitlyOff: objEffort === "none" || objEffort === "off", effort: objEffort };
  }

  if (reasoningObj?.enabled === true) {
    return { explicitlyOff: false, effort: "medium" };
  }

  return { explicitlyOff: false, effort: null };
}

export type ExclusiveGeminiThinkingConfig =
  | { thinkingLevel: "MINIMAL" | "LOW" | "MEDIUM" | "HIGH" | "XHIGH" }
  | { thinkingBudget: number };

/**
 * Enforces strict mutual exclusion between Gemini 2.5 legacy `thinkingBudget`
 * and Gemini 3.x / 4.x / Gemma `thinkingLevel` — NEVER emits both.
 * Also supports XHIGH on Gemini 4 Neon and auto-promotes disallowed MINIMAL -> LOW
 * on gemini-4-carbon, gemini-4-neon, and gemini-4-argon.
 */
export function sanitizeGeminiThinkingConfig(
  modelId: string,
  requestedLevel?: string | null,
  requestedBudget?: number | null
): ExclusiveGeminiThinkingConfig {
  const lower = modelId.toLowerCase().replace(/^models\//, "");
  const raw = (requestedLevel ?? "").trim().toLowerCase();

  if (lower.startsWith("gemini-2.5")) {
    if (typeof requestedBudget === "number" && Number.isFinite(requestedBudget)) {
      return { thinkingBudget: Math.max(0, Math.min(Math.round(requestedBudget), 24576)) };
    }
    const mapped =
      raw === "minimal" || raw === "none" || raw === "off"
        ? lower.includes("pro")
          ? 1024
          : 0
        : raw === "medium"
          ? lower.includes("pro")
            ? 16384
            : 8192
          : raw === "high" || raw === "xhigh" || raw === "max" || raw === "extreme"
            ? 16384
            : 1024;
    return { thinkingBudget: mapped };
  }

  if (lower.includes("gemma")) {
    const gemmaLevel = raw === "" || raw === "off" || raw === "minimal" || raw === "none" ? "MINIMAL" : "HIGH";
    return { thinkingLevel: gemmaLevel };
  }

  const isGemini4MinimalBlocked =
    lower.includes("gemini-4-carbon") ||
    lower.includes("gemini-4-neon") ||
    lower.includes("gemini-4-argon");
  const supportsXhigh =
    lower.includes("gemini-4-neon") ||
    (lower.startsWith("gemini-4") &&
      !lower.includes("flash") &&
      !lower.includes("carbon") &&
      !lower.includes("argon"));

  let normalized: "MINIMAL" | "LOW" | "MEDIUM" | "HIGH" | "XHIGH";
  if (raw === "minimal") {
    normalized = lower.includes("pro") || isGemini4MinimalBlocked ? "LOW" : "MINIMAL";
  } else if (raw === "medium") {
    normalized = lower.includes("pro") ? "HIGH" : "MEDIUM";
  } else if (raw === "xhigh" || raw === "max" || raw === "extreme") {
    normalized = supportsXhigh ? "XHIGH" : "HIGH";
  } else if (raw === "high") {
    normalized = "HIGH";
  } else {
    normalized = "LOW";
  }
  return { thinkingLevel: normalized };
}

/**
 * Builds the sanitized upstream JSON payload without decoding/resizing media.
 * Strictly strips gateway-only fields while preserving reasoning power accurately per provider.
 */
export function buildUpstreamPayloadWithOptions(
  body: ChatCompletionRequestBody,
  provider: ProviderKey,
  modelId: string,
  options: { stripReasoning?: boolean } = {}
): UpstreamPayloadResult {
  const maxTokens = clampMaxTokens(body.max_tokens);
  const payload: Record<string, unknown> = {
    model: modelId,
    messages: body.messages,
    stream: Boolean(body.stream),
    max_tokens: maxTokens
  };

  if (typeof body.temperature === "number" && Number.isFinite(body.temperature)) {
    payload.temperature = Math.max(0, Math.min(body.temperature, 1.5));
  }
  if (typeof body.top_p === "number" && Number.isFinite(body.top_p)) {
    payload.top_p = Math.max(0, Math.min(body.top_p, 1));
  }
  const hasJsonMode = Boolean(body.response_format && typeof body.response_format === "object");
  if (hasJsonMode) {
    payload.response_format = body.response_format;
  }

  if (options.stripReasoning) {
    return {
      payload,
      reasoningApplied: "fallback-default",
      maxTokens,
      hasReasoning: false
    };
  }

  const { explicitlyOff, effort } = extractRequestedEffort(body);
  const lowerModel = modelId.toLowerCase();
  let reasoningApplied = "default";
  let hasReasoning = false;

  // Strip raw thinking fields unconditionally so conflicting parameters never leak upstream.
  delete payload.thinking_level;
  delete payload.thinking_budget;
  delete payload.thinkingLevel;
  delete payload.thinkingBudget;
  delete payload.thinkingConfig;
  delete payload.thinking_config;

  if (explicitlyOff) {
    if (provider === "openrouter") {
      payload.reasoning = { exclude: true };
    } else if (provider === "groq" && lowerModel.includes("qwen")) {
      payload.reasoning_effort = "none";
    }
    return { payload, reasoningApplied: "off", maxTokens, hasReasoning: false };
  }

  if (provider === "gemini") {
    const requestedRaw =
      effort ||
      (typeof body.thinkingLevel === "string" ? body.thinkingLevel.trim().toLowerCase() : null);
    if (requestedRaw || typeof body.thinking_budget === "number" || typeof body.thinkingBudget === "number") {
      const budgetNum =
        typeof body.thinking_budget === "number"
          ? body.thinking_budget
          : typeof body.thinkingBudget === "number"
            ? body.thinkingBudget
            : null;
      const exclusive = sanitizeGeminiThinkingConfig(modelId, requestedRaw, budgetNum);
      if ("thinkingBudget" in exclusive) {
        const mappedEffort =
          exclusive.thinkingBudget <= 0
            ? "minimal"
            : exclusive.thinkingBudget <= 2048
              ? "low"
              : exclusive.thinkingBudget <= 8192
                ? "medium"
                : "high";
        payload.reasoning_effort = mappedEffort;
        reasoningApplied = mappedEffort;
        hasReasoning = exclusive.thinkingBudget > 0;
      } else {
        const levelLower = exclusive.thinkingLevel.toLowerCase();
        payload.reasoning_effort = levelLower;
        reasoningApplied = levelLower;
        hasReasoning = levelLower !== "minimal";
      }
    }
  } else if (provider === "groq") {
    if (effort) {
      const normalized =
        effort === "xhigh" || effort === "max" || effort === "extreme"
          ? "high"
          : effort === "minimal"
            ? "low"
            : ["low", "medium", "high", "default"].includes(effort)
              ? effort
              : "medium";
      payload.reasoning_effort = normalized;
      reasoningApplied = normalized;
      hasReasoning = true;
    }
    // NEVER pair include_reasoning + reasoning_format, and NEVER send "raw" in JSON mode.
    const requestedFormat =
      typeof body.reasoning_format === "string" ? body.reasoning_format.trim().toLowerCase() : "";
    if (requestedFormat === "parsed" || requestedFormat === "hidden") {
      payload.reasoning_format = requestedFormat;
    } else if (requestedFormat === "raw" && !hasJsonMode) {
      payload.reasoning_format = "raw";
    } else if (effort || body.reasoning) {
      payload.reasoning_format = "parsed";
    }
  } else if (provider === "openrouter") {
    if (body.reasoning && typeof body.reasoning === "object" && !Array.isArray(body.reasoning)) {
      const rObj = { ...(body.reasoning as Record<string, unknown>) };
      if (!("exclude" in rObj)) {
        rObj.exclude = false;
      }
      payload.reasoning = rObj;
      reasoningApplied =
        typeof rObj.effort === "string" && rObj.effort.trim() ? rObj.effort.trim().toLowerCase() : "enabled";
      hasReasoning = rObj.enabled !== false && rObj.exclude !== true;
    } else if (effort) {
      const normalized = ["minimal", "low", "medium", "high", "xhigh"].includes(effort)
        ? effort
        : "high";
      payload.reasoning = { effort: normalized, exclude: false };
      reasoningApplied = normalized;
      hasReasoning = true;
    }
  } else if (provider === "cerebras" || provider === "mistral" || provider === "nvidia_nim") {
    if (effort) {
      const normalized =
        effort === "xhigh" || effort === "max" || effort === "extreme"
          ? "high"
          : effort === "minimal"
            ? "low"
            : ["low", "medium", "high"].includes(effort)
              ? effort
              : "medium";
      payload.reasoning_effort = normalized;
      reasoningApplied = normalized;
      hasReasoning = true;
    }
  }

  return { payload, reasoningApplied, maxTokens, hasReasoning };
}

export function buildUpstreamPayload(
  body: ChatCompletionRequestBody,
  provider: ProviderKey,
  modelId: string
): Record<string, unknown> {
  return buildUpstreamPayloadWithOptions(body, provider, modelId).payload;
}

/**
 * Executes a real lightweight upstream canary probe against every key in the provider pool
 * (max 8s timeout per key) using GET /models so fake/dead keys can NEVER report Verified.
 */
export async function probeProviderKeyPool(
  env: GatewayEnv,
  provider: ProviderKey,
  fetchImpl: typeof fetch = fetch,
  nowFn: () => number = Date.now,
  timeoutMs = 8_000
): Promise<LiveProviderProbeResult> {
  const keys = getProviderKeyPool(env, provider);
  const totalKeys = keys.length;
  if (totalKeys === 0) {
    return {
      provider,
      ok: false,
      http_status: 0,
      latency_ms: 0,
      working_keys: 0,
      total_keys: 0
    };
  }

  const def = PROVIDER_DEFS[provider];
  const modelsUrl = `${def.directBaseUrl}/models`;
  const startMs = nowFn();
  let workingKeys = 0;
  let bestStatus = 0;

  await Promise.all(
    keys.map(async (apiKey) => {
      const controller = new AbortController();
      const timer = setTimeout(() => controller.abort("probe timeout"), timeoutMs);
      try {
        const resp = await fetchImpl(modelsUrl, {
          method: "GET",
          headers: {
            Authorization: `Bearer ${apiKey}`,
            Accept: "application/json",
            ...(def.extraHeaders ? def.extraHeaders(apiKey) : {})
          },
          signal: controller.signal
        });
        clearTimeout(timer);
        await resp.body?.cancel().catch(() => {});
        if (resp.ok) {
          workingKeys += 1;
          bestStatus = resp.status;
        } else if (bestStatus === 0 || (bestStatus >= 500 && resp.status < 500)) {
          bestStatus = resp.status;
        }
      } catch {
        clearTimeout(timer);
        if (bestStatus === 0) bestStatus = 504;
      }
    })
  );

  return {
    provider,
    ok: workingKeys > 0,
    http_status: bestStatus,
    latency_ms: Math.max(0, nowFn() - startMs),
    working_keys: workingKeys,
    total_keys: totalKeys
  };
}
