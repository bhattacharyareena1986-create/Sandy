/**
 * Remote Dynamic Model Registry ($0.00 Free-Tier Only).
 * Update broken or retired free model IDs here and redeploy in seconds—no Android APK rebuild required.
 */

export {
  buildUnifiedCapabilityRegistry,
  type CarbonCapabilityEntry,
  type CarbonCostTier,
  type CarbonDeprecationStatus,
  type CarbonModelModality,
  type CarbonReadinessState,
  type UnifiedDropdownSlot,
  type UnifiedStudioDropdown
} from "./fusion/capabilityRegistry.js";

export type ProviderKey =
  | "groq"
  | "gemini"
  | "cerebras"
  | "openrouter"
  | "mistral"
  | "nvidia_nim";

export type ModelCapability = "vision" | "coding" | "reasoning" | "json_mode";

export interface RegistryModelEntry {
  id: string;
  provider: ProviderKey;
  displayName: string;
  priority: number;
  capabilities: ModelCapability[];
  contextWindow: number;
  freeTier: true;
  aliases?: string[];
}

export interface RouteCandidate {
  provider: ProviderKey;
  modelId: string;
  displayName: string;
}

export const DEFAULT_PRIORITY_ORDER: ProviderKey[] = [
  "groq",
  "gemini",
  "cerebras",
  "openrouter",
  "mistral",
  "nvidia_nim"
];

