package com.example.ui.components

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.ScreenShare
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.example.audio.ProactiveVoiceController
import com.example.audio.ProactiveVoiceState
import com.example.automation.AgentOverlayController
import com.example.automation.ScopedAgentExecutor
import com.example.fusion.FrontierEngineId
import com.example.models.HostingProvider
import com.example.multimodal.testing.recorder.QaAccessibilityService
import com.example.research.LiveInteractionMode
import com.example.research.UnifiedActiveModelRouter
import com.example.security.SecureCredentialStore
import com.example.voice.LiveAudioHygieneConfig
import com.example.voice.LiveConnectionPhase
import com.example.voice.LiveScreenShareService
import com.example.voice.LiveTranscriptItem
import com.example.voice.LiveVisualMode
import com.example.voice.LiveVoiceLibrary
import com.example.voice.LiveVoicePreset
import com.example.voice.LiveVoiceReconnectPolicy
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

internal object LiveVoiceModeConfig {
    const val GEMINI_LIVE_WS_URL =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    const val GEMINI_LIVE_MODEL = "models/gemini-live-1"
}

/**
 * Build 18 Full-Screen Live Voice + Live Camera + Live Screen Share Modal.
 * STRICT MINIMAL UI CONTRACT:
 * - Connection state pill (`Connecting...` -> `Listening / Go ahead` -> `Speaking`)
 * - Scrollable real-time duplex transcript feed (Copy & Replay Audio below assistant replies)
 * - Full-screen CameraX viewfinder (`Torch` bottom-left, `Flip` bottom-right) when Camera active
 * - Android `MediaProjection` + `LiveScreenShareService` when Share Screen active (floating Stop pill)
 * - Exact 5-pill bottom control bar:
 *     1. Camera / Screen Share pill (2-item popup: `Camera`, `Share Screen`)
 *     2. Speaker Mute / Unmute toggle pill
 *     3. Microphone Mute / Unmute toggle pill
 *     4. Settings Gear pill -> Minimal Voice Settings Sheet (Voice Library ONLY, exact 10 voices)
 *     5. Red End Call / Hangup pill
 * - Compact `+ Ask anything` text composer directly below the 5-pill bar.
 * - Automatic failover from Gemini Live WebSocket to Sandy's configured multi-model pool + TTS.
 * - Zero custom privacy walls, T&C modals, or artificial blur overlays.
 */
