/**
 * Real Bounded GitHub Auto-Fix Engine (`POST /v1/qa/autofix` & `GET /v1/qa/autofix/status`).
 * Replaces impossible browser scraping with a 100% real GitHub REST API + Gemini/Smart Gateway
 * + GitHub Actions CI verification loop capped strictly at MAX_AUTOFIX_CYCLES = 3.
 *
 * Security invariant: Caller's GitHub PAT arrives strictly in `X-GitHub-Token`, stays in memory
 * for the duration of the HTTP invocation, and is NEVER logged, echoed, or persisted on Cloudflare.
 */

import { handleChatCompletionsWithFailover, type FailoverRuntimeOptions } from "./failover.js";
import type { ChatCompletionRequestBody, GatewayEnv } from "./providers.js";
import { extractJsonObjectFromText, type QaAuditBug, type QaAuditResultPayload } from "./qa_audit.js";
import { jsonResponse, redactSecrets } from "./security.js";

export const MAX_AUTOFIX_CYCLES = 3;
const MAX_TARGET_FILES = 8;
const MAX_SESSIONS_LRU = 128;

export interface AutoFixRequestBody {
  owner?: string;
  repo?: string;
  baseBranch?: string;
  model?: string;
  compactFixPrompt?: string;
  qaAuditResult?: Partial<QaAuditResultPayload> & {
    verifiedBugs?: Array<Partial<QaAuditBug>>;
  };
  targetPaths?: string[];
  maxCycles?: number;
}

export interface AutoFixSessionState {
  sessionId: string;
  owner: string;
  repo: string;
  baseBranch: string;
  branch: string;
  prNumber: number;
  prUrl: string;
  cycle: number;
  maxCycles: number;
  status:
    | "PR_OPENED_CI_PENDING"
    | "WAITING_CI"
    | "CYCLE_PATCH_COMMITTED"
    | "BUILD_PASSED"
    | "STOPPED_MAX_CYCLES"
    | "CI_FAILED";
  message: string;
  targetPaths: string[];
  compactFixPrompt: string;
  model: string;
  actionsRunUrl?: string;
  runUrl?: string;
  actionsConclusion?: string;
  artifactName?: string;
  artifactDownloadUrl?: string;
  lastErrorSummary?: string;
  updatedAtIso: string;
}

export interface AutoFixStepRequestBody {
  sessionId?: string;
  owner?: string;
  repo?: string;
  baseBranch?: string;
  branch?: string;
  branchName?: string;
  prNumber?: number;
  prUrl?: string;
  cycle?: number;
  maxCycles?: number;
  model?: string;
  compactFixPrompt?: string;
  targetPaths?: string[];
  qaAuditResult?: AutoFixRequestBody["qaAuditResult"];
  retryOnFailure?: boolean;
}

export type CycleDecision = "BUILD_PASSED" | "STOPPED_MAX_CYCLES" | "NEEDS_NEXT_CYCLE" | "CI_FAILED";

export function evaluateAutoFixCycleDecision(
  cycle: number,
  maxCycles: number,
  conclusion: string | null | undefined,
  retryOnFailure: boolean
): CycleDecision {
  const norm = (conclusion ?? "").trim().toLowerCase();
  if (norm === "success") return "BUILD_PASSED";
  const cappedMax = Math.min(Math.max(1, maxCycles), MAX_AUTOFIX_CYCLES);
  if (cycle >= cappedMax) return "STOPPED_MAX_CYCLES";
  return retryOnFailure ? "NEEDS_NEXT_CYCLE" : "CI_FAILED";
}

const sessionStore = new Map<string, AutoFixSessionState>();

function putSession(state: AutoFixSessionState): void {
  if (sessionStore.has(state.sessionId)) {
    sessionStore.delete(state.sessionId);
  }
  sessionStore.set(state.sessionId, state);
  while (sessionStore.size > MAX_SESSIONS_LRU) {
    const oldestKey = sessionStore.keys().next().value;
    if (!oldestKey) break;
    sessionStore.delete(oldestKey);
  }
}

function validateRepoIdentifier(raw: unknown): string | null {
  if (typeof raw !== "string") return null;
  const clean = raw.trim();
  return /^[A-Za-z0-9_.-]{1,100}$/.test(clean) ? clean : null;
}

function validateBranchName(raw: unknown, fallback = "main"): string {
  const clean = typeof raw === "string" && raw.trim() ? raw.trim() : fallback;
  if (clean.includes("..") || clean.startsWith("/") || clean.endsWith("/")) return fallback;
  return /^[A-Za-z0-9_./-]{1,120}$/.test(clean) ? clean : fallback;
}

