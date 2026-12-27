import { describe, it } from "node:test";
import assert from "node:assert/strict";
import { handleChatCompletionsWithFailover, KeyCooldownStore } from "../.test-dist/failover.js";
import { generateWithCloudflareFlux } from "../.test-dist/image/adapters/cloudflareFlux.js";
import { buildVideoProviderCatalog } from "../.test-dist/video/router.js";

describe("Hybrid Fusion strict_provider & honest media routing", () => {
  it("1. strict_provider=true returns HTTP 424 + X-Requested-Provider when requested provider is missing on gateway", async () => {
    const env = { GEMINI_API_KEYS: "gem-test-key" }; // Groq NOT configured
    let called = false;
    const resp = await handleChatCompletionsWithFailover(
      {
        model: "groq/llama-3.3-70b-versatile",
        preferred_provider: "groq",
        strict_provider: true,
        messages: [{ role: "user", content: "hi" }]
      },
      env,
      {
        fetchFn: async () => {
          called = true;
          return new Response("should not happen", { status: 200 });
        }
      },
      new KeyCooldownStore()
    );
    assert.equal(called, false, "Must NOT silently fall back to Gemini when strict_provider=true");
    assert.equal(resp.status, 424);
    assert.equal(resp.headers.get("X-Requested-Provider"), "groq");
    const json = await resp.json();
    assert.equal(json.error.type, "provider_unavailable_on_gateway");
  });

  it("2. strict_provider=true returns HTTP 424 instead of cross-provider fallback when requested provider fails", async () => {
    const env = {
      GROQ_API_KEYS: "gsk-test-key",
      GEMINI_API_KEYS: "gem-test-key"
    };
    const seenUrls = [];
    const resp = await handleChatCompletionsWithFailover(
      {
        model: "groq/llama-3.3-70b-versatile",
        preferred_provider: "groq",
        strict_provider: true,
        messages: [{ role: "user", content: "hi" }]
      },
      env,
      {
        fetchFn: async (url) => {
          seenUrls.push(String(url));
          return new Response(JSON.stringify({ error: { message: "rate limit" } }), { status: 429 });
        }
      },
      new KeyCooldownStore()
    );
    assert.equal(seenUrls.length, 1);
    assert.ok(seenUrls[0].includes("api.groq.com"));
    assert.equal(resp.status, 424);
    assert.equal(resp.headers.get("X-Requested-Provider"), "groq");
  });

  it("3. successful chat completion emits X-Actual-Provider and X-Actual-Model", async () => {
    const env = { GROQ_API_KEYS: "gsk-test-key" };
    const resp = await handleChatCompletionsWithFailover(
      {
        model: "groq/llama-3.3-70b-versatile",
        preferred_provider: "groq",
        strict_provider: true,
        messages: [{ role: "user", content: "hello" }]
      },
      env,
      {
        fetchFn: async () =>
          new Response(
            JSON.stringify({ choices: [{ message: { content: "hello world" } }] }),
            { status: 200, headers: { "Content-Type": "application/json" } }
          )
      },
      new KeyCooldownStore()
    );
    assert.equal(resp.status, 200);
    assert.equal(resp.headers.get("X-Actual-Provider"), "groq");
    assert.equal(resp.headers.get("X-Actual-Model"), "llama-3.3-70b-versatile");
    assert.equal(resp.headers.get("X-Requested-Provider"), "groq");
  });

  it("4. flux-1-schnell omits width, height, and seed and clamps prompt <= 2048 chars", async () => {
    let capturedModel = "";
    let capturedInput = null;
    const mockEnv = {
      AI: {
        async run(model, input) {
          capturedModel = model;
          capturedInput = input;
          return { image: "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==" };
        }
      }
    };
    const longPrompt = "A cinematic glowing forest ".repeat(120);
    assert.ok(longPrompt.length > 2500);

    await generateWithCloudflareFlux(mockEnv, {
      modelId: "@cf/black-forest-labs/flux-1-schnell",
      prompt: longPrompt,
      aspectRatio: "16:9",
      qualityTier: "standard",
      numberOfImages: 1,
      references: [],
      seed: 42,
      steps: 4
    });

    assert.equal(capturedModel, "@cf/black-forest-labs/flux-1-schnell");
    assert.ok(capturedInput);
    assert.equal("width" in capturedInput, false);
    assert.equal("height" in capturedInput, false);
    assert.equal("seed" in capturedInput, false);
    assert.ok(capturedInput.prompt.length <= 2048);
  });

  it("5. buildVideoProviderCatalog unblocks verified/HF providers while marking unverified preview slugs until *_MODEL_ID override is set", () => {
    const emptyCatalog = buildVideoProviderCatalog({});
    const omniEmpty = emptyCatalog.find((c) => c.provider === "gemini_omni");
    const klingEmpty = emptyCatalog.find((c) => c.provider === "kling");
    assert.equal(omniEmpty.availability_status, "UNAVAILABLE_UNCONFIGURED");
    assert.equal(klingEmpty.availability_status, "UNAVAILABLE_UNCONFIGURED");
    assert.equal(klingEmpty.model_slug_verified, false);

    const keyedCatalog = buildVideoProviderCatalog({
      GEMINI_OMNI_API_KEY: "test-key",
      HF_TOKEN: "hf_test_token",
      GEMINI_VEO_API_KEY: "veo_test_key",
      KLING_API_KEY: "kling-key",
      META_MUSE_API_KEY: "muse-key",
      DASHSCOPE_API_KEY: "dash-key"
    });
    for (const readyId of ["gemini_omni", "huggingface", "veo"]) {
      const entry = keyedCatalog.find((c) => c.provider === readyId);
      assert.equal(entry.availability_status, "CONFIGURED_READY", `Expected ${readyId} marked CONFIGURED_READY`);
      assert.equal(entry.model_slug_verified, true);
    }
    for (const id of ["kling", "meta_muse", "wan"]) {
      const entry = keyedCatalog.find((c) => c.provider === id);
      assert.equal(entry.availability_status, "UNVERIFIED_PREVIEW_SLUG", `Expected ${id} marked UNVERIFIED_PREVIEW_SLUG`);
      assert.equal(entry.model_slug_verified, false);
    }

    const overridden = buildVideoProviderCatalog({
      KLING_API_KEY: "kling-key",
      KLING_MODEL_ID: "kling-v2-verified"
    });
    const klingOverride = overridden.find((c) => c.provider === "kling");
    assert.equal(klingOverride.model_id, "kling-v2-verified");
    assert.equal(klingOverride.availability_status, "CONFIGURED_READY");
    assert.equal(klingOverride.model_slug_verified, true);
  });
});