export const FREE_MODEL_REGISTRY: RegistryModelEntry[] = [
  // Groq Cloud Free Tier
  {
    id: "openai/gpt-oss-120b",
    provider: "groq",
    displayName: "GPT-OSS 120B (Groq Free)",
    priority: 1,
    capabilities: ["coding", "reasoning", "json_mode"],
    contextWindow: 131_072,
    freeTier: true
  },
  {
    id: "qwen/qwen3.8-27b",
    provider: "groq",
    displayName: "Qwen 3.8 27B (Groq Free)",
    priority: 2,
    capabilities: ["coding", "reasoning", "json_mode"],
    contextWindow: 131_072,
    freeTier: true
  },
  {
    id: "llama-3.3-70b-versatile",
    provider: "groq",
    displayName: "Llama 3.3 70B Versatile (Groq Free)",
    priority: 3,
    capabilities: ["coding", "reasoning", "json_mode"],
    contextWindow: 131_072,
    freeTier: true,
    aliases: ["groq/llama-3.3-70b"]
  },
  {
    id: "llama-3.1-8b-instant",
    provider: "groq",
    displayName: "Llama 3.1 8B Instant (Groq Free)",
    priority: 4,
    capabilities: ["json_mode"],
    contextWindow: 131_072,
    freeTier: true
  },
  {
    id: "openai/gpt-oss-20b",
    provider: "groq",
    displayName: "GPT-OSS 20B (Groq Free)",
    priority: 5,
    capabilities: ["coding", "reasoning", "json_mode"],
    contextWindow: 131_072,
    freeTier: true
  },

  // Google AI Studio (Gemini Free Tier OpenAI-compatible endpoint)
  {
    id: "gemini-3.8-flash",
    provider: "gemini",
    displayName: "Gemini 3.8 Flash (Google AI Studio Free)",
    priority: 1,
    capabilities: ["vision", "coding", "reasoning", "json_mode"],
    contextWindow: 1_048_576,
    freeTier: true,
    aliases: ["gemini/gemini-3.8-flash", "gemini-2.5-pro"]
  },
  {
    id: "gemini-2.5-flash",
    provider: "gemini",
    displayName: "Gemini 2.5 Flash (Google AI Studio Free)",
    priority: 2,
    capabilities: ["vision", "coding", "reasoning", "json_mode"],
    contextWindow: 1_048_576,
    freeTier: true,
    aliases: ["gemini/gemini-2.0-flash", "gemini-2.0-flash"]
  },
  {
    id: "gemini-2.5-flash-lite",
    provider: "gemini",
    displayName: "Gemini 2.5 Flash Lite (Google AI Studio Free)",
    priority: 3,
    capabilities: ["vision", "json_mode"],
    contextWindow: 1_048_576,
    freeTier: true
  },
  {
    id: "gemini-2.5-pro",
    provider: "gemini",
    displayName: "Gemini 2.5 Pro (Google AI Studio Free)",
    priority: 4,
    capabilities: ["vision", "coding", "reasoning", "json_mode"],
    contextWindow: 1_048_576,
    freeTier: true
  },
  {
    id: "gemma-3-27b-it",
    provider: "gemini",
    displayName: "Gemma 3 27B IT (Google AI Free)",
    priority: 5,
    capabilities: ["coding", "json_mode"],
    contextWindow: 131_072,
    freeTier: true
  },

  // Cerebras Free Tier
  {
    id: "gpt-oss-120b",
    provider: "cerebras",
    displayName: "GPT-OSS 120B (Cerebras Free)",
    priority: 1,
    capabilities: ["coding", "reasoning", "json_mode"],
    contextWindow: 131_072,
    freeTier: true
  },
  {
    id: "qwen-3.8-27b",
    provider: "cerebras",
    displayName: "Qwen 3.8 27B (Cerebras Free)",
    priority: 2,
    capabilities: ["coding", "reasoning", "json_mode"],
    contextWindow: 131_072,
    freeTier: true
  },
  {
    id: "inkling-2-small",
    provider: "cerebras",
    displayName: "Inkling 2 Small (Cerebras Free)",
    priority: 3,
    capabilities: ["coding", "json_mode"],
    contextWindow: 65_536,
    freeTier: true
  },
  {
    id: "llama-3.3-70b",
    provider: "cerebras",
    displayName: "Llama 3.3 70B (Cerebras Free)",
    priority: 4,
    capabilities: ["coding", "reasoning", "json_mode"],
    contextWindow: 128_000,
    freeTier: true
  },
  {
    id: "llama3.1-8b",
    provider: "cerebras",
    displayName: "Llama 3.1 8B (Cerebras Free)",
    priority: 5,
    capabilities: ["coding", "json_mode"],
    contextWindow: 128_000,
    freeTier: true
  },
  {
    id: "qwen-3-32b",
    provider: "cerebras",
    displayName: "Qwen 3 32B (Cerebras Free)",
    priority: 6,
    capabilities: ["coding", "reasoning", "json_mode"],
    contextWindow: 65_536,
    freeTier: true
  },

  // OpenRouter Free Pool (STRICT `:free` suffix enforced!)
  {
    id: "nvidia/nemotron-3.5-super-vl:free",
    provider: "openrouter",
    displayName: "Nemotron 3.5 Super VL (OpenRouter :free)",
    priority: 1,
    capabilities: ["vision", "coding", "reasoning", "json_mode"],
    contextWindow: 131_072,
    freeTier: true
  },
  {
    id: "deepseek/deepseek-r1:free",
    provider: "openrouter",
    displayName: "DeepSeek R1 (OpenRouter :free)",
    priority: 2,
    capabilities: ["coding", "reasoning"],
    contextWindow: 64_000,
    freeTier: true
  },
  {
    id: "google/gemma-4-26b-a4b:free",
    provider: "openrouter",
    displayName: "Gemma 4 26B A4B (OpenRouter :free)",
    priority: 3,
    capabilities: ["vision", "coding", "reasoning", "json_mode"],
    contextWindow: 131_072,
    freeTier: true
  },
  {
    id: "meta-llama/llama-3.3-70b-instruct:free",
    provider: "openrouter",
    displayName: "Llama 3.3 70B Instruct (OpenRouter :free)",
    priority: 4,
    capabilities: ["coding", "reasoning", "json_mode"],
    contextWindow: 131_072,
    freeTier: true
  },
  {
    id: "google/gemma-3-27b-it:free",
    provider: "openrouter",
    displayName: "Gemma 3 27B IT (OpenRouter :free)",
    priority: 5,
    capabilities: ["vision", "coding", "json_mode"],
    contextWindow: 96_000,
    freeTier: true
  },
  {
    id: "openrouter/free",
    provider: "openrouter",
    displayName: "OpenRouter Auto Free Router",
    priority: 6,
    capabilities: ["coding", "reasoning"],
    contextWindow: 64_000,
    freeTier: true
  },

  // Mistral AI Free Tier
  {
    id: "mistral-small-latest",
    provider: "mistral",
    displayName: "Mistral Small (Mistral Free)",
    priority: 1,
    capabilities: ["coding", "json_mode"],
    contextWindow: 128_000,
    freeTier: true
  },
  {
    id: "codestral-latest",
    provider: "mistral",
    displayName: "Codestral (Mistral Free)",
    priority: 2,
    capabilities: ["coding", "json_mode"],
    contextWindow: 128_000,
    freeTier: true
  },
  {
    id: "mistral-large-latest",
    provider: "mistral",
    displayName: "Mistral Large (Mistral Free)",
    priority: 3,
    capabilities: ["coding", "reasoning", "json_mode"],
    contextWindow: 128_000,
    freeTier: true
  },

  // NVIDIA Build (NIM Free Credits)
  {
    id: "meta/llama-3.3-70b-instruct",
    provider: "nvidia_nim",
    displayName: "Llama 3.3 70B Instruct (NVIDIA NIM)",
    priority: 1,
    capabilities: ["coding", "reasoning", "json_mode"],
    contextWindow: 131_072,
    freeTier: true
  },
  {
    id: "nvidia/llama-3.1-nemotron-70b-instruct",
    provider: "nvidia_nim",
    displayName: "Nemotron 70B Instruct (NVIDIA NIM)",
    priority: 2,
    capabilities: ["reasoning", "coding"],
    contextWindow: 131_072,
    freeTier: true
  }
];

