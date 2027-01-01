import assert from "node:assert/strict";
import { test } from "node:test";
import { handleGatewayRequest } from "../.test-dist/index.js";
import { clearImageCircuitBreakerForTest } from "../.test-dist/image/jobHandler.js";
import { scoreImageProviders, sharedImageCircuitBreaker } from "../.test-dist/image/router.js";
import { clearVideoJobStoreForTest } from "../.test-dist/video/jobHandler.js";
import { sharedVideoCircuitBreaker } from "../.test-dist/video/router.js";

const SAMPLE_PNG_B64 =
  "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";

function baseEnv(overrides = {}) {
  return {
    GATEWAY_CLIENT_TOKEN: "test-gateway-token",
    FIREBASE_PROJECT_ID: "sandeep-8cde3",
    AI: {
      async run() {
        return { image: SAMPLE_PNG_B64 };
      }
    },
    ...overrides
  };
}

function authedReq(path, method = "GET", body) {
  return new Request(`https://sandy.bhattacharyareena1986.workers.dev${path}`, {
    method,
    headers: {
      Authorization: "Bearer test-gateway-token",
      "Content-Type": "application/json"
    },
    body: body ? JSON.stringify(body) : undefined
  });
}

test("6-SLOT FREE BASELINE: GET /v1/fusion/registry guarantees 1 SuperMix + exactly 5 live free slots for Image and Video", async () => {
  clearImageCircuitBreakerForTest();
  clearVideoJobStoreForTest();
  const res = await handleGatewayRequest(authedReq("/v1/fusion/registry", "GET"), baseEnv());
  assert.equal(res.status, 200);
  const data = await res.json();

  for (const [key, expectedModality, expectedSuperMixId] of [
    ["image_dropdown", "image", "lumina_supermix"],
    ["video_dropdown", "video", "chronos_supermix"]
  ]) {
    const dd = data[key];
    assert.ok(dd, `Missing ${key}`);
    assert.equal(dd.modality, expectedModality);
    assert.equal(dd.supermix.slot_number, 1);
    assert.equal(dd.supermix.slot_id, expectedSuperMixId);
    assert.equal(dd.supermix.modality, expectedModality);
    assert.equal(dd.top5_live_models.length, 5, `${key}.top5_live_models must be exactly 5`);
    dd.top5_live_models.forEach((slot, idx) => {
      assert.equal(slot.slot_number, idx + 2);
      assert.equal(slot.modality, expectedModality);
      assert.equal(slot.readiness_state, "FREE_ZERO_COST_ACTIVE");
    });
    assert.ok(dd.locked_pro_models.length >= 1, `${key}.locked_pro_models must contain unconfigured paid models`);
    assert.ok(
      dd.locked_pro_models.every((m) => m.readiness_state === "BYOK_REQUIRES_KEY" && m.modality === expectedModality)
    );
  }
});

test("6-SLOT PAID CONFIGURED: Paid frontier models auto-rank ahead of free backfill, never exceed 5, and exclude QUOTA_EXHAUSTED", async () => {
  clearImageCircuitBreakerForTest();
  clearVideoJobStoreForTest();
  const nowMs = Date.now();
  const env = baseEnv({
    OPENAI_API_KEY: "sk-openai-live",
    BFL_API_KEY: "sk-bfl-live",
    IDEOGRAM_API_KEY: "sk-ideo-quota-hit",
    RUNWAY_API_KEY: "sk-runway-live",
    GEMINI_VEO_API_KEY: "sk-veo-live",
    KLING_API_KEY: "sk-kling-quota-hit"
  });
  sharedImageCircuitBreaker.recordFailure("ideogram_4_6", nowMs, "QUOTA_EXHAUSTED", { reason: "HTTP 429" });
  sharedVideoCircuitBreaker.recordFailure("kling", nowMs, "QUOTA_EXHAUSTED", { reason: "HTTP 402" });

  const res = await handleGatewayRequest(authedReq("/v1/fusion/registry", "GET"), env);
  assert.equal(res.status, 200);
  const data = await res.json();

  const imgTop5 = data.image_dropdown.top5_live_models;
  assert.equal(imgTop5.length, 5);
  assert.equal(imgTop5[0].provider, "openai_gpt_image");
  assert.equal(imgTop5[1].provider, "flux_bfl");
  assert.equal(imgTop5[2].provider, "kling_image");
  assert.ok(imgTop5.slice(3).every((m) => m.is_free === true));
  assert.ok(imgTop5.every((m) => m.provider !== "ideogram_4_6"));
  assert.ok(
    data.image_dropdown.locked_pro_models.some(
      (m) => m.provider === "ideogram_4_6" && m.readiness_state === "QUOTA_EXHAUSTED"
    )
  );

  const vidTop5 = data.video_dropdown.top5_live_models;
  assert.equal(vidTop5.length, 5);
  assert.equal(vidTop5[0].provider, "veo");
  assert.equal(vidTop5[1].provider, "runway");
  assert.equal(vidTop5[2].provider, "sora");
  assert.ok(vidTop5.slice(3).every((m) => m.is_free === true));
  assert.ok(vidTop5.every((m) => m.provider !== "kling"));
  assert.ok(
    data.video_dropdown.locked_pro_models.some(
      (m) => m.provider === "kling" && m.readiness_state === "QUOTA_EXHAUSTED"
    )
  );

  clearImageCircuitBreakerForTest();
  clearVideoJobStoreForTest();
});

