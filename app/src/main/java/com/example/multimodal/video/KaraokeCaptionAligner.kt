package com.example.multimodal.video

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import com.example.R
import com.sandyos.studio.core.SubtitleWatermarkConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * **VID-04 & VID-15: Word-Level Karaoke Caption Aligner & Typography/Watermark/Safe-Zone Compositor**
 */
object KaraokeCaptionAligner {

    suspend fun alignSegment(
        repository: CarbonVideoRepository?,
        transcript: String,
        audioFile: File?,
        startMs: Long,
        durationMs: Long,
        languageTag: String = "en"
    ): AlignedCaptionSegment = withContext(Dispatchers.IO) {
        val clean = transcript.trim()
        val safeDur = durationMs.coerceAtLeast(300L)
        if (clean.isEmpty()) {
            return@withContext AlignedCaptionSegment("", startMs, startMs + safeDur, emptyList())
        }

        val remoteWords = if (repository != null) {
            repository.alignCaptions(
                transcriptHint = clean,
                audioFile = audioFile,
                durationMs = safeDur,
                language = languageTag
            ).getOrNull()
        } else null

        val timings = if (!remoteWords.isNullOrEmpty()) {
            remoteWords.map { w ->
                WordAlignmentTiming(
                    word = w.word,
                    startMs = (startMs + w.startMs).coerceIn(startMs, startMs + safeDur),
                    endMs = (startMs + w.endMs).coerceIn(startMs + 20L, startMs + safeDur)
                )
            }
        } else {
            buildDeterministicWordTimings(clean, startMs, safeDur)
        }

        AlignedCaptionSegment(
            text = clean,
            startMs = startMs,
            endMs = startMs + safeDur,
            words = timings
        )
    }

    fun buildDeterministicWordTimings(
        text: String,
        startMs: Long,
        durationMs: Long
    ): List<WordAlignmentTiming> {
        val tokens = text.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (tokens.isEmpty()) return emptyList()
        val safeDur = durationMs.coerceAtLeast(250L)
        val totalWeight = tokens.sumOf { it.length.coerceAtLeast(2) }.coerceAtLeast(1)
        var cursorMs = startMs
        return tokens.mapIndexed { idx, word ->
            val weight = word.length.coerceAtLeast(2)
            val span = if (idx == tokens.lastIndex) {
                (startMs + safeDur - cursorMs).coerceAtLeast(40L)
            } else {
                ((safeDur * weight) / totalWeight).coerceAtLeast(40L)
            }
            val end = (cursorMs + span).coerceAtMost(startMs + safeDur)
            WordAlignmentTiming(word = word, startMs = cursorMs, endMs = end).also {
                cursorMs = end
            }
        }
    }

