package com.example.multimodal.video

/**
 * Strips structural prompt/script markers (`[SCENE 1 — OPENING]`, `Ch.1 • ...`,
 * `Resolution & Outro`, `VISUAL & AUDIO DIRECTION`, markdown tokens) before text
 * reaches TextToSpeech or on-screen subtitle overlays.
 */
object NarrationSanitizer {

    private val bracketHeaderRegex = Regex(
        """\[(?:\s*(?:SCENE|ACT|SHOT|CHAPTER|CH\.?|BEAT|VISUAL|AUDIO|CAMERA|SFX|MUSIC|DIRECTOR|OPENING|OUTRO)[^\]]*)\]""",
        RegexOption.IGNORE_CASE
    )
    private val parenChapterRegex = Regex(
        """(?i)\(\s*(?:Ch\.?|Chapter|Scene)\s*\d+(?:\s*/\s*\d+)?\s*\)\s*[•·\-—:|]*\s*"""
    )
    private val chapterPrefixRegex = Regex(
        """(?i)\b(?:Ch\.|Chapter)\s*\d+\s*[•·\-—:|]*\s*"""
    )
    private val scenePrefixRegex = Regex(
        """(?i)\bScene\s*\d+\s*(?:/\s*\d+)?\s*[•·\-—:|]*\s*"""
    )
    private val directionLabelRegex = Regex(
        """(?i)\b(?:VISUAL\s*&\s*AUDIO\s*DIRECTION|AUDIO\s*DIRECTION|VISUAL\s*DIRECTION|OPENING\s+ESTABLISHING\s+SHOT|RESOLUTION\s*&\s*OUTRO|VOICEOVER\s*:|NARRATION\s*:|SUBTITLE\s*:)\s*"""
    )
    private val markdownHeadingRegex = Regex("""(?:^|\s)#{1,6}\s+""")
    private val markdownTokenRegex = Regex("""(\*\*|__|~~|`|(?<!\w)\*(?!\s)|(?<!\s)\*(?!\w))""")
    private val doublePunctuationRegex = Regex("""([.!?])\1+""")
    private val multiWhitespaceRegex = Regex("""\s+""")
    private val spaceBeforePunctRegex = Regex("""\s+([,.!?;:])""")
    private val leadingJunkRegex = Regex("""^[\s•·\-—|:;,."']+""")
    private val trailingJunkRegex = Regex("""[\s•·\-—|:]+$""")

    fun sanitizeCore(raw: String): String {
        if (raw.isBlank()) return ""
        var text = raw
            .replace("\r\n", " ")
            .replace('\n', ' ')
        text = bracketHeaderRegex.replace(text, " ")
        text = directionLabelRegex.replace(text, " ")
        text = parenChapterRegex.replace(text, " ")
        text = chapterPrefixRegex.replace(text, " ")
        text = scenePrefixRegex.replace(text, " ")
        text = markdownHeadingRegex.replace(text, " ")
        text = markdownTokenRegex.replace(text, "")
        text = text.replace("—", " - ").replace("•", " ")
        text = doublePunctuationRegex.replace(text, "$1")
        text = spaceBeforePunctRegex.replace(text, "$1")
        text = multiWhitespaceRegex.replace(text, " ").trim()
        text = leadingJunkRegex.replace(text, "")
        text = trailingJunkRegex.replace(text, "")
        return text.trim()
    }

    /**
     * Strips `[SCENE ...]`, `SCENE 1/6`, `(Ch.1)`, `Ch.1 •`, markdown (`**`, `#`, `` ` ``),
     * and double punctuation so TTS speaks natural, clean prose.
     */
    fun cleanNarrationForSpeech(text: String): String = sanitizeCore(text)

    fun sanitizeForSpeech(raw: String, maxChars: Int = 260): String {
        val cleaned = cleanNarrationForSpeech(raw)
        if (cleaned.isEmpty()) return ""
        return trimAtWordBoundary(cleaned, maxChars)
    }

    fun sanitizeForSubtitle(raw: String, maxChars: Int = 110): String {
        val cleaned = sanitizeCore(raw)
        if (cleaned.isEmpty()) return ""
        return trimAtWordBoundary(cleaned, maxChars)
    }

    private fun trimAtWordBoundary(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        val slice = text.substring(0, maxChars)
        val lastSpace = slice.lastIndexOf(' ')
        val cut = if (lastSpace >= maxChars / 2) slice.substring(0, lastSpace) else slice
        return trailingJunkRegex.replace(cut, "").trim()
    }
}
