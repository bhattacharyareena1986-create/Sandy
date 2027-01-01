package com.example.multimodal.video

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import com.example.BuildConfig
import com.example.fusion.CarbonThinkingTier
import com.example.fusion.CarbonThinkingTrace
import com.example.media.MediaExportHelper
import com.example.providers.GatewayAuthCredential
import com.example.providers.SmartGatewayAdapter
import com.example.repositories.AppPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit

class CarbonBillingGuardException(
    message: String,
    val estimatedCostUsd: Double,
    val costBreakdown: CarbonCostEstimate? = null
) : SecurityException(message)

class CarbonValidationException(message: String) : IllegalArgumentException(message)

/**
 * Client repository bridging Sandy OS to the Cloudflare Worker `/v1/video/...` Carbon Fusion endpoints.
 * Enforces:
 *  - Zero-Spend Billing Guard locally AND server-side (`confirmPaidRender = true` + `maxApprovedCostUsd`).
 *  - Dual Auth (`Master Token` or `Firebase RS256 JWT`) with automatic 401 token refresh retry.
 *  - Honest `FREE_DIRECTOR_STORYBOARD_MODE` offline/zero-paid-key blueprint generation without fake `.mp4` claims.
 *  - Automatic MP4 download from ephemeral remote URLs or `/content` proxy into `filesDir/generated_videos`.
 */
