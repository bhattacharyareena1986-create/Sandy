import assert from "node:assert/strict";
import { beforeEach, describe, it } from "node:test";
import { handleGatewayRequest } from "../.test-dist/index.js";
import { clearImageCircuitBreakerForTest } from "../.test-dist/image/jobHandler.js";
import {
  clearInIsolateVideoJobStoreOnlyForTest,
  clearVideoJobStoreForTest
} from "../.test-dist/video/jobHandler.js";

const PNG_BYTES = new Uint8Array([
  0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a,
  0x00, 0x00, 0x00, 0x0d, 0x49, 0x48, 0x44, 0x52,
  0x00, 0x00, 0x04, 0x00, 0x00, 0x00, 0x04, 0x00,
  0x08, 0x06, 0x00, 0x00, 0x00, 0x7f, 0x1d, 0x2b
]);

function makeStream(chunks) {
  return new ReadableStream({
    start(controller) {
      for (const chunk of chunks) {
        controller.enqueue(chunk);
      }
      controller.close();
    }
  });
}

function authedReq(path, method = "GET", body = undefined, extraHeaders = {}) {
  const headers = {
    Authorization: "Bearer test-token",
    ...extraHeaders
  };
  if (body !== undefined) {
    headers["Content-Type"] = "application/json";
  }
  return new Request(`https://sandy.example${path}`, {
    method,
    headers,
    body: body !== undefined ? JSON.stringify(body) : undefined
  });
}

