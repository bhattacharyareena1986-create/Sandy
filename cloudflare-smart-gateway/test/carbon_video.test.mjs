import assert from "node:assert/strict";
import { beforeEach, describe, it } from "node:test";
import { handleGatewayRequest } from "../.test-dist/index.js";
import {
  MAX_IN_ISOLATE_JOBS,
  clearInIsolateVideoJobStoreOnlyForTest,
  clearVideoJobStoreForTest,
  getVideoJobStoreEntryForTest,
  getVideoJobStoreSizeForTest,
  setVideoCancelCacheForTest,
  setVideoJobStoreEntryForTest
} from "../.test-dist/video/jobHandler.js";

describe("Carbon Fusion Video Intelligence Engine (Worker Gateway Contract)", () => {
  beforeEach(() => {
    clearVideoJobStoreForTest();
  });

  const baseEnv = {
    GATEWAY_CLIENT_TOKEN: "test-master-token",
    FIREBASE_PROJECT_ID: "sandeep-8cde3"
  };

  it("1. /v1/video/providers returns boolean flags only & never leaks secret keys", async () => {
    const env = {
      ...baseEnv,
      GEMINI_API_KEYS: "AIzaFreeChatOnlyKey",
      GEMINI_OMNI_API_KEY: "AIzaSecretOmniKey999",
      KLING_API_KEY: "kling_secret_xyz_123"
    };
    const resp = await handleGatewayRequest(
      new Request("https://sandy.workers.dev/v1/video/providers", {
        method: "GET",
        headers: { Authorization: "Bearer test-master-token" }
      }),
      env
    );
    assert.equal(resp.status, 200);
    const raw = await resp.text();
    assert.equal(raw.includes("AIzaSecretOmniKey999"), false);
    assert.equal(raw.includes("kling_secret_xyz_123"), false);
    const json = JSON.parse(raw);
    assert.equal(json.free_director_mode_available, true);
    assert.equal(json.has_paid_video_provider, true);
    const omni = json.providers.find((p) => p.provider === "gemini_omni");
    const muse = json.providers.find((p) => p.provider === "meta_muse");
    assert.equal(omni.configured, true);
    assert.equal(muse.configured, false);
  });

  it("2. Defaults to FREE_DIRECTOR_STORYBOARD_MODE with 0 paid video keys and makes 0 paid calls / no fake MP4", async () => {
    const upstreamCalls = [];
    const env = {
      ...baseEnv,
      GROQ_API_KEYS: "gsk_free_chat_only"
    };
    const fakeFetch = async (url) => {
      upstreamCalls.push(String(url));
      return new Response(
        JSON.stringify({
          choices: [
            {
              message: {
                content: JSON.stringify({
                  title: "Bengal Tiger Misty Dawn",
                  continuity_bible: {
                    character_sheets: ["Royal Bengal Tiger with unique amber fur & unbroken shoulder stripes"],
                    creature_or_object_anatomy: ["Muscular stride, articulated paws, breath mist in cool air"],
                    environment_lighting: "Golden dawn mist filtering through Sundarbans mangroves",
                    color_palette: "Warm amber, emerald moss, cool mist blue",
                    lens_and_film_look: "35mm anamorphic T2.0, 24fps film grain"
                  },
                  shots: [
                    {
                      shot_id: 1,
                      duration_sec: 4,
                      camera_movement: "Low tracking push-in",
                      subject_action: "Tiger steps silently from river fog onto muddy bank",
                      physics_constraints: "Splash ripples and curling morning mist",
                      dialogue_with_speaker: "",
                      sfx_and_ambience: "Water lapping and distant jungle birds",
                      transition_to_next: "Match-cut paw step"
                    },
                    {
                      shot_id: 2,
                      duration_sec: 4,
                      camera_movement: "Slow orbit close-up",
                      subject_action: "Tiger locks golden eyes onto horizon and lets out a low breath",
                      physics_constraints: "Whisker micro-motion and condensed breath vapor",
                      dialogue_with_speaker: "",
                      sfx_and_ambience: "Subtle low chest rumble",
                      transition_to_next: "Hold final frame"
                    }
                  ]
                })
              }
            }
          ]
        }),
        { status: 200, headers: { "Content-Type": "application/json" } }
      );
    };

    const planResp = await handleGatewayRequest(
      new Request("https://sandy.workers.dev/v1/video/plan", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-master-token",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          prompt: "<FIRST_FRAME> Royal Bengal tiger walking through Sundarbans morning mist",
          duration_sec: 8,
          aspect_ratio: "16:9"
        })
      }),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(planResp.status, 200);
    const planJson = await planResp.json();
    assert.equal(planJson.mode, "FREE_DIRECTOR_STORYBOARD_MODE");
    assert.equal(planJson.has_paid_video_provider, false);
    assert.equal(planJson.blueprint.compiled_prompts.gemini_omni.includes("<FIRST_FRAME>"), false);
    assert.equal(planJson.cost_matrix.length >= 6, true);

    const jobResp = await handleGatewayRequest(
      new Request("https://sandy.workers.dev/v1/video/jobs", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-master-token",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          prompt: "Royal Bengal tiger walking through Sundarbans morning mist",
          duration_sec: 8,
          aspect_ratio: "16:9",
          blueprint: planJson.blueprint
        })
      }),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(jobResp.status, 200);
    const jobJson = await jobResp.json();
    assert.equal(jobJson.mode, "FREE_DIRECTOR_STORYBOARD_MODE");
    assert.equal(jobJson.provider, "carbon_storyboard");
    assert.equal(jobJson.estimated_cost_usd, 0);
    assert.equal(jobJson.video_url, undefined);
    // Only Groq free chat call occurred in /plan; zero video provider APIs called in /jobs!
    assert.equal(upstreamCalls.length, 1);
    assert.match(upstreamCalls[0], /groq\.com/);
  });

  it("3. Zero-Spend Billing Guard blocks paid dispatch unless confirmPaidRender=true and cost <= cap", async () => {
    let calledUpstream = false;
    const env = { ...baseEnv, KLING_API_KEY: "kling_secret_123" };
    const fakeFetch = async () => {
      calledUpstream = true;
      return new Response("{}", { status: 200 });
    };

    const blockedNoConfirm = await handleGatewayRequest(
      new Request("https://sandy.workers.dev/v1/video/jobs", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-master-token",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          prompt: "Neon cyberpunk rain alley chase",
          provider: "kling",
          duration_sec: 10
        })
      }),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(blockedNoConfirm.status, 402);
    assert.equal(calledUpstream, false);

    const blockedLowCap = await handleGatewayRequest(
      new Request("https://sandy.workers.dev/v1/video/jobs", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-master-token",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          prompt: "Neon cyberpunk rain alley chase",
          provider: "kling",
          duration_sec: 10,
          confirmPaidRender: true,
          maxApprovedCostUsd: 0.05
        })
      }),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(blockedLowCap.status, 402);
    assert.equal(calledUpstream, false);
  });

  it("4. Gemini Omni 1.2 Flash uses /v1beta/interactions, enforces <=10s first+last frame rule, and supports previous_interaction_id edit", async () => {
    const calls = [];
    const env = { ...baseEnv, GEMINI_OMNI_API_KEY: "AIzaOmniPaidSecret777" };
    const fakeFetch = async (url, init) => {
      calls.push({ url: String(url), method: init.method, body: init.body ? JSON.parse(init.body) : null });
      return new Response(
        JSON.stringify({
          id: `inter_${calls.length}`,
          status: "completed",
          steps: [
            {
              type: "model_output",
              content: [{ type: "video", uri: "https://generativelanguage.googleapis.com/v1beta/files/clip.mp4", mime_type: "video/mp4" }]
            }
          ]
        }),
        { status: 200, headers: { "Content-Type": "application/json" } }
      );
    };

    // First+last frame > 10s MUST fail fast without touching Google upstream
    const tooLongFirstLast = await handleGatewayRequest(
      new Request("https://sandy.workers.dev/v1/video/jobs", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-master-token",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          prompt: "Morph day temple to glowing night festival",
          provider: "gemini_omni",
          duration_sec: 14,
          confirmPaidRender: true,
          maxApprovedCostUsd: 5,
          references: [
            { type: "image", role: "first_frame", uri: "https://cdn.example/a.jpg" },
            { type: "image", role: "last_frame", uri: "https://cdn.example/b.jpg" }
          ]
        })
      }),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(tooLongFirstLast.status, 400);
    assert.equal(calls.length, 0);

    // Valid 8s first+last frame draft -> uses Interactions API, gemini-omni-1.2-flash, delivery=uri
    const createOk = await handleGatewayRequest(
      new Request("https://sandy.workers.dev/v1/video/jobs", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-master-token",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          prompt: "<FIRST_FRAME> Morph lotus temple dusk calmly",
          provider: "gemini_omni",
          duration_sec: 8,
          confirmPaidRender: true,
          maxApprovedCostUsd: 2,
          references: [
            { type: "image", role: "first_frame", uri: "https://cdn.example/a.jpg" },
            { type: "image", role: "last_frame", uri: "https://cdn.example/b.jpg" }
          ]
        })
      }),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(createOk.status, 202);
    const createdJob = await createOk.json();
    assert.match(calls[0].url, /\/v1beta\/interactions$/);
    assert.equal(calls[0].body.model, "gemini-omni-1.2-flash");
    assert.equal(calls[0].body.response_format.delivery, "uri");
    assert.equal(calls[0].body.response_format.resolution, "360p");
    assert.equal(calls[0].body.response_format.duration, "8s");
    assert.equal(JSON.stringify(calls[0].body).includes("<FIRST_FRAME>"), false);

    // Conversational edit passes previous_interaction_id
    const editResp = await handleGatewayRequest(
      new Request(`https://sandy.workers.dev/v1/video/jobs/${encodeURIComponent(createdJob.job_id)}/edit`, {
        method: "POST",
        headers: {
          Authorization: "Bearer test-master-token",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          edit_instruction: "Add warm golden fireflies around the petals",
          confirmPaidRender: true,
          maxApprovedCostUsd: 2
        })
      }),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(editResp.status, 202);
    assert.equal(calls[1].body.previous_interaction_id, "inter_1");
  });

  it("5. Meta Muse Video 2 sends JSON only, ignores progress=0 trap while in_progress, and enforces audio/previous_video guard", async () => {
    const calls = [];
    let pollStep = 0;
    const env = { ...baseEnv, META_MUSE_API_KEY: "meta_muse_secret_abc" };
    const fakeFetch = async (url, init) => {
      calls.push({ url: String(url), method: init.method, headers: init.headers, body: init.body });
      if (init.method === "POST") {
        return new Response(JSON.stringify({ id: "muse_vid_42", status: "queued", progress: 0 }), {
          status: 200,
          headers: { "Content-Type": "application/json" }
        });
      }
      pollStep += 1;
      if (pollStep === 1) {
        return new Response(JSON.stringify({ id: "muse_vid_42", status: "in_progress", progress: 0 }), {
          status: 200,
          headers: { "Content-Type": "application/json" }
        });
      }
      return new Response(JSON.stringify({ id: "muse_vid_42", status: "completed", progress: 100 }), {
        status: 200,
        headers: { "Content-Type": "application/json" }
      });
    };

    const badCombo = await handleGatewayRequest(
      new Request("https://sandy.workers.dev/v1/video/jobs", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-master-token",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          prompt: "Continue and Copy the audio from @Audio1 as is",
          provider: "meta_muse",
          duration_sec: 8,
          confirmPaidRender: true,
          maxApprovedCostUsd: 5,
          references: [
            { type: "video", role: "previous_video", uri: "https://cdn.example/prev.mp4", duration_sec: 6, fps: 24, width: 1280, height: 720 }
          ]
        })
      }),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(badCombo.status, 400);
    assert.equal(calls.length, 0);

    const submitOk = await handleGatewayRequest(
      new Request("https://sandy.workers.dev/v1/video/jobs", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-master-token",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          prompt: "A lone astronaut watches a solar eclipse over Martian dunes",
          provider: "meta_muse",
          duration_sec: 10,
          aspect_ratio: "16:9",
          confirmPaidRender: true,
          maxApprovedCostUsd: 2
        })
      }),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(submitOk.status, 202);
    const created = await submitOk.json();
    assert.equal(calls[0].headers["Content-Type"], "application/json");
    assert.ok(created.safety_identifier && created.safety_identifier.length <= 64);

    // First poll: status=in_progress, progress=0 -> RENDERING_FINAL (not stuck queued, not failed)
    const p1 = await handleGatewayRequest(
      new Request(`https://sandy.workers.dev/v1/video/jobs/${encodeURIComponent(created.job_id)}`, {
        method: "GET",
        headers: { Authorization: "Bearer test-master-token" }
      }),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal((await p1.json()).status, "RENDERING_FINAL");

    // Second poll: status=completed -> COMPLETED + download proxy path
    const p2 = await handleGatewayRequest(
      new Request(`https://sandy.workers.dev/v1/video/jobs/${encodeURIComponent(created.job_id)}`, {
        method: "GET",
        headers: { Authorization: "Bearer test-master-token" }
      }),
      env,
      { fetchFn: fakeFetch }
    );
    const j2 = await p2.json();
    assert.equal(j2.status, "COMPLETED");
    assert.match(j2.video_url, /\/videos\/muse_vid_42\/content$/);
    assert.ok(j2.download_proxy_path.includes("/content"));
  });

  it("6. Kling 4.5 2-step draft_id extraction & /promote-draft enforcement + secret redaction", async () => {
    const urls = [];
    const env = { ...baseEnv, KLING_API_KEY: "kling_super_secret_token_987" };
    const fakeFetch = async (url, init) => {
      urls.push({ url: String(url), body: init.body ? JSON.parse(init.body) : null });
      if (String(url).includes("/videos/tasks/")) {
        return new Response(
          JSON.stringify({
            data: [{ status: "completed", outputs: [{ id: "draft_out_77", url: "https://kling.cdn/draft480.mp4" }] }]
          }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      if (String(url).includes("/draft-to-video/kling-4.5-preview")) {
        return new Response(
          JSON.stringify({ task_id: "kling_final_task_88" }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      return new Response(
        JSON.stringify({ data: { task_id: "kling_draft_task_11", outputs: [{ id: "draft_out_77" }] } }),
        { status: 200, headers: { "Content-Type": "application/json" } }
      );
    };

    const draftResp = await handleGatewayRequest(
      new Request("https://sandy.workers.dev/v1/video/jobs", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-master-token",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          prompt: "Dynamic mountain FPV drone dive through waterfall mist",
          provider: "kling",
          duration_sec: 12,
          confirmPaidRender: true,
          maxApprovedCostUsd: 2
        })
      }),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(draftResp.status, 202);
    const draftJob = await draftResp.json();
    assert.equal(urls[0].body.settings.resolution, "480p");

    // Polling completed draft transitions to AWAITING_UPSCALE_APPROVAL with draft_id
    const pollDraft = await handleGatewayRequest(
      new Request(`https://sandy.workers.dev/v1/video/jobs/${encodeURIComponent(draftJob.job_id)}`, {
        method: "GET",
        headers: { Authorization: "Bearer test-master-token" }
      }),
      env,
      { fetchFn: fakeFetch }
    );
    const polledJson = await pollDraft.json();
    assert.equal(polledJson.status, "AWAITING_UPSCALE_APPROVAL");
    assert.equal(polledJson.draft_id, "draft_out_77");

    // Promotion without confirmPaidRender -> blocked 402
    const unconfirmedPromote = await handleGatewayRequest(
      new Request(`https://sandy.workers.dev/v1/video/jobs/${encodeURIComponent(draftJob.job_id)}/promote-draft`, {
        method: "POST",
        headers: {
          Authorization: "Bearer test-master-token",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({ target_resolution: "1080p" })
      }),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(unconfirmedPromote.status, 402);

    // Promotion WITH confirmPaidRender -> calls /draft-to-video/kling-4.5-preview
    const confirmedPromote = await handleGatewayRequest(
      new Request(`https://sandy.workers.dev/v1/video/jobs/${encodeURIComponent(draftJob.job_id)}/promote-draft`, {
        method: "POST",
        headers: {
          Authorization: "Bearer test-master-token",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          target_resolution: "1080p",
          confirmPaidRender: true,
          maxApprovedCostUsd: 3
        })
      }),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(confirmedPromote.status, 202);
    const promoteCall = urls.find((u) => u.url.includes("/draft-to-video/kling-4.5-preview"));
    assert.ok(promoteCall);
    assert.equal(promoteCall.body.draft_id, "draft_out_77");

    // Secret redaction check on Wan 3.0 failure
    const failEnv = { ...baseEnv, DASHSCOPE_API_KEY: "ds_live_secret_55555", DASHSCOPE_REGION: "intl" };
    const failFetch = async () => new Response("Invalid token ds_live_secret_55555 for region", { status: 401 });
    const failResp = await handleGatewayRequest(
      new Request("https://sandy.workers.dev/v1/video/jobs", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-master-token",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          prompt: "Calm alpine river",
          provider: "wan",
          duration_sec: 6,
          confirmPaidRender: true,
          maxApprovedCostUsd: 2
        })
      }),
      failEnv,
      { fetchFn: failFetch }
    );
    assert.equal(failResp.status, 502);
    const failText = await failResp.text();
    assert.equal(failText.includes("ds_live_secret_55555"), false);

    // Stage 5 Audit endpoint works cleanly
    const auditResp = await handleGatewayRequest(
      new Request(`https://sandy.workers.dev/v1/video/jobs/${encodeURIComponent(draftJob.job_id)}/audit`, {
        method: "POST",
        headers: {
          Authorization: "Bearer test-master-token",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({ original_prompt: "FPV waterfall dive", duration_sec: 12 })
      }),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(auditResp.status, 200);
    const auditJson = await auditResp.json();
    assert.ok(auditJson.overall_score >= 70);
  });

  it("7. Video adapters honor *_MODEL_ID env overrides and surface UPSTREAM_MODEL_UNAVAILABLE on 404", async () => {
    const calledUrls = [];
    const env = {
      ...baseEnv,
      VEO_API_KEY: "veo_secret_override_test",
      VEO_MODEL_ID: "veo-3.2-custom-override"
    };
    const notFoundFetch = async (url) => {
      calledUrls.push(String(url));
      return new Response(JSON.stringify({ error: { message: "Model not found" } }), {
        status: 404,
        headers: { "Content-Type": "application/json" }
      });
    };

    const resp = await handleGatewayRequest(
      new Request("https://sandy.workers.dev/v1/video/jobs", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-master-token",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          prompt: "Aerial drone shot over glowing fjords",
          provider: "veo",
          duration_sec: 6,
          confirmPaidRender: true,
          maxApprovedCostUsd: 5
        })
      }),
      env,
      { fetchFn: notFoundFetch }
    );
    assert.equal(resp.status, 502);
    assert.ok(calledUrls[0].includes("veo-3.2-custom-override"));
    const json = await resp.json();
    assert.equal(json.error.code, "UPSTREAM_MODEL_UNAVAILABLE");
    assert.equal(json.error.fallback_recommended, "free_storyboard");
    assert.equal(json.error.model_id, "veo-3.2-custom-override");
  });

  it("8. Unverified preview slugs stay out of auto /v1/video/plan selection until *_MODEL_ID override is set", async () => {
    const fakePlanFetch = async () => {
      throw new Error("Should not hit upstream video APIs during /plan");
    };

    // Case A: KLING_API_KEY present WITHOUT KLING_MODEL_ID -> UNVERIFIED_PREVIEW_SLUG & free storyboard fallback
    const unverifiedEnv = { ...baseEnv, KLING_API_KEY: "kling_key_without_override" };
    const provUnverifiedResp = await handleGatewayRequest(
      new Request("https://sandy.workers.dev/v1/video/providers", {
        method: "GET",
        headers: { Authorization: "Bearer test-master-token" }
      }),
      unverifiedEnv
    );
    assert.equal(provUnverifiedResp.status, 200);
    const provUnverifiedJson = await provUnverifiedResp.json();
    const klingUnverified = provUnverifiedJson.providers.find((p) => p.provider === "kling");
    assert.equal(klingUnverified.configured, true);
    assert.equal(klingUnverified.model_slug_verified, false);
    assert.equal(klingUnverified.availability_status, "UNVERIFIED_PREVIEW_SLUG");

    const planUnverifiedResp = await handleGatewayRequest(
      new Request("https://sandy.workers.dev/v1/video/plan", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-master-token",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          prompt: "Slow aerial shot of misty bamboo forest at sunrise",
          duration_sec: 8,
          aspect_ratio: "16:9"
        })
      }),
      unverifiedEnv,
      { fetchFn: fakePlanFetch }
    );
    assert.equal(planUnverifiedResp.status, 200);
    const planUnverifiedJson = await planUnverifiedResp.json();
    assert.equal(planUnverifiedJson.mode, "FREE_DIRECTOR_STORYBOARD_MODE");
    assert.match(planUnverifiedJson.zero_spend_notice, /unverified|KLING_MODEL_ID|\*_MODEL_ID/i);

    // Case B: KLING_API_KEY + KLING_MODEL_ID override -> CONFIGURED_READY & LIVE_VIDEO_RENDER recommendation
    const verifiedEnv = {
      ...baseEnv,
      KLING_API_KEY: "kling_key_with_override",
      KLING_MODEL_ID: "kling-v2-master"
    };
    const provVerifiedResp = await handleGatewayRequest(
      new Request("https://sandy.workers.dev/v1/video/providers", {
        method: "GET",
        headers: { Authorization: "Bearer test-master-token" }
      }),
      verifiedEnv
    );
    assert.equal(provVerifiedResp.status, 200);
    const provVerifiedJson = await provVerifiedResp.json();
    const klingVerified = provVerifiedJson.providers.find((p) => p.provider === "kling");
    assert.equal(klingVerified.configured, true);
    assert.equal(klingVerified.model_slug_verified, true);
    assert.equal(klingVerified.availability_status, "CONFIGURED_READY");

    const planVerifiedResp = await handleGatewayRequest(
      new Request("https://sandy.workers.dev/v1/video/plan", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-master-token",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          prompt: "Slow aerial shot of misty bamboo forest at sunrise",
          duration_sec: 8,
          aspect_ratio: "16:9"
        })
      }),
      verifiedEnv,
      { fetchFn: fakePlanFetch }
    );
    assert.equal(planVerifiedResp.status, 200);
    const planVerifiedJson = await planVerifiedResp.json();
    assert.equal(planVerifiedJson.mode, "LIVE_VIDEO_RENDER");
    assert.equal(planVerifiedJson.recommended_provider, "kling");
  });

  it("cross-isolate cancel survives cold isolate via caches.default without re-polling upstream", async () => {
    const edgeCacheMap = new Map();
    setVideoCancelCacheForTest({
      async match(key) {
        const stored = edgeCacheMap.get(String(key));
        return stored ? stored.clone() : undefined;
      },
      async put(key, resp) {
        edgeCacheMap.set(String(key), resp.clone());
      }
    });

    let upstreamPollCount = 0;
    const env = {
      ...baseEnv,
      KLING_API_KEY: "kling_test_secret_123"
    };
    const fakeFetch = async (url, init) => {
      const u = String(url);
      if (init?.method === "POST" && u.includes("kling")) {
        return new Response(JSON.stringify({ data: { task_id: "kling_iso_001", task_status: "submitted" } }), {
          status: 200,
          headers: { "Content-Type": "application/json" }
        });
      }
      upstreamPollCount += 1;
      return new Response(JSON.stringify({ data: { task_id: "kling_iso_001", task_status: "processing" } }), {
        status: 200,
        headers: { "Content-Type": "application/json" }
      });
    };

    const createResp = await handleGatewayRequest(
      new Request("https://sandy.workers.dev/v1/video/jobs", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-master-token",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          prompt: "Slow drone pan over neon rain alley",
          provider: "kling",
          duration_sec: 5,
          aspect_ratio: "16:9",
          resolution: "720p",
          confirmPaidRender: true,
          maxApprovedCostUsd: 5.0
        })
      }),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(createResp.status, 202);
    const created = await createResp.json();
    assert.ok(created.job_id.startsWith("cfj1_"));

    const cancelResp = await handleGatewayRequest(
      new Request(`https://sandy.workers.dev/v1/video/jobs/${encodeURIComponent(created.job_id)}/cancel`, {
        method: "POST",
        headers: {
          Authorization: "Bearer test-master-token",
          "Content-Type": "application/json"
        },
        body: "{}"
      }),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(cancelResp.status, 200);
    const cancelled = await cancelResp.json();
    assert.equal(cancelled.status, "CANCELLED");
    assert.ok(cancelled.cancelled_job_token && cancelled.cancelled_job_token.startsWith("cjtx_"));
    assert.equal(edgeCacheMap.size, 1);

    // Simulate cold Isolate B where in-isolate RAM Map is completely empty.
    clearInIsolateVideoJobStoreOnlyForTest();
    assert.equal(getVideoJobStoreSizeForTest(), 0);

    const pollResp = await handleGatewayRequest(
      new Request(`https://sandy.workers.dev/v1/video/jobs/${encodeURIComponent(created.job_id)}`, {
        method: "GET",
        headers: { Authorization: "Bearer test-master-token" }
      }),
      env,
      { fetchFn: fakeFetch }
    );
    assert.equal(pollResp.status, 200);
    const polled = await pollResp.json();
    assert.equal(polled.status, "CANCELLED");
    assert.equal(upstreamPollCount, 0, "Cold isolate MUST NOT re-poll upstream after cancel marker exists");
  });

  it("inIsolateJobStore enforces bounded 256-entry LRU eviction cap", () => {
    const total = MAX_IN_ISOLATE_JOBS + 40;
    for (let i = 0; i < total; i++) {
      setVideoJobStoreEntryForTest({
        job_id: `lru_job_${i}`,
        provider: "carbon_storyboard",
        model_id: "4d-director-blueprint-v1",
        mode: "FREE_DIRECTOR_STORYBOARD_MODE",
        status: "COMPLETED",
        estimated_cost_usd: 0,
        resolution: "720p",
        duration_sec: 8,
        aspect_ratio: "16:9",
        created_at: new Date(1_700_000_000_000 + i).toISOString(),
        updated_at: new Date(1_700_000_000_000 + i).toISOString()
      });
    }
    assert.equal(getVideoJobStoreSizeForTest(), MAX_IN_ISOLATE_JOBS);
    assert.equal(getVideoJobStoreEntryForTest("lru_job_0"), undefined, "Oldest entry must be evicted");
    assert.equal(getVideoJobStoreEntryForTest("lru_job_39"), undefined, "Entries 0..39 must be evicted");
    assert.ok(getVideoJobStoreEntryForTest(`lru_job_${total - 1}`), "Newest entry must remain cached");
  });
});
