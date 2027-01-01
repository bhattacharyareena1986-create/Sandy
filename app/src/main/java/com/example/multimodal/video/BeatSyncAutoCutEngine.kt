package com.example.multimodal.video

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.sandyos.studio.core.SceneSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class BeatAnalysisResult(
    val estimatedBpm: Int,
    val durationMs: Long,
    val beatTimestampsMs: List<Long>,
    val energyCurve: List<Float>
)

/**
 * **VID-08: Beat-Sync Auto-Cut Engine**
 *
 * Extracts an RMS/onset energy envelope from a user's WAV or compressed audio track
 * (MP3/M4A/AAC via `MediaExtractor` + `MediaCodec`), estimates tempo in BPM via autocorrelation
 * (`60..190 BPM`), identifies peak beat timestamps, and snaps storyboard scene durations cleanly
 * to musical beats.
 */
object BeatSyncAutoCutEngine {

    suspend fun analyzeAudioUri(
        context: Context,
        audioUri: Uri
    ): Result<BeatAnalysisResult> = withContext(Dispatchers.IO) {
        runCatching {
            val wavFile = File(context.cacheDir, "beatsync_src_${System.nanoTime()}.tmp")
            try {
                context.contentResolver.openInputStream(audioUri)?.use { input ->
                    wavFile.outputStream().use { out -> input.copyTo(out) }
                } ?: error("Unable to open audio stream.")
                analyzeAudioFile(wavFile)
            } finally {
                runCatching { wavFile.delete() }
            }
        }
    }

    fun analyzeAudioFile(file: File): BeatAnalysisResult {
        val raw = file.readBytes()
        val decoded = ChronosAudioMixer.decodeWavPcm16(raw)
            ?: decodeCompressedAudioToPcm(file)
            ?: error("Unsupported or empty audio track for beat detection.")
        return analyzePcm(decoded)
    }

    fun analyzePcm(pcm: DecodedPcm): BeatAnalysisResult {
        val ch = pcm.channels.coerceIn(1, 2)
        val sr = pcm.sampleRateHz.coerceIn(8_000, 96_000)
        val totalFrames = pcm.samples.size / ch
        if (totalFrames <= sr / 4) {
            return BeatAnalysisResult(120, 1_000L, listOf(0L, 500L), listOf(0.2f))
        }
        val durationMs = (totalFrames.toLong() * 1_000L) / sr.toLong()
        val hopMs = 20 // 50 Hz onset frame rate
        val hopFrames = (sr * hopMs / 1000).coerceAtLeast(1)
        val winCount = (totalFrames / hopFrames).coerceAtLeast(4)
        val rms = FloatArray(winCount)
        val onset = FloatArray(winCount)
        var maxRms = 1e-4f

        for (w in 0 until winCount) {
            val start = w * hopFrames
            val end = minOf(totalFrames, start + hopFrames)
            var sumSq = 0.0
            for (f in start until end) {
                val sample = if (ch == 2) {
                    (pcm.samples[f * 2].toDouble() + pcm.samples[f * 2 + 1].toDouble()) * 0.5 / 32768.0
                } else {
                    pcm.samples[f].toDouble() / 32768.0
                }
                sumSq += sample * sample
            }
            val valRms = sqrt(sumSq / (end - start).coerceAtLeast(1)).toFloat()
            rms[w] = valRms
            if (valRms > maxRms) maxRms = valRms
            onset[w] = if (w == 0) valRms else maxOf(0f, valRms - rms[w - 1])
        }

        val normalizedCurve = rms.map { (it / maxRms).coerceIn(0f, 1f) }
        val bpm = estimateBpmFromOnset(onset, hopMs)
        val beatPeriodMs = (60_000.0 / bpm.toDouble()).roundToInt().toLong().coerceIn(300L, 1_200L)

        // Refine phase offset by maximizing onset energy summed on candidate beat grid
        val stepsPerBeat = (beatPeriodMs / hopMs).toInt().coerceAtLeast(4)
        var bestPhase = 0
        var bestPhaseScore = -1.0
        for (phase in 0 until stepsPerBeat) {
            var score = 0.0
            var idx = phase
            while (idx < onset.size) {
                score += onset[idx] + (if (idx + 1 < onset.size) onset[idx + 1] * 0.5 else 0.0)
                idx += stepsPerBeat
            }
            if (score > bestPhaseScore) {
                bestPhaseScore = score
                bestPhase = phase
            }
        }

        val beats = ArrayList<Long>()
        var tMs = (bestPhase.toLong() * hopMs).coerceAtLeast(0L)
        while (tMs <= durationMs) {
            beats.add(tMs)
            tMs += beatPeriodMs
        }
        if (beats.isEmpty()) beats.add(0L)

        return BeatAnalysisResult(
            estimatedBpm = bpm,
            durationMs = durationMs,
            beatTimestampsMs = beats,
            energyCurve = normalizedCurve.take(240)
        )
    }

