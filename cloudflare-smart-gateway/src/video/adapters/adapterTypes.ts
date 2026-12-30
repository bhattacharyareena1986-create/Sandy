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
  metadata?: Record<string, unknown>;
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

export const UPSTREAM_MODEL_UNAVAILABLE_CODE = "UPSTREAM_MODEL_UNAVAILABLE" as const;

export class UpstreamVideoModelError extends Error {
  readonly code = UPSTREAM_MODEL_UNAVAILABLE_CODE;
  readonly provider: string;
  readonly modelId: string;
  readonly httpStatus: number;

  constructor(message: string, provider: string, modelId: string, httpStatus: number) {
    super(message);
    this.name = "UpstreamVideoModelError";
    this.provider = provider;
    this.modelId = modelId;
    this.httpStatus = httpStatus;
  }
}

export function isUnsupportedModelError(httpStatus: number, rawText: string): boolean {
  if (httpStatus === 404) return true;
  if (httpStatus === 400 || httpStatus === 422) {
    return /(model[_ ]not[_ ]found|unknown model|unsupported model|model does not exist|invalid model|deprecated model|not supported for)/i.test(
      rawText
    );
  }
  return false;
}

export function buildUpstreamVideoHttpError(
  safeMessage: string,
  provider: string,
  modelId: string,
  httpStatus: number,
  rawText: string
): Error {
  if (isUnsupportedModelError(httpStatus, rawText)) {
    return new UpstreamVideoModelError(safeMessage, provider, modelId, httpStatus);
  }
  return new Error(safeMessage);
}
