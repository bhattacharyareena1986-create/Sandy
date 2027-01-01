package com.example.fusion

import android.content.Context
import com.example.BuildConfig
import com.example.providers.GatewayAuthCredential
import com.example.providers.SmartGatewayAdapter
import com.example.repositories.AppPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Atomic JSON sidecar store for Unified Subject Continuity & Cross-Modal Bibles.
 * Persists safely outside Room so SuperMixedDatabase strictly preserves version = 7.
 */
class CarbonOmniVaultStore(context: Context) {
    private val vaultFile = File(context.applicationContext.filesDir, "carbon_omni_vault.json")
    private val lock = Any()
    private val _subjectsFlow = MutableStateFlow(loadInitial())
    val subjectsFlow: StateFlow<List<SubjectContinuityRecord>> = _subjectsFlow.asStateFlow()

    private fun loadInitial(): List<SubjectContinuityRecord> = synchronized(lock) {
        if (!vaultFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(vaultFile.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(SubjectContinuityRecord.fromJson(it)) }
                }
            }.sortedByDescending { it.updatedAtMs }
        }.getOrDefault(emptyList())
    }

    private fun persist(items: List<SubjectContinuityRecord>) {
        val parent = vaultFile.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        val tmp = File(vaultFile.parentFile, "${vaultFile.name}.tmp")
        val arr = JSONArray().apply { items.forEach { put(it.toJson()) } }
        tmp.writeText(arr.toString())
        if (!tmp.renameTo(vaultFile)) {
            vaultFile.writeText(arr.toString())
            runCatching { tmp.delete() }
        }
    }

    fun upsertSubject(record: SubjectContinuityRecord) {
        synchronized(lock) {
            val next = (_subjectsFlow.value.filterNot { it.subjectId == record.subjectId } + record)
                .sortedByDescending { it.updatedAtMs }
                .take(40)
            persist(next)
            _subjectsFlow.value = next
        }
    }

    fun removeSubject(subjectId: String) {
        synchronized(lock) {
            val next = _subjectsFlow.value.filterNot { it.subjectId == subjectId }
            persist(next)
            _subjectsFlow.value = next
        }
    }

    fun findSubject(subjectId: String): SubjectContinuityRecord? =
        _subjectsFlow.value.firstOrNull { it.subjectId == subjectId }
}

/**
 * Unified Tri-Core Gateway Client for CARBON FUSION OMNI-CORE endpoints:
 *  - GET  /v1/fusion/models
 *  - POST /v1/fusion/route
 *  - POST /v1/fusion/handoff
 * Gracefully degrades to honest local classification/handoff when offline or unconfigured.
 */
