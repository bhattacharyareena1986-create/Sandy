import assert from "node:assert/strict";
import { beforeEach, describe, it } from "node:test";
import { handleGatewayRequest } from "../.test-dist/index.js";
import { clearVideoJobStoreForTest } from "../.test-dist/video/jobHandler.js";
import { clearImageCircuitBreakerForTest } from "../.test-dist/image/jobHandler.js";

const SAMPLE_PNG_B64 =
  "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";

describe("CHRONOS APEX-V & LUMINA APEX-X Gateway Overhaul Verification", () => {
  beforeEach(() => {
    clearVideoJobStoreForTest();
    clearImageCircuitBreakerForTest();
  });

  const baseEnv = (overrides = {}) => ({
    GATEWAY_CLIENT_TOKEN: "test-apex-token",
    FIREBASE_PROJECT_ID: "sandeep-8cde3",
    AI: {
      async run(model, input) {
        return { model, input, image: SAMPLE_PNG_B64 };
      }
    },
    ...overrides
  });

  const authed = (path, method = "GET", body = undefined) =>
    new Request(`https://sandy.workers.dev${path}`, {
      method,
      headers: {
        Authorization: "Bearer test-apex-token",
        ...(body !== undefined ? { "Content-Type": "application/json" } : {})
      },
      body: body !== undefined ? JSON.stringify(body) : undefined
    });

  it("1. HF_TOKEN Lightricks/LTX-2.5 free neural video renders at $0.00 without 402 block and streams MP4 via /content", async () => {
    const fakeMp4 = new Uint8Array(1024);
    fakeMp4.set([0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x6d, 0x70, 0x34, 0x32], 0);
    let seenUrl = "";
    const env = baseEnv({ HF_TOKEN: "hf_secret_abc_999" });
    const fakeFetch = async (url) => {
      seenUrl = String(url);
      return new Response(fakeMp4, {
        status: 200,
        headers: { "Content-Type": "video/mp4" }
      });
    };

    const res = await handleGatewayRequest(
      authed("/v1/video/jobs", "POST", {
        prompt: "A golden Bengal tiger walking through sunlit forest mist",
        provider: "huggingface",
        duration_sec: 8,
        include_audio: true
      }),
      env,
      { fetchFn: fakeFetch }
    );

    assert.equal(res.status, 202);
    assert.match(seenUrl, /Lightricks\/LTX-2\.5/);
    const job = await res.json();
    assert.equal(job.provider, "huggingface");
    assert.equal(job.engine_tier, "NEURAL_VIDEO_TRUE_MOTION");
    assert.equal(job.status, "COMPLETED");
    assert.equal(job.estimated_cost_usd, 0);
    assert.ok(job.video_base64 && job.video_base64.length > 0);
    assert.ok(job.download_proxy_path?.includes("/content"));

    const contentRes = await handleGatewayRequest(authed(job.download_proxy_path, "GET"), env, { fetchFn: fakeFetch });
    assert.equal(contentRes.status, 200);
    assert.equal(contentRes.headers.get("Content-Type"), "video/mp4");
    const streamed = new Uint8Array(await contentRes.arrayBuffer());
    assert.deepEqual(Array.from(streamed), Array.from(fakeMp4));
  });

  it("2. Veo 3.1 GA replaces retired preview slug and handles explicit override cleanly", async () => {
    const calledUrls = [];
    const env = baseEnv({ GEMINI_VEO_API_KEY: "veo_test_key" });
    const fakeFetch = async (url) => {
      calledUrls.push(String(url));
      return new Response(JSON.stringify({ name: "operations/veo-op-1" }), {
        status: 200,
        headers: { "Content-Type": "application/json" }
      });
    };

    const res = await handleGatewayRequest(
      authed("/v1/video/jobs", "POST", {
        prompt: "Mountain eagle soaring through alpine clouds",
        provider: "veo",
        model_id: "veo-3.1-generate-preview",
        duration_sec: 8,
        confirmPaidRender: true,
        maxApprovedCostUsd: 5
      }),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(res.status, 202);
    const job = await res.json();
    assert.equal(job.model_id, "veo-3.1-generate-001");
    assert.ok(calledUrls[0].includes("veo-3.1-generate-001:predictLongRunning"));
    assert.equal(calledUrls[0].includes("veo-3.1-generate-preview"), false);
  });

  it("3. Director Brain supports 60s duration and full 12,000-char prompt retention without 2,000-char truncation", async () => {
    const marker = "END_MARKER_UNTRUNCATED_SCENE_99";
    const longPrompt = ("Cinematic tracking camera across emerald valley with misty waterfall " + "word ".repeat(45)).repeat(18) + marker;
    assert.ok(longPrompt.length > 4500 && longPrompt.length < 11500);

    const res = await handleGatewayRequest(
      authed("/v1/video/plan", "POST", {
        prompt: longPrompt,
        duration_sec: 60,
        aspect_ratio: "16:9"
      }),
      baseEnv({ HF_TOKEN: "hf_token_ready" })
    );
    assert.equal(res.status, 200);
    const data = await res.json();
    assert.equal(data.blueprint.target_duration_sec, 60);
    assert.equal(data.mode, "LIVE_VIDEO_RENDER");
    assert.ok(data.blueprint.compiled_prompts.gemini_omni.includes(marker));
    assert.ok(data.blueprint.compiled_prompts.huggingface.includes(marker));
  });

  it("4. FLUX.2-Dev defaults to 26 steps (24-28 range) across images.ts and cloudflareFlux.ts", async () => {
    const capturedForms = [];
    const env = baseEnv({
      AI: {
        async run(model, input) {
          if (input && typeof input === "object" && "multipart" in input) {
            const form = await new Response(input.multipart.body, {
              headers: { "Content-Type": input.multipart.contentType }
            }).formData();
            capturedForms.push({ model, steps: form.get("steps") });
          }
          return { image: SAMPLE_PNG_B64 };
        }
      }
    });

    const res = await handleGatewayRequest(
      authed("/v1/image/generate", "POST", {
        prompt: "Editorial portrait with 85mm studio key light",
        routing_mode: "cf_flux2_dev",
        aspect_ratio: "1:1"
      }),
      env
    );
    assert.equal(res.status, 200);
    assert.equal(capturedForms.length, 1);
    assert.equal(capturedForms[0].model, "@cf/black-forest-labs/flux-2-dev");
    assert.equal(Number(capturedForms[0].steps), 26);

    const rawImagesRes = await handleGatewayRequest(
      authed("/v1/images/generations", "POST", {
        prompt: "Ultra crisp studio ceramic vessel",
        model: "@cf/black-forest-labs/flux-2-dev"
      }),
      env
    );
    assert.equal(rawImagesRes.status, 200);
    assert.equal(Number(capturedForms[1].steps), 26);
  });

  it("5. Physical Material PBR Prompt Compiler enriches Ultra Marine Blue Paper with cellulose weave, 3D curl, 35-deg light & hex calibration", async () => {
    const res = await handleGatewayRequest(
      authed("/v1/image/plan", "POST", {
        prompt: "Ultra Marine Blue Paper",
        thinking_tier: "L5_MAXIMUM_THINK"
      }),
      baseEnv()
    );
    assert.equal(res.status, 200);
    const data = await res.json();
    const compiled = data.blueprint.compiled_prompts.cloudflare_flux;
    assert.match(compiled, /#120A8F|#1D39C4/i);
    assert.match(compiled, /cellulose|cotton-rag/i);
    assert.match(compiled, /35-degree|raking/i);
    assert.match(compiled, /curvature|deckled/i);
  });
});
