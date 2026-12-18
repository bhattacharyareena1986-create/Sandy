# Automatic Quota Recovery & Persistence Report

## 1. Failure Classification (`ProviderRateLimitMonitor` & `RetryPolicyEngine`)
- **Recoverable Limits (Auto-Recovery Enabled):**
  - `RPM_EXHAUSTED` (requests per minute)
  - `TPM_EXHAUSTED` (tokens per minute)
  - `RPD_EXHAUSTED` (daily quota)
  - `MODEL_QUOTA_EXHAUSTED` (`HTTP 429` / `RESOURCE_EXHAUSTED`)
  - `UNKNOWN_LIMIT` (transient network/5xx limit)
- **Non-Recoverable Errors (Immediate Clear User Diagnostic, No Infinite Retry Loop):**
  - `AUTH_ERROR` (`HTTP 401`/`403`, invalid API key, App Check rejection)
  - `BILLING_RESTRICTION` (billing/spend-cap block)
- Honors authoritative `Retry-After` / `x-ratelimit-reset-*` headers or applies bounded jittered exponential backoff (`5s`..`3600s`, max 4 attempts).

## 2. Background WorkManager Scheduling & Persistent Queue
- **Room Database (`SuperMixedDatabase` v2 + `MIGRATION_1_2`):**
  - Added `deferred_tasks` (`DeferredTaskDao`) and `project_versions` (`ProjectVersionDao`), plus V3 nullable metadata columns on `messages` (`thinkingMode`, `ensembleMode`, `tracesJson`, `artifactsJson`, `previewHtml`).
  - Retained `OnConflictStrategy.IGNORE` + `@Update` on `ConversationEntity` so child messages are never wiped by `ForeignKey.CASCADE`.
- **WorkManager (`WorkManagerQuotaResetScheduler` + `QuotaRecoveryWorker`):**
  - Enqueues unique `NetworkType.CONNECTED` background checks keyed as `"quota_recovery_${provider.id}"`.
  - When a probe succeeds, `QuotaRecoveryManager.markProviderRecovered(...)` clears cooldowns, restores `ModelAvailabilityStatus.FREE_API_AVAILABLE`, marks queued tasks recovered, and restores `isUnifiedEngineAvailable` automatically.

## 3. Observed Test Evidence
- `V3AuditBenchmarkQuotaPreviewTest` verified:
  1. Authentic SQLite v1 -> v2 `MIGRATION_1_2` preserves saved threads and messages cleanly.
  2. `QuotaRecoveryManager` classifies `429` vs `401`, persists `DeferredTaskEntity`, schedules `"quota_recovery_groq"` in WorkManager (`WorkManagerTestInitHelper`), and `QuotaRecoveryWorker.doWork()` transitions `isUnifiedEngineAvailable` from `false` back to `true` after a `MockWebServer` HTTP `200` recovery response.
