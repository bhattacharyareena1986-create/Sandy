/**
 * HTTP Handlers for Carbon Fusion Omni-Core routes:
 *  - GET  /v1/fusion/models
 *  - POST /v1/fusion/route
 *  - POST /v1/fusion/handoff
 */

import type { FailoverRuntimeOptions } from "../failover.js";
import type { GatewayEnv } from "../providers.js";
import { jsonResponse } from "../security.js";
import { buildUnifiedCapabilityRegistry } from "./capabilityRegistry.js";
import { buildFusionHandoffPayload, buildUnifiedEngineRegistry, classifyOmniRoute } from "./omniRouter.js";
import { CARBON_THINKING_TIERS } from "./thinking.js";
import type { FusionHandoffRequestBody, OmniRouteRequestBody } from "./types.js";

export function handleGetFusionRegistry(
  env: GatewayEnv,
  authHeaders: Record<string, string>
): Response {
  const registry = buildUnifiedCapabilityRegistry(env);
  return jsonResponse(
    {
      ...registry,
      timestamp: new Date().toISOString()
    },
    200,
    authHeaders
  );
}

export function handleGetFusionModels(
  env: GatewayEnv,
  authHeaders: Record<string, string>
): Response {
  const engines = buildUnifiedEngineRegistry(env);
  return jsonResponse(
    {
      platform: "CARBON_FUSION_OMNI_CORE",
      engines,
      thinking_tiers: CARBON_THINKING_TIERS,
      billing_policy: {
        core_chat_cost_usd: 0,
        tier_0_image_cost_usd: 0,
        free_video_director_cost_usd: 0,
        paid_render_requires_explicit_confirmation: true
      },
      timestamp: new Date().toISOString()
    },
    200,
    authHeaders
  );
}

export function handlePostFusionRoute(
  body: OmniRouteRequestBody,
  env: GatewayEnv,
  authHeaders: Record<string, string>
): Response {
  if (!body || typeof body.prompt !== "string" || body.prompt.trim().length === 0) {
    return jsonResponse(
      { error: { message: "prompt is required and must be non-empty.", type: "invalid_request_error" } },
      400,
      authHeaders
    );
  }
  const decision = classifyOmniRoute(body, env);
  return jsonResponse(decision, 200, authHeaders);
}

export async function handlePostFusionHandoff(
  body: FusionHandoffRequestBody,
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
  const handoff = await buildFusionHandoffPayload(body, env, runtime);
  return jsonResponse(handoff, 200, authHeaders);
}
