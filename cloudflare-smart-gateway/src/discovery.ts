/**
 * Self-Updating Live Multi-Provider Free Model Discovery Engine + 6-hour Dead-Model Cooldown Cache.
 *
 * Dynamically queries live `/models` endpoints across ALL configured providers:
 *   - OpenRouter (strictly $0.00 prompt & completion + `:free` / `openrouter/free`)
 *   - Groq
 *   - NVIDIA NIM
 *   - Google AI Studio (Gemini)
 *   - Mistral
 *   - Cerebras
 *
 * Merges live-discovered IDs with curated priority metadata from `FREE_MODEL_REGISTRY`,
 * automatically prunes retired hardcoded IDs when a provider's live catalog succeeds,
 * and adds newly released free chat/reasoning models immediately without APK rebuilds.
 */

import {
  getProviderExtraHeaders,
  getProviderKeyPool,
  listConfiguredProviders,
  type GatewayEnv
} from "./providers.js";
import {
  DEFAULT_PRIORITY_ORDER,
  FREE_MODEL_REGISTRY,
  type ModelCapability,
  type ProviderKey,
  type RegistryModelEntry
} from "./registry.js";

export const DISCOVERY_CACHE_TTL_MS = 6 * 60 * 60 * 1000; // 6 hours
export const DEAD_MODEL_COOLDOWN_MS = 6 * 60 * 60 * 1000; // 6 hours
const DISCOVERY_TIMEOUT_MS = 6_500;
const DISCOVERY_CACHE_URL = "https://sandy-discovery-cache.internal/v1/models/catalog";

export interface ProviderDiscoveryStatus {
  provider: ProviderKey;
  configured: boolean;
  source: "live" | "curated_fallback" | "unconfigured";
  discovered_count: number;
  kept_count: number;
  added_count: number;
  pruned_ids: string[];
  http_status?: number;
  error?: string;
}

export interface LiveDiscoveryResult {
  models: RegistryModelEntry[];
  updatedAt: string;
  etag: string;
  cacheHit: boolean;
  cacheTtlSeconds: number;
  addedModels: string[];
  prunedModels: string[];
  deadCooldownModels: string[];
  providerStatuses: ProviderDiscoveryStatus[];
}

function computeCatalogEtag(updatedAt: string, models: RegistryModelEntry[]): string {
  const seed = `${updatedAt}|${models.map((m) => `${m.provider}:${m.id}`).join(",")}`;
  let hash = 2166136261;
  for (let i = 0; i < seed.length; i++) {
    hash ^= seed.charCodeAt(i);
    hash = Math.imul(hash, 16777619);
  }
  return `"apex-m-${(hash >>> 0).toString(16)}"`;
}

export interface DeadModelEntry {
  provider: ProviderKey;
  modelId: string;
  status: number;
  untilMs: number;
  reason?: string;
}

class DeadModelCooldownStore {
  private readonly entries = new Map<string, DeadModelEntry>();

  private key(provider: ProviderKey, modelId: string): string {
    return `${provider}:${modelId.trim()}`;
  }

  markDead(
    provider: ProviderKey,
    modelId: string,
    status: number,
    nowMs: number,
    reason?: string
  ): void {
    const cleanId = modelId.trim();
    if (!cleanId) return;
    this.entries.set(this.key(provider, cleanId), {
      provider,
      modelId: cleanId,
      status,
      untilMs: nowMs + DEAD_MODEL_COOLDOWN_MS,
      reason: reason?.slice(0, 160)
    });
  }

  isDead(provider: ProviderKey, modelId: string, nowMs: number): boolean {
    const k = this.key(provider, modelId);
    const entry = this.entries.get(k);
    if (!entry) return false;
    if (entry.untilMs <= nowMs) {
      this.entries.delete(k);
      return false;
    }
    return true;
  }

