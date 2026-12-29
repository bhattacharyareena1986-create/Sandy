package com.example.audio

import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.example.multimodal.video.VideoRenderPipeline
import com.example.providers.GatewayAuthCredential
import com.example.providers.SmartGatewayAdapter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

data class ReadAloudUiState(
    val isVisible: Boolean = false,
    val isPlaying: Boolean = false,
    val isPaused: Boolean = false,
    val messageId: String? = null,
    val voiceQualityLabel: String = "Neural Voice",
    val languageLabel: String = "EN",
    val currentSentenceIndex: Int = 0,
    val totalSentences: Int = 0,
    val progressFraction: Float = 0f,
    val elapsedSeconds: Int = 0,
    val totalEstimatedSeconds: Int = 0,
    val speedMultiplier: Float = 1.0f,
    val waveformBars: List<Float> = List(BAR_COUNT) { 0.16f }
) {
    companion object {
        const val BAR_COUNT = 18
        val SPEED_STEPS = listOf(1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
    }
}

/**
 * Enhanced dual-tier neural Read-Aloud engine for Playground:
 * - Tier 1 (English + configured Cloudflare Gateway): Synthesizes natural neural speech via
 *   `POST /v1/audio/speech` (`@cf/myshell-ai/melotts`) with a strict 2.8s fast timeout and
 *   streams via Media3 [ExoPlayer].
 * - Tier 2 (Instant Fallback / BN / HI / Offline): Zero-latency on-device high-quality Android
 *   [Voice] (`QUALITY_VERY_HIGH` / `QUALITY_HIGH`) matching detected language (`bn-IN`, `hi-IN`, `en-IN`).
 * - Tracks timeline scrub/seek, `-10s`/`+10s` skip, speed cycling (`1.0x`–`2.0x`), 18-bar cadence
 *   waveform, Android AudioFocus, and MediaCodec pre-render release hooks.
 */
class PlaygroundReadAloudEngine(
    context: Context,
    private val gatewayBaseUrlProvider: (() -> String)? = null,
    private val gatewayTokenProvider: (() -> String?)? = null,
    private val gatewayAuthProvider: (suspend (forceRefresh: Boolean) -> GatewayAuthCredential?)? = null,
    private val hasGatewayAuthSessionProvider: (() -> Boolean)? = null,
    private val customCloudHttpClient: OkHttpClient? = null
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(ReadAloudUiState())
    val state: StateFlow<ReadAloudUiState> = _state.asStateFlow()

    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    private var sentences: List<String> = emptyList()
    private var sentenceDurationsSec: List<Float> = emptyList()
    private var cumulativeStartSec: List<Float> = emptyList()
    private var currentLocale: Locale = Locale.US
    private var activeMessageId: String? = null
    private var currentIndex: Int = 0
    private var waveformJob: Job? = null
    private var cloudPlaybackJob: Job? = null
    private var utteranceSequence: Long = 0L
    private var playSessionId: Long = 0L

    private var exoPlayer: ExoPlayer? = null
    private var usingCloudExo: Boolean = false
    private val cloudTempFiles = mutableListOf<File>()
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val cloudTtsClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4000L, TimeUnit.MILLISECONDS)
            .readTimeout(6500L, TimeUnit.MILLISECONDS)
            .writeTimeout(3500L, TimeUnit.MILLISECONDS)
            .callTimeout(7000L, TimeUnit.MILLISECONDS)
            .build()
    }
    private val activeCloudHttpClient: OkHttpClient
        get() = customCloudHttpClient ?: cloudTtsClient

    internal suspend fun resolveGatewayCredential(forceRefresh: Boolean = false): GatewayAuthCredential? {
        val masterToken = gatewayTokenProvider?.invoke()?.trim().orEmpty()
        if (masterToken.isNotEmpty()) {
            return GatewayAuthCredential(
                token = masterToken,
                authMode = SmartGatewayAdapter.AUTH_MODE_MASTER_TOKEN
            )
        }
        return gatewayAuthProvider?.invoke(forceRefresh)?.takeIf { it.token.isNotBlank() }
    }

    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> pause()
            else -> Unit
        }
    }

    private val videoRenderHook: () -> Unit = {
        mainHandler.post {
            if (usingCloudExo) {
                pause()
                releaseCloudPlayerOnly()
            } else {
                pause()
            }
        }
    }

    init {
        VideoRenderPipeline.registerPlayerReleaseHook(videoRenderHook)
        initTtsEngine()
    }

    private fun initTtsEngine() {
        runCatching {
            tts = TextToSpeech(appContext) { status ->
                ttsReady = status == TextToSpeech.SUCCESS
                if (ttsReady) {
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            mainHandler.post {
                                val idx = parseSentenceIndex(utteranceId) ?: return@post
                                if (usingCloudExo || utteranceId?.startsWith("ra_${utteranceSequence}_") != true) return@post
                                currentIndex = idx
                                syncTimelineState(isPlaying = true, isPaused = false)
                            }
                        }

                        override fun onDone(utteranceId: String?) {
                            mainHandler.post {
                                if (usingCloudExo || utteranceId?.startsWith("ra_${utteranceSequence}_") != true) return@post
                                val next = (parseSentenceIndex(utteranceId) ?: currentIndex) + 1
                                if (next < sentences.size && _state.value.isPlaying) {
                                    currentIndex = next
                                    syncTimelineState(isPlaying = true, isPaused = false)
                                    speakFromCurrentSentence()
                                } else if (next >= sentences.size) {
                                    currentIndex = (sentences.size - 1).coerceAtLeast(0)
                                    _state.update {
                                        it.copy(
                                            isPlaying = false,
                                            isPaused = true,
                                            progressFraction = 1f,
                                            elapsedSeconds = it.totalEstimatedSeconds,
                                            waveformBars = List(ReadAloudUiState.BAR_COUNT) { 0.14f }
                                        )
                                    }
                                    stopWaveformAnimation()
                                    abandonFocus()
                                }
                            }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            mainHandler.post {
                                if (usingCloudExo || utteranceId?.startsWith("ra_${utteranceSequence}_") != true) return@post
                                pause()
                            }
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            mainHandler.post {
                                if (usingCloudExo || utteranceId?.startsWith("ra_${utteranceSequence}_") != true) return@post
                                pause()
                            }
                        }
                    })
                }
            }
        }
    }

    fun play(messageId: String, rawText: String) {
        val cleaned = sanitizeMarkdownForSpeech(rawText)
        if (cleaned.isBlank()) return

        // If tapping same message while paused, resume
        if (activeMessageId == messageId && _state.value.isVisible && _state.value.isPaused && sentences.isNotEmpty()) {
            if (_state.value.progressFraction >= 0.99f) {
                currentIndex = 0
                if (usingCloudExo) runCatching { exoPlayer?.seekTo(0L) }
            }
            resume()
            return
        }

        // If tapping same message while playing, pause
        if (activeMessageId == messageId && _state.value.isPlaying) {
            pause()
            return
        }

        // Reset previous session cleanly
        cloudPlaybackJob?.cancel()
        cloudPlaybackJob = null
        releaseCloudPlayerOnly()
        cleanupCloudFiles()
        utteranceSequence++
        runCatching { tts?.stop() }

        playSessionId++
        val sessionId = playSessionId

        activeMessageId = messageId
        currentLocale = detectPreferredLocale(cleaned)
        sentences = splitIntoSentences(cleaned)
        if (sentences.isEmpty()) sentences = listOf(cleaned)
        recalculateTimings()
        currentIndex = 0

        val gatewayUrl = gatewayBaseUrlProvider?.invoke()?.trim()?.trimEnd('/').orEmpty()
        val hasMasterToken = gatewayTokenProvider?.invoke()?.trim()?.isNotEmpty() == true
        val hasDualAuthSession = gatewayAuthProvider != null && (hasGatewayAuthSessionProvider?.invoke() ?: true)
        val selectedPersona = com.example.voice.CloudVoiceLibrary.findById(
            com.example.voice.CloudVoiceLibrary.loadSelectedVoiceId(appContext)
        )
        val langTag = com.example.voice.CloudVoiceLibrary.detectLanguageCode(cleaned)
        val shortLang = when {
            langTag.startsWith("bn", ignoreCase = true) -> "BN"
            langTag.startsWith("hi", ignoreCase = true) -> "HI"
            else -> "EN"
        }
        val canTryCloudSpeech =
            gatewayUrl.startsWith("https://", ignoreCase = true) &&
            (hasMasterToken || hasDualAuthSession)

        if (canTryCloudSpeech) {
            val speechChunks = buildSpeechChunks(sentences, maxChars = 580)
            if (speechChunks.isNotEmpty()) {
                requestFocus()
                _state.update {
                    it.copy(
                        isVisible = true,
                        isPlaying = true,
                        isPaused = false,
                        messageId = messageId,
                        voiceQualityLabel = "Cloud ${selectedPersona.displayName}",
                        languageLabel = shortLang,
                        currentSentenceIndex = 0,
                        totalSentences = sentences.size,
                        progressFraction = 0.02f,
                        elapsedSeconds = 0,
                        totalEstimatedSeconds = totalDurationSec().roundToInt()
                    )
                }
                startWaveformAnimation()
                cloudPlaybackJob = scope.launch {
                    val firstFile = withTimeoutOrNull(3500L) {
                        withContext(Dispatchers.IO) {
                            fetchMeloChunkFile(
                                gatewayUrl = gatewayUrl,
                                textChunk = speechChunks.first(),
                                file = File(appContext.cacheDir, "ra_melo_${sessionId}_0.mp3")
                            )
                        }
                    }
                    if (!isActive || playSessionId != sessionId) return@launch
                    if (firstFile != null && firstFile.exists() && firstFile.length() > 0L) {
                        cloudTempFiles.add(firstFile)
                        startCloudExoPlayback(firstFile, sessionId, speechChunks, gatewayUrl)
                    } else {
                        fallbackToOnDeviceTts(sessionId)
                    }
                }
                return
            }
        }

        fallbackToOnDeviceTts(sessionId)
    }

    private fun startCloudExoPlayback(
        firstFile: File,
        sessionId: Long,
        chunks: List<String>,
        gatewayUrl: String
    ) {
        if (playSessionId != sessionId) return
        val started = runCatching {
            releaseCloudPlayerOnly()
            val player = ExoPlayer.Builder(appContext)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_ASSISTANCE_ACCESSIBILITY)
                        .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                        .build(),
                    false
                )
                .build()
            exoPlayer = player
            usingCloudExo = true
            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playSessionId != sessionId || !usingCloudExo) return
                    if (playbackState == Player.STATE_ENDED) {
                        _state.update {
                            it.copy(
                                isPlaying = false,
                                isPaused = true,
                                progressFraction = 1f,
                                elapsedSeconds = it.totalEstimatedSeconds,
                                waveformBars = List(ReadAloudUiState.BAR_COUNT) { 0.14f }
                            )
                        }
                        stopWaveformAnimation()
                        abandonFocus()
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (playSessionId == sessionId && usingCloudExo) {
                        fallbackToOnDeviceTts(sessionId)
                    }
                }
            })
            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(firstFile)))
            player.setPlaybackSpeed(_state.value.speedMultiplier)
            player.prepare()
            player.playWhenReady = _state.value.isPlaying
        }.isSuccess

        if (!started) {
            fallbackToOnDeviceTts(sessionId)
            return
        }

        if (chunks.size > 1) {
            scope.launch {
                for (i in 1 until chunks.size) {
                    if (!isActive || playSessionId != sessionId || !usingCloudExo) break
                    val nextFile = withContext(Dispatchers.IO) {
                        fetchMeloChunkFile(
                            gatewayUrl = gatewayUrl,
                            textChunk = chunks[i],
                            file = File(appContext.cacheDir, "ra_melo_${sessionId}_$i.mp3")
                        )
                    }
                    if (!isActive || playSessionId != sessionId || !usingCloudExo) {
                        runCatching { nextFile?.delete() }
                        break
                    }
                    if (nextFile != null && nextFile.exists() && nextFile.length() > 0L) {
                        cloudTempFiles.add(nextFile)
                        runCatching {
                            exoPlayer?.addMediaItem(MediaItem.fromUri(Uri.fromFile(nextFile)))
                        }
                    }
                }
            }
        }
    }

    private fun fallbackToOnDeviceTts(sessionId: Long) {
        if (playSessionId != sessionId) return
        releaseCloudPlayerOnly()
        configureVoiceAndProsody()
        requestFocus()
        syncTimelineState(isPlaying = true, isPaused = false)
        speakFromCurrentSentence()
        startWaveformAnimation()
    }

    internal suspend fun fetchMeloChunkFile(
        gatewayUrl: String,
        textChunk: String,
        file: File
    ): File? {
        val initialCredential = resolveGatewayCredential(forceRefresh = false) ?: return null
        val firstAttempt = executeMeloSpeechCall(gatewayUrl, initialCredential.token, textChunk, file)
        if (firstAttempt.file != null) return firstAttempt.file

        if (firstAttempt.httpCode == 401 &&
            initialCredential.authMode == SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT
        ) {
            val refreshed = resolveGatewayCredential(forceRefresh = true) ?: return null
            val retryAttempt = executeMeloSpeechCall(gatewayUrl, refreshed.token, textChunk, file)
            return retryAttempt.file
        }
        return null
    }

    private data class MeloAttemptResult(
        val file: File?,
        val httpCode: Int?
    )

    private fun executeMeloSpeechCall(
        gatewayUrl: String,
        bearerToken: String,
        textChunk: String,
        file: File
    ): MeloAttemptResult = runCatching {
        val voiceId = com.example.voice.CloudVoiceLibrary.loadSelectedVoiceId(appContext)
        val languageCode = com.example.voice.CloudVoiceLibrary.detectLanguageCode(textChunk)
        val payload = JSONObject()
            .put("input", textChunk.take(600))
            .put("voice_id", voiceId)
            .put("language", languageCode)
            .put("format", "mp3")
            .put("speed", _state.value.speedMultiplier.toDouble())
        val req = Request.Builder()
            .url("$gatewayUrl/v1/audio/speech")
            .header("Authorization", "Bearer $bearerToken")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        activeCloudHttpClient.newCall(req).execute().use { resp ->
            val code = resp.code
            if (!resp.isSuccessful) {
                return@runCatching MeloAttemptResult(file = null, httpCode = code)
            }
            val bodyStr = resp.body?.string().orEmpty()
            val json = JSONObject(bodyStr)
            val b64 = json.optString("audio_b64").ifBlank { json.optString("audio_base64") }
            if (b64.isBlank()) return@runCatching MeloAttemptResult(file = null, httpCode = code)
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            if (bytes.isEmpty()) return@runCatching MeloAttemptResult(file = null, httpCode = code)
            file.parentFile?.mkdirs()
            FileOutputStream(file).use { it.write(bytes) }
            MeloAttemptResult(file = file, httpCode = code)
        }
    }.getOrElse {
        MeloAttemptResult(file = null, httpCode = null)
    }

    fun togglePlayPause() {
        if (!_state.value.isVisible || sentences.isEmpty()) return
        if (_state.value.isPlaying) {
            pause()
        } else {
            if (_state.value.progressFraction >= 0.99f) {
                currentIndex = 0
                if (usingCloudExo) runCatching { exoPlayer?.seekTo(0, 0L) }
            }
            resume()
        }
    }

    fun pause() {
        if (usingCloudExo) {
            runCatching { exoPlayer?.pause() }
        } else {
            utteranceSequence++
            runCatching { tts?.stop() }
        }
        stopWaveformAnimation()
        abandonFocus()
        _state.update {
            it.copy(
                isPlaying = false,
                isPaused = it.isVisible,
                waveformBars = List(ReadAloudUiState.BAR_COUNT) { 0.14f }
            )
        }
    }

    fun resume() {
        if (sentences.isEmpty()) return
        requestFocus()
        if (usingCloudExo && exoPlayer != null) {
            runCatching {
                exoPlayer?.setPlaybackSpeed(_state.value.speedMultiplier)
                exoPlayer?.playWhenReady = true
                exoPlayer?.play()
            }
            _state.update { it.copy(isVisible = true, isPlaying = true, isPaused = false) }
            startWaveformAnimation()
            return
        }
        configureVoiceAndProsody()
        syncTimelineState(isPlaying = true, isPaused = false)
        speakFromCurrentSentence()
        startWaveformAnimation()
    }

    fun seekToFraction(fraction: Float) {
        if (sentences.isEmpty()) return
        val clamped = fraction.coerceIn(0f, 1f)
        if (usingCloudExo) {
            val player = exoPlayer
            if (player != null) {
                val dur = player.duration.takeIf { it > 0L && it != C.TIME_UNSET }
                    ?: (totalDurationSec() * 1000f).toLong().coerceAtLeast(1000L)
                val targetMs = (dur * clamped).toLong().coerceIn(0L, dur)
                runCatching { player.seekTo(targetMs) }
                _state.update {
                    it.copy(
                        progressFraction = clamped,
                        elapsedSeconds = (targetMs / 1000L).toInt(),
                        totalEstimatedSeconds = (dur / 1000L).toInt().coerceAtLeast(1)
                    )
                }
                return
            }
        }
        val targetIndex = ((sentences.size - 1) * clamped).roundToInt().coerceIn(0, sentences.lastIndex)
        currentIndex = targetIndex
        val shouldContinue = _state.value.isPlaying
        syncTimelineState(isPlaying = shouldContinue, isPaused = !shouldContinue)
        if (shouldContinue) {
            speakFromCurrentSentence()
        }
    }

    fun skipBySeconds(deltaSeconds: Int) {
        if (sentences.isEmpty()) return
        if (usingCloudExo) {
            val player = exoPlayer
            if (player != null) {
                val dur = player.duration.takeIf { it > 0L && it != C.TIME_UNSET }
                    ?: (totalDurationSec() * 1000f).toLong().coerceAtLeast(1000L)
                val targetMs = (player.currentPosition + deltaSeconds * 1000L).coerceIn(0L, dur)
                runCatching { player.seekTo(targetMs) }
                _state.update {
                    it.copy(
                        progressFraction = (targetMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f),
                        elapsedSeconds = (targetMs / 1000L).toInt()
                    )
                }
                return
            }
        }
        val total = totalDurationSec().coerceAtLeast(1f)
        val currentElapsed = cumulativeStartSec.getOrElse(currentIndex) { 0f }
        val targetElapsed = (currentElapsed + deltaSeconds).coerceIn(0f, total)
        var targetIndex = 0
        for (i in cumulativeStartSec.indices) {
            if (cumulativeStartSec[i] <= targetElapsed + 0.05f) {
                targetIndex = i
            } else {
                break
            }
        }
        currentIndex = targetIndex.coerceIn(0, sentences.lastIndex)
        val shouldContinue = _state.value.isPlaying
        syncTimelineState(isPlaying = shouldContinue, isPaused = !shouldContinue)
        if (shouldContinue) {
            speakFromCurrentSentence()
        }
    }

    fun cycleSpeed() {
        val steps = ReadAloudUiState.SPEED_STEPS
        val cur = _state.value.speedMultiplier
        val idx = steps.indexOfFirst { abs(it - cur) < 0.01f }
        val next = steps[(idx + 1) % steps.size]
        _state.update { it.copy(speedMultiplier = next) }
        recalculateTimings()
        if (usingCloudExo && exoPlayer != null) {
            runCatching { exoPlayer?.setPlaybackSpeed(next) }
            return
        }
        runCatching { tts?.setSpeechRate(next) }
        val isCurrentlyPlaying = _state.value.isPlaying
        syncTimelineState(isPlaying = isCurrentlyPlaying, isPaused = !isCurrentlyPlaying)
        if (isCurrentlyPlaying) {
            speakFromCurrentSentence()
        }
    }

    fun stop() {
        playSessionId++
        cloudPlaybackJob?.cancel()
        cloudPlaybackJob = null
        releaseCloudPlayerOnly()
        cleanupCloudFiles()
        utteranceSequence++
        runCatching { tts?.stop() }
        stopWaveformAnimation()
        abandonFocus()
        activeMessageId = null
        sentences = emptyList()
        sentenceDurationsSec = emptyList()
        cumulativeStartSec = emptyList()
        currentIndex = 0
        _state.value = ReadAloudUiState(speedMultiplier = _state.value.speedMultiplier)
    }

    fun release() {
        stop()
        VideoRenderPipeline.unregisterPlayerReleaseHook(videoRenderHook)
        scope.cancel()
        runCatching { tts?.shutdown() }
        tts = null
    }

    private fun releaseCloudPlayerOnly() {
        usingCloudExo = false
        runCatching {
            exoPlayer?.stop()
            exoPlayer?.release()
        }
        exoPlayer = null
    }

    private fun cleanupCloudFiles() {
        cloudTempFiles.forEach { file -> runCatching { if (file.exists()) file.delete() } }
        cloudTempFiles.clear()
    }

    private fun configureVoiceAndProsody() {
        val engine = tts ?: return
        if (!ttsReady) return
        runCatching {
            val avail = engine.isLanguageAvailable(currentLocale)
            val chosenLocale = if (avail >= TextToSpeech.LANG_AVAILABLE) {
                currentLocale
            } else {
                Locale.US
            }
            engine.language = chosenLocale
            val bestVoice = VideoRenderPipeline.selectBestNeuralVoice(engine, chosenLocale)
            val qualityLabel = if (bestVoice != null) {
                engine.voice = bestVoice
                when {
                    bestVoice.quality >= android.speech.tts.Voice.QUALITY_VERY_HIGH -> "Studio Neural"
                    bestVoice.quality >= android.speech.tts.Voice.QUALITY_HIGH -> "HD Neural"
                    else -> "Enhanced Voice"
                }
            } else {
                "Natural Voice"
            }
            engine.setSpeechRate(_state.value.speedMultiplier)
            engine.setPitch(1.0f)
            _state.update {
                it.copy(
                    voiceQualityLabel = qualityLabel,
                    languageLabel = when (chosenLocale.language.lowercase(Locale.ROOT)) {
                        "bn" -> "BN"
                        "hi" -> "HI"
                        else -> "EN"
                    }
                )
            }
        }
    }

    private fun speakFromCurrentSentence() {
        val engine = tts ?: return
        if (!ttsReady || sentences.isEmpty()) return
        utteranceSequence++
        val seq = utteranceSequence
        val text = sentences.getOrNull(currentIndex) ?: return
        val uttId = "ra_${seq}_$currentIndex"
        runCatching {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, uttId)
        }
    }

    private fun recalculateTimings() {
        val speed = _state.value.speedMultiplier.coerceAtLeast(0.5f)
        val durations = mutableListOf<Float>()
        val starts = mutableListOf<Float>()
        var cursor = 0f
        for (s in sentences) {
            val words = s.trim().split(Regex("\\s+")).count { it.isNotBlank() }.coerceAtLeast(1)
            val est = ((words / 2.45f) / speed).coerceAtLeast(1.1f)
            starts.add(cursor)
            durations.add(est)
            cursor += est
        }
        sentenceDurationsSec = durations
        cumulativeStartSec = starts
    }

    private fun totalDurationSec(): Float = sentenceDurationsSec.sum().coerceAtLeast(1f)

    private fun syncTimelineState(isPlaying: Boolean, isPaused: Boolean) {
        val total = totalDurationSec()
        val elapsed = cumulativeStartSec.getOrElse(currentIndex) { 0f }
        val fraction = if (sentences.size <= 1) {
            if (isPlaying) 0.1f else 0f
        } else {
            (elapsed / total).coerceIn(0f, 1f)
        }
        _state.update {
            it.copy(
                isVisible = true,
                isPlaying = isPlaying,
                isPaused = isPaused,
                messageId = activeMessageId,
                currentSentenceIndex = currentIndex,
                totalSentences = sentences.size,
                progressFraction = fraction,
                elapsedSeconds = elapsed.roundToInt(),
                totalEstimatedSeconds = total.roundToInt()
            )
        }
    }

    private fun startWaveformAnimation() {
        waveformJob?.cancel()
        waveformJob = scope.launch {
            var tick = 0
            while (isActive && _state.value.isPlaying) {
                tick++
                val bars = List(ReadAloudUiState.BAR_COUNT) { idx ->
                    val phase = (tick * 0.42) + (idx * 0.58)
                    val envelope = sin((idx.toDouble() / ReadAloudUiState.BAR_COUNT) * PI)
                    val wave = 0.25 + 0.72 * abs(sin(phase)) * (0.45 + 0.55 * envelope)
                    wave.toFloat().coerceIn(0.14f, 0.98f)
                }
                val player = exoPlayer
                if (usingCloudExo && player != null) {
                    val durMs = player.duration.takeIf { it > 0L && it != C.TIME_UNSET }
                    val posMs = player.currentPosition.coerceAtLeast(0L)
                    if (durMs != null && durMs > 0L) {
                        _state.update {
                            it.copy(
                                waveformBars = bars,
                                progressFraction = (posMs.toFloat() / durMs.toFloat()).coerceIn(0f, 1f),
                                elapsedSeconds = (posMs / 1000L).toInt(),
                                totalEstimatedSeconds = (durMs / 1000L).toInt().coerceAtLeast(1)
                            )
                        }
                    } else {
                        _state.update { it.copy(waveformBars = bars) }
                    }
                } else {
                    _state.update { it.copy(waveformBars = bars) }
                }
                delay(75L)
            }
        }
    }

    private fun stopWaveformAnimation() {
        waveformJob?.cancel()
        waveformJob = null
    }

    private fun requestFocus() {
        val (mgr, req) = VideoRenderPipeline.requestSpeechAudioFocus(appContext) { change ->
            focusListener.onAudioFocusChange(change)
        }
        audioManager = mgr
        audioFocusRequest = req
    }

    private fun abandonFocus() {
        VideoRenderPipeline.abandonSpeechAudioFocus(audioManager, audioFocusRequest, focusListener)
        audioFocusRequest = null
    }

    private fun parseSentenceIndex(utteranceId: String?): Int? =
        utteranceId?.substringAfterLast('_')?.toIntOrNull()

    private fun buildSpeechChunks(sentences: List<String>, maxChars: Int = 580): List<String> =
        Companion.buildSpeechChunks(sentences, maxChars)

    companion object {
        internal const val MAX_SPEECH_CHUNKS = 30
        internal const val TRUNCATION_NOTICE = "Note: Remaining response was omitted after reaching the maximum read-aloud length."

        internal fun buildSpeechChunks(
            sentences: List<String>,
            maxChars: Int = 580,
            maxChunks: Int = MAX_SPEECH_CHUNKS
        ): List<String> {
            val chunks = mutableListOf<String>()
            val current = StringBuilder()
            for (sentence in sentences) {
                val clean = sentence.trim()
                if (clean.isEmpty()) continue
                if (clean.length > maxChars) {
                    if (current.isNotEmpty()) {
                        chunks.add(current.toString().trim())
                        current.clear()
                    }
                    var start = 0
                    while (start < clean.length) {
                        val end = (start + maxChars).coerceAtMost(clean.length)
                        chunks.add(clean.substring(start, end))
                        start = end
                    }
                } else if (current.length + clean.length + 1 > maxChars) {
                    chunks.add(current.toString().trim())
                    current.clear()
                    current.append(clean)
                } else {
                    if (current.isNotEmpty()) current.append(' ')
                    current.append(clean)
                }
            }
            if (current.isNotEmpty()) chunks.add(current.toString().trim())
            return if (chunks.size > maxChunks) {
                chunks.take(maxChunks) + TRUNCATION_NOTICE
            } else {
                chunks
            }
        }

        private val BENGALI_REGEX = Regex("[\\u0980-\\u09FF]")
        private val DEVANAGARI_REGEX = Regex("[\\u0900-\\u097F]")
        private val FENCED_CODE_REGEX = Regex("```[\\s\\S]*?```")
        private val INLINE_CODE_REGEX = Regex("`([^`]+)`")
        private val MARKDOWN_LINK_REGEX = Regex("\\[([^]]+)]\\((https?://[^)]+)\\)")
        private val RAW_URL_REGEX = Regex("https?://\\S+")
        private val CITATION_REGEX = Regex("\\[\\d+(?:,\\s*\\d+)*]")
        private val HEADER_REGEX = Regex("(?m)^#{1,6}\\s+")
        private val BULLET_REGEX = Regex("(?m)^\\s*[-*•+]\\s+")

        /**
         * Cleans Markdown, URLs, citations, and code blocks so Read Aloud sounds natural and human.
         */
        fun sanitizeMarkdownForSpeech(raw: String): String {
            if (raw.isBlank()) return ""
            return raw
                .replace(FENCED_CODE_REGEX, " code block. ")
                .replace(MARKDOWN_LINK_REGEX, "$1")
                .replace(RAW_URL_REGEX, "")
                .replace(CITATION_REGEX, "")
                .replace(INLINE_CODE_REGEX, "$1")
                .replace(HEADER_REGEX, "")
                .replace(BULLET_REGEX, "")
                .replace("**", "")
                .replace("__", "")
                .replace("*", "")
                .replace(Regex("[>|~]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        fun detectPreferredLocale(text: String): Locale = when {
            BENGALI_REGEX.containsMatchIn(text) -> Locale.forLanguageTag("bn-IN")
            DEVANAGARI_REGEX.containsMatchIn(text) -> Locale.forLanguageTag("hi-IN")
            else -> Locale.forLanguageTag("en-IN")
        }

        fun splitIntoSentences(cleanText: String): List<String> {
            val rawParts = cleanText
                .split(Regex("(?<=[.!?।])\\s+|\\n+"))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (rawParts.isEmpty()) return emptyList()
            // Merge ultra-short fragments so prosody stays smooth
            val merged = mutableListOf<String>()
            for (part in rawParts) {
                if (merged.isNotEmpty() && merged.last().length < 12 && part.length < 120) {
                    merged[merged.lastIndex] = "${merged.last()} $part"
                } else {
                    merged.add(part)
                }
            }
            return merged
        }
    }
}