@Composable
fun LiveVoiceModeDialog(
    latestAssistantReply: String?,
    isGenerating: Boolean,
    onSendSpokenPrompt: (String) -> Unit,
    onDismiss: () -> Unit,
    selectedVoiceId: String = LiveVoiceLibrary.DEFAULT_VOICE_ID,
    onSelectVoiceId: (String) -> Unit = {},
    onSendMultimodalTurn: ((prompt: String, frameJpegBase64: String?) -> Unit)? = null,
    geminiSafetyThreshold: String = com.example.fusion.reliability.ApiSafetyConfig.DEFAULT_THRESHOLD.name,
    selectedEngineId: String = FrontierEngineId.SUPER_MIXED,
    gatewayLatencyMs: Long = 0L,
    activeProviderCount: Int = 0
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val uiScope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    val paidGeminiKey = remember(context) {
        runCatching {
            val store = SecureCredentialStore(context)
            val paid = store.getPaidGeminiKey()?.trim().orEmpty()
            paid.ifEmpty { store.getApiKey(HostingProvider.GEMINI_PLATFORM_DIRECT)?.trim().orEmpty() }
        }.getOrDefault("")
    }

    var activeVoiceId by remember(selectedVoiceId) { mutableStateOf(LiveVoiceLibrary.findById(selectedVoiceId).id) }
    val activeVoice = remember(activeVoiceId) { LiveVoiceLibrary.findById(activeVoiceId) }

    var visualMode by remember { mutableStateOf(LiveVisualMode.VOICE_ONLY) }
    var phase by remember { mutableStateOf(LiveConnectionPhase.CONNECTING) }
    var useGeminiLive by remember(paidGeminiKey) { mutableStateOf(paidGeminiKey.isNotEmpty()) }
    var liveWsConnected by remember { mutableStateOf(false) }
    var liveWs by remember { mutableStateOf<WebSocket?>(null) }

    var isSpeakerMuted by remember { mutableStateOf(false) }
    var isMicMuted by remember { mutableStateOf(false) }
    var isListening by remember { mutableStateOf(false) }
    var isSpeaking by remember { mutableStateOf(false) }
    var isPreviewPlaying by remember { mutableStateOf(false) }
    var audioAmplitude by remember { mutableFloatStateOf(0f) }

    var showShareMenu by remember { mutableStateOf(false) }
    var showVoiceSettings by remember { mutableStateOf(false) }
    var showCloudVoiceLibrary by remember { mutableStateOf(false) }
    var activeCloudVoiceId by remember(context) {
        mutableStateOf(com.example.voice.CloudVoiceLibrary.loadSelectedVoiceId(context))
    }
    var previewingCloudVoiceId by remember { mutableStateOf<String?>(null) }
    var typedInput by remember { mutableStateOf("") }
    var partialUserSpeech by remember { mutableStateOf("") }
    var spokenReplyKey by remember { mutableStateOf(latestAssistantReply) }
    var latestCameraFrameBase64 by remember { mutableStateOf<String?>(null) }

    val screenShareActive by LiveScreenShareService.isSharingFlow.collectAsState()
    val screenShareFrameBase64 by LiveScreenShareService.latestFrameJpegBase64Flow.collectAsState()
    val screenShareError by LiveScreenShareService.lastErrorFlow.collectAsState()

    val transcript = remember { mutableStateListOf<LiveTranscriptItem>() }
    val liveReplyBuffer = remember { StringBuilder() }
    var pendingTurnViaFallback by remember { mutableStateOf(false) }
    var lastSentUserPrompt by remember { mutableStateOf<String?>(null) }
    var lastSentFrameBase64 by remember { mutableStateOf<String?>(null) }
    var awaitingWsTurnResponse by remember { mutableStateOf(false) }
    var lastWsSafetyBlockReason by remember { mutableStateOf<String?>(null) }
    var wsReconnectAttempt by remember { mutableStateOf(0) }
    var wsReconnectTrigger by remember { mutableStateOf(0) }
    var wsReconnectJob by remember { mutableStateOf<Job?>(null) }
    var isDialogDisposed by remember { mutableStateOf(false) }
    var pendingTtsTailRunnable by remember { mutableStateOf<Runnable?>(null) }
    var showScopedAgentOnboarding by remember { mutableStateOf(false) }
    var scopedAgentModeSelected by remember { mutableStateOf(false) }
    var superMixAckJob by remember { mutableStateOf<Job?>(null) }

    val activeInteractionMode = when {
        scopedAgentModeSelected -> LiveInteractionMode.SCOPED_AGENT
        visualMode == LiveVisualMode.SCREEN_SHARE || screenShareActive -> LiveInteractionMode.SCREEN_VIEW
        else -> LiveInteractionMode.VOICE
    }
    val activeRoute = remember(selectedEngineId, activeInteractionMode, visualMode, screenShareActive) {
        UnifiedActiveModelRouter.resolveRoute(
            selectedModelId = selectedEngineId,
            mode = activeInteractionMode,
            requiresVisionFrame = visualMode == LiveVisualMode.SCREEN_SHARE ||
                visualMode == LiveVisualMode.CAMERA ||
                screenShareActive
        )
    }

    fun cancelSuperMixAck() {
        superMixAckJob?.cancel()
        superMixAckJob = null
    }

    val proactiveController = remember { ProactiveVoiceController() }
    val proactiveSnap by proactiveController.snapshot.collectAsState()
    val agentOverlayController = remember(context) { AgentOverlayController(context) }
    val scopedAgentExecutor = remember(context) {
        ScopedAgentExecutor(
            context = context,
            overlayController = agentOverlayController,
            languageTagProvider = { proactiveController.snapshot.value.detectedLanguageTag },
            activeEngineBadgeProvider = { activeRoute.badgeLabel }
        )
    }
    LaunchedEffect(uiScope) {
        proactiveController.attachScope(uiScope)
        proactiveController.engageCommunicationAudioMode(context)
    }

    var ttsReady by remember { mutableStateOf(false) }
    val wsClient = remember {
        OkHttpClient.Builder()
            .connectTimeout(7_000L, TimeUnit.MILLISECONDS)
            .readTimeout(0L, TimeUnit.MILLISECONDS)
            .pingInterval(LiveAudioHygieneConfig.WS_PING_INTERVAL_MS, TimeUnit.MILLISECONDS)
            .build()
    }
    val tts = remember(context) {
        runCatching {
            TextToSpeech(context) { status ->
                mainHandler.post { ttsReady = status == TextToSpeech.SUCCESS }
            }.apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
            }
        }.getOrNull()
    }
    val recognizer = remember(context) {
        runCatching {
            if (SpeechRecognizer.isRecognitionAvailable(context)) {
                SpeechRecognizer.createSpeechRecognizer(context)
            } else null
        }.getOrNull()
    }

    fun currentVisualFrame(): String? = when (visualMode) {
        LiveVisualMode.CAMERA -> latestCameraFrameBase64
        LiveVisualMode.SCREEN_SHARE -> screenShareFrameBase64
        LiveVisualMode.VOICE_ONLY -> null
    }

    fun applyVoiceProfileToTts(preset: LiveVoicePreset, languageTag: String) {
        val engine = tts ?: return
        runCatching {
            engine.language = Locale.forLanguageTag(languageTag)
            engine.setPitch(preset.ttsPitch)
            engine.setSpeechRate(preset.ttsSpeechRate)
            val voices = engine.voices.orEmpty()
            val langPrefix = languageTag.substringBefore('-').lowercase()
            val matching = voices.filter { it.locale?.language?.lowercase() == langPrefix }
            val chosen = matching.firstOrNull { v ->
                val name = v.name.lowercase()
                when (preset.preferredGenderTag) {
                    "female" -> "female" in name || "-f" in name || "sfg" in name || "tpf" in name
                    "male" -> "male" in name || "-m" in name || "iom" in name || "tpd" in name
                    else -> false
                }
            } ?: matching.firstOrNull()
            if (chosen != null) engine.voice = chosen
        }
    }

    fun cancelPendingTtsTailGuard() {
        pendingTtsTailRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingTtsTailRunnable = null
    }

    fun pauseSpeechCaptureForTts() {
        cancelPendingTtsTailGuard()
        if (isListening) {
            runCatching { recognizer?.stopListening() }
            runCatching { recognizer?.cancel() }
            isListening = false
            audioAmplitude = 0f
        }
    }

    fun speakOut(
        text: String,
        preset: LiveVoicePreset = activeVoice,
        isPreview: Boolean = false,
        isProactiveCheckIn: Boolean = false
    ) {
        val cleanChunks = proactiveController.prepareSpeechChunks(text)
        val cleaned = if (cleanChunks.isNotEmpty()) cleanChunks.joinToString(" ") else text.trim()
        if (cleaned.isEmpty()) return
        if (isSpeakerMuted && !isPreview) {
            isSpeaking = false
            isPreviewPlaying = false
            phase = if (isMicMuted) LiveConnectionPhase.MUTED else LiveConnectionPhase.LISTENING
            proactiveController.onAssistantSpeechEnded(wasProactiveCheckIn = isProactiveCheckIn)
            return
        }
        val engine = tts ?: return
        if (!ttsReady) return
        // Half-duplex echo guard: strictly pause SpeechRecognizer while TTS speaks
        pauseSpeechCaptureForTts()
        val chosenLocale = proactiveController.configureTtsForText(
            tts = engine,
            sampleText = cleaned,
            preferredPitch = preset.ttsPitch,
            preferredRate = preset.ttsSpeechRate
        )
        applyVoiceProfileToTts(preset, chosenLocale.toLanguageTag())
        if (isPreview) isPreviewPlaying = true else isSpeaking = true
        if (!isPreview) {
            phase = LiveConnectionPhase.SPEAKING
            proactiveController.onAssistantSpeechStarted(cleaned)
        }
        audioAmplitude = 0.65f
        val scheduleEndWithTailGuard = {
            mainHandler.post {
                cancelPendingTtsTailGuard()
                val tailRunnable = Runnable {
                    pendingTtsTailRunnable = null
                    isPreviewPlaying = false
                    isSpeaking = false
                    audioAmplitude = 0f
                    if (!isPreview && !isDialogDisposed) {
                        phase = if (isMicMuted) LiveConnectionPhase.MUTED else LiveConnectionPhase.LISTENING
                        proactiveController.onAssistantSpeechEnded(wasProactiveCheckIn = isProactiveCheckIn)
                    }
                }
                pendingTtsTailRunnable = tailRunnable
                mainHandler.postDelayed(tailRunnable, LiveAudioHygieneConfig.TTS_END_TAIL_GUARD_MS)
            }
        }
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                mainHandler.post { audioAmplitude = 0.78f }
            }
            override fun onDone(utteranceId: String?) {
                scheduleEndWithTailGuard()
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                scheduleEndWithTailGuard()
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                scheduleEndWithTailGuard()
            }
        })
        runCatching {
            val chunks = if (cleanChunks.isNotEmpty()) cleanChunks else listOf(cleaned.take(1800))
            chunks.forEachIndexed { idx, chunk ->
                val queueMode = if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                engine.speak(chunk.take(600), queueMode, null, "sandy_live_${System.nanoTime()}_$idx")
            }
        }.onFailure {
            cancelPendingTtsTailGuard()
            isPreviewPlaying = false
            isSpeaking = false
            audioAmplitude = 0f
        }
    }

    fun dispatchFrameToGeminiWs(jpegBase64: String) {
        val ws = liveWs ?: return
        if (!useGeminiLive || !liveWsConnected) return
        runCatching {
            val payload = JSONObject().put(
                "realtimeInput",
                JSONObject().put(
                    "mediaChunks",
                    JSONArray().put(
                        JSONObject()
                            .put("mimeType", "image/jpeg")
                            .put("data", jpegBase64)
                    )
                )
            )
            ws.send(payload.toString())
        }
    }

    fun dispatchToSuperMixedFailover(text: String, frame: String?) {
        pendingTurnViaFallback = true
        awaitingWsTurnResponse = false
        if (onSendMultimodalTurn != null) {
            onSendMultimodalTurn(text, frame)
        } else {
            onSendSpokenPrompt(text)
        }
    }

    fun scheduleSuperMixThinkingAckIfNeeded() {
        cancelSuperMixAck()
        if (!activeRoute.isSuperMix) return
        superMixAckJob = uiScope.launch {
            delay(UnifiedActiveModelRouter.THINKING_ACK_DELAY_MS)
            if (!isDialogDisposed &&
                phase == LiveConnectionPhase.THINKING &&
                !isSpeaking &&
                (pendingTurnViaFallback || awaitingWsTurnResponse || isGenerating)
            ) {
                val ackText = UnifiedActiveModelRouter.buildThinkingAck(
                    proactiveController.snapshot.value.detectedLanguageTag
                )
                speakOut(ackText)
            }
        }
    }

    fun sendUserTurn(rawText: String, includeFrame: Boolean = true) {
        val text = rawText.trim()
        if (text.isEmpty()) return
        cancelSuperMixAck()
        val wasPauseCommand = proactiveController.onUserSpeechDetected(text)
        transcript.add(LiveTranscriptItem(id = UUID.randomUUID().toString(), isUser = true, text = text))
        partialUserSpeech = ""
        if (wasPauseCommand) {
            isSpeaking = false
            runCatching { tts?.stop() }
            phase = LiveConnectionPhase.LISTENING
            return
        }
        phase = LiveConnectionPhase.THINKING
        scheduleSuperMixThinkingAckIfNeeded()

        val frame = if (includeFrame) currentVisualFrame() else null
        lastSentUserPrompt = text
        lastSentFrameBase64 = frame
        lastWsSafetyBlockReason = null
        val calibration = com.example.fusion.reliability.IntentCalibrationEngine.classify(text)
        val ws = liveWs
        val allowDirectGeminiWs = activeRoute.isSuperMix ||
            activeRoute.selectedEngineId.contains("gemini", ignoreCase = true) ||
            activeRoute.selectedEngineId == FrontierEngineId.CARBON_4 ||
            activeRoute.selectedEngineId == FrontierEngineId.NEON_4
        if (allowDirectGeminiWs && useGeminiLive && liveWsConnected && ws != null) {
            val parts = JSONArray()
            if (!calibration.systemDirective.isNullOrBlank()) {
                parts.put(JSONObject().put("text", "${calibration.systemDirective}\n\nUSER:\n$text"))
            } else {
                parts.put(JSONObject().put("text", text))
            }
            if (!frame.isNullOrBlank()) {
                parts.put(
                    JSONObject().put(
                        "inlineData",
                        JSONObject()
                            .put("mimeType", "image/jpeg")
                            .put("data", frame)
                    )
                )
            }
            val turnJson = JSONObject().put(
                "clientContent",
                JSONObject()
                    .put(
                        "turns",
                        JSONArray().put(
                            JSONObject()
                                .put("role", "user")
                                .put("parts", parts)
                        )
                    )
                    .put("turnComplete", true)
            )
            val sent = runCatching { ws.send(turnJson.toString()) }.getOrDefault(false)
            if (sent) {
                awaitingWsTurnResponse = true
                val sentSnapshot = text
                uiScope.launch {
                    delay(12_000L)
                    if (awaitingWsTurnResponse && lastSentUserPrompt == sentSnapshot && !pendingTurnViaFallback) {
                        useGeminiLive = false
                        dispatchToSuperMixedFailover(sentSnapshot, lastSentFrameBase64)
                    }
                }
                return
            }
            useGeminiLive = false
        }

        // Seamless automatic multi-model failover into Sandy's active SUPER MIXED pool
        dispatchToSuperMixedFailover(text, frame)
    }

    fun startSpeechCapture() {
        if (isMicMuted) return
        val sr = recognizer ?: run {
            phase = LiveConnectionPhase.LISTENING
            return
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag().ifBlank { "en-US" })
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                isListening = true
                if (!isSpeaking) phase = LiveConnectionPhase.LISTENING
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {
                val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                audioAmplitude = normalized
            }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                isListening = false
                audioAmplitude = 0f
            }
            override fun onError(error: Int) {
                isListening = false
                audioAmplitude = 0f
                if (!isMicMuted && !isSpeaking) phase = LiveConnectionPhase.LISTENING
            }
            override fun onResults(results: Bundle?) {
                isListening = false
                audioAmplitude = 0f
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim().orEmpty()
                if (spoken.isNotEmpty() && !isSpeaking) {
                    sendUserTurn(spoken)
                } else if (!isMicMuted && !isSpeaking) {
                    phase = LiveConnectionPhase.LISTENING
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim().orEmpty()
                if (partial.isNotEmpty()) partialUserSpeech = partial
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        runCatching { sr.startListening(intent) }.onFailure {
            isListening = false
            phase = LiveConnectionPhase.LISTENING
        }
    }

    fun cleanupAndDismiss() {
        isDialogDisposed = true
        cancelSuperMixAck()
        cancelPendingTtsTailGuard()
        scopedAgentExecutor.stopImmediately()
        proactiveController.releaseAudioRouting()
        wsReconnectJob?.cancel()
        wsReconnectJob = null
        runCatching { liveWs?.close(1000, "User closed") }
        liveWs = null
        liveWsConnected = false
        runCatching { wsClient.connectionPool.evictAll() }
        runCatching {
            recognizer?.stopListening()
            recognizer?.destroy()
        }
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        if (screenShareActive || visualMode == LiveVisualMode.SCREEN_SHARE) {
            LiveScreenShareService.stopSharing(context)
        }
        latestCameraFrameBase64 = null
        lastSentFrameBase64 = null
        onDismiss()
    }

    val micPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && !isMicMuted) {
            startSpeechCapture()
        } else {
            phase = LiveConnectionPhase.LISTENING
        }
    }

    val cameraPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            if (screenShareActive) LiveScreenShareService.stopSharing(context)
            visualMode = LiveVisualMode.CAMERA
        } else {
            Toast.makeText(context, "Camera permission is required for Live Camera.", Toast.LENGTH_SHORT).show()
        }
    }

    val screenShareLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            visualMode = LiveVisualMode.SCREEN_SHARE
            LiveScreenShareService.startSharing(context, result.resultCode, data)
        } else {
            visualMode = LiveVisualMode.VOICE_ONLY
        }
    }

    // Stream live screen share frames to Gemini Live WS when active
    LaunchedEffect(screenShareFrameBase64, visualMode, liveWsConnected) {
        if (visualMode == LiveVisualMode.SCREEN_SHARE && !screenShareFrameBase64.isNullOrBlank()) {
            dispatchFrameToGeminiWs(screenShareFrameBase64!!)
        }
    }

    LaunchedEffect(screenShareError) {
        if (!screenShareError.isNullOrBlank()) {
            Toast.makeText(context, screenShareError, Toast.LENGTH_SHORT).show()
            if (visualMode == LiveVisualMode.SCREEN_SHARE) visualMode = LiveVisualMode.VOICE_ONLY
        }
    }

    // Auto-scroll transcript as new messages arrive
    LaunchedEffect(transcript.size, partialUserSpeech) {
        if (transcript.isNotEmpty()) {
            runCatching { listState.animateScrollToItem(transcript.lastIndex) }
        }
    }

    // Primary Gemini Live WebSocket lifecycle with official safetySettings, pingInterval & bounded exponential reconnect
    LaunchedEffect(useGeminiLive, paidGeminiKey, activeVoice.geminiVoiceName, geminiSafetyThreshold, wsReconnectTrigger) {
        runCatching { liveWs?.close(1000, "Reconnect") }
        liveWs = null
        liveWsConnected = false
        if (!useGeminiLive || paidGeminiKey.isBlank() || isDialogDisposed) {
            phase = if (isMicMuted) LiveConnectionPhase.MUTED else LiveConnectionPhase.LISTENING
            return@LaunchedEffect
        }
        phase = LiveConnectionPhase.CONNECTING
        val req = Request.Builder()
            .url(LiveVoiceModeConfig.GEMINI_LIVE_WS_URL)
            .header("x-goog-api-key", paidGeminiKey)
            .build()
        val parsedSafety = com.example.fusion.reliability.GeminiSafetyThreshold.fromRaw(geminiSafetyThreshold)
        val socket = wsClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val setupPayload = JSONObject().put(
                    "setup",
                    JSONObject()
                        .put("model", LiveVoiceModeConfig.GEMINI_LIVE_MODEL)
                        .put(
                            "generationConfig",
                            JSONObject()
                                .put("responseModalities", JSONArray().put("TEXT"))
                                .put(
                                    "speechConfig",
                                    JSONObject().put(
                                        "voiceConfig",
                                        JSONObject().put(
                                            "prebuiltVoiceConfig",
                                            JSONObject().put("voiceName", activeVoice.geminiVoiceName)
                                        )
                                    )
                                )
                        )
                        .put(
                            "systemInstruction",
                            JSONObject().put(
                                "parts",
                                JSONArray().put(
                                    JSONObject().put(
                                        "text",
                                        com.example.fusion.reliability.AssistantToneConfig.LIVE_VOICE_COMPACT_DIRECTIVE
                                    )
                                )
                            )
                        )
                        .put(
                            "safetySettings",
                            com.example.fusion.reliability.ApiSafetyConfig.buildLiveSetupSafetySettings(parsedSafety)
                        )
                )
                webSocket.send(setupPayload.toString())
                mainHandler.post {
                    wsReconnectAttempt = 0
                    liveWsConnected = true
                    phase = if (isMicMuted) LiveConnectionPhase.MUTED else LiveConnectionPhase.LISTENING
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching {
                    val root = JSONObject(text)
                    val safetyInspection = com.example.fusion.reliability.ResponseSafetyHandler.inspectGeminiResponse(root)
                    if (safetyInspection.isBlocked) {
                        lastWsSafetyBlockReason = safetyInspection.rawReason ?: "SAFETY"
                    }
                    val serverContent = root.optJSONObject("serverContent")
                    val parts = serverContent?.optJSONObject("modelTurn")?.optJSONArray("parts")
                    if (parts != null) {
                        for (i in 0 until parts.length()) {
                            val chunk = parts.optJSONObject(i)?.optString("text").orEmpty()
                            if (chunk.isNotEmpty()) liveReplyBuffer.append(chunk)
                        }
                    }
                    val turnComplete = serverContent?.optBoolean("turnComplete", false) == true
                    if (turnComplete || (safetyInspection.isBlocked && parts == null)) {
                        val reply = liveReplyBuffer.toString().trim()
                        liveReplyBuffer.clear()
                        val blockReason = lastWsSafetyBlockReason
                        val blockKind = safetyInspection.blockKind
                        lastWsSafetyBlockReason = null
                        mainHandler.post {
                            val lastPrompt = lastSentUserPrompt.orEmpty()
                            val langHint = com.example.fusion.reliability.IntentCalibrationEngine.detectLanguageHint(lastPrompt)
                            val isExplicitTurnBlock = safetyInspection.isBlocked || blockReason != null
                            // Module D: turn-scoped recovery — never tear down liveWs or close dialog on a single-turn block
                            cancelSuperMixAck()
                            awaitingWsTurnResponse = false
                            lastSentFrameBase64 = null
                            if (isExplicitTurnBlock && reply.isEmpty()) {
                                isSpeaking = false
                                audioAmplitude = 0f
                                runCatching { tts?.stop() }
                                val notice = com.example.fusion.reliability.ResponseSafetyHandler.buildLocalizedNotice(
                                    blockKind = if (blockKind != com.example.fusion.reliability.ResponseBlockKind.NONE) {
                                        blockKind
                                    } else {
                                        com.example.fusion.reliability.ResponseBlockKind.SAFETY
                                    },
                                    languageHint = langHint
                                )
                                transcript.add(
                                    LiveTranscriptItem(
                                        id = UUID.randomUUID().toString(),
                                        isUser = false,
                                        text = notice,
                                        providerTag = "Gemini Live"
                                    )
                                )
                                phase = if (isMicMuted) LiveConnectionPhase.MUTED else LiveConnectionPhase.LISTENING
                            } else if (reply.isNotEmpty()) {
                                transcript.add(
                                    LiveTranscriptItem(
                                        id = UUID.randomUUID().toString(),
                                        isUser = false,
                                        text = reply,
                                        providerTag = "Gemini Live"
                                    )
                                )
                                speakOut(reply)
                            } else {
                                isSpeaking = false
                                audioAmplitude = 0f
                                phase = if (isMicMuted) LiveConnectionPhase.MUTED else LiveConnectionPhase.LISTENING
                            }
                        }
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                mainHandler.post {
                    liveWsConnected = false
                    liveWs = null
                    val pendingPrompt = lastSentUserPrompt
                    if (awaitingWsTurnResponse && !pendingPrompt.isNullOrBlank() && !pendingTurnViaFallback) {
                        dispatchToSuperMixedFailover(pendingPrompt, lastSentFrameBase64)
                    }
                    if (LiveVoiceReconnectPolicy.shouldReconnect(wsReconnectAttempt, isDialogDisposed)) {
                        val attempt = wsReconnectAttempt
                        wsReconnectAttempt = attempt + 1
                        val delayMs = LiveVoiceReconnectPolicy.backoffDelayMs(attempt)
                        phase = LiveConnectionPhase.CONNECTING
                        wsReconnectJob?.cancel()
                        wsReconnectJob = uiScope.launch {
                            delay(delayMs)
                            if (!isDialogDisposed && useGeminiLive) {
                                wsReconnectTrigger++
                            }
                        }
                    } else {
                        useGeminiLive = false
                        phase = if (isMicMuted) LiveConnectionPhase.MUTED else LiveConnectionPhase.LISTENING
                    }
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                mainHandler.post {
                    liveWsConnected = false
                    liveWs = null
                    val pendingPrompt = lastSentUserPrompt
                    if (awaitingWsTurnResponse && !pendingPrompt.isNullOrBlank() && !pendingTurnViaFallback) {
                        useGeminiLive = false
                        dispatchToSuperMixedFailover(pendingPrompt, lastSentFrameBase64)
                    }
                }
            }
        })
        liveWs = socket
        // Never hang on "Connecting..." if upstream stalls
        uiScope.launch {
            delay(8_000L)
            if (phase == LiveConnectionPhase.CONNECTING && !liveWsConnected) {
                useGeminiLive = false
                phase = if (isMicMuted) LiveConnectionPhase.MUTED else LiveConnectionPhase.LISTENING
            }
        }
    }

    // Receive replies from the active unified engine (Super Mix / selected model / vision fallback)
    LaunchedEffect(latestAssistantReply, isGenerating, ttsReady) {
        if (pendingTurnViaFallback && !isGenerating && !latestAssistantReply.isNullOrBlank() && latestAssistantReply != spokenReplyKey) {
            cancelSuperMixAck()
            spokenReplyKey = latestAssistantReply
            pendingTurnViaFallback = false
            lastSentFrameBase64 = null
            transcript.add(
                LiveTranscriptItem(
                    id = UUID.randomUUID().toString(),
                    isUser = false,
                    text = latestAssistantReply,
                    providerTag = activeRoute.badgeLabel.removePrefix("Engine: ")
                )
            )
            speakOut(latestAssistantReply)
        } else if (!useGeminiLive && !isGenerating && !latestAssistantReply.isNullOrBlank() && latestAssistantReply != spokenReplyKey && transcript.isNotEmpty()) {
            cancelSuperMixAck()
            spokenReplyKey = latestAssistantReply
            transcript.add(
                LiveTranscriptItem(
                    id = UUID.randomUUID().toString(),
                    isUser = false,
                    text = latestAssistantReply,
                    providerTag = activeRoute.badgeLabel.removePrefix("Engine: ")
                )
            )
            speakOut(latestAssistantReply)
        }
    }

    // Proactive silence check-in loop (opt-in, max 2 consecutive nudges)
    LaunchedEffect(proactiveSnap.state, proactiveSnap.lastCheckInPrompt) {
        val nudge = proactiveSnap.lastCheckInPrompt
        if (proactiveSnap.state == ProactiveVoiceState.PROACTIVE_WAIT &&
            !nudge.isNullOrBlank() &&
            !isSpeaking &&
            !isGenerating &&
            !isDialogDisposed
        ) {
            transcript.add(
                LiveTranscriptItem(
                    id = UUID.randomUUID().toString(),
                    isUser = false,
                    text = nudge,
                    providerTag = "Check-In"
                )
            )
            speakOut(nudge, isProactiveCheckIn = true)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            isDialogDisposed = true
            cancelSuperMixAck()
            cancelPendingTtsTailGuard()
            scopedAgentExecutor.stopImmediately()
            proactiveController.releaseAudioRouting()
            wsReconnectJob?.cancel()
            wsReconnectJob = null
            runCatching { liveWs?.close(1000, "User closed") }
            liveWs = null
            runCatching { wsClient.connectionPool.evictAll() }
            latestCameraFrameBase64 = null
            lastSentFrameBase64 = null
            runCatching { recognizer?.destroy() }
            runCatching {
                tts?.stop()
                tts?.shutdown()
            }
            if (LiveScreenShareService.isSharingFlow.value) {
                LiveScreenShareService.stopSharing(context)
            }
        }
    }

    val darkSurface = Color(0xFF0A0C10)
    val darkScrim = Color(0xB30A0C10)
    val pillBg = Color(0xFF1C2029)
    val pillBorder = Color(0x33FFFFFF)

    @OptIn(ExperimentalComposeUiApi::class)
    Dialog(
        onDismissRequest = ::cleanupAndDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .semantics { testTagsAsResourceId = true }
                .background(darkSurface)
                .testTag("live_voice_mode_dialog")
        ) {
            // Layer 1: Full-screen Live Camera preview (when active)
            if (visualMode == LiveVisualMode.CAMERA) {
                LiveCameraPreviewOverlay(
                    onFrameEncoded = { frameB64 ->
                        latestCameraFrameBase64 = frameB64
                        dispatchFrameToGeminiWs(frameB64)
                    },
                    bottomControlsPaddingDp = 172,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                // Clean subtle radial atmosphere (no blur shaders)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color(0xFF0F1420),
                                    darkSurface,
                                    Color(0xFF090B10)
                                )
                            )
                        )
                )
            }

            // Layer 2: Crystal-clear foreground chrome (ZERO blur/haze curtain over CameraX/Screen Share)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Transparent)
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                // Top Bar: Live Connection State Pill + Floating Screen Share Stop Pill
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        color = Color(0xCC161A22),
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier
                            .border(1.dp, pillBorder, RoundedCornerShape(999.dp))
                            .testTag("live_voice_status_pill")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                tint = when (phase) {
                                    LiveConnectionPhase.CONNECTING -> Color(0xFFF5B731)
                                    LiveConnectionPhase.SPEAKING -> Color(0xFF56B4FF)
                                    LiveConnectionPhase.MUTED -> Color(0xFFEF6B6B)
                                    else -> Color(0xFF4AD991)
                                },
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = phase.label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Medium,
                                color = Color.White
                            )
                        }
                    }

                    if (visualMode == LiveVisualMode.SCREEN_SHARE || screenShareActive) {
                        Spacer(modifier = Modifier.size(10.dp))
                        Surface(
                            color = Color(0xDDDC2626),
                            shape = RoundedCornerShape(999.dp),
                            onClick = {
                                LiveScreenShareService.stopSharing(context)
                                visualMode = LiveVisualMode.VOICE_ONLY
                            },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("live_screen_share_stop_pill")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.StopCircle,
                                    contentDescription = "Stop sharing screen",
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Sharing Screen • Stop",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                            }
                        }
                    }
                }

                // Active Engine Badge (shows which model / Super Mix drives all 3 modes)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        color = if (activeRoute.isSuperMix) Color(0xCC1E293B) else Color(0xCC161A22),
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier
                            .border(
                                1.dp,
                                if (activeRoute.isSuperMix) Color(0x8860A5FA) else pillBorder,
                                RoundedCornerShape(999.dp)
                            )
                            .testTag("live_voice_engine_badge")
                    ) {
                        Text(
                            text = activeRoute.badgeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = Color.White.copy(alpha = 0.94f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    RainbowServerBrandBadge(
                        latencyMs = gatewayLatencyMs,
                        activeProviderCount = activeProviderCount,
                        compact = true
                    )
                }

                // Non-blocking banner when a text-only model auto-routes Screen View frames to a vision model
                if (activeRoute.usedVisionFallback && !activeRoute.fallbackBannerMessage.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 6.dp),
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Surface(
                            color = Color(0xCC3B2F0B),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .border(1.dp, Color(0x99F5B731), RoundedCornerShape(10.dp))
                                .testTag("live_voice_vision_fallback_banner")
                        ) {
                            Text(
                                text = activeRoute.fallbackBannerMessage.orEmpty(),
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFFFFE6A3),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                }

                // Compact Pillar 1/2 top pills: Language indicator, Proactive Check-In toggle, Mode switcher & Barge-in
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        color = Color(0xCC161A22),
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier
                            .border(1.dp, pillBorder, RoundedCornerShape(999.dp))
                            .testTag("live_voice_language_pill")
                    ) {
                        Text(
                            text = proactiveSnap.languageBadge,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.90f),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                    Surface(
                        color = if (proactiveSnap.proactiveCheckInEnabled) Color(0xCC1D4ED8) else Color(0xCC161A22),
                        shape = RoundedCornerShape(999.dp),
                        onClick = { proactiveController.toggleProactiveCheckIn() },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .border(1.dp, pillBorder, RoundedCornerShape(999.dp))
                            .testTag("live_voice_proactive_toggle")
                    ) {
                        Text(
                            text = if (proactiveSnap.proactiveCheckInEnabled) "Check-In: ON" else "Check-In: OFF",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                    Surface(
                        color = Color(0xCC1E1B4B),
                        shape = RoundedCornerShape(999.dp),
                        onClick = { showCloudVoiceLibrary = true },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .border(1.dp, pillBorder, RoundedCornerShape(999.dp))
                            .testTag("live_voice_cloud_voices_pill")
                    ) {
                        Text(
                            text = "Voice: ${com.example.voice.CloudVoiceLibrary.findById(activeCloudVoiceId).displayName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                    Surface(
                        color = if (!scopedAgentModeSelected && visualMode != LiveVisualMode.SCREEN_SHARE) Color(0xCC2563EB) else Color(0xCC161A22),
                        shape = RoundedCornerShape(999.dp),
                        onClick = {
                            scopedAgentModeSelected = false
                            showScopedAgentOnboarding = false
                            if (screenShareActive) LiveScreenShareService.stopSharing(context)
                            visualMode = LiveVisualMode.VOICE_ONLY
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .border(1.dp, pillBorder, RoundedCornerShape(999.dp))
                            .testTag("live_mode_voice")
                    ) {
                        Text(
                            text = "Voice",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                        )
                    }
                    Surface(
                        color = if (visualMode == LiveVisualMode.SCREEN_SHARE) Color(0xCC2563EB) else Color(0xCC161A22),
                        shape = RoundedCornerShape(999.dp),
                        onClick = {
                            scopedAgentModeSelected = false
                            showScopedAgentOnboarding = false
                            val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
                            if (mgr != null) {
                                runCatching { screenShareLauncher.launch(mgr.createScreenCaptureIntent()) }
                            }
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .border(1.dp, pillBorder, RoundedCornerShape(999.dp))
                            .testTag("live_mode_screen_view")
                    ) {
                        Text(
                            text = "Screen",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                        )
                    }
                    Surface(
                        color = if (scopedAgentModeSelected) Color(0xCC7C3AED) else Color(0xCC161A22),
                        shape = RoundedCornerShape(999.dp),
                        onClick = {
                            scopedAgentModeSelected = true
                            if (!QaAccessibilityService.isAccessibilityServiceEnabled(context)) {
                                showScopedAgentOnboarding = true
                            } else {
                                showScopedAgentOnboarding = false
                                Toast.makeText(context, "Scoped Agent ready — specify an app & task", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .border(1.dp, pillBorder, RoundedCornerShape(999.dp))
                            .testTag("live_mode_scoped_agent")
                    ) {
                        Text(
                            text = "Agent",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                        )
                    }
                }

                if (isSpeaking) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 4.dp),
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Surface(
                            color = Color(0xDD2563EB),
                            shape = RoundedCornerShape(999.dp),
                            onClick = {
                                cancelSuperMixAck()
                                cancelPendingTtsTailGuard()
                                runCatching { tts?.stop() }
                                isSpeaking = false
                                audioAmplitude = 0f
                                proactiveController.onUserBargeIn()
                                if (!isMicMuted) startSpeechCapture()
                            },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("live_voice_barge_in_button")
                        ) {
                            Text(
                                text = "Interrupt / Speak Now",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                            )
                        }
                    }
                }

                if (showScopedAgentOnboarding) {
                    ScopedAgentOnboardingCard(
                        onDismiss = {
                            showScopedAgentOnboarding = false
                            scopedAgentModeSelected = false
                        },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                    )
                }

                // Scrollable Real-Time Duplex Transcript Feed (center)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                ) {
                    if (transcript.isEmpty() && partialUserSpeech.isBlank() && visualMode == LiveVisualMode.VOICE_ONLY) {
                        Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            LiveVoiceOrb(
                                amplitude = audioAmplitude,
                                isActive = isListening || isSpeaking,
                                voiceLabel = activeVoice.displayName,
                                modifier = Modifier.size(136.dp)
                            )
                            Text(
                                text = activeVoice.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                color = Color.White.copy(alpha = 0.85f)
                            )
                        }
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("live_voice_transcript_feed"),
                            contentPadding = PaddingValues(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(transcript, key = { it.id }) { item ->
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalAlignment = if (item.isUser) Alignment.End else Alignment.Start
                                ) {
                                    Surface(
                                        color = if (item.isUser) {
                                            Color(0xFF2563EB).copy(alpha = 0.90f)
                                        } else {
                                            Color(0xCC181C24)
                                        },
                                        shape = RoundedCornerShape(18.dp),
                                        modifier = Modifier.widthIn(max = 310.dp)
                                    ) {
                                        Text(
                                            text = item.text,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = Color.White,
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                                        )
                                    }
                                    if (!item.isUser) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            IconButton(
                                                onClick = {
                                                    clipboard.setText(AnnotatedString(item.text))
                                                    Toast.makeText(context, "Copied reply", Toast.LENGTH_SHORT).show()
                                                },
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("live_reply_copy_button")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Outlined.ContentCopy,
                                                    contentDescription = "Copy reply",
                                                    tint = Color.White.copy(alpha = 0.72f),
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                            IconButton(
                                                onClick = { speakOut(item.text) },
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("live_reply_replay_button")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                                                    contentDescription = "Replay audio",
                                                    tint = Color.White.copy(alpha = 0.72f),
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            if (partialUserSpeech.isNotBlank()) {
                                item(key = "live_partial_user") {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End
                                    ) {
                                        Text(
                                            text = "\"$partialUserSpeech...\"",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color.White.copy(alpha = 0.70f),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Exact 5-Pill Bottom Control Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .testTag("live_voice_5_pill_bar"),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Pill 1: Camera / Screen Share (ONLY 2-item popup: Camera, Share Screen)
                    Box {
                        Surface(
                            color = if (visualMode != LiveVisualMode.VOICE_ONLY) Color(0xFF2563EB) else pillBg,
                            shape = CircleShape,
                            modifier = Modifier
                                .border(1.dp, pillBorder, CircleShape)
                                .testTag("live_pill_camera_screen")
                        ) {
                            IconButton(
                                onClick = { showShareMenu = true },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .size(52.dp)
                            ) {
                                Icon(
                                    imageVector = if (visualMode == LiveVisualMode.SCREEN_SHARE) Icons.Rounded.ScreenShare else Icons.Rounded.Videocam,
                                    contentDescription = "Camera or share screen",
                                    tint = Color.White,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        @OptIn(ExperimentalComposeUiApi::class)
                        DropdownMenu(
                            expanded = showShareMenu,
                            onDismissRequest = { showShareMenu = false },
                            containerColor = Color(0xFF1A1F28),
                            modifier = Modifier.semantics { testTagsAsResourceId = true }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Camera", color = Color.White) },
                                leadingIcon = {
                                    Icon(Icons.Rounded.PhotoCamera, contentDescription = null, tint = Color.White)
                                },
                                onClick = {
                                    showShareMenu = false
                                    if (visualMode == LiveVisualMode.CAMERA) {
                                        visualMode = LiveVisualMode.VOICE_ONLY
                                    } else {
                                        val hasCam = ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.CAMERA
                                        ) == PackageManager.PERMISSION_GRANTED
                                        if (hasCam) {
                                            if (screenShareActive) LiveScreenShareService.stopSharing(context)
                                            visualMode = LiveVisualMode.CAMERA
                                        } else {
                                            cameraPermLauncher.launch(Manifest.permission.CAMERA)
                                        }
                                    }
                                },
                                modifier = Modifier.testTag("live_share_option_camera")
                            )
                            DropdownMenuItem(
                                text = { Text("Share Screen", color = Color.White) },
                                leadingIcon = {
                                    Icon(Icons.Rounded.ScreenShare, contentDescription = null, tint = Color.White)
                                },
                                onClick = {
                                    showShareMenu = false
                                    val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
                                    if (mgr != null) {
                                        runCatching { screenShareLauncher.launch(mgr.createScreenCaptureIntent()) }
                                            .onFailure {
                                                Toast.makeText(context, "Screen share unavailable on this device.", Toast.LENGTH_SHORT).show()
                                            }
                                    }
                                },
                                modifier = Modifier.testTag("live_share_option_screen")
                            )
                        }
                    }

                    // Pill 2: Speaker Output Mute / Unmute
                    Surface(
                        color = if (isSpeakerMuted) Color(0xFF3B2424) else pillBg,
                        shape = CircleShape,
                        modifier = Modifier
                            .border(1.dp, pillBorder, CircleShape)
                            .testTag("live_pill_speaker_mute")
                    ) {
                        IconButton(
                            onClick = {
                                isSpeakerMuted = !isSpeakerMuted
                                if (isSpeakerMuted) {
                                    runCatching { tts?.stop() }
                                    isSpeaking = false
                                    audioAmplitude = 0f
                                }
                            },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(52.dp)
                        ) {
                            Icon(
                                imageVector = if (isSpeakerMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                                contentDescription = if (isSpeakerMuted) "Unmute speaker" else "Mute speaker",
                                tint = if (isSpeakerMuted) Color(0xFFEF6B6B) else Color.White,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }

                    // Pill 3: Microphone Mute / Unmute (also triggers listening turn)
                    Surface(
                        color = when {
                            isMicMuted -> Color(0xFF3B2424)
                            isListening -> Color(0xFF1D4ED8)
                            else -> pillBg
                        },
                        shape = CircleShape,
                        modifier = Modifier
                            .border(1.dp, pillBorder, CircleShape)
                            .testTag("live_pill_mic_mute")
                    ) {
                        IconButton(
                            onClick = {
                                if (isListening) {
                                    runCatching { recognizer?.stopListening() }
                                    isListening = false
                                    isMicMuted = true
                                    phase = LiveConnectionPhase.MUTED
                                } else {
                                    isMicMuted = false
                                    val granted = ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.RECORD_AUDIO
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (granted) startSpeechCapture() else micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(52.dp)
                        ) {
                            Icon(
                                imageVector = if (isMicMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                                contentDescription = if (isMicMuted) "Unmute microphone" else "Speak or mute microphone",
                                tint = if (isMicMuted) Color(0xFFEF6B6B) else Color.White,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }

                    // Pill 4: Settings Gear -> Minimal Voice Settings Sheet
                    Surface(
                        color = pillBg,
                        shape = CircleShape,
                        modifier = Modifier
                            .border(1.dp, pillBorder, CircleShape)
                            .testTag("live_pill_settings")
                    ) {
                        IconButton(
                            onClick = { showVoiceSettings = true },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(52.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Settings,
                                contentDescription = "Voice settings",
                                tint = Color.White,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }

                    // Pill 5: Red End Call / Hangup
                    Surface(
                        color = Color(0xFFDC2626),
                        shape = CircleShape,
                        modifier = Modifier.testTag("live_pill_end_call")
                    ) {
                        IconButton(
                            onClick = ::cleanupAndDismiss,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(52.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CallEnd,
                                contentDescription = "End live voice call",
                                tint = Color.White,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }

                // Bottom "+ Ask anything" compact text composer directly underneath 5-pill bar
                Surface(
                    color = Color(0xFF171B24),
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 12.dp)
                        .border(1.dp, pillBorder, RoundedCornerShape(999.dp))
                        .testTag("live_voice_text_composer")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.65f),
                            modifier = Modifier.size(18.dp)
                        )
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            if (typedInput.isEmpty()) {
                                Text(
                                    text = "Ask anything",
                                    color = Color.White.copy(alpha = 0.50f),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                            BasicTextField(
                                value = typedInput,
                                onValueChange = { typedInput = it },
                                singleLine = true,
                                textStyle = TextStyle(color = Color.White, fontSize = 15.sp),
                                cursorBrush = SolidColor(Color.White),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("live_voice_ask_input")
                            )
                        }
                        IconButton(
                            onClick = {
                                val msg = typedInput.trim()
                                if (msg.isNotEmpty()) {
                                    typedInput = ""
                                    sendUserTurn(msg)
                                }
                            },
                            enabled = typedInput.isNotBlank(),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("live_voice_send_text_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = "Send message",
                                tint = if (typedInput.isNotBlank()) Color(0xFF60A5FA) else Color.White.copy(alpha = 0.35f),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    if (showVoiceSettings) {
        LiveVoiceSettingsSheet(
            selectedVoiceId = activeVoiceId,
            audioAmplitude = audioAmplitude,
            isPreviewPlaying = isPreviewPlaying,
            onSelectVoice = { preset ->
                activeVoiceId = preset.id
                onSelectVoiceId(preset.id)
                val preview = LiveVoiceLibrary.previewTextForLocale(
                    preset,
                    Locale.getDefault().toLanguageTag().ifBlank { "en-US" }
                )
                speakOut(preview, preset = preset, isPreview = true)
            },
            onDismiss = { showVoiceSettings = false }
        )
    }

    if (showCloudVoiceLibrary) {
        VoiceLibrarySheet(
            selectedVoiceId = activeCloudVoiceId,
            previewingVoiceId = previewingCloudVoiceId,
            onSelectVoice = { persona ->
                val saved = com.example.voice.CloudVoiceLibrary.saveSelectedVoiceId(context, persona.voiceId)
                activeCloudVoiceId = saved
                previewingCloudVoiceId = saved
                speakOut(persona.previewText, preset = activeVoice, isPreview = true)
            },
            onPreviewVoice = { persona ->
                previewingCloudVoiceId = persona.voiceId
                speakOut(persona.previewText, preset = activeVoice, isPreview = true)
            },
            onDismiss = {
                previewingCloudVoiceId = null
                showCloudVoiceLibrary = false
            }
        )
    }
}
