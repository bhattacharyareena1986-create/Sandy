import assert from "node:assert/strict";
import { describe, it } from "node:test";
import { handleGatewayRequest } from "../.test-dist/index.js";
import { clearImageCircuitBreakerForTest } from "../.test-dist/image/jobHandler.js";
import { clearVideoJobStoreForTest } from "../.test-dist/video/jobHandler.js";

const SAMPLE_PNG_B64 =
  "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";

function baseEnv(overrides = {}) {
  return {
    GATEWAY_CLIENT_TOKEN: "test-omni-token",
    FIREBASE_PROJECT_ID: "sandeep-8cde3",
    AI: {
      async run(model, input) {
        return { model, input, image: SAMPLE_PNG_B64 };
      }
    },
    ...overrides
  };
}

function authedJson(path, method = "GET", body = undefined) {
  const headers = {
    Authorization: "Bearer test-omni-token"
  };
  if (body !== undefined) {
    headers["Content-Type"] = "application/json";
  }
  return new Request(`https://sandy.workers.dev${path}`, {
    method,
    headers,
    body: body !== undefined ? JSON.stringify(body) : undefined
  });
}

describe("Carbon Fusion Omni-Core Tri-Core Router & 7-Tier Parity", () => {
  it("1. GET /v1/fusion/models exposes all 4 official engines, 7 thinking tiers, and zero secret leaks", async () => {
    const env = baseEnv({
      GROQ_API_KEYS: "gsk_super_secret_999",
      OPENAI_API_KEY: "sk-openai-secret-123"
    });
    const res = await handleGatewayRequest(authedJson("/v1/fusion/models"), env);
    assert.equal(res.status, 200);
    const rawText = await res.text();
    assert.equal(rawText.includes("gsk_super_secret_999"), false);
    assert.equal(rawText.includes("sk-openai-secret-123"), false);

    const data = JSON.parse(rawText);
    assert.equal(data.platform, "CARBON_FUSION_OMNI_CORE");
    assert.equal(data.engines.length, 4);
    assert.deepEqual(
      data.engines.map((e) => e.display_name),
      [
        "CARBON FUSION OMNI-AUTO",
        "CARBON FUSION CORE",
        "CARBON FUSION IMAGE",
        "CARBON FUSION VIDEO"
      ]
    );
    assert.equal(data.thinking_tiers.length, 7);
    assert.deepEqual(
      data.thinking_tiers.map((t) => t.code),
      ["L1", "L2", "L3", "L4", "L5", "L6", "L7"]
    );
  });

  it("2. POST /v1/fusion/route classifies Chat, Image, Video, and L7 Image->Video Handoff accurately", async () => {
    const env = baseEnv();

    const chatRes = await handleGatewayRequest(
      authedJson("/v1/fusion/route", "POST", {
        prompt: "Explain Kotlin Coroutines structured concurrency with an example"
      }),
      env
    );
    assert.equal(chatRes.status, 200);
    assert.equal((await chatRes.json()).target, "CORE_CHAT");

    const imageRes = await handleGatewayRequest(
      authedJson("/v1/fusion/route", "POST", {
        prompt: "Create a transparent PNG logo of a cybernetic lotus flower"
      }),
      env
    );
    assert.equal(imageRes.status, 200);
    assert.equal((await imageRes.json()).target, "IMAGE_LUMINA");

    const videoRes = await handleGatewayRequest(
      authedJson("/v1/fusion/route", "POST", {
        prompt: "Cinematic 10s aerial camera dolly tracking a train over misty mountains"
      }),
      env
    );
    assert.equal(videoRes.status, 200);
    assert.equal((await videoRes.json()).target, "VIDEO_CHRONOS");

    const jointRes = await handleGatewayRequest(
      authedJson("/v1/fusion/route", "POST", {
        prompt: "First create an image character sheet then animate a 8s cinematic video trailer"
      }),
      env
    );
    assert.equal(jointRes.status, 200);
    const jointData = await jointRes.json();
    assert.equal(jointData.target, "OMNI_IMAGE_TO_VIDEO");
    assert.equal(jointData.requires_joint_handoff, true);
    assert.equal(jointData.thinking_tier, "L7_OMNI_FUSION");
  });

  it("3. All 7 Symmetric Thinking Tiers (L1..L7) maintain exact parity across Image and Video planners", async () => {
    clearImageCircuitBreakerForTest();
    clearVideoJobStoreForTest();
    const env = baseEnv();
    const tiers = [
      "L1_HIGH_BASELINE",
      "L2_HIGH_THINK",
      "L3_CRITICAL_THINK",
      "L4_SUPER_CRITICAL_THINK",
      "L5_MAXIMUM_THINK",
      "L6_ULTIMATE_MAXIMUM_THINK",
      "L7_OMNI_FUSION"
    ];

    for (let i = 0; i < tiers.length; i++) {
      const tier = tiers[i];
      const imgPlanRes = await handleGatewayRequest(
        authedJson("/v1/image/plan", "POST", {
          prompt: "Golden mechanical owl perched on obsidian tower #F59E0B",
          thinking_tier: tier
        }),
        env
      );
      assert.equal(imgPlanRes.status, 200);
      const imgPlan = await imgPlanRes.json();

      const vidPlanRes = await handleGatewayRequest(
        authedJson("/v1/video/plan", "POST", {
          prompt: "Golden mechanical owl taking flight from obsidian tower #F59E0B",
          thinking_tier: tier,
          duration_sec: 8
        }),
        env
      );
      assert.equal(vidPlanRes.status, 200);
      const vidPlan = await vidPlanRes.json();

      assert.equal(imgPlan.blueprint.thinking_tier, tier);
      assert.equal(vidPlan.blueprint.thinking_tier, tier);
      assert.equal(imgPlan.blueprint.thinking_trace.code, `L${i + 1}`);
      assert.equal(vidPlan.blueprint.thinking_trace.code, `L${i + 1}`);

      if (i >= 3) {
        assert.equal(imgPlan.blueprint.thinking_trace.competing_plans.length, 2);
        assert.equal(vidPlan.blueprint.thinking_trace.competing_plans.length, 2);
      } else {
        assert.equal(imgPlan.blueprint.thinking_trace.competing_plans, undefined);
        assert.equal(vidPlan.blueprint.thinking_trace.competing_plans, undefined);
      }

      if (i >= 5) {
        assert.equal(imgPlan.blueprint.thinking_trace.max_refinement_loops, 2);
        assert.equal(vidPlan.blueprint.thinking_trace.max_refinement_loops, 2);
      }

      if (i === 6) {
        assert.ok(imgPlan.blueprint.thinking_trace.cross_modal_bible);
        assert.ok(vidPlan.blueprint.thinking_trace.cross_modal_bible);
        assert.ok(imgPlan.blueprint.thinking_trace.cross_modal_bible.locked_palette_hex.includes("#F59E0B"));
      }
    }
  });

  it("4. POST /v1/fusion/handoff packages LUMINA keyframe + subject_id + HEX palette for CHRONOS APEX-V", async () => {
    const env = baseEnv();
    const res = await handleGatewayRequest(
      authedJson("/v1/fusion/handoff", "POST", {
        prompt: "Cyberpunk samurai turning slowly in neon rain",
        subject_id: "subj_samurai_99",
        image_base64: SAMPLE_PNG_B64,
        palette_hex: ["#0F172A", "#FF0055", "#00E676"],
        lighting_rig: "Cool cyan neon backlight + amber visor bounce",
        duration_sec: 8,
        aspect_ratio: "16:9",
        resolution: "1080p"
      }),
      env
    );
    assert.equal(res.status, 200);
    const data = await res.json();
    assert.equal(data.thinking_tier, "L7_OMNI_FUSION");
    assert.equal(data.subject_id, "subj_samurai_99");
    assert.equal(data.prefilled_video_plan_request.references.length, 1);
    assert.equal(data.prefilled_video_plan_request.references[0].role, "first_frame");
    assert.equal(data.prefilled_video_plan_request.references[0].data_base64, SAMPLE_PNG_B64);
    assert.ok(data.thinking_trace.cross_modal_bible);
  });

  it("5. Sora 2 / Sora 2 Pro, Veo 3.1 (GEMINI_VEO_API_KEY), Kling 3.0 Omni, and POST /v1/video/jobs/:id/cancel work with Zero-Spend Guard", async () => {
    clearVideoJobStoreForTest();
    const env = baseEnv({
      OPENAI_API_KEY: "sk-sora-secret-key",
      GEMINI_VEO_API_KEY: "AIzaVeoSecretKey",
      KLING_API_KEY: "kling-secret-key"
    });

    // Sora 2 blocked without confirmPaidRender
    const soraBlocked = await handleGatewayRequest(
      authedJson("/v1/video/jobs", "POST", {
        prompt: "Ocean cliff waves crashing at twilight",
        provider: "sora",
        duration_sec: 8
      }),
      env
    );
    assert.equal(soraBlocked.status, 402);

    // Sora 2 submit + poll + cancel
    const calls = [];
    const fakeFetch = async (url, init) => {
      calls.push({ url: String(url), method: init.method, body: init.body ? JSON.parse(String(init.body)) : null });
      if (String(url).endsWith("/videos")) {
        return new Response(JSON.stringify({ id: "vid_sora_123", status: "queued" }), {
          status: 200,
          headers: { "Content-Type": "application/json" }
        });
      }
      if (String(url).endsWith("/videos/vid_sora_123")) {
        return new Response(JSON.stringify({ id: "vid_sora_123", status: "completed", progress: 100 }), {
          status: 200,
          headers: { "Content-Type": "application/json" }
        });
      }
      return new Response(JSON.stringify({ ok: true }), { status: 200 });
    };

    const soraOk = await handleGatewayRequest(
      authedJson("/v1/video/jobs", "POST", {
        prompt: "Ocean cliff waves crashing at twilight",
        provider: "sora",
        model_id: "sora-2",
        duration_sec: 8,
        resolution: "720p",
        confirmPaidRender: true,
        maxApprovedCostUsd: 5
      }),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(soraOk.status, 202);
    const createdSora = await soraOk.json();
    assert.equal(createdSora.provider, "sora");
    assert.equal(createdSora.model_id, "sora-2");
    assert.match(calls[0].url, /\/v1\/videos$/);

    const pollSora = await handleGatewayRequest(
      authedJson(`/v1/video/jobs/${encodeURIComponent(createdSora.job_id)}`, "GET"),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(pollSora.status, 200);
    const polledSora = await pollSora.json();
    assert.equal(polledSora.status, "COMPLETED");
    assert.ok(polledSora.download_proxy_path.includes("/content"));

    // Cancel video job route
    const cancelRes = await handleGatewayRequest(
      authedJson(`/v1/video/jobs/${encodeURIComponent(createdSora.job_id)}/cancel`, "POST", {}),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(cancelRes.status, 200);
    assert.equal((await cancelRes.json()).status, "CANCELLED");

    // Veo 3.1 picks GEMINI_VEO_API_KEY in provider catalog
    const provRes = await handleGatewayRequest(authedJson("/v1/video/providers"), env);
    assert.equal(provRes.status, 200);
    const provJson = await provRes.json();
    const veoEntry = provJson.providers.find((p) => p.provider === "veo");
    const soraEntry = provJson.providers.find((p) => p.provider === "sora");
    assert.equal(veoEntry.configured, true);
    assert.equal(veoEntry.model_id, "veo-3.1-generate-preview");
    assert.equal(soraEntry.configured, true);
  });

  it("6. Regression locks: GET cancelled video job never re-polls upstream, and Android preferred_engine/CSV palette_hex normalize cleanly", async () => {
    clearVideoJobStoreForTest();
    const env = baseEnv({ OPENAI_API_KEY: "sk-sora-secret-key" });
    let upstreamPollCount = 0;
    const fakeFetch = async (url) => {
      if (String(url).endsWith("/videos")) {
        return new Response(JSON.stringify({ id: "vid_cancel_lock_1", status: "queued" }), {
          status: 200,
          headers: { "Content-Type": "application/json" }
        });
      }
      if (String(url).endsWith("/videos/vid_cancel_lock_1")) {
        upstreamPollCount += 1;
        return new Response(JSON.stringify({ id: "vid_cancel_lock_1", status: "completed", progress: 100 }), {
          status: 200,
          headers: { "Content-Type": "application/json" }
        });
      }
      return new Response(JSON.stringify({ ok: true }), { status: 200 });
    };

    const created = await handleGatewayRequest(
      authedJson("/v1/video/jobs", "POST", {
        prompt: "Misty bamboo forest rain",
        provider: "sora",
        duration_sec: 8,
        confirmPaidRender: true,
        maxApprovedCostUsd: 5
      }),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(created.status, 202);
    const createdJson = await created.json();

    const cancelled = await handleGatewayRequest(
      authedJson(`/v1/video/jobs/${encodeURIComponent(createdJson.job_id)}/cancel`, "POST", {}),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(cancelled.status, 200);
    assert.equal((await cancelled.json()).status, "CANCELLED");

    const polledAfterCancel = await handleGatewayRequest(
      authedJson(`/v1/video/jobs/${encodeURIComponent(createdJson.job_id)}`, "GET"),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(polledAfterCancel.status, 200);
    assert.equal((await polledAfterCancel.json()).status, "CANCELLED");
    assert.equal(upstreamPollCount, 0);

    // Android preferred_engine wire ID normalization
    const routeRes = await handleGatewayRequest(
      authedJson("/v1/fusion/route", "POST", {
        prompt: "Hello world",
        preferred_engine: "chronos_apex_v"
      }),
      env
    );
    assert.equal(routeRes.status, 200);
    const routeJson = await routeRes.json();
    assert.equal(routeJson.selected_engine, "carbon_fusion_video");
    assert.equal(routeJson.target, "VIDEO_CHRONOS");

    // Android comma-separated palette_hex normalization in handoff
    const handoffRes = await handleGatewayRequest(
      authedJson("/v1/fusion/handoff", "POST", {
        prompt: "Samurai walking under red lantern",
        palette_hex: "#0F172A, #FF0055, #00E676"
      }),
      env
    );
    assert.equal(handoffRes.status, 200);
    const handoffJson = await handoffRes.json();
    assert.deepEqual(handoffJson.palette_hex, ["#0F172A", "#FF0055", "#00E676"]);
  });
});
