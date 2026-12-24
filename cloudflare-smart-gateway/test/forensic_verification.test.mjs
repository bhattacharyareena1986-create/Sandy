import assert from "node:assert/strict";
import { describe, it } from "node:test";
import { handleGatewayRequest } from "../.test-dist/index.js";
import { JwksCache, GOOGLE_SECURETOKEN_JWKS_URL } from "../.test-dist/verificationPipeline.js";
import { sharedCooldownStore } from "../.test-dist/failover.js";

function toBase64Url(input) {
  const bytes = typeof input === "string" ? new TextEncoder().encode(input) : new Uint8Array(input);
  let binary = "";
  for (const b of bytes) binary += String.fromCharCode(b);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

async function createTestRsaSigner(kid = "forensic-kid-1") {
  const keyPair = await crypto.subtle.generateKey(
    {
      name: "RSASSA-PKCS1-v1_5",
      modulusLength: 2048,
      publicExponent: new Uint8Array([1, 0, 1]),
      hash: "SHA-256"
    },
    true,
    ["sign", "verify"]
  );
  const publicJwk = await crypto.subtle.exportKey("jwk", keyPair.publicKey);
  const jwksBody = { keys: [{ ...publicJwk, kid, alg: "RS256", use: "sig" }] };

  async function signJwt(claims, tamperSignature = false) {
    const header = toBase64Url(JSON.stringify({ alg: "RS256", typ: "JWT", kid }));
    const payload = toBase64Url(JSON.stringify(claims));
    const data = new TextEncoder().encode(`${header}.${payload}`);
    const sig = new Uint8Array(await crypto.subtle.sign("RSASSA-PKCS1-v1_5", keyPair.privateKey, data));
    if (tamperSignature) sig[sig.length - 1] ^= 0xff;
    return `${header}.${payload}.${toBase64Url(sig)}`;
  }

  return { jwksBody, signJwt };
}

function makeMockFetch({ jwksBody, onRequest }) {
  return async (url, init) => {
    const urlStr = String(url);
    if (urlStr === GOOGLE_SECURETOKEN_JWKS_URL) {
      return new Response(JSON.stringify(jwksBody), {
        status: 200,
        headers: { "Content-Type": "application/json", "Cache-Control": "public, max-age=3600" }
      });
    }
    return onRequest(urlStr, init);
  };
}

describe("Forensic W1-W8 Anti-Fake & Full-Power Verification Suite", () => {
  const NOW_MS = 1_760_000_000_000;
  const NOW_SEC = Math.floor(NOW_MS / 1000);
  const PROJECT_ID = "gen-lang-client-0569040484";

  it("W1: valid Master Key + X-Verify-Nonce passes on /v1/auth/verify and /v1/verify alias with live probe", async () => {
    const env = {
      GATEWAY_CLIENT_TOKEN: "owner-master-test-tok",
      GEMINI_API_KEYS: "AIzaTestKeyOnePlaceholder"
    };
    const nonce = "nonce-w1-abc12345";
    const mockFetch = makeMockFetch({
      jwksBody: { keys: [] },
      onRequest: async (url) => {
        if (url.includes("/models")) {
          return new Response(JSON.stringify({ data: [{ id: "gemini-2.5-pro" }] }), { status: 200 });
        }
        return new Response("unexpected", { status: 500 });
      }
    });

    for (const endpoint of ["/v1/auth/verify?live_probe=true", "/v1/verify?live_probe=true"]) {
      const resp = await handleGatewayRequest(
        new Request(`https://gw.example${endpoint}`, {
          method: "POST",
          headers: {
            Authorization: "Bearer owner-master-test-tok",
            "X-Verify-Nonce": nonce,
            "Content-Type": "application/json"
          },
          body: JSON.stringify({ live_probe: true })
        }),
        env,
        { fetchFn: mockFetch, nowFn: () => NOW_MS, jwksCache: new JwksCache() }
      );
      assert.equal(resp.status, 200, `${endpoint} should return 200 when canary succeeds`);
      assert.equal(resp.headers.get("X-Gateway-Verified"), "true");
      assert.equal(resp.headers.get("X-Verify-Nonce-Echo"), nonce);
      const json = await resp.json();
      assert.equal(json.verified, true);
      assert.equal(json.stages_passed, 5);
      assert.equal(json.server_nonce_echo, nonce);
      assert.equal(json.unlimited_free_access, true);
      assert.equal(json.live_probe[0].ok, true);
    }
  });

  it("W2: missing token, wrong Master Key, expired/wrong-aud/wrong-iss/tampered JWT return 401 (never 200)", async () => {
    const signer = await createTestRsaSigner();
    const env = {
      GATEWAY_CLIENT_TOKEN: "owner-master-test-tok",
      FIREBASE_PROJECT_ID: PROJECT_ID,
      GEMINI_API_KEYS: "AIzaTestKeyOnePlaceholder"
    };
    const mockFetch = makeMockFetch({
      jwksBody: signer.jwksBody,
      onRequest: async () => new Response("{}", { status: 200 })
    });

    const baseClaims = {
      aud: PROJECT_ID,
      iss: `https://securetoken.google.com/${PROJECT_ID}`,
      exp: NOW_SEC + 3600,
      iat: NOW_SEC - 10,
      auth_time: NOW_SEC - 10,
      sub: "user-w2"
    };

    const cases = [
      { label: "missing bearer", auth: null },
      { label: "wrong master key", auth: "Bearer wrong-tok" },
      { label: "expired jwt", auth: `Bearer ${await signer.signJwt({ ...baseClaims, exp: NOW_SEC - 5 })}` },
      { label: "wrong aud jwt", auth: `Bearer ${await signer.signJwt({ ...baseClaims, aud: "wrong-proj" })}` },
      { label: "wrong iss jwt", auth: `Bearer ${await signer.signJwt({ ...baseClaims, iss: "https://evil.example" })}` },
      { label: "tampered sig jwt", auth: `Bearer ${await signer.signJwt(baseClaims, true)}` }
    ];

    for (const c of cases) {
      const headers = new Headers();
      if (c.auth) headers.set("Authorization", c.auth);
      const resp = await handleGatewayRequest(
        new Request("https://gw.example/v1/verify", { method: "GET", headers }),
        env,
        { fetchFn: mockFetch, nowFn: () => NOW_MS, jwksCache: new JwksCache() }
      );
      assert.equal(resp.status === 401 || resp.status === 403, true, `${c.label} returned ${resp.status}`);
      const json = await resp.json();
      assert.equal(json.verified, false, `${c.label} must not return verified=true`);
    }
  });

  it("W3: real RSA-2048 Firebase JWT passes RS256 verification and returns uid_hash", async () => {
    const signer = await createTestRsaSigner("kid-w3");
    const env = {
      FIREBASE_PROJECT_ID: PROJECT_ID,
      GROQ_API_KEYS: "gsk_test_w3_key_123456"
    };
    const jwt = await signer.signJwt({
      aud: PROJECT_ID,
      iss: `https://securetoken.google.com/${PROJECT_ID}`,
      exp: NOW_SEC + 3600,
      iat: NOW_SEC - 10,
      auth_time: NOW_SEC - 10,
      sub: "firebase-uid-w3",
      email: "user@example.com"
    });
    const mockFetch = makeMockFetch({
      jwksBody: signer.jwksBody,
      onRequest: async () => new Response("{}", { status: 200 })
    });

    const resp = await handleGatewayRequest(
      new Request("https://gw.example/v1/auth/verify?live_probe=true", {
        method: "GET",
        headers: {
          Authorization: `Bearer ${jwt}`,
          "X-Verify-Nonce": "nonce-w3-99"
        }
      }),
      env,
      { fetchFn: mockFetch, nowFn: () => NOW_MS, jwksCache: new JwksCache() }
    );
    assert.equal(resp.status, 200);
    const json = await resp.json();
    assert.equal(json.verified, true);
    assert.equal(json.auth_mode, "firebase_jwt");
    assert.equal(json.uid, "firebase-uid-w3");
    assert.equal(typeof json.uid_hash, "string");
    assert.equal(json.uid_hash.length, 64);
    assert.equal(json.server_nonce_echo, "nonce-w3-99");
  });

  it("W4: 20 consecutive authenticated Firebase user requests have zero daily cap 429s", async () => {
    sharedCooldownStore.clearAll();
    const signer = await createTestRsaSigner("kid-w4");
    const env = {
      FIREBASE_PROJECT_ID: PROJECT_ID,
      GEMINI_API_KEYS: "AIzaTestKeyW4Placeholder"
    };
    const jwt = await signer.signJwt({
      aud: PROJECT_ID,
      iss: `https://securetoken.google.com/${PROJECT_ID}`,
      exp: NOW_SEC + 3600,
      iat: NOW_SEC - 10,
      auth_time: NOW_SEC - 10,
      sub: "firebase-uid-w4"
    });
    const jwksCache = new JwksCache();
    const mockFetch = makeMockFetch({
      jwksBody: signer.jwksBody,
      onRequest: async () =>
        new Response(JSON.stringify({ choices: [{ message: { content: "ok" } }] }), { status: 200 })
    });

    for (let i = 0; i < 20; i++) {
      const resp = await handleGatewayRequest(
        new Request("https://gw.example/v1/chat/completions", {
          method: "POST",
          headers: { Authorization: `Bearer ${jwt}`, "Content-Type": "application/json" },
          body: JSON.stringify({ model: "gemini/gemini-2.5-flash", messages: [{ role: "user", content: `m${i}` }] })
        }),
        env,
        { fetchFn: mockFetch, nowFn: () => NOW_MS + i, jwksCache }
      );
      assert.equal(resp.status, 200, `Request ${i + 1}/20 failed with HTTP ${resp.status}`);
    }
  });

  it("W5: preserves full-power reasoning, concrete model ID, 32768 max_tokens, and emits all contract telemetry headers", async () => {
    sharedCooldownStore.clearAll();
    const env = {
      GATEWAY_CLIENT_TOKEN: "tok-w5",
      OPENROUTER_API_KEYS: "sk-or-test-w5-placeholder"
    };
    let capturedBody = null;
    const mockFetch = async (_url, init) => {
      capturedBody = JSON.parse(init.body);
      return new Response(
        JSON.stringify({ choices: [{ message: { content: "deep answer" } }] }),
        { status: 200, headers: { "Content-Type": "application/json" } }
      );
    };

    const resp = await handleGatewayRequest(
      new Request("https://gw.example/v1/chat/completions", {
        method: "POST",
        headers: { Authorization: "Bearer tok-w5", "Content-Type": "application/json" },
        body: JSON.stringify({
          model: "openrouter/deepseek/deepseek-r1:free",
          reasoning_effort: "xhigh",
          max_tokens: 32_768,
          messages: [{ role: "user", content: "solve hard math" }]
        })
      }),
      env,
      { fetchFn: mockFetch, nowFn: () => NOW_MS, jwksCache: new JwksCache() }
    );
    assert.equal(resp.status, 200);
    assert.equal(capturedBody.model, "deepseek/deepseek-r1:free");
    assert.deepEqual(capturedBody.reasoning, { effort: "xhigh", exclude: false });
    assert.equal(capturedBody.max_tokens, 32_768);
    assert.equal(resp.headers.get("X-Upstream-Provider"), "openrouter");
    assert.equal(resp.headers.get("X-Upstream-Model"), "deepseek/deepseek-r1:free");
    assert.equal(resp.headers.get("X-Reasoning-Passed"), "true");
    assert.equal(resp.headers.get("X-Reasoning-Effort"), "xhigh");
    assert.equal(resp.headers.get("X-Max-Tokens-Applied"), "32768");
  });

  it("W6: HTTP 400 reasoning param rejection triggers single self-heal retry cleanly", async () => {
    sharedCooldownStore.clearAll();
    const env = {
      GATEWAY_CLIENT_TOKEN: "tok-w6",
      GEMINI_API_KEYS: "AIzaTestKeyW6Placeholder"
    };
    let calls = 0;
    const mockFetch = async (_url, init) => {
      calls += 1;
      const body = JSON.parse(init.body);
      if (calls === 1) {
        assert.equal(body.reasoning_effort, "high");
        return new Response(JSON.stringify({ error: { message: "Unknown field reasoning_effort" } }), { status: 400 });
      }
      assert.equal("reasoning_effort" in body, false);
      return new Response(JSON.stringify({ choices: [{ message: { content: "healed" } }] }), { status: 200 });
    };

    const resp = await handleGatewayRequest(
      new Request("https://gw.example/v1/chat/completions", {
        method: "POST",
        headers: { Authorization: "Bearer tok-w6", "Content-Type": "application/json" },
        body: JSON.stringify({
          model: "gemini/gemini-2.5-pro",
          reasoning_effort: "high",
          max_tokens: 16_384,
          messages: [{ role: "user", content: "hi" }]
        })
      }),
      env,
      { fetchFn: mockFetch, nowFn: () => NOW_MS, jwksCache: new JwksCache() }
    );
    assert.equal(resp.status, 200);
    assert.equal(calls, 2);
    assert.equal(resp.headers.get("X-Reasoning-Effort"), "fallback-default");
    assert.equal(resp.headers.get("X-Reasoning-Passed"), "false");
    assert.equal(resp.headers.get("X-Max-Tokens-Applied"), "16384");
  });

  it("W7: fails over key#1 (429) -> key#2 (500) -> next healthy provider (200)", async () => {
    sharedCooldownStore.clearAll();
    const env = {
      GATEWAY_CLIENT_TOKEN: "tok-w7",
      GROQ_API_KEYS: "gsk_fail_key_one_1234,gsk_fail_key_two_5678",
      GEMINI_API_KEYS: "AIzaGoodBackupKeyW7"
    };
    const mockFetch = async (url, init) => {
      const auth = init.headers?.Authorization ?? "";
      if (url.includes("groq.com") && auth.includes("one")) return new Response("rate limit", { status: 429 });
      if (url.includes("groq.com") && auth.includes("two")) return new Response("boom", { status: 500 });
      return new Response(JSON.stringify({ choices: [{ message: { content: "from backup" } }] }), { status: 200 });
    };

    const resp = await handleGatewayRequest(
      new Request("https://gw.example/v1/chat/completions", {
        method: "POST",
        headers: { Authorization: "Bearer tok-w7", "Content-Type": "application/json" },
        body: JSON.stringify({ model: "auto", messages: [{ role: "user", content: "failover test" }] })
      }),
      env,
      { fetchFn: mockFetch, nowFn: () => NOW_MS, jwksCache: new JwksCache() }
    );
    assert.equal(resp.status, 200);
    assert.equal(resp.headers.get("X-Upstream-Provider"), "gemini");
    assert.equal(Number(resp.headers.get("X-Gateway-Fallback-Count")) >= 2, true);
  });

  it("W8: canary probe honestly returns HTTP 503 failed_stage=4 when 0 keys or all probes fail", async () => {
    // Case A: zero upstream keys configured
    const emptyResp = await handleGatewayRequest(
      new Request("https://gw.example/v1/verify?live_probe=true", {
        method: "GET",
        headers: { Authorization: "Bearer tok-w8", "X-Verify-Nonce": "nonce-empty" }
      }),
      { GATEWAY_CLIENT_TOKEN: "tok-w8" },
      { fetchFn: async () => new Response("nope", { status: 500 }), nowFn: () => NOW_MS, jwksCache: new JwksCache() }
    );
    assert.equal(emptyResp.status, 503);
    assert.equal(emptyResp.headers.get("X-Gateway-Verified"), "false");
    const emptyJson = await emptyResp.json();
    assert.equal(emptyJson.verified, false);
    assert.equal(emptyJson.stages_passed, 3);
    assert.equal(emptyJson.error.failed_stage, 4);
    assert.equal(emptyJson.server_nonce_echo, "nonce-empty");

    // Case B: key configured, upstream canary returns 401
    const deadResp = await handleGatewayRequest(
      new Request("https://gw.example/v1/auth/verify?live_probe=true", {
        method: "POST",
        headers: {
          Authorization: "Bearer tok-w8",
          "X-Verify-Nonce": "nonce-dead",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({ live_probe: true })
      }),
      { GATEWAY_CLIENT_TOKEN: "tok-w8", GEMINI_API_KEYS: "AIzaDeadKeyW8" },
      { fetchFn: async () => new Response("invalid key", { status: 401 }), nowFn: () => NOW_MS, jwksCache: new JwksCache() }
    );
    assert.equal(deadResp.status, 503);
    assert.equal(deadResp.headers.get("X-Gateway-Verified"), "false");
    const deadJson = await deadResp.json();
    assert.equal(deadJson.verified, false);
    assert.equal(deadJson.stages_passed, 3);
    assert.equal(deadJson.error.failed_stage, 4);
    assert.equal(deadJson.live_probe[0].ok, false);
  });

  it("W9: protects /v1/images/generations and /v1/audio/speech behind auth and invokes Workers AI", async () => {
    const aiCalls = [];
    const env = {
      GATEWAY_CLIENT_TOKEN: "tok-w9",
      AI: {
        async run(model, input) {
          aiCalls.push({ model, input });
          if (model.includes("melotts")) {
            return { audio: "UklGRg==" };
          }
          return { image: "iVBORw0KGgo=" };
        }
      }
    };

    const unauthImg = await handleGatewayRequest(
      new Request("https://gw.example/v1/images/generations", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ prompt: "a cyber dragon" })
      }),
      env,
      { nowFn: () => NOW_MS, jwksCache: new JwksCache() }
    );
    assert.equal(unauthImg.status, 401);

    const imgResp = await handleGatewayRequest(
      new Request("https://gw.example/v1/images/generations", {
        method: "POST",
        headers: { Authorization: "Bearer tok-w9", "Content-Type": "application/json" },
        body: JSON.stringify({ prompt: "a cyber dragon", width: 1024, height: 1024, steps: 4 })
      }),
      env,
      { nowFn: () => NOW_MS, jwksCache: new JwksCache() }
    );
    assert.equal(imgResp.status, 200);
    assert.equal(imgResp.headers.get("X-Gateway-Verified"), "true");
    const imgJson = await imgResp.json();
    assert.equal(imgJson.data[0].b64_json, "iVBORw0KGgo=");

    const ttsResp = await handleGatewayRequest(
      new Request("https://gw.example/v1/audio/speech", {
        method: "POST",
        headers: { Authorization: "Bearer tok-w9", "Content-Type": "application/json" },
        body: JSON.stringify({ input: "Hello world", lang: "EN" })
      }),
      env,
      { nowFn: () => NOW_MS, jwksCache: new JwksCache() }
    );
    assert.equal(ttsResp.status, 200);
    assert.equal(ttsResp.headers.get("X-Gateway-Verified"), "true");
    const ttsJson = await ttsResp.json();
    assert.equal(ttsJson.audio_b64, "UklGRg==");
    assert.equal(aiCalls.length, 2);
  });

  it("W10: Firebase RS256 JWT passes /v1/images/generations and /v1/audio/speech with no Master Key and rejects expired/tampered", async () => {
    const signer = await createTestRsaSigner("kid-w10");
    const aiCalls = [];
    const env = {
      FIREBASE_PROJECT_ID: PROJECT_ID,
      AI: {
        async run(model, input) {
          aiCalls.push({ model, input });
          if (model.includes("melotts")) {
            return { audio: "UklGRg==" };
          }
          return { image: "iVBORw0KGgo=" };
        }
      }
    };
    const mockFetch = makeMockFetch({
      jwksBody: signer.jwksBody,
      onRequest: async () => new Response("unexpected", { status: 500 })
    });
    const baseClaims = {
      aud: PROJECT_ID,
      iss: `https://securetoken.google.com/${PROJECT_ID}`,
      exp: NOW_SEC + 3600,
      iat: NOW_SEC - 10,
      auth_time: NOW_SEC - 10,
      sub: "firebase-uid-w10"
    };
    const validJwt = await signer.signJwt(baseClaims);
    const expiredJwt = await signer.signJwt({ ...baseClaims, exp: NOW_SEC - 30 });
    const tamperedJwt = await signer.signJwt(baseClaims, true);

    const imgResp = await handleGatewayRequest(
      new Request("https://gw.example/v1/images/generations", {
        method: "POST",
        headers: { Authorization: `Bearer ${validJwt}`, "Content-Type": "application/json" },
        body: JSON.stringify({ prompt: "golden phoenix in clouds", width: 1024, height: 1024, steps: 4 })
      }),
      env,
      { fetchFn: mockFetch, nowFn: () => NOW_MS, jwksCache: new JwksCache() }
    );
    assert.equal(imgResp.status, 200);
    assert.equal(imgResp.headers.get("X-Gateway-Verified"), "true");
    assert.equal(imgResp.headers.get("X-Gateway-Auth-Mode"), "firebase_jwt");
    const imgJson = await imgResp.json();
    assert.equal(imgJson.data[0].b64_json, "iVBORw0KGgo=");

    const ttsResp = await handleGatewayRequest(
      new Request("https://gw.example/v1/audio/speech", {
        method: "POST",
        headers: { Authorization: `Bearer ${validJwt}`, "Content-Type": "application/json" },
        body: JSON.stringify({ input: "Firebase user voice synthesis", lang: "EN" })
      }),
      env,
      { fetchFn: mockFetch, nowFn: () => NOW_MS, jwksCache: new JwksCache() }
    );
    assert.equal(ttsResp.status, 200);
    assert.equal(ttsResp.headers.get("X-Gateway-Verified"), "true");
    assert.equal(ttsResp.headers.get("X-Gateway-Auth-Mode"), "firebase_jwt");
    const ttsJson = await ttsResp.json();
    assert.equal(ttsJson.audio_b64, "UklGRg==");
    assert.equal(aiCalls.length, 2);

    for (const [label, badJwt] of [["expired", expiredJwt], ["tampered", tamperedJwt]]) {
      for (const [route, payload] of [
        ["/v1/images/generations", { prompt: "blocked" }],
        ["/v1/audio/speech", { input: "blocked", lang: "EN" }]
      ]) {
        const badResp = await handleGatewayRequest(
          new Request(`https://gw.example${route}`, {
            method: "POST",
            headers: { Authorization: `Bearer ${badJwt}`, "Content-Type": "application/json" },
            body: JSON.stringify(payload)
          }),
          env,
          { fetchFn: mockFetch, nowFn: () => NOW_MS, jwksCache: new JwksCache() }
        );
        assert.equal(badResp.status, 401, `${label} JWT on ${route} must return 401`);
        assert.notEqual(badResp.headers.get("X-Gateway-Verified"), "true");
        const badJson = await badResp.json();
        assert.equal(badJson.verified, false);
      }
    }
    assert.equal(aiCalls.length, 2, "Unauthorized requests must never invoke Workers AI");
  });

  it("W11: images.ts enforces multipart FormData for flux-2-klein-4b/flux-2-dev, strict JSON for schnell/leonardo, magic-byte Content-Type, X-Sandy-Image-* headers, and /v1/images/generate alias", async () => {
    const captured = [];
    // Minimal JPEG magic bytes base64 (FF D8 FF E0)
    const jpegB64 = btoa(String.fromCharCode(0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10));
    const pngB64 = btoa(String.fromCharCode(0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a));
    const env = {
      GATEWAY_CLIENT_TOKEN: "tok-w11",
      AI: {
        async run(model, input) {
          if (input && typeof input === "object" && "multipart" in input) {
            const form = await new Response(input.multipart.body, {
              headers: { "Content-Type": input.multipart.contentType }
            }).formData();
            captured.push({ model, isMultipart: true, contentType: input.multipart.contentType, form });
            return { image: jpegB64 };
          }
          captured.push({ model, isMultipart: false, input });
          return { image: pngB64 };
        }
      }
    };

    // flux-1-schnell: MUST send JSON { prompt, steps }, NO num_steps, NO width, NO height
    const schnellResp = await handleGatewayRequest(
      new Request("https://gw.example/v1/images/generate", {
        method: "POST",
        headers: { Authorization: "Bearer tok-w11", "Content-Type": "application/json" },
        body: JSON.stringify({
          model: "@cf/black-forest-labs/flux-1-schnell",
          prompt: "dramatic mountain dawn",
          width: 1275,
          height: 713,
          steps: 4
        })
      }),
      env,
      { nowFn: () => NOW_MS, jwksCache: new JwksCache() }
    );
    assert.equal(schnellResp.status, 200);
    assert.equal(schnellResp.headers.get("X-Sandy-Image-Model"), "@cf/black-forest-labs/flux-1-schnell");
    assert.ok(Number(schnellResp.headers.get("X-Sandy-Image-Seed")) > 0);
    assert.equal(captured[0].isMultipart, false);
    assert.equal(captured[0].model, "@cf/black-forest-labs/flux-1-schnell");
    assert.equal(captured[0].input.steps, 4);
    assert.equal("num_steps" in captured[0].input, false);
    assert.equal("width" in captured[0].input, false);
    assert.equal("height" in captured[0].input, false);

    // flux-2-klein-4b: MUST use multipart FormData Response, align width/height to 16, include seed, omit steps, support input_image_0
    const kleinResp = await handleGatewayRequest(
      new Request("https://gw.example/v1/images/generate", {
        method: "POST",
        headers: {
          Authorization: "Bearer tok-w11",
          "Content-Type": "application/json",
          Accept: "image/*"
        },
        body: JSON.stringify({
          model: "@cf/black-forest-labs/flux-2-klein-4b",
          prompt: "cyberpunk street reflection",
          width: 1275,
          height: 713,
          steps: 6,
          seed: 4242,
          image: pngB64
        })
      }),
      env,
      { nowFn: () => NOW_MS, jwksCache: new JwksCache() }
    );
    assert.equal(kleinResp.status, 200);
    assert.equal(kleinResp.headers.get("Content-Type"), "image/jpeg");
    assert.equal(kleinResp.headers.get("X-Sandy-Image-Model"), "@cf/black-forest-labs/flux-2-klein-4b");
    assert.equal(kleinResp.headers.get("X-Sandy-Image-Seed"), "4242");
    assert.equal(captured[1].isMultipart, true);
    assert.ok(captured[1].contentType.includes("multipart/form-data"));
    assert.equal(captured[1].form.get("prompt"), "cyberpunk street reflection");
    assert.equal(Number(captured[1].form.get("width")) % 16, 0);
    assert.equal(Number(captured[1].form.get("height")) % 16, 0);
    assert.equal(captured[1].form.get("seed"), "4242");
    assert.equal(captured[1].form.get("steps"), null);
    assert.ok(captured[1].form.get("input_image_0") instanceof Blob);

    // flux-2-dev: MUST use multipart FormData Response and clamp steps to 1..28
    const devResp = await handleGatewayRequest(
      new Request("https://gw.example/v1/images/generations", {
        method: "POST",
        headers: { Authorization: "Bearer tok-w11", "Content-Type": "application/json" },
        body: JSON.stringify({
          model: "@cf/black-forest-labs/flux-2-dev",
          prompt: "ultra realistic coastal lighthouse",
          width: 1280,
          height: 720,
          steps: 40,
          seed: 7919
        })
      }),
      env,
      { nowFn: () => NOW_MS, jwksCache: new JwksCache() }
    );
    assert.equal(devResp.status, 200);
    assert.equal(captured[2].isMultipart, true);
    assert.equal(captured[2].model, "@cf/black-forest-labs/flux-2-dev");
    assert.equal(captured[2].form.get("steps"), "28");
    assert.equal(captured[2].form.get("seed"), "7919");

    // phoenix-1.0: sends JSON width/height aligned to 16, guidance, num_steps <= 25, seed, and negative_prompt
    const phoenixResp = await handleGatewayRequest(
      new Request("https://gw.example/v1/images/generations", {
        method: "POST",
        headers: { Authorization: "Bearer tok-w11", "Content-Type": "application/json" },
        body: JSON.stringify({
          model: "@cf/leonardo/phoenix-1.0",
          prompt: "epic lighthouse storm",
          negative_prompt: "blurry, watermark",
          width: 1020,
          height: 1020,
          steps: 6,
          seed: 9001
        })
      }),
      env,
      { nowFn: () => NOW_MS, jwksCache: new JwksCache() }
    );
    assert.equal(phoenixResp.status, 200);
    assert.equal(captured[3].isMultipart, false);
    assert.equal(captured[3].model, "@cf/leonardo/phoenix-1.0");
    assert.equal(captured[3].input.width % 16, 0);
    assert.equal(captured[3].input.height % 16, 0);
    assert.equal(captured[3].input.num_steps, 18);
    assert.equal(captured[3].input.seed, 9001);
    assert.equal(captured[3].input.negative_prompt, "blurry, watermark");
  });
});