export function sanitizeTargetFilePaths(paths: unknown[]): string[] {
  const out: string[] = [];
  const seen = new Set<string>();
  for (const item of paths) {
    if (typeof item !== "string") continue;
    const norm = item.trim().replace(/^\/+/, "");
    if (!norm || norm.includes("..") || norm.includes("\\") || norm.includes("\u0000")) continue;
    if (!/^[A-Za-z0-9_./-]+$/.test(norm)) continue;
    // Never allow touching release/debug signing configs or google-services secrets automatically
    if (
      norm.endsWith(".keystore") ||
      norm.endsWith(".jks") ||
      norm.endsWith("google-services.json") ||
      norm.startsWith(".github/workflows/")
    ) {
      continue;
    }
    if (!seen.has(norm)) {
      seen.add(norm);
      out.push(norm);
    }
    if (out.length >= MAX_TARGET_FILES) break;
  }
  return out;
}

function encodeBase64Utf8(text: string): string {
  const bytes = new TextEncoder().encode(text);
  let binary = "";
  const chunkSize = 0x8000;
  for (let i = 0; i < bytes.length; i += chunkSize) {
    const slice = bytes.subarray(i, i + chunkSize);
    binary += String.fromCharCode(...slice);
  }
  return btoa(binary);
}

function decodeBase64Utf8(b64: string): string {
  const clean = b64.replace(/\s+/g, "");
  const binary = atob(clean);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return new TextDecoder().decode(bytes);
}

function encodePathSegments(path: string): string {
  return path
    .split("/")
    .map((seg) => encodeURIComponent(seg))
    .join("/");
}

async function githubRequestJson<T>(
  fetchImpl: typeof fetch,
  githubToken: string,
  method: string,
  path: string,
  body?: unknown
): Promise<{ ok: boolean; status: number; data?: T; errorMessage?: string }> {
  const resp = await fetchImpl(`https://api.github.com${path}`, {
    method,
    headers: {
      Accept: "application/vnd.github+json",
      Authorization: `Bearer ${githubToken}`,
      "User-Agent": "SuperMixedMultiModel-QA-AutoFix/1.0",
      "X-GitHub-Api-Version": "2022-11-28",
      ...(body !== undefined ? { "Content-Type": "application/json" } : {})
    },
    ...(body !== undefined ? { body: JSON.stringify(body) } : {})
  });
  const text = await resp.text();
  if (!resp.ok) {
    let msg = `GitHub API HTTP ${resp.status}`;
    try {
      const parsed = JSON.parse(text) as { message?: string };
      if (parsed.message) msg = `${msg}: ${parsed.message}`;
    } catch {
      if (text.trim()) msg = `${msg}: ${text.trim().slice(0, 180)}`;
    }
    if (resp.status === 401 || resp.status === 403) {
      msg = `${msg}. Verify your GitHub Fine-Grained PAT includes: Contents (Read & Write), Pull requests (Read & Write), Actions (Read).`;
    }
    return { ok: false, status: resp.status, errorMessage: redactSecrets(msg, [githubToken]) };
  }
  try {
    return { ok: true, status: resp.status, data: text ? (JSON.parse(text) as T) : undefined };
  } catch {
    return { ok: true, status: resp.status };
  }
}

async function commitFileWithShaRetry(
  fetchImpl: typeof fetch,
  githubToken: string,
  owner: string,
  repo: string,
  branch: string,
  path: string,
  content: string,
  commitMessage: string,
  initialSha: string | undefined
): Promise<{ ok: boolean; status: number; errorMessage?: string }> {
  const apiPath = `/repos/${encodeURIComponent(owner)}/${encodeURIComponent(repo)}/contents/${encodePathSegments(path)}`;
  const firstAttempt = await githubRequestJson(fetchImpl, githubToken, "PUT", apiPath, {
    message: commitMessage,
    content: encodeBase64Utf8(content),
    branch,
    ...(initialSha ? { sha: initialSha } : {})
  });
  if (firstAttempt.ok || firstAttempt.status !== 409) {
    return firstAttempt;
  }
  // HTTP 409 SHA conflict: re-fetch latest SHA once from branch and retry cleanly
  const latestRes = await githubRequestJson<{ sha?: string }>(
    fetchImpl,
    githubToken,
    "GET",
    `${apiPath}?ref=${encodeURIComponent(branch)}`
  );
  const refreshedSha = latestRes.data?.sha;
  if (!latestRes.ok || !refreshedSha) {
    return firstAttempt;
  }
  return githubRequestJson(fetchImpl, githubToken, "PUT", apiPath, {
    message: commitMessage,
    content: encodeBase64Utf8(content),
    branch,
    sha: refreshedSha
  });
}

interface RepoFileSnapshot {
  path: string;
  sha: string;
  content: string;
}

