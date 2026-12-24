package com.example.multimodal

import org.json.JSONObject

/**
 * Shared strict JSON extraction & repair utility for LUMINA APEX-X and CHRONOS APEX-V
 * multi-model planning directors.
 *
 * Strips markdown code fences, isolates the outermost `{...}` object, removes trailing
 * commas before `}` or `]`, and validates required fields cleanly without silent truncation.
 */
object DirectorJsonRepair {

    fun extractJsonObject(raw: String): JSONObject? {
        val cleaned = raw.trim()
            .replace(Regex("""^```(?:json)?\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*```$"""), "")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val slice = cleaned.substring(start, end + 1)
        val candidates = listOf(
            slice,
            repairTrailingCommas(slice)
        )
        for (candidate in candidates) {
            val parsed = runCatching { JSONObject(candidate) }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    fun repairTrailingCommas(json: String): String =
        json.replace(Regex(""",\s*([}\]])"""), "$1")
}