    fun resolveTypefaceForText(
        context: Context,
        fontId: String,
        sampleText: String
    ): Typeface {
        val hasBengali = sampleText.any { it.code in 0x0980..0x09FF }
        val hasDevanagari = sampleText.any { it.code in 0x0900..0x097F }
        val fontRes = when {
            hasBengali || fontId == "noto_sans_bengali" -> R.font.noto_sans_bengali
            hasDevanagari || fontId == "noto_sans_devanagari" -> R.font.noto_sans_devanagari
            fontId == "playfair_display" -> R.font.playfair_display
            fontId == "bebas_neue" -> R.font.bebas_neue
            else -> R.font.montserrat
        }
        return runCatching {
            ResourcesCompat.getFont(context, fontRes)
        }.getOrNull() ?: Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    /**
     * Renders word-highlighted Karaoke subtitle banner + optional Watermark + optional 9:16 Safe-Zone guides.
     */
    fun renderCaptionAndWatermarkOverlay(
        context: Context?,
        width: Int,
        height: Int,
        text: String,
        currentTimestampMs: Long,
        wordTimings: List<WordAlignmentTiming>,
        config: SubtitleWatermarkConfig,
        highlightColorInt: Int = 0xFFFFD54F.toInt(),
        baseTextColorInt: Int = Color.WHITE
    ): Bitmap {
        val w = width.coerceAtLeast(64)
        val h = height.coerceAtLeast(64)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val cleanText = text.trim()
        if (cleanText.isNotEmpty() && config.enabled) {
            val resolvedTypeface = if (context != null) {
                resolveTypefaceForText(context, config.fontId, cleanText)
            } else {
                Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val textSizePx = (h * 0.038f).coerceIn(18f, 46f)
            val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = runCatching { Color.parseColor(config.textColorHex) }.getOrDefault(baseTextColorInt)
                textSize = textSizePx
                typeface = resolvedTypeface
                setShadowLayer(4f, 0f, 2f, Color.BLACK)
            }
            val activePaint = Paint(basePaint).apply {
                color = runCatching { Color.parseColor(config.highlightColorHex) }.getOrDefault(highlightColorInt)
            }

            val words = cleanText.split(Regex("\\s+")).filter { it.isNotBlank() }.take(18)
            val spaceW = basePaint.measureText(" ")
            val maxLineW = w * 0.84f
            val lines = mutableListOf<List<Pair<Int, String>>>()
            var curLine = mutableListOf<Pair<Int, String>>()
            var curW = 0f
            words.forEachIndexed { idx, word ->
                val ww = basePaint.measureText(word)
                if (curLine.isNotEmpty() && curW + spaceW + ww > maxLineW) {
                    lines.add(curLine)
                    curLine = mutableListOf(idx to word)
                    curW = ww
                } else {
                    if (curLine.isNotEmpty()) curW += spaceW
                    curLine.add(idx to word)
                    curW += ww
                }
            }
            if (curLine.isNotEmpty()) lines.add(curLine)

            val visibleLines = lines.take(2)
            val lineHeight = textSizePx * 1.32f
            val boxH = visibleLines.size * lineHeight + h * 0.028f
            val centerY = h * config.verticalPositionFrac.coerceIn(0.18f, 0.92f)
            val top = (centerY - boxH * 0.5f).coerceIn(h * 0.08f, h - boxH - h * 0.04f)
            val bottom = top + boxH

            if (config.showBackdropBox) {
                val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(178, 12, 16, 26)
                }
                canvas.drawRoundRect(
                    RectF(w * 0.06f, top, w * 0.94f, bottom),
                    16f,
                    16f,
                    boxPaint
                )
            }

            var lineY = top + h * 0.014f + textSizePx
            for (lineWords in visibleLines) {
                val lineTotalW = lineWords.sumOf { basePaint.measureText(it.second).toDouble() }.toFloat() +
                    spaceW * (lineWords.size - 1).coerceAtLeast(0)
                var drawX = (w - lineTotalW) * 0.5f
                for ((wordIdx, wordStr) in lineWords) {
                    val timing = wordTimings.getOrNull(wordIdx)
                    val isActive = timing != null &&
                        currentTimestampMs in timing.startMs..timing.endMs
                    val paintToUse = if (isActive) activePaint else basePaint
                    canvas.drawText(wordStr, drawX, lineY, paintToUse)
                    drawX += basePaint.measureText(wordStr) + spaceW
                }
                lineY += lineHeight
            }
        }

        // Optional Watermark Text Badge (or Logo Tag)
        val wmText = config.watermarkText.trim()
        if (wmText.isNotEmpty() && config.watermarkOpacity > 0.02f) {
            val wmPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb((config.watermarkOpacity.coerceIn(0f, 1f) * 230).toInt(), 255, 255, 255)
                textSize = (h * 0.024f).coerceIn(14f, 28f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                setShadowLayer(3f, 0f, 1f, Color.BLACK)
            }
            val tw = wmPaint.measureText(wmText)
            val padX = w * 0.04f
            val padY = h * 0.04f
            val (wx, wy) = when (config.watermarkCorner) {
                "TOP_LEFT" -> padX to (padY + wmPaint.textSize)
                "TOP_RIGHT" -> (w - tw - padX) to (padY + wmPaint.textSize)
                "BOTTOM_LEFT" -> padX to (h - padY)
                else -> (w - tw - padX) to (h - padY)
            }
            canvas.drawText(wmText, wx, wy, wmPaint)
        }

        // Optional Reels 9:16 Safe-Zone Guide (for preview frames, never when exporting clean)
        if (config.showReelsSafeZoneGuide) {
            val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(145, 0, 229, 255)
                style = Paint.Style.STROKE
                strokeWidth = 2f
            }
            canvas.drawRect(w * 0.08f, h * 0.14f, w * 0.92f, h * 0.80f, guidePaint)
        }

        return bmp
    }
}
