package com.example.voice

import android.graphics.Bitmap
import android.util.Base64
import androidx.annotation.Keep
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure Kotlin contract for the Minimal Voice Settings Sheet.
 * STRICT EXCLUSION: Only `VOICE_PRESET_ID` is allowed — no personality,
 * voice activation, voice speed slider, or output device selector keys.
 */
object LiveVoiceSettingsKeys {
    const val VOICE_PRESET_ID = "voice_preset_id"
    val ALLOWED_KEYS: Set<String> = setOf(VOICE_PRESET_ID)
}

/**
 * Pure Kotlin policy for bounded WebSocket exponential-backoff reconnection.
 * Schedule: 1s -> 2s -> 4s (max 3 attempts), then seamless fallback to SUPER MIXED.
 */
object LiveVoiceReconnectPolicy {
    const val MAX_RECONNECT_ATTEMPTS = 3
    private const val BASE_DELAY_MS = 1_000L

    fun shouldReconnect(attemptIndex: Int, isDialogDisposed: Boolean): Boolean =
        !isDialogDisposed && attemptIndex in 0 until MAX_RECONNECT_ATTEMPTS

    fun backoffDelayMs(attemptIndex: Int): Long {
        val clamped = attemptIndex.coerceIn(0, MAX_RECONNECT_ATTEMPTS - 1)
        return BASE_DELAY_MS shl clamped // 1000ms, 2000ms, 4000ms
    }
}

/**
 * Pure Kotlin half-duplex echo guard constants so TTS speaker output never
 * re-triggers SpeechRecognizer into a self-hearing echo loop.
 */
object LiveAudioHygieneConfig {
    const val TTS_END_TAIL_GUARD_MS = 250L
    const val WS_PING_INTERVAL_MS = 20_000L
}

@Keep
data class LiveVoicePreset(
    val id: String,
    val displayName: String,
    val description: String,
    val geminiVoiceName: String,
    val ttsPitch: Float,
    val ttsSpeechRate: Float,
    val preferredGenderTag: String,
    val previewSampleEn: String,
    val previewSampleBn: String,
    val previewSampleHi: String
)

/**
 * Exact Top 10 curated distinct voice presets mapped to real Gemini Live voice IDs
 * and tuned Android TextToSpeech pitch/rate fallback profiles across EN / BN / HI.
 */
object LiveVoiceLibrary {
    const val DEFAULT_VOICE_ID = "ara"

