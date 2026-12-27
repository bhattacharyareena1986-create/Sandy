package com.example.multimodal.video

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

data class DecodedPcm(
    val sampleRateHz: Int,
    val channels: Int,
    val samples: ShortArray
)

/**
 * Standardizes all CHRONOS APEX-V narration audio to **48,000 Hz, Stereo, 16-bit PCM**
 * (`192,000 bytes/sec`) so AAC muxing across 5s–600s and >60s chapter concatenations stays
 * crystal-clear, pitch-accurate, and drift-free (`±0ms` audio/video sync).
 *
 * Strictly zero synthetic drone/sine-wave chord generators: silence stays pure digital zero.
 */
object ChronosAudioMixer {

    const val STANDARD_SAMPLE_RATE = 48_000
    const val STANDARD_CHANNELS = 2
    const val STANDARD_BITS_PER_SAMPLE = 16
    const val BYTES_PER_SECOND = STANDARD_SAMPLE_RATE * STANDARD_CHANNELS * (STANDARD_BITS_PER_SAMPLE / 8)

    /** -1.5 dBFS ceiling (10^(-1.5/20) ≈ 0.841395). */
    const val LIMITER_CEILING_LINEAR = 0.841395
    /** -16 dBFS target bed level for explicit SFX/ambient tracks under speech (10^(-16/20) ≈ 0.158489). */
    const val SFX_DUCK_UNDER_SPEECH_LINEAR = 0.158489
    const val FADE_MS = 25L
    const val TAIL_FADE_MS = 120L