    private fun estimateBpmFromOnset(onset: FloatArray, hopMs: Int): Int {
        if (onset.size < 30) return 120
        val minLag = ((60_000.0 / 190.0) / hopMs).roundToInt().coerceAtLeast(10)
        val maxLag = ((60_000.0 / 60.0) / hopMs).roundToInt().coerceAtMost(onset.size / 2)
        if (maxLag <= minLag) return 120

        var bestLag = minLag
        var bestCorr = -1.0
        for (lag in minLag..maxLag) {
            var corr = 0.0
            for (i in 0 until (onset.size - lag)) {
                corr += onset[i].toDouble() * onset[i + lag].toDouble()
            }
            if (corr > bestCorr) {
                bestCorr = corr
                bestLag = lag
            }
        }
        val bpm = (60_000.0 / (bestLag.toDouble() * hopMs)).roundToInt()
        return bpm.coerceIn(60, 190)
    }

    /**
     * Snaps scene durations cleanly to bar/beat boundaries (integer seconds `1..60`) based on detected BPM
     * or beat timestamps so cuts land right on strong musical beats.
     */
    fun snapScenesToBeats(
        scenes: List<SceneSpec>,
        analysis: BeatAnalysisResult,
        beatsPerCut: Int = 4
    ): List<SceneSpec> {
        if (scenes.isEmpty()) return emptyList()
        val beatSec = (60.0 / analysis.estimatedBpm.coerceIn(60, 190).toDouble()) * beatsPerCut.coerceIn(1, 16)
        val snappedDurSec = beatSec.roundToInt().coerceIn(2, 24)
        return scenes.mapIndexed { idx, scene ->
            val targetSec = if (analysis.beatTimestampsMs.size >= 4) {
                val stride = beatsPerCut.coerceIn(1, 16)
                val bStart = analysis.beatTimestampsMs.getOrElse(idx * stride) { idx * snappedDurSec * 1_000L }
                val bEnd = analysis.beatTimestampsMs.getOrElse((idx + 1) * stride) { bStart + snappedDurSec * 1_000L }
                ((bEnd - bStart) / 1_000.0).roundToInt().coerceIn(2, 60)
            } else {
                snappedDurSec
            }
            scene.copy(durationSec = targetSec)
        }
    }

    private fun decodeCompressedAudioToPcm(file: File): DecodedPcm? = runCatching {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            var trackIdx = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    trackIdx = i
                    format = fmt
                    break
                }
            }
            if (trackIdx < 0 || format == null) return@runCatching null
            extractor.selectTrack(trackIdx)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val sr = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val ch = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(format, null, null, 0)
                start()
            }
            val info = MediaCodec.BufferInfo()
            val pcmOut = ArrayList<Short>(sr * ch * 10)
            val maxSamples = sr * ch * 65 // cap to 65s analysis for memory safety
            var inputDone = false
            var outputDone = false
            var guard = 0
            while (!outputDone && guard < 12_000 && pcmOut.size < maxSamples) {
                guard++
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(5_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val sz = extractor.readSampleData(inBuf, 0)
                        if (sz < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sz, extractor.sampleTime.coerceAtLeast(0L), 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 5_000L)
                if (outIdx >= 0) {
                    val outBuf = codec.getOutputBuffer(outIdx)
                    if (outBuf != null && info.size > 0) {
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        val sb = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        while (sb.hasRemaining() && pcmOut.size < maxSamples) {
                            pcmOut.add(sb.get())
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                }
            }
            if (pcmOut.isEmpty()) null else DecodedPcm(sr, ch, pcmOut.toShortArray())
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }.getOrNull()
}
