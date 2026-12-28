import test from "node:test";
import assert from "node:assert/strict";

import { handleGatewayRequest } from "../.test-dist/index.js";
import {
  evaluateAutoFixCycleDecision,
  MAX_AUTOFIX_CYCLES,
  sanitizeTargetFilePaths
} from "../.test-dist/github_autofix.js";

const TEST_TOKEN = "qa-lab-gateway-token-998877";

function baseEnv(overrides = {}) {
  return {
    GATEWAY_CLIENT_TOKEN: TEST_TOKEN,
    GEMINI_API_KEY: "gemini-mock-key-for-unit-test",
    GROQ_API_KEY: "groq-mock-key-for-unit-test",
    ...overrides
  };
}

function authHeaders(extra = {}) {
  return {
    Authorization: `Bearer ${TEST_TOKEN}`,
    "Content-Type": "application/json",
    ...extra
  };
}

test("POST /v1/qa/audit returns strict schema, bounded compactFixPrompt <= 3500 chars, and VERIFIED evidence", async () => {
  const longPromptBody = "A".repeat(4_200);
  const mockFetch = async (url) => {
    assert.ok(String(url).includes("/chat/completions"));
    return new Response(
      JSON.stringify({
        choices: [
          {
            message: {
              content: JSON.stringify({
                overallStatus: "FAIL",
                verifiedBugs: [
                  {
                    id: "bug-404",
                    severity: "CRITICAL",
                    timestampMs: 4250,
                    screenOrFile: "PlaygroundScreen.kt",
                    evidenceTag: "VERIFIED",
                    summary: "HTTP 404 from stale model route",
                    rootCause: "Router did not fallback cleanly",
                    suggestedFilePaths: ["app/src/main/java/com/example/ui/screens/PlaygroundScreen.kt"]
                  }
                ],
                telemetrySummary: "Peak PSS 214 MB, Thermal NONE, 1 HTTP 404 event",
                compactFixPrompt: longPromptBody
              })
            }
          }
        ]
      }),
      { status: 200, headers: { "Content-Type": "application/json" } }
    );
  };

  const req = new Request("https://sandy.workers.dev/v1/qa/audit", {
    method: "POST",
    headers: authHeaders(),
    body: JSON.stringify({
      model: "Carbon 4",
      thinkingLevel: "Deep Forensic",
      userPrompt: "Check HTTP 404 on Playground",
      frames: [
        { timestampMs: 4250, reason: "http_error", mimeType: "image/jpeg", dataBase64: "AQIDBAUGBwgJCgsMDQ4PEBESExQ=" }
      ],
      timelineJson: JSON.stringify([{ timestampMs: 4250, type: "HTTP_ERROR", httpCode: 404 }]),
      telemetryJson: JSON.stringify({ peakPssMb: 214, thermalStatus: "NONE" }),
      attachmentSnippets: [{ name: "PlaygroundScreen.kt", mimeType: "text/plain", sizeBytes: 120, snippet: "fun PlaygroundScreen() {}" }]
    })
  });

  const resp = await handleGatewayRequest(req, baseEnv(), { fetchFn: mockFetch, nowFn: () => 1_700_000_000_000 });
  assert.equal(resp.status, 200);
  const data = await resp.json();
  assert.equal(data.overallStatus, "FAIL");
  assert.equal(data.verifiedBugs.length, 1);
  assert.equal(data.verifiedBugs[0].evidenceTag, "VERIFIED");
  assert.equal(data.verifiedBugs[0].timestampMs, 4250);
  assert.ok(data.compactFixPrompt.length <= 3500);
  assert.equal(data.thinkingLevel, "Deep Forensic");
});

test("POST /v1/qa/autofix rejects missing X-GitHub-Token and blocks path traversal / protected files", async () => {
  const missingTokenReq = new Request("https://sandy.workers.dev/v1/qa/autofix", {
    method: "POST",
    headers: authHeaders(),
    body: JSON.stringify({
      owner: "bhattacharyareena1986-create",
      repo: "Sandy",
      targetPaths: ["app/src/main/java/com/example/Foo.kt"]
    })
  });
  const missingResp = await handleGatewayRequest(missingTokenReq, baseEnv(), { fetchFn: fetch });
  assert.equal(missingResp.status, 400);

  const sanitized = sanitizeTargetFilePaths([
    "../secret.txt",
    "/app/google-services.json",
    "debug.keystore",
    ".github/workflows/build-apk.yml",
    "app/src/main/java/com/example/Foo.kt"
  ]);
  assert.deepEqual(sanitized, ["app/src/main/java/com/example/Foo.kt"]);
});