  listActiveDeadKeys(nowMs: number): string[] {
    const out: string[] = [];
    for (const [k, entry] of this.entries.entries()) {
      if (entry.untilMs <= nowMs) {
        this.entries.delete(k);
      } else {
        out.push(k);
      }
    }
    return out.sort();
  }

  clearAll(): void {
    this.entries.clear();
  }
}

export const sharedDeadModelStore = new DeadModelCooldownStore();

interface CachedCatalog {
  expiresAtMs: number;
  fingerprint: string;
  result: Omit<LiveDiscoveryResult, "cacheHit" | "deadCooldownModels">;
}

let inMemoryDiscoveryCache: CachedCatalog | null = null;

export function clearDiscoveryCacheForTest(): void {
  inMemoryDiscoveryCache = null;
}

function getCacheApi(): Cache | null {
  try {
    const maybeCaches = (globalThis as unknown as { caches?: { default?: Cache } }).caches;
    return maybeCaches?.default ?? null;
  } catch {
    return null;
  }
}

function computeConfigFingerprint(env: GatewayEnv): string {
  return listConfiguredProviders(env)
    .sort()
    .map((p) => `${p}:${getProviderKeyPool(env, p).length}`)
    .join("|");
}

const EXCLUDED_MODEL_PATTERNS = [
  /embed/i,
  /rerank/i,
  /whisper/i,
  /distil-whisper/i,
  /\btts\b/i,
  /-tts\b/i,
  /\basr\b/i,
  /transcri/i,
  /voxtral/i,
  /playai/i,
  /orpheus/i,
  /\bguard\b/i,
  /prompt-guard/i,
  /safeguard/i,
  /moderation/i,
  /\bocr\b/i,
  /\bclip\b/i,
  /imagen/i,
  /\bveo\b/i,
  /\baqa\b/i,
  /diffusion/i,
  /\bflux\b/i,
  /sdxl/i,
  /stable-diffusion/i,
  /reward/i,
  /\bparse\b/i,
  /bge-/i,
  /nv-embed/i,
  /e5-/i,
  /deplot/i,
  /audio/i,
  /speech/i,
  /robotics/i,
  /computer-use/i,
  /realtime/i,
  /native-audio/i
];

function isChatCapableId(id: string): boolean {
  const lower = id.trim().toLowerCase();
  if (!lower) return false;
  return !EXCLUDED_MODEL_PATTERNS.some((re) => re.test(lower));
}

function isZeroPrice(val: unknown): boolean {
  if (val === 0) return true;
  if (typeof val !== "string") return false;
  const trimmed = val.trim();
  if (!trimmed) return false;
  const parsed = Number(trimmed);
  return Number.isFinite(parsed) && parsed === 0;
}

function inferCapabilities(id: string, provider: ProviderKey): ModelCapability[] {
  const lower = id.toLowerCase();
  const caps = new Set<ModelCapability>();
  if (
    lower.includes("vision") ||
    lower.includes("-vl") ||
    lower.includes("vl-") ||
    lower.includes("gemini-2.5") ||
    lower.includes("gemini-2.0") ||
    lower.includes("gemini-flash") ||
    lower.includes("gemma-3-27b") ||
    lower.includes("gemma-3-12b") ||
    lower.includes("pixtral") ||
    lower.includes("llava") ||
    lower.includes("llama-4") ||
    lower.includes("qwen2.5-vl") ||
    lower.includes("nemotron-nano-12b-v2-vl")
  ) {
    caps.add("vision");
  }
  if (
    lower.includes("coder") ||
    lower.includes("codestral") ||
    lower.includes("deepseek") ||
    lower.includes("llama-3.3") ||
    lower.includes("llama-4") ||
    lower.includes("qwen") ||
    lower.includes("mistral") ||
    lower.includes("gemini") ||
    lower.includes("gpt-oss") ||
    lower.includes("devstral") ||
    lower.includes("gemma-3")
  ) {
    caps.add("coding");
  }
  if (
    lower.includes("r1") ||
    lower.includes("reason") ||
    lower.includes("think") ||
    lower.includes("pro") ||
    lower.includes("70b") ||
    lower.includes("120b") ||
    lower.includes("nemotron") ||
    lower.includes("qwq") ||
    lower.includes("qwen-3") ||
    lower.includes("qwen3") ||
    lower.includes("gpt-oss")
  ) {
    caps.add("reasoning");
  }
  if (provider === "groq" || provider === "gemini" || provider === "cerebras" || provider === "mistral") {
    caps.add("json_mode");
  }
  if (caps.size === 0) {
    caps.add("coding");
  }
  return Array.from(caps);
}

