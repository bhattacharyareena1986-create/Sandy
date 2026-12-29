import assert from "node:assert/strict";
import { describe, it } from "node:test";
import { handleGatewayRequest, clearVerifyProbeCacheForTest } from "../.test-dist/index.js";
import { KeyCooldownStore, parseRetryAfterMs, handleChatCompletionsWithFailover } from "../.test-dist/failover.js";
import { SERVER_BRAND_NAME, SERVER_SERVICE_NAME, SERVER_VERSION } from "../.test-dist/providers.js";
import { checkEdgeRateLimit } from "../.test-dist/security.js";
import { VOICE_LIBRARY_CATALOG, sanitizeSpeechText, detectLanguageCode } from "../.test-dist/audio/ttsRouter.js";

describe("Apex AI v2.0.0 branding, warm-up & key pool", () => {
  it("exposes Apex AI branding on GET and HEAD /v1/health with zero secret leakage", async () => {
    const env = {
      GATEWAY_CLIENT_TOKEN: "tok-apex-123",
      GROQ_API_KEYS: "gsk_super_secret_1,gsk_super_secret_2",
      GEMINI_API_KEYS: "AIza_super_secret_gem"
    };

    const headRes = await handleGatewayRequest(
      new Request("https://gw.test/v1/health", { method: "HEAD" }),
      env
    );
    assert.equal(headRes.status, 200);
    assert.equal(headRes.headers.get("X-Server-Brand"), SERVER_BRAND_NAME);
    assert.equal(headRes.headers.get("X-Server-Version"), SERVER_VERSION);

    const getRes = await handleGatewayRequest(
      new Request("https://gw.test/v1/health", { method: "GET" }),
      env
    );
    assert.equal(getRes.status, 200);
    const bodyText = await getRes.text();
    assert.equal(bodyText.includes("gsk_super_secret"), false);
    assert.equal(bodyText.includes("AIza_super_secret"), false);
    const json = JSON.parse(bodyText);
    assert.equal(json.brand_name, "Apex AI");
    assert.equal(json.service, SERVER_SERVICE_NAME);
    assert.equal(json.version, "2.0.0");
    assert.equal(json.active_provider_count, 2);
  });

  it("returns zero-secret key pool telemetry on GET /v1/keys/pool", async () => {
    const env = {
      GATEWAY_CLIENT_TOKEN: "tok-apex-pool",
      GROQ_API_KEYS: "gsk_secret_one,gsk_secret_two",
      GOOGLE_TTS_API_KEY: "AIza_tts_secret"
    };
    const res = await handleGatewayRequest(
      new Request("https://gw.test/v1/keys/pool?provider=groq", {
        method: "GET",
        headers: { Authorization: "Bearer tok-apex-pool" }
      }),
      env
    );
    assert.equal(res.status, 200);
    const raw = await res.text();
    assert.equal(raw.includes("gsk_secret"), false);
    assert.equal(raw.includes("AIza_tts_secret"), false);
    const json = JSON.parse(raw);
    assert.equal(json.brand_name, "Apex AI");
    assert.equal(json.providers.length, 1);
    assert.equal(json.providers[0].provider, "groq");
    assert.equal(json.providers[0].total_keys, 2);
    assert.equal(json.providers[0].healthy_keys, 2);
    assert.equal(json.providers[0].health_score > 0, true);
  });

  it("caches fast/live verification probes for 60s and triggers SWR when near expiry", async () => {
    clearVerifyProbeCacheForTest();
    let probeCalls = 0;
    let fakeNow = 1_700_000_000_000;
    const waitUntilPromises = [];
    const env = {
      GATEWAY_CLIENT_TOKEN: "tok-apex-verify",
      GROQ_API_KEYS: "gsk_probe_key"
    };
    const fakeFetch = async () => {
      probeCalls += 1;
      return new Response(JSON.stringify({ data: [] }), { status: 200 });
    };

    const res1 = await handleGatewayRequest(
      new Request("https://gw.test/v1/auth/verify?mode=live", {
        method: "POST",
        headers: { Authorization: "Bearer tok-apex-verify" }
      }),
      env,
      {
        fetchFn: fakeFetch,
        nowFn: () => fakeNow,
        executionCtx: { waitUntil: (p) => waitUntilPromises.push(p) }
      }
    );
    assert.equal(res1.status, 200);
    assert.equal(res1.headers.get("X-Gateway-Cache-Status"), "MISS");
    const j1 = await res1.json();
    assert.equal(j1.brand_name, "Apex AI");
    assert.equal(probeCalls, 1);

    // Within 60s (> 30s remaining): pure cache HIT
    fakeNow += 10_000;
    const res2 = await handleGatewayRequest(
      new Request("https://gw.test/v1/auth/verify?mode=live", {
        method: "POST",
        headers: { Authorization: "Bearer tok-apex-verify" }
      }),
      env,
      {
        fetchFn: fakeFetch,
        nowFn: () => fakeNow,
        executionCtx: { waitUntil: (p) => waitUntilPromises.push(p) }
      }
    );
    assert.equal(res2.status, 200);
    assert.equal(res2.headers.get("X-Gateway-Cache-Status"), "HIT");
    assert.equal(probeCalls, 1);

    // Past half TTL (< 30s remaining): SWR serves cached + queues refresh
    fakeNow += 30_000;
    const res3 = await handleGatewayRequest(
      new Request("https://gw.test/v1/auth/verify?mode=live", {
        method: "POST",
        headers: { Authorization: "Bearer tok-apex-verify" }
      }),
      env,
      {
        fetchFn: fakeFetch,
        nowFn: () => fakeNow,
        executionCtx: { waitUntil: (p) => waitUntilPromises.push(p) }
      }
    );
    assert.equal(res3.status, 200);
    assert.equal(res3.headers.get("X-Gateway-Cache-Status"), "SWR");
    await Promise.all(waitUntilPromises);
    assert.equal(probeCalls, 2);
  });
});

