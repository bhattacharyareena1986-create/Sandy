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
    assert.equal(resp.headers.get("X-Gateway-Model"), "gemini-2.5-flash");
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
  });
});
