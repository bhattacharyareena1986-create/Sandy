package com.example.orchestration

import com.example.data.models.GeneratedArtifactFile

/**
 * Extracts structured code artifacts and runnable HTML previews from model Markdown responses.
 */
object ArtifactExtractor {

    private val FENCE_REGEX = Regex("```([a-zA-Z0-9_+#.-]*)\\s*\\n([\\s\\S]*?)```")
    private val FILE_COMMENT_REGEX = Regex(
        "^(?://|#|<!--|/\\*)\\s*(?:file:\\s*)?([a-zA-Z0-9_./-]+\\.[a-zA-Z0-9]+)(?:\\s*-->|\\s*\\*/)?\\s*$"
    )

    data class ExtractedOutput(
        val artifacts: List<GeneratedArtifactFile>,
        val previewHtml: String?
    )

    fun extract(markdown: String): ExtractedOutput {
        val artifacts = mutableListOf<GeneratedArtifactFile>()
        var htmlBlock: String? = null
        var cssBlock: String? = null
        var jsBlock: String? = null

        FENCE_REGEX.findAll(markdown).forEachIndexed { index, match ->
            val rawLang = match.groupValues[1].trim().lowercase().ifBlank { "txt" }
            val body = match.groupValues[2].trimEnd()
            if (body.isBlank()) return@forEachIndexed

            val lines = body.lines()
            val firstLineMatch = lines.firstOrNull()?.trim()?.let { FILE_COMMENT_REGEX.find(it) }
            val path = if (firstLineMatch != null) {
                firstLineMatch.groupValues[1]
            } else {
                defaultFileName(rawLang, index + 1)
            }
            val cleanContent = if (firstLineMatch != null) {
                lines.drop(1).joinToString("\n").trimStart('\n')
            } else {
                body
            }

            artifacts.add(
                GeneratedArtifactFile(
                    path = path,
                    language = rawLang,
                    content = cleanContent
                )
            )

            when (rawLang) {
                "html", "htm" -> if (htmlBlock == null) htmlBlock = cleanContent
                "css" -> if (cssBlock == null) cssBlock = cleanContent
                "js", "javascript" -> if (jsBlock == null) jsBlock = cleanContent
            }
        }

        val previewHtml = buildPreviewHtml(htmlBlock, cssBlock, jsBlock)
        return ExtractedOutput(artifacts = artifacts, previewHtml = previewHtml)
    }

    data class SearchReplacePatch(
        val filePath: String?,
        val searchBlock: String,
        val replaceBlock: String
    )

    data class PatchApplyResult(
        val updatedFiles: List<GeneratedArtifactFile>,
        val appliedCount: Int,
        val failedCount: Int,
        val failedReasons: List<String>
    )

    private val SEARCH_REPLACE_REGEX = Regex(
        "(?:(?://|#|<!--|/\\*|\\*\\*?)\\s*(?:file:\\s*)?([a-zA-Z0-9_./-]+\\.[a-zA-Z0-9]+)(?:\\s*-->|\\s*\\*/|\\*\\*?)?\\s*\\n)?" +
            "<<<<<<<\\s*SEARCH\\r?\\n([\\s\\S]*?)\\r?\\n=======\\r?\\n([\\s\\S]*?)\\r?\\n>>>>>>>\\s*REPLACE"
    )

    fun extractPatches(markdown: String): List<SearchReplacePatch> {
        val patches = mutableListOf<SearchReplacePatch>()
        SEARCH_REPLACE_REGEX.findAll(markdown).forEach { match ->
            val path = match.groupValues[1].trim().takeIf { it.isNotEmpty() }
            val search = match.groupValues[2]
            val replace = match.groupValues[3]
            if (search.isNotEmpty()) {
                patches.add(SearchReplacePatch(filePath = path, searchBlock = search, replaceBlock = replace))
            }
        }
        return patches
    }