async function fetchTargetFilesFromGitHub(
  fetchImpl: typeof fetch,
  githubToken: string,
  owner: string,
  repo: string,
  ref: string,
  targetPaths: string[]
): Promise<RepoFileSnapshot[]> {
  const results: RepoFileSnapshot[] = [];
  for (const path of targetPaths) {
    const res = await githubRequestJson<{ sha?: string; content?: string; encoding?: string }>(
      fetchImpl,
      githubToken,
      "GET",
      `/repos/${encodeURIComponent(owner)}/${encodeURIComponent(repo)}/contents/${encodePathSegments(path)}?ref=${encodeURIComponent(ref)}`
    );
    if (!res.ok || !res.data?.sha || typeof res.data.content !== "string") continue;
    try {
      const decoded =
        res.data.encoding === "base64" ? decodeBase64Utf8(res.data.content) : res.data.content;
      results.push({
        path,
        sha: res.data.sha,
        content: decoded.slice(0, 80_000)
      });
    } catch {
      // Skip binary/unreadable entries
    }
  }
  return results;
}

interface GeneratedPatchFile {
  path: string;
  content: string;
}

interface GeneratedPatchPlan {
  commitMessage: string;
  prTitle: string;
  prSummary: string;
  files: GeneratedPatchFile[];
}

async function generateSurgicalPatchWithGateway(
  env: GatewayEnv,
  modelChoice: string,
  compactFixPrompt: string,
  files: RepoFileSnapshot[],
  bugsSummary: string,
  ciFailureFeedback: string | null,
  authHeaders: Record<string, string>,
  runtime: FailoverRuntimeOptions
): Promise<{ ok: true; plan: GeneratedPatchPlan } | { ok: false; response: Response }> {
  const allowedSet = new Set(files.map((f) => f.path));
  const lower = modelChoice.toLowerCase();
  const model = lower.includes("neon")
    ? "fast"
    : lower.includes("carbon")
      ? "coding"
      : "coding";

  const systemPrompt = [
    "You are a Principal Android & TypeScript Patch Engineer.",
    "Generate surgical, complete file updates fixing ONLY the verified QA bugs or failing CI errors.",
    "LOCKED INVARIANTS (NEVER BREAK): Google Sign-In + Dual-Auth, MediaStore saving, DEBUG_KEYSTORE_BASE64 signing, background job survival, HTTP 404 failover.",
    "Output STRICT JSON ONLY with this schema:",
    "{",
    '  "prTitle": "fix(qa): concise PR title",',
    '  "prSummary": "Concise bullet summary of root causes fixed",',
    '  "commitMessage": "fix(qa): concise commit message",',
    '  "files": [',
    '    { "path": "exact/path/from/input", "content": "COMPLETE updated file content (zero placeholders/TODOs)" }',
    "  ]",
    "}"
  ].join("\n");

  const fileBlocks = files
    .map((f) => `=== FILE: ${f.path} ===\n${f.content}`)
    .join("\n\n");

  const userPrompt = [
    `QA Fix Prompt:\n${compactFixPrompt}`,
    bugsSummary ? `Verified Bugs:\n${bugsSummary}` : "",
    ciFailureFeedback ? `Previous CI Failure to Fix:\n${ciFailureFeedback}` : "",
    `Current Target Files:\n${fileBlocks}`
  ]
    .filter(Boolean)
    .join("\n\n");

  const reqBody: ChatCompletionRequestBody = {
    model,
    stream: false,
    temperature: 0.1,
    max_tokens: 16_384,
    reasoning_effort: "high",
    response_format: { type: "json_object" },
    messages: [
      { role: "system", content: systemPrompt },
      { role: "user", content: userPrompt }
    ]
  };

  const resp = await handleChatCompletionsWithFailover(reqBody, env, {
    ...runtime,
    verificationHeaders: authHeaders
  });
  if (!resp.ok) {
    return { ok: false, response: resp };
  }

  let parsedRaw: { choices?: Array<{ message?: { content?: unknown } }> };
  try {
    parsedRaw = (await resp.json()) as { choices?: Array<{ message?: { content?: unknown } }> };
  } catch {
    return {
      ok: false,
      response: jsonResponse(
        { error: { message: "Upstream patch generator returned unreadable JSON.", type: "upstream_invalid_json" } },
        502,
        authHeaders
      )
    };
  }
  const contentText = typeof parsedRaw.choices?.[0]?.message?.content === "string"
    ? parsedRaw.choices[0].message.content
    : "";
  const obj = extractJsonObjectFromText(contentText);
  if (!obj) {
    return {
      ok: false,
      response: jsonResponse(
        { error: { message: "Patch generator output was not valid JSON.", type: "upstream_malformed_patch" } },
        502,
        authHeaders
      )
    };
  }

  const rawFiles = Array.isArray(obj.files) ? obj.files : [];
  const validFiles: GeneratedPatchFile[] = [];
  for (const item of rawFiles) {
    const fObj = (item && typeof item === "object" ? item : {}) as Record<string, unknown>;
    const path = typeof fObj.path === "string" ? fObj.path.trim().replace(/^\/+/, "") : "";
    const content = typeof fObj.content === "string" ? fObj.content : "";
    if (allowedSet.has(path) && content.trim().length > 0) {
      validFiles.push({ path, content });
    }
  }

  if (validFiles.length === 0) {
    return {
      ok: false,
      response: jsonResponse(
        { error: { message: "Patch generator produced zero valid file updates matching target paths.", type: "empty_patch" } },
        502,
        authHeaders
      )
    };
  }

  return {
    ok: true,
    plan: {
      commitMessage:
        typeof obj.commitMessage === "string" && obj.commitMessage.trim()
          ? obj.commitMessage.trim().slice(0, 180)
          : "fix(qa): apply forensic audit patch",
      prTitle:
        typeof obj.prTitle === "string" && obj.prTitle.trim()
          ? obj.prTitle.trim().slice(0, 160)
          : "fix(qa): APEX QA Automated Fix",
      prSummary:
        typeof obj.prSummary === "string" && obj.prSummary.trim()
          ? obj.prSummary.trim().slice(0, 2_000)
          : "Applied verified fixes from APEX Game & App Testing Lab.",
      files: validFiles
    }
  };
}