function prettyDisplayName(id: string, provider: ProviderKey): string {
  const providerLabel: Record<ProviderKey, string> = {
    groq: "Groq Free",
    gemini: "Google AI Studio Free",
    cerebras: "Cerebras Free",
    openrouter: "OpenRouter :free",
    mistral: "Mistral Free",
    nvidia_nim: "NVIDIA NIM"
  };
  const cleanId = id.replace(/:free$/i, "");
  const shortPart = cleanId.includes("/") ? cleanId.split("/").slice(-1)[0] : cleanId;
  const formatted = shortPart
    .split(/[-_]+/)
    .filter(Boolean)
    .map((tok) => {
      if (/^(v?\d|70b|32b|27b|20b|12b|8b|7b|120b|r1|vl|it|oss)$/i.test(tok)) {
        return tok.toUpperCase();
      }
      return tok.charAt(0).toUpperCase() + tok.slice(1);
    })
    .join(" ");
  return `${formatted} (${providerLabel[provider]})`;
}

function isLikelyFreeGeminiModel(id: string): boolean {
  const lower = id.toLowerCase();
  if (!isChatCapableId(lower)) return false;
  if (lower.includes("ultra") || lower.includes("exp-0827")) return false;
  return lower.includes("gemini") || lower.includes("gemma-3") || lower.includes("gemma-2");
}

interface RawDiscoveredModel {
  id: string;
  displayName?: string;
  contextWindow?: number;
  supportsVision?: boolean;
}

