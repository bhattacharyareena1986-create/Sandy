/**
 * Real Multimodal AI QA Audit Endpoint (`POST /v1/qa/audit`).
 * Inspects screen-recorded key frames, synchronized touch/error timelines, hardware telemetry,
 * and bounded extracted ZIP/APK/code snippets using real Gemini / Smart Gateway multimodal routing.
 */

import { handleChatCompletionsWithFailover, type FailoverRuntimeOptions } from "./failover.js";
import type { ChatCompletionRequestBody, GatewayEnv } from "./providers.js";
import { jsonResponse } from "./security.js";

export type QaAuditOverallStatus = "PASS" | "FAIL" | "WARNING";
export type QaEvidenceTag = "VERIFIED" | "INFERRED" | "UNVERIFIABLE";

export interface QaAttachmentSnippet {
  name?: string;
  mimeType?: string;
  sizeBytes?: number;
  snippet?: string;
}

export interface QaKeyFrameInput {
  timestampMs?: number;
  reason?: string;
  mimeType?: string;
  dataBase64?: string;
}

export interface QaAuditRequestBody {
  model?: string;
  thinkingLevel?: string;
  userPrompt?: string;
  frames?: QaKeyFrameInput[];
  timelineJson?: string;
  telemetryJson?: string;
  attachmentSnippets?: QaAttachmentSnippet[];
}

export interface QaAuditBug {
  id: string;
  severity: "CRITICAL" | "HIGH" | "MEDIUM" | "LOW";
  timestampMs: number;
  screenOrFile: string;
  evidenceTag: QaEvidenceTag;
  title: string;
  summary: string;
  rootCause: string;
  fixSummary: string;
  targetFilePaths: string[];
  suggestedFilePaths: string[];
}

export interface QaAuditResultPayload {
  overallStatus: QaAuditOverallStatus;
  summary: string;
  verifiedBugs: QaAuditBug[];
  telemetrySummary: string;
  compactFixPrompt: string;
  modelUsed: string;
  providerUsed: string;
  thinkingLevel: string;
}

const MAX_FRAMES = 16;
const MAX_SNIPPETS = 16;
const MAX_SNIPPET_CHARS = 256 * 1024;
const MAX_TOTAL_SNIPPET_CHARS = 320 * 1024;
const MAX_COMPACT_PROMPT_CHARS = 3_500;

function mapQaModelRoute(
  requestedModel: string | undefined,
  hasFrames: boolean
): {
  gatewayModel: string;
  preferredProvider: string;
  displayLabel: string;
} {
  const clean = (requestedModel ?? "").trim();
  const lower = clean.toLowerCase();
  if (lower.includes("carbon")) {
    return {
      gatewayModel: hasFrames ? "gemini/gemini-2.5-pro" : "coding",
      preferredProvider: hasFrames ? "gemini" : "groq",
      displayLabel: "Carbon 4"
    };
  }
  if (lower.includes("neon")) {
    return {
      gatewayModel: hasFrames ? "gemini/gemini-2.5-flash" : "fast",
      preferredProvider: hasFrames ? "gemini" : "groq",
      displayLabel: "Neon 4"
    };
  }
  if (lower.includes("astra")) {
    return {
      gatewayModel: hasFrames ? "gemini/gemini-2.5-pro" : "reasoning",
      preferredProvider: hasFrames ? "gemini" : "openrouter",
      displayLabel: "GPT-6.3 Astra"
    };
  }
  if (lower.includes("opus")) {
    return {
      gatewayModel: hasFrames ? "gemini/gemini-2.5-pro" : "coding",
      preferredProvider: hasFrames ? "gemini" : "openrouter",
      displayLabel: "Claude Opus 5.5"
    };
  }
  if (lower.includes("fable")) {
    return {
      gatewayModel: hasFrames ? "gemini/gemini-2.5-flash" : "reasoning",
      preferredProvider: hasFrames ? "gemini" : "groq",
      displayLabel: "Fable 5.2"
    };
  }
  return {
    gatewayModel: hasFrames ? "vision" : "auto",
    preferredProvider: hasFrames ? "gemini" : "groq",
    displayLabel: clean || "Super Mixed Multi Model"
  };
}

function mapThinkingBudget(level: string | undefined): {
  label: string;
  reasoningEffort: "low" | "medium" | "high";
  maxTokens: number;
} {
  const lower = (level ?? "Medium").trim().toLowerCase();
  if (lower === "low") {
    return { label: "Low", reasoningEffort: "low", maxTokens: 2_048 };
  }
  if (lower.includes("deep")) {
    return { label: "Deep Forensic", reasoningEffort: "high", maxTokens: 8_192 };
  }
  if (lower === "high") {
    return { label: "High", reasoningEffort: "high", maxTokens: 6_144 };
  }
  return { label: "Medium", reasoningEffort: "medium", maxTokens: 4_096 };
}