export const DEPRECATION_ALIASES: Record<string, string> = {
  "gemini-2.0-flash": "gemini-3.8-flash",
  "gemini-1.5-flash": "gemini-3.8-flash",
  "gemini-2.5-pro": "gemini-3.8-flash",
  "llama-3.1-70b-versatile": "llama-3.3-70b-versatile",
  "qwen-3-32b": "qwen-3.8-27b"
};

export function normalizeProviderKey(raw: string): ProviderKey | null {
  const lower = raw.trim().toLowerCase();
  switch (lower) {
    case "groq":
      return "groq";
    case "gemini":
    case "google":
    case "google_ai_studio":
    case "gemini_platform_direct":
      return "gemini";
    case "cerebras":
      return "cerebras";
    case "openrouter":
    case "openrouter_free":
      return "openrouter";
    case "mistral":
    case "mistral_direct":
      return "mistral";
    case "nvidia":
    case "nvidia_nim":
      return "nvidia_nim";
    default:
      return null;
  }
}

export interface PlanOptions {
  requestedModel?: string;
  preferredProvider?: string;
  excludeProviders?: string[];
  requiresVision?: boolean;
  configuredProviders: ProviderKey[];
  strictProvider?: boolean;
  modelsOverride?: RegistryModelEntry[];
  isModelDead?: (provider: ProviderKey, modelId: string) => boolean;
}

const MAX_MODELS_PER_PROVIDER_FALLBACK = 3;

/**
 * Builds an ordered failover candidate chain matching the requested mode
 * ("auto", "coding", "fast", "vision", or explicit "provider/model-id").
 * Automatically skips dead-cooled models and supplies backup models per provider
 * so a single HTTP 404/410 retirement never kills the failover chain.
 */