async function fetchProviderLiveModels(
  provider: ProviderKey,
  apiKey: string,
  fetchImpl: typeof fetch
): Promise<{ ok: boolean; status: number; models: RawDiscoveredModel[]; error?: string }> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort("discovery timeout"), DISCOVERY_TIMEOUT_MS);

  try {
    let url: string;
    const headers: Record<string, string> = {
      Accept: "application/json",
      ...getProviderExtraHeaders(provider, apiKey)
    };

    switch (provider) {
      case "openrouter":
        url = "https://openrouter.ai/api/v1/models";
        headers.Authorization = `Bearer ${apiKey}`;
        break;
      case "groq":
        url = "https://api.groq.com/openai/v1/models";
        headers.Authorization = `Bearer ${apiKey}`;
        break;
      case "nvidia_nim":
        url = "https://integrate.api.nvidia.com/v1/models";
        headers.Authorization = `Bearer ${apiKey}`;
        break;
      case "gemini":
        // Pass key in header so it never leaks into URL logs.
        url = "https://generativelanguage.googleapis.com/v1beta/models";
        headers["x-goog-api-key"] = apiKey;
        break;
      case "mistral":
        url = "https://api.mistral.ai/v1/models";
        headers.Authorization = `Bearer ${apiKey}`;
        break;
      case "cerebras":
        url = "https://api.cerebras.ai/v1/models";
        headers.Authorization = `Bearer ${apiKey}`;
        break;
    }

    const resp = await fetchImpl(url, {
      method: "GET",
      headers,
      signal: controller.signal
    });
    clearTimeout(timer);

    if (!resp.ok) {
      await resp.body?.cancel().catch(() => {});
      return { ok: false, status: resp.status, models: [], error: `HTTP ${resp.status}` };
    }

    const payload = (await resp.json()) as Record<string, unknown>;
    const out: RawDiscoveredModel[] = [];

    if (provider === "gemini") {
      const list = Array.isArray(payload.models) ? payload.models : [];
      for (const item of list) {
        if (!item || typeof item !== "object") continue;
        const m = item as Record<string, unknown>;
        const rawName = typeof m.name === "string" ? m.name.trim() : "";
        const id = rawName.startsWith("models/") ? rawName.slice("models/".length) : rawName;
        const methods = Array.isArray(m.supportedGenerationMethods)
          ? m.supportedGenerationMethods.map(String)
          : [];
        if (!id || !methods.includes("generateContent")) continue;
        if (!isLikelyFreeGeminiModel(id)) continue;
        out.push({
          id,
          displayName: typeof m.displayName === "string" ? `${m.displayName} (Google AI Studio Free)` : undefined,
          contextWindow: typeof m.inputTokenLimit === "number" ? m.inputTokenLimit : 1_048_576
        });
      }
      return { ok: true, status: resp.status, models: out };
    }

    const list = Array.isArray(payload.data) ? payload.data : [];
    for (const item of list) {
      if (!item || typeof item !== "object") continue;
      const m = item as Record<string, unknown>;
      const id = typeof m.id === "string" ? m.id.trim() : "";
      if (!id) continue;

      if (provider === "openrouter") {
        const isFreeSlug = id.endsWith(":free") || id === "openrouter/free";
        if (!isFreeSlug) continue;
        const pricing = (m.pricing && typeof m.pricing === "object"
          ? m.pricing
          : null) as Record<string, unknown> | null;
        if (pricing) {
          if (!isZeroPrice(pricing.prompt) || !isZeroPrice(pricing.completion)) {
            continue;
          }
        }
        if (!isChatCapableId(id)) continue;
        const arch = (m.architecture && typeof m.architecture === "object"
          ? m.architecture
          : null) as Record<string, unknown> | null;
        const modality = typeof arch?.modality === "string" ? arch.modality.toLowerCase() : "";
        out.push({
          id,
          displayName: typeof m.name === "string" && m.name.trim() ? m.name.trim() : undefined,
          contextWindow: typeof m.context_length === "number" ? m.context_length : 64_000,
          supportsVision: modality.includes("image")
        });
        continue;
      }

      if (provider === "groq") {
        if (m.active === false) continue;
        if (!isChatCapableId(id)) continue;
        out.push({
          id,
          contextWindow: typeof m.context_window === "number" ? m.context_window : 131_072
        });
        continue;
      }

      if (provider === "mistral") {
        if (m.deprecation != null) continue;
        if (!isChatCapableId(id)) continue;
        const caps = (m.capabilities && typeof m.capabilities === "object"
          ? m.capabilities
          : null) as Record<string, unknown> | null;
        if (caps && caps.completion_chat === false) continue;
        out.push({
          id,
          contextWindow: typeof m.max_context_length === "number" ? m.max_context_length : 128_000,
          supportsVision: caps?.vision === true
        });
        continue;
      }

      if (provider === "nvidia_nim") {
        if (!isChatCapableId(id)) continue;
        out.push({
          id,
          contextWindow: typeof m.context_length === "number" ? m.context_length : 131_072
        });
        continue;
      }

      if (provider === "cerebras") {
        if (!isChatCapableId(id)) continue;
        out.push({
          id,
          contextWindow: typeof m.context_length === "number" ? m.context_length : 128_000
        });
      }
    }

    return { ok: true, status: resp.status, models: out };
  } catch (err) {
    clearTimeout(timer);
    return {
      ok: false,
      status: 0,
      models: [],
      error: err instanceof Error ? err.message.slice(0, 120) : String(err).slice(0, 120)
    };
  }
}

export interface DiscoverModelsOptions {
  forceRefresh?: boolean;
  fetchFn?: typeof fetch;
  nowFn?: () => number;
  skipNetwork?: boolean;
}