export function extractJsonObjectFromText(raw: string): Record<string, unknown> | null {
  const trimmed = raw.trim();
  if (!trimmed) return null;
  const unwrapped = trimmed
    .replace(/^```json\s*/i, "")
    .replace(/^```\s*/i, "")
    .replace(/\s*```$/i, "")
    .trim();
  try {
    const parsed = JSON.parse(unwrapped) as unknown;
    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
      return parsed as Record<string, unknown>;
    }
  } catch {
    // Fallback to outer object slice
  }
  const firstBrace = unwrapped.indexOf("{");
  const lastBrace = unwrapped.lastIndexOf("}");
  if (firstBrace >= 0 && lastBrace > firstBrace) {
    try {
      const sliced = JSON.parse(unwrapped.slice(firstBrace, lastBrace + 1)) as unknown;
      if (sliced && typeof sliced === "object" && !Array.isArray(sliced)) {
        return sliced as Record<string, unknown>;
      }
    } catch {
      return null;
    }
  }
  return null;
}

function normalizeStatus(raw: unknown, bugs: QaAuditBug[]): QaAuditOverallStatus {
  const upper = typeof raw === "string" ? raw.trim().toUpperCase() : "";
  if (upper === "PASS" || upper === "FAIL" || upper === "WARNING") {
    return upper;
  }
  if (bugs.some((b) => b.severity === "CRITICAL" || b.severity === "HIGH")) return "FAIL";
  if (bugs.length > 0) return "WARNING";
  return "PASS";
}

function normalizeEvidenceTag(raw: unknown): QaEvidenceTag {
  const upper = typeof raw === "string" ? raw.trim().toUpperCase() : "";
  if (upper === "VERIFIED" || upper === "INFERRED" || upper === "UNVERIFIABLE") {
    return upper;
  }
  return "INFERRED";
}

function normalizeSeverity(raw: unknown): QaAuditBug["severity"] {
  const upper = typeof raw === "string" ? raw.trim().toUpperCase() : "";
  if (upper === "CRITICAL" || upper === "HIGH" || upper === "MEDIUM" || upper === "LOW") {
    return upper;
  }
  return "MEDIUM";
}

export function sanitizeCompactFixPrompt(
  rawPrompt: unknown,
  bugs: QaAuditBug[],
  telemetrySummary: string
): string {
  const candidate = typeof rawPrompt === "string" ? rawPrompt.trim() : "";
  if (candidate.length >= 24) {
    return candidate.slice(0, MAX_COMPACT_PROMPT_CHARS);
  }
  if (bugs.length === 0) {
    return `QA Audit passed with zero verified defects. Telemetry: ${telemetrySummary}`.slice(
      0,
      MAX_COMPACT_PROMPT_CHARS
    );
  }
  const lines = [
    "Fix only the following verified QA findings (preserve all locked auth/storage/signing invariants):",
    ...bugs.slice(0, 8).map((bug, idx) => {
      const files = bug.suggestedFilePaths.length > 0 ? ` [${bug.suggestedFilePaths.join(", ")}]` : "";
      return `${idx + 1}. [${bug.severity}/${bug.evidenceTag}] ${bug.screenOrFile} @ ${bug.timestampMs}ms${files}: ${bug.summary} Root cause: ${bug.rootCause}`;
    }),
    `Telemetry: ${telemetrySummary}`
  ];
  return lines.join("\n").slice(0, MAX_COMPACT_PROMPT_CHARS);
}

export async function handlePostQaAudit(
  body: QaAuditRequestBody,
  env: GatewayEnv,
  authHeaders: Record<string, string>,
  runtime: FailoverRuntimeOptions = {}
): Promise<Response> {
  const validFrames = Array.isArray(body.frames)
    ? body.frames
        .filter((f) => typeof f?.dataBase64 === "string" && f.dataBase64.trim().length > 16)
        .slice(0, MAX_FRAMES)
    : [];

  const snippets: Array<{ name: string; mimeType: string; sizeBytes: number; snippet: string }> = [];
  let totalSnippetChars = 0;
  if (Array.isArray(body.attachmentSnippets)) {
    for (const item of body.attachmentSnippets.slice(0, MAX_SNIPPETS)) {
      if (!item || typeof item.snippet !== "string" || !item.snippet.trim()) continue;
      const remaining = MAX_TOTAL_SNIPPET_CHARS - totalSnippetChars;
      if (remaining <= 0) break;
      const clipped = item.snippet.slice(0, Math.min(MAX_SNIPPET_CHARS, remaining));
      totalSnippetChars += clipped.length;
      snippets.push({
        name: (item.name ?? "attachment").trim().slice(0, 140),
        mimeType: (item.mimeType ?? "application/octet-stream").trim().slice(0, 80),
        sizeBytes: typeof item.sizeBytes === "number" && Number.isFinite(item.sizeBytes) ? item.sizeBytes : clipped.length,
        snippet: clipped
      });
    }
  }

  const timelineText = typeof body.timelineJson === "string" ? body.timelineJson.trim().slice(0, 24_000) : "";
  const telemetryText = typeof body.telemetryJson === "string" ? body.telemetryJson.trim().slice(0, 16_000) : "";
  const userInstruction = typeof body.userPrompt === "string" ? body.userPrompt.trim().slice(0, 2_000) : "";

  if (validFrames.length === 0 && snippets.length === 0 && !timelineText && !telemetryText && !userInstruction) {
    return jsonResponse(
      {
        error: {
          message: "Provide at least one key frame, recorded timeline/telemetry, attached file snippet, or QA instruction.",
          type: "invalid_request_error"
        }
      },
      400,
      authHeaders
    );
  }

  const hasFrames = validFrames.length > 0;
  const route = mapQaModelRoute(body.model, hasFrames);
  const thinking = mapThinkingBudget(body.thinkingLevel);

  const systemInstruction = [
    "You are the Real APEX Game & App Forensic QA Auditor.",
    "STRICT ZERO-FAKE LAW: Report ONLY defects directly supported by the provided screenshots, recorded timeline events, telemetry metrics, or attached source/manifest snippets.",
    "Every item in verifiedBugs MUST carry an honest evidenceTag:",
    "- VERIFIED: directly observed in screenshots, HTTP error trace, crash log, or attached source code.",
    "- INFERRED: logical deduction linking observed symptom to likely file/component.",
    "- UNVERIFIABLE: requires runtime check not present in the submitted evidence.",
    "Respond with STRICT JSON ONLY matching this exact schema:",
    "{",
    '  "overallStatus": "PASS" | "FAIL" | "WARNING",',
    '  "verifiedBugs": [',
    "    {",
    '      "id": "bug-1",',
    '      "severity": "CRITICAL" | "HIGH" | "MEDIUM" | "LOW",',
    '      "timestampMs": 0,',
    '      "screenOrFile": "Screen or file path",',
    '      "evidenceTag": "VERIFIED" | "INFERRED" | "UNVERIFIABLE",',
    '      "summary": "Concise defect summary",',
    '      "rootCause": "Technical root cause from evidence",',
    '      "suggestedFilePaths": ["app/src/main/java/..."]',
    "    }",
    "  ],",
    '  "telemetrySummary": "Peak RAM, thermal status, FPS, and observed HTTP/crash errors",',
    '  "compactFixPrompt": "Zero-fluff prompt strictly <= 3500 chars targeting only verified root causes and exact file paths"',
    "}"
  ].join("\n");

  const contextSections: string[] = [];
  contextSections.push(`Selected Auditor: ${route.displayLabel} | Thinking Budget: ${thinking.label}`);
  if (userInstruction) {
    contextSections.push(`User QA Goal:\n${userInstruction}`);
  }
  if (telemetryText) {
    contextSections.push(`Hardware & HTTP Telemetry:\n${telemetryText}`);
  }
  if (timelineText) {
    contextSections.push(`Synchronized QA Timeline:\n${timelineText}`);
  }
  if (validFrames.length > 0) {
    const frameIndex = validFrames
      .map((f, idx) => `Frame ${idx + 1}: t=${Math.round(Number(f.timestampMs ?? 0))}ms (${f.reason ?? "interval"})`)
      .join("\n");
    contextSections.push(`Extracted Key-Frame Index:\n${frameIndex}`);
  }
  if (snippets.length > 0) {
    const snippetBlock = snippets
      .map((s) => `--- FILE: ${s.name} (${s.mimeType}, ${s.sizeBytes} bytes) ---\n${s.snippet}`)
      .join("\n\n");
    contextSections.push(`Bounded Attached Snippets:\n${snippetBlock}`);
  }

  const userContent: unknown = hasFrames
    ? [
        { type: "text", text: contextSections.join("\n\n") },
        ...validFrames.map((frame) => {
          const mime = (frame.mimeType ?? "image/jpeg").trim() || "image/jpeg";
          const cleanB64 = (frame.dataBase64 ?? "").replace(/^data:[^;]+;base64,/, "").trim();
          return {
            type: "image_url",
            image_url: { url: `data:${mime};base64,${cleanB64}` }
          };
        })
      ]
    : contextSections.join("\n\n");

  const completionReq: ChatCompletionRequestBody = {
    model: route.gatewayModel,
    preferred_provider: route.preferredProvider,
    stream: false,
    temperature: 0.15,
    max_tokens: thinking.maxTokens,
    reasoning_effort: thinking.reasoningEffort,
    thinking_level: thinking.label,
    response_format: { type: "json_object" },
    messages: [
      { role: "system", content: systemInstruction },
      { role: "user", content: userContent }
    ]
  };

  const upstreamResp = await handleChatCompletionsWithFailover(completionReq, env, {
    ...runtime,
    verificationHeaders: authHeaders
  });

  if (!upstreamResp.ok) {
    return upstreamResp;
  }

  const providerUsed = upstreamResp.headers.get("X-Actual-Provider") ?? route.preferredProvider;
  const modelUsed = upstreamResp.headers.get("X-Actual-Model") ?? route.gatewayModel;

  let rawJson: { choices?: Array<{ message?: { content?: unknown } }> };
  try {
    rawJson = (await upstreamResp.json()) as { choices?: Array<{ message?: { content?: unknown } }> };
  } catch {
    return jsonResponse(
      { error: { message: "Upstream auditor returned unreadable response payload.", type: "upstream_invalid_json" } },
      502,
      authHeaders
    );
  }

  const rawText = typeof rawJson.choices?.[0]?.message?.content === "string"
    ? rawJson.choices[0].message.content
    : "";
  const parsed = extractJsonObjectFromText(rawText);
  if (!parsed) {
    return jsonResponse(
      {
        error: {
          message: "Upstream auditor response was not valid structured QA JSON.",
          type: "upstream_malformed_qa_json"
        }
      },
      502,
      authHeaders
    );
  }

  const rawBugs = Array.isArray(parsed.verifiedBugs) ? parsed.verifiedBugs : [];
  const verifiedBugs: QaAuditBug[] = rawBugs.slice(0, 20).map((entry, idx) => {
    const obj = (entry && typeof entry === "object" ? entry : {}) as Record<string, unknown>;
    const rawPaths = Array.isArray(obj.targetFilePaths)
      ? obj.targetFilePaths
      : Array.isArray(obj.suggestedFilePaths)
        ? obj.suggestedFilePaths
        : [];
    const suggestedFilePaths = rawPaths
      .filter((p): p is string => typeof p === "string" && p.trim().length > 0)
      .map((p) => p.trim().replace(/^\/+/, "").slice(0, 220))
      .filter((p) => !p.includes(".."))
      .slice(0, 8);
    const tsRaw = typeof obj.timestampMs === "number" && Number.isFinite(obj.timestampMs) ? obj.timestampMs : 0;
    const summaryText =
      typeof obj.summary === "string" && obj.summary.trim()
        ? obj.summary.trim().slice(0, 400)
        : typeof obj.title === "string" && obj.title.trim()
          ? obj.title.trim().slice(0, 400)
          : "Observed anomaly";
    const rootCauseText =
      typeof obj.rootCause === "string" && obj.rootCause.trim()
        ? obj.rootCause.trim().slice(0, 500)
        : "Inspect referenced file and timeline event.";
    const fixSummaryText =
      typeof obj.fixSummary === "string" && obj.fixSummary.trim()
        ? obj.fixSummary.trim().slice(0, 400)
        : rootCauseText;
    return {
      id: typeof obj.id === "string" && obj.id.trim() ? obj.id.trim().slice(0, 40) : `bug-${idx + 1}`,
      severity: normalizeSeverity(obj.severity),
      timestampMs: Math.max(0, Math.round(tsRaw)),
      screenOrFile:
        typeof obj.screenOrFile === "string" && obj.screenOrFile.trim()
          ? obj.screenOrFile.trim().slice(0, 140)
          : "Unknown",
      evidenceTag: normalizeEvidenceTag(obj.evidenceTag),
      title: summaryText,
      summary: summaryText,
      rootCause: rootCauseText,
      fixSummary: fixSummaryText,
      targetFilePaths: suggestedFilePaths,
      suggestedFilePaths
    };
  });

  const telemetrySummary =
    typeof parsed.telemetrySummary === "string" && parsed.telemetrySummary.trim()
      ? parsed.telemetrySummary.trim().slice(0, 800)
      : telemetryText.slice(0, 400) || "No telemetry anomalies recorded.";

  const overallStatus = normalizeStatus(parsed.overallStatus, verifiedBugs);
  const summary =
    typeof parsed.summary === "string" && parsed.summary.trim()
      ? parsed.summary.trim().slice(0, 600)
      : `${overallStatus}: ${verifiedBugs.length} finding(s). ${telemetrySummary}`.slice(0, 600);

  const payload: QaAuditResultPayload = {
    overallStatus,
    summary,
    verifiedBugs,
    telemetrySummary,
    compactFixPrompt: sanitizeCompactFixPrompt(parsed.compactFixPrompt, verifiedBugs, telemetrySummary),
    modelUsed,
    providerUsed,
    thinkingLevel: thinking.label
  };

  return jsonResponse(payload, 200, {
    ...authHeaders,
    "X-Actual-Provider": providerUsed,
    "X-Actual-Model": modelUsed
  });
}
