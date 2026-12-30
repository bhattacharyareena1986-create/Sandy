import assert from "node:assert/strict";
import { describe, it } from "node:test";
import { handleGatewayRequest } from "../.test-dist/index.js";
import { KeyCooldownStore, handleChatCompletionsWithFailover } from "../.test-dist/failover.js";
import { redactSecrets, validateFreeOnlyModel, verifyBearerToken } from "../.test-dist/security.js";
import { resolveChatEndpoint } from "../.test-dist/providers.js";

describe("cloudflare-smart-gateway security & $0.00 guard", () => {
  it("enforces constant-time Bearer token auth", () => {
    assert.equal(verifyBearerToken("Bearer secret-token-123", "secret-token-123"), true);
    assert.equal(verifyBearerToken("bearer secret-token-123", "secret-token-123"), true);
    assert.equal(verifyBearerToken("Bearer wrong-token", "secret-token-123"), false);
    assert.equal(verifyBearerToken(null, "secret-token-123"), false);
    assert.equal(verifyBearerToken("Bearer secret-token-123", ""), false);
  });

  it("rejects OpenRouter model slugs without :free suffix", () => {
    assert.equal(validateFreeOnlyModel("openrouter", "deepseek/deepseek-r1:free").allowed, true);
    assert.equal(validateFreeOnlyModel("openrouter", "openrouter/free").allowed, true);
    const paid = validateFreeOnlyModel("openrouter", "openai/gpt-4o");
    assert.equal(paid.allowed, false);
    assert.match(paid.reason ?? "", /:free/);
    assert.equal(validateFreeOnlyModel("openai", "gpt-4o").allowed, false);
  });

  it("redacts secrets and key prefixes from error messages", () => {
    const cleaned = redactSecrets(
      "Upstream failed with Bearer gsk_supersecretkey999 and custom_tok_12345",
      ["custom_tok_12345"]
    );
    assert.equal(cleaned.includes("gsk_supersecretkey999"), false);
    assert.equal(cleaned.includes("custom_tok_12345"), false);
    assert.match(cleaned, /REDACTED/);
  });

  it("routes through Cloudflare AI Gateway when CF_ACCOUNT_ID and CF_GATEWAY_ID are set", () => {
    const direct = resolveChatEndpoint({}, "groq");
    assert.equal(direct.viaAiGateway, false);
    assert.equal(direct.url, "https://api.groq.com/openai/v1/chat/completions");

    const proxied = resolveChatEndpoint(
      { CF_ACCOUNT_ID: "acct123", CF_GATEWAY_ID: "my-gw" },
      "groq"
    );
    assert.equal(proxied.viaAiGateway, true);
    assert.equal(proxied.url, "https://gateway.ai.cloudflare.com/v1/acct123/my-gw/groq/chat/completions");
  });
});

describe("cloudflare-smart-gateway failover & streaming", () => {
  it("fails over 429 -> backup key -> next healthy provider and sets telemetry headers", async () => {
    const calls = [];
    const cooldowns = new KeyCooldownStore();
    const env = {
      GATEWAY_CLIENT_TOKEN: "client-ok",
      GROQ_API_KEYS: "gsk_primary_bad,gsk_backup_bad",
      GEMINI_API_KEYS: "AIza_gemini_healthy"
    };

    const fakeFetch = async (url, init) => {
      calls.push({ url: String(url), auth: init.headers.Authorization });
      if (String(url).includes("groq.com")) {
        return new Response("rate limited", { status: 429 });
      }
      // Return real SSE ReadableStream to verify zero-buffering pass-through
      const stream = new ReadableStream({
        start(controller) {
          controller.enqueue(new TextEncoder().encode("data: {\"choices\":[{\"delta\":{\"content\":\"hi\"}}]}\n\n"));
          controller.enqueue(new TextEncoder().encode("data: [DONE]\n\n"));
          controller.close();
        }
      });
      return new Response(stream, {
        status: 200,
        headers: { "Content-Type": "text/event-stream; charset=utf-8" }
      });
    };

    const resp = await handleChatCompletionsWithFailover(
      {
        model: "auto",
        stream: true,
        messages: [{ role: "user", content: "Hello" }]
      },
      env,
      { fetchFn: fakeFetch, nowFn: () => 1_000 },
      cooldowns
    );

    assert.equal(resp.status, 200);
    assert.equal(calls.length, 3, "Expected Groq key 1 (429), Groq key 2 (429), then Gemini success");
    assert.equal(resp.headers.get("X-Gateway-Provider"), "gemini");
    assert.equal(resp.headers.get("X-Gateway-Model"), "gemini-3.8-flash");
    assert.equal(resp.headers.get("X-Gateway-Fallback-Count"), "2");
    assert.ok(resp.headers.get("X-Gateway-Latency-Ms") !== null);

    const text = await resp.text();
    assert.match(text, /data: \[DONE\]/);
  });

  it("blocks paid OpenRouter model on /v1/chat/completions with HTTP 403 and protects /v1/models", async () => {
    const env = {
      GATEWAY_CLIENT_TOKEN: "tok-123",
      OPENROUTER_API_KEYS: "sk-or-test-key"
    };

    const unauth = await handleGatewayRequest(
      new Request("https://gw.example/v1/models", { method: "GET" }),
      env
    );
    assert.equal(unauth.status, 401);

    const modelsResp = await handleGatewayRequest(
      new Request("https://gw.example/v1/models", {
        method: "GET",
        headers: { Authorization: "Bearer tok-123" }
      }),
      env
    );
    assert.equal(modelsResp.status, 200);
    const modelsJson = await modelsResp.json();
    assert.equal(modelsJson.free_tier_only, true);
    assert.ok(modelsJson.data.length >= 10);

    const paidResp = await handleGatewayRequest(
      new Request("https://gw.example/v1/chat/completions", {
        method: "POST",
        headers: {
          Authorization: "Bearer tok-123",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          model: "openrouter/openai/gpt-4o",
          messages: [{ role: "user", content: "hi" }]
        })
      }),
      env
    );
    assert.equal(paidResp.status, 403);
  });

  it("exposes /v1/health booleans only without leaking secrets", async () => {
    const env = {
      GATEWAY_CLIENT_TOKEN: "super-secret-token",
      GROQ_API_KEYS: "gsk_verysecret123456"
    };
    const resp = await handleGatewayRequest(
      new Request("https://gw.example/v1/health", { method: "GET" }),
      env
    );
    assert.equal(resp.status, 200);
    const raw = await resp.text();
    assert.equal(raw.includes("gsk_verysecret123456"), false);
    assert.equal(raw.includes("super-secret-token"), false);
    const json = JSON.parse(raw);
    assert.equal(json.configured_providers.groq, true);
    assert.equal(json.configured_providers.gemini, false);
    assert.equal(json.unlimited_free_access, true);
  });
});

