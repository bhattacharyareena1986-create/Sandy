/**
 * Cloudflare Workers AI Daily Neuron Budget Tracker & Quota Telemetry (`SYS-01`).
 * Tracks estimated daily Neuron usage (10,000 Neurons/day, UTC 00:00 reset)
 * per authenticated uidHash using fast in-memory tracking + optional KV backing.
 */

import { SERVER_BRAND_NAME, SERVER_SERVICE_NAME, type GatewayEnv } from "./providers.js";
import { CLOUDFLARE_DAILY_FREE_NEURONS } from "./image/costEstimator.js";
import { jsonResponse } from "./security.js";

export interface DailyNeuronQuotaSnapshot {
  utc_day: string;
  daily_limit: number;
  used_neurons: number;
  remaining_neurons: number;
  used_pct: number;
  reset_utc: string;
  last_model?: string;
}

const MAX_QUOTA_ENTRIES = 512;
const dailyQuotaMap = new Map<string, DailyNeuronQuotaSnapshot>();

export function currentUtcDayKey(nowMs: number = Date.now()): string {
  return new Date(nowMs).toISOString().slice(0, 10);
}

function makeEmptySnapshot(utcDay: string): DailyNeuronQuotaSnapshot {
  return {
    utc_day: utcDay,
    daily_limit: CLOUDFLARE_DAILY_FREE_NEURONS,
    used_neurons: 0,
    remaining_neurons: CLOUDFLARE_DAILY_FREE_NEURONS,
    used_pct: 0,
    reset_utc: "00:00 UTC"
  };
}

function putBoundedQuota(cacheKey: string, snapshot: DailyNeuronQuotaSnapshot): void {
  if (dailyQuotaMap.has(cacheKey)) {
    dailyQuotaMap.delete(cacheKey);
  }
  dailyQuotaMap.set(cacheKey, snapshot);
  while (dailyQuotaMap.size > MAX_QUOTA_ENTRIES) {
    const oldest = dailyQuotaMap.keys().next().value;
    if (oldest === undefined) break;
    dailyQuotaMap.delete(oldest);
  }
}

export async function getDailyNeuronSnapshot(
  uidHash: string,
  env: GatewayEnv,
  nowMs: number = Date.now()
): Promise<DailyNeuronQuotaSnapshot> {
  const utcDay = currentUtcDayKey(nowMs);
  const cacheKey = `${utcDay}:${uidHash}`;
  const inMem = dailyQuotaMap.get(cacheKey);
  if (inMem) return inMem;

  if (env.VIDEO_JOBS_KV) {
    try {
      const raw = await env.VIDEO_JOBS_KV.get(`quota:${cacheKey}`);
      if (raw) {
        const parsed = JSON.parse(raw) as DailyNeuronQuotaSnapshot;
        if (parsed && parsed.utc_day === utcDay && typeof parsed.used_neurons === "number") {
          putBoundedQuota(cacheKey, parsed);
          return parsed;
        }
      }
    } catch {
      // Fail open to clean snapshot if KV read fails
    }
  }

  return makeEmptySnapshot(utcDay);
}

export async function recordDailyNeuronUsage(
  uidHash: string,
  neuronsSpent: number,
  modelId: string,
  env: GatewayEnv,
  nowMs: number = Date.now()
): Promise<DailyNeuronQuotaSnapshot> {
  const safeNeurons = Number.isFinite(neuronsSpent) ? Math.max(0, neuronsSpent) : 0;
  const current = await getDailyNeuronSnapshot(uidHash, env, nowMs);
  const updatedUsed = Math.round((current.used_neurons + safeNeurons) * 10) / 10;
  const remaining = Math.max(0, Math.round((CLOUDFLARE_DAILY_FREE_NEURONS - updatedUsed) * 10) / 10);
  const usedPct = Math.min(
    100,
    Math.round((updatedUsed / CLOUDFLARE_DAILY_FREE_NEURONS) * 1000) / 10
  );
  const next: DailyNeuronQuotaSnapshot = {
    utc_day: current.utc_day,
    daily_limit: CLOUDFLARE_DAILY_FREE_NEURONS,
    used_neurons: updatedUsed,
    remaining_neurons: remaining,
    used_pct: usedPct,
    reset_utc: "00:00 UTC",
    last_model: modelId
  };
  const cacheKey = `${current.utc_day}:${uidHash}`;
  putBoundedQuota(cacheKey, next);

  if (env.VIDEO_JOBS_KV && safeNeurons > 0) {
    try {
      await env.VIDEO_JOBS_KV.put(`quota:${cacheKey}`, JSON.stringify(next), {
        expirationTtl: 86_400
      });
    } catch {
      // Non-fatal KV persistence failure
    }
  }
  return next;
}

export function buildNeuronQuotaHeaders(snapshot: DailyNeuronQuotaSnapshot): Record<string, string> {
  return {
    "X-Neuron-Utc-Day": snapshot.utc_day,
    "X-Neuron-Daily-Limit": String(snapshot.daily_limit),
    "X-Neuron-Used": String(snapshot.used_neurons),
    "X-Neuron-Remaining": String(snapshot.remaining_neurons),
    "X-Neuron-Used-Pct": String(snapshot.used_pct),
    "X-Neuron-Reset-Utc": snapshot.reset_utc
  };
}

export async function handleGetQuota(
  uidHash: string,
  env: GatewayEnv,
  authHeaders: Record<string, string>,
  nowMs: number = Date.now()
): Promise<Response> {
  const snapshot = await getDailyNeuronSnapshot(uidHash, env, nowMs);
  const quotaHeaders = buildNeuronQuotaHeaders(snapshot);
  return jsonResponse(
    {
      brand_name: SERVER_BRAND_NAME,
      service: SERVER_SERVICE_NAME,
      ...snapshot,
      workers_ai_bound: Boolean(env.AI && typeof env.AI.run === "function"),
      rate_limiter_bound: Boolean(env.MY_RATE_LIMITER || env.RATE_LIMITER),
      fallback_rate_limiter_active: !Boolean(env.MY_RATE_LIMITER || env.RATE_LIMITER)
    },
    200,
    {
      ...authHeaders,
      ...quotaHeaders,
      "Cache-Control": "no-store"
    }
  );
}

export function clearQuotaTrackerForTest(): void {
  dailyQuotaMap.clear();
}
