import { describe, it, beforeEach } from "node:test";
import assert from "node:assert/strict";
import { handleChatCompletionsWithFailover, KeyCooldownStore } from "../.test-dist/failover.js";
import {
  clearDiscoveryCacheForTest,
  discoverLiveModels,
  sharedDeadModelStore
} from "../.test-dist/discovery.js";
import { readImageDimensionsFromBytes } from "../.test-dist/images.js";

function makeMinimalPng(width, height) {
  const buf = new Uint8Array(33);
  // PNG signature
  buf.set([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a], 0);
  // IHDR length = 13
  buf.set([0x00, 0x00, 0x00, 0x0d], 8);
  // Chunk type = IHDR
  buf.set([0x49, 0x48, 0x44, 0x52], 12);
  // Width (big-endian uint32)
  const view = new DataView(buf.buffer);
  view.setUint32(16, width, false);
  // Height (big-endian uint32)
  view.setUint32(20, height, false);
  // Bit depth 8, color type 2 (RGB)
  buf[24] = 8;
  buf[25] = 2;
  return buf;
}

describe("P0 HTTP 404/410 failover, dead-model cooldown, live discovery & honest PNG dims", () => {
  beforeEach(() => {
    clearDiscoveryCacheForTest();
    sharedDeadModelStore.clear?.();
  });

  it("1. HTTP 404 on primary model fails over to next provider instead of aborting", async () => {
    const env = {
      OPENROUTER_API_KEY: "sk-or-test-key",
      GROQ_API_KEY: "gsk-test-key"
    };
    const seenUrls = [];
    const resp = await handleChatCompletionsWithFailover(
      {
        model: "auto",
        preferred_provider: "openrouter",
        messages: [{ role: "user", content: "Hello" }]
      },
      env,
      {
        fetchFn: async (url) => {
          const u = String(url);
          seenUrls.push(u);
          if (u.includes("openrouter.ai")) {
            return new Response(JSON.stringify({ error: { message: "No endpoints found for deprecated model" } }), { status: 404 });
          }
          if (u.includes("api.groq.com")) {
            return new Response(
              JSON.stringify({
                id: "chatcmpl-test",
                choices: [{ message: { role: "assistant", content: "Recovered on Groq" }, finish_reason: "stop" }]
              }),
              { status: 200, headers: { "Content-Type": "application/json" } }
            );
          }
          return new Response(JSON.stringify({ error: { message: "unexpected url" } }), { status: 500 });
        }
      },
      new KeyCooldownStore()
    );
    assert.equal(resp.status, 200, "Must recover via failover after HTTP 404");
    assert.ok(seenUrls.some((u) => u.includes("openrouter.ai")));
    assert.ok(seenUrls.some((u) => u.includes("api.groq.com")));
    assert.equal(resp.headers.get("X-Actual-Provider"), "groq");
  });

  it("2. HTTP 410 cools down ONLY the dead model and reuses the same provider key for backup model", async () => {
    const env = { GROQ_API_KEY: "gsk-single-key" };
    const requestedModels = [];
    const resp = await handleChatCompletionsWithFailover(
      {
        model: "auto",
        preferred_provider: "groq",
        strict_provider: true,
        messages: [{ role: "user", content: "Ping" }]
      },
      env,
      {
        fetchFn: async (_url, init) => {
          const parsed = JSON.parse(String(init?.body || "{}"));
          requestedModels.push(parsed.model);
          if (requestedModels.length === 1) {
            return new Response(JSON.stringify({ error: { message: "Model decommissioned" } }), { status: 410 });
          }
          return new Response(
            JSON.stringify({
              id: "chatcmpl-backup",
              choices: [{ message: { role: "assistant", content: "Backup OK" }, finish_reason: "stop" }]
            }),
            { status: 200, headers: { "Content-Type": "application/json" } }
          );
        }
      },
      new KeyCooldownStore()
    );
    assert.equal(resp.status, 200, "Must succeed on backup model of same provider without penalizing key");
    assert.ok(requestedModels.length >= 2);
    assert.notEqual(requestedModels[0], requestedModels[1]);
    assert.equal(sharedDeadModelStore.isDead("groq", requestedModels[0]), true);
  });

  it("3. discoverLiveModels merges new free models, prunes retired hardcoded IDs, and supports singular secret aliases", async () => {
    const env = {
      OPENROUTER_API_KEY: "sk-or-live",
      GROQ_API_KEY: "gsk-live",
      NVIDIA_API_KEY: "nvapi-live",
      MISTRAL_API_KEY: "mistral-live",
      CEREBRAS_API_KEY: "csk-live",
      GEMINI_API_KEY: "gem-live"
    };
    const fetchFn = async (url) => {
      const u = String(url);
      if (u.includes("openrouter.ai/api/v1/models")) {
        return new Response(
          JSON.stringify({
            data: [
              { id: "newcorp/ultra-coder-2026:free", pricing: { prompt: "0", completion: "0" }, context_length: 131072 },
              { id: "paid/expensive-model", pricing: { prompt: "0.005", completion: "0.015" }, context_length: 128000 }
            ]
          }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      if (u.includes("api.groq.com/openai/v1/models")) {
        return new Response(
          JSON.stringify({ data: [{ id: "llama-3.3-70b-versatile", active: true }, { id: "whisper-large-v3", active: true }] }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      if (u.includes("integrate.api.nvidia.com/v1/models")) {
        return new Response(
          JSON.stringify({ data: [{ id: "nvidia/llama-3.1-nemotron-70b-instruct" }] }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      if (u.includes("api.mistral.ai/v1/models")) {
        return new Response(
          JSON.stringify({ data: [{ id: "mistral-small-latest", deprecation: null }] }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      if (u.includes("api.cerebras.ai/v1/models")) {
        return new Response(
          JSON.stringify({ data: [{ id: "llama-3.3-70b" }] }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      if (u.includes("generativelanguage.googleapis.com/v1beta/models")) {
        return new Response(
          JSON.stringify({
            models: [{ name: "models/gemini-2.5-flash", supportedGenerationMethods: ["generateContent"] }]
          }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      return new Response("not found", { status: 404 });
    };

    const result = await discoverLiveModels(env, { forceRefresh: true, fetchFn, nowFn: () => 1_000_000 });
    assert.ok(result.providerStatuses.length === 6);
    assert.ok(result.models.some((m) => m.id === "newcorp/ultra-coder-2026:free"), "Must include newly discovered free OpenRouter model");
    assert.ok(!result.models.some((m) => m.id === "paid/expensive-model"), "Must exclude paid OpenRouter model");
    assert.ok(!result.models.some((m) => m.id === "whisper-large-v3"), "Must exclude non-chat Whisper model from Groq");
    assert.ok(result.models.some((m) => m.provider === "nvidia_nim" && m.id === "nvidia/llama-3.1-nemotron-70b-instruct"));
    assert.ok(result.prunedModels.length > 0, "Must prune retired hardcoded IDs missing from live responses");
  });

  it("4. readImageDimensionsFromBytes accurately reads PNG header dimensions", () => {
    const png1024 = makeMinimalPng(1024, 1024);
    assert.deepEqual(readImageDimensionsFromBytes(png1024), { width: 1024, height: 1024 });
    const png512 = makeMinimalPng(512, 768);
    assert.deepEqual(readImageDimensionsFromBytes(png512), { width: 512, height: 768 });
    assert.equal(readImageDimensionsFromBytes(new Uint8Array([1, 2, 3, 4])), null);
  });
});