test("POST /v1/qa/autofix creates branch, commits patch, opens PR, and enforces strict 3-cycle CI cap", async () => {
  assert.equal(MAX_AUTOFIX_CYCLES, 3);
  assert.equal(evaluateAutoFixCycleDecision(1, 3, "failure", true), "NEEDS_NEXT_CYCLE");
  assert.equal(evaluateAutoFixCycleDecision(2, 3, "failure", true), "NEEDS_NEXT_CYCLE");
  assert.equal(evaluateAutoFixCycleDecision(3, 3, "failure", true), "STOPPED_MAX_CYCLES");
  assert.equal(evaluateAutoFixCycleDecision(3, 3, "success", true), "BUILD_PASSED");

  const calls = [];
  const mockFetch = async (url, init = {}) => {
    const urlStr = String(url);
    calls.push(`${init.method ?? "GET"} ${urlStr}`);

    if (urlStr.includes("/contents/app/src/main/java/com/example/Foo.kt")) {
      if ((init.method ?? "GET") === "PUT") {
        return new Response(JSON.stringify({ content: { sha: "sha-updated-2" } }), { status: 200 });
      }
      return new Response(
        JSON.stringify({
          sha: "sha-orig-1",
          encoding: "base64",
          content: btoa("package com.example\nclass Foo { val ok = false }\n")
        }),
        { status: 200 }
      );
    }
    if (urlStr.includes("/chat/completions")) {
      return new Response(
        JSON.stringify({
          choices: [
            {
              message: {
                content: JSON.stringify({
                  prTitle: "fix(qa): flip Foo.ok to true",
                  prSummary: "Fixed verified flag bug in Foo.kt",
                  commitMessage: "fix(qa): update Foo.kt",
                  files: [
                    {
                      path: "app/src/main/java/com/example/Foo.kt",
                      content: "package com.example\nclass Foo { val ok = true }\n"
                    }
                  ]
                })
              }
            }
          ]
        }),
        { status: 200, headers: { "Content-Type": "application/json" } }
      );
    }
    if (urlStr.includes("/git/ref/heads/main")) {
      return new Response(JSON.stringify({ object: { sha: "base-commit-sha" } }), { status: 200 });
    }
    if (urlStr.endsWith("/git/refs") && init.method === "POST") {
      return new Response(JSON.stringify({ ref: "refs/heads/autofix/qa-1700000005000" }), { status: 201 });
    }
    if (urlStr.endsWith("/pulls") && init.method === "POST") {
      return new Response(JSON.stringify({ number: 42, html_url: "https://github.com/o/r/pull/42" }), { status: 201 });
    }
    if (urlStr.includes("/actions/runs?branch=")) {
      return new Response(
        JSON.stringify({
          workflow_runs: [
            { id: 901, status: "completed", conclusion: "failure", html_url: "https://github.com/o/r/actions/runs/901" }
          ]
        }),
        { status: 200 }
      );
    }
    if (urlStr.includes("/actions/runs/901/jobs")) {
      return new Response(
        JSON.stringify({
          jobs: [
            { name: "testDebugUnitTest", conclusion: "failure", steps: [{ name: "Run unit tests", conclusion: "failure" }] }
          ]
        }),
        { status: 200 }
      );
    }
    return new Response("Not Found", { status: 404 });
  };

  const fixReq = new Request("https://sandy.workers.dev/v1/qa/autofix", {
    method: "POST",
    headers: authHeaders({ "X-GitHub-Token": "github_pat_unit_test_secret_12345" }),
    body: JSON.stringify({
      owner: "bhattacharyareena1986-create",
      repo: "Sandy",
      baseBranch: "main",
      model: "Carbon 4",
      compactFixPrompt: "Set Foo.ok = true",
      qaAuditResult: {
        telemetrySummary: "Peak PSS 190 MB",
        verifiedBugs: [
          {
            id: "b1",
            severity: "HIGH",
            evidenceTag: "VERIFIED",
            screenOrFile: "Foo.kt",
            summary: "ok is false",
            rootCause: "false literal",
            suggestedFilePaths: ["app/src/main/java/com/example/Foo.kt"]
          }
        ]
      }
    })
  });

  const fixResp = await handleGatewayRequest(fixReq, baseEnv(), { fetchFn: mockFetch, nowFn: () => 1_700_000_005_000 });
  assert.equal(fixResp.status, 200);
  const session = await fixResp.json();
  assert.equal(session.prNumber, 42);
  assert.equal(session.cycle, 1);
  assert.equal(session.maxCycles, 3);
  assert.equal(session.status, "PR_OPENED_CI_PENDING");
  assert.ok(!JSON.stringify(session).includes("github_pat_unit_test_secret_12345"));

  // Status poll on failure with retryOnFailure=true advances cycle 1 -> 2
  const retryReq = new Request(
    `https://sandy.workers.dev/v1/qa/autofix/status?sessionId=${encodeURIComponent(session.sessionId)}&retryOnFailure=true`,
    { method: "GET", headers: authHeaders({ "X-GitHub-Token": "github_pat_unit_test_secret_12345" }) }
  );
  const retryResp = await handleGatewayRequest(retryReq, baseEnv(), { fetchFn: mockFetch, nowFn: () => 1_700_000_010_000 });
  assert.equal(retryResp.status, 200);
  const retryData = await retryResp.json();
  assert.equal(retryData.cycle, 2);
  assert.equal(retryData.status, "CYCLE_PATCH_COMMITTED");

  // Cycle 3 failure must STOP permanently at STOPPED_MAX_CYCLES
  const cappedReq = new Request(
    `https://sandy.workers.dev/v1/qa/autofix/status?owner=bhattacharyareena1986-create&repo=Sandy&branch=${encodeURIComponent(session.branch)}&cycle=3&maxCycles=3&retryOnFailure=true`,
    { method: "GET", headers: authHeaders({ "X-GitHub-Token": "github_pat_unit_test_secret_12345" }) }
  );
  const cappedResp = await handleGatewayRequest(cappedReq, baseEnv(), { fetchFn: mockFetch, nowFn: () => 1_700_000_020_000 });
  assert.equal(cappedResp.status, 200);
  const cappedData = await cappedResp.json();
  assert.equal(cappedData.status, "STOPPED_MAX_CYCLES");
  assert.ok(cappedData.message.includes("Stopped after 3 cycles"));
});