    fun applySurgicalPatches(
        existingFiles: List<GeneratedArtifactFile>,
        markdown: String
    ): PatchApplyResult {
        val patches = extractPatches(markdown)
        if (patches.isEmpty() || existingFiles.isEmpty()) {
            return PatchApplyResult(existingFiles, appliedCount = 0, failedCount = 0, failedReasons = emptyList())
        }
        val mutable = existingFiles.toMutableList()
        var applied = 0
        var failed = 0
        val reasons = mutableListOf<String>()

        for (patch in patches) {
            val targetIdx = when {
                patch.filePath != null -> {
                    val byExact = mutable.indexOfFirst { it.path.equals(patch.filePath, ignoreCase = true) }
                    if (byExact >= 0) byExact else mutable.indexOfFirst { it.path.endsWith("/${patch.filePath}", ignoreCase = true) }
                }
                else -> mutable.indexOfFirst { it.content.contains(patch.searchBlock) }
            }
            if (targetIdx < 0) {
                // Fallback: locate any existing file containing the search snippet verbatim
                val fallbackIdx = mutable.indexOfFirst { it.content.contains(patch.searchBlock) }
                if (fallbackIdx < 0) {
                    failed++
                    reasons.add("Target block not found${patch.filePath?.let { " in $it" }.orEmpty()}")
                    continue
                }
                val target = mutable[fallbackIdx]
                mutable[fallbackIdx] = target.copy(content = target.content.replaceFirst(patch.searchBlock, patch.replaceBlock))
                applied++
                continue
            }
            val target = mutable[targetIdx]
            if (target.content.contains(patch.searchBlock)) {
                mutable[targetIdx] = target.copy(content = target.content.replaceFirst(patch.searchBlock, patch.replaceBlock))
                applied++
            } else {
                // Try normalized line-ending match (\r\n -> \n)
                val normContent = target.content.replace("\r\n", "\n")
                val normSearch = patch.searchBlock.replace("\r\n", "\n")
                if (normContent.contains(normSearch)) {
                    mutable[targetIdx] = target.copy(content = normContent.replaceFirst(normSearch, patch.replaceBlock.replace("\r\n", "\n")))
                    applied++
                } else {
                    failed++
                    reasons.add("SEARCH snippet did not match ${target.path}")
                }
            }
        }
        return PatchApplyResult(
            updatedFiles = mutable,
            appliedCount = applied,
            failedCount = failed,
            failedReasons = reasons
        )
    }

    fun rebuildPreviewHtmlFromFiles(files: List<GeneratedArtifactFile>): String? {
        val html = files.firstOrNull { it.language.lowercase() in setOf("html", "htm") }?.content
        val css = files.firstOrNull { it.language.lowercase() == "css" }?.content
        val js = files.firstOrNull { it.language.lowercase() in setOf("js", "javascript") }?.content
        return buildPreviewHtml(html, css, js)
    }

    private fun buildPreviewHtml(html: String?, css: String?, js: String?): String? {
        if (html == null) return null
        val hasFullDoc = "<html" in html.lowercase() || "<!doctype" in html.lowercase()
        if (hasFullDoc && css == null && js == null) return html

        return buildString {
            if (!hasFullDoc) {
                appendLine("<!DOCTYPE html><html><head><meta charset='utf-8'/>")
                appendLine("<meta name='viewport' content='width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no, viewport-fit=cover'/>")
                if (!css.isNullOrBlank()) {
                    appendLine("<style>$css</style>")
                }
                appendLine("</head><body>")
                appendLine(html)
                if (!js.isNullOrBlank()) {
                    appendLine("<script>$js</script>")
                }
                appendLine("</body></html>")
            } else {
                append(html)
            }
        }
    }

    private fun defaultFileName(lang: String, index: Int): String = when (lang) {
        "kotlin", "kt" -> "src/Main_$index.kt"
        "java" -> "src/Main_$index.java"
        "python", "py" -> "script_$index.py"
        "html", "htm" -> if (index == 1) "index.html" else "page_$index.html"
        "css" -> "styles.css"
        "js", "javascript" -> "app.js"
        "ts", "typescript" -> "index_$index.ts"
        "json" -> "config_$index.json"
        "sql" -> "query_$index.sql"
        "xml" -> "layout_$index.xml"
        else -> "artifact_$index.$lang"
    }
}
