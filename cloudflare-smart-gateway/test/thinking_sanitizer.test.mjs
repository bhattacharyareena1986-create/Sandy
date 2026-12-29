import assert from "node:assert/strict";
import { describe, it } from "node:test";
import { buildUpstreamPayload, sanitizeGeminiThinkingConfig } from "../.test-dist/providers.js";

describe("Gemini thinking parameter mutual exclusion sanitizer", () => {
  it("emits ONLY thinkingBudget for Gemini 2.5 models", () => {
    const cfg = sanitizeGeminiThinkingConfig("gemini-2.5-pro", "high", null);
    assert.ok("thinkingBudget" in cfg);
    assert.equal("thinkingLevel" in cfg, false);
    assert.equal(cfg.thinkingBudget, 16384);
  });

  it("emits ONLY thinkingLevel for Gemini 3+ and Gemma models even if budget was supplied", () => {
    for (const model of ["gemini-3-flash-preview", "gemma-4-31b-it"]) {
      const cfg = sanitizeGeminiThinkingConfig(model, "high", 8192);
      assert.ok("thinkingLevel" in cfg, `Expected thinkingLevel for ${model}`);
      assert.equal("thinkingBudget" in cfg, false, `Expected NO thinkingBudget for ${model}`);
    }
  });

  it("emits ONLY thinkingBudget for Gemini 2.5 Flash and Flash-Lite models", () => {
    for (const model of ["gemini-2.5-flash", "gemini-2.5-flash-lite"]) {
      const cfg = sanitizeGeminiThinkingConfig(model, "high", null);
      assert.ok("thinkingBudget" in cfg, `Expected thinkingBudget for ${model}`);
      assert.equal("thinkingLevel" in cfg, false, `Expected NO thinkingLevel for ${model}`);
    }
  });

  it("allows XHIGH on gemini-4-neon without thinkingBudget", () => {
    const cfg = sanitizeGeminiThinkingConfig("gemini-4-neon", "xhigh", 8192);
    assert.deepEqual(cfg, { thinkingLevel: "XHIGH" });
    assert.equal("thinkingBudget" in cfg, false);
  });

  it("auto-promotes MINIMAL to LOW on gemini-4-carbon, gemini-4-neon, and gemini-4-argon", () => {
    for (const model of ["gemini-4-carbon", "gemini-4-neon", "gemini-4-argon"]) {
      const cfg = sanitizeGeminiThinkingConfig(model, "minimal", null);
      assert.deepEqual(cfg, { thinkingLevel: "LOW" }, `Expected LOW for ${model} on minimal`);
      assert.equal("thinkingBudget" in cfg, false, `Expected NO thinkingBudget for ${model}`);
    }
  });

  it("strips conflicting raw thinking fields from upstream gateway payloads", () => {
    const payload = buildUpstreamPayload(
      {
        model: "gemini-2.5-flash",
        messages: [{ role: "user", content: "Hello" }],
        reasoning_effort: "high",
        thinking_level: "high",
        thinkingLevel: "HIGH",
        thinkingBudget: 4096,
        thinkingConfig: { thinkingLevel: "HIGH", thinkingBudget: 4096 }
      },
      "gemini",
      "gemini-2.5-flash"
    );

    assert.equal("thinking_level" in payload, false);
    assert.equal("thinking_budget" in payload, false);
    assert.equal("thinkingLevel" in payload, false);
    assert.equal("thinkingBudget" in payload, false);
    assert.equal("thinkingConfig" in payload, false);
    assert.equal(payload.reasoning_effort, "medium");
  });
});