    val ALL_VOICES: List<LiveVoicePreset> = listOf(
        LiveVoicePreset(
            id = "ara",
            displayName = "Ara",
            description = "Warm & friendly",
            geminiVoiceName = "Aoede",
            ttsPitch = 1.06f,
            ttsSpeechRate = 0.98f,
            preferredGenderTag = "female",
            previewSampleEn = "Hi, I'm Ara. Warm, friendly, and ready whenever you are.",
            previewSampleBn = "নমস্কার, আমি আরা। উষ্ণ ও বন্ধুত্বপূর্ণ কণ্ঠে আমি তৈরি।",
            previewSampleHi = "नमस्ते, मैं आरा हूँ। मैं आपकी मदद के लिए तैयार हूँ।"
        ),
        LiveVoicePreset(
            id = "leo",
            displayName = "Leo",
            description = "Authoritative & strong",
            geminiVoiceName = "Charon",
            ttsPitch = 0.80f,
            ttsSpeechRate = 0.94f,
            preferredGenderTag = "male",
            previewSampleEn = "Hello, I'm Leo. Authoritative, strong, and focused on clarity.",
            previewSampleBn = "নমস্কার, আমি লিও। স্পষ্ট ও দৃঢ় কণ্ঠে আপনার সাথে।",
            previewSampleHi = "नमस्ते, मैं लियो हूँ। स्पष्ट और दमदार आवाज़ में।"
        ),
        LiveVoicePreset(
            id = "luna",
            displayName = "Luna",
            description = "Gentle & calm",
            geminiVoiceName = "Leda",
            ttsPitch = 1.09f,
            ttsSpeechRate = 0.91f,
            preferredGenderTag = "female",
            previewSampleEn = "Hello, I'm Luna. Gentle, calm, and thoughtful.",
            previewSampleBn = "নমস্কার, আমি লুনা। শান্ত ও কোমল কণ্ঠ।",
            previewSampleHi = "नमस्ते, मैं लूना हूँ। शांत और सौम्य आवाज़।"
        ),
        LiveVoicePreset(
            id = "orion",
            displayName = "Orion",
            description = "Rich & cinematic",
            geminiVoiceName = "Orus",
            ttsPitch = 0.84f,
            ttsSpeechRate = 0.93f,
            preferredGenderTag = "male",
            previewSampleEn = "I'm Orion. Rich, cinematic, and steady.",
            previewSampleBn = "আমি ওরিয়ন। গভীর ও সমৃদ্ধ কণ্ঠস্বর।",
            previewSampleHi = "मैं ओरियन हूँ। गहरी और प्रभावशाली आवाज़।"
        ),
        LiveVoicePreset(
            id = "iris",
            displayName = "Iris",
            description = "Upbeat & clear",
            geminiVoiceName = "Zephyr",
            ttsPitch = 1.12f,
            ttsSpeechRate = 1.06f,
            preferredGenderTag = "female",
            previewSampleEn = "Hi! I'm Iris. Upbeat, clear, and quick to jump in.",
            previewSampleBn = "হাই, আমি আইরিস। প্রাণবন্ত ও স্পষ্ট!",
            previewSampleHi = "नमस्ते! मैं आइरिस हूँ। साफ़ और ऊर्जावान आवाज़।"
        ),
        LiveVoicePreset(
            id = "atlas",
            displayName = "Atlas",
            description = "Confident & steady",
            geminiVoiceName = "Fenrir",
            ttsPitch = 0.88f,
            ttsSpeechRate = 0.97f,
            preferredGenderTag = "male",
            previewSampleEn = "I'm Atlas. Confident, steady, and ready to solve this.",
            previewSampleBn = "আমি অ্যাটলাস। আত্মবিশ্বাসী ও স্থির।",
            previewSampleHi = "मैं एटलस हूँ। आत्मविश्वासी और स्थिर आवाज़।"
        ),
        LiveVoicePreset(
            id = "carina",
            displayName = "Carina",
            description = "Soft & empathetic",
            geminiVoiceName = "Callirrhoe",
            ttsPitch = 1.04f,
            ttsSpeechRate = 0.94f,
            preferredGenderTag = "female",
            previewSampleEn = "I'm Carina. Soft, empathetic, and here to listen.",
            previewSampleBn = "আমি কারিনা। নরম ও সহানুভূতিশীল কণ্ঠ।",
            previewSampleHi = "मैं कैरीना हूँ। कोमल और सहज आवाज़।"
        ),
        LiveVoicePreset(
            id = "helix",
            displayName = "Helix",
            description = "Bold & dynamic",
            geminiVoiceName = "Puck",
            ttsPitch = 0.96f,
            ttsSpeechRate = 1.07f,
            preferredGenderTag = "male",
            previewSampleEn = "Hey! I'm Helix. Bold, dynamic, and full of energy.",
            previewSampleBn = "হাই, আমি হেলিক্স। সাহসী ও গতিশীল কণ্ঠ!",
            previewSampleHi = "हे! मैं हेलिक्स हूँ। दमदार और तेज़ आवाज़।"
        ),
        LiveVoicePreset(
            id = "liora",
            displayName = "Liora",
            description = "Calm & grounded",
            geminiVoiceName = "Kore",
            ttsPitch = 1.00f,
            ttsSpeechRate = 0.96f,
            preferredGenderTag = "neutral",
            previewSampleEn = "I'm Liora. Calm, grounded, and easy to follow.",
            previewSampleBn = "আমি লিওরা। শান্ত ও ভারসাম্যপূর্ণ কণ্ঠ।",
            previewSampleHi = "मैं लियोरा हूँ। शांत और संतुलित आवाज़।"
        ),
        LiveVoicePreset(
            id = "rex",
            displayName = "Rex",
            description = "Crisp & professional",
            geminiVoiceName = "Alnilam",
            ttsPitch = 0.90f,
            ttsSpeechRate = 1.02f,
            preferredGenderTag = "male",
            previewSampleEn = "I'm Rex. Crisp, professional, and direct.",
            previewSampleBn = "আমি রেক্স। স্পষ্ট ও পেশাদার কণ্ঠ।",
            previewSampleHi = "मैं रेक्स हूँ। साफ़ और पेशेवर आवाज़।"
        )
    )

    fun findById(id: String?): LiveVoicePreset {
        val normalized = id?.trim()?.lowercase().orEmpty()
        return ALL_VOICES.firstOrNull { it.id == normalized }
            ?: ALL_VOICES.firstOrNull { it.geminiVoiceName.equals(normalized, ignoreCase = true) }
            ?: ALL_VOICES.first()
    }