export function buildFailoverPlan(opts: PlanOptions): RouteCandidate[] {
  const catalog = opts.modelsOverride && opts.modelsOverride.length > 0
    ? opts.modelsOverride
    : FREE_MODEL_REGISTRY;
  const isDead = opts.isModelDead ?? (() => false);
  const rawModel = (opts.requestedModel ?? "auto").trim();
  const modeLower = rawModel.toLowerCase();
  const strict = Boolean(opts.strictProvider);
  const excluded = new Set(
    (opts.excludeProviders ?? [])
      .map((p) => normalizeProviderKey(p))
      .filter((p): p is ProviderKey => p !== null)
  );
  const configuredSet = new Set(opts.configuredProviders);
  const preferred = opts.preferredProvider
    ? normalizeProviderKey(opts.preferredProvider)
    : null;

  const orderProviders = (): ProviderKey[] => {
    const base = DEFAULT_PRIORITY_ORDER.filter(
      (p) => configuredSet.has(p) && !excluded.has(p)
    );
    if (preferred && base.includes(preferred)) {
      return [preferred, ...base.filter((p) => p !== preferred)];
    }
    return base;
  };

  const dedupe = (list: RouteCandidate[]): RouteCandidate[] => {
    const seen = new Set<string>();
    const out: RouteCandidate[] = [];
    for (const item of list) {
      const k = `${item.provider}:${item.modelId}`;
      if (!seen.has(k)) {
        seen.add(k);
        out.push(item);
      }
    }
    return out;
  };

  // Explicit "provider/model-id" check (only when prefix matches a known provider)
  const slashIdx = rawModel.indexOf("/");
  if (slashIdx > 0 && !["auto", "coding", "fast", "vision"].includes(modeLower)) {
    const prefix = rawModel.slice(0, slashIdx);
    const maybeProvider = normalizeProviderKey(prefix);
    if (maybeProvider) {
      const explicitModel = DEPRECATION_ALIASES[rawModel.slice(slashIdx + 1)] ?? rawModel.slice(slashIdx + 1);
      const explicit: RouteCandidate = {
        provider: maybeProvider,
        modelId: explicitModel,
        displayName: `${explicitModel} (${maybeProvider})`
      };
      if (strict) {
        if (excluded.has(maybeProvider) || !configuredSet.has(maybeProvider)) {
          return [];
        }
        // Only swap if the explicitly requested model is already in 404/410 dead-model cooldown.
        if (isDead(maybeProvider, explicitModel)) {
          return pickModelsForProvider(maybeProvider, "auto", Boolean(opts.requiresVision), catalog, isDead, 2);
        }
        return [explicit];
      }
      const primaryExtras = pickModelsForProvider(
        maybeProvider,
        "auto",
        Boolean(opts.requiresVision),
        catalog,
        isDead,
        MAX_MODELS_PER_PROVIDER_FALLBACK
      ).filter((c) => c.modelId !== explicitModel);
      const fallbacks = orderProviders()
        .filter((p) => p !== maybeProvider)
        .flatMap((p) => pickModelsForProvider(p, "auto", Boolean(opts.requiresVision), catalog, isDead, 2));
      if (excluded.has(maybeProvider)) {
        return dedupe(fallbacks);
      }
      const primaryList = isDead(maybeProvider, explicitModel)
        ? primaryExtras
        : [explicit, ...primaryExtras];
      return dedupe([...primaryList, ...fallbacks]);
    }
  }

  // Exact registry ID match when not a virtual alias
  if (!["auto", "coding", "fast", "vision"].includes(modeLower)) {
    const canonical = DEPRECATION_ALIASES[rawModel] ?? rawModel;
    const match = catalog.find(
      (m) => m.id === canonical || m.aliases?.includes(rawModel)
    );
    if (match) {
      if (strict) {
        if (!configuredSet.has(match.provider) || excluded.has(match.provider)) {
          return [];
        }
        if (isDead(match.provider, match.id)) {
          return pickModelsForProvider(match.provider, "auto", Boolean(opts.requiresVision), catalog, isDead, 2);
        }
        return [{ provider: match.provider, modelId: match.id, displayName: match.displayName }];
      }
      if (configuredSet.has(match.provider) && !excluded.has(match.provider)) {
        const primaryExtras = pickModelsForProvider(
          match.provider,
          "auto",
          Boolean(opts.requiresVision),
          catalog,
          isDead,
          MAX_MODELS_PER_PROVIDER_FALLBACK
        ).filter((c) => c.modelId !== match.id);
        const fallbacks = orderProviders()
          .filter((p) => p !== match.provider)
          .flatMap((p) => pickModelsForProvider(p, "auto", Boolean(opts.requiresVision), catalog, isDead, 2));
        const primaryList = isDead(match.provider, match.id)
          ? primaryExtras
          : [{ provider: match.provider, modelId: match.id, displayName: match.displayName }, ...primaryExtras];
        return dedupe([...primaryList, ...fallbacks]);
      }
    }
  }

  if (strict && preferred) {
    if (!configuredSet.has(preferred) || excluded.has(preferred)) {
      return [];
    }
    const effectiveMode = opts.requiresVision ? "vision" : modeLower;
    return pickModelsForProvider(
      preferred,
      effectiveMode,
      Boolean(opts.requiresVision),
      catalog,
      isDead,
      MAX_MODELS_PER_PROVIDER_FALLBACK
    );
  }

  const effectiveMode = opts.requiresVision ? "vision" : modeLower;
  // First pass: primary healthy model from every configured provider in priority order.
  // Second pass: backup healthy models from every configured provider (for 404/410 resilience).
  const ordered = orderProviders();
  const primaryPass: RouteCandidate[] = [];
  const backupPass: RouteCandidate[] = [];
  for (const p of ordered) {
    const picked = pickModelsForProvider(
      p,
      effectiveMode,
      Boolean(opts.requiresVision),
      catalog,
      isDead,
      MAX_MODELS_PER_PROVIDER_FALLBACK
    );
    if (picked.length > 0) primaryPass.push(picked[0]);
    if (picked.length > 1) backupPass.push(...picked.slice(1));
  }
  return dedupe([...primaryPass, ...backupPass]);
}

function pickModelsForProvider(
  provider: ProviderKey,
  mode: string,
  requiresVision: boolean,
  catalog: RegistryModelEntry[],
  isDead: (provider: ProviderKey, modelId: string) => boolean,
  limit: number
): RouteCandidate[] {
  const models = catalog
    .filter((m) => m.provider === provider && !isDead(provider, m.id))
    .sort((a, b) => a.priority - b.priority);
  if (models.length === 0) return [];

  let ordered: RegistryModelEntry[];
  if (requiresVision || mode === "vision") {
    ordered = models.filter((m) => m.capabilities.includes("vision"));
    if (ordered.length === 0) return [];
  } else if (mode === "coding") {
    const coding = models.filter((m) => m.capabilities.includes("coding"));
    const rest = models.filter((m) => !m.capabilities.includes("coding"));
    ordered = [...coding, ...rest];
  } else if (mode === "fast") {
    const fast = models.filter((m) => m.id.includes("instant") || m.id.includes("lite") || m.id.includes("8b"));
    const rest = models.filter((m) => !(m.id.includes("instant") || m.id.includes("lite") || m.id.includes("8b")));
    ordered = [...fast, ...rest];
  } else {
    ordered = models;
  }

  return ordered.slice(0, Math.max(1, limit)).map((chosen) => ({
    provider: chosen.provider,
    modelId: chosen.id,
    displayName: chosen.displayName
  }));
}
