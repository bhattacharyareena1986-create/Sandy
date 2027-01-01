/**
 * Carbon Fusion Capability-Aware Provider Scoring & Circuit-Breaker Routing Engine (Stage 3).
 * Never crashes when video secrets are absent; automatically yields FREE_DIRECTOR_STORYBOARD_MODE
 * when zero paid video keys are configured on the Cloudflare Worker.
 */

import type { GatewayEnv } from "../providers.js";
import { estimateVideoCost } from "./costEstimator.js";
import type {
  ProviderScoreBreakdown,
  ReferenceMediaInput,
  VideoAspectRatio,
  VideoIntent,
  VideoProviderCatalogEntry,
  VideoProviderId,
  VideoResolutionTier
} from "./types.js";

export type VideoCircuitFailureClass = "QUOTA_EXHAUSTED" | "DEPRECATED_OR_GONE" | "TRANSIENT";

export interface VideoCircuitState {
  count: number;
  openUntilMs: number;
  failureClass: VideoCircuitFailureClass;
  reason?: string;
}

export function classifyVideoUpstreamFailure(err: unknown, httpStatus?: number): VideoCircuitFailureClass {
  const msg = err instanceof Error ? err.message : String(err ?? "");
  const lower = msg.toLowerCase();
  if (
    httpStatus === 429 ||
    httpStatus === 402 ||
    /\b(429|402|resource_exhausted|insufficient_quota|credits_depleted|monthly credits exceeded|quota|rate_limit|rate limit|billing|balance)\b/i.test(lower)
  ) {
    return "QUOTA_EXHAUSTED";
  }
  if (
    httpStatus === 404 ||
    httpStatus === 410 ||
    /\b(404|410|model not found|deprecated|shut down|gone|does not exist|upstream_model_unavailable)\b/i.test(lower)
  ) {
    return "DEPRECATED_OR_GONE";
  }
  return "TRANSIENT";
}

class VideoProviderCircuitBreaker {
  private readonly failures = new Map<VideoProviderId, VideoCircuitState>();

  getState(provider: VideoProviderId, nowMs: number): VideoCircuitState | null {
    const state = this.failures.get(provider);
    if (!state || state.openUntilMs <= nowMs) return null;
    return state;
  }

  isOpen(provider: VideoProviderId, nowMs: number): boolean {
    return this.getState(provider, nowMs) !== null;
  }

  isQuotaExhausted(provider: VideoProviderId, nowMs: number): boolean {
    return this.getState(provider, nowMs)?.failureClass === "QUOTA_EXHAUSTED";
  }

  recordSuccess(provider: VideoProviderId): void {
    this.failures.delete(provider);
  }

  recordFailure(
    provider: VideoProviderId,
    nowMs: number,
    failureClass: VideoCircuitFailureClass = "TRANSIENT",
    options?: { retryAfterMs?: number | null; reason?: string }
  ): void {
    const prev = this.failures.get(provider)?.count ?? 0;
    const count = prev + 1;
    let cooldownMs: number;
    if (failureClass === "QUOTA_EXHAUSTED") {
      cooldownMs = options?.retryAfterMs ?? (count >= 2 ? 3_600_000 : 900_000);
    } else if (failureClass === "DEPRECATED_OR_GONE") {
      cooldownMs = 24 * 3_600_000;
    } else {
      cooldownMs = count >= 2 ? 120_000 : 15_000;
    }
    this.failures.set(provider, {
      count,
      openUntilMs: nowMs + cooldownMs,
      failureClass,
      reason: options?.reason
    });
  }

  clear(): void {
    this.failures.clear();
  }
}

export const sharedVideoCircuitBreaker = new VideoProviderCircuitBreaker();

export function hasConfiguredPaidVideoSecret(env: GatewayEnv, provider: VideoProviderId): boolean {
  switch (provider) {
    case "gemini_omni":
      return Boolean(env.GEMINI_OMNI_API_KEY?.trim());
    case "kling":
      return Boolean(env.KLING_API_KEY?.trim());
    case "meta_muse":
      return Boolean(env.META_MUSE_API_KEY?.trim());
    case "seedance":
      return Boolean(env.SEEDANCE_API_KEY?.trim() || env.BYTEPLUS_API_KEY?.trim());
    case "wan":
      return Boolean(env.DASHSCOPE_API_KEY?.trim());
    case "veo":
      return Boolean(env.GEMINI_VEO_API_KEY?.trim() || env.VEO_API_KEY?.trim());
    case "huggingface":
      return Boolean(env.HF_TOKEN?.trim());
    case "runway":
      return Boolean(env.RUNWAY_API_KEY?.trim());
    case "sora":
      return Boolean(env.OPENAI_API_KEY?.trim());
  }
}

