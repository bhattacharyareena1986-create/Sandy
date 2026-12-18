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

    private fun buildPreviewHtml(html: String?, css: String?, js: String?): String? {
        if (html == null) return null
        val hasFullDoc = "<html" in html.lowercase() || "<!doctype" in html.lowercase()
        if (hasFullDoc && css == null && js == null) return html

        return buildString {
            if (!hasFullDoc) {
                appendLine("<!DOCTYPE html><html><head><meta charset='utf-8'/>")
                appendLine("<meta name='viewport' content='width=device-width, initial-scale=1'/>")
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