describe("P0/P1 Worker Media Fixes Verification", () => {
  beforeEach(() => {
    clearImageCircuitBreakerForTest();
    clearVideoJobStoreForTest();
  });

  it("P0-1: Phoenix ReadableStream and { image: ReadableStream } decode cleanly in /v1/images/generations and /v1/image/generate", async () => {
    const half = Math.floor(PNG_BYTES.length / 2);
    const envRawStream = {
      GATEWAY_CLIENT_TOKEN: "test-token",
      AI: {
        async run() {
          return makeStream([PNG_BYTES.subarray(0, half), PNG_BYTES.subarray(half)]);
        }
      }
    };
    const r1 = await handleGatewayRequest(
      authedReq("/v1/images/generations", "POST", {
        prompt: "Minimalist studio vessel",
        model: "@cf/leonardo/phoenix-1.0",
        strict_model: true
      }),
      envRawStream
    );
    assert.equal(r1.status, 200);
    const j1 = await r1.json();
    assert.equal(j1.mime_type, "image/png");
    assert.ok(j1.data?.[0]?.b64_json);

    const envWrappedStream = {
      GATEWAY_CLIENT_TOKEN: "test-token",
      AI: {
        async run() {
          return { image: makeStream([PNG_BYTES]) };
        }
      }
    };
    const r2 = await handleGatewayRequest(
      authedReq("/v1/image/generate", "POST", {
        prompt: "Studio marble bust",
        model_id: "@cf/leonardo/phoenix-1.0"
      }),
      envWrappedStream
    );
    assert.equal(r2.status, 200);
    const j2 = await r2.json();
    assert.ok(j2.artifacts?.[0]?.b64_json);
  });

  it("P0-3: Auto image routing executes single primary first, falls back sequentially, and caps /v1/images/multi concurrency to 2", async () => {
    const attempts = [];
    const envFallback = {
      GATEWAY_CLIENT_TOKEN: "test-token",
      AI: {
        async run(model) {
          attempts.push(model);
          if (model === "@cf/black-forest-labs/flux-2-dev") {
            throw new Error("Simulated capacity blip");
          }
          return makeStream([PNG_BYTES]);
        }
      }
    };
    const res = await handleGatewayRequest(
      authedReq("/v1/image/generate", "POST", {
        prompt: "Atmospheric mist over mountain river",
        routing_mode: "auto",
        thinking_mode: "HIGH_VISUAL"
      }),
      envFallback
    );
    assert.equal(res.status, 200);
    assert.deepEqual(attempts, [
      "@cf/black-forest-labs/flux-2-dev",
      "@cf/black-forest-labs/flux-2-klein-4b"
    ]);
    const data = await res.json();
    assert.equal(data.model_id, "@cf/black-forest-labs/flux-2-klein-4b");
    assert.equal(data.request_metadata.fallback_used, true);
    assert.equal(data.variants[0].b64_json, undefined);
    assert.equal(data.variants[0].artifact_index, 0);

    let inFlight = 0;
    let maxInFlight = 0;
    const envMulti = {
      GATEWAY_CLIENT_TOKEN: "test-token",
      AI: {
        async run() {
          inFlight += 1;
          if (inFlight > maxInFlight) maxInFlight = inFlight;
          await new Promise((r) => setTimeout(r, 15));
          inFlight -= 1;
          return { image: PNG_BYTES };
        }
      }
    };
    const multiRes = await handleGatewayRequest(
      authedReq("/v1/images/multi", "POST", {
        prompt: "Archipelago aerial shot",
        compare_mode: true,
        models: [
          "@cf/black-forest-labs/flux-2-dev",
          "@cf/black-forest-labs/flux-2-klein-9b",
          "@cf/leonardo/lucid-origin",
          "@cf/black-forest-labs/flux-1-schnell"
        ]
      }),
      envMulti
    );
    assert.equal(multiRes.status, 200);
    assert.ok(maxInFlight <= 2, `Expected max concurrency <= 2, got ${maxInFlight}`);
  });

  it("P0-7: Video jobs survive isolate recycle via KV (TTL 3600) and HMAC job_token; tampered or missing returns 410 JOB_STATE_UNAVAILABLE", async () => {
    const kvStore = new Map();
    const envWithKv = {
      GATEWAY_CLIENT_TOKEN: "test-token",
      FIREBASE_PROJECT_ID: "sandeep-8cde3",
      KLING_API_KEY: "kling_secret_123",
      VIDEO_JOBS_KV: {
        async get(key) {
          return kvStore.get(key) ?? null;
        },
        async put(key, val, opts) {
          kvStore.set(key, { val, opts });
        }
      }
    };

    const createResp = await handleGatewayRequest(
      authedReq("/v1/video/jobs", "POST", {
        prompt: "Dawn lighthouse drone shot",
        provider: "kling",
        duration_sec: 5,
        confirmPaidRender: true,
        maxApprovedCostUsd: 5.0
      }),
      {
        ...envWithKv,
        VIDEO_JOBS_KV: {
          async get(key) {
            const entry = kvStore.get(key);
            return entry ? entry.val : null;
          },
          async put(key, val, opts) {
            kvStore.set(key, { val, opts });
          }
        }
      },
      {
        fetchFn: async () =>
          new Response(JSON.stringify({ data: { task_id: "upstream_k_1", task_status: "submitted" } }), {
            status: 200,
            headers: { "Content-Type": "application/json" }
          })
      }
    );
    assert.equal(createResp.status, 202);
    const created = await createResp.json();
    assert.ok(created.job_token && created.job_token.startsWith("vjt1_"));
    const kvEntry = kvStore.get(`video_job:${created.job_id}`);
    assert.equal(kvEntry?.opts?.expirationTtl, 3600);

    // Clear isolate RAM & KV -> recover via HMAC job_token
    clearInIsolateVideoJobStoreOnlyForTest();
    kvStore.clear();

    const tamperedResp = await handleGatewayRequest(
      authedReq(`/v1/video/jobs/${encodeURIComponent(created.job_id)}`, "GET", undefined, {
        "X-Video-Job-Token": `${created.job_token}tampered`
      }),
      envWithKv
    );
    assert.equal(tamperedResp.status, 410);
    const tamperedJson = await tamperedResp.json();
    assert.equal(tamperedJson.status, "JOB_STATE_UNAVAILABLE");

    const validTokenResp = await handleGatewayRequest(
      authedReq(`/v1/video/jobs/${encodeURIComponent(created.job_id)}`, "GET", undefined, {
        "X-Video-Job-Token": created.job_token
      }),
      envWithKv,
      {
        fetchFn: async () =>
          new Response(JSON.stringify({ data: [{ status: "completed", outputs: [{ url: "https://cdn.example/out.mp4" }] }] }), {
            status: 200,
            headers: { "Content-Type": "application/json" }
          })
      }
    );
    assert.equal(validTokenResp.status, 200);
    const validTokenJson = await validTokenResp.json();
    assert.equal(validTokenJson.status, "AWAITING_UPSCALE_APPROVAL");

    // Completely unknown non-cfj1 job -> 410 JOB_STATE_UNAVAILABLE
    const unknownResp = await handleGatewayRequest(
      authedReq("/v1/video/jobs/cf_free_unknown_12345", "GET"),
      envWithKv
    );
    assert.equal(unknownResp.status, 410);
    const unknownJson = await unknownResp.json();
    assert.equal(unknownJson.status, "JOB_STATE_UNAVAILABLE");
  });
});
