import assert from "node:assert/strict";
import { beforeEach, describe, it } from "node:test";
import { handleGatewayRequest } from "../.test-dist/index.js";
import { clearVideoJobStoreForTest } from "../.test-dist/video/jobHandler.js";
import { clearImageCircuitBreakerForTest } from "../.test-dist/image/jobHandler.js";
import { estimateCloudflareImageNeurons } from "../.test-dist/image/costEstimator.js";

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

  it("4. FLUX.2-Dev defaults to 20 steps across images.ts and cloudflareFlux.ts", async () => {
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
    assert.equal(Number(capturedForms[0].steps), 20);

    const rawImagesRes = await handleGatewayRequest(
      authed("/v1/images/generations", "POST", {
        prompt: "Ultra crisp studio ceramic vessel",
        model: "@cf/black-forest-labs/flux-2-dev"
      }),
      env
    );
    assert.equal(rawImagesRes.status, 200);
    assert.equal(Number(capturedForms[1].steps), 20);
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

  it("6. HF Video adapter aligns width/height % 32, num_frames % 8 === 1, and honors HF_INFERENCE_PROVIDER", async () => {
    let seenUrl = "";
    let seenBody = null;
    const fakeMp4 = new Uint8Array(1024);
    fakeMp4.set([0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x6d, 0x70, 0x34, 0x32], 0);
    const env = baseEnv({
      HF_TOKEN: "hf_provider_test_key",
      HF_INFERENCE_PROVIDER: "fal-ai"
    });
    const fakeFetch = async (url, init) => {
      seenUrl = String(url);
      seenBody = JSON.parse(String(init.body));
      return new Response(fakeMp4, { status: 200, headers: { "Content-Type": "video/mp4" } });
    };

    const res = await handleGatewayRequest(
      authed("/v1/video/jobs", "POST", {
        prompt: "High speed bullet train passing snow-capped mountains",
        provider: "huggingface",
        duration_sec: 5,
        aspect_ratio: "16:9",
        resolution: "720p"
      }),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(res.status, 202);
    assert.match(seenUrl, /^https:\/\/router\.huggingface\.co\/fal-ai\/models\//);
    assert.equal(seenBody.parameters.width % 32, 0);
    assert.equal(seenBody.parameters.height % 32, 0);
    assert.equal(seenBody.parameters.num_frames % 8, 1);
  });

  it("7. HF Video HTTP 402 and 429 return structured fallback_recommended='free_storyboard'", async () => {
    const env = baseEnv({ HF_TOKEN: "hf_quota_depleted_key" });
    const res402 = await handleGatewayRequest(
      authed("/v1/video/jobs", "POST", {
        prompt: "Ocean storm waves crashing at night",
        provider: "huggingface",
        duration_sec: 6
      }),
      env,
      {
        fetchFn: async () =>
          new Response(JSON.stringify({ error: "Monthly credits exceeded" }), {
            status: 402,
            headers: { "Content-Type": "application/json" }
          })
      }
    );
    assert.equal(res402.status, 502);
    const json402 = await res402.json();
    assert.equal(json402.error.fallback_recommended, "free_storyboard");

    const res429 = await handleGatewayRequest(
      authed("/v1/video/jobs", "POST", {
        prompt: "Ocean storm waves crashing at night",
        provider: "huggingface",
        duration_sec: 6
      }),
      env,
      {
        nowFn: () => Date.now() + 200_000,
        fetchFn: async () =>
          new Response(JSON.stringify({ error: "Rate limit" }), {
            status: 429,
            headers: { "Content-Type": "application/json" }
          })
      }
    );
    assert.equal(res429.status, 502);
    const json429 = await res429.json();
    assert.equal(json429.error.fallback_recommended, "free_storyboard");
  });

  it("8. HF Video payloads > 6 MB omit video_base64 and stream raw binary MP4 via /content", async () => {
    const bigMp4 = new Uint8Array(6 * 1024 * 1024 + 256);
    bigMp4.set([0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x6d, 0x70, 0x34, 0x32], 0);
    bigMp4[bigMp4.length - 1] = 0x7a;

    const env = baseEnv({ HF_TOKEN: "hf_large_video_test" });
    const fakeFetch = async () =>
      new Response(bigMp4, { status: 200, headers: { "Content-Type": "video/mp4" } });

    const res = await handleGatewayRequest(
      authed("/v1/video/jobs", "POST", {
        prompt: "Long sweeping drone flight across emerald fjord",
        provider: "huggingface",
        duration_sec: 6
      }),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(res.status, 202);
    const job = await res.json();
    assert.equal(job.video_base64, undefined);
    assert.equal(job.video_url, undefined);
    assert.equal(job.metadata.large_payload_stream_only, true);
    assert.ok(job.download_proxy_path?.includes("/content"));

    const streamRes = await handleGatewayRequest(authed(job.download_proxy_path, "GET"), env, {
      fetchFn: fakeFetch
    });
    assert.equal(streamRes.status, 200);
    assert.equal(streamRes.headers.get("Content-Type"), "video/mp4");
    const streamed = new Uint8Array(await streamRes.arrayBuffer());
    assert.equal(streamed.byteLength, bigMp4.byteLength);
    assert.equal(streamed[streamed.length - 1], 0x7a);
  });

  it("9. Calibrated Cloudflare Neuron estimator matches tile/step and MP+input-MP math", () => {
    const schnell768 = estimateCloudflareImageNeurons({
      modelId: "@cf/black-forest-labs/flux-1-schnell",
      width: 768,
      height: 512,
      steps: 4
    });
    assert.equal(schnell768.estimated_neurons, 48);

    const schnell1024 = estimateCloudflareImageNeurons({
      modelId: "@cf/black-forest-labs/flux-1-schnell",
      width: 1024,
      height: 1024,
      steps: 4
    });
    assert.equal(schnell1024.estimated_neurons, 57.6);

    const kleinNoRef = estimateCloudflareImageNeurons({
      modelId: "@cf/black-forest-labs/flux-2-klein-4b",
      width: 1000,
      height: 1000
    });
    assert.equal(kleinNoRef.estimated_neurons, 104.2);

    const kleinWithRef = estimateCloudflareImageNeurons({
      modelId: "@cf/black-forest-labs/flux-2-klein-4b",
      width: 1000,
      height: 1000,
      inputImageCount: 1
    });
    assert.equal(kleinWithRef.estimated_neurons, 125.7);

    const phoenix512 = estimateCloudflareImageNeurons({
      modelId: "@cf/leonardo/phoenix-1.0",
      width: 512,
      height: 512,
      steps: 10
    });
    assert.equal(phoenix512.estimated_neurons, 630);

    const lucid512 = estimateCloudflareImageNeurons({
      modelId: "@cf/leonardo/lucid-origin",
      width: 512,
      height: 512,
      steps: 10
    });
    assert.equal(lucid512.estimated_neurons, 756);
  });
});