describe("Apex AI v2.0.0 EWMA cooldown, Retry-After, rate limiter & Workers AI fallback", () => {
  it("clamps Retry-After 429 cooldowns to 30s..90s and ranks keys by EWMA latency", () => {
    assert.equal(parseRetryAfterMs("5", 60_000), 30_000);
    assert.equal(parseRetryAfterMs("45", 60_000), 45_000);
    assert.equal(parseRetryAfterMs("999", 60_000), 90_000);

    const store = new KeyCooldownStore();
    store.recordLatency("groq", 0, 900);
    store.recordLatency("groq", 1, 180);
    assert.equal(store.getEwmaLatency("groq", 0), 900);
    assert.equal(store.getEwmaLatency("groq", 1), 180);
    const ordered = store.orderKeyIndices("groq", 2, 1000);
    assert.equal(ordered[0], 1);

    store.markCooldown("groq", 1, 429, 1000, "10");
    assert.equal(store.isCoolingDown("groq", 1, 29_000), true);
    assert.equal(store.isCoolingDown("groq", 1, 32_000), false);
    const summary = store.getKeyHealthSummary("groq", 2, 20_000);
    assert.equal(summary.healthy_keys, 1);
    assert.equal(summary.cooling_down_keys, 1);
  });

  it("enforces optional RATE_LIMITER binding and returns UPSTREAM_RATE_LIMITED", async () => {
    assert.equal(await checkEdgeRateLimit(undefined, "uid-1"), true);
    assert.equal(await checkEdgeRateLimit({ limit: async () => ({ success: false }) }, "uid-1"), false);

    const res = await handleGatewayRequest(
      new Request("https://gw.test/v1/keys/pool", {
        method: "GET",
        headers: { Authorization: "Bearer tok-rl" }
      }),
      {
        GATEWAY_CLIENT_TOKEN: "tok-rl",
        RATE_LIMITER: { limit: async () => ({ success: false }) }
      }
    );
    assert.equal(res.status, 429);
    const json = await res.json();
    assert.equal(json.error.code, "UPSTREAM_RATE_LIMITED");
  });

  it("falls back to Workers AI Llama when no upstream keys are configured (non-strict)", async () => {
    const res = await handleChatCompletionsWithFailover(
      {
        model: "auto",
        messages: [{ role: "user", content: "Ping" }],
        stream: false
      },
      {
        AI: {
          run: async () => ({ response: "Workers AI fallback reply" })
        }
      }
    );
    assert.equal(res.status, 200);
    assert.equal(res.headers.get("X-Actual-Provider"), "cloudflare_workers_ai");
    const json = await res.json();
    assert.equal(json.choices[0].message.content, "Workers AI fallback reply");
  });
});

describe("Apex AI v2.0.0 multi-voice TTS catalog & routes", () => {
  it("exposes 12 personas on GET /v1/voices and detects BN/HI/EN speech language", async () => {
    assert.equal(VOICE_LIBRARY_CATALOG.length >= 10, true);
    assert.equal(detectLanguageCode("নমস্কার কেমন আছো"), "bn-IN");
    assert.equal(detectLanguageCode("नमस्ते कैसे हो"), "hi-IN");
    assert.equal(detectLanguageCode("Hello world"), "en-IN");
    assert.equal(sanitizeSpeechText("**Bold** `code`"), "Bold code");

    const res = await handleGatewayRequest(
      new Request("https://gw.test/v1/voices", {
        method: "GET",
        headers: { Authorization: "Bearer tok-voices" }
      }),
      { GATEWAY_CLIENT_TOKEN: "tok-voices" }
    );
    assert.equal(res.status, 200);
    const json = await res.json();
    assert.equal(json.brand_name, "Apex AI");
    assert.equal(json.voices.length, 12);
    assert.equal(json.voices.some((v) => v.voice_id === "aria"), true);
  });

  it("serves WAV PCM16 fallback via Workers AI MeloTTS on POST /v1/audio/speech", async () => {
    const res = await handleGatewayRequest(
      new Request("https://gw.test/v1/audio/speech", {
        method: "POST",
        headers: {
          Authorization: "Bearer tok-tts",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          input: "Apex AI voice check",
          voice_id: "vikram",
          format: "mp3"
        })
      }),
      {
        GATEWAY_CLIENT_TOKEN: "tok-tts",
        AI: {
          run: async () => ({ audio: Buffer.from("ID3fakeaudio").toString("base64") })
        }
      }
    );
    assert.equal(res.status, 200);
    const json = await res.json();
    assert.equal(json.voice_id, "vikram");
    assert.equal(typeof json.audio_b64, "string");
    assert.equal(json.audio_b64.length > 0, true);
  });
});
