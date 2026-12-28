package com.example.workspace

import com.example.data.models.CodeValidationResult
import com.example.data.models.GeneratedArtifactFile
import com.example.data.models.TargetFramework
import com.example.database.ProjectVersionDao
import com.example.database.ProjectVersionEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class PreviewRenderMode(val label: String) {
    LIVE_HTML("Live Web / App"),
    SVG("SVG Vector"),
    MARKDOWN("Formatted Output"),
    CODE("Source Code")
}

data class ProjectWorkspaceState(
    val conversationId: String? = null,
    val targetFramework: TargetFramework = TargetFramework.WEB_APP_GAME,
    val files: List<GeneratedArtifactFile> = emptyList(),
    val selectedFilePath: String? = null,
    val previewHtml: String? = null,
    val markdownSummary: String? = null,
    val renderMode: PreviewRenderMode = PreviewRenderMode.MARKDOWN,
    val codeValidation: CodeValidationResult? = null,
    val versions: List<ProjectVersionEntity> = emptyList(),
    val activeVersionNumber: Int = 0,
    val runtimeConsoleErrors: List<String> = emptyList(),
    val refreshNonce: Int = 0
) {
    val hasRunnableBuild: Boolean
        get() = when (targetFramework) {
            TargetFramework.WEB_APP_GAME -> !previewHtml.isNullOrBlank() ||
                files.any { it.language.lowercase() in setOf("html", "htm", "svg") }
            TargetFramework.ANDROID -> files.any {
                it.language.lowercase() in setOf("kt", "kotlin", "java", "xml")
            }
        }

    val missingBuildPrerequisite: String?
        get() = when {
            files.isEmpty() && previewHtml.isNullOrBlank() ->
                "No generated project exists yet. Submit an app or game prompt in Chat to generate real source files."
            targetFramework == TargetFramework.WEB_APP_GAME && !hasRunnableBuild ->
                "Web App / Game target requires an HTML/Canvas/JS entrypoint for live sandbox execution."
            targetFramework == TargetFramework.ANDROID && !hasRunnableBuild ->
                "Android target requires Kotlin/Java and AndroidManifest source files."
            targetFramework == TargetFramework.ANDROID ->
                "Android APK compilation requires Gradle / Android Studio; inspecting real generated Kotlin/Compose source files."
            else -> null
        }
}

/**
 * Deterministic static syntax & structural validator for generated HTML/CSS/JS/SVG/JSON/Kotlin artifacts.
 */
object GeneratedCodeValidator {

    fun validate(
        files: List<GeneratedArtifactFile>,
        previewHtml: String?
    ): CodeValidationResult {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        if (!previewHtml.isNullOrBlank()) {
            val lower = previewHtml.lowercase()
            val scriptOpen = Regex("<script\\b").findAll(lower).count()
            val scriptClose = Regex("</script>").findAll(lower).count()
            if (scriptOpen != scriptClose) {
                errors.add("Unclosed <script> tag in generated HTML ($scriptOpen open vs $scriptClose close).")
            }
            val styleOpen = Regex("<style\\b").findAll(lower).count()
            val styleClose = Regex("</style>").findAll(lower).count()
            if (styleOpen != styleClose) {
                errors.add("Unclosed <style> tag in generated HTML ($styleOpen open vs $styleClose close).")
            }
            if ("<svg" in lower && "</svg>" !in lower) {
                errors.add("Unclosed <svg> element detected.")
            }
            Regex("<script\\b[^>]*>([\\s\\S]*?)</script>", RegexOption.IGNORE_CASE)
                .findAll(previewHtml)
                .forEachIndexed { idx, match ->
                    val js = match.groupValues[1]
                    checkDelimiterBalance("inline <script> #${idx + 1}", js, errors, allowRegexLiterals = true)
                }
        }

        files.forEach { file ->
            when (file.language.lowercase()) {
                "json" -> {
                    val trimmed = file.content.trim()
                    val jsonErr = runCatching {
                        if (trimmed.startsWith("[")) JSONArray(trimmed) else JSONObject(trimmed)
                    }.exceptionOrNull()
                    if (jsonErr != null) {
                        errors.add("${file.path}: Invalid JSON (${jsonErr.localizedMessage ?: "syntax error"})")
                    }
                }
                "js", "javascript", "ts", "typescript" -> {
                    checkDelimiterBalance(file.path, file.content, errors, allowRegexLiterals = true)
                }
                "css", "kt", "kotlin", "java" -> {
                    checkDelimiterBalance(file.path, file.content, errors, allowRegexLiterals = false)
                }
                "svg" -> {
                    if ("<svg" !in file.content.lowercase() || "</svg>" !in file.content.lowercase()) {
                        errors.add("${file.path}: Invalid or unclosed <svg> tag.")
                    }
                }
                "html", "htm" -> {
                    if ("<" !in file.content) {
                        warnings.add("${file.path}: Expected HTML markup tags.")
                    }
                }
            }
        }

        val summary = when {
            errors.isNotEmpty() -> "${errors.size} validation error(s) found"
            files.isEmpty() && previewHtml.isNullOrBlank() -> "No code artifacts in current turn"
            else -> "Validated ${files.size} file(s) • 0 syntax errors"
        }
        return CodeValidationResult(
            isValid = errors.isEmpty(),
            summary = summary,
            errors = errors,
            warnings = warnings
        )
    }