/**
 * Discovers live free models from all configured providers with 6-hour caching.
 * Automatically prunes retired hardcoded model IDs when a provider's live catalog succeeds,
 * and adds newly released free models with sensible capabilities & priority ranking.
 */
export async function discoverLiveModels(
  env: GatewayEnv,
  options: DiscoverModelsOptions = {}
): Promise<LiveDiscoveryResult> {
  const nowFn = options.nowFn ?? Date.now;
  const nowMs = nowFn();
  const fetchImpl = options.fetchFn ?? fetch;
  const forceRefresh = Boolean(options.forceRefresh);
  const fingerprint = computeConfigFingerprint(env);
  const cacheTtlSeconds = Math.floor(DISCOVERY_CACHE_TTL_MS / 1000);
  const deadCooldownModels = sharedDeadModelStore.listActiveDeadKeys(nowMs);

  // Fast path: return in-memory cache if valid and not forced to refresh.
  if (!forceRefresh && !options.skipNetwork && inMemoryDiscoveryCache) {
    if (inMemoryDiscoveryCache.expiresAtMs > nowMs && inMemoryDiscoveryCache.fingerprint === fingerprint) {
      return {
        ...inMemoryDiscoveryCache.result,
        cacheHit: true,
        deadCooldownModels
      };
    }
  }

  // Secondary path: Cloudflare Cache API for cross-isolate reuse.
  const cacheApi = !forceRefresh && !options.skipNetwork ? getCacheApi() : null;
  if (cacheApi) {
    try {
      const hit = await cacheApi.match(DISCOVERY_CACHE_URL);
      if (hit) {
        const parsed = (await hit.json()) as CachedCatalog;
        if (parsed && parsed.expiresAtMs > nowMs && parsed.fingerprint === fingerprint) {
          inMemoryDiscoveryCache = parsed;
          return {
            ...parsed.result,
            cacheHit: true,
            deadCooldownModels
          };
        }
      }
    } catch {
      // Cache API unavailable or corrupt; proceed to live discovery.
    }
  }

  const configuredProviders = listConfiguredProviders(env);
  const configuredSet = new Set(configuredProviders);
  const mergedModels: RegistryModelEntry[] = [];
  const addedModels: string[] = [];
  const prunedModels: string[] = [];
  const providerStatuses: ProviderDiscoveryStatus[] = [];

  await Promise.all(
    DEFAULT_PRIORITY_ORDER.map(async (provider) => {
      const curated = FREE_MODEL_REGISTRY.filter((m) => m.provider === provider).sort(
        (a, b) => a.priority - b.priority
      );

      if (!configuredSet.has(provider)) {
        mergedModels.push(...curated);
        providerStatuses.push({
          provider,
          configured: false,
          source: "unconfigured",
          discovered_count: 0,
          kept_count: curated.length,
          added_count: 0,
          pruned_ids: []
        });
        return;
      }

      if (options.skipNetwork) {
        mergedModels.push(...curated);
        providerStatuses.push({
          provider,
          configured: true,
          source: "curated_fallback",
          discovered_count: 0,
          kept_count: curated.length,
          added_count: 0,
          pruned_ids: []
        });
        return;
      }

      const apiKey = getProviderKeyPool(env, provider)[0];
      const live = await fetchProviderLiveModels(provider, apiKey, fetchImpl);

      if (!live.ok || live.models.length === 0) {
        mergedModels.push(...curated);
        providerStatuses.push({
          provider,
          configured: true,
          source: "curated_fallback",
          discovered_count: 0,
          kept_count: curated.length,
          added_count: 0,
          pruned_ids: [],
          http_status: live.status || undefined,
          error: live.error ?? (live.ok ? "Empty live catalog" : "Discovery failed")
        });
        return;
      }

      const liveMap = new Map<string, RawDiscoveredModel>();
      for (const m of live.models) {
        if (!liveMap.has(m.id)) {
          liveMap.set(m.id, m);
        }
      }

      const curatedKept: RegistryModelEntry[] = [];
      const providerPruned: string[] = [];
      const seenIds = new Set<string>();

      for (const c of curated) {
        if (liveMap.has(c.id)) {
          const liveMeta = liveMap.get(c.id)!;
          curatedKept.push({
            ...c,
            contextWindow: liveMeta.contextWindow ?? c.contextWindow,
            capabilities: liveMeta.supportsVision
              ? Array.from(new Set<ModelCapability>([...c.capabilities, "vision"]))
              : c.capabilities
          });
          seenIds.add(c.id);
        } else {
          providerPruned.push(c.id);
          prunedModels.push(`${provider}:${c.id}`);
        }
      }

      // Add newly discovered live models (cap per provider to keep payload nimble for 4GB RAM devices).
      const MAX_NEW_PER_PROVIDER = 12;
      let nextPriority = Math.max(10, curatedKept.length + 1);
      const newlyAdded: RegistryModelEntry[] = [];
      for (const raw of liveMap.values()) {
        if (seenIds.has(raw.id)) continue;
        if (newlyAdded.length >= MAX_NEW_PER_PROVIDER) break;
        const caps = inferCapabilities(raw.id, provider);
        if (raw.supportsVision && !caps.includes("vision")) {
          caps.push("vision");
        }
        newlyAdded.push({
          id: raw.id,
          provider,
          displayName: raw.displayName ?? prettyDisplayName(raw.id, provider),
          priority: nextPriority++,
          capabilities: caps,
          contextWindow: raw.contextWindow ?? 64_000,
          freeTier: true
        });
        addedModels.push(`${provider}:${raw.id}`);
      }

      mergedModels.push(...curatedKept, ...newlyAdded);
      providerStatuses.push({
        provider,
        configured: true,
        source: "live",
        discovered_count: liveMap.size,
        kept_count: curatedKept.length,
        added_count: newlyAdded.length,
        pruned_ids: providerPruned,
        http_status: live.status
      });
    })
  );

  // Maintain deterministic provider order + priority ranking.
  const providerOrder = new Map<ProviderKey, number>(
    DEFAULT_PRIORITY_ORDER.map((p, idx) => [p, idx])
  );
  mergedModels.sort((a, b) => {
    const pDiff = (providerOrder.get(a.provider) ?? 99) - (providerOrder.get(b.provider) ?? 99);
    if (pDiff !== 0) return pDiff;
    return a.priority - b.priority;
  });

  const updatedAtIso = new Date(nowMs).toISOString();
  const payloadWithoutMeta: Omit<LiveDiscoveryResult, "cacheHit" | "deadCooldownModels"> = {
    models: mergedModels,
    updatedAt: updatedAtIso,
    etag: computeCatalogEtag(updatedAtIso, mergedModels),
    cacheTtlSeconds,
    addedModels: addedModels.sort(),
    prunedModels: prunedModels.sort(),
    providerStatuses: providerStatuses.sort(
      (a, b) => (providerOrder.get(a.provider) ?? 99) - (providerOrder.get(b.provider) ?? 99)
    )
  };

  if (!options.skipNetwork) {
    const cached: CachedCatalog = {
      expiresAtMs: nowMs + DISCOVERY_CACHE_TTL_MS,
      fingerprint,
      result: payloadWithoutMeta
    };
    inMemoryDiscoveryCache = cached;
    const writeCache = getCacheApi();
    if (writeCache) {
      try {
        await writeCache.put(
          DISCOVERY_CACHE_URL,
          new Response(JSON.stringify(cached), {
            headers: {
              "Content-Type": "application/json",
              "Cache-Control": `public, max-age=${cacheTtlSeconds}`
            }
          })
        );
      } catch {
        // Ignore Cache API write errors in local test runtimes.
      }
    }
  }

  return {
    ...payloadWithoutMeta,
    cacheHit: false,
    deadCooldownModels
  };
}