export async function handlePostQaAutoFix(
  body: AutoFixRequestBody,
  env: GatewayEnv,
  githubToken: string | null,
  authHeaders: Record<string, string>,
  runtime: FailoverRuntimeOptions = {}
): Promise<Response> {
  const token = githubToken?.trim() ?? "";
  if (!token) {
    return jsonResponse(
      {
        error: {
          message: "Missing X-GitHub-Token header. Configure your GitHub PAT in Settings before starting Auto-Fix.",
          type: "missing_github_token"
        }
      },
      400,
      authHeaders
    );
  }

  const owner = validateRepoIdentifier(body.owner);
  const repo = validateRepoIdentifier(body.repo);
  if (!owner || !repo) {
    return jsonResponse(
      { error: { message: "Valid GitHub owner and repo are required (e.g., owner/Sandy-main).", type: "invalid_request_error" } },
      400,
      authHeaders
    );
  }

  const baseBranch = validateBranchName(body.baseBranch, "main");
  const requestedCycles =
    typeof body.maxCycles === "number" && Number.isFinite(body.maxCycles)
      ? Math.min(Math.max(1, Math.floor(body.maxCycles)), MAX_AUTOFIX_CYCLES)
      : MAX_AUTOFIX_CYCLES;

  const bugPaths = Array.isArray(body.qaAuditResult?.verifiedBugs)
    ? body.qaAuditResult!.verifiedBugs.flatMap((b) => (Array.isArray(b.suggestedFilePaths) ? b.suggestedFilePaths : []))
    : [];
  const rawTargets = [
    ...(Array.isArray(body.targetPaths) ? body.targetPaths : []),
    ...bugPaths
  ];
  const targetPaths = sanitizeTargetFilePaths(rawTargets);
  if (targetPaths.length === 0) {
    return jsonResponse(
      {
        error: {
          message: "At least one safe repository file path is required in suggestedFilePaths or targetPaths.",
          type: "missing_target_paths"
        }
      },
      400,
      authHeaders
    );
  }

  const compactFixPrompt =
    (typeof body.compactFixPrompt === "string" && body.compactFixPrompt.trim()) ||
    (typeof body.qaAuditResult?.compactFixPrompt === "string" && body.qaAuditResult.compactFixPrompt.trim()) ||
    "Fix verified bugs cleanly.";

  const fetchImpl = runtime.fetchFn ?? fetch;
  const nowFn = runtime.nowFn ?? Date.now;

  // 1) Fetch ONLY target files from GitHub REST API
  const snapshots = await fetchTargetFilesFromGitHub(fetchImpl, token, owner, repo, baseBranch, targetPaths);
  if (snapshots.length === 0) {
    return jsonResponse(
      {
        error: {
          message: `Could not read any of [${targetPaths.join(", ")}] from ${owner}/${repo}@${baseBranch}. Check repo permissions and paths.`,
          type: "github_files_unavailable"
        }
      },
      404,
      authHeaders
    );
  }

  const bugsSummary = (body.qaAuditResult?.verifiedBugs ?? [])
    .slice(0, 8)
    .map((b, i) => `${i + 1}. [${b.severity ?? "HIGH"}/${b.evidenceTag ?? "VERIFIED"}] ${b.screenOrFile ?? ""}: ${b.summary ?? ""} (${b.rootCause ?? ""})`)
    .join("\n");

  // 2) Generate surgical complete file updates via Smart Gateway / Gemini
  const patchResult = await generateSurgicalPatchWithGateway(
    env,
    body.model ?? "Carbon 4",
    compactFixPrompt,
    snapshots,
    bugsSummary,
    null,
    authHeaders,
    runtime
  );
  if (!patchResult.ok) {
    return patchResult.response;
  }

  // 3) Resolve base branch head SHA and create autofix/qa-{timestamp} branch
  const refRes = await githubRequestJson<{ object?: { sha?: string } }>(
    fetchImpl,
    token,
    "GET",
    `/repos/${encodeURIComponent(owner)}/${encodeURIComponent(repo)}/git/ref/heads/${encodeURIComponent(baseBranch)}`
  );
  const baseSha = refRes.data?.object?.sha;
  if (!refRes.ok || !baseSha) {
    return jsonResponse(
      { error: { message: refRes.errorMessage ?? `Failed to read branch '${baseBranch}'.`, type: "github_api_error" } },
      refRes.status >= 400 ? refRes.status : 502,
      authHeaders
    );
  }

  const timestamp = nowFn();
  const branch = `autofix/qa-${timestamp}`;
  const createRefRes = await githubRequestJson(
    fetchImpl,
    token,
    "POST",
    `/repos/${encodeURIComponent(owner)}/${encodeURIComponent(repo)}/git/refs`,
    { ref: `refs/heads/${branch}`, sha: baseSha }
  );
  if (!createRefRes.ok) {
    return jsonResponse(
      { error: { message: createRefRes.errorMessage ?? "Failed to create autofix branch.", type: "github_api_error" } },
      createRefRes.status >= 400 ? createRefRes.status : 502,
      authHeaders
    );
  }

  // 4) Commit updated files sequentially on the new branch (with 409 SHA conflict retry)
  const shaByPath = new Map(snapshots.map((s) => [s.path, s.sha]));
  for (const fileUpdate of patchResult.plan.files) {
    const putRes = await commitFileWithShaRetry(
      fetchImpl,
      token,
      owner,
      repo,
      branch,
      fileUpdate.path,
      fileUpdate.content,
      `${patchResult.plan.commitMessage} (${fileUpdate.path})`,
      shaByPath.get(fileUpdate.path)
    );
    if (!putRes.ok) {
      return jsonResponse(
        { error: { message: putRes.errorMessage ?? `Failed committing ${fileUpdate.path}.`, type: "github_commit_error" } },
        putRes.status >= 400 ? putRes.status : 502,
        authHeaders
      );
    }
  }

  // 5) Open real Pull Request
  const prBody = [
    "## APEX Game & App Testing Lab — Automated Forensic Fix",
    "",
    patchResult.plan.prSummary,
    "",
    "### Telemetry Summary",
    body.qaAuditResult?.telemetrySummary || "Submitted via APEX Testing Lab",
    "",
    "### Verified Bug Evidence",
    bugsSummary || "See QA compact prompt below.",
    "",
    "<details><summary>Compact Fix Prompt</summary>",
    "",
    "```",
    compactFixPrompt.slice(0, 3_500),
    "```",
    "</details>"
  ].join("\n");

  const prRes = await githubRequestJson<{ number?: number; html_url?: string }>(
    fetchImpl,
    token,
    "POST",
    `/repos/${encodeURIComponent(owner)}/${encodeURIComponent(repo)}/pulls`,
    {
      title: patchResult.plan.prTitle,
      head: branch,
      base: baseBranch,
      body: prBody
    }
  );
  if (!prRes.ok || !prRes.data?.number || !prRes.data.html_url) {
    return jsonResponse(
      { error: { message: prRes.errorMessage ?? "Failed to open GitHub Pull Request.", type: "github_pr_error" } },
      prRes.status >= 400 ? prRes.status : 502,
      authHeaders
    );
  }

  const sessionId = `qa_${timestamp}_${prRes.data.number}`;
  const state: AutoFixSessionState = {
    sessionId,
    owner,
    repo,
    baseBranch,
    branch,
    prNumber: prRes.data.number,
    prUrl: prRes.data.html_url,
    cycle: 1,
    maxCycles: requestedCycles,
    status: "PR_OPENED_CI_PENDING",
    message: `Cycle 1/${requestedCycles}: Patch committed & PR #${prRes.data.number} opened`,
    targetPaths: patchResult.plan.files.map((f) => f.path),
    compactFixPrompt: compactFixPrompt.slice(0, 3_500),
    model: (body.model ?? "Carbon 4").trim(),
    updatedAtIso: new Date(timestamp).toISOString()
  };
  putSession(state);

  return jsonResponse(state, 200, authHeaders);
}