    private val REGEX_PREFIX_KEYWORDS = setOf(
        "return", "throw", "case", "typeof", "void", "delete", "in", "instanceof", "new", "of", "await", "yield", "else", "do"
    )
    private val REGEX_PREFIX_CHARS = setOf(
        '(', '[', '{', ',', ';', '=', ':', '!', '?', '&', '|', '^', '~', '+', '-', '*', '%', '<', '>'
    )

    private fun isRegexStart(source: String, slashIndex: Int): Boolean {
        var j = slashIndex - 1
        while (j >= 0 && source[j].isWhitespace()) j--
        if (j < 0) return true
        val prev = source[j]
        if (prev in REGEX_PREFIX_CHARS) return true
        if (prev.isLetterOrDigit() || prev == '_' || prev == '$') {
            var start = j
            while (start > 0 && (source[start - 1].isLetterOrDigit() || source[start - 1] == '_' || source[start - 1] == '$')) {
                start--
            }
            val word = source.substring(start, j + 1)
            return word in REGEX_PREFIX_KEYWORDS
        }
        return false
    }

    private fun checkDelimiterBalance(
        label: String,
        source: String,
        errors: MutableList<String>,
        allowRegexLiterals: Boolean = false
    ) {
        var braceDepth = 0
        var parenDepth = 0
        var bracketDepth = 0
        var inSingle = false
        var inDouble = false
        var inTemplate = false
        var inLineComment = false
        var inBlockComment = false
        var escaped = false

        var i = 0
        while (i < source.length) {
            val c = source[i]
            val next = source.getOrNull(i + 1)

            if (inLineComment) {
                if (c == '\n') inLineComment = false
                i++
                continue
            }
            if (inBlockComment) {
                if (c == '*' && next == '/') {
                    inBlockComment = false
                    i += 2
                    continue
                }
                i++
                continue
            }
            if (escaped) {
                escaped = false
                i++
                continue
            }
            if ((inSingle || inDouble || inTemplate) && c == '\\') {
                escaped = true
                i++
                continue
            }
            if (!inDouble && !inTemplate && c == '\'') {
                inSingle = !inSingle
                i++
                continue
            }
            if (!inSingle && !inTemplate && c == '"') {
                inDouble = !inDouble
                i++
                continue
            }
            if (!inSingle && !inDouble && c == '`') {
                inTemplate = !inTemplate
                i++
                continue
            }
            if (inSingle || inDouble || inTemplate) {
                i++
                continue
            }
            if (c == '/' && next == '/') {
                inLineComment = true
                i += 2
                continue
            }
            if (c == '/' && next == '*') {
                inBlockComment = true
                i += 2
                continue
            }
            if (allowRegexLiterals && c == '/' && isRegexStart(source, i)) {
                var k = i + 1
                var inCharClass = false
                var regexClosed = false
                while (k < source.length) {
                    val rc = source[k]
                    if (rc == '\\') {
                        k += 2
                        continue
                    }
                    if (rc == '\n' || rc == '\r') {
                        break
                    }
                    if (rc == '[' && !inCharClass) {
                        inCharClass = true
                    } else if (rc == ']' && inCharClass) {
                        inCharClass = false
                    } else if (rc == '/' && !inCharClass) {
                        k++
                        while (k < source.length && source[k].isLetter()) k++
                        regexClosed = true
                        break
                    }
                    k++
                }
                if (regexClosed) {
                    i = k
                    continue
                }
            }

            when (c) {
                '{' -> braceDepth++
                '}' -> {
                    braceDepth--
                    if (braceDepth < 0) {
                        errors.add("$label: Unexpected closing '}'.")
                        return
                    }
                }
                '(' -> parenDepth++
                ')' -> {
                    parenDepth--
                    if (parenDepth < 0) {
                        errors.add("$label: Unexpected closing ')'.")
                        return
                    }
                }
                '[' -> bracketDepth++
                ']' -> {
                    bracketDepth--
                    if (bracketDepth < 0) {
                        errors.add("$label: Unexpected closing ']'.")
                        return
                    }
                }
            }
            i++
        }

        if (braceDepth != 0) errors.add("$label: Unbalanced curly braces '{' / '}' (delta=$braceDepth).")
        if (parenDepth != 0) errors.add("$label: Unbalanced parentheses '(' / ')' (delta=$parenDepth).")
        if (bracketDepth != 0) errors.add("$label: Unbalanced brackets '[' / ']' (delta=$bracketDepth).")
    }
}

