# Model Power & Capability Verification Report

## 1. Honest Verification Levels (`ModelPowerAuditEngine` & `CapabilityExecutionVerifier`)
Every capability starts as either **`NOT_TESTED`** (declared by profile, awaiting live execution) or **`UNSUPPORTED`** (e.g., `VISION` on text-only models), never pre-marked `VERIFIED`:
- **Level 1 (Connectivity):** Verifies `$0.00` guard pass, credentials/App Check presence, and real HTTP `/models` or SDK ping latency.
- **Level 2 (Native Reasoning Configuration):** Validates `NativeThinkingAdapter.resolveForModel(model, thinkingMode)`:
  - `gemini-4-hydrogen` & `gemini-3.8-flash`: clamps `NORMAL` -> `ThinkingLevel.LOW` (never `MINIMAL`, avoiding HTTP 400); `HIGH`/`CRITICAL`/`SUPER_EXTREME` -> `ThinkingLevel.HIGH`.
  - `gemini-3.5-flash-lite`: permits `ThinkingLevel.MINIMAL` in `NORMAL` mode.
  - `openai/gpt-oss-120b`, `deepseek/deepseek-r1:free`, `nvidia/nemotron-3-super:free`: injects validated `reasoning_effort` (`low`/`high`).
  - `llama-3.3-70b-versatile` and other non-reasoning models: `openAiReasoningEffort = null` (never injects unsupported request parameters) and activates structured prompt verification.
- **Level 3 (Practical Execution & Benchmark Suite):** Runs deterministic math (`3x + 7 = 28`), strict JSON parsing (`JSONObject`), and Kotlin syntax (`fun isEven`) checks, updating `ModelCapabilityManager` to `VERIFIED` / `PARTIALLY_VERIFIED` / `FAILED` strictly from observed output.

## 2. API Request Inspector & Secret Hygiene
- `APIRequestInspector` records `requestId`, `selectedEngine`, `thinkingMode`, `backendModelId`, `appliedReasoningConfig`, `latencyMs`, `promptTokens`, `completionTokens`, and `fallbackUsed`.
- `APIRequestInspector.scrubSecrets(...)` redacts `Bearer ...`, `AIza...`, `sk-...`, `gsk_...`, and `ghp_...` tokens before storing error summaries.

## 3. Observed Test Status
- `V3AuditBenchmarkQuotaPreviewTest` verified Level 1/2/3 audit transitions against `MockWebServer`, verified 100% pass recording on mock benchmark responses, and confirmed secret redaction in `APIRequestInspector`.
- Live remote model probes against Google/Groq/OpenRouter/Mistral/Cerebras/GitHub require a live network Android runtime with App Check / BYOK keys (`NOT_TESTED` live in offline JVM build).
