package com.example.multimodal.testing

import android.content.Context
import android.content.SharedPreferences
import com.example.providers.GatewayAuthCredential
import com.example.security.SecureCredentialStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class GitHubRepoConfig(
    val owner: String = DEFAULT_OWNER,
    val repo: String = DEFAULT_REPO,
    val baseBranch: String = "main"
) {
    companion object {
        const val DEFAULT_OWNER = "bhattacharyareena1986-create"
        const val DEFAULT_REPO = "Sandy-main"
    }
}

/**
 * Network repository backing Module 3 (`POST /v1/qa/audit`) and Module 4 (`POST /v1/qa/autofix`
 * & `GET /v1/qa/autofix/status`) on Cloudflare Workers Smart Gateway.
 *
 * Security invariant: GitHub PAT is read strictly from hardware-backed [SecureCredentialStore]
 * and sent only in the `X-GitHub-Token` header — never saved in SharedPreferences or Cloudflare KV.
 */
class QaAuditRepository(
    context: Context,
    private val gatewayBaseUrlProvider: () -> String,
    private val authCredentialProvider: suspend (forceRefresh: Boolean) -> GatewayAuthCredential?,
    private val credentialStore: SecureCredentialStore,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(110, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .build()
) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadGitHubRepoConfig(): GitHubRepoConfig = GitHubRepoConfig(
        owner = prefs.getString(KEY_GH_OWNER, GitHubRepoConfig.DEFAULT_OWNER)?.trim()
            .orEmpty().ifEmpty { GitHubRepoConfig.DEFAULT_OWNER },
        repo = prefs.getString(KEY_GH_REPO, GitHubRepoConfig.DEFAULT_REPO)?.trim()
            .orEmpty().ifEmpty { GitHubRepoConfig.DEFAULT_REPO },
        baseBranch = prefs.getString(KEY_GH_BASE_BRANCH, "main")?.trim()
            .orEmpty().ifEmpty { "main" }
    )

    fun saveGitHubRepoConfig(owner: String, repo: String, baseBranch: String) {
        prefs.edit()
            .putString(KEY_GH_OWNER, owner.trim())
            .putString(KEY_GH_REPO, repo.trim())
            .putString(KEY_GH_BASE_BRANCH, baseBranch.trim().ifEmpty { "main" })
            .apply()
    }

    fun hasGitHubToken(): Boolean = !credentialStore.getGitHubToken().isNullOrBlank()

    fun saveGitHubToken(rawToken: String) {
        credentialStore.saveGitHubToken(rawToken)
    }

    fun clearGitHubToken() {
        credentialStore.clearGitHubToken()
    }

    fun savePersistedAutoFixState(state: AutoFixState) {
        val json = JSONObject().apply {
            put("phase", state.phase.name)
            state.sessionId?.let { put("sessionId", it) }
            put("owner", state.owner)
            put("repo", state.repo)
            put("baseBranch", state.baseBranch)
            put("branch", state.branch)
            put("prNumber", state.prNumber)
            put("prUrl", state.prUrl)
            put("actionsRunUrl", state.actionsRunUrl)
            put("artifactName", state.artifactName)
            put("artifactDownloadUrl", state.artifactDownloadUrl)
            put("cycle", state.cycle)
            put("maxCycles", state.maxCycles)
            put("statusMessage", state.statusMessage)
            put("targetPaths", JSONArray(state.targetPaths))
            state.errorMessage?.let { put("errorMessage", it) }
        }.toString()
        prefs.edit().putString(KEY_AUTOFIX_STATE, json).apply()
    }

    fun loadPersistedAutoFixState(): AutoFixState {
        val raw = prefs.getString(KEY_AUTOFIX_STATE, null) ?: return AutoFixState()
        return runCatching {
            val obj = JSONObject(raw)
            val phase = runCatching { AutoFixPhase.valueOf(obj.optString("phase", "IDLE")) }
                .getOrDefault(AutoFixPhase.IDLE)
            val pathsArr = obj.optJSONArray("targetPaths")
            val paths = buildList {
                if (pathsArr != null) {
                    for (i in 0 until pathsArr.length()) {
                        val p = pathsArr.optString(i).trim()
                        if (p.isNotEmpty()) add(p)
                    }
                }
            }
            AutoFixState(
                phase = phase,
                sessionId = obj.optString("sessionId").takeIf { it.isNotBlank() },
                owner = obj.optString("owner"),
                repo = obj.optString("repo"),
                baseBranch = obj.optString("baseBranch", "main"),
                branch = obj.optString("branch"),
                prNumber = obj.optInt("prNumber", 0),
                prUrl = obj.optString("prUrl"),
                actionsRunUrl = obj.optString("actionsRunUrl"),
                artifactName = obj.optString("artifactName"),
                artifactDownloadUrl = obj.optString("artifactDownloadUrl"),
                cycle = obj.optInt("cycle", 0),
                maxCycles = obj.optInt("maxCycles", AutoFixState.MAX_CYCLES),
                statusMessage = obj.optString("statusMessage"),
                targetPaths = paths,
                errorMessage = obj.optString("errorMessage").takeIf { it.isNotBlank() }
            )
        }.getOrDefault(AutoFixState())
    }

    suspend fun runQaAudit(
        model: QaModelChoice,
        thinking: QaThinkingBudget,
        userPrompt: String,
        frames: List<QaKeyFrame>,
        timelineJson: String,
        telemetryJson: String,
        attachments: List<QaAttachment>
    ): Result<QaAuditResult> = runQaAudit(
        modelWireId = model.wireId,
        thinking = thinking,
        userPrompt = userPrompt,
        frames = frames,
        timelineJson = timelineJson,
        telemetryJson = telemetryJson,
        attachments = attachments,
        fallbackDisplayName = model.displayName
    )

    suspend fun runQaAudit(
        modelWireId: String,
        thinking: QaThinkingBudget,
        userPrompt: String,
        frames: List<QaKeyFrame>,
        timelineJson: String,
        telemetryJson: String,
        attachments: List<QaAttachment>,
        fallbackDisplayName: String = modelWireId
    ): Result<QaAuditResult> = withContext(Dispatchers.IO) {
        runCatching {
            val baseUrl = gatewayBaseUrlProvider().trim().trimEnd('/')
            require(baseUrl.startsWith("http")) { "Configure Smart Gateway URL in Settings first." }
            val cred = authCredentialProvider(false)
                ?: throw IllegalStateException("Sign in with Google or set a Gateway Client Token in Settings.")

            val body = JSONObject().apply {
                put("model", modelWireId.ifBlank { QaModelChoice.SUPER_MIXED.wireId })
                put("thinkingLevel", thinking.label)
                if (userPrompt.isNotBlank()) put("userPrompt", userPrompt.trim())
                if (timelineJson.isNotBlank()) put("timelineJson", timelineJson)
                if (telemetryJson.isNotBlank()) put("telemetryJson", telemetryJson)
                if (frames.isNotEmpty()) {
                    put("frames", JSONArray().apply {
                        frames.take(16).forEach { f ->
                            put(
                                JSONObject()
                                    .put("timestampMs", f.timestampMs)
                                    .put("reason", f.reason)
                                    .put("mimeType", f.mimeType)
                                    .put("dataBase64", f.dataBase64)
                            )
                        }
                    })
                }
                if (attachments.isNotEmpty()) {
                    put("attachmentSnippets", JSONArray().apply {
                        attachments.take(16).forEach { a ->
                            put(
                                JSONObject()
                                    .put("name", a.fileName)
                                    .put("mimeType", a.mimeType)
                                    .put("sizeBytes", a.sizeBytes)
                                    .put("snippet", a.extractedSnippet)
                            )
                        }
                    })
                }
            }

            val respBody = executeGatewayJson(
                method = "POST",
                url = "$baseUrl/v1/qa/audit",
                gatewayToken = cred.token,
                githubToken = null,
                jsonBody = body.toString(),
                onUnauthorizedRetry = {
                    val fresh = authCredentialProvider(true)?.token
                    fresh
                }
            )
            parseQaAuditResult(respBody, fallbackDisplayName.ifBlank { modelWireId }, thinking)
        }
    }

    suspend fun startAutoFix(
        owner: String,
        repo: String,
        baseBranch: String,
        model: QaModelChoice,
        auditResult: QaAuditResult
    ): Result<AutoFixState> = startAutoFix(
        owner = owner,
        repo = repo,
        baseBranch = baseBranch,
        modelWireId = model.wireId,
        auditResult = auditResult
    )

    suspend fun startAutoFix(
        owner: String,
        repo: String,
        baseBranch: String,
        modelWireId: String,
        auditResult: QaAuditResult
    ): Result<AutoFixState> = withContext(Dispatchers.IO) {
        runCatching {
            val baseUrl = gatewayBaseUrlProvider().trim().trimEnd('/')
            require(baseUrl.startsWith("http")) { "Smart Gateway URL is not configured." }
            val cred = authCredentialProvider(false)
                ?: throw IllegalStateException("Gateway authentication required.")
            val githubToken = credentialStore.getGitHubToken()?.trim().orEmpty()
            require(githubToken.isNotEmpty()) {
                "Missing GitHub PAT. Save your GitHub Personal Access Token in Settings before running Auto-Fix."
            }

            val targetPaths = auditResult.verifiedBugs
                .flatMap { it.suggestedFilePaths }
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(6)

            require(targetPaths.isNotEmpty()) {
                "Audit returned no repository file paths to patch. Attach source files or describe the exact file path first."
            }

            val body = JSONObject().apply {
                put("owner", owner.trim())
                put("repo", repo.trim())
                put("baseBranch", baseBranch.trim().ifEmpty { "main" })
                put("model", modelWireId.ifBlank { QaModelChoice.SUPER_MIXED.wireId })
                put("maxCycles", AutoFixState.MAX_CYCLES)
                put("compactFixPrompt", auditResult.compactFixPrompt)
                put("targetPaths", JSONArray(targetPaths))
                put("qaAuditResult", JSONObject().apply {
                    put("overallStatus", auditResult.overallStatus)
                    put("telemetrySummary", auditResult.telemetrySummary)
                    put("compactFixPrompt", auditResult.compactFixPrompt)
                    put("verifiedBugs", JSONArray().apply {
                        auditResult.verifiedBugs.forEach { b ->
                            put(
                                JSONObject()
                                    .put("id", b.id)
                                    .put("severity", b.severity)
                                    .put("timestampMs", b.timestampMs)
                                    .put("screenOrFile", b.screenOrFile)
                                    .put("evidenceTag", b.evidenceTag)
                                    .put("summary", b.summary)
                                    .put("rootCause", b.rootCause)
                                    .put("suggestedFilePaths", JSONArray(b.suggestedFilePaths))
                            )
                        }
                    })
                })
            }

            val respJson = executeGatewayJson(
                method = "POST",
                url = "$baseUrl/v1/qa/autofix/start",
                gatewayToken = cred.token,
                githubToken = githubToken,
                jsonBody = body.toString(),
                onUnauthorizedRetry = { authCredentialProvider(true)?.token }
            )
            val parsed = parseAutoFixResponse(
                raw = respJson,
                current = AutoFixStateMachine.startCycle1(owner, repo, baseBranch, targetPaths)
            )
            savePersistedAutoFixState(parsed)
            parsed
        }
    }

    suspend fun pollAutoFixStatus(
        current: AutoFixState,
        retryOnFailure: Boolean = true
    ): Result<AutoFixState> = withContext(Dispatchers.IO) {
        runCatching {
            val baseUrl = gatewayBaseUrlProvider().trim().trimEnd('/')
            val cred = authCredentialProvider(false)
                ?: throw IllegalStateException("Gateway authentication required.")
            val githubToken = credentialStore.getGitHubToken()?.trim().orEmpty()
            require(githubToken.isNotEmpty()) { "Missing GitHub PAT in SecureCredentialStore." }

            val stepBody = JSONObject().apply {
                current.sessionId?.let { put("sessionId", it) }
                put("owner", current.owner)
                put("repo", current.repo)
                put("baseBranch", current.baseBranch)
                put("branchName", current.branch)
                put("prNumber", current.prNumber)
                put("prUrl", current.prUrl)
                put("cycle", current.cycle.coerceAtLeast(1))
                put("maxCycles", AutoFixState.MAX_CYCLES)
                put("retryOnFailure", retryOnFailure)
                if (current.targetPaths.isNotEmpty()) {
                    put("targetPaths", JSONArray(current.targetPaths))
                }
            }

            val respJson = executeGatewayJson(
                method = "POST",
                url = "$baseUrl/v1/qa/autofix/step",
                gatewayToken = cred.token,
                githubToken = githubToken,
                jsonBody = stepBody.toString(),
                onUnauthorizedRetry = { authCredentialProvider(true)?.token }
            )
            val updated = parseAutoFixResponse(respJson, current)
            savePersistedAutoFixState(updated)
            updated
        }
    }

    private suspend fun executeGatewayJson(
        method: String,
        url: String,
        gatewayToken: String,
        githubToken: String?,
        jsonBody: String?,
        onUnauthorizedRetry: suspend () -> String?
    ): String {
        var activeToken = gatewayToken
        for (attempt in 0..1) {
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $activeToken")
                .header("Accept", "application/json")
                .apply {
                    if (!githubToken.isNullOrBlank()) {
                        header("X-GitHub-Token", githubToken)
                    }
                    if (method == "POST") {
                        post((jsonBody ?: "{}").toRequestBody(JSON_MEDIA_TYPE))
                    } else {
                        get()
                    }
                }
                .build()

            httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (resp.code == 401 && attempt == 0) {
                    val refreshed = onUnauthorizedRetry()
                    if (!refreshed.isNullOrBlank()) {
                        activeToken = refreshed
                        continue
                    }
                }
                if (!resp.isSuccessful) {
                    val errMsg = runCatching {
                        JSONObject(raw).optJSONObject("error")?.optString("message")
                            ?: JSONObject(raw).optString("message")
                    }.getOrNull().orEmpty().ifBlank { "HTTP ${resp.code}" }
                    throw IOException(errMsg)
                }
                return raw
            }
        }
        throw IOException("Gateway request failed after authentication refresh.")
    }

    private fun parseQaAuditResult(
        raw: String,
        fallbackModelDisplayName: String,
        fallbackThinking: QaThinkingBudget
    ): QaAuditResult {
        val obj = JSONObject(raw)
        val bugsArr = obj.optJSONArray("verifiedBugs")
        val bugs = buildList {
            if (bugsArr != null) {
                for (i in 0 until bugsArr.length()) {
                    val b = bugsArr.optJSONObject(i) ?: continue
                    val pathsArr = b.optJSONArray("suggestedFilePaths")
                    val paths = buildList {
                        if (pathsArr != null) {
                            for (j in 0 until pathsArr.length()) {
                                val p = pathsArr.optString(j).trim()
                                if (p.isNotEmpty()) add(p)
                            }
                        }
                    }
                    add(
                        QaAuditBug(
                            id = b.optString("id", "bug-${i + 1}"),
                            severity = b.optString("severity", "MEDIUM"),
                            timestampMs = b.optLong("timestampMs", 0L).coerceAtLeast(0L),
                            screenOrFile = b.optString("screenOrFile", "Unknown"),
                            evidenceTag = b.optString("evidenceTag", "INFERRED"),
                            summary = b.optString("summary", "Anomaly detected"),
                            rootCause = b.optString("rootCause", ""),
                            suggestedFilePaths = paths
                        )
                    )
                }
            }
        }
        return QaAuditResult(
            overallStatus = obj.optString("overallStatus", "WARNING"),
            verifiedBugs = bugs,
            telemetrySummary = obj.optString("telemetrySummary", ""),
            compactFixPrompt = obj.optString("compactFixPrompt", "").take(3_500),
            modelUsed = obj.optString("modelUsed", fallbackModelDisplayName),
            providerUsed = obj.optString("providerUsed", "SmartGateway"),
            thinkingLevel = obj.optString("thinkingLevel", fallbackThinking.label)
        )
    }

    private fun parseAutoFixResponse(raw: String, current: AutoFixState): AutoFixState {
        val obj = JSONObject(raw)
        val branch = obj.optString("branchName").takeIf { it.isNotBlank() }
            ?: obj.optString("branch").takeIf { it.isNotBlank() }
        val runUrl = obj.optString("runUrl").takeIf { it.isNotBlank() }
            ?: obj.optString("actionsRunUrl").takeIf { it.isNotBlank() }
        return AutoFixStateMachine.applyGatewayUpdate(
            current = current,
            serverStatus = obj.optString("status", "CI_RUNNING"),
            serverCycle = obj.optInt("cycle", current.cycle.coerceAtLeast(1)),
            sessionId = obj.optString("sessionId").takeIf { it.isNotBlank() },
            branch = branch,
            prNumber = obj.optInt("prNumber", current.prNumber),
            prUrl = obj.optString("prUrl").takeIf { it.isNotBlank() },
            actionsRunUrl = runUrl,
            message = obj.optString("message", current.statusMessage),
            artifactName = obj.optString("artifactName").takeIf { it.isNotBlank() },
            artifactDownloadUrl = obj.optString("artifactDownloadUrl").takeIf { it.isNotBlank() }
        )
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val PREFS_NAME = "qa_lab_prefs"
        private const val KEY_GH_OWNER = "gh_owner"
        private const val KEY_GH_REPO = "gh_repo"
        private const val KEY_GH_BASE_BRANCH = "gh_base_branch"
        private const val KEY_AUTOFIX_STATE = "autofix_state_json"
    }
}
