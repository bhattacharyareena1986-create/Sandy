import { describe, it } from "node:test";
import assert from "node:assert/strict";
import { handleImageGeneration } from "../.test-dist/images.js";

describe("Cloudflare images.ts 150-iteration schema & failover stress suite", () => {
  it("runs 150 requests across all 5 Workers AI models, ref images, seeds, magic-byte MIME, and failover", async () => {
    const models = [
      "@cf/black-forest-labs/flux-2-klein-4b",
      "@cf/black-forest-labs/flux-2-dev",
      "@cf/black-forest-labs/flux-1-schnell",
      "@cf/leonardo/lucid-origin",
      "@cf/leonardo/phoenix-1.0"
    ];
    const jpgBytes = new Uint8Array([0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10]);
    const pngBytes = new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
    const webpBytes = new Uint8Array([0x52, 0x49, 0x46, 0x46, 0x00, 0x00, 0x00, 0x00, 0x57, 0x45, 0x42, 0x50]);
    const refPngB64 = Buffer.from(pngBytes).toString("base64");

    let passed = 0;
    for (let i = 0; i < 150; i++) {
      const requestedModel = models[i % models.length];
      const seed = 1000 + i * 7919;
      const shouldFailFirst = i % 10 === 0;
      const expectedPayloadBytes = i % 3 === 0 ? jpgBytes : i % 3 === 1 ? pngBytes : webpBytes;
      const expectedMime = i % 3 === 0 ? "image/jpeg" : i % 3 === 1 ? "image/png" : "image/webp";

      let callCount = 0;
      const seenCalls = [];
      const mockEnv = {
        AI: {
          async run(model, input) {
            callCount++;
            seenCalls.push({ model, input });
            if (shouldFailFirst && callCount === 1) {
              throw new Error(`Simulated transient failure on ${model}`);
            }
            return expectedPayloadBytes;
          }
        }
      };

      const body = {
        prompt: `Forensic stress prompt #${i}`,
        model: requestedModel,
        width: 1024,
        height: 768,
        steps: 6,
        seed,
        negative_prompt: "blurry, watermark"
      };
      if (requestedModel.includes("flux-2") && i % 2 === 0) {
        body.images = [refPngB64, refPngB64];
      }

      const resp = await handleImageGeneration(body, mockEnv, { returnRawBytes: i % 2 === 1 });
      assert.equal(resp.status, 200, `Unexpected status at iter ${i}`);
      assert.equal(resp.headers.get("X-Sandy-Image-Seed"), String(seed));
      assert.equal(resp.headers.get("X-Sandy-Image-Mime"), expectedMime);

      const usedModel = resp.headers.get("X-Sandy-Image-Model");
      assert.ok(usedModel && usedModel.startsWith("@cf/"));
      if (shouldFailFirst) {
        assert.ok(callCount >= 2, `Expected failover at iter ${i}`);
      } else {
        assert.equal(usedModel, requestedModel);
      }

      // Verify strict model parameter contract for every executed call
      for (const call of seenCalls) {
        if (call.model.includes("flux-2-")) {
          assert.ok(call.input.multipart, `Expected multipart FormData for ${call.model}`);
          assert.ok(call.input.multipart.contentType.includes("multipart/form-data"));
          const text = await new Response(call.input.multipart.body).text();
          assert.ok(text.includes(`name="prompt"`));
          assert.ok(text.includes(`name="seed"`));
          if (call.model.includes("flux-2-dev")) {
            assert.ok(text.includes(`name="steps"`));
          } else {
            assert.ok(!text.includes(`name="steps"`), "flux-2-klein must omit steps");
          }
          if (body.images && body.images.length > 0) {
            assert.ok(text.includes(`name="input_image_0"`));
          }
        } else if (call.model.includes("flux-1-schnell")) {
          assert.equal(call.input.num_steps, undefined, "flux-1-schnell must NOT send num_steps");
          assert.equal(typeof call.input.steps, "number");
          assert.ok(call.input.steps >= 1 && call.input.steps <= 8);
        } else {
          assert.equal(typeof call.input.num_steps, "number");
          assert.equal(call.input.width, 1024);
          assert.equal(call.input.height, 768);
        }
      }

      if (i % 2 === 1) {
        assert.equal(resp.headers.get("Content-Type"), expectedMime);
      } else {
        const json = await resp.json();
        assert.equal(json.mime_type, expectedMime);
        assert.equal(json.seed, seed);
        assert.equal(json.backend_model, usedModel);
        assert.ok(json.data[0].b64_json.length > 0);
      }
      passed++;
    }
    assert.equal(passed, 150);
    console.log(`STRESS_REPORT_CF: images_ts_requests=${passed} failures=0`);
  });
});
