# Top Five Individual Model Ranking Methodology & Results

## 1. Evidence-Based Weighted Scoring Formula
Implemented in `ModelCapabilityProfile.weightedRankingScore` and `ModelPerformanceEvaluator.getTopRankedIndividualModels(limit = 5)`:
- **Accuracy:** `25%`
- **Reasoning Depth:** `25%`
- **Coding Capability:** `15%`
- **Instruction Following:** `10%`
- **Reliability & Output Stability:** `10%`
- **Tool / Research Usage:** `5%`
- **Speed / Latency:** `5%`
- **Multilingual / Bengali Quality:** `5%`

When live controlled benchmarks are run (`ModelBenchmarkEngine.runBenchmarkSuite(runLiveCalls = true)`), measured benchmark accuracy blends directly into the ranking (`0.65 * baseWeightedScore + 0.35 * measuredAccuracyPct`), minus real availability/failure penalties. Paid models (`isStrictlyZeroCost == false`) and retired models (`isRetired == true`) are excluded before selection, and near-ties (`<= 1.0` point) gently prefer origin-company diversity.

## 2. Verified Ranking Unit Test Evidence
Verified in `V3AuditBenchmarkQuotaPreviewTest`:
- Excludes paid-only models (`$0.00` invariant enforced).
- Orders Top 5 strictly descending by `weightedScore`.
- Immediately excludes a retired model via `ModelRegistry.markModelRetired(...)` and promotes the next highest eligible free model.

## 3. Baseline Seeded Catalog Order (With Day-1 + Configured Free Providers)
Before live user BYOK keys or live benchmark runs:
1. **Gemini 4 Hydrogen** (`Google` via Firebase AI Logic) — Active Day-1 via App Check
2. **GPT-OSS 120B (Groq LPU)** (`OpenAI` via Groq) — Unconfigured until BYOK key saved
3. **DeepSeek R1 (Free)** (`DeepSeek` via OpenRouter `:free`) — Unconfigured until BYOK key saved
4. **Gemini 3.8 Flash** (`Google` via Firebase AI Logic) — Active Day-1 via App Check
5. **Qwen 3 Coder (Free)** / **NVIDIA Nemotron 3 Super (Free)** — Ranked dynamically as providers connect and benchmark measurements arrive