interface ActionsRunItem {
  id: number;
  status?: string;
  conclusion?: string | null;
  html_url?: string;
  name?: string;
}

interface ActionsJobItem {
  name?: string;
  conclusion?: string | null;
  steps?: Array<{ name?: string; conclusion?: string | null }>;
}

export async function handleGetQaAutoFixStatus(
  url: URL,
  env: GatewayEnv,
  githubToken: string | null,
  authHeaders: Record<string, string>,
  runtime: FailoverRuntimeOptions = {}
): Promise<Response> {
  const token = githubToken?.trim() ?? "";
  if (!token) {
    return jsonResponse(
      { error: { message: "Missing X-GitHub-Token header.", type: "missing_github_token" } },
      400,
      authHeaders
    );
  }

  const sessionId = url.searchParams.get("sessionId")?.trim() ?? "";
  const stored = sessionId ? sessionStore.get(sessionId) : undefined;

  const owner = validateRepoIdentifier(url.searchParams.get("owner") ?? stored?.owner);
  const repo = validateRepoIdentifier(url.searchParams.get("repo") ?? stored?.repo);
  const branch = validateBranchName(url.searchParams.get("branch") ?? stored?.branch, "");
  const prNumber = Number(url.searchParams.get("prNumber") ?? stored?.prNumber ?? 0);
  const prUrl = url.searchParams.get("prUrl") ?? stored?.prUrl ?? "";
  const cycle = Math.max(1, Number(url.searchParams.get("cycle") ?? stored?.cycle ?? 1));
  const maxCycles = Math.min(
    MAX_AUTOFIX_CYCLES,
    Math.max(1, Number(url.searchParams.get("maxCycles") ?? stored?.maxCycles ?? MAX_AUTOFIX_CYCLES))
  );
  const retryOnFailure = url.searchParams.get("retryOnFailure") === "true";

  if (!owner || !repo || !branch) {
    return jsonResponse(
      {
        error: {
          message: "Missing owner, repo, or branch (session may have rotated across isolates; include query parameters).",
          type: "invalid_request_error"
        }
      },
      400,
      authHeaders
    );
  }

  const fetchImpl = runtime.fetchFn ?? fetch;
  const nowFn = runtime.nowFn ?? Date.now;

  const runsRes = await githubRequestJson<{ workflow_runs?: ActionsRunItem[] }>(
    fetchImpl,
    token,
    "GET",
    `/repos/${encodeURIComponent(owner)}/${encodeURIComponent(repo)}/actions/runs?branch=${encodeURIComponent(branch)}&per_page=5`
  );
  if (!runsRes.ok) {
    return jsonResponse(
      { error: { message: runsRes.errorMessage ?? "Failed to query GitHub Actions runs.", type: "github_api_error" } },
      runsRes.status >= 400 ? runsRes.status : 502,
      authHeaders
    );
  }

  const latestRun = runsRes.data?.workflow_runs?.[0];
  const baseState: AutoFixSessionState = stored ?? {
    sessionId: sessionId || `qa_${owner}_${repo}_${branch}`,
    owner,
    repo,
    baseBranch: validateBranchName(url.searchParams.get("baseBranch"), "main"),
    branch,
    prNumber: Number.isFinite(prNumber) ? prNumber : 0,
    prUrl: prUrl || `https://github.com/${owner}/${repo}/pulls`,
    cycle,
    maxCycles,
    status: "WAITING_CI",
    message: `Cycle ${cycle}/${maxCycles}: Waiting for GitHub Actions APK build...`,
    targetPaths: sanitizeTargetFilePaths((url.searchParams.get("paths") ?? "").split(",").filter(Boolean)),
    compactFixPrompt: url.searchParams.get("compactFixPrompt")?.slice(0, 3_500) ?? "Fix failing GitHub Actions CI build/tests.",
    model: url.searchParams.get("model") ?? "Carbon 4",
    updatedAtIso: new Date(nowFn()).toISOString()
  };

  if (!latestRun || (latestRun.status ?? "").toLowerCase() !== "completed") {
    const waitingState: AutoFixSessionState = {
      ...baseState,
      status: "WAITING_CI",
      actionsRunUrl: latestRun?.html_url ?? baseState.actionsRunUrl,
      actionsConclusion: latestRun?.conclusion ?? undefined,
      message: `Cycle ${cycle}/${maxCycles}: Waiting for GitHub Actions APK build...`,
      updatedAtIso: new Date(nowFn()).toISOString()
    };
    putSession(waitingState);
    return jsonResponse(waitingState, 200, authHeaders);
  }

  const decision = evaluateAutoFixCycleDecision(cycle, maxCycles, latestRun.conclusion, retryOnFailure);
  if (decision === "BUILD_PASSED") {
    const artifactsRes = await githubRequestJson<{
      artifacts?: Array<{ id?: number; name?: string; archive_download_url?: string }>;
    }>(
      fetchImpl,
      token,
      "GET",
      `/repos/${encodeURIComponent(owner)}/${encodeURIComponent(repo)}/actions/runs/${latestRun.id}/artifacts`
    );
    const firstArtifact = artifactsRes.data?.artifacts?.[0];
    const artifactName = firstArtifact?.name ?? "";
    const artifactDownloadUrl = latestRun.html_url
      ? firstArtifact?.id
        ? `${latestRun.html_url}#artifacts`
        : latestRun.html_url
      : "";
    const passedState: AutoFixSessionState = {
      ...baseState,
      status: "BUILD_PASSED",
      actionsRunUrl: latestRun.html_url,
      runUrl: latestRun.html_url,
      actionsConclusion: "success",
      artifactName,
      artifactDownloadUrl,
      message: `Build Passed! Tap to open PR${baseState.prNumber > 0 ? ` #${baseState.prNumber}` : ""} & download APK`,
      updatedAtIso: new Date(nowFn()).toISOString()
    };
    putSession(passedState);
    return jsonResponse(passedState, 200, authHeaders);
  }

  if (decision === "STOPPED_MAX_CYCLES") {
    const stoppedState: AutoFixSessionState = {
      ...baseState,
      status: "STOPPED_MAX_CYCLES",
      actionsRunUrl: latestRun.html_url,
      runUrl: latestRun.html_url,
      actionsConclusion: latestRun.conclusion ?? "failure",
      lastErrorSummary: `Workflow ${latestRun.name ?? "build"} finished with ${latestRun.conclusion ?? "failure"}`,
      message: `Stopped after ${maxCycles} cycles — inspect CI log (${latestRun.conclusion ?? "failure"})`,
      updatedAtIso: new Date(nowFn()).toISOString()
    };
    putSession(stoppedState);
    return jsonResponse(stoppedState, 200, authHeaders);
  }

  if (decision === "CI_FAILED") {
    const failedState: AutoFixSessionState = {
      ...baseState,
      status: "CI_FAILED",
      actionsRunUrl: latestRun.html_url,
      actionsConclusion: latestRun.conclusion ?? "failure",
      message: `Cycle ${cycle}/${maxCycles} failed (${latestRun.conclusion ?? "failure"})`,
      updatedAtIso: new Date(nowFn()).toISOString()
    };
    putSession(failedState);
    return jsonResponse(failedState, 200, authHeaders);
  }

  // decision === "NEEDS_NEXT_CYCLE" -> collect failing jobs, generate targeted fix, push to same PR branch
  const jobsRes = await githubRequestJson<{ jobs?: ActionsJobItem[] }>(
    fetchImpl,
    token,
    "GET",
    `/repos/${encodeURIComponent(owner)}/${encodeURIComponent(repo)}/actions/runs/${latestRun.id}/jobs`
  );
  const failedSteps = (jobsRes.data?.jobs ?? [])
    .filter((j) => (j.conclusion ?? "").toLowerCase() !== "success")
    .flatMap((j) => {
      const badSteps = (j.steps ?? []).filter((s) => (s.conclusion ?? "").toLowerCase() === "failure");
      return badSteps.length > 0
        ? badSteps.map((s) => `${j.name ?? "job"} -> ${s.name ?? "step"} (${s.conclusion})`)
        : [`${j.name ?? "job"} (${j.conclusion ?? "failed"})`];
    });
  const ciFeedback = `Actions Run ${latestRun.html_url ?? latestRun.id} failed at: ${failedSteps.join("; ") || latestRun.conclusion || "failure"}`;

  if (baseState.targetPaths.length === 0) {
    const noPathsState: AutoFixSessionState = {
      ...baseState,
      status: "CI_FAILED",
      actionsRunUrl: latestRun.html_url,
      actionsConclusion: latestRun.conclusion ?? "failure",
      message: `Cycle ${cycle}/${maxCycles} failed and no target file paths were available for retry.`,
      updatedAtIso: new Date(nowFn()).toISOString()
    };
    putSession(noPathsState);
    return jsonResponse(noPathsState, 200, authHeaders);
  }

  const branchSnapshots = await fetchTargetFilesFromGitHub(
    fetchImpl,
    token,
    owner,
    repo,
    branch,
    baseState.targetPaths
  );
  if (branchSnapshots.length === 0) {
    return jsonResponse(
      { error: { message: `Unable to fetch target files on branch '${branch}'.`, type: "github_files_unavailable" } },
      404,
      authHeaders
    );
  }

  const retryPatch = await generateSurgicalPatchWithGateway(
    env,
    baseState.model,
    baseState.compactFixPrompt,
    branchSnapshots,
    "",
    ciFeedback,
    authHeaders,
    runtime
  );
  if (!retryPatch.ok) {
    return retryPatch.response;
  }

  const shaByPath = new Map(branchSnapshots.map((s) => [s.path, s.sha]));
  const nextCycle = cycle + 1;
  for (const fileUpdate of retryPatch.plan.files) {
    const putRes = await commitFileWithShaRetry(
      fetchImpl,
      token,
      owner,
      repo,
      branch,
      fileUpdate.path,
      fileUpdate.content,
      `fix(qa): cycle ${nextCycle}/${maxCycles} - ${retryPatch.plan.commitMessage}`,
      shaByPath.get(fileUpdate.path)
    );
    if (!putRes.ok) {
      return jsonResponse(
        { error: { message: putRes.errorMessage ?? `Failed cycle ${nextCycle} commit.`, type: "github_commit_error" } },
        putRes.status >= 400 ? putRes.status : 502,
        authHeaders
      );
    }
  }

  const nextState: AutoFixSessionState = {
    ...baseState,
    cycle: nextCycle,
    status: "CYCLE_PATCH_COMMITTED",
    actionsRunUrl: latestRun.html_url,
    runUrl: latestRun.html_url,
    actionsConclusion: latestRun.conclusion ?? "failure",
    lastErrorSummary: ciFeedback,
    message: `Cycle ${nextCycle}/${maxCycles}: CI fix committed to PR #${baseState.prNumber}`,
    updatedAtIso: new Date(nowFn()).toISOString()
  };
  putSession(nextState);
  return jsonResponse(nextState, 200, authHeaders);
}

