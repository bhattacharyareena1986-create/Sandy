/**
 * Cloudflare Worker entry point for SUPER MIXED MULTI MODEL Smart Proxy Server ($0.00 Free Tier).
 *
 * Routes:
 *   OPTIONS /*                  -> CORS preflight
 *   GET     /v1/health          -> Health + boolean provider availability (no secrets leaked)
 *   GET     /v1/models          -> Remote Dynamic Free-Tier Model Registry (auth required)
 *   POST    /v1/chat/completions -> OpenAI-compatible SSE/JSON proxy with auto-failover (auth required)
 */

import { handleChatCompletionsWithFailover, type FailoverRuntimeOptions } from "./failover.js";
import {
  handleImageGeneration,
  handleSpeechSynthesis,
  type ImageGenerationRequestBody,
  type SpeechRequestBody
} from "./images.js";
import { listConfiguredProviders, type ChatCompletionRequestBody, type GatewayEnv } from "./providers.js";
import { DEFAULT_PRIORITY_ORDER, DEPRECATION_ALIASES, FREE_MODEL_REGISTRY } from "./registry.js";
import { buildCorsHeaders, jsonResponse, verifyBearerToken } from "./security.js";

export interface WorkerHandleOptions extends FailoverRuntimeOptions {}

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
    const providerAvailability: Record<string, boolean> = {};
    for (const p of DEFAULT_PRIORITY_ORDER) {
      providerAvailability[p] = configured.includes(p);
    }
    return jsonResponse({
      status: "ok",
      service: "super-mixed-smart-gateway",
      free_tier_only: true,
      ai_gateway_enabled: Boolean(env.CF_ACCOUNT_ID?.trim() && env.CF_GATEWAY_ID?.trim()),
      configured_providers: providerAvailability,
      failover_chain: DEFAULT_PRIORITY_ORDER,
      active_provider_count: configured.length,
      timestamp: new Date().toISOString()
    });
  }

  // Protected routes require constant-time bearer auth
  if (
    path === "/v1/models" ||
    path === "/v1/chat/completions" ||
    path === "/v1/images/generations" ||
    path === "/v1/audio/speech"
  ) {
    if (!env.GATEWAY_CLIENT_TOKEN?.trim()) {
      return jsonResponse(
        {
          error: {
            message: "GATEWAY_CLIENT_TOKEN secret is not configured on this Worker.",
            type: "configuration_error"
          }
        },
        503
      );
    }
    const authorized = verifyBearerToken(
      request.headers.get("Authorization"),
      env.GATEWAY_CLIENT_TOKEN
    );
    if (!authorized) {
      return jsonResponse(
        {
          error: {
            message: "Unauthorized. Provide a valid Authorization: Bearer <GATEWAY_CLIENT_TOKEN> header.",
            type: "authentication_error"
          }
        },
        401
      );
    }
  }

  if (method === "GET" && path === "/v1/models") {
    const configuredSet = new Set(listConfiguredProviders(env));
    return jsonResponse({
      object: "list",
      free_tier_only: true,
      updated_at: new Date().toISOString(),
      failover_chain: DEFAULT_PRIORITY_ORDER,
      deprecation_aliases: DEPRECATION_ALIASES,
      data: FREE_MODEL_REGISTRY.map((entry) => ({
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
        aliases: entry.aliases ?? []
      }))
    });
  }

  if (method === "POST" && path === "/v1/chat/completions") {
    let body: ChatCompletionRequestBody;
    try {
      body = (await request.json()) as ChatCompletionRequestBody;
    } catch {
      return jsonResponse(
        { error: { message: "Request body must be valid JSON.", type: "invalid_request_error" } },
        400
      );
    }
    return handleChatCompletionsWithFailover(body, env, options);
  }

  if (method === "POST" && path === "/v1/images/generations") {
    let body: ImageGenerationRequestBody;
    try {
      body = (await request.json()) as ImageGenerationRequestBody;
    } catch {
      return jsonResponse(
        { error: { message: "Request body must be valid JSON.", type: "invalid_request_error" } },
        400
      );
    }
    return handleImageGeneration(body, env);
  }

  if (method === "POST" && path === "/v1/audio/speech") {
    let body: SpeechRequestBody;
    try {
      body = (await request.json()) as SpeechRequestBody;
    } catch {
      return jsonResponse(
        { error: { message: "Request body must be valid JSON.", type: "invalid_request_error" } },
        400
      );
    }
    return handleSpeechSynthesis(body, env);
  }

  return jsonResponse(
    { error: { message: `Route not found: ${method} ${path}`, type: "not_found" } },
    404
  );
}

export default {
  async fetch(request: Request, env: GatewayEnv): Promise<Response> {
    return handleGatewayRequest(request, env);
  }
};
