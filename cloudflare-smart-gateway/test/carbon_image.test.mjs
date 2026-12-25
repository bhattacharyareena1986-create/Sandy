import assert from "node:assert/strict";
import { test } from "node:test";
import { handleGatewayRequest } from "../.test-dist/index.js";
import { clearImageCircuitBreakerForTest } from "../.test-dist/image/jobHandler.js";
import { validateRealVectorSvg } from "../.test-dist/image/qaEvaluator.js";

// Valid 1x1 transparent PNG bytes
const SAMPLE_PNG_B64 =
  "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";

function baseEnv(overrides = {}) {
  return {
    GATEWAY_CLIENT_TOKEN: "test-gateway-token",
    FIREBASE_PROJECT_ID: "sandeep-8cde3",
    AI: {
      async run(model, input) {
        return { model, input, image: SAMPLE_PNG_B64 };
      }
    },
    ...overrides
  };
}

function authedReq(path, method = "GET", body = undefined) {
  const headers = {
    Authorization: "Bearer test-gateway-token"
  };
  if (body !== undefined) {
    headers["Content-Type"] = "application/json";
  }
  return new Request(`https://sandy.example${path}`, {
    method,
    headers,
    body: body !== undefined ? JSON.stringify(body) : undefined
  });
}

test("GET /v1/image/providers reports Tier 0 free active and all optional paid providers unconfigured by default", async () => {
  clearImageCircuitBreakerForTest();
  const res = await handleGatewayRequest(authedReq("/v1/image/providers"), baseEnv());
  assert.equal(res.status, 200);
  const data = await res.json();
  assert.equal(data.engine, "CARBON_FUSION_IMAGE_INTELLIGENCE");
  assert.equal(data.tier_0_free_active, true);
  assert.equal(data.configured_paid_provider_count, 0);
  const cf = data.providers.find((p) => p.provider === "cloudflare_flux");
  assert.equal(cf.configured, true);
  assert.equal(cf.tier, "tier_0_free");
  assert.equal(data.providers.length, 8);
});

test("POST /v1/image/plan compiles spatial scene graph, typography lock, non-Latin flag, and $0 cost for Tier 0", async () => {
  clearImageCircuitBreakerForTest();
  const res = await handleGatewayRequest(
    authedReq("/v1/image/plan", "POST", {
      prompt: 'Festive Durga Puja poster with exact headline "শুভ বিজয়া" glowing diyas',
      thinking_mode: "ULTIMATE_MAXIMUM_VISUAL",
      aspect_ratio: "9:16"
    }),
    baseEnv()
  );
  assert.equal(res.status, 200);
  const data = await res.json();
  assert.equal(data.tier_0_free_available, true);
  assert.equal(data.blueprint.thinking_mode, "ULTIMATE_MAXIMUM_VISUAL");
  assert.equal(data.blueprint.intent, "poster_thumbnail");
  assert.equal(data.blueprint.detected_language, "Bengali");
  assert.equal(data.blueprint.typography.verbatim_preserve, true);
  assert.equal(data.blueprint.typography.blocks[0].exact_text, "শুভ বিজয়া");
  assert.equal(data.blueprint.typography.blocks[0].is_non_latin, true);
  assert.equal(data.blueprint.typography.blocks[0].recommend_android_canvas_overlay, true);
  assert.equal(data.blueprint.ideogram_4_6?.magic_prompt ?? data.blueprint.compiled_prompts.ideogram_4_6.magic_prompt, false);
});

test("POST /v1/image/generate Tier 0 FLUX-1-schnell omits width/height, clamps prompt <= 2000 chars, and returns PNG at $0.00", async () => {
  clearImageCircuitBreakerForTest();
  let capturedInput = null;
  const env = baseEnv({
    AI: {
      async run(model, input) {
        capturedInput = { model, input };
        return { image: SAMPLE_PNG_B64 };
      }
    }
  });

  const longPrompt = "Timber wolf standing in fresh snow under northern lights ".repeat(60);
  const res = await handleGatewayRequest(
    authedReq("/v1/image/generate", "POST", {
      prompt: longPrompt,
      routing_mode: "cf_flux_schnell",
      aspect_ratio: "16:9"
    }),
    env
  );
  assert.equal(res.status, 200);
  const data = await res.json();
  assert.equal(data.provider, "cloudflare_flux");
  assert.equal(data.estimated_cost_usd, 0);
  assert.equal(capturedInput.model, "@cf/black-forest-labs/flux-1-schnell");
  assert.equal(capturedInput.input.width, undefined);
  assert.equal(capturedInput.input.height, undefined);
  assert.ok(typeof capturedInput.input.prompt === "string" && capturedInput.input.prompt.length <= 2000);
  assert.equal(data.artifacts[0].mime_type, "image/png");
});

