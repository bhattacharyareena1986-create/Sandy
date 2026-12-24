/**
 * Shared contract implemented by every Carbon Fusion Video Provider Adapter.
 */

import type { GatewayEnv } from "../../providers.js";
import type {
  NormalizedVideoJobStatus,
  ReferenceMediaInput,
  VideoAspectRatio,
  VideoResolutionTier
} from "../types.js";

export interface AdapterSubmitParams {
  prompt: string;
  modelId?: string;
  durationSec: number;
  aspectRatio: VideoAspectRatio;
  resolution: VideoResolutionTier;
  includeAudio: boolean;
  isDraft: boolean;
  references: ReferenceMediaInput[];
  previousInteractionId?: string;
  safetyIdentifier?: string;
  seed?: number;
  promptExtend?: boolean;
}

export interface AdapterSubmitResult {
  upstream_id: string;
  model_id: string;
  status: NormalizedVideoJobStatus;
  draft_id?: string;
  interaction_id?: string;
  video_url?: string;
  expires_at?: string;
  metadata?: Record<string, unknown>;
}

export interface AdapterPollResult {
  status: NormalizedVideoJobStatus;
  upstream_id: string;
  draft_id?: string;
  interaction_id?: string;
  video_url?: string;
  expires_at?: string;
  block_reasons?: string[];
  error_message?: string;
  raw_progress?: number;
}

export interface VideoProviderAdapter {
  submitJob(
    env: GatewayEnv,
    params: AdapterSubmitParams,
    fetchImpl?: typeof fetch
  ): Promise<AdapterSubmitResult>;

  pollJob(
    env: GatewayEnv,
    upstreamId: string,
    options?: { isDraft?: boolean; fetchImpl?: typeof fetch; baseUrlOverride?: string }
  ): Promise<AdapterPollResult>;
}
