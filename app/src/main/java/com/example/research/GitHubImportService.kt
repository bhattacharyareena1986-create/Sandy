package com.example.research

import com.example.audit.APIRequestInspector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class GitHubRepoSummary(
    val owner: String,
    val repo: String,
    val defaultBranch: String,
    val isPrivate: Boolean = false,
    val description: String,
    val topLevelFiles: List<String>,
    val readmeSnippet: String,
    val totalBytesRead: Long = 0L,
    val contextPromptText: String
)

/**
 * Real GitHub REST API repository importer supporting both $0.00 unauthenticated public repositories
 * and optional user-supplied Personal Access Tokens (PATs) for authorized private repository access.
 * Enforces path-traversal rejection, file-size caps, and secret redaction.
 */
class GitHubImportService(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12_000L, TimeUnit.MILLISECONDS)
        .readTimeout(12_000L, TimeUnit.MILLISECONDS)
        .build(),
    private val apiBaseUrl: String = "https://api.github.com",
    private val rawBaseUrl: String = "https://raw.githubusercontent.com"
) {
    fun parseOwnerRepo(rawInput: String): Pair<String, String>? {
        val cleaned = rawInput.trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("www.")
            .removePrefix("github.com/")
            .removeSuffix(".git")
            .trim('/')
        val parts = cleaned.split('/').filter { it.isNotBlank() }
        if (parts.size < 2) return null
        val owner = parts[0].trim()
        val repo = parts[1].trim()
        val validRegex = Regex("^[A-Za-z0-9._-]+$")
        if (!validRegex.matches(owner) || !validRegex.matches(repo)) return null
        if (owner == ".." || repo == ".." || owner == "." || repo == ".") return null
        return owner to repo
    }

    fun safeRelativeRepoPath(path: String): Boolean {
        val trimmed = path.trim()
        if (trimmed.isEmpty() || trimmed.length > 260) return false
        if (trimmed.startsWith("/") || trimmed.startsWith("\\")) return false
        if ('\\' in trimmed || '\u0000' in trimmed) return false
        val lower = trimmed.lowercase()
        if ("%2e%2e" in lower || "%2f" in lower || "%5c" in lower) return false
        val segments = trimmed.split('/')
        if (segments.any { it == ".." || it == "." || it.equals(".git", ignoreCase = true) || it.isEmpty() }) {
            return false
        }
        return true
    }

    suspend fun importPublicRepository(
        rawUrlOrSlug: String,
        authToken: String? = null
    ): Result<GitHubRepoSummary> = withContext(Dispatchers.IO) {
        val parsed = parseOwnerRepo(rawUrlOrSlug)
            ?: return@withContext Result.failure(
                IllegalArgumentException("Enter a valid GitHub repository (e.g. owner/repo or https://github.com/owner/repo).")
            )
        val (owner, repo) = parsed
        val normalizedToken = authToken?.trim()?.takeIf { it.isNotBlank() }
        try {
            val apiRoot = apiBaseUrl.trimEnd('/')
            val rawRoot = rawBaseUrl.trimEnd('/')
            val repoResp = getRaw("${apiRoot}/repos/$owner/$repo", normalizedToken, accept = "application/vnd.github+json")
            if (repoResp.code !in 200..299 || repoResp.body == null) {
                return@withContext Result.failure(
                    IllegalStateException(formatGitHubError(owner, repo, repoResp.code, normalizedToken != null))
                )
            }
            val repoJson = JSONObject(repoResp.body)
            val description = repoJson.optString("description", "").take(240)
            val defaultBranch = repoJson.optString("default_branch", "main").ifBlank { "main" }
            val language = repoJson.optString("language", "Unknown")
            val isPrivate = repoJson.optBoolean("private", false)

            val contentsResp = getRaw("${apiRoot}/repos/$owner/$repo/contents", normalizedToken, accept = "application/vnd.github+json")
            val contentsArr = if (contentsResp.code in 200..299 && contentsResp.body != null) {
                runCatching { JSONArray(contentsResp.body) }.getOrNull()
            } else null

            val topLevelFiles = buildList {
                if (contentsArr != null) {
                    for (i in 0 until contentsArr.length().coerceAtMost(MAX_TOP_LEVEL_ENTRIES)) {
                        val item = contentsArr.optJSONObject(i) ?: continue
                        val name = item.optString("name", "").trim()
                        val relPath = item.optString("path", name).trim()
                        val type = item.optString("type", "file")
                        if (safeRelativeRepoPath(relPath)) {
                            add(if (type == "dir") "$name/" else name)
                        }
                    }
                }
            }

            var totalBytes = 0L
            val readmeText = fetchFileText(
                apiRoot = apiRoot,
                rawRoot = rawRoot,
                owner = owner,
                repo = repo,
                branch = defaultBranch,
                path = "README.md",
                token = normalizedToken
            ).orEmpty().take(MAX_README_CHARS).also { totalBytes += it.length }

            val keyConfigNames = listOf("package.json", "build.gradle.kts", "settings.gradle.kts", "Cargo.toml", "pyproject.toml", "index.html")
            val fetchedSnippets = mutableListOf<Pair<String, String>>()
            for (candidate in topLevelFiles) {
                val clean = candidate.trimEnd('/')
                if (clean in keyConfigNames && safeRelativeRepoPath(clean) && fetchedSnippets.size < 4) {
                    val content = fetchFileText(apiRoot, rawRoot, owner, repo, defaultBranch, clean, normalizedToken)
                    if (!content.isNullOrBlank() && '\u0000' !in content) {
                        val clipped = content.take(MAX_FILE_PREVIEW_CHARS)
                        totalBytes += clipped.length
                        fetchedSnippets.add(clean to clipped)
                    }
                }
            }

            val contextText = buildString {
                val visibility = if (isPrivate) "private" else "public"
                appendLine("[IMPORTED GITHUB REPO: $owner/$repo ($visibility • $language • branch: $defaultBranch)]")
                if (description.isNotBlank()) appendLine("Description: $description")
                if (topLevelFiles.isNotEmpty()) {
                    appendLine("Top-level structure (${topLevelFiles.size} entries): ${topLevelFiles.joinToString(", ")}")
                }
                if (readmeText.isNotBlank()) {
                    appendLine("README excerpt:")
                    appendLine(readmeText)
                }
                fetchedSnippets.forEach { (name, snippet) ->
                    appendLine("\nFile `$name`:")
                    appendLine("```")
                    appendLine(snippet)
                    appendLine("```")
                }
            }.trim()

            Result.success(
                GitHubRepoSummary(
                    owner = owner,
                    repo = repo,
                    defaultBranch = defaultBranch,
                    isPrivate = isPrivate,
                    description = description,
                    topLevelFiles = topLevelFiles,
                    readmeSnippet = readmeText,
                    totalBytesRead = totalBytes,
                    contextPromptText = contextText
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val safeMsg = APIRequestInspector.scrubSecrets(e.localizedMessage ?: "GitHub import failed.")
            Result.failure(IllegalStateException(safeMsg))
        }
    }

    private fun fetchFileText(
        apiRoot: String,
        rawRoot: String,
        owner: String,
        repo: String,
        branch: String,
        path: String,
        token: String?
    ): String? {
        if (!safeRelativeRepoPath(path)) return null
        // For authenticated requests (private repos), prefer API raw media header; for public, raw endpoint
        val url = if (token != null) {
            "$apiRoot/repos/$owner/$repo/contents/$path?ref=$branch"
        } else {
            "$rawRoot/$owner/$repo/$branch/$path"
        }
        val accept = if (token != null) "application/vnd.github.raw+json" else "text/plain"
        val resp = getRaw(url, token, accept)
        if (resp.code !in 200..299) return null
        val body = resp.body ?: return null
        if (body.length > MAX_FILE_BYTES) return body.take(MAX_FILE_BYTES)
        return body
    }

    private fun formatGitHubError(owner: String, repo: String, code: Int, hasToken: Boolean): String = when (code) {
        401 -> "GitHub token rejected (HTTP 401 Unauthorized). Check or clear your GitHub Personal Access Token."
        403 -> if (hasToken) {
            "GitHub access denied for $owner/$repo (HTTP 403). Check token repo scope or rate limit."
        } else {
            "GitHub API rate limit reached or $owner/$repo requires authorization (HTTP 403)."
        }
        404 -> if (hasToken) {
            "Repository $owner/$repo not found or inaccessible with current token (HTTP 404)."
        } else {
            "Public repository $owner/$repo not found (HTTP 404). Private repositories require a GitHub token."
        }
        429 -> "GitHub API rate limit reached (HTTP 429). Retry shortly."
        else -> "GitHub API error for $owner/$repo (HTTP $code)."
    }

    private data class RawResponse(val code: Int, val body: String?)

    private fun getRaw(url: String, token: String?, accept: String): RawResponse {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", accept)
            .header("User-Agent", "SuperMixedMultiModel-Android")
        if (!token.isNullOrBlank()) {
            builder.header("Authorization", "Bearer $token")
        }
        client.newCall(builder.build()).execute().use { resp ->
            return RawResponse(resp.code, resp.body?.string())
        }
    }

    companion object {
        const val MAX_TOP_LEVEL_ENTRIES = 32
        const val MAX_FILE_BYTES = 128 * 1024
        const val MAX_FILE_PREVIEW_CHARS = 2400
        const val MAX_README_CHARS = 3500
    }
}