/**
 * Room-backed snapshot version manager enabling incremental edits and safe version rollbacks.
 */
class ProjectVersionManager(
    private val dao: ProjectVersionDao? = null,
    private val onVersionSaved: (suspend (ProjectVersionEntity) -> Unit)? = null
) {
    private val inMemory = mutableMapOf<String, MutableList<ProjectVersionEntity>>()

    suspend fun saveSnapshot(
        conversationId: String,
        summary: String,
        files: List<GeneratedArtifactFile>,
        previewHtml: String?
    ): ProjectVersionEntity {
        val currentMax = dao?.getMaxVersionNumber(conversationId)
            ?: inMemory[conversationId]?.maxOfOrNull { it.versionNumber }
            ?: 0
        val entity = ProjectVersionEntity(
            id = UUID.randomUUID().toString(),
            conversationId = conversationId,
            versionNumber = currentMax + 1,
            summary = summary.take(160),
            filesJson = encodeFilesJson(files),
            previewHtml = previewHtml,
            createdAtEpochMs = System.currentTimeMillis()
        )
        dao?.insertVersion(entity)
        runCatching { onVersionSaved?.invoke(entity) }
        val list = inMemory.getOrPut(conversationId) { mutableListOf() }
        list.add(0, entity)
        return entity
    }

    suspend fun getVersions(conversationId: String): List<ProjectVersionEntity> =
        dao?.getVersionsForConversationOnce(conversationId)
            ?: inMemory[conversationId]?.toList().orEmpty()

    companion object {
        fun encodeFilesJson(files: List<GeneratedArtifactFile>): String {
            val arr = JSONArray()
            files.forEach { f ->
                arr.put(
                    JSONObject()
                        .put("path", f.path)
                        .put("language", f.language)
                        .put("content", f.content)
                )
            }
            return arr.toString()
        }

        fun decodeFilesJson(json: String?): List<GeneratedArtifactFile> {
            if (json.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(json)
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        if (obj.optString("type").startsWith("inline_", ignoreCase = true)) continue
                        val path = obj.optString("path")
                        if (path.isBlank()) continue
                        add(
                            GeneratedArtifactFile(
                                path = path,
                                language = obj.optString("language"),
                                content = obj.optString("content")
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}

/**
 * Manages the active Preview Pane workspace state, generated artifacts, framework validation,
 * version rollbacks, and live WebView runtime console errors.
 */
class ProjectWorkspaceManager(
    private val versionManager: ProjectVersionManager
) {
    private val _state = MutableStateFlow(ProjectWorkspaceState())
    val state: StateFlow<ProjectWorkspaceState> = _state.asStateFlow()

    suspend fun updateFromTurnOutput(
        conversationId: String,
        markdownResponse: String,
        files: List<GeneratedArtifactFile>,
        previewHtml: String?,
        validation: CodeValidationResult,
        summaryNote: String,
        targetFramework: TargetFramework = _state.value.targetFramework
    ) {
        val currentFiles = _state.value.files
        val patchResult = com.example.orchestration.ArtifactExtractor.applySurgicalPatches(
            existingFiles = currentFiles,
            markdown = markdownResponse
        )
        val mergedFiles = when {
            patchResult.appliedCount > 0 -> {
                // Merge any newly emitted full files with patched existing files
                val patchedMap = patchResult.updatedFiles.associateBy { it.path }.toMutableMap()
                files.forEach { incoming -> patchedMap[incoming.path] = incoming }
                patchedMap.values.toList()
            }
            files.isNotEmpty() -> {
                // Preserve untouched existing workspace files when a turn updates only a subset
                val existingMap = currentFiles.associateBy { it.path }.toMutableMap()
                files.forEach { incoming -> existingMap[incoming.path] = incoming }
                existingMap.values.toList()
            }
            else -> currentFiles
        }
        val effectiveFiles = if (mergedFiles.isNotEmpty()) mergedFiles else files
        val rebuiltHtml = if (patchResult.appliedCount > 0) {
            com.example.orchestration.ArtifactExtractor.rebuildPreviewHtmlFromFiles(effectiveFiles)
        } else {
            null
        }
        val svgFile = effectiveFiles.firstOrNull { it.language.equals("svg", ignoreCase = true) }
        val baseHtml = rebuiltHtml ?: previewHtml ?: if (files.isEmpty() && patchResult.appliedCount == 0) null else _state.value.previewHtml
        val effectivePreviewHtml = baseHtml ?: svgFile?.let {
            """
            <!DOCTYPE html><html><head><meta charset='utf-8'/>
            <meta name='viewport' content='width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no, viewport-fit=cover'/>
            <style>body{margin:0;background:#0a0d14;display:flex;align-items:center;justify-content:center;min-height:100dvh;}svg{max-width:100%;height:auto;}</style>
            </head><body>${it.content}</body></html>
            """.trimIndent()
        }

        val renderMode = when {
            effectivePreviewHtml != null && svgFile != null && baseHtml == null -> PreviewRenderMode.SVG
            effectivePreviewHtml != null -> PreviewRenderMode.LIVE_HTML
            effectiveFiles.isNotEmpty() -> PreviewRenderMode.CODE
            else -> PreviewRenderMode.MARKDOWN
        }

        val versionSummary = if (patchResult.appliedCount > 0) {
            "Patched ${patchResult.appliedCount} block(s) • $summaryNote"
        } else {
            summaryNote
        }

        var versionNumber = _state.value.activeVersionNumber
        if (effectiveFiles.isNotEmpty() || effectivePreviewHtml != null) {
            val saved = versionManager.saveSnapshot(
                conversationId = conversationId,
                summary = versionSummary,
                files = effectiveFiles,
                previewHtml = effectivePreviewHtml
            )
            versionNumber = saved.versionNumber
        }
        val versions = versionManager.getVersions(conversationId)

        val effectiveValidation = if (effectiveFiles.isNotEmpty() || effectivePreviewHtml != null) {
            FrameworkTemplateRegistry.validateForFramework(targetFramework, effectiveFiles, effectivePreviewHtml)
        } else {
            validation
        }

        _state.update {
            it.copy(
                conversationId = conversationId,
                targetFramework = targetFramework,
                files = effectiveFiles,
                selectedFilePath = it.selectedFilePath?.takeIf { sel -> effectiveFiles.any { f -> f.path == sel } }
                    ?: effectiveFiles.firstOrNull()?.path,
                previewHtml = effectivePreviewHtml,
                markdownSummary = markdownResponse,
                renderMode = renderMode,
                codeValidation = effectiveValidation,
                versions = versions,
                activeVersionNumber = versionNumber,
                runtimeConsoleErrors = emptyList(),
                refreshNonce = it.refreshNonce + 1
            )
        }
    }

    suspend fun loadForConversation(conversationId: String?, latestMarkdown: String? = null) {
        if (conversationId == null) {
            _state.value = ProjectWorkspaceState(targetFramework = _state.value.targetFramework)
            return
        }
        val versions = versionManager.getVersions(conversationId)
        val latest = versions.firstOrNull()
        val files = ProjectVersionManager.decodeFilesJson(latest?.filesJson)
        val validation = if (files.isNotEmpty() || latest?.previewHtml != null) {
            FrameworkTemplateRegistry.validateForFramework(_state.value.targetFramework, files, latest?.previewHtml)
        } else null
        val renderMode = when {
            latest?.previewHtml != null -> PreviewRenderMode.LIVE_HTML
            files.isNotEmpty() -> PreviewRenderMode.CODE
            !latestMarkdown.isNullOrBlank() -> PreviewRenderMode.MARKDOWN
            else -> PreviewRenderMode.MARKDOWN
        }
        _state.update {
            it.copy(
                conversationId = conversationId,
                files = files,
                selectedFilePath = files.firstOrNull()?.path,
                previewHtml = latest?.previewHtml,
                markdownSummary = latestMarkdown,
                renderMode = renderMode,
                codeValidation = validation,
                versions = versions,
                activeVersionNumber = latest?.versionNumber ?: 0,
                runtimeConsoleErrors = emptyList(),
                refreshNonce = it.refreshNonce + 1
            )
        }
    }

    fun switchTargetFramework(newFramework: TargetFramework, clearExistingArtifacts: Boolean = false) {
        _state.update { current ->
            if (clearExistingArtifacts) {
                current.copy(
                    targetFramework = newFramework,
                    files = emptyList(),
                    selectedFilePath = null,
                    previewHtml = null,
                    renderMode = PreviewRenderMode.MARKDOWN,
                    codeValidation = null,
                    runtimeConsoleErrors = emptyList(),
                    refreshNonce = current.refreshNonce + 1
                )
            } else {
                val revalidated = if (current.files.isNotEmpty() || current.previewHtml != null) {
                    FrameworkTemplateRegistry.validateForFramework(newFramework, current.files, current.previewHtml)
                } else {
                    current.codeValidation
                }
                current.copy(
                    targetFramework = newFramework,
                    codeValidation = revalidated
                )
            }
        }
    }

    fun selectFile(path: String) {
        _state.update { it.copy(selectedFilePath = path) }
    }

    fun updateFileContent(path: String, newContent: String) {
        _state.update { current ->
            val updatedFiles = current.files.map { file ->
                if (file.path == path) file.copy(content = newContent) else file
            }
            val rebuiltHtml = com.example.orchestration.ArtifactExtractor.rebuildPreviewHtmlFromFiles(updatedFiles)
                ?: current.previewHtml
            val validation = if (updatedFiles.isNotEmpty() || rebuiltHtml != null) {
                FrameworkTemplateRegistry.validateForFramework(current.targetFramework, updatedFiles, rebuiltHtml)
            } else {
                current.codeValidation
            }
            current.copy(
                files = updatedFiles,
                previewHtml = rebuiltHtml,
                codeValidation = validation,
                runtimeConsoleErrors = emptyList(),
                refreshNonce = current.refreshNonce + 1
            )
        }
    }

    fun recordRuntimeError(errorMessage: String) {
        val cleaned = errorMessage.trim().take(360)
        if (cleaned.isEmpty()) return
        _state.update { current ->
            if (cleaned in current.runtimeConsoleErrors) current
            else current.copy(runtimeConsoleErrors = (current.runtimeConsoleErrors + cleaned).takeLast(20))
        }
    }

    fun clearRuntimeErrors() {
        _state.update { it.copy(runtimeConsoleErrors = emptyList()) }
    }

    fun triggerRefresh() {
        _state.update { it.copy(runtimeConsoleErrors = emptyList(), refreshNonce = it.refreshNonce + 1) }
    }

    fun rollbackToVersion(versionId: String) {
        val target = _state.value.versions.find { it.id == versionId } ?: return
        val files = ProjectVersionManager.decodeFilesJson(target.filesJson)
        val validation = FrameworkTemplateRegistry.validateForFramework(_state.value.targetFramework, files, target.previewHtml)
        _state.update {
            it.copy(
                files = files,
                selectedFilePath = files.firstOrNull()?.path,
                previewHtml = target.previewHtml,
                renderMode = if (target.previewHtml != null) PreviewRenderMode.LIVE_HTML else PreviewRenderMode.CODE,
                codeValidation = validation,
                activeVersionNumber = target.versionNumber,
                runtimeConsoleErrors = emptyList(),
                refreshNonce = it.refreshNonce + 1
            )
        }
    }
}
