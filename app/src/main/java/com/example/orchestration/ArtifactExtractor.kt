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
        val htmlBlocks = mutableListOf<String>()
        val cssArtifacts = mutableListOf<GeneratedArtifactFile>()
        val jsArtifacts = mutableListOf<GeneratedArtifactFile>()
        val usedCounts = mutableMapOf<String, Int>()

        FENCE_REGEX.findAll(markdown).forEachIndexed { index, match ->
            val rawLang = match.groupValues[1].trim().lowercase().ifBlank { "txt" }
            val body = match.groupValues[2].trimEnd()
            if (body.isBlank()) return@forEachIndexed

            val lines = body.lines()
            val firstLineMatch = lines.firstOrNull()?.trim()?.let { FILE_COMMENT_REGEX.find(it) }
            val path = if (firstLineMatch != null) {
                firstLineMatch.groupValues[1]
            } else {
                val langKey = canonicalLangKey(rawLang)
                val langOccurrence = (usedCounts[langKey] ?: 0) + 1
                usedCounts[langKey] = langOccurrence
                defaultFileName(rawLang, index + 1, langOccurrence)
            }
            val cleanContent = if (firstLineMatch != null) {
                lines.drop(1).joinToString("\n").trimStart('\n')
            } else {
                body
            }

            val artifact = GeneratedArtifactFile(
                path = path,
                language = rawLang,
                content = cleanContent
            )
            artifacts.add(artifact)

            when (rawLang) {
                "html", "htm" -> htmlBlocks.add(cleanContent)
                "css" -> cssArtifacts.add(artifact)
                "js", "javascript" -> jsArtifacts.add(artifact)
            }
        }

        val previewHtml = buildPreviewHtml(
            html = htmlBlocks.firstOrNull(),
            cssArtifacts = cssArtifacts,
            jsArtifacts = jsArtifacts
        )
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
        val cssArtifacts = files.filter { it.language.lowercase() == "css" }
        val jsArtifacts = files.filter { it.language.lowercase() in setOf("js", "javascript") }
        return buildPreviewHtml(html = html, cssArtifacts = cssArtifacts, jsArtifacts = jsArtifacts)
    }

    internal fun buildPreviewHtml(
        html: String?,
        cssList: List<String>,
        jsList: List<String>
    ): String? = buildPreviewHtml(
        html = html,
        cssArtifacts = cssList.mapIndexed { i, content ->
            GeneratedArtifactFile(
                path = if (i == 0) "styles.css" else "styles_${i + 1}.css",
                language = "css",
                content = content
            )
        },
        jsArtifacts = jsList.mapIndexed { i, content ->
            GeneratedArtifactFile(
                path = if (i == 0) "app.js" else "app_${i + 1}.js",
                language = "js",
                content = content
            )
        }
    )

    private val LOCAL_LINK_CSS_REGEX = Regex(
        """<link\b[^>]*rel\s*=\s*["']stylesheet["'][^>]*href\s*=\s*["']([^"']+\.css(?:\?[^"']*)?)["'][^>]*>|<link\b[^>]*href\s*=\s*["']([^"']+\.css(?:\?[^"']*)?)["'][^>]*rel\s*=\s*["']stylesheet["'][^>]*>""",
        RegexOption.IGNORE_CASE
    )
    private val LOCAL_SCRIPT_JS_REGEX = Regex(
        """<script\b[^>]*src\s*=\s*["']([^"']+\.(?:m?js)(?:\?[^"']*)?)["'][^>]*>\s*</script>""",
        RegexOption.IGNORE_CASE
    )
    private val HEAD_CLOSE_REGEX = Regex("</head\\s*>", RegexOption.IGNORE_CASE)
    private val BODY_CLOSE_REGEX = Regex("</body\\s*>", RegexOption.IGNORE_CASE)
    private val HTML_CLOSE_REGEX = Regex("</html\\s*>", RegexOption.IGNORE_CASE)
    private val DOCTYPE_REGEX = Regex("<!doctype\\b[^>]*>", RegexOption.IGNORE_CASE)

    private fun normalizeLocalRef(ref: String): String =
        ref.substringBefore('?').substringBefore('#').removePrefix("./").trimStart('/').lowercase()

    private fun findMatchingArtifact(
        ref: String,
        artifacts: List<GeneratedArtifactFile>
    ): GeneratedArtifactFile? {
        if (ref.startsWith("http://", ignoreCase = true) ||
            ref.startsWith("https://", ignoreCase = true) ||
            ref.startsWith("//")
        ) {
            return null
        }
        val norm = normalizeLocalRef(ref)
        val baseName = norm.substringAfterLast('/')
        return artifacts.firstOrNull { normalizeLocalRef(it.path) == norm }
            ?: artifacts.firstOrNull { normalizeLocalRef(it.path).substringAfterLast('/') == baseName }
    }

    private fun buildPreviewHtml(
        html: String?,
        cssArtifacts: List<GeneratedArtifactFile>,
        jsArtifacts: List<GeneratedArtifactFile>
    ): String? {
        if (html == null) return null
        val nonBlankCss = cssArtifacts.filter { it.content.isNotBlank() }
        val nonBlankJs = jsArtifacts.filter { it.content.isNotBlank() }
        val hasFullDoc = "<html" in html.lowercase() || "<!doctype" in html.lowercase()
        if (hasFullDoc && nonBlankCss.isEmpty() && nonBlankJs.isEmpty()) return html

        if (!hasFullDoc) {
            return buildString {
                appendLine("<!DOCTYPE html><html><head><meta charset='utf-8'/>")
                appendLine("<meta name='viewport' content='width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no, viewport-fit=cover'/>")
                nonBlankCss.forEach { css ->
                    appendLine("<style data-file='${css.path}'>\n${css.content}\n</style>")
                }
                appendLine("</head><body>")
                appendLine(html)
                nonBlankJs.forEach { js ->
                    appendLine("<script data-file='${js.path}'>\n${js.content}\n</script>")
                }
                appendLine("</body></html>")
            }
        }

        val inlinedPaths = mutableSetOf<String>()
        var doc = html.trimStart('\uFEFF', ' ', '\t', '\r', '\n')

        doc = LOCAL_LINK_CSS_REGEX.replace(doc) { match ->
            val href = match.groupValues[1].ifBlank { match.groupValues[2] }
            val matched = findMatchingArtifact(href, nonBlankCss)
            if (matched != null) {
                inlinedPaths.add(matched.path)
                "<style data-file='${matched.path}'>\n${matched.content}\n</style>"
            } else {
                match.value
            }
        }

        doc = LOCAL_SCRIPT_JS_REGEX.replace(doc) { match ->
            val src = match.groupValues[1]
            val matched = findMatchingArtifact(src, nonBlankJs)
            if (matched != null) {
                inlinedPaths.add(matched.path)
                "<script data-file='${matched.path}'>\n${matched.content}\n</script>"
            } else {
                match.value
            }
        }

        val extraCss = nonBlankCss.filter { css ->
            css.path !in inlinedPaths && !doc.contains(css.content.trim())
        }
        val extraJs = nonBlankJs.filter { js ->
            js.path !in inlinedPaths && !doc.contains(js.content.trim())
        }

        if (extraCss.isNotEmpty()) {
            val cssTags = extraCss.joinToString("\n") { css ->
                "<style data-file='${css.path}'>\n${css.content}\n</style>"
            }
            val headCloseMatch = HEAD_CLOSE_REGEX.find(doc)
            doc = if (headCloseMatch != null) {
                doc.substring(0, headCloseMatch.range.first) +
                    cssTags + "\n" +
                    doc.substring(headCloseMatch.range.first)
            } else {
                val doctypeMatch = DOCTYPE_REGEX.find(doc)
                if (doctypeMatch != null) {
                    doc.substring(0, doctypeMatch.range.last + 1) +
                        "\n$cssTags" +
                        doc.substring(doctypeMatch.range.last + 1)
                } else {
                    "$cssTags\n$doc"
                }
            }
        }

        if (extraJs.isNotEmpty()) {
            val jsTags = extraJs.joinToString("\n") { js ->
                "<script data-file='${js.path}'>\n${js.content}\n</script>"
            }
            val bodyCloseMatch = BODY_CLOSE_REGEX.find(doc)
            val htmlCloseMatch = HTML_CLOSE_REGEX.find(doc)
            doc = when {
                bodyCloseMatch != null ->
                    doc.substring(0, bodyCloseMatch.range.first) +
                        jsTags + "\n" +
                        doc.substring(bodyCloseMatch.range.first)
                htmlCloseMatch != null ->
                    doc.substring(0, htmlCloseMatch.range.first) +
                        jsTags + "\n" +
                        doc.substring(htmlCloseMatch.range.first)
                else -> "$doc\n$jsTags"
            }
        }

        return doc
    }

    private fun canonicalLangKey(lang: String): String = when (lang) {
        "htm" -> "html"
        "javascript" -> "js"
        "typescript" -> "ts"
        "kt" -> "kotlin"
        "py" -> "python"
        else -> lang
    }

    private fun defaultFileName(lang: String, index: Int, langOccurrence: Int = index): String = when (lang) {
        "kotlin", "kt" -> "src/Main_$index.kt"
        "java" -> "src/Main_$index.java"
        "python", "py" -> "script_$index.py"
        "html", "htm" -> if (langOccurrence == 1) "index.html" else "page_$langOccurrence.html"
        "css" -> if (langOccurrence == 1) "styles.css" else "styles_$langOccurrence.css"
        "js", "javascript" -> if (langOccurrence == 1) "app.js" else "app_$langOccurrence.js"
        "ts", "typescript" -> if (langOccurrence == 1) "index.ts" else "index_$langOccurrence.ts"
        "json" -> "config_$index.json"
        "sql" -> "query_$index.sql"
        "xml" -> "layout_$index.xml"
        else -> "artifact_$index.$lang"
    }
}