export function listConfiguredPaidVideoProviders(env: GatewayEnv): VideoProviderId[] {
  const order: VideoProviderId[] = [
    "gemini_omni",
    "veo",
    "huggingface",
    "kling",
    "meta_muse",
    "seedance",
    "wan",
    "sora",
    "runway"
  ];
  return order.filter((p) => hasConfiguredPaidVideoSecret(env, p));
}

export function buildVideoProviderCatalog(env: GatewayEnv): VideoProviderCatalogEntry[] {
  const entries: VideoProviderCatalogEntry[] = [
    {
      provider: "gemini_omni",
      display_name: "Google Gemini Omni 1.2 Flash",
      model_id: "gemini-omni-1.2-flash",
      secret_env_name: "GEMINI_OMNI_API_KEY",
      configured: hasConfiguredPaidVideoSecret(env, "gemini_omni"),
      min_duration_sec: 3,
      max_duration_sec: 15,
      resolutions: ["360p", "720p", "1080p", "4k"],
      aspect_ratios: ["16:9", "9:16"],
      max_reference_images: 6,
      max_reference_videos: 1,
      max_reference_audios: 0,
      supports_draft_first: true,
      supports_conversational_edit: true,
      supports_native_audio: true,
      supports_first_last_frame: true,
      first_last_frame_max_sec: 10,
      retention_hours: 48,
      notes: "Interactions API (/v1beta/interactions). First+Last frame interpolation limited to 3-10s; conversational edit via previous_interaction_id."
    },
    {
      provider: "kling",
      display_name: "Kling 4.5 Preview / 4.0 Omni",
      model_id: "kling-4.5-preview",
      secret_env_name: "KLING_API_KEY",
      configured: hasConfiguredPaidVideoSecret(env, "kling"),
      min_duration_sec: 3,
      max_duration_sec: 45,
      resolutions: ["480p", "720p", "1080p", "4k"],
      aspect_ratios: ["21:9", "16:9", "4:3", "1:1", "3:4", "9:16"],
      max_reference_images: 10,
      max_reference_videos: 5,
      max_reference_audios: 2,
      supports_draft_first: true,
      supports_conversational_edit: false,
      supports_native_audio: true,
      supports_first_last_frame: true,
      first_last_frame_max_sec: 45,
      retention_hours: 168,
      notes: "3-45s cinema scripts up to 52k chars. 2-step 480p draft_id -> 1080p draft-to-video promotion (billed separately)."
    },
    {
      provider: "meta_muse",
      display_name: "Meta Muse Video 2",
      model_id: "muse-video-2.0",
      secret_env_name: "META_MUSE_API_KEY",
      configured: hasConfiguredPaidVideoSecret(env, "meta_muse"),
      min_duration_sec: 4,
      max_duration_sec: 30,
      resolutions: ["720p"],
      aspect_ratios: ["16:9", "9:16", "1:1", "4:3", "3:4"],
      max_reference_images: 20,
      max_reference_videos: 5,
      max_reference_audios: 5,
      supports_draft_first: false,
      supports_conversational_edit: true,
      supports_native_audio: true,
      supports_first_last_frame: false,
      first_last_frame_max_sec: null,
      retention_hours: 720,
      notes: "20 images + 5 videos + 5 audios at 720p 24fps H.264+AAC (30-day retention). Supports previous_video continuation."
    },
    {
      provider: "seedance",
      display_name: "ByteDance Seedance 2.6 / 2.5",
      model_id: "dreamina-seedance-2-6-261215",
      secret_env_name: "BYTEPLUS_API_KEY",
      configured: hasConfiguredPaidVideoSecret(env, "seedance"),
      min_duration_sec: 3,
      max_duration_sec: 30,
      resolutions: ["480p", "720p", "1080p"],
      aspect_ratios: ["16:9", "9:16", "1:1", "4:3", "3:4", "21:9"],
      max_reference_images: 30,
      max_reference_videos: 10,
      max_reference_audios: 10,
      supports_draft_first: true,
      supports_conversational_edit: false,
      supports_native_audio: true,
      supports_first_last_frame: true,
      first_last_frame_max_sec: 30,
      retention_hours: 72,
      notes: "Fast motion & aesthetic flagship with 2.5 fallback supporting up to 30 ref images, 10 audios, 10 videos."
    },
    {
      provider: "wan",
      display_name: "Alibaba Wan 3.0",
      model_id: "wan-3.0",
      secret_env_name: "DASHSCOPE_API_KEY",
      configured: hasConfiguredPaidVideoSecret(env, "wan"),
      min_duration_sec: 4,
      max_duration_sec: 30,
      resolutions: ["720p", "1080p"],
      aspect_ratios: ["16:9", "9:16", "1:1", "4:3", "3:4"],
      max_reference_images: 4,
      max_reference_videos: 1,
      max_reference_audios: 1,
      supports_draft_first: false,
      supports_conversational_edit: false,
      supports_native_audio: true,
      supports_first_last_frame: true,
      first_last_frame_max_sec: 30,
      retention_hours: 24,
      notes: "DashScope async API (X-DashScope-Async: enable). 30 FPS 1080p default; signed URL expires in 24h."
    },
    {
      provider: "veo",
      display_name: "Google Veo 3.1 GA",
      model_id: "veo-3.1-generate-001",
      secret_env_name: "GEMINI_VEO_API_KEY",
      configured: hasConfiguredPaidVideoSecret(env, "veo"),
      min_duration_sec: 4,
      max_duration_sec: 8,
      resolutions: ["720p", "1080p", "4k"],
      aspect_ratios: ["16:9", "9:16"],
      max_reference_images: 3,
      max_reference_videos: 0,
      max_reference_audios: 0,
      supports_draft_first: false,
      supports_conversational_edit: false,
      supports_native_audio: true,
      supports_first_last_frame: true,
      first_last_frame_max_sec: 8,
      retention_hours: 48,
      notes: "GA veo-3.1-generate-001 / fast / lite. 4/6/8s clips (multi-clip chained up to 60s) at 24fps with SynthID watermark and 48h retention."
    },
    {
      provider: "huggingface",
      display_name: "Hugging Face LTX-2.5 / Wan2.2 Neural Video (Free HF_TOKEN)",
      model_id: "Lightricks/LTX-2.5",
      secret_env_name: "HF_TOKEN",
      configured: hasConfiguredPaidVideoSecret(env, "huggingface"),
      min_duration_sec: 4,
      max_duration_sec: 10,
      resolutions: ["480p", "720p", "1080p"],
      aspect_ratios: ["16:9", "9:16", "1:1", "4:3", "3:4"],
      max_reference_images: 1,
      max_reference_videos: 0,
      max_reference_audios: 0,
      supports_draft_first: false,
      supports_conversational_edit: false,
      supports_native_audio: true,
      supports_first_last_frame: true,
      first_last_frame_max_sec: 10,
      retention_hours: 1,
      notes: "Zero-billing Hugging Face Inference (Lightricks/LTX-2.5 with native audio + Wan2.2 I2V fallback). Chains cleanly up to 60s."
    },
    {
      provider: "sora",
      display_name: "OpenAI Sora 2 / Sora 2 Pro",
      model_id: "sora-2",
      secret_env_name: "OPENAI_API_KEY",
      configured: hasConfiguredPaidVideoSecret(env, "sora"),
      min_duration_sec: 4,
      max_duration_sec: 12,
      resolutions: ["720p", "1080p", "4k"],
      aspect_ratios: ["16:9", "9:16"],
      max_reference_images: 1,
      max_reference_videos: 0,
      max_reference_audios: 0,
      supports_draft_first: false,
      supports_conversational_edit: false,
      supports_native_audio: true,
      supports_first_last_frame: true,
      first_last_frame_max_sec: 12,
      retention_hours: 1,
      notes: "POST /v1/videos with Sora 2 & Sora 2 Pro. Native synced audio & 1-hour content expiry."
    },
    {
      provider: "runway",
      display_name: "Runway Gen-4.5",
      model_id: "gen4.5",
      secret_env_name: "RUNWAY_API_KEY",
      configured: hasConfiguredPaidVideoSecret(env, "runway"),
      min_duration_sec: 4,
      max_duration_sec: 20,
      resolutions: ["720p", "1080p"],
      aspect_ratios: ["16:9", "9:16", "1:1", "4:3", "3:4"],
      max_reference_images: 5,
      max_reference_videos: 2,
      max_reference_audios: 1,
      supports_draft_first: false,
      supports_conversational_edit: false,
      supports_native_audio: false,
      supports_first_last_frame: true,
      first_last_frame_max_sec: 16,
      retention_hours: 48,
      notes: "Runway Gen-4.5 image-to-video, text-to-video, and multi-model studio routing."
    }
  ];

  const unverifiedPreviewSlugs = new Set([
    "muse-video-2.0",
    "kling-4.5-preview",
    "wan-3.0"
  ]);
  const envModelOverrides: Record<VideoProviderId, string | undefined> = {
    gemini_omni: env.GEMINI_OMNI_MODEL_ID?.trim(),
    kling: env.KLING_MODEL_ID?.trim(),
    meta_muse: env.META_MUSE_MODEL_ID?.trim(),
    seedance: env.SEEDANCE_MODEL_ID?.trim(),
    wan: env.WAN_MODEL_ID?.trim(),
    veo: env.VEO_MODEL_ID?.trim(),
    huggingface: env.HF_VIDEO_MODEL_ID?.trim(),
    sora: env.SORA_MODEL_ID?.trim(),
    runway: env.RUNWAY_MODEL_ID?.trim()
  };

  const nowMs = Date.now();
  return entries.map((entry) => {
    const override = envModelOverrides[entry.provider];
    const effectiveModelId = override && override.length > 0 ? override : entry.model_id;
    const isSlugVerified = Boolean(override && override.length > 0) || !unverifiedPreviewSlugs.has(effectiveModelId);
    const quotaOpen = sharedVideoCircuitBreaker.isQuotaExhausted(entry.provider, nowMs);
    const availabilityStatus: VideoProviderCatalogEntry["availability_status"] = !entry.configured
      ? "UNAVAILABLE_UNCONFIGURED"
      : quotaOpen
        ? "UNAVAILABLE_UNCONFIGURED"
        : isSlugVerified
          ? "CONFIGURED_READY"
          : "UNVERIFIED_PREVIEW_SLUG";
    return {
      ...entry,
      model_id: effectiveModelId,
      model_slug_verified: isSlugVerified,
      availability_status: availabilityStatus,
      readiness_state: quotaOpen
        ? "QUOTA_EXHAUSTED"
        : entry.configured
          ? "CONFIGURED_LIVE"
          : "BYOK_REQUIRES_KEY"
    };
  });
}

