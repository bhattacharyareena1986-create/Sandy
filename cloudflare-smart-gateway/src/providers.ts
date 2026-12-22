/**
 * Provider endpoints, multi-key pool parsing, optional Cloudflare AI Gateway routing,
 * and zero-heavy-processing payload builders.
 */

import type { ProviderKey } from "./registry.js";
import { clampMaxTokens } from "./security.js";

export interface GatewayEnv {
  GATEWAY_CLIENT_TOKEN?: string;
  GROQ_API_KEYS?: string;
  GEMINI_API_KEYS?: string;
  OPENROUTER_API_KEYS?: string;
  MISTRAL_API_KEYS?: string;
  CEREBRAS_API_KEYS?: string;
  NVIDIA_NIM_API_KEYS?: string;
  CF_ACCOUNT_ID?: string;
  CF_GATEWAY_ID?: string;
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
}

interface ProviderDefinition {
  directBaseUrl: string;
  cfGatewaySlug?: string;
  chatPath: string;
  secretField: keyof GatewayEnv;
  extraHeaders?: (apiKey: string) => Record<string, string>;
}

const PROVIDER_DEFS: Record<ProviderKey, ProviderDefinition> = {
  groq: {
    directBaseUrl: "https://api.groq.com/openai/v1",
    cfGatewaySlug: "groq",
    chatPath: "/chat/completions",
    secretField: "GROQ_API_KEYS"
  },
  gemini: {
    // Official Google AI Studio OpenAI-compatible endpoint (preserves streaming & vision)
    directBaseUrl: "https://generativelanguage.googleapis.com/v1beta/openai",
    cfGatewaySlug: "google-ai-studio",
    chatPath: "/chat/completions",
    secretField: "GEMINI_API_KEYS"
  },
  cerebras: {
    directBaseUrl: "https://api.cerebras.ai/v1",
    chatPath: "/chat/completions",
    secretField: "CEREBRAS_API_KEYS"
  },
  openrouter: {
    directBaseUrl: "https://openrouter.ai/api/v1",
    cfGatewaySlug: "openrouter",
    chatPath: "/chat/completions",
    secretField: "OPENROUTER_API_KEYS",
    extraHeaders: () => ({
      "HTTP-Referer": "https://super-mixed-multi-model.local",
      "X-Title": "SUPER MIXED MULTI MODEL"
    })
  },
  mistral: {
    directBaseUrl: "https://api.mistral.ai/v1",
    cfGatewaySlug: "mistral",
    chatPath: "/chat/completions",
    secretField: "MISTRAL_API_KEYS"
  },
  nvidia_nim: {
    directBaseUrl: "https://integrate.api.nvidia.com/v1",
    chatPath: "/chat/completions",
    secretField: "NVIDIA_NIM_API_KEYS"
  }
};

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
  return parseKeyPool(env[def.secretField]);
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

/**
 * Builds the sanitized upstream JSON payload without decoding/resizing media.
 * Strictly strips gateway-only fields before forwarding to providers.
 */
export function buildUpstreamPayload(
  body: ChatCompletionRequestBody,
  provider: ProviderKey,
  modelId: string
): Record<string, unknown> {
  const payload: Record<string, unknown> = {
    model: modelId,
    messages: body.messages,
    stream: Boolean(body.stream),
    max_tokens: clampMaxTokens(body.max_tokens)
  };

  if (typeof body.temperature === "number" && Number.isFinite(body.temperature)) {
    payload.temperature = Math.max(0, Math.min(body.temperature, 1.5));
  }
  if (typeof body.top_p === "number" && Number.isFinite(body.top_p)) {
    payload.top_p = Math.max(0, Math.min(body.top_p, 1));
  }
  if (body.response_format && typeof body.response_format === "object") {
    payload.response_format = body.response_format;
  }

  // Forward validated reasoning fields only to compatible providers (avoid HTTP 400).
  if (provider === "groq") {
    if (typeof body.reasoning_effort === "string" && body.reasoning_effort.trim()) {
      const e = body.reasoning_effort.trim().toLowerCase();
      payload.reasoning_effort = e === "xhigh" ? "high" : e;
    }
    if (typeof body.reasoning_format === "string" && body.reasoning_format.trim()) {
      payload.reasoning_format = body.reasoning_format.trim();
    }
  } else if (provider === "openrouter") {
    if (body.reasoning && typeof body.reasoning === "object") {
      payload.reasoning = body.reasoning;
    }
  } else if (provider === "gemini" || provider === "nvidia_nim") {
    if (typeof body.reasoning_effort === "string" && body.reasoning_effort.trim()) {
      payload.reasoning_effort = body.reasoning_effort.trim().toLowerCase();
    }
  }

  return payload;
}