class CarbonVideoRepository(
    private val context: Context,
    private val gatewayBaseUrlProvider: () -> String,
    private val authCredentialProvider: suspend (forceRefresh: Boolean) -> GatewayAuthCredential?,
    val jobStore: CarbonVideoJobStore = CarbonVideoJobStore(context),
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .build(),
    private val validateDownloadedMp4: Boolean = true
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val _providersFlow = MutableStateFlow<CarbonProvidersSnapshot?>(null)
    val providersFlow: StateFlow<CarbonProvidersSnapshot?> = _providersFlow.asStateFlow()

    private fun normalizedGatewayBase(): String =
        AppPreferences.normalizeGatewayUrl(gatewayBaseUrlProvider())

    suspend fun fetchProviders(): Result<CarbonProvidersSnapshot> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizedGatewayBase()
            require(AppPreferences.isValidGatewayUrl(base)) {
                "Smart Gateway URL must use https:// (configure in Settings)."
            }
            val bodyStr = executeGatewayJson(method = "GET", url = "$base/v1/video/providers", body = null)
            val snap = CarbonProvidersSnapshot.fromJson(JSONObject(bodyStr))
            _providersFlow.value = snap
            snap
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun fetchQuota(): Result<com.sandyos.studio.core.NeuronBudgetSnapshot> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizedGatewayBase()
            require(AppPreferences.isValidGatewayUrl(base)) {
                "Smart Gateway URL must use https:// (configure in Settings)."
            }
            val bodyStr = executeGatewayJson(method = "GET", url = "$base/v1/quota", body = null)
            com.sandyos.studio.core.CloudflareNeuronBudgetGuard.syncFromQuotaJson(context, JSONObject(bodyStr))
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun synthesizeAuraSpeech(
        text: String,
        voiceId: String = AuraVoiceOption.ASTERIA_EN_IN.voiceId,
        languageBcp47: String = "en-IN",
        format: String = "aac",
        stylePrompt: String? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizedGatewayBase()
            require(AppPreferences.isValidGatewayUrl(base)) { "Smart Gateway URL required." }
            val payload = JSONObject().apply {
                put("input", text.trim())
                put("voice_id", voiceId)
                put("language", languageBcp47)
                put("format", format)
                if (!stylePrompt.isNullOrBlank()) put("style_prompt", stylePrompt.trim())
            }
            val raw = executeGatewayJson(method = "POST", url = "$base/v1/audio/speech", body = payload.toString())
            val root = JSONObject(raw)
            val b64 = root.optString("audio_b64").trim()
            require(b64.isNotBlank()) { "Empty audio returned from /v1/audio/speech." }
            val outFmt = root.optString("format", format).lowercase()
            val ext = when {
                outFmt.contains("wav") -> "wav"
                outFmt.contains("aac") -> "aac"
                outFmt.contains("ogg") -> "ogg"
                else -> "mp3"
            }
            val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
            val outFile = File(MediaExportHelper.videosDir(context), "chronos_tts_${System.currentTimeMillis()}.$ext")
            outFile.writeBytes(bytes)
            outFile
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun fetchGatewaySfx(
        prompt: String,
        mode: String = "foley",
        durationSec: Int = 6,
        bpm: Int = 116,
        mood: String = "cinematic"
    ): Result<Pair<JSONObject, ByteArray?>> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizedGatewayBase()
            require(AppPreferences.isValidGatewayUrl(base)) { "Smart Gateway URL required." }
            val payload = JSONObject().apply {
                put("prompt", prompt.trim())
                put("mode", mode)
                put("duration_sec", durationSec.coerceIn(2, 30))
                put("bpm", bpm.coerceIn(60, 200))
                put("mood", mood)
            }
            val raw = executeGatewayJson(method = "POST", url = "$base/v1/audio/sfx", body = payload.toString())
            val obj = JSONObject(raw)
            val b64 = obj.optString("audio_b64").trim()
            val bytes = if (b64.isNotBlank()) {
                runCatching { android.util.Base64.decode(b64, android.util.Base64.DEFAULT) }.getOrNull()
            } else null
            obj to bytes
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun alignCaptions(
        transcriptHint: String,
        audioFile: File? = null,
        durationMs: Long? = null,
        language: String? = null
    ): Result<List<WordAlignmentTiming>> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizedGatewayBase()
            require(AppPreferences.isValidGatewayUrl(base)) { "Smart Gateway URL required." }
            val audioB64 = audioFile?.takeIf { it.exists() && it.length() <= 4_500_000L }?.let {
                android.util.Base64.encodeToString(it.readBytes(), android.util.Base64.NO_WRAP)
            }
            val payload = JSONObject().apply {
                if (transcriptHint.isNotBlank()) put("transcript_hint", transcriptHint.trim())
                if (!audioB64.isNullOrBlank()) put("audio_b64", audioB64)
                if (durationMs != null && durationMs > 0L) put("duration_ms", durationMs)
                if (!language.isNullOrBlank()) put("language", language)
            }
            val raw = executeGatewayJson(method = "POST", url = "$base/v1/audio/align", body = payload.toString())
            val arr = JSONObject(raw).optJSONArray("words") ?: JSONArray()
            buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(WordAlignmentTiming.fromJson(it)) }
                }
            }
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun planVideo(
        prompt: String,
        preferredProvider: String? = null,
        durationSec: Int = 8,
        aspectRatio: String = "16:9",
        resolution: String = "720p",
        includeAudio: Boolean? = null,
        freePlanMode: Boolean = false,
        references: List<CarbonReferenceMedia> = emptyList(),
        previousInteractionId: String? = null,
        thinkingTier: CarbonThinkingTier? = null
    ): Result<CarbonVideoPlanResult> = withContext(Dispatchers.IO) {
        runCatching {
            val resolvedTier = thinkingTier ?: CarbonThinkingTier.L3_CRITICAL_THINK
            val base = normalizedGatewayBase()
            val payload = JSONObject().apply {
                put("prompt", prompt.trim())
                if (!preferredProvider.isNullOrBlank()) put("preferred_provider", preferredProvider)
                put("duration_sec", durationSec.coerceIn(ChronosSuperMixedFusionDirector.MIN_DURATION_SEC, ChronosSuperMixedFusionDirector.MAX_DURATION_SEC))
                put("aspect_ratio", aspectRatio)
                put("resolution", resolution)
                if (includeAudio != null) put("include_audio", includeAudio)
                put("free_plan_mode", freePlanMode)
                put("thinking_tier", resolvedTier.wireId)
                if (!previousInteractionId.isNullOrBlank()) put("previous_interaction_id", previousInteractionId)
                if (references.isNotEmpty()) {
                    put("references", JSONArray().apply { references.forEach { put(it.toRequestJson()) } })
                }
            }
            if (!AppPreferences.isValidGatewayUrl(base)) {
                return@runCatching buildOfflineFreePlan(prompt, durationSec, aspectRatio, resolution, includeAudio ?: false, resolvedTier)
            }
            val cred = authCredentialProvider(false)
            if (cred == null) {
                return@runCatching buildOfflineFreePlan(prompt, durationSec, aspectRatio, resolution, includeAudio ?: false, resolvedTier)
            }
            val raw = executeGatewayJson(method = "POST", url = "$base/v1/video/plan", body = payload.toString())
            CarbonVideoPlanResult.fromJson(JSONObject(raw))
        }.onFailure { if (it is CancellationException) throw it }
    }

    /**
     * Stage 1 — Parallel Dual-Director Fusion:
     *  - Track A: Instant $0.00 Fast Director (L1–L3 local shot pacing, framing & timing).
     *  - Track B: Deep Auto Carbon Fusion Director (L5–L7 4D Continuity Bible, lens physics & lighting)
     *    via Smart Gateway with bounded timeout. If Track B times out or fails, Track A seamlessly drives rendering.
     */
    suspend fun planVideoDualFusion(
        prompt: String,
        preferredProvider: String? = null,
        durationSec: Int = 8,
        aspectRatio: String = "16:9",
        resolution: String = "720p",
        includeAudio: Boolean = true,
        freePlanMode: Boolean = false,
        references: List<CarbonReferenceMedia> = emptyList(),
        previousInteractionId: String? = null,
        deepTier: CarbonThinkingTier? = null,
        deepTimeoutMs: Long = 12_000L
    ): CarbonVideoDualFusionPlan = withContext(Dispatchers.IO) {
        val resolvedDeepTier = (deepTier ?: CarbonThinkingTier.resolveAutoTier(
            prompt = prompt,
            hasReferences = references.isNotEmpty(),
            durationSec = durationSec,
            isVideo = true
        )).let { if (it.ordinal < CarbonThinkingTier.L5_MAXIMUM_THINK.ordinal) CarbonThinkingTier.L5_MAXIMUM_THINK else it }

        supervisorScope {
            val fastDeferred = async {
                val t0 = System.currentTimeMillis()
                val fast = buildOfflineFreePlan(
                    prompt = prompt,
                    durationSec = durationSec,
                    aspectRatio = aspectRatio,
                    resolution = resolution,
                    includeAudio = includeAudio,
                    thinkingTier = CarbonThinkingTier.L2_HIGH_THINK
                )
                fast to (System.currentTimeMillis() - t0).coerceAtLeast(1L)
            }
            val deepDeferred = async {
                val t0 = System.currentTimeMillis()
                val deep = try {
                    withTimeoutOrNull(deepTimeoutMs) {
                        val base = normalizedGatewayBase()
                        if (!AppPreferences.isValidGatewayUrl(base) || authCredentialProvider(false) == null) {
                            null
                        } else {
                            planVideo(
                                prompt = prompt,
                                preferredProvider = preferredProvider,
                                durationSec = durationSec.coerceIn(ChronosSuperMixedFusionDirector.MIN_DURATION_SEC, ChronosSuperMixedFusionDirector.MAX_DURATION_SEC),
                                aspectRatio = aspectRatio,
                                resolution = resolution,
                                includeAudio = includeAudio,
                                freePlanMode = freePlanMode,
                                references = references,
                                previousInteractionId = previousInteractionId,
                                thinkingTier = resolvedDeepTier
                            ).getOrNull()
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                deep to (System.currentTimeMillis() - t0).coerceAtLeast(1L)
            }

            val (fastPlan, fastMs) = fastDeferred.await()
            val (deepPlan, deepMs) = deepDeferred.await()
            val merged = if (deepPlan != null) {
                fuseVideoPlans(fastPlan, deepPlan, resolvedDeepTier)
            } else {
                fastPlan
            }
            CarbonVideoDualFusionPlan(
                fastTrackPlan = fastPlan,
                deepTrackPlan = deepPlan,
                mergedPlan = merged,
                usedDeepFallback = deepPlan == null,
                fastLatencyMs = fastMs,
                deepLatencyMs = deepMs,
                fusedDirectorLabel = if (deepPlan != null) {
                    "Dual Director (Track A Fast + Track B ${resolvedDeepTier.code})"
                } else {
                    "Fast Director Track A Fallback ($0.00)"
                }
            )
        }
    }

    internal fun fuseVideoPlans(
        fastTrack: CarbonVideoPlanResult,
        deepTrack: CarbonVideoPlanResult,
        deepTier: CarbonThinkingTier
    ): CarbonVideoPlanResult {
        val fb = fastTrack.blueprint
        val db = deepTrack.blueprint
        // Preserve deep 4D Continuity Bible while ensuring Track A's shot timing / mute flags remain coherent
        val mergedBible = CarbonContinuityBible(
            characterSheets = (db.characterSheetsIfPresent() + fb.continuityBible.characterSheets).distinct(),
            creatureOrObjectAnatomy = (db.continuityBible.creatureOrObjectAnatomy + fb.continuityBible.creatureOrObjectAnatomy).distinct(),
            environmentLighting = db.continuityBible.environmentLighting.ifBlank { fb.continuityBible.environmentLighting },
            colorPalette = db.continuityBible.colorPalette.ifBlank { fb.continuityBible.colorPalette },
            lensAndFilmLook = db.continuityBible.lensAndFilmLook.ifBlank { fb.continuityBible.lensAndFilmLook }
        )
        val baseShots = if (db.shots.isNotEmpty()) db.shots else fb.shots
        val reconciledShots = baseShots.mapIndexed { idx, shot ->
            val fallbackShot = fb.shots.getOrNull(idx)
            shot.copy(
                durationSec = if (shot.durationSec > 0) shot.durationSec else (fallbackShot?.durationSec ?: 4),
                cameraMovement = shot.cameraMovement.ifBlank { fallbackShot?.cameraMovement.orEmpty() },
                physicsConstraints = shot.physicsConstraints.ifBlank { fallbackShot?.physicsConstraints.orEmpty() },
                sfxAndAmbience = if (!fb.includeAudio) "Silent" else shot.sfxAndAmbience.ifBlank { fallbackShot?.sfxAndAmbience.orEmpty() },
                dialogueWithSpeaker = if (!fb.includeAudio) "" else shot.dialogueWithSpeaker
            )
        }
        val mergedBlueprint = db.copy(
            title = db.title.ifBlank { fb.title },
            includeAudio = fb.includeAudio && db.includeAudio,
            continuityBible = mergedBible,
            shots = reconciledShots,
            plannerProvider = "dual-director-fusion",
            plannerModel = "${db.plannerModel} + ${fb.plannerModel}",
            plannerMode = "DUAL_TRACK_FUSION",
            thinkingTier = deepTier
        )
        return deepTrack.copy(
            blueprint = mergedBlueprint,
            zeroSpendNotice = if (deepTrack.hasPaidVideoProvider) {
                deepTrack.zeroSpendNotice
            } else {
                "Dual-Track Director Fusion ($0.00 • Track A Fast + Track B ${deepTier.code})."
            }
        )
    }

    private fun CarbonDirectorBlueprint.characterSheetsIfPresent(): List<String> =
        continuityBible.characterSheets.filter { it.isNotBlank() }

    suspend fun createVideoJob(
        prompt: String,
        provider: String? = null,
        durationSec: Int = 8,
        aspectRatio: String = "16:9",
        resolution: String = "720p",
        includeAudio: Boolean? = null,
        freePlanMode: Boolean = false,
        renderStage: String = "DRAFT",
        confirmPaidRender: Boolean = false,
        maxApprovedCostUsd: Double? = null,
        estimatedExpectedCostUsd: Double? = null,
        blueprint: CarbonDirectorBlueprint? = null,
        references: List<CarbonReferenceMedia> = emptyList(),
        previousInteractionId: String? = null,
        localJobId: String? = null,
        thinkingTier: CarbonThinkingTier? = null
    ): Result<CarbonVideoJob> = withContext(Dispatchers.IO) {
        runCatching {
            val resolvedTier = thinkingTier ?: blueprint?.thinkingTier ?: CarbonThinkingTier.L3_CRITICAL_THINK
            val base = normalizedGatewayBase()
            if (!freePlanMode) {
                if (!confirmPaidRender || maxApprovedCostUsd == null || maxApprovedCostUsd <= 0.0) {
                    throw CarbonBillingGuardException(
                        message = "Zero-Spend Billing Guard: Paid render requires explicit confirmPaidRender=true and positive cost cap.",
                        estimatedCostUsd = estimatedExpectedCostUsd ?: 0.0
                    )
                }
                if (estimatedExpectedCostUsd != null && estimatedExpectedCostUsd > maxApprovedCostUsd + 1e-6) {
                    throw CarbonBillingGuardException(
                        message = "Zero-Spend Billing Guard: Estimated cost ($estimatedExpectedCostUsd USD) exceeds approved cap ($maxApprovedCostUsd USD).",
                        estimatedCostUsd = estimatedExpectedCostUsd
                    )
                }
            }
            require(AppPreferences.isValidGatewayUrl(base)) {
                "Smart Gateway URL must start with https://"
            }

            val payload = JSONObject().apply {
                put("prompt", prompt.trim())
                if (!provider.isNullOrBlank()) put("provider", provider)
                put("duration_sec", durationSec.coerceIn(3, 60))
                put("aspect_ratio", aspectRatio)
                put("resolution", resolution)
                if (includeAudio != null) put("include_audio", includeAudio)
                put("free_plan_mode", freePlanMode)
                put("render_stage", renderStage)
                put("thinking_tier", resolvedTier.wireId)
                if (!freePlanMode) {
                    put("confirmPaidRender", true)
                    put("maxApprovedCostUsd", maxApprovedCostUsd)
                }
                if (blueprint != null) put("blueprint", blueprint.toJson())
                if (!previousInteractionId.isNullOrBlank()) put("previous_interaction_id", previousInteractionId)
                if (references.isNotEmpty()) {
                    put("references", JSONArray().apply { references.forEach { put(it.toRequestJson()) } })
                }
            }

            val raw = executeGatewayJson(method = "POST", url = "$base/v1/video/jobs", body = payload.toString())
            val job = CarbonVideoJob.fromJson(
                JSONObject(raw),
                promptFallback = prompt.trim(),
                localJobIdFallback = localJobId
            )
            jobStore.upsert(job)
            job
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun pollJob(jobId: String): Result<CarbonVideoJob> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizedGatewayBase()
            require(AppPreferences.isValidGatewayUrl(base)) { "Invalid Gateway URL." }
            val existing = jobStore.findByAnyId(jobId)
            if (jobStore.isCancelled(jobId) || existing?.status == CarbonJobStatus.CANCELLED) {
                return@runCatching existing ?: CarbonVideoJob(
                    jobId = jobId,
                    localJobId = jobId,
                    provider = "carbon_storyboard",
                    modelId = "4d-director-blueprint-v1",
                    mode = CarbonExecutionMode.FREE_DIRECTOR_STORYBOARD_MODE,
                    status = CarbonJobStatus.CANCELLED,
                    errorMessage = "Cancelled by user."
                )
            }
            val serverId = existing?.jobId ?: jobId
            val encoded = java.net.URLEncoder.encode(serverId, "UTF-8")
            val tokenHeaders = existing?.jobToken?.takeIf { it.isNotBlank() }
                ?.let { mapOf("X-Video-Job-Token" to it) }
                ?: emptyMap()
            val raw = executeGatewayJson(
                method = "GET",
                url = "$base/v1/video/jobs/$encoded",
                body = null,
                extraHeaders = tokenHeaders
            )
            // Re-check local cancellation in case cancelVideoJob ran while poll GET was in flight.
            if (jobStore.isCancelled(jobId) || jobStore.isCancelled(serverId)) {
                return@runCatching jobStore.findByAnyId(serverId) ?: jobStore.findByAnyId(jobId) ?: CarbonVideoJob(
                    jobId = serverId,
                    localJobId = existing?.localJobId ?: serverId,
                    provider = existing?.provider ?: "carbon_storyboard",
                    modelId = existing?.modelId ?: "4d-director-blueprint-v1",
                    mode = existing?.mode ?: CarbonExecutionMode.FREE_DIRECTOR_STORYBOARD_MODE,
                    status = CarbonJobStatus.CANCELLED,
                    errorMessage = "Cancelled by user."
                )
            }
            val parsed = CarbonVideoJob.fromJson(
                JSONObject(raw),
                promptFallback = existing?.prompt.orEmpty(),
                localJobIdFallback = existing?.localJobId ?: serverId
            )
            val updated = if (parsed.jobToken.isNullOrBlank() && !existing?.jobToken.isNullOrBlank()) {
                parsed.copy(jobToken = existing?.jobToken)
            } else {
                parsed
            }
            jobStore.upsert(updated)
            jobStore.findByAnyId(updated.jobId) ?: updated
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun cancelVideoJob(jobId: String): Result<CarbonVideoJob> = withContext(Dispatchers.IO) {
        runCatching {
            val existing = jobStore.findByAnyId(jobId)
            val serverId = existing?.jobId ?: jobId
            // Immediately mark CANCELLED locally so concurrent poll loops halt without waiting for network I/O.
            val localCancelled = (existing ?: CarbonVideoJob(
                jobId = serverId,
                localJobId = serverId,
                provider = "carbon_storyboard",
                modelId = "4d-director-blueprint-v1",
                mode = CarbonExecutionMode.FREE_DIRECTOR_STORYBOARD_MODE,
                status = CarbonJobStatus.CANCELLED
            )).copy(
                status = CarbonJobStatus.CANCELLED,
                errorMessage = "Cancelled by user.",
                updatedAt = nowIsoUtc()
            )
            jobStore.markCancelled(jobId)
            jobStore.upsert(localCancelled)

            val base = normalizedGatewayBase()
            if (AppPreferences.isValidGatewayUrl(base) && authCredentialProvider(false) != null && !serverId.startsWith("offline_")) {
                val encoded = java.net.URLEncoder.encode(serverId, "UTF-8")
                val tokenHeaders = existing?.jobToken?.takeIf { it.isNotBlank() }
                    ?.let { mapOf("X-Video-Job-Token" to it) }
                    ?: emptyMap()
                val remote = try {
                    val raw = executeGatewayJson(
                        method = "POST",
                        url = "$base/v1/video/jobs/$encoded/cancel",
                        body = "{}",
                        extraHeaders = tokenHeaders
                    )
                    CarbonVideoJob.fromJson(
                        JSONObject(raw),
                        promptFallback = existing?.prompt.orEmpty(),
                        localJobIdFallback = existing?.localJobId ?: serverId
                    ).copy(status = CarbonJobStatus.CANCELLED)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                if (remote != null) {
                    jobStore.upsert(remote)
                    return@runCatching remote
                }
            }
            localCancelled
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun promoteDraft(
        jobId: String,
        targetResolution: String = "1080p",
        confirmPaidRender: Boolean,
        maxApprovedCostUsd: Double?,
        expectedCostUsd: Double? = null
    ): Result<CarbonVideoJob> = withContext(Dispatchers.IO) {
        runCatching {
            if (!confirmPaidRender || maxApprovedCostUsd == null || maxApprovedCostUsd <= 0.0) {
                throw CarbonBillingGuardException(
                    message = "Draft promotion to $targetResolution requires explicit paid confirmation.",
                    estimatedCostUsd = expectedCostUsd ?: 0.0
                )
            }
            val base = normalizedGatewayBase()
            require(AppPreferences.isValidGatewayUrl(base)) { "Invalid Gateway URL." }
            val existing = jobStore.findByAnyId(jobId)
            val serverId = existing?.jobId ?: jobId
            val encoded = java.net.URLEncoder.encode(serverId, "UTF-8")
            val payload = JSONObject().apply {
                put("target_resolution", targetResolution)
                put("confirmPaidRender", true)
                put("maxApprovedCostUsd", maxApprovedCostUsd)
            }
            val tokenHeaders = existing?.jobToken?.takeIf { it.isNotBlank() }
                ?.let { mapOf("X-Video-Job-Token" to it) }
                ?: emptyMap()
            val raw = executeGatewayJson(
                method = "POST",
                url = "$base/v1/video/jobs/$encoded/promote-draft",
                body = payload.toString(),
                extraHeaders = tokenHeaders
            )
            val parsedPromoted = CarbonVideoJob.fromJson(
                JSONObject(raw),
                promptFallback = existing?.prompt.orEmpty(),
                localJobIdFallback = existing?.localJobId ?: serverId
            )
            val promoted = if (parsedPromoted.jobToken.isNullOrBlank() && !existing?.jobToken.isNullOrBlank()) {
                parsedPromoted.copy(jobToken = existing?.jobToken)
            } else {
                parsedPromoted
            }
            jobStore.upsert(promoted)
            promoted
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun editVideo(
        jobId: String,
        editInstruction: String,
        confirmPaidRender: Boolean,
        maxApprovedCostUsd: Double?,
        expectedCostUsd: Double? = null,
        references: List<CarbonReferenceMedia> = emptyList()
    ): Result<CarbonVideoJob> = withContext(Dispatchers.IO) {
        runCatching {
            require(editInstruction.trim().isNotEmpty()) { "Edit instruction cannot be blank." }
            if (!confirmPaidRender || maxApprovedCostUsd == null || maxApprovedCostUsd <= 0.0) {
                throw CarbonBillingGuardException(
                    message = "Conversational video edit requires explicit paid render approval.",
                    estimatedCostUsd = expectedCostUsd ?: 0.0
                )
            }
            val base = normalizedGatewayBase()
            require(AppPreferences.isValidGatewayUrl(base)) { "Invalid Gateway URL." }
            val existing = jobStore.findByAnyId(jobId)
            val serverId = existing?.jobId ?: jobId
            val encoded = java.net.URLEncoder.encode(serverId, "UTF-8")
            val payload = JSONObject().apply {
                put("edit_instruction", editInstruction.trim())
                put("confirmPaidRender", true)
                put("maxApprovedCostUsd", maxApprovedCostUsd)
                if (references.isNotEmpty()) {
                    put("references", JSONArray().apply { references.forEach { put(it.toRequestJson()) } })
                }
            }
            val tokenHeaders = existing?.jobToken?.takeIf { it.isNotBlank() }
                ?.let { mapOf("X-Video-Job-Token" to it) }
                ?: emptyMap()
            val raw = executeGatewayJson(
                method = "POST",
                url = "$base/v1/video/jobs/$encoded/edit",
                body = payload.toString(),
                extraHeaders = tokenHeaders
            )
            val edited = CarbonVideoJob.fromJson(
                JSONObject(raw),
                promptFallback = "${existing?.prompt.orEmpty()} • Edit: ${editInstruction.trim()}".trim(' ', '•'),
                localJobIdFallback = null
            )
            jobStore.upsert(edited)
            edited
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun auditVideo(
        jobId: String,
        originalPrompt: String,
        durationSec: Int,
        sampledFramesBase64: List<String> = emptyList()
    ): Result<CarbonVideoQaReport> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizedGatewayBase()
            require(AppPreferences.isValidGatewayUrl(base)) { "Invalid Gateway URL." }
            val existing = jobStore.findByAnyId(jobId)
            val serverId = existing?.jobId ?: jobId
            val encoded = java.net.URLEncoder.encode(serverId, "UTF-8")
            val payload = JSONObject().apply {
                put("original_prompt", originalPrompt)
                put("duration_sec", durationSec)
                if (sampledFramesBase64.isNotEmpty()) {
                    put("sampled_frames_base64", JSONArray(sampledFramesBase64))
                }
            }
            val tokenHeaders = existing?.jobToken?.takeIf { it.isNotBlank() }
                ?.let { mapOf("X-Video-Job-Token" to it) }
                ?: emptyMap()
            val raw = executeGatewayJson(
                method = "POST",
                url = "$base/v1/video/jobs/$encoded/audit",
                body = payload.toString(),
                extraHeaders = tokenHeaders
            )
            val report = CarbonVideoQaReport.fromJson(JSONObject(raw))
            if (existing != null) {
                jobStore.upsert(existing.copy(qaReport = report))
            }
            report
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun downloadVideoToLocal(job: CarbonVideoJob): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizedGatewayBase()
            val proxyPath = job.downloadProxyPath
            val targetUrl = when {
                !proxyPath.isNullOrBlank() && AppPreferences.isValidGatewayUrl(base) -> "$base$proxyPath"
                !job.videoUrl.isNullOrBlank() -> job.videoUrl
                else -> error("Job ${job.jobId} has no downloadable video URL.")
            }
            val outFile = File(
                MediaExportHelper.videosDir(context),
                "carbon_${job.provider}_${System.currentTimeMillis()}.mp4"
            )
            val usesGatewayProxy = !proxyPath.isNullOrBlank() && targetUrl.startsWith(base)
            var cred = if (usesGatewayProxy) authCredentialProvider(false) else null
            var retried = false

            while (true) {
                val reqBuilder = Request.Builder().url(targetUrl).get()
                if (usesGatewayProxy && cred != null) {
                    reqBuilder
                        .header("Authorization", "Bearer ${cred.token}")
                        .header("X-App-Package", context.packageName)
                        .header("X-App-Version", BuildConfig.VERSION_NAME.ifBlank { "1.0" })
                    job.jobToken?.takeIf { it.isNotBlank() }?.let { jt ->
                        reqBuilder.header("X-Video-Job-Token", jt)
                    }
                }
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    if (resp.code == 401 && usesGatewayProxy && !retried &&
                        cred?.authMode == SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT
                    ) {
                        val refreshed = authCredentialProvider(true)
                        if (refreshed != null && refreshed.token != cred.token) {
                            cred = refreshed
                            retried = true
                            return@use
                        }
                    }
                    if (!resp.isSuccessful) {
                        error("Video download failed (HTTP ${resp.code}).")
                    }
                    val stream = resp.body?.byteStream() ?: error("Empty video response stream.")
                    FileOutputStream(outFile).use { fos ->
                        stream.copyTo(fos)
                    }
                }
                if (outFile.exists() && outFile.length() > 0L) break
                if (!retried) break
            }

            if (validateDownloadedMp4) {
                val validation = StoryboardMp4Renderer.validateMp4Integrity(outFile)
                if (!validation.isValid) {
                    runCatching { outFile.delete() }
                    error(validation.reason ?: "Downloaded MP4 failed integrity check.")
                }
            }
            jobStore.upsert(job.copy(localFilePath = outFile.absolutePath))
            outFile
        }.onFailure { if (it is CancellationException) throw it }
    }

    /**
     * Losslessly concatenates multiple completed local MP4 shot files via Android MediaExtractor + MediaMuxer
     * when multi-shot clips share matching codec configuration.
     */
    fun exportConcatenatedSequence(sourceFiles: List<File>, outputFile: File): Result<File> = runCatching {
        val existing = sourceFiles.filter { it.exists() && it.length() > 0L }
        require(existing.isNotEmpty()) { "No local video clips provided for sequence export." }
        if (existing.size == 1) {
            existing.first().copyTo(outputFile, overwrite = true)
            return@runCatching outputFile
        }
        val firstExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            firstExtractor.setDataSource(existing.first().absolutePath)
            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var outVideoTrack = -1
            var outAudioTrack = -1
            for (i in 0 until firstExtractor.trackCount) {
                val fmt = firstExtractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") && outVideoTrack < 0) {
                    outVideoTrack = muxer.addTrack(fmt)
                } else if (mime.startsWith("audio/") && outAudioTrack < 0) {
                    outAudioTrack = muxer.addTrack(fmt)
                }
            }
            require(outVideoTrack >= 0) { "No video track present in clips." }
            muxer.start()

            val buffer = ByteBuffer.allocate(512 * 1024)
            val info = android.media.MediaCodec.BufferInfo()
            var ptsOffsetUs = 0L

            for (clip in existing) {
                val ext = MediaExtractor()
                var clipMaxPtsUs = 0L
                try {
                    ext.setDataSource(clip.absolutePath)
                    val trackMap = mutableMapOf<Int, Int>()
                    for (t in 0 until ext.trackCount) {
                        val mime = ext.getTrackFormat(t).getString(MediaFormat.KEY_MIME).orEmpty()
                        if (mime.startsWith("video/") && outVideoTrack >= 0 && !trackMap.containsValue(outVideoTrack)) {
                            ext.selectTrack(t)
                            trackMap[t] = outVideoTrack
                        } else if (mime.startsWith("audio/") && outAudioTrack >= 0 && !trackMap.containsValue(outAudioTrack)) {
                            ext.selectTrack(t)
                            trackMap[t] = outAudioTrack
                        }
                    }
                    while (true) {
                        val trackIdx = ext.sampleTrackIndex
                        if (trackIdx < 0) break
                        val size = ext.readSampleData(buffer, 0)
                        if (size < 0) break
                        val targetTrack = trackMap[trackIdx]
                        if (targetTrack != null) {
                            val sampleTime = ext.sampleTime.coerceAtLeast(0L)
                            if (sampleTime > clipMaxPtsUs) clipMaxPtsUs = sampleTime
                            info.offset = 0
                            info.size = size
                            info.presentationTimeUs = ptsOffsetUs + sampleTime
                            info.flags = mapExtractorFlags(ext.sampleFlags)
                            muxer.writeSampleData(targetTrack, buffer, info)
                        }
                        ext.advance()
                    }
                } finally {
                    runCatching { ext.release() }
                }
                ptsOffsetUs += clipMaxPtsUs + 33_333L
            }
            outputFile
        } finally {
            runCatching { firstExtractor.release() }
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
        }
    }

    private suspend fun executeGatewayJson(
        method: String,
        url: String,
        body: String?,
        extraHeaders: Map<String, String> = emptyMap()
    ): String {
        var cred = authCredentialProvider(false)
            ?: error("Sign in with Google or configure Gateway Client Token in Settings.")
        var retried = false
        while (true) {
            val builder = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer ${cred.token}")
                .header("Accept", "application/json")
                .header("X-App-Package", context.packageName)
                .header("X-App-Version", BuildConfig.VERSION_NAME.ifBlank { "1.0" })
            extraHeaders.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank()) builder.header(k, v)
            }

            val req = when (method.uppercase()) {
                "POST" -> builder
                    .header("Content-Type", "application/json")
                    .post((body ?: "{}").toRequestBody(jsonMedia))
                    .build()
                else -> builder.get().build()
            }

            client.newCall(req).execute().use { resp ->
                runCatching {
                    com.sandyos.studio.core.CloudflareNeuronBudgetGuard.syncFromResponseHeaders(context, resp.headers)
                }
                val raw = resp.body?.string().orEmpty()
                if (resp.code == 401 && !retried && cred.authMode == SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT) {
                    val refreshed = authCredentialProvider(true)
                    if (refreshed != null && refreshed.token != cred.token) {
                        cred = refreshed
                        retried = true
                        return@use
                    }
                }
                if (resp.code == 402) {
                    val errObj = runCatching { JSONObject(raw).optJSONObject("error") }.getOrNull()
                    val msg = errObj?.optString("message")?.ifBlank { null }
                        ?: "Zero-Spend Billing Guard blocked paid video render."
                    val est = errObj?.optDouble("estimated_cost_usd", 0.0) ?: 0.0
                    val breakdown = errObj?.optJSONObject("cost_breakdown")?.let { CarbonCostEstimate.fromJson(it) }
                    throw CarbonBillingGuardException(msg, est, breakdown)
                }
                if (resp.code == 400) {
                    val errMsg = runCatching { JSONObject(raw).optJSONObject("error")?.optString("message") }
                        .getOrNull()?.ifBlank { null } ?: "Video request validation failed."
                    throw CarbonValidationException(errMsg)
                }
                if (resp.code == 410) {
                    val errMsg = runCatching { JSONObject(raw).optJSONObject("error")?.optString("message") }
                        .getOrNull()?.ifBlank { null }
                        ?: "Video job state expired or unavailable on gateway (HTTP 410)."
                    error(errMsg)
                }
                if (!resp.isSuccessful) {
                    val errMsg = runCatching { JSONObject(raw).optJSONObject("error")?.optString("message") }
                        .getOrNull()?.ifBlank { null } ?: "Smart Gateway video error (HTTP ${resp.code})."
                    error(errMsg)
                }
                return raw
            }
            if (!retried) break
        }
        error("Smart Gateway authentication failed after token refresh.")
    }

    private fun buildOfflineFreePlan(
        prompt: String,
        durationSec: Int,
        aspectRatio: String,
        resolution: String,
        includeAudio: Boolean,
        thinkingTier: CarbonThinkingTier = CarbonThinkingTier.L3_CRITICAL_THINK
    ): CarbonVideoPlanResult {
        val clean = prompt.trim()
        val sceneDurationsMs = ChronosSuperMixedFusionDirector.computeExactSceneDurationsMs(durationSec * 1_000L)
        val shotDurationsSec = sceneDurationsMs.map { ((it + 500L) / 1_000L).toInt().coerceAtLeast(1) }
        val shots = shotDurationsSec.mapIndexed { i, shotDurSec ->
            CarbonShotSpec(
                shotId = i + 1,
                durationSec = shotDurSec,
                cameraMovement = listOf("24mm establishing dolly push-in", "50mm smooth tracking pan", "85mm close-up orbit", "crane reveal")[i % 4],
                subjectAction = clean,
                physicsConstraints = "Coherent lighting, natural gravity, smooth cloth & atmosphere motion",
                dialogueWithSpeaker = "",
                sfxAndAmbience = if (includeAudio) "Natural cinematic ambience" else "Silent",
                transitionToNext = if (i == shotDurationsSec.lastIndex) "Hold final frame" else "Seamless match-cut"
            )
        }
        val bible = CarbonContinuityBible(
            characterSheets = listOf("Subject identity and wardrobe locked consistently across all beats"),
            creatureOrObjectAnatomy = listOf("Consistent surface geometry, proportions, and scale"),
            environmentLighting = "Volumetric cinematic key light with crisp rim separation",
            colorPalette = "Natural highlights with balanced filmic shadow depth",
            lensAndFilmLook = "35mm anamorphic T2.0, 24fps natural cinema motion"
        )
        val compiled = CarbonCompiledPrompts(
            geminiOmni = "$clean. ${bible.environmentLighting}. ${bible.lensAndFilmLook}",
            kling = "Master Direction: $clean\n${shots.joinToString("\n") { "Shot ${it.shotId}: ${it.cameraMovement} - ${it.subjectAction}" }}",
            metaMuse = "$clean. ${bible.lensAndFilmLook}",
            seedance = "$clean. Fluid temporal choreography. ${bible.environmentLighting}",
            wan = "$clean. ${bible.environmentLighting}",
            veo = "$clean. ${bible.lensAndFilmLook}",
            sora = "$clean. Cinematic choreography (${aspectRatio}, ${durationSec}s). ${bible.environmentLighting}. ${bible.lensAndFilmLook}"
        )
        val localTrace = CarbonThinkingTrace.buildLocalDeterministic(
            tier = thinkingTier,
            domain = "video",
            promptSummary = clean
        )
        val blueprint = CarbonDirectorBlueprint(
            title = clean.take(56).ifBlank { "Carbon Fusion Sequence" },
            intent = "FREE_STORYBOARD_PLAN",
            aspectRatio = aspectRatio,
            targetDurationSec = durationSec,
            resolutionTier = resolution,
            includeAudio = includeAudio,
            continuityBible = bible,
            shots = shots,
            compiledPrompts = compiled,
            plannerProvider = "offline-director",
            plannerModel = "chronos-4d-local",
            plannerMode = "DETERMINISTIC_BLUEPRINT",
            thinkingTier = thinkingTier,
            thinkingTrace = localTrace
        )
        return CarbonVideoPlanResult(
            mode = CarbonExecutionMode.FREE_DIRECTOR_STORYBOARD_MODE,
            freeDirectorModeAvailable = true,
            hasPaidVideoProvider = false,
            blueprint = blueprint,
            recommendedProvider = null,
            rankedProviders = emptyList(),
            costMatrix = emptyList(),
            zeroSpendNotice = "Offline / Free Director & Storyboard Mode ($0.00 • ${thinkingTier.code}). No paid video API calls will be made."
        )
    }

    private fun nowIsoUtc(): String =
        java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }.format(java.util.Date())

    private fun mapExtractorFlags(sampleFlags: Int): Int {
        var flags = 0
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            (sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0
        ) {
            flags = flags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
        }
        return flags
    }
}