export function scoreVideoProviders(params: {
  env: GatewayEnv;
  intent: VideoIntent;
  durationSec: number;
  aspectRatio: VideoAspectRatio;
  resolutionTier: VideoResolutionTier;
  includeAudio: boolean;
  references: ReferenceMediaInput[];
  preferredProvider?: VideoProviderId;
  nowMs?: number;
  breaker?: VideoProviderCircuitBreaker;
}): ProviderScoreBreakdown[] {
  const nowMs = params.nowMs ?? Date.now();
  const breaker = params.breaker ?? sharedVideoCircuitBreaker;
  const catalog = buildVideoProviderCatalog(params.env);
  const imageRefs = params.references.filter((r) => r.type === "image");
  const videoRefs = params.references.filter((r) => r.type === "video");
  const audioRefs = params.references.filter((r) => r.type === "audio");
  const hasFirstLast =
    params.references.some((r) => r.role === "first_frame") &&
    params.references.some((r) => r.role === "last_frame");

  return catalog
    .map((entry): ProviderScoreBreakdown => {
      let eligible = entry.configured;
      let ineligibleReason: string | undefined = entry.configured
        ? undefined
        : `Missing ${entry.secret_env_name} secret on Cloudflare Worker.`;

      if (eligible && !entry.aspect_ratios.includes(params.aspectRatio)) {
        eligible = false;
        ineligibleReason = `${entry.display_name} does not support aspect ratio ${params.aspectRatio}.`;
      }
      const supportsChainingUpTo60s =
        entry.provider === "gemini_omni" || entry.provider === "veo" || entry.provider === "huggingface";
      const effectiveMaxDuration = supportsChainingUpTo60s ? Math.max(entry.max_duration_sec, 60) : entry.max_duration_sec;

      if (eligible && params.durationSec > effectiveMaxDuration) {
        eligible = false;
        ineligibleReason = `${entry.display_name} max duration is ${effectiveMaxDuration}s (requested ${params.durationSec}s).`;
      }
      if (eligible && hasFirstLast && entry.first_last_frame_max_sec !== null && params.durationSec > entry.first_last_frame_max_sec && !supportsChainingUpTo60s) {
        eligible = false;
        ineligibleReason = `${entry.display_name} first+last frame mode requires duration <= ${entry.first_last_frame_max_sec}s.`;
      }
      if (eligible && hasFirstLast && !entry.supports_first_last_frame) {
        eligible = false;
        ineligibleReason = `${entry.display_name} does not support first+last frame interpolation.`;
      }

      const durationFit =
        params.durationSec >= entry.min_duration_sec && params.durationSec <= entry.max_duration_sec
          ? 20
          : 4;
      const refFit =
        imageRefs.length <= entry.max_reference_images &&
        videoRefs.length <= entry.max_reference_videos &&
        audioRefs.length <= entry.max_reference_audios
          ? imageRefs.length + videoRefs.length + audioRefs.length > 0
            ? 20
            : 15
          : 3;
      const audioFit = !params.includeAudio ? 15 : entry.supports_native_audio ? 15 : 3;
      const draftSupport = entry.supports_draft_first ? 15 : 6;
      const editFit =
        params.intent === "CONVERSATIONAL_EDIT" || params.intent === "VIDEO_EXTENSION"
          ? entry.supports_conversational_edit
            ? 15
            : 2
          : entry.supports_conversational_edit
            ? 12
            : 8;

      const costEstimate = estimateVideoCost({
        provider: entry.provider,
        modelId: entry.model_id,
        durationSec: params.durationSec,
        finalResolution: params.resolutionTier,
        includeAudio: params.includeAudio
      });
      const baselineRate = costEstimate.supports_draft_first
        ? costEstimate.draft_rate_per_sec_usd
        : costEstimate.final_rate_per_sec_usd;
      const costEfficiency = Math.max(2, Math.round(15 - baselineRate * 60));

      const breakerOpen = breaker.isOpen(entry.provider, nowMs);
      const healthScore = breakerOpen ? 0 : entry.configured ? 15 : 5;
      const prefBoost = params.preferredProvider === entry.provider ? 12 : 0;

      const slugVerified = entry.model_slug_verified !== false;
      const slugPenalty = entry.configured && !slugVerified ? -50 : 0;

      const totalScore =
        (eligible ? 0 : -100) +
        slugPenalty +
        durationFit +
        refFit +
        audioFit +
        draftSupport +
        editFit +
        costEfficiency +
        healthScore +
        prefBoost;

      const rationaleParts: string[] = [];
      if (entry.configured && !slugVerified) {
        rationaleParts.push(`unverified preview slug (${entry.model_id}); set ${entry.provider.toUpperCase()}_MODEL_ID to enable auto-routing`);
      }
      if (entry.supports_draft_first) rationaleParts.push(`supports ${costEstimate.draft_resolution} draft-first`);
      if (entry.supports_conversational_edit && (params.intent === "CONVERSATIONAL_EDIT" || params.intent === "VIDEO_EXTENSION")) {
        rationaleParts.push("native stateful edit/extension");
      }
      if (imageRefs.length > 6 || videoRefs.length > 1 || audioRefs.length > 0) {
        rationaleParts.push(`up to ${entry.max_reference_images} imgs/${entry.max_reference_videos} vids/${entry.max_reference_audios} auds`);
      }
      rationaleParts.push(`max ${entry.max_duration_sec}s`);

      return {
        provider: entry.provider,
        model_id: entry.model_id,
        configured: entry.configured,
        eligible: eligible && !breakerOpen,
        ineligible_reason: breakerOpen ? "Circuit breaker temporarily open after repeated upstream failures." : ineligibleReason,
        total_score: totalScore,
        dimensions: {
          duration_fit: durationFit,
          reference_count_fit: refFit,
          audio_dialogue_fit: audioFit,
          draft_mode_support: draftSupport,
          iterative_edit_fit: editFit,
          cost_efficiency: costEfficiency,
          health_circuit_breaker: healthScore
        },
        rationale: `${entry.display_name}: ${rationaleParts.join(" · ")}`,
        availability_status: entry.availability_status,
        model_slug_verified: slugVerified
      };
    })
    .sort((a, b) => b.total_score - a.total_score);
}
