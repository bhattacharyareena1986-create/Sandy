package com.example.audio

import android.content.Context
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Pillar 1 — Proactive Human-Like Multilingual Live Voice State Machine.
 *
 * - Supports natural Bengali (`bn-IN`), Hindi (`hi-IN`), and English (`en-IN`) auto-switching
 *   via [PlaygroundReadAloudEngine.detectPreferredLocale].
 * - Opt-in silence check-in (default ON, 15s idle window) with a strict anti-spam cap of
 *   [MAX_CONSECUTIVE_NUDGES] = 2 per silence stretch before returning silently to passive [LISTENING].
 * - Recognizes instant user pause phrases across EN / BN / Banglish / HI / Hinglish.
 * - Reuses [PlaygroundReadAloudEngine.sanitizeMarkdownForSpeech] and
 *   [PlaygroundReadAloudEngine.splitIntoSentences] for natural fast-start prosody.
 * - Enforces echo-free half-duplex mic guard via `AudioManager.MODE_IN_COMMUNICATION` and
 *   [POST_SPEECH_TAIL_GUARD_MS] = 250ms.
 */
enum class ProactiveVoiceState {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING,
    PROACTIVE_WAIT,
    PAUSED_BY_USER
}

data class ProactiveVoiceSnapshot(
    val state: ProactiveVoiceState = ProactiveVoiceState.IDLE,
    val proactiveCheckInEnabled: Boolean = true,
    val detectedLanguageTag: String = "en-IN",
    val consecutiveNudges: Int = 0,
    val silenceTimeoutMs: Long = ProactiveVoiceController.DEFAULT_SILENCE_TIMEOUT_MS,
    val lastCheckInPrompt: String? = null
) {
    val languageBadge: String
        get() = when {
            detectedLanguageTag.startsWith("bn", ignoreCase = true) -> "Auto: BN"
            detectedLanguageTag.startsWith("hi", ignoreCase = true) -> "Auto: HI"
            else -> "Auto: EN"
        }
}