describe("5-stage server verification pipeline (dual-auth RS256 JWT + master token)", () => {
  function toBase64Url(input) {
    const bytes = input instanceof Uint8Array ? input : new TextEncoder().encode(input);
    let binary = "";
    for (const b of bytes) binary += String.fromCharCode(b);
    return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
  }

  async function generateTestKeypair(kid = "test-kid-1") {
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
    const pubJwk = await crypto.subtle.exportKey("jwk", keyPair.publicKey);
    return {
      privateKey: keyPair.privateKey,
      jwk: { ...pubJwk, kid, alg: "RS256", use: "sig" }
    };
  }

  async function signJwt(privateKey, header, payload) {
    const headerB64 = toBase64Url(JSON.stringify(header));
    const payloadB64 = toBase64Url(JSON.stringify(payload));
    const data = new TextEncoder().encode(`${headerB64}.${payloadB64}`);
    const sig = new Uint8Array(
      await crypto.subtle.sign("RSASSA-PKCS1-v1_5", privateKey, data)
    );
    return `${headerB64}.${payloadB64}.${toBase64Url(sig)}`;
  }

  it("Stage 1 rejects missing Bearer, disallowed X-App-Package, and non-JSON POST", async () => {
    const { JwksCache } = await import("../.test-dist/verificationPipeline.js");
    const env = {
      GATEWAY_CLIENT_TOKEN: "master-1",
      ALLOWED_APP_PACKAGES: "com.aistudio.supermixed.qxmkzv"
    };

    const noAuth = await handleGatewayRequest(
      new Request("https://gw.example/v1/auth/verify", { method: "GET" }),
      env,
      { jwksCache: new JwksCache() }
    );
    assert.equal(noAuth.status, 401);
    const noAuthJson = await noAuth.json();
    assert.equal(noAuthJson.error.failed_stage, 1);
    assert.equal(noAuthJson.error.stage_name, "TRANSPORT_HEADER_ENVELOPE");

    const badPkg = await handleGatewayRequest(
      new Request("https://gw.example/v1/auth/verify", {
        method: "GET",
        headers: {
          Authorization: "Bearer master-1",
          "X-App-Package": "com.evil.clone"
        }
      }),
      env,
      { jwksCache: new JwksCache() }
    );
    assert.equal(badPkg.status, 403);
    const badPkgJson = await badPkg.json();
    assert.equal(badPkgJson.error.failed_stage, 1);

    const badContentType = await handleGatewayRequest(
      new Request("https://gw.example/v1/chat/completions", {
        method: "POST",
        headers: {
          Authorization: "Bearer master-1",
          "X-App-Package": "com.aistudio.supermixed.qxmkzv",
          "Content-Type": "text/plain"
        },
        body: "not json"
      }),
      env,
      { jwksCache: new JwksCache() }
    );
    assert.equal(badContentType.status, 415);
    const badCtJson = await badContentType.json();
    assert.equal(badCtJson.error.failed_stage, 1);
  });

  it("Stage 2 Path A accepts constant-time master token on GET /v1/auth/verify", async () => {
    const { JwksCache } = await import("../.test-dist/verificationPipeline.js");
    const env = {
      GATEWAY_CLIENT_TOKEN: "owner-master-secret",
      GROQ_API_KEYS: "gsk_test_key",
      CEREBRAS_API_KEYS: "csk_test_key"
    };
    const resp = await handleGatewayRequest(
      new Request("https://gw.example/v1/auth/verify", {
        method: "GET",
        headers: { Authorization: "Bearer owner-master-secret" }
      }),
      env,
      { jwksCache: new JwksCache() }
    );
    assert.equal(resp.status, 200);
    assert.equal(resp.headers.get("X-Gateway-Auth-Stage"), "5/5-VERIFIED");
    assert.equal(resp.headers.get("X-Gateway-Auth-Mode"), "master_token");
    const json = await resp.json();
    assert.equal(json.verified, true);
    assert.equal(json.stages_passed, 5);
    assert.equal(json.auth_mode, "master_token");
    assert.equal(json.unlimited_free_access, true);
    assert.ok(json.active_providers.includes("groq"));
    assert.ok(json.active_providers.includes("cerebras"));
    assert.equal(json.active_provider_count, 2);
  });

  it("Stage 2 Path B & Stage 3 verify RS256 Firebase JWT, support JWKS refresh, and reject tampered or bad claims", async () => {
    const { JwksCache, GOOGLE_SECURETOKEN_JWKS_URL } = await import("../.test-dist/verificationPipeline.js");
    const projectId = "super-mixed-test-proj";
    const nowMs = 1_750_000_000_000;
    const nowSec = Math.floor(nowMs / 1000);
    const kp1 = await generateTestKeypair("kid-1");
    const kp2 = await generateTestKeypair("kid-2");
    let jwksKeys = [kp1.jwk];
    let jwksFetches = 0;

    const fakeFetch = async (url) => {
      if (String(url) === GOOGLE_SECURETOKEN_JWKS_URL) {
        jwksFetches += 1;
        return new Response(JSON.stringify({ keys: jwksKeys }), {
          status: 200,
          headers: { "Content-Type": "application/json", "Cache-Control": "public, max-age=3600" }
        });
      }
      return new Response("unexpected", { status: 500 });
    };

    const env = {
      FIREBASE_PROJECT_ID: projectId,
      GEMINI_API_KEYS: "AIza_dummy_test_key"
    };
    const cache = new JwksCache();

    // Valid RS256 JWT
    const validJwt = await signJwt(
      kp1.privateKey,
      { alg: "RS256", kid: "kid-1", typ: "JWT" },
      {
        aud: projectId,
        iss: `https://securetoken.google.com/${projectId}`,
        exp: nowSec + 3600,
        iat: nowSec - 10,
        auth_time: nowSec - 20,
        sub: "firebase-user-uid-123"
      }
    );
    const okResp = await handleGatewayRequest(
      new Request("https://gw.example/v1/auth/verify", {
        method: "GET",
        headers: { Authorization: `Bearer ${validJwt}` }
      }),
      env,
      { fetchFn: fakeFetch, nowFn: () => nowMs, jwksCache: cache }
    );
    assert.equal(okResp.status, 200);
    assert.equal(okResp.headers.get("X-Gateway-Auth-Stage"), "5/5-VERIFIED");
    assert.equal(okResp.headers.get("X-Gateway-Auth-Mode"), "firebase_jwt");
    const okJson = await okResp.json();
    assert.equal(okJson.uid, "firebase-user-uid-123");
    assert.equal(okJson.unlimited_free_access, true);
    assert.equal(jwksFetches, 1);

    // Key rotation: unknown kid triggers 1-time refresh
    jwksKeys = [kp1.jwk, kp2.jwk];
    const rotatedJwt = await signJwt(
      kp2.privateKey,
      { alg: "RS256", kid: "kid-2", typ: "JWT" },
      {
        aud: projectId,
        iss: `https://securetoken.google.com/${projectId}`,
        exp: nowSec + 3600,
        iat: nowSec - 10,
        auth_time: nowSec - 20,
        sub: "firebase-user-uid-rotated"
      }
    );
    const rotatedResp = await handleGatewayRequest(
      new Request("https://gw.example/v1/auth/verify", {
        method: "GET",
        headers: { Authorization: `Bearer ${rotatedJwt}` }
      }),
      env,
      { fetchFn: fakeFetch, nowFn: () => nowMs, jwksCache: cache }
    );
    assert.equal(rotatedResp.status, 200);
    assert.equal(jwksFetches, 2);

    // Tampered signature -> Stage 2
    const tampered = validJwt.slice(0, -4) + (validJwt.endsWith("AAAA") ? "BBBB" : "AAAA");
    const tamperedResp = await handleGatewayRequest(
      new Request("https://gw.example/v1/auth/verify", {
        method: "GET",
        headers: { Authorization: `Bearer ${tampered}` }
      }),
      env,
      { fetchFn: fakeFetch, nowFn: () => nowMs, jwksCache: cache }
    );
    assert.equal(tamperedResp.status, 401);
    const tamperedJson = await tamperedResp.json();
    assert.equal(tamperedJson.error.failed_stage, 2);
    assert.equal(tamperedJson.error.stage_name, "DUAL_AUTH_SIGNATURE");

    // Stage 3 claim failures
    const badClaimsCases = [
      { label: "wrong aud", overrides: { aud: "other-proj" } },
      { label: "wrong iss", overrides: { iss: "https://securetoken.google.com/other-proj" } },
      { label: "expired exp", overrides: { exp: nowSec - 5 } },
      { label: "future iat", overrides: { iat: nowSec + 120 } },
      { label: "future auth_time", overrides: { auth_time: nowSec + 120 } },
      { label: "empty sub", overrides: { sub: "" } }
    ];
    for (const tc of badClaimsCases) {
      const jwt = await signJwt(
        kp1.privateKey,
        { alg: "RS256", kid: "kid-1", typ: "JWT" },
        {
          aud: projectId,
          iss: `https://securetoken.google.com/${projectId}`,
          exp: nowSec + 3600,
          iat: nowSec - 10,
          auth_time: nowSec - 20,
          sub: "valid-uid",
          ...tc.overrides
        }
      );
      const r = await handleGatewayRequest(
        new Request("https://gw.example/v1/auth/verify", {
          method: "GET",
          headers: { Authorization: `Bearer ${jwt}` }
        }),
        env,
        { fetchFn: fakeFetch, nowFn: () => nowMs, jwksCache: cache }
      );
      assert.equal(r.status, 401, `Expected 401 for ${tc.label}`);
      const rJson = await r.json();
      assert.equal(rJson.error.failed_stage, 3, `Expected failed_stage=3 for ${tc.label}`);
      assert.equal(rJson.error.stage_name, "JWT_CLAIMS_VALIDATION");
    }
  });

  it("Stage 4 rejects paid OpenRouter slug with failed_stage=4 and Stage 5 fails over across keys & providers", async () => {
    const { JwksCache, GOOGLE_SECURETOKEN_JWKS_URL } = await import("../.test-dist/verificationPipeline.js");
    const projectId = "super-mixed-stage5-proj";
    const nowMs = 1_750_000_000_000;
    const nowSec = Math.floor(nowMs / 1000);
    const kp = await generateTestKeypair("kid-s5");

    const jwt = await signJwt(
      kp.privateKey,
      { alg: "RS256", kid: "kid-s5", typ: "JWT" },
      {
        aud: projectId,
        iss: `https://securetoken.google.com/${projectId}`,
        exp: nowSec + 3600,
        iat: nowSec - 10,
        auth_time: nowSec - 20,
        sub: "uid-stage5"
      }
    );

    const env = {
      FIREBASE_PROJECT_ID: projectId,
      GROQ_API_KEYS: "gsk_fail_1,gsk_fail_2",
      OPENROUTER_API_KEYS: "sk-or-ok-key"
    };

    const calls = [];
    const fakeFetch = async (url) => {
      const s = String(url);
      if (s === GOOGLE_SECURETOKEN_JWKS_URL) {
        return new Response(JSON.stringify({ keys: [kp.jwk] }), {
          status: 200,
          headers: { "Content-Type": "application/json", "Cache-Control": "public, max-age=3600" }
        });
      }
      calls.push(s);
      if (s.includes("groq.com")) {
        return new Response("too many requests", { status: 429 });
      }
      return new Response(
        JSON.stringify({ choices: [{ message: { content: "verified-stage-5" } }] }),
        { status: 200, headers: { "Content-Type": "application/json" } }
      );
    };

    const cache = new JwksCache();

    // Stage 4 paid model block
    const paidResp = await handleGatewayRequest(
      new Request("https://gw.example/v1/chat/completions", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${jwt}`,
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          model: "openrouter/openai/gpt-4o",
          messages: [{ role: "user", content: "hi" }]
        })
      }),
      env,
      { fetchFn: fakeFetch, nowFn: () => nowMs, jwksCache: cache }
    );
    assert.equal(paidResp.status, 403);
    assert.equal(paidResp.headers.get("X-Gateway-Auth-Stage"), "5/5-VERIFIED");
    const paidJson = await paidResp.json();
    assert.equal(paidJson.error.failed_stage, 4);
    assert.equal(paidJson.error.stage_name, "FREE_TIER_POLICY_GATE");

    // Stage 5 failover (Groq key 1 429 -> Groq key 2 429 -> OpenRouter 200)
    const okResp = await handleGatewayRequest(
      new Request("https://gw.example/v1/chat/completions", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${jwt}`,
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          model: "auto",
          stream: false,
          messages: [{ role: "user", content: "hello" }]
        })
      }),
      env,
      { fetchFn: fakeFetch, nowFn: () => nowMs, jwksCache: cache }
    );
    assert.equal(okResp.status, 200);
    assert.equal(okResp.headers.get("X-Gateway-Auth-Stage"), "5/5-VERIFIED");
    assert.equal(okResp.headers.get("X-Gateway-Auth-Mode"), "firebase_jwt");
    assert.equal(okResp.headers.get("X-Gateway-Provider"), "openrouter");
    assert.equal(okResp.headers.get("X-Gateway-Fallback-Count"), "2");
    assert.equal(calls.length, 3);
  });

  it("echoes X-Verify-Nonce, returns 5 stage proofs & uid_hash, and runs real live_probe=true", async () => {
    const { JwksCache } = await import("../.test-dist/verificationPipeline.js");
    const env = {
      GATEWAY_CLIENT_TOKEN: "owner-probe-tok",
      GROQ_API_KEYS: "gsk_good_1,gsk_dead_2",
      GEMINI_API_KEYS: "AIza_good_1"
    };
    const fakeFetch = async (url, init) => {
      const s = String(url);
      if (s.includes("groq.com/openai/v1/models")) {
        return init.headers.Authorization === "Bearer gsk_good_1"
          ? new Response("{}", { status: 200 })
          : new Response("invalid key", { status: 401 });
      }
      if (s.includes("generativelanguage.googleapis.com/v1beta/openai/models")) {
        return new Response("{}", { status: 200 });
      }
      return new Response("unexpected", { status: 500 });
    };

    const nonce = "nonce-99887766aabbccdd";
    const resp = await handleGatewayRequest(
      new Request("https://gw.example/v1/auth/verify?live_probe=true", {
        method: "POST",
        headers: {
          Authorization: "Bearer owner-probe-tok",
          "X-Verify-Nonce": nonce,
          "Content-Type": "application/json"
        },
        body: JSON.stringify({ live_probe: true })
      }),
      env,
      { fetchFn: fakeFetch, nowFn: () => 2_000, jwksCache: new JwksCache() }
    );
    assert.equal(resp.status, 200);
    assert.equal(resp.headers.get("X-Verify-Nonce-Echo"), nonce);
    const json = await resp.json();
    assert.equal(json.verified, true);
    assert.equal(json.stages_passed, 5);
    assert.equal(json.stages.length, 5);
    assert.ok(json.stages.every((st) => st.passed === true));
    assert.equal(json.server_nonce_echo, nonce);
    assert.equal(typeof json.uid_hash, "string");
    assert.equal(json.uid_hash.length, 64);
    assert.equal(typeof json.server_timestamp_utc, "string");
    assert.equal(json.unlimited_free_access, true);
    assert.equal(json.live_probe.length, 2);
    const groqProbe = json.live_probe.find((p) => p.provider === "groq");
    assert.equal(groqProbe.ok, true);
    assert.equal(groqProbe.working_keys, 1);
    assert.equal(groqProbe.total_keys, 2);
    const geminiProbe = json.live_probe.find((p) => p.provider === "gemini");
    assert.equal(geminiProbe.ok, true);
    assert.equal(geminiProbe.working_keys, 1);
  });

  it("enforces full reasoning pass-through, 32768 max_tokens, HTTP 400 self-heal, and 20 unlimited requests", async () => {
    const { buildUpstreamPayloadWithOptions } = await import("../.test-dist/providers.js");
    const { JwksCache } = await import("../.test-dist/verificationPipeline.js");
    const { DEFAULT_OUTPUT_TOKENS, MAX_ALLOWED_OUTPUT_TOKENS } = await import("../.test-dist/security.js");

    assert.equal(DEFAULT_OUTPUT_TOKENS, 8_192);
    assert.equal(MAX_ALLOWED_OUTPUT_TOKENS, 32_768);

    // Gemini Pro maps medium -> high and preserves 32768 max_tokens
    const gemPro = buildUpstreamPayloadWithOptions(
      {
        messages: [{ role: "user", content: "prove it" }],
        reasoning_effort: "medium",
        max_tokens: 32_768
      },
      "gemini",
      "gemini-2.5-pro"
    );
    assert.equal(gemPro.payload.reasoning_effort, "high");
    assert.equal(gemPro.payload.max_tokens, 32_768);
    assert.equal(gemPro.reasoningApplied, "high");

    // Groq maps xhigh -> high + parsed format (no include_reasoning pairing)
    const groqBuilt = buildUpstreamPayloadWithOptions(
      {
        messages: [{ role: "user", content: "think" }],
        reasoning_effort: "xhigh",
        reasoning_format: "raw",
        response_format: { type: "json_object" }
      },
      "groq",
      "openai/gpt-oss-120b"
    );
    assert.equal(groqBuilt.payload.reasoning_effort, "high");
    assert.equal(groqBuilt.payload.reasoning_format, "parsed");
    assert.equal("include_reasoning" in groqBuilt.payload, false);

    // OpenRouter normalizes effort -> reasoning object with exclude: false
    const orBuilt = buildUpstreamPayloadWithOptions(
      {
        messages: [{ role: "user", content: "reason" }],
        reasoning_effort: "high"
      },
      "openrouter",
      "deepseek/deepseek-r1:free"
    );
    assert.deepEqual(orBuilt.payload.reasoning, { effort: "high", exclude: false });

    // HTTP 400 reasoning self-heal on SAME provider/model + 20 consecutive unlimited requests
    const env = {
      GATEWAY_CLIENT_TOKEN: "unlimited-tok",
      GEMINI_API_KEYS: "AIza_gemini_ok"
    };
    const seenBodies = [];
    let healTriggered = false;
    const fakeFetch = async (_url, init) => {
      const parsed = JSON.parse(init.body);
      seenBodies.push(parsed);
      if (!healTriggered && "reasoning_effort" in parsed) {
        healTriggered = true;
        return new Response(
          JSON.stringify({ error: { message: "Unsupported reasoning_effort parameter" } }),
          { status: 400, headers: { "Content-Type": "application/json" } }
        );
      }
      return new Response(
        JSON.stringify({ choices: [{ message: { content: "ok" } }] }),
        { status: 200, headers: { "Content-Type": "application/json" } }
      );
    };

    const healResp = await handleGatewayRequest(
      new Request("https://gw.example/v1/chat/completions", {
        method: "POST",
        headers: {
          Authorization: "Bearer unlimited-tok",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          model: "gemini/gemini-2.5-pro",
          reasoning_effort: "high",
          max_tokens: 24_000,
          messages: [{ role: "user", content: "hello" }]
        })
      }),
      env,
      { fetchFn: fakeFetch, nowFn: () => 5_000, jwksCache: new JwksCache() }
    );
    assert.equal(healResp.status, 200);
    assert.equal(healResp.headers.get("X-Gateway-Reasoning-Applied"), "fallback-default");
    assert.equal(healResp.headers.get("X-Gateway-Max-Tokens"), "24000");
    assert.equal(healResp.headers.get("X-Gateway-Provider"), "gemini");
    assert.equal(seenBodies.length, 2);
    assert.equal("reasoning_effort" in seenBodies[1], false);

    // 20 consecutive requests MUST all succeed with zero daily caps
    for (let i = 0; i < 20; i++) {
      const r = await handleGatewayRequest(
        new Request("https://gw.example/v1/chat/completions", {
          method: "POST",
          headers: {
            Authorization: "Bearer unlimited-tok",
            "Content-Type": "application/json"
          },
          body: JSON.stringify({
            model: "gemini/gemini-2.5-flash",
            messages: [{ role: "user", content: `ping ${i}` }]
          })
        }),
        env,
        { fetchFn: fakeFetch, nowFn: () => 5_000 + i, jwksCache: new JwksCache() }
      );
      assert.equal(r.status, 200, `Request ${i + 1}/20 must not be daily-capped`);
    }
  });

  it("Firebase project sandeep-8cde3 accepts com.sandyos.supermixed.app and legacy paired package", async () => {
    const { JwksCache, GOOGLE_SECURETOKEN_JWKS_URL } = await import("../.test-dist/verificationPipeline.js");
    const projectId = "sandeep-8cde3";
    const nowMs = 1_750_000_000_000;
    const nowSec = Math.floor(nowMs / 1000);
    const kp = await generateTestKeypair("sandeep-kid-1");

    const fakeFetch = async (url) => {
      if (String(url) === GOOGLE_SECURETOKEN_JWKS_URL) {
        return new Response(JSON.stringify({ keys: [kp.jwk] }), {
          status: 200,
          headers: { "Content-Type": "application/json", "Cache-Control": "public, max-age=3600" }
        });
      }
      return new Response("unexpected", { status: 500 });
    };

    const jwt = await signJwt(
      kp.privateKey,
      { alg: "RS256", kid: "sandeep-kid-1", typ: "JWT" },
      {
        aud: projectId,
        iss: `https://securetoken.google.com/${projectId}`,
        exp: nowSec + 3600,
        iat: nowSec - 10,
        auth_time: nowSec - 20,
        sub: "owner-uid-sandeep"
      }
    );

    const env = {
      FIREBASE_PROJECT_ID: projectId,
      ALLOWED_APP_PACKAGES: "com.sandyos.supermixed.app,com.aistudio.supermixed.qxmkzv",
      GROQ_API_KEYS: "gsk_dummy_key"
    };

    for (const pkg of ["com.sandyos.supermixed.app", "com.aistudio.supermixed.qxmkzv"]) {
      const resp = await handleGatewayRequest(
        new Request("https://sandy.bhattacharyareena1986.workers.dev/v1/auth/verify", {
          method: "GET",
          headers: {
            Authorization: `Bearer ${jwt}`,
            "X-App-Package": pkg,
            "X-App-Version": "1.0"
          }
        }),
        env,
        { fetchFn: fakeFetch, nowFn: () => nowMs, jwksCache: new JwksCache() }
      );
      assert.equal(resp.status, 200, `Package ${pkg} must pass verification`);
      assert.equal(resp.headers.get("X-Gateway-Auth-Mode"), "firebase_jwt");
      const json = await resp.json();
      assert.equal(json.verified, true);
      assert.equal(json.unlimited_free_access, true);
    }

    const rejected = await handleGatewayRequest(
      new Request("https://sandy.bhattacharyareena1986.workers.dev/v1/auth/verify", {
        method: "GET",
        headers: {
          Authorization: `Bearer ${jwt}`,
          "X-App-Package": "com.evil.clone"
        }
      }),
      env,
      { fetchFn: fakeFetch, nowFn: () => nowMs, jwksCache: new JwksCache() }
    );
    assert.equal(rejected.status, 403);
  });

  it("supports NVIDIA_API_KEYS alias and reports honest workers_ai_bound status on /v1/health & /v1/auth/verify", async () => {
    const { JwksCache } = await import("../.test-dist/verificationPipeline.js");
    const envWithoutAi = {
      GATEWAY_CLIENT_TOKEN: "owner-tok",
      GEMINI_API_KEYS: "AIza_test_pool_key_1",
      NVIDIA_API_KEYS: "nvapi-alias-test-key",
      GROQ_API_KEYS: "gsk_test_pool_key_1",
      OPENROUTER_API_KEYS: "sk-or-test-pool-key"
    };
    const fakeFetch = async () =>
      new Response(JSON.stringify({ data: [] }), {
        status: 200,
        headers: { "Content-Type": "application/json" }
      });

    const healthNoAi = await handleGatewayRequest(
      new Request("https://sandy.bhattacharyareena1986.workers.dev/v1/health", { method: "GET" }),
      envWithoutAi
    );
    assert.equal(healthNoAi.status, 200);
    const healthNoAiJson = await healthNoAi.json();
    assert.equal(healthNoAiJson.workers_ai_bound, false);
    assert.equal(healthNoAiJson.configured_providers.nvidia_nim, true);
    assert.equal(healthNoAiJson.configured_providers.gemini, true);
    assert.equal(healthNoAiJson.configured_providers.groq, true);
    assert.equal(healthNoAiJson.configured_providers.openrouter, true);

    const verifyWithAi = await handleGatewayRequest(
      new Request("https://sandy.bhattacharyareena1986.workers.dev/v1/auth/verify?live_probe=true", {
        method: "POST",
        headers: {
          Authorization: "Bearer owner-tok",
          "Content-Type": "application/json",
          "X-Verify-Nonce": "nonce-nvidia-alias-check"
        },
        body: JSON.stringify({ live_probe: true })
      }),
      {
        ...envWithoutAi,
        AI: { run: async () => new Uint8Array([1, 2, 3]) }
      },
      { fetchFn: fakeFetch, nowFn: () => 10_000, jwksCache: new JwksCache() }
    );
    assert.equal(verifyWithAi.status, 200);
    const verifyJson = await verifyWithAi.json();
    assert.equal(verifyJson.workers_ai_bound, true);
    assert.equal(verifyJson.unlimited_free_access, true);
    assert.ok(verifyJson.active_providers.includes("nvidia_nim"));
    assert.equal(verifyJson.live_probe.length, 4);
    assert.ok(verifyJson.live_probe.every((p) => p.ok === true));
  });

  it("runs /v1/chat/super-mixed concurrently across all 4 configured pools with partial-failure tolerance", async () => {
    const { JwksCache } = await import("../.test-dist/verificationPipeline.js");
    const env = {
      GATEWAY_CLIENT_TOKEN: "owner-parallel-tok",
      GEMINI_API_KEYS: "AIza_gemini_secret_1",
      NVIDIA_API_KEYS: "nvapi-secret-1",
      GROQ_API_KEYS: "gsk_secret_1",
      OPENROUTER_API_KEYS: "sk-or-secret-1"
    };

    let currentInFlight = 0;
    let maxInFlight = 0;
    const seenUrls = [];

    const fakeFetch = async (url, init) => {
      const s = String(url);
      seenUrls.push(s);
      currentInFlight += 1;
      maxInFlight = Math.max(maxInFlight, currentInFlight);
      try {
        // Artificial delay so concurrent Promise.allSettled overlaps all 4 calls
        await new Promise((r) => setTimeout(r, s.includes("nvidia.com") ? 60 : 25));
        if (s.includes("groq.com")) {
          return new Response("Rate limit hit for key gsk_secret_1", { status: 429 });
        }
        const payload = JSON.parse(init.body);
        return new Response(
          JSON.stringify({
            choices: [{ message: { content: `Answer from ${s} (${payload.model})` } }]
          }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      } finally {
        currentInFlight -= 1;
      }
    };

    const resp = await handleGatewayRequest(
      new Request("https://sandy.bhattacharyareena1986.workers.dev/v1/chat/super-mixed", {
        method: "POST",
        headers: {
          Authorization: "Bearer owner-parallel-tok",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          model: "super-mixed",
          messages: [{ role: "user", content: "Compare distributed consensus protocols" }]
        })
      }),
      env,
      { fetchFn: fakeFetch, jwksCache: new JwksCache(), attemptTimeoutMs: 5_000 }
    );

    assert.equal(resp.status, 200);
    assert.equal(resp.headers.get("X-Gateway-Parallel"), "true");
    assert.ok(maxInFlight >= 4, `Expected all 4 providers to run concurrently, maxInFlight=${maxInFlight}`);
    assert.equal(seenUrls.length, 4);

    const json = await resp.json();
    assert.equal(json.engine, "SUPER MIXED MULTI MODEL");
    assert.equal(json.parallel, true);
    assert.equal(json.providers_attempted, 4);
    assert.equal(json.providers_succeeded, 3);
    assert.equal(json.results.length, 4);

    const groqRes = json.results.find((r) => r.provider === "groq");
    assert.equal(groqRes.ok, false);
    assert.equal(groqRes.http_status, 429);
    assert.equal((groqRes.error ?? "").includes("gsk_secret_1"), false, "Must redact leaked upstream keys");

    for (const provider of ["gemini", "nvidia_nim", "openrouter"]) {
      const r = json.results.find((item) => item.provider === provider);
      assert.ok(r && r.ok === true, `Expected ${provider} to succeed`);
      assert.ok((r.content ?? "").length > 0);
    }
  });

  it("preserves distinct @cf image models, strict_model lock, and parallel /v1/images/multi comparison", async () => {
    const { JwksCache } = await import("../.test-dist/verificationPipeline.js");
    // Minimal 1x1 PNG bytes
    const pngBytes = new Uint8Array([
      0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a,
      0x00, 0x00, 0x00, 0x0d, 0x49, 0x48, 0x44, 0x52
    ]);
    const aiCalls = [];
    const env = {
      GATEWAY_CLIENT_TOKEN: "owner-img-tok",
      AI: {
        run: async (model, input) => {
          aiCalls.push({ model, input });
          await new Promise((r) => setTimeout(r, 15));
          if (model === "@cf/leonardo/phoenix-1.0") {
            throw new Error("Simulated Phoenix capacity error");
          }
          return pngBytes;
        }
      }
    };

    // Strict distinct model selection must not silently collapse to another model
    for (const distinctModel of [
      "@cf/black-forest-labs/flux-2-dev",
      "@cf/black-forest-labs/flux-2-klein-9b",
      "@cf/black-forest-labs/flux-2-klein-4b",
      "@cf/leonardo/lucid-origin",
      "@cf/black-forest-labs/flux-1-schnell"
    ]) {
      const r = await handleGatewayRequest(
        new Request("https://sandy.bhattacharyareena1986.workers.dev/v1/images/generations", {
          method: "POST",
          headers: {
            Authorization: "Bearer owner-img-tok",
            "Content-Type": "application/json"
          },
          body: JSON.stringify({
            prompt: "Sunset skyline",
            model: distinctModel,
            strict_model: true,
            width: 1024,
            height: 1024
          })
        }),
        env,
        { jwksCache: new JwksCache() }
      );
      assert.equal(r.status, 200);
      assert.equal(r.headers.get("X-Sandy-Image-Model"), distinctModel);
      assert.equal(r.headers.get("X-Sandy-Image-Fallback-Used"), "false");
      const j = await r.json();
      assert.equal(j.requested_model, distinctModel);
      assert.equal(j.backend_model, distinctModel);
      assert.equal(j.fallback_used, false);
    }

    // Strict mode on failing model returns HTTP 502 naming that exact model (no silent collapse)
    const strictFail = await handleGatewayRequest(
      new Request("https://sandy.bhattacharyareena1986.workers.dev/v1/images/generations", {
        method: "POST",
        headers: {
          Authorization: "Bearer owner-img-tok",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          prompt: "Sunset skyline",
          model: "@cf/leonardo/phoenix-1.0",
          strict_model: true
        })
      }),
      env,
      { jwksCache: new JwksCache() }
    );
    assert.equal(strictFail.status, 502);
    const strictFailJson = await strictFail.json();
    assert.match(strictFailJson.error.message, /phoenix-1\.0/);

    // Parallel comparison route runs multiple distinct models with partial-failure tolerance
    const multiResp = await handleGatewayRequest(
      new Request("https://sandy.bhattacharyareena1986.workers.dev/v1/images/multi", {
        method: "POST",
        headers: {
          Authorization: "Bearer owner-img-tok",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          prompt: "Futuristic glass citadel",
          compare_mode: true,
          models: [
            "@cf/black-forest-labs/flux-2-dev",
            "@cf/black-forest-labs/flux-2-klein-9b",
            "@cf/leonardo/phoenix-1.0",
            "@cf/leonardo/lucid-origin"
          ]
        })
      }),
      env,
      { jwksCache: new JwksCache() }
    );
    assert.equal(multiResp.status, 200);
    const multiJson = await multiResp.json();
    assert.equal(multiJson.parallel, true);
    assert.equal(multiJson.models_attempted, 4);
    assert.equal(multiJson.models_succeeded, 3);
    const phoenixRow = multiJson.results.find((item) => item.model === "@cf/leonardo/phoenix-1.0");
    assert.equal(phoenixRow.ok, false);
    assert.match(phoenixRow.error, /Phoenix/);
    assert.ok(aiCalls.length >= 9);
  });
});