class CarbonFusionRepository(
    private val context: Context,
    private val gatewayBaseUrlProvider: () -> String,
    private val authCredentialProvider: suspend (forceRefresh: Boolean) -> GatewayAuthCredential?,
    val vaultStore: CarbonOmniVaultStore,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val _unifiedEnginesFlow = MutableStateFlow<List<UnifiedEngineRegistryEntry>>(emptyList())
    val unifiedEnginesFlow: StateFlow<List<UnifiedEngineRegistryEntry>> = _unifiedEnginesFlow.asStateFlow()
    private val _capabilityRegistryFlow = MutableStateFlow<CapabilityRegistrySnapshot?>(null)
    val capabilityRegistryFlow: StateFlow<CapabilityRegistrySnapshot?> = _capabilityRegistryFlow.asStateFlow()

    private fun normalizedBase(): String = AppPreferences.normalizeGatewayUrl(gatewayBaseUrlProvider())

    suspend fun fetchUnifiedModels(): Result<List<UnifiedEngineRegistryEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizedBase()
            require(AppPreferences.isValidGatewayUrl(base)) { "Smart Gateway URL not configured." }
            val raw = executeAuthed(method = "GET", url = "$base/v1/fusion/models", body = null)
            val root = JSONObject(raw)
            val arr = root.optJSONArray("engines") ?: JSONArray()
            val list = buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(UnifiedEngineRegistryEntry.fromJson(it)) }
                }
            }
            _unifiedEnginesFlow.value = list
            list
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun fetchCapabilityRegistry(): Result<CapabilityRegistrySnapshot> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizedBase()
            require(AppPreferences.isValidGatewayUrl(base)) { "Smart Gateway URL not configured." }
            val raw = executeAuthed(method = "GET", url = "$base/v1/fusion/registry", body = null)
            val snapshot = CapabilityRegistrySnapshot.fromJson(JSONObject(raw))
            _capabilityRegistryFlow.value = snapshot
            snapshot
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun routePrompt(
        prompt: String,
        attachmentsCount: Int = 0,
        preferredEngine: CarbonEngineType = CarbonEngineType.OMNI_AUTO,
        thinkingTier: CarbonThinkingTier = CarbonThinkingTier.L3_CRITICAL_THINK
    ): Result<OmniRouteDecision> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizedBase()
            if (!AppPreferences.isValidGatewayUrl(base) || authCredentialProvider(false) == null) {
                return@runCatching classifyOffline(prompt, preferredEngine, thinkingTier)
            }
            val body = JSONObject().apply {
                put("prompt", prompt.trim())
                put("attachments_count", attachmentsCount)
                put("selected_engine", preferredEngine.workerWireId)
                put("preferred_engine", preferredEngine.wireId)
                put("thinking_tier", thinkingTier.wireId)
            }
            val raw = try {
                executeAuthed(method = "POST", url = "$base/v1/fusion/route", body = body.toString())
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            if (raw != null) {
                OmniRouteDecision.fromJson(JSONObject(raw))
            } else {
                classifyOffline(prompt, preferredEngine, thinkingTier)
            }
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun createFusionHandoff(
        prompt: String,
        subjectId: String? = null,
        sourceEngine: CarbonEngineType = CarbonEngineType.IMAGE_LUMINA_APEX_X,
        thinkingTier: CarbonThinkingTier = CarbonThinkingTier.L7_OMNI_FUSION,
        targetDurationSec: Int = 8,
        aspectRatio: String = "16:9",
        paletteHex: String = "#1A73E8,#0F172A,#F8FAFC",
        lightingRig: String = "Volumetric cinematic key light with crisp rim separation"
    ): Result<FusionHandoffPayload> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizedBase()
            val paletteList = paletteHex.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            if (AppPreferences.isValidGatewayUrl(base) && authCredentialProvider(false) != null) {
                val body = JSONObject().apply {
                    put("prompt", prompt.trim())
                    put("source_engine", sourceEngine.workerWireId)
                    put("target_engine", CarbonEngineType.VIDEO_CHRONOS_APEX_V.workerWireId)
                    put("thinking_tier", thinkingTier.wireId)
                    put("duration_sec", targetDurationSec)
                    put("aspect_ratio", aspectRatio)
                    put("palette_hex", JSONArray(paletteList))
                    put("lighting_rig", lightingRig)
                    if (!subjectId.isNullOrBlank()) put("subject_id", subjectId)
                }
                val raw = try {
                    executeAuthed(method = "POST", url = "$base/v1/fusion/handoff", body = body.toString())
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                if (raw != null) {
                    return@runCatching FusionHandoffPayload.fromJson(JSONObject(raw))
                }
            }
            val cleanPrompt = prompt.trim()
            val bible = CrossModalBible(
                storylineId = "story_${UUID.randomUUID().toString().take(8)}",
                subjectSummary = cleanPrompt.take(120),
                paletteHex = paletteHex,
                lightingRig = lightingRig,
                keyframeHandoffPrompt = "Animate smoothly preserving subject silhouette, palette ($paletteHex), and lighting ($lightingRig): $cleanPrompt",
                compatibleTargets = listOf(CarbonEngineType.IMAGE_LUMINA_APEX_X.wireId, CarbonEngineType.VIDEO_CHRONOS_APEX_V.wireId)
            )
            FusionHandoffPayload(
                handoffId = "handoff_${UUID.randomUUID().toString().take(8)}",
                targetEngine = CarbonEngineType.VIDEO_CHRONOS_APEX_V,
                keyframePrompt = bible.keyframeHandoffPrompt,
                subjectId = subjectId,
                paletteHex = paletteHex,
                lightingRig = lightingRig,
                crossModalBible = bible,
                warnings = listOf("Local L7 cross-modal continuity handoff prepared (Zero Spend $0.00).")
            )
        }.onFailure { if (it is CancellationException) throw it }
    }

    fun syncSubjectFromImage(
        subjectId: String,
        name: String,
        localImagePath: String,
        paletteHex: String,
        lightingRig: String,
        description: String
    ): SubjectContinuityRecord {
        val record = SubjectContinuityRecord(
            subjectId = subjectId,
            name = name,
            localImagePath = localImagePath,
            paletteHex = paletteHex,
            lightingRig = lightingRig,
            description = description
        )
        vaultStore.upsertSubject(record)
        return record
    }

    fun classifyOffline(
        prompt: String,
        preferredEngine: CarbonEngineType,
        thinkingTier: CarbonThinkingTier
    ): OmniRouteDecision {
        if (preferredEngine != CarbonEngineType.OMNI_AUTO) {
            return OmniRouteDecision(
                targetEngine = preferredEngine,
                suggestedThinkingTier = thinkingTier,
                confidence = 1.0,
                reason = "Explicitly pinned to ${preferredEngine.displayName}.",
                handoffPlanSummary = "Direct dispatch to ${preferredEngine.subtitle}.",
                isRemoteWorkerClassification = false
            )
        }
        val lower = prompt.lowercase()
        val wantsVideo = Regex("\\b(video|animate|animation|clip|cinema|movie|reel|motion|timelapse|4d)\\b").containsMatchIn(lower)
        val wantsImage = Regex("\\b(image|photo|poster|logo|illustration|draw|paint|portrait|wallpaper|render picture|sketch|diagram)\\b").containsMatchIn(lower)
        return when {
            wantsVideo && wantsImage -> OmniRouteDecision(
                targetEngine = CarbonEngineType.IMAGE_LUMINA_APEX_X,
                suggestedThinkingTier = CarbonThinkingTier.L7_OMNI_FUSION,
                confidence = 0.88,
                reason = "Prompt blends keyframe art + motion; L7 Omni-Fusion recommends LUMINA APEX-X keyframe -> CHRONOS APEX-V video handoff.",
                handoffPlanSummary = "Stage 1: LUMINA keyframe -> Stage 2: 1-tap CHRONOS Video",
                isRemoteWorkerClassification = false
            )
            wantsVideo -> OmniRouteDecision(
                targetEngine = CarbonEngineType.VIDEO_CHRONOS_APEX_V,
                suggestedThinkingTier = thinkingTier,
                confidence = 0.84,
                reason = "Detected motion/video storytelling intent -> CHRONOS APEX-V.",
                handoffPlanSummary = "Route to CHRONOS APEX-V Studio",
                isRemoteWorkerClassification = false
            )
            wantsImage -> OmniRouteDecision(
                targetEngine = CarbonEngineType.IMAGE_LUMINA_APEX_X,
                suggestedThinkingTier = thinkingTier,
                confidence = 0.84,
                reason = "Detected static visual/artwork intent -> LUMINA APEX-X.",
                handoffPlanSummary = "Route to LUMINA APEX-X Studio",
                isRemoteWorkerClassification = false
            )
            else -> OmniRouteDecision(
                targetEngine = CarbonEngineType.CORE_SUPER_MIXED,
                suggestedThinkingTier = thinkingTier,
                confidence = 0.90,
                reason = "Detected text/code/reasoning query -> Super Mixed Multi Model Core.",
                handoffPlanSummary = "Execute directly via Super Mixed Core",
                isRemoteWorkerClassification = false
            )
        }
    }

    private suspend fun executeAuthed(method: String, url: String, body: String?): String {
        var cred = authCredentialProvider(false)
            ?: error("Sign in with Google or configure Gateway Token.")
        var retried = false
        while (true) {
            val builder = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer ${cred.token}")
                .header("Accept", "application/json")
                .header("X-App-Package", context.packageName)
                .header("X-App-Version", BuildConfig.VERSION_NAME.ifBlank { "1.0" })

            val req = if (method == "POST") {
                builder.header("Content-Type", "application/json")
                    .post((body ?: "{}").toRequestBody(jsonMedia))
                    .build()
            } else {
                builder.get().build()
            }
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (resp.code == 401 && !retried && cred.authMode == SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT) {
                    val refreshed = authCredentialProvider(true)
                    if (refreshed != null && refreshed.token != cred.token) {
                        cred = refreshed
                        retried = true
                        return@use
                    }
                }
                if (!resp.isSuccessful) {
                    val errMsg = runCatching { JSONObject(raw).optJSONObject("error")?.optString("message") }
                        .getOrNull()?.ifBlank { null } ?: "Smart Gateway fusion HTTP ${resp.code}."
                    error(errMsg)
                }
                return raw
            }
            if (!retried) break
        }
        error("Smart Gateway fusion authentication failed.")
    }
}
