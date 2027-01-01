import assert from "node:assert/strict";
import { test } from "node:test";
import { handleGatewayRequest } from "../.test-dist/index.js";
import {
  resolveOpenAiImageModel
} from "../.test-dist/image/adapters/openaiImage.js";
import { generateWithSeedream } from "../.test-dist/image/adapters/seedream.js";
import { submitRunwayJob } from "../.test-dist/video/adapters/runway.js";
import { submitVeoJob } from "../.test-dist/video/adapters/veo.js";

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

test("FUS-01: GET /v1/fusion/registry returns unified ~20+ model catalog with honest readiness states", async () => {
  const env = baseEnv({
    OPENAI_API_KEY: "sk-test-openai",
    SEEDREAM_API_KEY: "sk-test-seedream"
  });
  const res = await handleGatewayRequest(authedReq("/v1/fusion/registry", "GET"), env);
  assert.equal(res.status, 200);
  const data = await res.json();
  assert.equal(data.engine, "CARBON_FUSION_AI_4_LAYER_ORCHESTRATOR");
  assert.match(data.orchestration_truth, /weights are never merged/i);
  assert.ok(data.summary.total_models >= 20, `Expected >=20 models, got ${data.summary.total_models}`);
  assert.ok(data.summary.free_zero_cost_active >= 4);
  assert.ok(data.summary.configured_live >= 2);
  assert.ok(data.summary.byok_requires_key >= 1);

  const modalities = new Set(data.models.map((m) => m.modality));
  for (const expected of ["image", "video", "reasoning", "audio", "vision_qa"]) {
    assert.ok(modalities.has(expected), `Missing modality ${expected}`);
  }
  const seedream = data.models.find((m) => m.provider === "seedream");
  assert.ok(seedream);
  assert.equal(seedream.readiness_state, "CONFIGURED_LIVE");

  const localVid = data.models.find((m) => m.id === "chronos-hybrid-media3-ondevice");
  assert.ok(localVid);
  assert.equal(localVid.readiness_state, "FREE_ZERO_COST_ACTIVE");

  const runway = data.models.find((m) => m.provider === "runway");
  assert.ok(runway);
  assert.equal(runway.id, "gen4.5");
  assert.equal(runway.readiness_state, "BYOK_REQUIRES_KEY");
});

test("FUS-01: OpenAI deprecation guard blocks shut-down gpt-image-1 / 1.5 and allows 2.6 Sunburst/Flare", () => {
  const env = baseEnv();
  assert.equal(resolveOpenAiImageModel(env, undefined), "gpt-image-2.6-sunburst");
  assert.equal(resolveOpenAiImageModel(env, "gpt-image-2.6-flare"), "gpt-image-2.6-flare");
  assert.throws(() => resolveOpenAiImageModel(env, "gpt-image-1"), /shut down and blocked/i);
  assert.throws(() => resolveOpenAiImageModel(env, "gpt-image-1.5"), /shut down and blocked/i);
});

test("FUS-01/IMG-01: Seedream 5.5 adapter sends ModelArk payload and blocks deprecated slugs", async () => {
  let capturedBody = null;
  const mockFetch = async (_url, init) => {
    capturedBody = JSON.parse(init.body);
    return new Response(JSON.stringify({ data: [{ b64_json: SAMPLE_PNG_B64 }] }), {
      status: 200,
      headers: { "Content-Type": "application/json" }
    });
  };
  const res = await generateWithSeedream(
    baseEnv({ SEEDREAM_API_KEY: "test-ark-key" }),
    {
      prompt: "Studio ceramic lamp",
      modelId: "seedream-5-5-261101",
      aspectRatio: "16:9",
      resolution: "2K",
      outputFormat: "png",
      background: "opaque",
      numberOfImages: 1,
      references: []
    },
    mockFetch
  );
  assert.equal(res.provider, "seedream");
  assert.equal(res.model_id, "seedream-5-5-261101");
  assert.equal(res.artifacts.length, 1);
  assert.equal(capturedBody.model, "seedream-5-5-261101");
  assert.equal(capturedBody.size, "1536x864");

  await assert.rejects(
    () =>
      generateWithSeedream(
        baseEnv({ SEEDREAM_API_KEY: "test-ark-key" }),
        {
          prompt: "test",
          modelId: "seedream-3.0",
          aspectRatio: "1:1",
          resolution: "1K",
          outputFormat: "png",
          background: "opaque",
          numberOfImages: 1,
          references: []
        },
        mockFetch
      ),
    /Deprecated Seedream model/i
  );
});

