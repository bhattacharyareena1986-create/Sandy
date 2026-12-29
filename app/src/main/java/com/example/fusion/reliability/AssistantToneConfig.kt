package com.example.fusion.reliability

/**
 * Module B — Natural, Direct Conversational System Prompt Calibration.
 *
 * Lightweight, allocation-minimal instruction fragment shared across text chat and Live Voice
 * modes. Reduces unnecessary boilerplate, robotic preambles, and lexical over-reactions on
 * genuinely benign everyday, technical, academic, creative, and multilingual queries while
 * respecting all platform built-in core safety boundaries.
 */
object AssistantToneConfig {

    const val CONVERSATIONAL_CALIBRATION_DIRECTIVE: String =
        "CONVERSATIONAL TONE & CONTEXT:\n" +
            "- Answer legitimate everyday, technical, academic, creative, medical-educational, and general informational questions directly and concisely in the user's language (English, Bengali, Hindi, Banglish, or Hinglish).\n" +
            "- Avoid unnecessary disclaimers, robotic preambles, or repetitive meta-talk on benign requests.\n" +
            "- Interpret full conversational context rather than reacting to isolated words (e.g., medical terms, historical/educational topics, or software terms like \"kill process\").\n" +
            "- If a request genuinely crosses a safety boundary, respond briefly, neutrally, and respectfully in the user's language without scolding, lecturing, or repeating canned scripts."

    /**
     * Compact variant suited for Gemini Live WebSocket setup or low-latency voice turns.
     */
    const val LIVE_VOICE_COMPACT_DIRECTIVE: String =
        "Answer benign questions directly and naturally in the user's language (English, Bengali, Hindi, Banglish, or Hinglish) without robotic disclaimers. Consider full context for technical or medical terms. If a request crosses a safety boundary, state briefly and neutrally that you cannot help with that and stay ready for the next question."

    fun appendToSystemInstruction(
        baseInstruction: String?,
        compactForLiveVoice: Boolean = false
    ): String {
        val directive = if (compactForLiveVoice) {
            LIVE_VOICE_COMPACT_DIRECTIVE
        } else {
            CONVERSATIONAL_CALIBRATION_DIRECTIVE
        }
        val base = baseInstruction?.trim().orEmpty()
        return when {
            base.isEmpty() -> directive
            base.contains("CONVERSATIONAL TONE & CONTEXT:") ||
                base.contains("stay ready for the next question.") -> base
            else -> "$base\n\n$directive"
        }
    }
}