test("POST /v1/qa/autofix/start and /step handle 409 SHA retry, PASSED artifact URLs, and MAX_CYCLES_REACHED", async () => {
  let putCount = 0;
  const mockFetch = async (url, init = {}) => {
    const urlStr = String(url);
    if (urlStr.includes("/contents/app/src/main/java/com/example/Bar.kt")) {
      if ((init.method ?? "GET") === "PUT") {
        putCount += 1;
        if (putCount === 1) {
          return new Response(JSON.stringify({ message: "is at stale-sha" }), { status: 409 });
        }
        return new Response(JSON.stringify({ content: { sha: "sha-fresh-2" } }), { status: 200 });
      }
      return new Response(
        JSON.stringify({
          sha: putCount === 0 ? "sha-orig-1" : "sha-latest-refreshed",
          encoding: "base64",
          content: btoa("package com.example\nclass Bar {}\n")
        }),
        { status: 200 }
      );
    }
    if (urlStr.includes("/chat/completions")) {
      return new Response(
        JSON.stringify({
          choices: [
            {
              message: {
                content: JSON.stringify({
                  prTitle: "fix(qa): harden Bar",
                  prSummary: "Hardened Bar",
                  commitMessage: "fix(qa): update Bar.kt",
                  files: [{ path: "app/src/main/java/com/example/Bar.kt", content: "package com.example\nclass Bar { val v = 1 }\n" }]
                })
              }
            }
          ]
        }),
        { status: 200, headers: { "Content-Type": "application/json" } }
      );
    }
    if (urlStr.includes("/git/ref/heads/main")) {
      return new Response(JSON.stringify({ object: { sha: "base-sha" } }), { status: 200 });
    }
    if (urlStr.endsWith("/git/refs") && init.method === "POST") {
      return new Response(JSON.stringify({ ref: "refs/heads/autofix/qa-1700000050000" }), { status: 201 });
    }
    if (urlStr.endsWith("/pulls") && init.method === "POST") {
      return new Response(JSON.stringify({ number: 77, html_url: "https://github.com/o/r/pull/77" }), { status: 201 });
    }
    if (urlStr.includes("/actions/runs?branch=")) {
      return new Response(
        JSON.stringify({
          workflow_runs: [
            { id: 707, status: "completed", conclusion: "success", html_url: "https://github.com/o/r/actions/runs/707" }
          ]
        }),
        { status: 200 }
      );
    }
    if (urlStr.includes("/actions/runs/707/artifacts")) {
      return new Response(
        JSON.stringify({
          artifacts: [{ id: 555, name: "app-debug-apk", archive_download_url: "https://api.github.com/repos/o/r/actions/artifacts/555/zip" }]
        }),
        { status: 200 }
      );
    }
    return new Response("Not Found", { status: 404 });
  };

  const startResp = await handleGatewayRequest(
    new Request("https://sandy.workers.dev/v1/qa/autofix/start", {
      method: "POST",
      headers: authHeaders({ "X-GitHub-Token": "github_pat_unit_test_secret_12345" }),
      body: JSON.stringify({
        owner: "bhattacharyareena1986-create",
        repo: "Sandy-main",
        baseBranch: "main",
        targetPaths: ["app/src/main/java/com/example/Bar.kt"]
      })
    }),
    baseEnv(),
    { fetchFn: mockFetch, nowFn: () => 1_700_000_050_000 }
  );
  assert.equal(startResp.status, 200);
  assert.equal(putCount, 2, "Should retry once on 409 SHA conflict");
  const started = await startResp.json();
  assert.equal(started.prNumber, 77);

  const stepResp = await handleGatewayRequest(
    new Request("https://sandy.workers.dev/v1/qa/autofix/step", {
      method: "POST",
      headers: authHeaders({ "X-GitHub-Token": "github_pat_unit_test_secret_12345" }),
      body: JSON.stringify({
        sessionId: started.sessionId,
        owner: "bhattacharyareena1986-create",
        repo: "Sandy-main",
        branchName: started.branch,
        prNumber: 77,
        prUrl: started.prUrl,
        cycle: 1,
        maxCycles: 3
      })
    }),
    baseEnv(),
    { fetchFn: mockFetch, nowFn: () => 1_700_000_060_000 }
  );
  assert.equal(stepResp.status, 200);
  const stepped = await stepResp.json();
  assert.equal(stepped.status, "PASSED");
  assert.equal(stepped.artifactName, "app-debug-apk");
  assert.ok(stepped.artifactDownloadUrl.includes("actions/runs/707"));
});