test("FUS-01/VID-01: Runway gen4.5 normalizes slug, 5 aspect ratios, duration snap, and I2V seed", async () => {
  const seen = [];
  const mockFetch = async (url, init) => {
    seen.push({ url: String(url), body: JSON.parse(init.body) });
    return new Response(JSON.stringify({ id: "task_rw_1" }), { status: 200 });
  };
  const env = baseEnv({ RUNWAY_API_KEY: "rw-secret" });
  const res1 = await submitRunwayJob(
    env,
    {
      prompt: "Neon drift",
      modelId: "gen-4.5",
      durationSec: 7,
      aspectRatio: "1:1",
      resolution: "720p",
      includeAudio: false,
      references: [{ type: "image", role: "first_frame", uri: "https://example.com/a.png" }],
      seed: 42
    },
    mockFetch
  );
  assert.equal(res1.model_id, "gen4.5");
  assert.match(seen[0].url, /\/image_to_video$/);
  assert.equal(seen[0].body.ratio, "960:960");
  assert.equal(seen[0].body.duration, 8);
  assert.equal(seen[0].body.seed, 42);

  await submitRunwayJob(
    env,
    {
      prompt: "Wide desert",
      modelId: "gen4.5",
      durationSec: 12,
      aspectRatio: "4:3",
      resolution: "720p",
      includeAudio: false,
      references: []
    },
    mockFetch
  );
  assert.match(seen[1].url, /\/text_to_video$/);
  assert.equal(seen[1].body.ratio, "1104:832");
  assert.equal(seen[1].body.duration, 10);
});

test("FUS-01/VID-01: Veo adapter supports veo-2.0-generate-001 (clamps 4k->1080p, omits generateAudio)", async () => {
  let capturedBody = null;
  let capturedUrl = "";
  const mockFetch = async (url, init) => {
    capturedUrl = String(url);
    capturedBody = JSON.parse(init.body);
    return new Response(JSON.stringify({ name: "operations/veo2_op_1" }), { status: 200 });
  };
  const res = await submitVeoJob(
    baseEnv({ GEMINI_VEO_API_KEY: "veo-test-key" }),
    {
      prompt: "Calm lake sunrise",
      modelId: "veo-2.0-generate-001",
      durationSec: 6,
      aspectRatio: "16:9",
      resolution: "4k",
      includeAudio: true,
      references: []
    },
    mockFetch
  );
  assert.equal(res.model_id, "veo-2.0-generate-001");
  assert.match(capturedUrl, /veo-2\.0-generate-001:predictLongRunning$/);
  assert.equal(capturedBody.parameters.resolution, "1080p");
  assert.equal("generateAudio" in capturedBody.parameters, false);
});

test("FUS-03: POST /v1/fusion/route exposes readiness_state and deterministic fallback_chain", async () => {
  const res = await handleGatewayRequest(
    authedReq("/v1/fusion/route", "POST", { prompt: "Generate a crisp neon poster logo image" }),
    baseEnv()
  );
  assert.equal(res.status, 200);
  const data = await res.json();
  assert.equal(data.target, "IMAGE_LUMINA");
  assert.equal(data.readiness_state, "FREE_ZERO_COST_ACTIVE");
  assert.ok(Array.isArray(data.fallback_chain) && data.fallback_chain.length >= 1);
});
