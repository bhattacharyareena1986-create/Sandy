package com.example.ui.components

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import com.example.models.HostingProvider
import com.example.security.SecureCredentialStore
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

private val VOICE_LOCALES = listOf(
    "en-US" to "English",
    "bn-IN" to "বাংলা",
    "hi-IN" to "हिन्दी"
)

internal object LiveVoiceModeConfig {
    const val GEMINI_LIVE_WS_URL =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    const val GEMINI_LIVE_MODEL = "models/gemini-live-1"
}

/**
 * Hands-free BN / HI / EN Live Voice Mode overlay for Playground.
 * Supports optional Gemini Live BidiGenerateContent WebSocket duplex turns when a Gemini Key
 * is configured, and falls back automatically to the on-device EN / BN / HI SpeechRecognizer +
 * TextToSpeech pipeline while cleanly releasing all audio and socket resources on dismiss.
 */
@Composable
fun LiveVoiceModeDialog(
    latestAssistantReply: String?,
    isGenerating: Boolean,
    onSendSpokenPrompt: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val paidGeminiKey = remember(context) {
        runCatching {
            val store = SecureCredentialStore(context)
            val paid = store.getPaidGeminiKey()?.trim().orEmpty()
            paid.ifEmpty { store.getApiKey(HostingProvider.GEMINI_PLATFORM_DIRECT)?.trim().orEmpty() }
        }.getOrDefault("")
    }
    var useGeminiLive by remember(paidGeminiKey) { mutableStateOf(paidGeminiKey.isNotEmpty()) }
    var selectedLangTag by remember { mutableStateOf("en-US") }
    var statusLabel by remember { mutableStateOf("Tap Speak to start") }
    var lastHeard by remember { mutableStateOf("") }
    var isListening by remember { mutableStateOf(false) }
    var isSpeaking by remember { mutableStateOf(false) }
    var spokenReplyKey by remember { mutableStateOf(latestAssistantReply) }
    var ttsReady by remember { mutableStateOf(false) }
    var liveWsConnected by remember { mutableStateOf(false) }
    var liveWs by remember { mutableStateOf<WebSocket?>(null) }
    val liveReplyBuffer = remember { StringBuilder() }

    val wsClient = remember {
        OkHttpClient.Builder()
            .connectTimeout(8_000L, TimeUnit.MILLISECONDS)
            .readTimeout(0L, TimeUnit.MILLISECONDS)
            .pingInterval(20_000L, TimeUnit.MILLISECONDS)
            .build()
    }

    val tts = remember(context) {
        TextToSpeech(context) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
        }
    }

    val recognizer = remember(context) {
        if (SpeechRecognizer.isRecognitionAvailable(context)) {
            SpeechRecognizer.createSpeechRecognizer(context)
        } else null
    }

    fun speakOut(text: String) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        if (!ttsReady) {
            statusLabel = "Reply ready"
            return
        }
        isSpeaking = true
        statusLabel = "Speaking..."
        tts.language = Locale.forLanguageTag(selectedLangTag)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                mainHandler.post {
                    isSpeaking = false
                    statusLabel = "Tap Speak for next turn"
                }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                mainHandler.post {
                    isSpeaking = false
                    statusLabel = "Tap Speak to continue"
                }
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                mainHandler.post {
                    isSpeaking = false
                    statusLabel = "Tap Speak to continue"
                }
            }
        })
        tts.speak(cleaned.take(1500), TextToSpeech.QUEUE_FLUSH, null, "live_voice_${System.nanoTime()}")
    }

    LaunchedEffect(useGeminiLive, paidGeminiKey) {
        runCatching { liveWs?.close(1000, "Mode switched") }
        liveWs = null
        liveWsConnected = false
        if (!useGeminiLive || paidGeminiKey.isBlank()) return@LaunchedEffect

        statusLabel = "Connecting Gemini Live..."
        val req = Request.Builder()
            .url(LiveVoiceModeConfig.GEMINI_LIVE_WS_URL)
            .header("x-goog-api-key", paidGeminiKey)
            .build()
        val socket = wsClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val setupPayload = JSONObject().put(
                    "setup",
                    JSONObject()
                        .put("model", LiveVoiceModeConfig.GEMINI_LIVE_MODEL)
                        .put(
                            "generationConfig",
                            JSONObject().put("responseModalities", JSONArray().put("TEXT"))
                        )
                )
                webSocket.send(setupPayload.toString())
                mainHandler.post {
                    liveWsConnected = true
                    statusLabel = "Gemini Live ready — tap Speak"
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching {
                    val root = JSONObject(text)
                    val serverContent = root.optJSONObject("serverContent") ?: return@runCatching
                    val parts = serverContent.optJSONObject("modelTurn")?.optJSONArray("parts")
                    if (parts != null) {
                        for (i in 0 until parts.length()) {
                            val chunk = parts.optJSONObject(i)?.optString("text").orEmpty()
                            if (chunk.isNotEmpty()) liveReplyBuffer.append(chunk)
                        }
                    }
                    if (serverContent.optBoolean("turnComplete", false)) {
                        val reply = liveReplyBuffer.toString().trim()
                        liveReplyBuffer.clear()
                        if (reply.isNotEmpty()) {
                            mainHandler.post { speakOut(reply) }
                        }
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val codePart = response?.code?.let { "HTTP $it" }
                val detailPart = t.localizedMessage?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                val reasonText = listOfNotNull(codePart, detailPart).joinToString(" • ").take(120)
                mainHandler.post {
                    liveWsConnected = false
                    liveWs = null
                    useGeminiLive = false
                    statusLabel = "Live WebSocket unavailable ($reasonText) — switched to On-Device"
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                mainHandler.post {
                    liveWsConnected = false
                    liveWs = null
                }
            }
        })
        liveWs = socket
    }

    fun startListening() {
        val sr = recognizer ?: run {
            statusLabel = "Speech recognition unavailable on this device."
            return
        }
        runCatching { tts.stop() }
        isSpeaking = false
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, selectedLangTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                isListening = true
                statusLabel = "Listening..."
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                isListening = false
                statusLabel = "Thinking..."
            }
            override fun onError(error: Int) {
                isListening = false
                statusLabel = "Tap Speak to try again"
            }
            override fun onResults(results: Bundle?) {
                isListening = false
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim().orEmpty()
                if (text.isNotEmpty()) {
                    lastHeard = text
                    val activeWs = liveWs
                    if (useGeminiLive && liveWsConnected && activeWs != null) {
                        statusLabel = "Streaming Gemini Live..."
                        val turnJson = JSONObject().put(
                            "clientContent",
                            JSONObject()
                                .put(
                                    "turns",
                                    JSONArray().put(
                                        JSONObject()
                                            .put("role", "user")
                                            .put("parts", JSONArray().put(JSONObject().put("text", text)))
                                    )
                                )
                                .put("turnComplete", true)
                        )
                        val sent = runCatching { activeWs.send(turnJson.toString()) }.getOrDefault(false)
                        if (!sent) {
                            useGeminiLive = false
                            statusLabel = "Sending..."
                            onSendSpokenPrompt(text)
                        }
                    } else {
                        statusLabel = "Sending..."
                        onSendSpokenPrompt(text)
                    }
                } else {
                    statusLabel = "Didn't catch that — tap Speak"
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim().orEmpty()
                if (partial.isNotEmpty()) lastHeard = partial
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        runCatching { sr.startListening(intent) }.onFailure {
            isListening = false
            statusLabel = "Could not start microphone."
        }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startListening()
        else statusLabel = "Microphone permission required for Live Voice."
    }

    LaunchedEffect(latestAssistantReply, isGenerating, ttsReady) {
        if (!useGeminiLive && !isGenerating && !latestAssistantReply.isNullOrBlank() && latestAssistantReply != spokenReplyKey) {
            spokenReplyKey = latestAssistantReply
            speakOut(latestAssistantReply)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { liveWs?.close(1000, "Dialog closed") }
            liveWs = null
            runCatching { recognizer?.destroy() }
            runCatching {
                tts.stop()
                tts.shutdown()
            }
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(28.dp),
            tonalElevation = 4.dp,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("live_voice_mode_dialog")
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (useGeminiLive) "Gemini Live Voice" else "Live Voice Mode",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.Outlined.Close, contentDescription = "Close live voice mode")
                    }
                }

                if (paidGeminiKey.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = useGeminiLive,
                            onClick = { useGeminiLive = true },
                            label = { Text("Gemini Live", style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        )
                        FilterChip(
                            selected = !useGeminiLive,
                            onClick = { useGeminiLive = false },
                            label = { Text("On-Device", style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    VOICE_LOCALES.forEach { (tag, label) ->
                        FilterChip(
                            selected = selectedLangTag == tag,
                            onClick = { selectedLangTag = tag },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .size(84.dp)
                        .background(
                            color = if (isListening || isSpeaking) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isListening || isSpeaking) Icons.Outlined.GraphicEq else Icons.Outlined.Mic,
                        contentDescription = null,
                        tint = if (isListening || isSpeaking) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(40.dp)
                    )
                }

                Text(
                    text = if (isGenerating && !useGeminiLive) "Thinking..." else statusLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center
                )

                if (lastHeard.isNotBlank()) {
                    Text(
                        text = "\"$lastHeard\"",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.height(2.dp))

                Button(
                    onClick = {
                        if (isListening) {
                            runCatching { recognizer?.stopListening() }
                            isListening = false
                        } else {
                            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                            if (granted) startListening()
                            else permLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("live_voice_speak_button")
                ) {
                    Text(if (isListening) "Stop Listening" else "Speak")
                }
            }
        }
    }
}