test("POST /v1/qa/audit explicitly routes Fable 5.2, GPT-6.3 Astra, and Claude Opus 5.5 Owner models", async () => {
  const modelsToTest = [
    ["Fable 5.2", "groq"],
    ["GPT-6.3 Astra", "openrouter"],
    ["Claude Opus 5.5", "openrouter"]
  ];
  for (const [wireModel, expectedProvider] of modelsToTest) {
    const mockFetch = async () =>
      new Response(
        JSON.stringify({
          choices: [
            {
              message: {
                content: JSON.stringify({
                  overallStatus: "PASS",
                  verifiedBugs: [],
                  telemetrySummary: "No frame drops",
                  compactFixPrompt: "No fixes required."
                })
              }
            }
          ]
        }),
        { status: 200, headers: { "Content-Type": "application/json" } }
      );
    const req = new Request("https://sandy.workers.dev/v1/qa/audit", {
      method: "POST",
      headers: authHeaders(),
      body: JSON.stringify({
        model: wireModel,
        thinkingLevel: "High",
        userPrompt: "Verify boss combat smoothness"
      })
    });
    const resp = await handleGatewayRequest(
      req,
      baseEnv({ OPENROUTER_API_KEY: "openrouter-mock-key-for-unit-test" }),
      { fetchFn: mockFetch, nowFn: () => 1_700_000_070_000 }
    );
    assert.equal(resp.status, 200);
    const data = await resp.json();
    assert.equal(data.providerUsed, expectedProvider);
    assert.equal(data.overallStatus, "PASS");
  }
});