class ProactiveVoiceController(
    private val silenceTimeoutMs: Long = DEFAULT_SILENCE_TIMEOUT_MS,
    private val tailGuardMs: Long = POST_SPEECH_TAIL_GUARD_MS,
    private val maxConsecutiveNudges: Int = MAX_CONSECUTIVE_NUDGES,
    private val onTriggerProactiveCheckIn: (text: String, localeTag: String) -> Unit = { _, _ -> },
    private val onResumeListening: () -> Unit = {}
) {
    private val _snapshot = MutableStateFlow(
        ProactiveVoiceSnapshot(silenceTimeoutMs = silenceTimeoutMs)
    )
    val snapshot: StateFlow<ProactiveVoiceSnapshot> = _snapshot.asStateFlow()

    private var silenceJob: Job? = null
    private var tailGuardJob: Job? = null
    private var audioManager: AudioManager? = null
    private var previousAudioMode: Int? = null
    private var activeScope: CoroutineScope? = null

    fun attachScope(scope: CoroutineScope) {
        activeScope = scope
    }

    /**
     * Switches audio routing into communication mode (hardware AEC when supported on device).
     * Always pair with [releaseAudioRouting] in `onStop` / `onDispose`.
     */
    fun engageCommunicationAudioMode(context: Context) {
        runCatching {
            val mgr = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (audioManager == null) {
                audioManager = mgr
                previousAudioMode = mgr.mode
            }
            if (mgr.mode != AudioManager.MODE_IN_COMMUNICATION) {
                mgr.mode = AudioManager.MODE_IN_COMMUNICATION
            }
        }
    }

    fun releaseAudioRouting() {
        cancelTimers()
        val mgr = audioManager
        val prev = previousAudioMode
        if (mgr != null && prev != null) {
            runCatching { mgr.mode = prev }
        }
        audioManager = null
        previousAudioMode = null
        _snapshot.update { it.copy(state = ProactiveVoiceState.IDLE, consecutiveNudges = 0) }
    }

    fun setProactiveCheckInEnabled(enabled: Boolean) {
        _snapshot.update { it.copy(proactiveCheckInEnabled = enabled) }
        if (!enabled) {
            silenceJob?.cancel()
            silenceJob = null
            if (_snapshot.value.state == ProactiveVoiceState.PROACTIVE_WAIT) {
                _snapshot.update { it.copy(state = ProactiveVoiceState.LISTENING) }
            }
        } else if (_snapshot.value.state == ProactiveVoiceState.LISTENING) {
            scheduleSilenceCheckInIfEligible()
        }
    }

    fun toggleProactiveCheckIn(): Boolean {
        val next = !_snapshot.value.proactiveCheckInEnabled
        setProactiveCheckInEnabled(next)
        return next
    }

    fun onUserSpeechDetected(rawText: String): Boolean {
        cancelTimers()
        val locale = PlaygroundReadAloudEngine.detectPreferredLocale(rawText)
        val langTag = locale.toLanguageTag().ifBlank { "en-IN" }

        if (isPausePhrase(rawText)) {
            _snapshot.update {
                it.copy(
                    state = ProactiveVoiceState.PAUSED_BY_USER,
                    detectedLanguageTag = langTag,
                    consecutiveNudges = 0
                )
            }
            return true // Handled as pause command
        }

        _snapshot.update {
            it.copy(
                state = ProactiveVoiceState.THINKING,
                detectedLanguageTag = langTag,
                consecutiveNudges = 0,
                lastCheckInPrompt = null
            )
        }
        return false
    }

    fun onAssistantThinking() {
        cancelTimers()
        _snapshot.update { it.copy(state = ProactiveVoiceState.THINKING) }
    }

    fun onAssistantSpeechStarted(sampleText: String? = null) {
        cancelTimers()
        val updatedLang = if (!sampleText.isNullOrBlank()) {
            PlaygroundReadAloudEngine.detectPreferredLocale(sampleText).toLanguageTag()
        } else {
            _snapshot.value.detectedLanguageTag
        }
        _snapshot.update {
            it.copy(
                state = ProactiveVoiceState.SPEAKING,
                detectedLanguageTag = updatedLang
            )
        }
    }

    /**
     * Called when TTS finishes or errors. Enforces a strict [POST_SPEECH_TAIL_GUARD_MS] (250ms)
     * quiet tail before resuming listening and starting the opt-in silence check-in timer.
     */
    fun onAssistantSpeechEnded(wasProactiveCheckIn: Boolean = false) {
        tailGuardJob?.cancel()
        val scope = activeScope
        if (scope == null) {
            completePostSpeechTransition(wasProactiveCheckIn)
            return
        }
        tailGuardJob = scope.launch {
            delay(tailGuardMs)
            completePostSpeechTransition(wasProactiveCheckIn)
        }
    }

    private fun completePostSpeechTransition(wasProactiveCheckIn: Boolean) {
        if (_snapshot.value.state == ProactiveVoiceState.PAUSED_BY_USER) {
            return
        }
        if (wasProactiveCheckIn) {
            val count = _snapshot.value.consecutiveNudges
            if (count >= maxConsecutiveNudges) {
                // Hard cap reached: transition silently to passive LISTENING
                _snapshot.update { it.copy(state = ProactiveVoiceState.LISTENING) }
                onResumeListening()
                return
            }
        }
        _snapshot.update { it.copy(state = ProactiveVoiceState.LISTENING) }
        onResumeListening()
        scheduleSilenceCheckInIfEligible()
    }

    fun onUserBargeIn() {
        cancelTimers()
        _snapshot.update {
            it.copy(
                state = ProactiveVoiceState.LISTENING,
                consecutiveNudges = 0
            )
        }
    }

    fun onMutedByUser() {
        cancelTimers()
        _snapshot.update { it.copy(state = ProactiveVoiceState.PAUSED_BY_USER) }
    }

    fun onUnmutedByUser() {
        cancelTimers()
        _snapshot.update {
            it.copy(
                state = ProactiveVoiceState.LISTENING,
                consecutiveNudges = 0
            )
        }
        scheduleSilenceCheckInIfEligible()
    }

    /**
     * Deterministic trigger callable by timers or unit tests.
     * Respects [maxConsecutiveNudges] strictly and returns the generated check-in message,
     * or `null` if suppressed by toggle, pause state, or the anti-spam cap.
     */
    fun triggerProactiveCheckInIfAllowed(): String? {
        val snap = _snapshot.value
        if (!snap.proactiveCheckInEnabled) return null
        if (snap.state == ProactiveVoiceState.PAUSED_BY_USER ||
            snap.state == ProactiveVoiceState.SPEAKING ||
            snap.state == ProactiveVoiceState.THINKING
        ) {
            return null
        }
        if (snap.consecutiveNudges >= maxConsecutiveNudges) {
            _snapshot.update { it.copy(state = ProactiveVoiceState.LISTENING) }
            return null
        }
        val nextNudgeNumber = snap.consecutiveNudges + 1
        val message = buildProactiveCheckIn(snap.detectedLanguageTag, nextNudgeNumber)
        _snapshot.update {
            it.copy(
                state = ProactiveVoiceState.PROACTIVE_WAIT,
                consecutiveNudges = nextNudgeNumber,
                lastCheckInPrompt = message
            )
        }
        onTriggerProactiveCheckIn(message, snap.detectedLanguageTag)
        return message
    }

    private fun scheduleSilenceCheckInIfEligible() {
        silenceJob?.cancel()
        val snap = _snapshot.value
        if (!snap.proactiveCheckInEnabled || snap.consecutiveNudges >= maxConsecutiveNudges) {
            return
        }
        val scope = activeScope ?: return
        silenceJob = scope.launch {
            delay(silenceTimeoutMs)
            triggerProactiveCheckInIfAllowed()
        }
    }

    fun cancelTimers() {
        silenceJob?.cancel()
        silenceJob = null
        tailGuardJob?.cancel()
        tailGuardJob = null
    }

    /**
     * Prepares markdown-free, sentence-chunked speech text using [PlaygroundReadAloudEngine].
     */
    fun prepareSpeechChunks(rawMarkdown: String): List<String> {
        val sanitized = PlaygroundReadAloudEngine.sanitizeMarkdownForSpeech(rawMarkdown)
        if (sanitized.isBlank()) return emptyList()
        return PlaygroundReadAloudEngine.splitIntoSentences(sanitized)
    }

    /**
     * Picks the best available voice for `bn-IN`, `hi-IN`, or `en-IN` and configures natural prosody.
     */
    fun configureTtsForText(
        tts: TextToSpeech,
        sampleText: String,
        preferredPitch: Float = 1.0f,
        preferredRate: Float = 1.0f
    ): Locale {
        val detected = PlaygroundReadAloudEngine.detectPreferredLocale(sampleText)
        val avail = runCatching { tts.isLanguageAvailable(detected) }.getOrDefault(TextToSpeech.LANG_MISSING_DATA)
        val chosen = if (avail >= TextToSpeech.LANG_AVAILABLE) {
            detected
        } else {
            Locale.forLanguageTag("en-IN")
        }
        runCatching {
            tts.language = chosen
            tts.setPitch(preferredPitch.coerceIn(0.7f, 1.35f))
            tts.setSpeechRate(preferredRate.coerceIn(0.8f, 1.25f))
            val best = com.example.multimodal.video.VideoRenderPipeline.selectBestNeuralVoice(tts, chosen)
            if (best != null) tts.voice = best
        }
        _snapshot.update { it.copy(detectedLanguageTag = chosen.toLanguageTag()) }
        return chosen
    }

    companion object {
        const val DEFAULT_SILENCE_TIMEOUT_MS = 15_000L
        const val POST_SPEECH_TAIL_GUARD_MS = 250L
        const val MAX_CONSECUTIVE_NUDGES = 2

        private val PAUSE_PHRASES = listOf(
            "wait",
            "hold on",
            "pause",
            "stop listening",
            "give me a second",
            "chup thako",
            "ektu thamo",
            "thamo",
            "একটু থামো",
            "চুপ থাকো",
            "অপেক্ষা করো",
            "ruko",
            "ruk jao",
            "thoda ruko",
            "रुको",
            "थोड़ा रुको",
            "चुप रहो"
        )

        fun isPausePhrase(rawText: String): Boolean {
            val normalized = rawText.trim().lowercase(Locale.ROOT)
            if (normalized.isEmpty()) return false
            return PAUSE_PHRASES.any { phrase ->
                normalized == phrase || normalized.startsWith("$phrase ") || normalized.endsWith(" $phrase") || " $phrase " in normalized
            }
        }

        fun buildProactiveCheckIn(languageTag: String, nudgeIndex: Int): String {
            val isFirst = nudgeIndex <= 1
            return when {
                languageTag.startsWith("bn", ignoreCase = true) -> if (isFirst) {
                    "তুমি কি একটু ভাবছ? চাইলে পরের ধাপে যাই বা আরেকটু সহজ করে বুঝিয়ে দিই?"
                } else {
                    "আমি চুপচাপ শুনছি, যখন প্রস্তুত হবে তখন বলো।"
                }
                languageTag.startsWith("hi", ignoreCase = true) -> if (isFirst) {
                    "क्या तुम थोड़ा सोच रहे हो? चाहो तो मैं अगला स्टेप बताऊँ या और आसान तरीके से समझाऊँ?"
                } else {
                    "मैं आराम से सुन रहा हूँ, जब तैयार हो तब बताओ।"
                }
                else -> if (isFirst) {
                    "Still thinking it through? I can walk through the next step or clarify anything whenever you're ready."
                } else {
                    "No rush—I'll stay quiet and listen until you're ready."
                }
            }
        }
    }
}