test("BEST-FIRST IMAGE ROUTER: scoreImageProviders ranks paid frontier ahead of free floor when !freeOnly, flips when freeOnly=true", () => {
  clearImageCircuitBreakerForTest();
  const env = baseEnv({
    OPENAI_API_KEY: "sk-openai-live",
    BFL_API_KEY: "sk-bfl-live"
  });

  const bestFirst = scoreImageProviders({
    env,
    intent: "photoreal",
    resolution: "1K",
    outputFormat: "png",
    background: "opaque",
    references: [],
    freeOnly: false,
    nowMs: Date.now()
  }).filter((p) => p.eligible && p.configured);
  assert.equal(bestFirst[0].provider, "openai_gpt_image");
  assert.equal(bestFirst[1].provider, "flux_bfl");

  const freeOnly = scoreImageProviders({
    env,
    intent: "photoreal",
    resolution: "1K",
    outputFormat: "png",
    background: "opaque",
    references: [],
    freeOnly: true,
    nowMs: Date.now()
  }).filter((p) => p.eligible && p.configured);
  assert.equal(freeOnly[0].provider, "cloudflare_flux");
});

test("IMAGE WATERFALL: Tier 1 (429) -> Tier 2 (402) -> Tier 4 ($0.00 Cloudflare FLUX) succeeds with rescue_banner & trace", async () => {
  clearImageCircuitBreakerForTest();
  const seen = [];
  const origFetch = globalThis.fetch;
  globalThis.fetch = async (url) => {
    const u = String(url);
    seen.push(u);
    if (u.includes("openai.com")) {
      return new Response(JSON.stringify({ error: { message: "Rate limit exceeded (429)" } }), { status: 429 });
    }
    if (u.includes("bfl")) {
      return new Response(JSON.stringify({ error: { message: "Insufficient credits (402)" } }), { status: 402 });
    }
    return new Response(JSON.stringify({ error: { message: "unexpected url " + u } }), { status: 500 });
  };

  try {
    const env = baseEnv({
      OPENAI_API_KEY: "sk-openai-waterfall",
      BFL_API_KEY: "sk-bfl-waterfall"
    });
    const res = await handleGatewayRequest(
      authedReq("/v1/image/generate", "POST", {
        prompt: "Minimal glass coffee mug in warm sunlight",
        routing_mode: "auto",
        confirmPaidRender: true,
        maxApprovedCostUsd: 1.0
      }),
      env
    );
    assert.equal(res.status, 200);
    const data = await res.json();
    assert.equal(data.provider, "cloudflare_flux");
    assert.equal(data.estimated_cost_usd, 0);
    assert.equal(data.fallback_used, true);
    assert.match(data.rescue_banner, /(flux_bfl|openai_gpt_image) hit (402|429)/i);
    assert.ok(data.fallback_hops.length >= 2);
    assert.ok(data.fallback_hops.some((h) => h.provider === "flux_bfl" && h.status_code === 402));
    assert.ok(data.fallback_hops.some((h) => h.provider === "openai_gpt_image" && h.status_code === 429));
    assert.equal(data.execution_trace.tierUsed, "TIER_4_FREE_FLOOR");
    assert.ok(data.artifacts.length >= 1);
    assert.equal(sharedImageCircuitBreaker.isQuotaExhausted("openai_gpt_image", Date.now()), true);
    assert.equal(sharedImageCircuitBreaker.isQuotaExhausted("flux_bfl", Date.now()), true);
  } finally {
    globalThis.fetch = origFetch;
    clearImageCircuitBreakerForTest();
  }
});

test("VIDEO WATERFALL: Tier 1 Veo (429) -> Tier 2 Runway (402) -> Tier 4 ($0.00 FREE_DIRECTOR_STORYBOARD_MODE) succeeds with trace", async () => {
  clearVideoJobStoreForTest();
  const origFetch = globalThis.fetch;
  globalThis.fetch = async (url) => {
    const u = String(url);
    if (u.includes("generativelanguage.googleapis.com")) {
      return new Response(JSON.stringify({ error: { message: "RESOURCE_EXHAUSTED quota exceeded" } }), { status: 429 });
    }
    if (u.includes("runwayml.com")) {
      return new Response(JSON.stringify({ error: { message: "Payment required: insufficient balance" } }), { status: 402 });
    }
    return new Response(JSON.stringify({ error: { message: "unexpected url " + u } }), { status: 500 });
  };

  try {
    const env = baseEnv({
      GEMINI_VEO_API_KEY: "veo-waterfall-key",
      RUNWAY_API_KEY: "runway-waterfall-key"
    });
    const res = await handleGatewayRequest(
      authedReq("/v1/video/jobs", "POST", {
        prompt: "Aerial drone tracking shot over misty pine mountains at sunrise",
        provider: "chronos_supermix",
        duration_sec: 8,
        aspect_ratio: "16:9",
        resolution: "720p",
        confirmPaidRender: true,
        maxApprovedCostUsd: 5.0
      }),
      env
    );
    assert.equal(res.status, 200);
    const data = await res.json();
    assert.equal(data.mode, "FREE_DIRECTOR_STORYBOARD_MODE");
    assert.equal(data.provider, "carbon_storyboard");
    assert.equal(data.model_id, "chronos-hybrid-media3-ondevice");
    assert.equal(data.estimated_cost_usd, 0);
    assert.match(data.rescue_banner, /hit (429|402)/i);
    assert.equal(data.fallback_hops.length, 2);
    assert.equal(data.execution_trace.tierUsed, "TIER_4_FREE_FLOOR");
    assert.equal(data.execution_trace.estimatedCostUsd, 0);
    assert.equal(sharedVideoCircuitBreaker.isQuotaExhausted("veo", Date.now()), true);
    assert.equal(sharedVideoCircuitBreaker.isQuotaExhausted("runway", Date.now()), true);
  } finally {
    globalThis.fetch = origFetch;
    clearVideoJobStoreForTest();
  }
});