    fun previewTextForLocale(preset: LiveVoicePreset, languageTag: String): String = when {
        languageTag.startsWith("bn", ignoreCase = true) -> preset.previewSampleBn
        languageTag.startsWith("hi", ignoreCase = true) -> preset.previewSampleHi
        else -> preset.previewSampleEn
    }
}

enum class LiveConnectionPhase(val label: String) {
    CONNECTING("Connecting..."),
    LISTENING("Listening / Go ahead"),
    SPEAKING("Speaking"),
    MUTED("Mic muted"),
    THINKING("Thinking...")
}

enum class LiveVisualMode {
    VOICE_ONLY,
    CAMERA,
    SCREEN_SHARE
}

data class LiveTranscriptItem(
    val id: String,
    val isUser: Boolean,
    val text: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val providerTag: String? = null
)

/**
 * Pure Kotlin hardware-budget frame throttler for vivo Y21 5G (4 GB RAM, Mali-G57 MC2).
 * Strictly caps CameraX and MediaProjection sampling to <= 1 FPS (1000ms interval)
 * and downscales the longest edge to <= 640px (under the 720px ceiling) while preserving aspect ratio.
 */
class LiveFrameThrottler(
    val minIntervalMs: Long = DEFAULT_MIN_INTERVAL_MS,
    val maxEdgePx: Int = DEFAULT_MAX_EDGE_PX
) {
    @Volatile
    private var lastDispatchedAtMs: Long = 0L

    fun shouldDispatch(nowMs: Long, forceKeyframe: Boolean = false): Boolean {
        val last = lastDispatchedAtMs
        if (!forceKeyframe && last != 0L && (nowMs - last) < minIntervalMs) {
            return false
        }
        lastDispatchedAtMs = nowMs
        return true
    }

    fun reset() {
        lastDispatchedAtMs = 0L
    }

    fun computeScaledDimensions(srcWidth: Int, srcHeight: Int): Pair<Int, Int> {
        val safeW = srcWidth.coerceAtLeast(1)
        val safeH = srcHeight.coerceAtLeast(1)
        val longest = max(safeW, safeH)
        if (longest <= maxEdgePx) return safeW to safeH
        val scale = maxEdgePx.toFloat() / longest.toFloat()
        val dstW = (safeW * scale).roundToInt().coerceAtLeast(1)
        val dstH = (safeH * scale).roundToInt().coerceAtLeast(1)
        return dstW to dstH
    }

    companion object {
        const val DEFAULT_MIN_INTERVAL_MS = 1_000L // Strictly 1 FPS
        const val DEFAULT_MAX_EDGE_PX = 640 // Strictly <= 720px ceiling
        const val DEFAULT_JPEG_QUALITY = 70
    }
}

/**
 * Encodes a [Bitmap] to a bounded <= 640px JPEG (quality 70%) Base64 string and
 * recycles temporary scaled bitmaps immediately to stay well below 120 MB heap.
 */
object LiveFrameEncoder {
    fun encodeBitmapToJpegBase64(
        source: Bitmap,
        maxEdgePx: Int = LiveFrameThrottler.DEFAULT_MAX_EDGE_PX,
        jpegQuality: Int = LiveFrameThrottler.DEFAULT_JPEG_QUALITY,
        recycleSource: Boolean = false
    ): String? {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) return null
        val throttler = LiveFrameThrottler(maxEdgePx = maxEdgePx)
        val (dstW, dstH) = throttler.computeScaledDimensions(source.width, source.height)
        val needsScale = dstW != source.width || dstH != source.height
        val target = if (needsScale) {
            runCatching { Bitmap.createScaledBitmap(source, dstW, dstH, true) }.getOrNull() ?: return null
        } else {
            source
        }
        return try {
            val out = ByteArrayOutputStream(32 * 1024)
            target.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(40, 85), out)
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (_: Throwable) {
            null
        } finally {
            if (target !== source && !target.isRecycled) {
                target.recycle()
            }
            if (recycleSource && !source.isRecycled) {
                source.recycle()
            }
        }
    }

    fun decodeJpegBase64ToBitmap(base64: String?): Bitmap? {
        if (base64.isNullOrBlank()) return null
        return runCatching {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            com.example.multimodal.image.BoundedBitmapDecoder.decodeBoundedBytes(
                bytes = bytes,
                maxEdgePx = LiveFrameThrottler.DEFAULT_MAX_EDGE_PX
            )
        }.getOrNull()
    }
}
