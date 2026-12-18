# SUPER MIXED MULTI MODEL — System Architecture & Verification Report (V3)

## 1. Platform Identity
- **Application Name:** SUPER MIXED MULTI MODEL
- **Package / Application ID:** `com.aistudio.supermixed.qxmkzv` (`namespace = "com.example"`)
- **Architecture:** Clean Architecture + MVVM (`StateFlow`) + Multi-Provider Mixture-of-Agents (MoA) Orchestration + Sandboxed Preview Workspace
- **Cost Enforcement:** Strictly `$0.00` (`FreeTierGuard.MAX_ALLOWED_API_COST == 0.0`). Paid models (`openai_gpt_4o_paid`, `anthropic_claude_sonnet_paid`, `firebase_gemini_4_argon_paid`) and non-`:free` OpenRouter models are unconditionally blocked at guard, router, and discovery levels.

## 2. Primary Workspace & Dual Controls (Strict Two-Pane UI)
- **Layout:** Two-pane workspace (`CHAT` + `PREVIEW`). Side-by-side `Row` on screens with `maxWidth >= 720.dp` (tablets/foldables); two-tab `[Chat | Preview]` switcher on compact phones. Settings is accessible strictly via the top-right gear button (`settings_button`), never as a 3rd workspace tab.
- **Model Selector Dropdown (`model_selector_pill`):**
  - Pinned #1: **SUPER MIXED MULTI MODEL** (Unified Multi-Provider Engine)
  - Ranked Individual Section: **Top 5 Ranked Individual Models** ranked dynamically by `ModelPerformanceEvaluator`.
- **Thinking Mode Dropdown (`thinking_mode_selector`):**
  - `NORMAL THINKING` (`MoADepth.FAST`)
  - `HIGH THINKING` (`MoADepth.DEEP`)
  - `CRITICAL THINKING` (`MoADepth.DEEP`, structured decomposition + multi-specialist + divergence audit + synthesis)
  - `SUPER EXTREME THINKING` (`MoADepth.MAX`, max multi-provider MoA + `$0.00` live research + code validation + verification)

## 3. Core Subsystems Implemented
- **Native Reasoning Adapter (`NativeThinkingAdapter`):** Enforces exact SDK rules (`gemini-4-hydrogen` / `gemini-3.8-flash` restricted to `LOW`/`MEDIUM`/`HIGH`, never `MINIMAL`; `gemini-3.5-flash-lite` supports `MINIMAL`..`HIGH`; `reasoning_effort` injected strictly for verified OpenAI-compatible reasoning models such as `openai/gpt-oss-120b`, `deepseek/deepseek-r1:free`, `nvidia/nemotron-3-super:free`).
- **Audit & Benchmarks:** `APIRequestInspector` (with regex secret scrubbing), `ModelPowerAuditEngine` (Levels 1/2/3 honesty checks), `ModelBenchmarkEngine`, and `ModelPerformanceEvaluator`.
- **Quota Recovery & Persistence:** `SuperMixedDatabase` v2 with explicit `MIGRATION_1_2` (`deferred_tasks`, `project_versions`, plus V3 nullable columns on `messages`), `DeferredModelExecutionQueue`, and `WorkManagerQuotaResetScheduler` / `QuotaRecoveryWorker`.
- **Research & Preview:** `SuperMixedResearchEngine` (`$0.00` DuckDuckGo Instant Answer + Wikipedia REST), `GeneratedCodeValidator`, `ProjectVersionManager`, and sandboxed `WebView` `PreviewPane` with JS runtime error bridge and **Auto-Fix with Super Mixed**.

## 4. Verification Summary
- **`compile_applet`:** Passed (`Build succeeded - the applet is compiled`).
- **`./gradlew :app:testDebugUnitTest`:** `24` tests executed, `24` passed, `0` failed, `0` skipped across `ExampleUnitTest`, `ExampleRobolectricTest`, `MockProviderIntegrationTest`, `SuperMixedOrchestrationTest`, `SuperMixedUiAndRoomTest`, and `V3AuditBenchmarkQuotaPreviewTest`.
- **Environment Boundary (Honest Disclosure):** Physical Android device / streaming emulator runtime, live Firebase App Check network calls, and user BYOK external API keys are not executed in the offline JVM build sandbox; adapter HTTP behavior, streaming SSE, rate limits, research parsing, WorkManager scheduling, and Room migrations are verified against local `MockWebServer`, SQLite, and `WorkManagerTestInitHelper`.
