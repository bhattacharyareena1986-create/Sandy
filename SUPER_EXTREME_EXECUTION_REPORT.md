# Super Extreme Execution & Workspace Report

## 1. Execution Modes (`ThinkingMode`)
- **NORMAL THINKING (`FAST`):** Fast single-model route using native `MINIMAL`/`LOW` reasoning where supported; skips multi-model overhead.
- **HIGH THINKING (`DEEP`):** Deep native reasoning (`ThinkingLevel.HIGH` / `reasoning_effort="high"`) with adaptive multi-model ensemble on complex/domain tasks.
- **CRITICAL THINKING (`DEEP`):** Always engages multi-specialist collaboration (or 3-pass internal MoA when 1 free provider is active), runs `ResponseSynthesizer.analyzeDisagreements` + `IndependentVerifier`, and persists `ProviderCallTrace` JSON for collapsible **Execution Proof** inspection inside `MessageBubble`.
- **SUPER EXTREME THINKING (`MAX`):** Coordinates up to 5 specialists across distinct origin companies/hosts, runs `$0.00` live research (`SuperMixedResearchEngine`), validates generated web/SVG/code artifacts (`GeneratedCodeValidator`), saves versioned snapshots (`ProjectVersionManager`), and runs verification synthesis.

## 2. `$0.00` Live Research & Workspace Preview
- **Live Research (`SuperMixedResearchEngine`):** Queries DuckDuckGo Instant Answer JSON API + Wikipedia REST v1 summary API with zero API key and `$0.00` cost. Verified via `MockWebServer` for valid citation extraction and honest `performedLiveSearch = false` fallback on HTTP 500.
- **Sandboxed Preview (`PreviewPane`):** Renders HTML/CSS/JS/SVG artifacts inside a hardened Android `WebView` (`allowFileAccess = false`, `allowContentAccess = false`, `loadDataWithBaseURL(null, ...)`), captures `window.onerror`, `unhandledrejection`, and `WebChromeClient` console errors via `AndroidPreviewBridge`, and offers one-click **Auto-Fix with Super Mixed** plus **Version Rollback**.
- **Test Evidence:** `GeneratedCodeValidator` caught unbalanced `<script>` braces, `ProjectWorkspaceManager` tracked v1 -> v2 -> rollback to v1 in Room, and `SuperMixedUiAndRoomTest` verified `[Chat | Preview]` pane switching and dual dropdown controls in Compose UI tests.