test("POST /v1/image/generate Tier 0 FLUX-2 Klein builds multipart FormData input without JSON crash", async () => {
  clearImageCircuitBreakerForTest();
  let capturedInput = null;
  const env = baseEnv({
    AI: {
      async run(model, input) {
        capturedInput = { model, input };
        return { image: SAMPLE_PNG_B64 };
      }
    }
  });

  const res = await handleGatewayRequest(
    authedReq("/v1/image/generate", "POST", {
      prompt: "Cyberpunk samurai portrait",
      routing_mode: "cf_flux2_klein",
      aspect_ratio: "1:1"
    }),
    env
  );
  assert.equal(res.status, 200);
  assert.equal(capturedInput.model, "@cf/black-forest-labs/flux-2-klein-4b");
  assert.ok(capturedInput.input.multipart, "Expected FLUX.2 multipart payload");
  assert.ok(String(capturedInput.input.multipart.contentType).includes("multipart/form-data"));
});

test("Zero-Spend Guard blocks paid image APIs with HTTP 402 unless confirmPaidRender=true and cap covers cost", async () => {
  clearImageCircuitBreakerForTest();
  const env = baseEnv({ OPENAI_API_KEY: "sk-openai-secret-12345" });

  // Without confirmPaidRender -> 402
  const blocked = await handleGatewayRequest(
    authedReq("/v1/image/generate", "POST", {
      prompt: "Minimalist glass perfume bottle",
      routing_mode: "gpt_image_2_6"
    }),
    env
  );
  assert.equal(blocked.status, 402);
  const blockedJson = await blocked.json();
  assert.equal(blockedJson.error.type, "billing_guard_required");

  // With confirmPaidRender=true and cap -> sends complexity separate from quality
  let sentBody = null;
  const okRes = await handleGatewayRequest(
    authedReq("/v1/image/generate", "POST", {
      prompt: "Minimalist glass perfume bottle",
      routing_mode: "gpt_image_2_6",
      complexity: "high",
      quality: "xhigh",
      output_format: "webp",
      background: "transparent",
      number_of_images: 2,
      confirmPaidRender: true,
      maxApprovedCostUsd: 1.0
    }),
    env,
    {
      fetchFn: async (_url, init) => {
        sentBody = JSON.parse(String(init.body));
        return new Response(
          JSON.stringify({ data: [{ b64_json: SAMPLE_PNG_B64 }, { b64_json: SAMPLE_PNG_B64 }] }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
    }
  );
  assert.equal(okRes.status, 200);
  assert.equal(sentBody.complexity, "high");
  assert.equal(sentBody.quality, "xhigh");
  assert.equal(sentBody.background, "transparent");
  assert.equal(sentBody.output_format, "webp");
  assert.equal(sentBody.n, 2);
});

test("Nano Banana 3 enforces locations/global, store=false, transparent background, binary mask edit, and layered SVG", async () => {
  clearImageCircuitBreakerForTest();
  const env = baseEnv({ GEMINI_NANO_BANANA_KEY: "nb3-secret-key" });
  let capturedUrl = "";
  let capturedBody = null;

  const res = await handleGatewayRequest(
    authedReq("/v1/image/generate", "POST", {
      prompt: "Vector emblem of a golden falcon",
      routing_mode: "nano_banana_3",
      resolution: "4K",
      output_format: "svg",
      background: "transparent",
      confirmPaidRender: true,
      maxApprovedCostUsd: 1.0
    }),
    env,
    {
      fetchFn: async (url, init) => {
        capturedUrl = String(url);
        capturedBody = JSON.parse(String(init.body));
        return new Response(
          JSON.stringify({
            candidates: [
              {
                content: {
                  parts: [
                    { text: '<svg viewBox="0 0 100 100"><g id="falcon"><path d="M10 10 L90 90 Z"/></g><text>FALCON</text></svg>' },
                    { inlineData: { mimeType: "image/png", data: SAMPLE_PNG_B64 } }
                  ]
                }
              }
            ]
          }),
          { status: 200 }
        );
      }
    }
  );

  assert.equal(res.status, 200);
  assert.ok(capturedUrl.includes("locations/global"));
  assert.equal(capturedBody.store, false);
  assert.equal(capturedBody.generationConfig.imageSize, "4K");
  assert.equal(capturedBody.generationConfig.response_format.background, "transparent");
  assert.equal(capturedBody.generationConfig.response_format.svg_layering, true);

  // Edit endpoint with base_image + mask
  const editRes = await handleGatewayRequest(
    authedReq("/v1/image/edit", "POST", {
      prompt: "Replace jacket with crimson velvet",
      operation: "inpaint",
      provider: "nano_banana_3",
      base_image_base64: SAMPLE_PNG_B64,
      mask_image_base64: SAMPLE_PNG_B64,
      confirmPaidRender: true,
      maxApprovedCostUsd: 0.5
    }),
    env,
    {
      fetchFn: async (_url, init) => {
        const parsed = JSON.parse(String(init.body));
        assert.ok(parsed.base_image?.data);
        assert.ok(parsed.mask?.data);
        return new Response(
          JSON.stringify({ candidates: [{ content: { parts: [{ inlineData: { mimeType: "image/png", data: SAMPLE_PNG_B64 } }] } }] }),
          { status: 200 }
        );
      }
    }
  );
  assert.equal(editRes.status, 200);
});

test("Ideogram 4.6 sets Api-Key header + magic_prompt=false and Recraft validates real SVG vectors while rejecting wrapped raster", async () => {
  clearImageCircuitBreakerForTest();
  const env = baseEnv({
    IDEOGRAM_API_KEY: "ideo-secret-999",
    RECRAFT_API_TOKEN: "recraft-secret-999"
  });

  // Ideogram 4.6 literal text check
  let ideoHeaders = null;
  let ideoPayload = null;
  const ideoRes = await handleGatewayRequest(
    authedReq("/v1/image/generate", "POST", {
      prompt: 'Poster saying "SANDY OS LAUNCH"',
      routing_mode: "ideogram_4_6",
      confirmPaidRender: true,
      maxApprovedCostUsd: 0.5
    }),
    env,
    {
      fetchFn: async (_url, init) => {
        ideoHeaders = init.headers;
        ideoPayload = JSON.parse(String(init.body));
        return new Response(JSON.stringify({ data: [{ b64_json: SAMPLE_PNG_B64 }] }), { status: 200 });
      }
    }
  );
  assert.equal(ideoRes.status, 200);
  assert.equal(ideoHeaders["Api-Key"], "ideo-secret-999");
  assert.equal(ideoPayload.magic_prompt, false);

  // Recraft wrapped-raster fake SVG rejection check
  const wrappedFake = validateRealVectorSvg('<svg><image href="data:image/png;base64,AAAA"/></svg>');
  assert.equal(wrappedFake.valid, false);
  const realVec = validateRealVectorSvg('<svg viewBox="0 0 64 64"><g><path d="M0 0 L64 64"/></g></svg>');
  assert.equal(realVec.valid, true);

  // Recraft rejection via API when wrapped raster returned
  const recraftFail = await handleGatewayRequest(
    authedReq("/v1/image/generate", "POST", {
      prompt: "Flat tech cube vector logo",
      routing_mode: "recraft_v4_1",
      output_format: "svg",
      confirmPaidRender: true,
      maxApprovedCostUsd: 0.5
    }),
    env,
    {
      fetchFn: async () =>
        new Response(
          JSON.stringify({
            data: [{ svg: '<svg><image href="data:image/png;base64,AAAA"/></svg>' }]
          }),
          { status: 200 }
        )
    }
  );
  assert.equal(recraftFail.status, 502);
  const failBody = await recraftFail.json();
  assert.ok(!JSON.stringify(failBody).includes("recraft-secret-999"), "Must NEVER leak RECRAFT_API_TOKEN");

  // Upstream invalid-key 401 failure scrubs secret cleanly
  const leakedErrRes = await handleGatewayRequest(
    authedReq("/v1/image/generate", "POST", {
      prompt: "Abstract wave",
      routing_mode: "ideogram_4_6",
      confirmPaidRender: true,
      maxApprovedCostUsd: 0.5
    }),
    env,
    {
      fetchFn: async () =>
        new Response("Invalid key ideo-secret-999 rejected", { status: 401 })
    }
  );
  assert.equal(leakedErrRes.status, 502);
  const leakedJson = await leakedErrRes.json();
  assert.ok(!leakedJson.error.message.includes("ideo-secret-999"), "Must redact leaked upstream key");
});

test("POST /v1/image/evaluate verifies valid PNG binary & flags non-Latin Canvas fallback cleanly", async () => {
  const res = await handleGatewayRequest(
    authedReq("/v1/image/evaluate", "POST", {
      original_prompt: 'Poster saying "শুভ নববর্ষ"',
      exact_text: "শুভ নববর্ষ",
      image_base64: SAMPLE_PNG_B64,
      expect_transparent: false
    }),
    baseEnv()
  );
  assert.equal(res.status, 200);
  const report = await res.json();
  assert.equal(report.binary_valid, true);
  assert.equal(report.mime_type, "image/png");
  assert.equal(report.non_latin_text_detected, true);
  assert.equal(report.recommend_android_canvas_overlay, true);
});

test("Partner model error or empty bytes falls back to flux-1-schnell with fallback_model_used metadata", async () => {
  clearImageCircuitBreakerForTest();
  const calledModels = [];
  const env = baseEnv({
    AI: {
      async run(model) {
        calledModels.push(model);
        if (model === "@cf/black-forest-labs/flux-2-dev") {
          throw new Error("429 Neurons daily allocation exceeded");
        }
        return { image: SAMPLE_PNG_B64 };
      }
    }
  });

  const res = await handleGatewayRequest(
    authedReq("/v1/image/generate", "POST", {
      prompt: "Editorial portrait of an astronaut",
      routing_mode: "cf_flux2_dev",
      aspect_ratio: "1:1"
    }),
    env
  );
  assert.equal(res.status, 200);
  const data = await res.json();
  assert.deepEqual(calledModels, [
    "@cf/black-forest-labs/flux-2-dev",
    "@cf/black-forest-labs/flux-1-schnell"
  ]);
  assert.equal(data.model_id, "@cf/black-forest-labs/flux-1-schnell");
  assert.equal(data.request_metadata.fallback_model_used, "@cf/black-forest-labs/flux-1-schnell");
});

test("POST /v1/image/generate auto/super_mix_parallel runs Dual-Lane parallel Super-Mix and returns primary + variants[]", async () => {
  clearImageCircuitBreakerForTest();
  const calledModels = [];
  const env = baseEnv({
    AI: {
      async run(model) {
        calledModels.push(model);
        return { image: SAMPLE_PNG_B64 };
      }
    }
  });

  const photoRes = await handleGatewayRequest(
    authedReq("/v1/image/generate", "POST", {
      prompt: "Golden hour mountain lake reflection 35mm photo",
      routing_mode: "auto",
      aspect_ratio: "16:9"
    }),
    env
  );
  assert.equal(photoRes.status, 200);
  const photoJson = await photoRes.json();
  assert.equal(photoJson.mode, "SUPER_MIX_DUAL_LANE");
  assert.ok(calledModels.includes("@cf/black-forest-labs/flux-2-klein-4b"));
  assert.ok(calledModels.includes("@cf/black-forest-labs/flux-2-dev"));
  assert.equal(photoJson.model_id, "@cf/black-forest-labs/flux-2-dev");
  assert.equal(photoJson.variants.length, 2);

  calledModels.length = 0;
  const animeRes = await handleGatewayRequest(
    authedReq("/v1/image/generate", "POST", {
      prompt: "Neon cyberpunk anime poster with bold typography",
      routing_mode: "super_mix_parallel",
      aspect_ratio: "9:16"
    }),
    env
  );
  assert.equal(animeRes.status, 200);
  const animeJson = await animeRes.json();
  assert.ok(calledModels.includes("@cf/leonardo/lucid-origin"));
  assert.equal(animeJson.model_id, "@cf/leonardo/lucid-origin");
  assert.equal(animeJson.variants.length, 2);
});

test("POST /v1/images/multi clamps flux-1-schnell prompt <= 2000 and emits primary_artifact + variants[]", async () => {
  clearImageCircuitBreakerForTest();
  let schnellInput = null;
  const env = baseEnv({
    AI: {
      async run(model, input) {
        if (model.includes("flux-1-schnell")) {
          schnellInput = input;
        }
        return { image: SAMPLE_PNG_B64 };
      }
    }
  });

  const res = await handleGatewayRequest(
    authedReq("/v1/images/multi", "POST", {
      prompt: "Futuristic glass conservatory with glowing orchids ".repeat(60),
      models: [
        "@cf/black-forest-labs/flux-2-dev",
        "@cf/black-forest-labs/flux-1-schnell"
      ]
    }),
    env
  );
  assert.equal(res.status, 200);
  const json = await res.json();
  assert.equal(json.primary_model, "@cf/black-forest-labs/flux-2-dev");
  assert.ok(json.primary_artifact?.b64_json);
  assert.equal(json.variants.length, 2);
  assert.equal(schnellInput.width, undefined);
  assert.equal(schnellInput.height, undefined);
  assert.ok(schnellInput.prompt.length <= 2000);
});
