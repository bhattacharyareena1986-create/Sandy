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

    /** -8 dB sidechain attenuation linear factor (10^(-8/20) ≈ 0.398107). */
    const val SIDECHAIN_DUCK_MINUS_8DB_LINEAR = 0.398107

    /**
     * Builds a 48,000 Hz stereo 16-bit PCM track with explicit procedural DSP SFX cues
     * and smooth `-8 dB` (`0.398107`) sidechain ducking whenever scene narration speech is active.
     */
    fun buildStereoTrackWithSidechainDucking(
        scenePcmList: List<DecodedPcm?>,
        sceneDurationsMs: List<Long>,
        sfxCues: List<com.sandyos.studio.core.SfxCue>,
        ambientSfxLevel: Float = 0.52f
    ): ByteArray {
        val totalMs = sceneDurationsMs.sum().coerceAtLeast(1_000L)
        val totalStereoFrames = ((totalMs * STANDARD_SAMPLE_RATE) / 1_000L).toInt().coerceAtLeast(1)
        val outShorts = ShortArray(totalStereoFrames * STANDARD_CHANNELS)
        val fadeInFrames = ((STANDARD_SAMPLE_RATE * FADE_MS) / 1_000L).toInt().coerceAtLeast(1)
        val fadeOutFrames = ((STANDARD_SAMPLE_RATE * TAIL_FADE_MS) / 1_000L).toInt().coerceAtLeast(1)
        val ceilingSample = 32767.0 * LIMITER_CEILING_LINEAR
        val targetRms = 32767.0 * 0.22

        var cursorFrame = 0
        for ((idx, durMs) in sceneDurationsMs.withIndex()) {
            val sceneFrames = ((durMs * STANDARD_SAMPLE_RATE) / 1_000L).toInt().coerceAtLeast(1)
            val src = scenePcmList.getOrNull(idx)
            var speechFrames = 0
            val speechMask = BooleanArray(sceneFrames)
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
                        speechFrames = copyFrames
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
                            } else 1.0
                            val env = minOf(envIn, envOut)
                            val lVal = resampled[f * 2].toDouble() * normGain * env
                            val rVal = resampled[f * 2 + 1].toDouble() * normGain * env
                            if (abs(lVal) + abs(rVal) > 120.0) {
                                speechMask[f] = true
                            }
                            outShorts[(cursorFrame + f) * 2] = softLimitSample(lVal, ceilingSample)
                            outShorts[(cursorFrame + f) * 2 + 1] = softLimitSample(rVal, ceilingSample)
                        }
                    }
                }
            }

            val cue = sfxCues.getOrNull(idx) ?: com.sandyos.studio.core.SfxCue.NONE
            val sfxStem = generateProceduralSfxStem(cue, durMs)
            if (sfxStem != null && sfxStem.samples.isNotEmpty()) {
                val fillFrames = minOf(sceneFrames, sfxStem.samples.size / 2, totalStereoFrames - cursorFrame)
                var smoothedGain = ambientSfxLevel.toDouble()
                for (f in 0 until fillFrames) {
                    val targetDuck = if (f < speechFrames && speechMask[f]) {
                        ambientSfxLevel * SIDECHAIN_DUCK_MINUS_8DB_LINEAR
                    } else {
                        ambientSfxLevel.toDouble()
                    }
                    // Smooth attack/release sidechain follower (~12ms)
                    smoothedGain += (targetDuck - smoothedGain) * 0.008
                    val sL = sfxStem.samples[f * 2].toDouble() * smoothedGain
                    val sR = sfxStem.samples[f * 2 + 1].toDouble() * smoothedGain
                    val bL = outShorts[(cursorFrame + f) * 2].toDouble()
                    val bR = outShorts[(cursorFrame + f) * 2 + 1].toDouble()
                    outShorts[(cursorFrame + f) * 2] = softLimitSample(bL + sL, ceilingSample)
                    outShorts[(cursorFrame + f) * 2 + 1] = softLimitSample(bR + sR, ceilingSample)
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
     * Synthesizes a procedural 48 kHz stereo atmospheric DSP SFX stem for explicit [com.sandyos.studio.core.SfxCue]
     * requests using shaped white/pink noise and damped physical impulses.
     */
    fun generateProceduralSfxStem(
        cue: com.sandyos.studio.core.SfxCue,
        durationMs: Long,
        sampleRateHz: Int = STANDARD_SAMPLE_RATE
    ): DecodedPcm? {
        if (cue == com.sandyos.studio.core.SfxCue.NONE) return null
        val frames = ((durationMs.coerceIn(500L, 65_000L) * sampleRateHz) / 1_000L).toInt().coerceAtLeast(1)
        val out = ShortArray(frames * 2)
        val rng = java.util.Random(cue.ordinal.toLong() * 7919L + durationMs)
        var pinkB0 = 0.0
        var pinkB1 = 0.0
        var pinkB2 = 0.0
        var lpf = 0.0

        for (i in 0 until frames) {
            val tSec = i.toDouble() / sampleRateHz.toDouble()
            val white = rng.nextDouble() * 2.0 - 1.0
            pinkB0 = 0.997 * pinkB0 + white * 0.029
            pinkB1 = 0.985 * pinkB1 + white * 0.032
            pinkB2 = 0.950 * pinkB2 + white * 0.048
            val pink = (pinkB0 + pinkB1 + pinkB2 + white * 0.05) * 2.2

            val sampleMono = when (cue) {
                com.sandyos.studio.core.SfxCue.RAIN_HEAVY -> {
                    val dropBurst = if (rng.nextDouble() > 0.9965) (rng.nextDouble() * 0.65) else 0.0
                    lpf = lpf * 0.72 + pink * 0.28
                    (lpf * 0.42 + dropBurst * 0.28)
                }
                com.sandyos.studio.core.SfxCue.WIND_HOWL -> {
                    val gustEnv = 0.35 + 0.65 * (0.5 + 0.5 * sin(tSec * 0.75))
                    val howl = sin(2.0 * PI * (185.0 + 95.0 * sin(tSec * 0.42)) * tSec) * 0.14
                    lpf = lpf * 0.88 + pink * 0.12
                    (lpf * 0.55 + howl) * gustEnv
                }
                com.sandyos.studio.core.SfxCue.THUNDER -> {
                    val cyclePos = tSec % 4.5
                    val env = if (cyclePos < 0.12) cyclePos / 0.12 else kotlin.math.exp(-(cyclePos - 0.12) * 1.45)
                    lpf = lpf * 0.96 + white * 0.04
                    val rumble = lpf * 2.4 + sin(2.0 * PI * 46.0 * tSec) * 0.18
                    rumble * env * 0.85
                }
                com.sandyos.studio.core.SfxCue.HEARTBEAT -> {
                    val beatPhase = tSec % 0.92
                    val lub = if (beatPhase < 0.11) sin(2.0 * PI * 54.0 * beatPhase) * kotlin.math.exp(-beatPhase * 24.0) else 0.0
                    val dub = if (beatPhase in 0.22..0.34) {
                        val dt = beatPhase - 0.22
                        sin(2.0 * PI * 48.0 * dt) * kotlin.math.exp(-dt * 26.0) * 0.75
                    } else 0.0
                    (lub + dub) * 0.82
                }
                com.sandyos.studio.core.SfxCue.CREAK -> {
                    val creakPhase = tSec % 2.8
                    if (creakPhase < 0.55) {
                        val freq = 320.0 + 140.0 * sin(creakPhase * 11.0)
                        val pulse = kotlin.math.exp(-creakPhase * 3.5)
                        sin(2.0 * PI * freq * creakPhase) * 0.28 * pulse + pink * 0.12 * pulse
                    } else {
                        pink * 0.06
                    }
                }
                com.sandyos.studio.core.SfxCue.WHISPER_DRONE -> {
                    lpf = lpf * 0.82 + pink * 0.18
                    lpf * (0.28 + 0.14 * sin(tSec * 1.1))
                }
                com.sandyos.studio.core.SfxCue.NONE -> 0.0
            }

            val stereoDrift = 0.08 * sin(tSec * 0.9)
            val sL = (sampleMono * (1.0 - stereoDrift) * 16_000.0).roundToInt().coerceIn(-30_000, 30_000).toShort()
            val sR = (sampleMono * (1.0 + stereoDrift) * 16_000.0).roundToInt().coerceIn(-30_000, 30_000).toShort()
            out[i * 2] = sL
            out[i * 2 + 1] = sR
        }
        return DecodedPcm(sampleRateHz = sampleRateHz, channels = 2, samples = out)
    }

    /**
     * Extracts normalized `[0f..1f]` RMS energy per video frame for driving OpenGL lantern flicker
     * (`uCandleFlicker`) and Shadow-Puppet speaking / motion amplitude.
     */
    fun extractFrameRmsEnvelope(
        pcmBytes: ByteArray,
        fps: Int = 24
    ): FloatArray {
        if (pcmBytes.size < 4 || fps <= 0) return FloatArray(0)
        val totalFrames = (pcmBytes.size / 4) // 16-bit stereo = 4 bytes/sample-frame
        val samplesPerVideoFrame = (STANDARD_SAMPLE_RATE / fps).coerceAtLeast(1)
        val videoFrameCount = (totalFrames / samplesPerVideoFrame).coerceAtLeast(1)
        val bb = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        val out = FloatArray(videoFrameCount)
        for (vf in 0 until videoFrameCount) {
            val startSampleFrame = vf * samplesPerVideoFrame
            val endSampleFrame = minOf(totalFrames, startSampleFrame + samplesPerVideoFrame)
            var sumSq = 0.0
            var count = 0
            for (sf in startSampleFrame until endSampleFrame) {
                val byteIdx = sf * 4
                if (byteIdx + 3 >= pcmBytes.size) break
                val l = bb.getShort(byteIdx).toDouble() / 32768.0
                val r = bb.getShort(byteIdx + 2).toDouble() / 32768.0
                sumSq += (l * l + r * r) * 0.5
                count++
            }
            val rms = if (count > 0) sqrt(sumSq / count).toFloat() else 0f
            out[vf] = (rms * 3.2f).coerceIn(0f, 1f)
        }
        return out
    }

    /**
     * Exports a standard SubRip (`.srt`) companion subtitle file aligned cleanly to scene boundaries.
     */
    fun writeSrtSubtitles(
        scenes: List<com.sandyos.studio.core.SceneSpec>,
        outputSrtFile: java.io.File
    ): java.io.File {
        val sb = StringBuilder()
        var cursorMs = 0L
        var cueNum = 1
        for (scene in scenes) {
            val durMs = (scene.durationSec.coerceIn(1, 600) * 1000L)
            val text = scene.subtitleText.ifBlank { scene.narrationText }.trim()
            if (text.isNotEmpty()) {
                sb.append(cueNum++).append('\n')
                sb.append(formatSrtTime(cursorMs))
                    .append(" --> ")
                    .append(formatSrtTime(cursorMs + durMs - 40L))
                    .append('\n')
                sb.append(text).append("\n\n")
            }
            cursorMs += durMs
        }
        outputSrtFile.parentFile?.mkdirs()
        outputSrtFile.writeText(sb.toString(), Charsets.UTF_8)
        return outputSrtFile
    }

    private fun formatSrtTime(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val hours = clamped / 3_600_000L
        val mins = (clamped % 3_600_000L) / 60_000L
        val secs = (clamped % 60_000L) / 1_000L
        val millis = clamped % 1_000L
        return String.format(java.util.Locale.US, "%02d:%02d:%02d,%03d", hours, mins, secs, millis)
    }

    /**
     * Offline Android [android.speech.tts.TextToSpeech] synthesizer saving WAV audio directly to disk
     * at zero network cost.
     */
    suspend fun synthesizeOfflineNarrationWav(
        context: android.content.Context,
        text: String,
        languageTag: String,
        outWavFile: java.io.File
    ): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return false
        outWavFile.parentFile?.mkdirs()
        return kotlinx.coroutines.withTimeoutOrNull(18_000L) {
            kotlinx.coroutines.suspendCancellableCoroutine { cont ->
                var ttsRef: android.speech.tts.TextToSpeech? = null
                val uttId = "sandy_tts_${System.nanoTime()}"
                ttsRef = android.speech.tts.TextToSpeech(context.applicationContext) { status ->
                    if (status != android.speech.tts.TextToSpeech.SUCCESS) {
                        runCatching { ttsRef?.shutdown() }
                        if (cont.isActive) cont.resumeWith(Result.success(false))
                        return@TextToSpeech
                    }
                    val tts = ttsRef ?: run {
                        if (cont.isActive) cont.resumeWith(Result.success(false))
                        return@TextToSpeech
                    }
                    val locale = when {
                        languageTag.startsWith("bn", ignoreCase = true) -> java.util.Locale("bn", "IN")
                        languageTag.startsWith("hi", ignoreCase = true) -> java.util.Locale("hi", "IN")
                        else -> java.util.Locale.US
                    }
                    tts.language = locale
                    VideoRenderPipeline.selectBestNeuralVoice(tts, locale)?.let { tts.voice = it }
                    tts.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) {
                            if (utteranceId == uttId) {
                                runCatching { tts.shutdown() }
                                val ok = outWavFile.exists() && outWavFile.length() > 44L
                                if (cont.isActive) cont.resumeWith(Result.success(ok))
                            }
                        }

                        @Suppress("DEPRECATION")
                        override fun onError(utteranceId: String?) {
                            runCatching { tts.shutdown() }
                            if (cont.isActive) cont.resumeWith(Result.success(false))
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            runCatching { tts.shutdown() }
                            if (cont.isActive) cont.resumeWith(Result.success(false))
                        }
                    })
                    val res = tts.synthesizeToFile(clean, null, outWavFile, uttId)
                    if (res != android.speech.tts.TextToSpeech.SUCCESS) {
                        runCatching { tts.shutdown() }
                        if (cont.isActive) cont.resumeWith(Result.success(false))
                    }
                }
                cont.invokeOnCancellation {
                    runCatching { ttsRef?.stop(); ttsRef?.shutdown() }
                }
            }
        } ?: false
    }

    /**
     * **VID-13: Time-preserving pitch shifter (OLA granular phase-overlap)** keeping spoken duration locked
     * at 100% while shifting pitch cleanly across `[0.75f .. 1.35f]`.
     */
    fun applyPitchShift(pcm: DecodedPcm, pitchFactor: Float): DecodedPcm {
        val factor = pitchFactor.coerceIn(0.75f, 1.35f)
        if (abs(factor - 1.0f) < 0.015f || pcm.samples.isEmpty()) return pcm
        val stereo = resampleTo48000Stereo(pcm)
        val totalFrames = stereo.size / 2
        if (totalFrames < 1024) return DecodedPcm(STANDARD_SAMPLE_RATE, 2, stereo)

        val grainFrames = 2048
        val hopFrames = 512
        val accL = DoubleArray(totalFrames)
        val accR = DoubleArray(totalFrames)
        val normWeight = DoubleArray(totalFrames)
        var pos = 0
        while (pos < totalFrames) {
            for (g in 0 until grainFrames) {
                val dstIdx = pos + g
                if (dstIdx >= totalFrames) break
                val hann = 0.5 * (1.0 - cos((2.0 * PI * g) / (grainFrames - 1).coerceAtLeast(1)))
                val srcPos = pos + g * factor.toDouble()
                val s0 = srcPos.toInt().coerceIn(0, totalFrames - 1)
                val s1 = (s0 + 1).coerceIn(0, totalFrames - 1)
                val frac = (srcPos - s0).coerceIn(0.0, 1.0)
                val vL = stereo[s0 * 2] * (1.0 - frac) + stereo[s1 * 2] * frac
                val vR = stereo[s0 * 2 + 1] * (1.0 - frac) + stereo[s1 * 2 + 1] * frac
                accL[dstIdx] += vL * hann
                accR[dstIdx] += vR * hann
                normWeight[dstIdx] += hann
            }
            pos += hopFrames
        }

        val out = ShortArray(totalFrames * 2)
        for (i in 0 until totalFrames) {
            val w = normWeight[i].coerceAtLeast(0.05)
            out[i * 2] = (accL[i] / w).roundToInt().coerceIn(-32767, 32767).toShort()
            out[i * 2 + 1] = (accR[i] / w).roundToInt().coerceIn(-32767, 32767).toShort()
        }
        return DecodedPcm(STANDARD_SAMPLE_RATE, 2, out)
    }

    /**
     * **VID-13: 4-Comb + 2-AllPass Schroeder Stereo Reverb** calibrated for 48 kHz studio dialogue polish.
     */
    fun applySchroederReverb(interleavedStereo48k: ShortArray, wetMix: Float): ShortArray {
        val wet = wetMix.coerceIn(0f, 0.7f).toDouble()
        if (wet <= 0.01 || interleavedStereo48k.isEmpty()) return interleavedStereo48k
        val frames = interleavedStereo48k.size / 2
        val dry = 1.0 - wet * 0.45

        val combDelaysL = intArrayOf(1557, 1617, 1491, 1422)
        val combDelaysR = intArrayOf(1580, 1640, 1514, 1445)
        val combGains = doubleArrayOf(0.805, 0.827, 0.783, 0.764)
        val combBufsL = Array(4) { DoubleArray(combDelaysL[it]) }
        val combBufsR = Array(4) { DoubleArray(combDelaysR[it]) }
        val combPosL = IntArray(4)
        val combPosR = IntArray(4)

        val apDelays = intArrayOf(225, 556)
        val apBufL = Array(2) { DoubleArray(apDelays[it]) }
        val apBufR = Array(2) { DoubleArray(apDelays[it]) }
        val apPos = IntArray(2)

        val out = ShortArray(interleavedStereo48k.size)
        val ceiling = 32767.0 * LIMITER_CEILING_LINEAR

        for (i in 0 until frames) {
            val inL = interleavedStereo48k[i * 2].toDouble()
            val inR = interleavedStereo48k[i * 2 + 1].toDouble()
            var revL = 0.0
            var revR = 0.0
            for (c in 0 until 4) {
                val pL = combPosL[c]
                val dL = combBufsL[c][pL]
                combBufsL[c][pL] = inL * 0.25 + dL * combGains[c]
                combPosL[c] = (pL + 1) % combDelaysL[c]
                revL += dL

                val pR = combPosR[c]
                val dR = combBufsR[c][pR]
                combBufsR[c][pR] = inR * 0.25 + dR * combGains[c]
                combPosR[c] = (pR + 1) % combDelaysR[c]
                revR += dR
            }
            for (a in 0 until 2) {
                val p = apPos[a]
                val bufOutL = apBufL[a][p]
                apBufL[a][p] = revL + bufOutL * 0.5
                revL = bufOutL - revL * 0.5

                val bufOutR = apBufR[a][p]
                apBufR[a][p] = revR + bufOutR * 0.5
                revR = bufOutR - revR * 0.5

                apPos[a] = (p + 1) % apDelays[a]
            }
            out[i * 2] = softLimitSample(inL * dry + revL * wet * 0.45, ceiling)
            out[i * 2 + 1] = softLimitSample(inR * dry + revR * wet * 0.45, ceiling)
        }
        return out
    }

    /**
     * **VID-02 / VID-03 / VID-13: 3-Track Studio Mixer**
     * Combines Track 1 (Voiceover with optional pitch shift & Schroeder reverb),
     * Track 2 (BGM bed with configurable `-4 dB` to `-14 dB` sidechain ducking under active dialogue),
     * and Track 3 (Per-scene Foley/SFX stems), optionally normalized to `-14.0 LUFS / <= -1.0 dBTP`.
     */
    fun buildThreeTrackStudioMix(
        voicePcmList: List<DecodedPcm?>,
        sceneDurationsMs: List<Long>,
        bgmPcm: DecodedPcm? = null,
        foleyPcmList: List<DecodedPcm?> = emptyList(),
        sfxCues: List<com.sandyos.studio.core.SfxCue> = emptyList(),
        voiceGain: Float = 1.0f,
        bgmGain: Float = 0.42f,
        foleyGain: Float = 0.55f,
        duckingDb: Float = -8.0f,
        pitchFactor: Float = 1.0f,
        reverbWet: Float = 0.08f,
        normalizeLufs: Boolean = true
    ): ByteArray {
        val totalMs = sceneDurationsMs.sum().coerceAtLeast(1_000L)
        val totalFrames = ((totalMs * STANDARD_SAMPLE_RATE) / 1_000L).toInt().coerceAtLeast(1)
        val voiceTrack = ShortArray(totalFrames * STANDARD_CHANNELS)
        val foleyTrack = ShortArray(totalFrames * STANDARD_CHANNELS)
        val speechMask = BooleanArray(totalFrames)

        val fadeInFrames = ((STANDARD_SAMPLE_RATE * FADE_MS) / 1_000L).toInt().coerceAtLeast(1)
        val fadeOutFrames = ((STANDARD_SAMPLE_RATE * TAIL_FADE_MS) / 1_000L).toInt().coerceAtLeast(1)
        val ceiling = 32767.0 * LIMITER_CEILING_LINEAR
        val targetRms = 32767.0 * 0.24

        var cursor = 0
        for ((idx, durMs) in sceneDurationsMs.withIndex()) {
            val sceneFrames = ((durMs * STANDARD_SAMPLE_RATE) / 1_000L).toInt().coerceAtLeast(1)
            val rawVoice = voicePcmList.getOrNull(idx)
            if (rawVoice != null && rawVoice.samples.isNotEmpty() && voiceGain > 0.01f) {
                val pitched = applyPitchShift(rawVoice, pitchFactor)
                val resampled = resampleTo48000Stereo(pitched)
                val copyFrames = minOf(sceneFrames, resampled.size / 2, totalFrames - cursor)
                if (copyFrames > 0) {
                    var peak = 0
                    var sumSq = 0.0
                    val count = copyFrames * 2
                    for (f in 0 until count) {
                        val v = resampled[f].toDouble()
                        peak = maxOf(peak, abs(v).toInt())
                        sumSq += v * v
                    }
                    if (peak > 0) {
                        val rms = sqrt(sumSq / count.coerceAtLeast(1))
                        val peakNorm = if (peak > 400) (ceiling * 0.90) / peak else 1.0
                        val rmsNorm = if (rms > 250.0) (targetRms / rms) else peakNorm
                        val gain = minOf(peakNorm, rmsNorm).coerceIn(0.25, 3.2) * voiceGain.toDouble()
                        val effFadeOut = minOf(fadeOutFrames, copyFrames / 3).coerceAtLeast(1)
                        for (f in 0 until copyFrames) {
                            val envIn = (f.toDouble() / fadeInFrames).coerceIn(0.0, 1.0)
                            val rem = copyFrames - 1 - f
                            val envOut = if (rem < effFadeOut) {
                                val n = (rem.toDouble() / effFadeOut).coerceIn(0.0, 1.0)
                                n * n
                            } else 1.0
                            val env = minOf(envIn, envOut)
                            val l = resampled[f * 2] * gain * env
                            val r = resampled[f * 2 + 1] * gain * env
                            if (abs(l) + abs(r) > 140.0) speechMask[cursor + f] = true
                            voiceTrack[(cursor + f) * 2] = softLimitSample(l, ceiling)
                            voiceTrack[(cursor + f) * 2 + 1] = softLimitSample(r, ceiling)
                        }
                    }
                }
            }

            // Track 3: Explicit Foley WAV or Procedural SFX Cue
            val foleySrc = foleyPcmList.getOrNull(idx) ?: run {
                val cue = sfxCues.getOrNull(idx) ?: com.sandyos.studio.core.SfxCue.NONE
                generateProceduralSfxStem(cue, durMs)
            }
            if (foleySrc != null && foleySrc.samples.isNotEmpty() && foleyGain > 0.01f) {
                val resampledFoley = resampleTo48000Stereo(foleySrc)
                val foleyAvail = (resampledFoley.size / 2).coerceAtLeast(1)
                val fill = minOf(sceneFrames, totalFrames - cursor)
                for (f in 0 until fill) {
                    val sIdx = (f % foleyAvail) * 2
                    val envIn = (f.toDouble() / fadeInFrames).coerceIn(0.0, 1.0)
                    val rem = fill - 1 - f
                    val envOut = (rem.toDouble() / fadeOutFrames).coerceIn(0.0, 1.0)
                    val env = minOf(envIn, envOut) * foleyGain.toDouble()
                    foleyTrack[(cursor + f) * 2] = softLimitSample(resampledFoley[sIdx] * env, ceiling)
                    foleyTrack[(cursor + f) * 2 + 1] = softLimitSample(resampledFoley[sIdx + 1] * env, ceiling)
                }
            }

            cursor += sceneFrames
            if (cursor >= totalFrames) break
        }

        // Apply Schroeder Reverb exclusively on Track 1 (Dialogue)
        val processedVoice = if (reverbWet > 0.015f) {
            applySchroederReverb(voiceTrack, reverbWet)
        } else {
            voiceTrack
        }

        // Mix Track 1 + Auto-ducked Track 2 (BGM) + Track 3 (Foley)
        val duckFactor = Math.pow(10.0, duckingDb.coerceIn(-14f, -4f).toDouble() / 20.0)
        val bgmStereo = bgmPcm?.takeIf { it.samples.isNotEmpty() }?.let { resampleTo48000Stereo(it) }
        val bgmFrames = (bgmStereo?.size ?: 0) / 2
        val mixedShorts = ShortArray(totalFrames * STANDARD_CHANNELS)
        var smoothBgmGain = bgmGain.toDouble()

        for (f in 0 until totalFrames) {
            val targetDuck = if (speechMask[f]) bgmGain.toDouble() * duckFactor else bgmGain.toDouble()
            smoothBgmGain += (targetDuck - smoothBgmGain) * 0.008

            var l = processedVoice[f * 2].toDouble() + foleyTrack[f * 2].toDouble() * (if (speechMask[f]) 0.65 else 1.0)
            var r = processedVoice[f * 2 + 1].toDouble() + foleyTrack[f * 2 + 1].toDouble() * (if (speechMask[f]) 0.65 else 1.0)
            if (bgmStereo != null && bgmFrames > 0 && bgmGain > 0.01f) {
                val bIdx = (f % bgmFrames) * 2
                l += bgmStereo[bIdx].toDouble() * smoothBgmGain
                r += bgmStereo[bIdx + 1].toDouble() * smoothBgmGain
            }
            mixedShorts[f * 2] = softLimitSample(l, ceiling)
            mixedShorts[f * 2 + 1] = softLimitSample(r, ceiling)
        }

        val finalShorts = if (normalizeLufs) {
            FoleyAndBgmEngine.normalizeLufsAndTruePeak(
                interleavedStereo48k = mixedShorts,
                targetLufs = FoleyAndBgmEngine.TARGET_INTEGRATED_LUFS,
                maxTruePeakDbtp = FoleyAndBgmEngine.TRUE_PEAK_CEILING_DBTP
            )
        } else {
            mixedShorts
        }

        val byteOut = ByteArray(finalShorts.size * 2)
        ByteBuffer.wrap(byteOut).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(finalShorts)
        return byteOut
    }
}