    /**
     * Parses a 16-bit RIFF/WAVE file payload cleanly without throwing on trailing metadata chunks.
     */
    fun decodeWavPcm16(wavBytes: ByteArray): DecodedPcm? {
        if (wavBytes.size <= 44) return null
        if (String(wavBytes, 0, 4, Charsets.US_ASCII) != "RIFF") return null
        if (String(wavBytes, 8, 4, Charsets.US_ASCII) != "WAVE") return null

        val bb = ByteBuffer.wrap(wavBytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        var channels = 1
        var sampleRate = 22_050
        var bitsPerSample = 16
        var dataStart = -1
        var dataLen = 0

        while (offset + 8 <= wavBytes.size) {
            val chunkId = String(wavBytes, offset, 4, Charsets.US_ASCII)
            val chunkSize = bb.getInt(offset + 4).coerceAtLeast(0)
            val payloadOffset = offset + 8
            if (chunkId == "fmt " && payloadOffset + 16 <= wavBytes.size) {
                channels = bb.getShort(payloadOffset + 2).toInt().coerceIn(1, 2)
                sampleRate = bb.getInt(payloadOffset + 4).coerceIn(8_000, 96_000)
                bitsPerSample = bb.getShort(payloadOffset + 14).toInt()
            } else if (chunkId == "data") {
                dataStart = payloadOffset
                dataLen = minOf(chunkSize, wavBytes.size - payloadOffset).coerceAtLeast(0)
                break
            }
            val paddedSize = chunkSize + (chunkSize and 1)
            val next = payloadOffset + paddedSize
            if (next <= offset) break
            offset = next
        }

        if (dataStart < 0 || dataLen < 2 || bitsPerSample != 16) return null
        val sampleCount = dataLen / 2
        val out = ShortArray(sampleCount)
        bb.position(dataStart)
        for (i in 0 until sampleCount) {
            out[i] = bb.short
        }
        return DecodedPcm(sampleRateHz = sampleRate, channels = channels, samples = out)
    }

    /**
     * Measures exact spoken audio duration in milliseconds from a 16-bit RIFF/WAVE buffer.
     * Returns 0L if invalid or empty.
     */
    fun measureWavDurationMs(wavBytes: ByteArray): Long {
        val pcm = decodeWavPcm16(wavBytes) ?: return 0L
        val frames = pcm.samples.size / pcm.channels.coerceIn(1, 2)
        if (frames <= 0 || pcm.sampleRateHz <= 0) return 0L
        return (frames.toLong() * 1_000L) / pcm.sampleRateHz.toLong()
    }

    /**
     * Converts any mono/stereo 8k–96k PCM stream into exact 48,000 Hz stereo via linear interpolation
     * followed by a 2-pole gentle low-pass anti-aliasing filter, smooth 25ms fade-in + 120ms exponential
     * fade-out per clip, automatic `-16 dBFS` ducking on optional explicit SFX stems under active speech,
     * and an RMS peak limiter / soft-clipping guard capped at `-1.5 dBFS`.
     *
     * Background bed is strictly pure digital silence (`0`) unless an explicit SFX PCM stem is passed.
     */
    fun buildStandardizedStereoTrack(
        scenePcmList: List<DecodedPcm?>,
        sceneDurationsMs: List<Long>,
        genre: ChronosGenre,
        ambientGain: Float = 0.0f,
        sfxPcmList: List<DecodedPcm?> = emptyList()
    ): ByteArray {
        // genre & ambientGain retained only for binary/API compatibility; synthetic drones are permanently removed.
        val totalMs = sceneDurationsMs.sum().coerceAtLeast(1_000L)
        val totalStereoFrames = ((totalMs * STANDARD_SAMPLE_RATE) / 1_000L).toInt().coerceAtLeast(1)
        val outShorts = ShortArray(totalStereoFrames * STANDARD_CHANNELS)

        val fadeInFrames = ((STANDARD_SAMPLE_RATE * FADE_MS) / 1_000L).toInt().coerceAtLeast(1)
        val fadeOutFrames = ((STANDARD_SAMPLE_RATE * TAIL_FADE_MS) / 1_000L).toInt().coerceAtLeast(1)
        val ceilingSample = 32767.0 * LIMITER_CEILING_LINEAR
        val targetRms = 32767.0 * 0.22 // comfortable, crisp speech loudness (~-13 dBFS RMS)

        var cursorFrame = 0
        for ((idx, durMs) in sceneDurationsMs.withIndex()) {
            val sceneFrames = ((durMs * STANDARD_SAMPLE_RATE) / 1_000L).toInt().coerceAtLeast(1)
            val src = scenePcmList.getOrNull(idx)
            var speechActiveFrames = 0
            if (src != null && src.samples.isNotEmpty()) {
                val resampled = resampleTo48000Stereo(src)
                val copyFrames = minOf(sceneFrames, resampled.size / 2, totalStereoFrames - cursorFrame)
                if (copyFrames > 0) {
                    var peak = 0
                    var sumSq = 0.0
                    val sampleCount = copyFrames * 2
                    for (f in 0 until sampleCount) {
                        val v = resampled[f].toDouble()
                        val a = abs(v).toInt()
                        if (a > peak) peak = a
                        sumSq += v * v
                    }
                    if (peak > 0) {
                        speechActiveFrames = copyFrames
                        val rms = sqrt(sumSq / sampleCount.coerceAtLeast(1))
                        val peakNorm = if (peak > 400) (ceilingSample * 0.92) / peak.toDouble() else 1.0
                        val rmsNorm = if (rms > 250.0) (targetRms / rms) else peakNorm
                        val normGain = minOf(peakNorm, rmsNorm).coerceIn(0.25, 3.5)

                        val effFadeOut = minOf(fadeOutFrames, copyFrames / 3).coerceAtLeast(1)
                        for (f in 0 until copyFrames) {
                            val envIn = (f.toDouble() / fadeInFrames.toDouble()).coerceIn(0.0, 1.0)
                            val rem = copyFrames - 1 - f
                            val envOut = if (rem < effFadeOut) {
                                val norm = (rem.toDouble() / effFadeOut.toDouble()).coerceIn(0.0, 1.0)
                                norm * norm
                            } else {
                                1.0
                            }
                            val env = minOf(envIn, envOut)
                            val rawL = resampled[f * 2].toDouble() * normGain * env
                            val rawR = resampled[f * 2 + 1].toDouble() * normGain * env
                            outShorts[(cursorFrame + f) * 2] = softLimitSample(rawL, ceilingSample)
                            outShorts[(cursorFrame + f) * 2 + 1] = softLimitSample(rawR, ceilingSample)
                        }
                    }
                }
            }

            // Mix explicit real SFX/ambient stem if provided (zero synthetic oscillator drones)
            val sfxSrc = sfxPcmList.getOrNull(idx)
            if (sfxSrc != null && sfxSrc.samples.isNotEmpty()) {
                val resampledSfx = resampleTo48000Stereo(sfxSrc)
                val sfxFramesAvail = (resampledSfx.size / 2).coerceAtLeast(1)
                val fillFrames = minOf(sceneFrames, totalStereoFrames - cursorFrame)
                val effFadeOut = minOf(fadeOutFrames, fillFrames / 3).coerceAtLeast(1)
                for (f in 0 until fillFrames) {
                    val envIn = (f.toDouble() / fadeInFrames.toDouble()).coerceIn(0.0, 1.0)
                    val rem = fillFrames - 1 - f
                    val envOut = if (rem < effFadeOut) {
                        val norm = (rem.toDouble() / effFadeOut.toDouble()).coerceIn(0.0, 1.0)
                        norm * norm
                    } else {
                        1.0
                    }
                    val duckGain = if (f < speechActiveFrames) SFX_DUCK_UNDER_SPEECH_LINEAR else 0.45
                    val sfxIdx = (f % sfxFramesAvail) * 2
                    val addL = resampledSfx[sfxIdx].toDouble() * duckGain * minOf(envIn, envOut)
                    val addR = resampledSfx[sfxIdx + 1].toDouble() * duckGain * minOf(envIn, envOut)
                    val baseL = outShorts[(cursorFrame + f) * 2].toDouble()
                    val baseR = outShorts[(cursorFrame + f) * 2 + 1].toDouble()
                    outShorts[(cursorFrame + f) * 2] = softLimitSample(baseL + addL, ceilingSample)
                    outShorts[(cursorFrame + f) * 2 + 1] = softLimitSample(baseR + addR, ceilingSample)
                }
            }

            cursorFrame += sceneFrames
            if (cursorFrame >= totalStereoFrames) break
        }

        val byteOut = ByteArray(outShorts.size * 2)
        ByteBuffer.wrap(byteOut).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(outShorts)
        return byteOut
    }

    /**
     * Soft-knee limiter / clipping guard strictly capped at `-1.5 dBFS` (`ceilingSample`).
     */
    internal fun softLimitSample(sample: Double, ceilingSample: Double = 32767.0 * LIMITER_CEILING_LINEAR): Short {
        if (sample == 0.0) return 0
        val knee = ceilingSample * 0.78
        val mag = abs(sample)
        val limited = if (mag <= knee) {
            sample
        } else {
            val excess = (mag - knee) / (ceilingSample - knee).coerceAtLeast(1.0)
            val shaped = knee + (ceilingSample - knee) * tanh(excess)
            if (sample < 0.0) -shaped else shaped
        }
        return limited.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }

    /**
     * Resamples mono/stereo PCM (8k–96k) to 48,000 Hz stereo with linear interpolation and a
     * gentle 2-pole Butterworth low-pass anti-aliasing filter when upsampling from 16kHz/22.05kHz.
     */
    fun resampleTo48000Stereo(src: DecodedPcm): ShortArray {
        val srcChannels = src.channels.coerceIn(1, 2)
        val srcFrames = (src.samples.size / srcChannels).coerceAtLeast(1)
        if (src.sampleRateHz == STANDARD_SAMPLE_RATE && srcChannels == STANDARD_CHANNELS) {
            return src.samples
        }
        val ratio = STANDARD_SAMPLE_RATE.toDouble() / src.sampleRateHz.toDouble()
        val dstFrames = (srcFrames * ratio).roundToInt().coerceAtLeast(1)
        val dst = ShortArray(dstFrames * STANDARD_CHANNELS)

        // Apply gentle 2-pole Butterworth low-pass anti-aliasing filter below Nyquist when resampling
        val needsLowPass = src.sampleRateHz != STANDARD_SAMPLE_RATE
        val cutoffHz = minOf(src.sampleRateHz * 0.44, 16_000.0).coerceIn(3_200.0, 16_000.0)
        val lpfL = BiquadLowPass(cutoffHz, STANDARD_SAMPLE_RATE.toDouble())
        val lpfR = BiquadLowPass(cutoffHz, STANDARD_SAMPLE_RATE.toDouble())

        for (i in 0 until dstFrames) {
            val srcPos = (i / ratio).coerceIn(0.0, (srcFrames - 1).toDouble())
            val idx0 = srcPos.toInt()
            val idx1 = (idx0 + 1).coerceAtMost(srcFrames - 1)
            val frac = srcPos - idx0

            val l0 = src.samples[idx0 * srcChannels].toDouble()
            val l1 = src.samples[idx1 * srcChannels].toDouble()
            val r0 = if (srcChannels == 2) src.samples[idx0 * 2 + 1].toDouble() else l0
            val r1 = if (srcChannels == 2) src.samples[idx1 * 2 + 1].toDouble() else l1

            var outL = l0 + (l1 - l0) * frac
            var outR = r0 + (r1 - r0) * frac
            if (needsLowPass) {
                outL = lpfL.process(outL)
                outR = lpfR.process(outR)
            }

            dst[i * 2] = outL.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            dst[i * 2 + 1] = outR.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return dst
    }

    /**
     * Minimal 2-pole Butterworth biquad low-pass filter (Q = 0.7071) to suppress upsampling images
     * and high-frequency aliasing screech ("chi-chi") without muffling speech clarity.
     */
    private class BiquadLowPass(cutoffHz: Double, sampleRateHz: Double) {
        private val b0: Double
        private val b1: Double
        private val b2: Double
        private val a1: Double
        private val a2: Double
        private var x1 = 0.0
        private var x2 = 0.0
        private var y1 = 0.0
        private var y2 = 0.0

        init {
            val w0 = 2.0 * PI * (cutoffHz / sampleRateHz)
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val q = 0.7071067811865476
            val alpha = sinW0 / (2.0 * q)
            val a0 = 1.0 + alpha
            b0 = ((1.0 - cosW0) * 0.5) / a0
            b1 = (1.0 - cosW0) / a0
            b2 = ((1.0 - cosW0) * 0.5) / a0
            a1 = (-2.0 * cosW0) / a0
            a2 = (1.0 - alpha) / a0
        }

        fun process(x0: Double): Double {
            val y0 = b0 * x0 + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1
            x1 = x0
            y2 = y1
            y1 = y0
            return y0
        }
    }
}