/**
 * Stateless/idempotent POST `/v1/qa/autofix/step` driver used by Android WorkManager.
 * Translates request body fields into the bounded status/retry state machine and returns
 * canonical step status aliases (`CI_RUNNING`, `PASSED`, `RETRY_COMMITTED`, `MAX_CYCLES_REACHED`).
 */
export async function handlePostQaAutoFixStep(
  body: AutoFixStepRequestBody,
  env: GatewayEnv,
  githubToken: string | null,
  authHeaders: Record<string, string>,
  runtime: FailoverRuntimeOptions = {}
): Promise<Response> {
  const synthUrl = new URL("https://gateway.local/v1/qa/autofix/status");
  if (body.sessionId) synthUrl.searchParams.set("sessionId", body.sessionId);
  if (body.owner) synthUrl.searchParams.set("owner", body.owner);
  if (body.repo) synthUrl.searchParams.set("repo", body.repo);
  if (body.baseBranch) synthUrl.searchParams.set("baseBranch", body.baseBranch);
  const effectiveBranch = body.branchName ?? body.branch;
  if (effectiveBranch) synthUrl.searchParams.set("branch", effectiveBranch);
  if (typeof body.prNumber === "number") synthUrl.searchParams.set("prNumber", String(body.prNumber));
  if (body.prUrl) synthUrl.searchParams.set("prUrl", body.prUrl);
  if (typeof body.cycle === "number") synthUrl.searchParams.set("cycle", String(body.cycle));
  if (typeof body.maxCycles === "number") synthUrl.searchParams.set("maxCycles", String(body.maxCycles));
  if (body.model) synthUrl.searchParams.set("model", body.model);
  if (body.compactFixPrompt) synthUrl.searchParams.set("compactFixPrompt", body.compactFixPrompt);
  const bugPaths = Array.isArray(body.qaAuditResult?.verifiedBugs)
    ? body.qaAuditResult!.verifiedBugs.flatMap((b) => (Array.isArray(b.suggestedFilePaths) ? b.suggestedFilePaths : []))
    : [];
  const mergedPaths = [...(Array.isArray(body.targetPaths) ? body.targetPaths : []), ...bugPaths];
  if (mergedPaths.length > 0) synthUrl.searchParams.set("paths", mergedPaths.join(","));
  synthUrl.searchParams.set("retryOnFailure", body.retryOnFailure === false ? "false" : "true");

  const innerResp = await handleGetQaAutoFixStatus(synthUrl, env, githubToken, authHeaders, runtime);
  if (!innerResp.ok) return innerResp;

  const data = (await innerResp.json()) as AutoFixSessionState;
  const canonicalStepStatus =
    data.status === "BUILD_PASSED"
      ? "PASSED"
      : data.status === "STOPPED_MAX_CYCLES"
        ? "MAX_CYCLES_REACHED"
        : data.status === "CYCLE_PATCH_COMMITTED"
          ? "RETRY_COMMITTED"
          : data.status === "WAITING_CI"
            ? "CI_RUNNING"
            : data.status;

  return jsonResponse(
    {
      ...data,
      branchName: data.branch,
      runUrl: data.runUrl ?? data.actionsRunUrl ?? "",
      status: canonicalStepStatus,
      legacyStatus: data.status
    },
    200,
    authHeaders
  );
}
