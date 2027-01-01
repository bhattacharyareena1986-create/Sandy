import assert from "node:assert/strict";
import { test } from "node:test";
import { handleGatewayRequest } from "../.test-dist/index.js";
import { clearImageCircuitBreakerForTest } from "../.test-dist/image/jobHandler.js";
import { clearQuotaTrackerForTest } from "../.test-dist/quota.js";
import { checkEdgeRateLimit, clearFallbackRateLimitForTest } from "../.test-dist/security.js";

const SAMPLE_PNG_B64 =
  "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";
const SAMPLE_WAV_B64 = "UklGRiQAAABXQVZFZm10IBAAAAABAAEAQB8AAEAfAAABAAgAZGF0YQAAAAA=";

function baseEnv(overrides = {}) {
  return {
    GATEWAY_CLIENT_TOKEN: "test-gateway-token",
    FIREBASE_PROJECT_ID: "sandeep-8cde3",
    AI: {
      async run(model, _input) {
        if (String(model).includes("indictrans2")) {
          return { translated_text: "Glowing Durga Puja poster at night with lotus lanterns" };
        }
        if (String(model).includes("embeddinggemma")) {
          const vec = Array.from({ length: 768 }, (_, i) => ((i % 7) + 1) * 0.1);
          return { data: [vec] };
        }
        if (String(model).includes("moondream")) {
          return {
            response: JSON.stringify({
              subject_clarity: 92,
              anatomy_accuracy: 91,
              typography_accuracy: 89,
              composition_lighting: 93,
              style_consistency: 94,
              defects: [],
              detected_objects: [{ label: "portrait subject", box: [0.15, 0.1, 0.85, 0.9] }],
              surgical_correction_prompt: null,
              summary: "Crisp lighting and cohesive composition verified by Moondream 3.1."
            })
          };
        }
        if (String(model).includes("aura-2")) {
          return "T2dnUwACAAAAAAAAAAA=";
        }
        if (String(model).includes("whisper")) {
          return {
            text: "Hello Sandy studio",
            segments: [
              {
                text: "Hello Sandy studio",
                start: 0.0,
                end: 1.5,
                words: [
                  { word: "Hello", start: 0.0, end: 0.4 },
                  { word: "Sandy", start: 0.45, end: 0.95 },
                  { word: "studio", start: 1.0, end: 1.5 }
                ]
              }
            ]
          };
        }
        return { image: SAMPLE_PNG_B64 };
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

test("IMG-01 + SYS-01: thinking_level=high routes FLUX.2 Klein 9B first, updates daily Neuron quota, and exposes X-Neuron-* headers", async () => {
  clearImageCircuitBreakerForTest();
  clearQuotaTrackerForTest();
  const calls = [];
  const env = baseEnv({
    AI: {
      async run(model, _input) {
        calls.push(model);
        return { image: SAMPLE_PNG_B64 };
      }
    }
  });

  const res = await handleGatewayRequest(
    authedReq("/v1/image/generate", "POST", {
      prompt: "Editorial portrait in studio neon light",
      thinking_level: "high",
      aspect_ratio: "1:1"
    }),
    env
  );
  assert.equal(res.status, 200);
  const data = await res.json();
  assert.equal(data.model_id, "@cf/black-forest-labs/flux-2-klein-9b");
  assert.equal(calls[0], "@cf/black-forest-labs/flux-2-klein-9b");
  assert.ok(Number(res.headers.get("X-Neuron-Used")) > 0);
  assert.equal(res.headers.get("X-Neuron-Daily-Limit"), "10000");

  const quotaRes = await handleGatewayRequest(authedReq("/v1/quota"), env);
  assert.equal(quotaRes.status, 200);
  const quotaData = await quotaRes.json();
  assert.ok(quotaData.used_neurons > 0);
  assert.equal(quotaData.daily_limit, 10000);
  assert.ok(quotaData.remaining_neurons < 10000);
});

test("IMG-02: /v1/image/edit routes mask edits to @cf/lykon/dreamshaper-8-lcm and maskless edits to flux-2-klein-9b", async () => {
  clearImageCircuitBreakerForTest();
  clearQuotaTrackerForTest();
  const modelCalls = [];
  const env = baseEnv({
    AI: {
      async run(model, input) {
        modelCalls.push({ model, input });
        return { image: SAMPLE_PNG_B64 };
      }
    }
  });

  // 1. Masked brush inpaint -> DreamShaper 8 LCM
  const resInpaint = await handleGatewayRequest(
    authedReq("/v1/image/edit", "POST", {
      prompt: "Replace jacket with crimson royal sherwani",
      operation: "inpaint",
      base_image_base64: SAMPLE_PNG_B64,
      mask_grayscale: [0, 0, 255, 255],
      strength: 0.82,
      negative_prompt: "blurry, watermark"
    }),
    env
  );
  assert.equal(resInpaint.status, 200);
  const d1 = await resInpaint.json();
  assert.equal(d1.model_id, "@cf/lykon/dreamshaper-8-lcm");
  assert.equal(modelCalls[0].model, "@cf/lykon/dreamshaper-8-lcm");
  assert.deepEqual(modelCalls[0].input.mask, [0, 0, 255, 255]);
  assert.equal(modelCalls[0].input.negative_prompt, "blurry, watermark");

  // 2. Maskless image edit -> FLUX.2 Klein 9B (never passes negative_prompt)
  const resMaskless = await handleGatewayRequest(
    authedReq("/v1/image/edit", "POST", {
      prompt: "Change lighting to golden sunset rim light",
      operation: "edit",
      base_image_base64: SAMPLE_PNG_B64,
      negative_prompt: "should_not_pass_to_flux2"
    }),
    env
  );
  assert.equal(resMaskless.status, 200);
  const d2 = await resMaskless.json();
  assert.equal(d2.model_id, "@cf/black-forest-labs/flux-2-klein-9b");
  assert.equal(modelCalls[1].model, "@cf/black-forest-labs/flux-2-klein-9b");
  assert.equal(modelCalls[1].input.negative_prompt, undefined);
});

test("IMG-03: /v1/image/evaluate queries @cf/moondream/moondream3.1-9B-A2B and returns detected_objects + Vision QA scores", async () => {
  const res = await handleGatewayRequest(
    authedReq("/v1/image/evaluate", "POST", {
      original_prompt: "Studio portrait in warm amber rim light",
      image_base64: SAMPLE_PNG_B64
    }),
    baseEnv()
  );
  assert.equal(res.status, 200);
  const report = await res.json();
  assert.equal(report.auditor_mode, "LIVE_MULTIMODAL_VISION");
  assert.ok(report.overall_score >= 88);
  assert.equal(report.detected_objects[0].label, "portrait subject");
});

test("IMG-04 + IMG-11 + IMG-12 + IMG-13: IndicTrans2 translates Bengali while preserving quoted text + brand colors + structured builder + Lucid negative_prompt", async () => {
  let lucidPayload = null;
  const env = baseEnv({
    AI: {
      async run(model, input) {
        if (String(model).includes("indictrans2")) {
          return { translated_text: "Durga Puja night poster glowing lamps" };
        }
        lucidPayload = { model, input };
        return { image: SAMPLE_PNG_B64 };
      }
    }
  });

  const trRes = await handleGatewayRequest(
    authedReq("/v1/image/translate", "POST", {
      prompt: 'রাতের দুর্গাপূজা পোস্টার "শুভ বিজয়া" লেখা সহ'
    }),
    env
  );
  assert.equal(trRes.status, 200);
  const trJson = await trRes.json();
  assert.equal(trJson.was_translated, true);
  assert.equal(trJson.source_language, "Bengali");
  assert.deepEqual(trJson.preserved_exact_texts, ["শুভ বিজয়া"]);

  const planRes = await handleGatewayRequest(
    authedReq("/v1/image/plan", "POST", {
      prompt: 'রাতের দুর্গাপূজা পোস্টার "শুভ বিজয়া" লেখা সহ',
      brand_hex_colors: ["#FF5500", "#1A1B2E", "invalid-hex", "#00E5FF"],
      structured_prompt: {
        subject: "Traditional pandal facade",
        lighting: "Warm festive brass diyas",
        lens: "50mm f/1.4",
        mood: "Sacred celebration"
      }
    }),
    env
  );
  assert.equal(planRes.status, 200);
  const planJson = await planRes.json();
  assert.ok(planJson.blueprint.master_prompt_en.includes("Durga Puja night poster"));
  assert.ok(planJson.blueprint.compiled_prompts.cloudflare_flux.includes("#FF5500, #1A1B2E, #00E5FF"));
  assert.ok(planJson.blueprint.compiled_prompts.cloudflare_flux.includes("50mm f/1.4"));

  // Negative prompt passed to Lucid Origin ONLY, never FLUX.2
  const lucidRes = await handleGatewayRequest(
    authedReq("/v1/image/generate", "POST", {
      prompt: "Festival artwork",
      routing_mode: "cf_lucid_origin",
      negative_prompt: "extra fingers, watermark"
    }),
    env
  );
  assert.equal(lucidRes.status, 200);
  assert.equal(lucidPayload.model, "@cf/leonardo/lucid-origin");
  assert.equal(lucidPayload.input.negative_prompt, "extra fingers, watermark");
});

test("IMG-05 + IMG-14: /v1/image/embed returns 768-dim L2-normalized vector and /v1/images/generate accepts up to 10 refs", async () => {
  const embRes = await handleGatewayRequest(
    authedReq("/v1/image/embed", "POST", {
      text: "Cyberpunk samurai wolf under purple moon"
    }),
    baseEnv()
  );
  assert.equal(embRes.status, 200);
  const embJson = await embRes.json();
  assert.equal(embJson.dimensions, 768);
  assert.equal(embJson.embedding.length, 768);
  const norm = Math.sqrt(embJson.embedding.reduce((acc, v) => acc + v * v, 0));
  assert.ok(Math.abs(norm - 1.0) < 0.01);

  let formFieldCount = 0;
  const env = baseEnv({
    AI: {
      async run(_model, input) {
        if (input?.multipart?.body) {
          formFieldCount += 1;
        }
        return { image: SAMPLE_PNG_B64 };
      }
    }
  });
  const refs10 = Array.from({ length: 10 }, () => SAMPLE_PNG_B64);
  const genRes = await handleGatewayRequest(
    authedReq("/v1/images/generate", "POST", {
      prompt: "Blend 10 reference frames",
      model: "@cf/black-forest-labs/flux-2-klein-4b",
      input_images: refs10
    }),
    env
  );
  assert.equal(genRes.status, 200);
  assert.equal(formFieldCount, 1);
});

test("VID-02 + VID-03 + VID-04: Aura-2 TTS, /v1/audio/sfx offline PCM fallback, and Whisper word-level karaoke alignment", async () => {
  const env = baseEnv();

  const ttsRes = await handleGatewayRequest(
    authedReq("/v1/audio/speech", "POST", {
      input: "Welcome to Chronos Apex Studio",
      voice_id: "aria",
      language: "en-US"
    }),
    env
  );
  assert.equal(ttsRes.status, 200);
  const ttsData = await ttsRes.json();
  assert.equal(ttsData.tts_provider, "cloudflare_deepgram_aura2");
  assert.ok(ttsData.backend_model.includes("@cf/deepgram/aura-2-en"));

  const alignRes = await handleGatewayRequest(
    authedReq("/v1/audio/align", "POST", {
      audio_b64: SAMPLE_WAV_B64,
      language: "en"
    }),
    env
  );
  assert.equal(alignRes.status, 200);
  const alignData = await alignRes.json();
  assert.equal(alignData.model_used, "@cf/openai/whisper-large-v3-turbo");
  assert.equal(alignData.word_count, 3);
  assert.equal(alignData.words[1].word, "Sandy");
  assert.equal(alignData.words[1].start_ms, 450);

  const sfxRes = await handleGatewayRequest(
    authedReq("/v1/audio/sfx", "POST", {
      mode: "foley",
      prompt: "Heavy rain and thunder on city roof",
      duration_sec: 8
    }),
    env
  );
  assert.equal(sfxRes.status, 200);
  const sfxData = await sfxRes.json();
  assert.equal(sfxData.source, "offline_pcm_dsp_fallback");
  assert.equal(sfxData.use_android_pcm_synthesizer, true);
});

test("SYS-01: bounded fallback rate limiter blocks 61st request and /v1/quota exposes fallback_rate_limiter_active", async () => {
  clearFallbackRateLimitForTest();
  clearQuotaTrackerForTest();
  try {
    const env = baseEnv();
    const quotaRes = await handleGatewayRequest(authedReq("/v1/quota", "GET"), env);
    assert.equal(quotaRes.status, 200);
    const quotaData = await quotaRes.json();
    assert.equal(quotaData.rate_limiter_bound, false);
    assert.equal(quotaData.fallback_rate_limiter_active, true);

    const uid = "test-uid-rl-fallback";
    for (let i = 0; i < 60; i++) {
      const allowed = await checkEdgeRateLimit(undefined, uid);
      assert.equal(allowed, true, `Request ${i + 1} should be allowed`);
    }
    const blocked = await checkEdgeRateLimit(undefined, uid);
    assert.equal(blocked, false, "61st request in 60s window must be blocked");

    // Different uid remains unaffected in its own bucket.
    const otherUidAllowed = await checkEdgeRateLimit(undefined, "test-uid-other");
    assert.equal(otherUidAllowed, true);
  } finally {
    clearFallbackRateLimitForTest();
  }
});

