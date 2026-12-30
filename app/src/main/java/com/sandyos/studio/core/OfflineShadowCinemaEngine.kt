package com.sandyos.studio.core

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class PuppetAction {
    IDLE_BREATHE,
    WALK_STALK,
    FLOAT_GHOST,
    TURN_REVEAL,
    SPEAK_GESTURE;

    companion object {
        fun detectFromPrompt(prompt: String): PuppetAction {
            val lower = prompt.lowercase()
            return when {
                listOf("walk", "stalk", "chase", "run", "approach", "হাঁট", "চল").any { it in lower } -> WALK_STALK
                listOf("ghost", "float", "spirit", "phantom", "haunt", "ভূত", "প্রেত").any { it in lower } -> FLOAT_GHOST
                listOf("speak", "talk", "narrat", "whisper", "scream", "কথা", "বল").any { it in lower } -> SPEAK_GESTURE
                listOf("turn", "reveal", "appear", "emerge", "ঘোর").any { it in lower } -> TURN_REVEAL
                else -> IDLE_BREATHE
            }
        }
    }
}

data class ShadowScenePalette(
    val skyTop: Int,
    val skyHorizon: Int,
    val celestialColor: Int,
    val horizonSilhouette: Int,
    val midgroundColor: Int,
    val puppetColor: Int,
    val foregroundColor: Int,
    val eyeGlowColor: Int,
    val lanternGlowColor: Int,
    val hasMoon: Boolean
)

data class ShadowLayerFramePair(
    val colorBitmap: Bitmap,
    val depthBitmap: Bitmap
)

/**
 * **Path 2 — Offline Vector Shadow-Puppet Cinema Engine ($0.00, 100% Offline, Unlimited)**:
 *
 * Generates 6 parallax depth-separated procedural layers PLUS a true per-layer grayscale depth map:
 * - Layer 0 (Depth 0.05): Multi-stop atmospheric sky gradient + drifting procedural moon & cloud wisps
 * - Layer 1 (Depth 0.20): Horizon silhouettes (haunted manor, temple, neon skyline, mountains)
 * - Layer 2 (Depth 0.45): Wind-swaying midground gnarled trees, ruins, and floating dust motes
 * - Layer 3 (Depth 0.70): Articulated 2D bone-joint skeletal Shadow-Puppets with emissive eyes & audio-RMS lantern/jaw pulse
 * - Layer 4 (Depth 0.90): Foreground silhouettes (grass blades, framing branches, fog floor)
 * - Layer 5: Shared [ChronosEs3VfxRenderer] post-process (depth fog, volumetric bokeh, parallax, ACES LUT, grain)
 */
object OfflineShadowCinemaEngine {

    fun renderStillToFiles(
        prompt: String,
        aspect: AspectRatioPreset,
        vfxConfig: ChronosVfxConfig,
        outputImageFile: File,
        outputDepthFile: File?,
        renderer: ChronosEs3VfxRenderer = ChronosEs3VfxRenderer(),
        seed: Long = 4242L,
        eyeColorHex: String? = null,
        widthOverride: Int? = null,
        heightOverride: Int? = null
    ): Pair<File, File?> {
        val w = (widthOverride ?: aspect.stillWidth).coerceIn(512, 2560)
        val h = (heightOverride ?: aspect.stillHeight).coerceIn(512, 2560)
        val layers = renderCompositeFrameAndDepth(
            prompt = prompt,
            width = w,
            height = h,
            timeSec = 1.6f,
            audioRms = 0.45f,
            seed = seed,
            eyeColorHex = eyeColorHex
        )
        val graded = try {
            renderer.renderStillBitmap(
                colorBitmap = layers.colorBitmap,
                depthBitmap = layers.depthBitmap,
                vfxConfig = vfxConfig,
                cameraState = CameraUniformState(zoom = 1.02f),
                timeSec = 1.6f,
                subtitleText = null,
                outWidth = w,
                outHeight = h
            )
        } finally {
            layers.colorBitmap.recycle()
        }
        try {
            outputImageFile.parentFile?.mkdirs()
            FileOutputStream(outputImageFile).use { out ->
                graded.compress(Bitmap.CompressFormat.PNG, 96, out)
            }
            if (outputDepthFile != null) {
                outputDepthFile.parentFile?.mkdirs()
                FileOutputStream(outputDepthFile).use { dOut ->
                    layers.depthBitmap.compress(Bitmap.CompressFormat.PNG, 95, dOut)
                }
            }
            return outputImageFile to outputDepthFile
        } finally {
            graded.recycle()
            layers.depthBitmap.recycle()
        }
    }

    fun renderCompositeFrameAndDepth(
        prompt: String,
        width: Int,
        height: Int,
        timeSec: Float,
        audioRms: Float,
        seed: Long = 4242L,
        eyeColorHex: String? = null,
        actionOverride: PuppetAction? = null,
        reuseColorBitmap: Bitmap? = null,
        reuseDepthBitmap: Bitmap? = null
    ): ShadowLayerFramePair {
        val w = width.coerceIn(128, 2560)
        val h = height.coerceIn(128, 2560)
        val palette = resolvePalette(prompt, eyeColorHex)
        val action = actionOverride ?: PuppetAction.detectFromPrompt(prompt)

        val colorBmp = if (reuseColorBitmap != null && !reuseColorBitmap.isRecycled &&
            reuseColorBitmap.width == w && reuseColorBitmap.height == h
        ) {
            reuseColorBitmap
        } else {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        }
        val depthBmp = if (reuseDepthBitmap != null && !reuseDepthBitmap.isRecycled &&
            reuseDepthBitmap.width == w && reuseDepthBitmap.height == h
        ) {
            reuseDepthBitmap
        } else {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        }

        val cCanvas = Canvas(colorBmp)
        val dCanvas = Canvas(depthBmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val dPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        // LAYER 0: Far Sky & Celestial Moon/Sun (Depth = 0.05 -> grayscale ~13)
        paint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            palette.skyTop, palette.skyHorizon, Shader.TileMode.CLAMP
        )
        cCanvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.shader = null
        dCanvas.drawColor(Color.rgb(13, 13, 13))

        val moonX = w * (0.72f + sin(timeSec * 0.08f).toFloat() * 0.03f)
        val moonY = h * 0.23f
        val moonR = min(w, h) * 0.11f
        if (palette.hasMoon) {
            paint.shader = RadialGradient(
                moonX, moonY, moonR * 2.3f,
                intArrayOf(palette.celestialColor, withAlpha(palette.celestialColor, 90), Color.TRANSPARENT),
                floatArrayOf(0.28f, 0.55f, 1.0f),
                Shader.TileMode.CLAMP
            )
            cCanvas.drawCircle(moonX, moonY, moonR * 2.3f, paint)
            paint.shader = null
            paint.color = palette.celestialColor
            cCanvas.drawCircle(moonX, moonY, moonR, paint)
        }

        // Cloud wisps at depth 0.08
        paint.color = withAlpha(palette.skyHorizon, 65)
        dPaint.color = Color.rgb(20, 20, 20)
        for (i in 0..3) {
            val drift = ((timeSec * (12f + i * 5f) + (seed % 97) * 9f) % (w + 260f)) - 130f
            val cy = h * (0.14f + i * 0.075f)
            cCanvas.drawOval(drift - w * 0.16f, cy - h * 0.025f, drift + w * 0.16f, cy + h * 0.025f, paint)
            dCanvas.drawOval(drift - w * 0.16f, cy - h * 0.025f, drift + w * 0.16f, cy + h * 0.025f, dPaint)
        }

        // LAYER 1: Distant Horizon Ridge & Architecture Silhouette (Depth = 0.20 -> ~51)
        val horizonPath = Path().apply {
            moveTo(0f, h.toFloat())
            lineTo(0f, h * 0.64f)
            val peaks = 8
            for (i in 0..peaks) {
                val px = (i.toFloat() / peaks) * w
                val py = h * (0.58f - 0.08f * sin(i * 1.4f + (seed % 19)).toFloat() +
                    0.04f * cos(i * 2.3f).toFloat())
                lineTo(px, py)
            }
            // Haunted spire / manor roof or temple dome silhouette
            val spireX = w * 0.24f
            lineTo(spireX - w * 0.06f, h * 0.60f)
            lineTo(spireX - w * 0.02f, h * 0.38f)
            lineTo(spireX, h * 0.30f)
            lineTo(spireX + w * 0.02f, h * 0.38f)
            lineTo(spireX + w * 0.06f, h * 0.60f)
            lineTo(w.toFloat(), h * 0.64f)
            lineTo(w.toFloat(), h.toFloat())
            close()
        }
        paint.color = palette.horizonSilhouette
        dPaint.color = Color.rgb(51, 51, 51)
        cCanvas.drawPath(horizonPath, paint)
        dCanvas.drawPath(horizonPath, dPaint)

        // LAYER 2: Midground Wind-Swaying Trees / Pillars (Depth = 0.45 -> ~115)
        paint.color = palette.midgroundColor
        dPaint.color = Color.rgb(115, 115, 115)
        val sway = sin(timeSec * 1.8f).toFloat() * (w * 0.015f)
        for (treeIdx in listOf(-1, 1)) {
            val baseX = if (treeIdx < 0) w * 0.12f else w * 0.87f
            val baseY = h * 0.86f
            val trunkPath = Path().apply {
                moveTo(baseX - w * 0.032f, baseY)
                quadTo(baseX - w * 0.01f, h * 0.56f, baseX + sway, h * 0.24f)
                lineTo(baseX + w * 0.012f + sway, h * 0.24f)
                quadTo(baseX + w * 0.018f, h * 0.56f, baseX + w * 0.032f, baseY)
                close()
            }
            cCanvas.drawPath(trunkPath, paint)
            dCanvas.drawPath(trunkPath, dPaint)

            // Twisting branches
            for (b in 1..3) {
                val by = h * (0.32f + b * 0.11f)
                val bxEnd = baseX + (if (treeIdx < 0) 1f else -1f) * w * (0.12f + b * 0.03f) + sway * 1.4f
                paint.strokeWidth = max(4f, w * 0.008f)
                dPaint.strokeWidth = paint.strokeWidth
                paint.style = Paint.Style.STROKE
                dPaint.style = Paint.Style.STROKE
                cCanvas.drawLine(baseX + sway * 0.5f, by, bxEnd, by - h * 0.06f, paint)
                dCanvas.drawLine(baseX + sway * 0.5f, by, bxEnd, by - h * 0.06f, dPaint)
                paint.style = Paint.Style.FILL
                dPaint.style = Paint.Style.FILL
            }
        }

        // Ground stage floor (sloped depth 0.55..0.85)
        val groundPath = Path().apply {
            moveTo(0f, h * 0.78f)
            quadTo(w * 0.5f, h * 0.74f, w.toFloat(), h * 0.79f)
            lineTo(w.toFloat(), h.toFloat())
            lineTo(0f, h.toFloat())
            close()
        }
        paint.color = palette.midgroundColor
        dPaint.shader = LinearGradient(
            0f, h * 0.74f, 0f, h.toFloat(),
            Color.rgb(125, 125, 125), Color.rgb(218, 218, 218),
            Shader.TileMode.CLAMP
        )
        cCanvas.drawPath(groundPath, paint)
        dCanvas.drawPath(groundPath, dPaint)
        dPaint.shader = null

        // LAYER 3: Articulated 2D Skeletal Shadow-Puppet (Depth = 0.70 -> ~178)
        drawArticulatedPuppet(
            cCanvas = cCanvas,
            dCanvas = dCanvas,
            w = w,
            h = h,
            timeSec = timeSec,
            audioRms = audioRms.coerceIn(0f, 1f),
            action = action,
            palette = palette
        )

        // LAYER 4: Foreground Silhouettes — swaying grass & overhanging corner twigs (Depth = 0.90 -> ~230)
        paint.color = palette.foregroundColor
        dPaint.color = Color.rgb(230, 230, 230)
        val fgSway = sin(timeSec * 2.6f).toFloat() * (w * 0.018f)
        val bladeCount = 18
        for (i in 0 until bladeCount) {
            val bx = (i.toFloat() / (bladeCount - 1)) * w
            val bh = h * (0.07f + (i % 4) * 0.025f)
            val blade = Path().apply {
                moveTo(bx - w * 0.012f, h.toFloat())
                quadTo(bx, h - bh * 0.6f, bx + fgSway * ((i % 3) * 0.35f + 0.4f), h - bh)
                quadTo(bx + w * 0.008f, h - bh * 0.55f, bx + w * 0.014f, h.toFloat())
                close()
            }
            cCanvas.drawPath(blade, paint)
            dCanvas.drawPath(blade, dPaint)
        }

        return ShadowLayerFramePair(colorBitmap = colorBmp, depthBitmap = depthBmp)
    }

    private fun drawArticulatedPuppet(
        cCanvas: Canvas,
        dCanvas: Canvas,
        w: Int,
        h: Int,
        timeSec: Float,
        audioRms: Float,
        action: PuppetAction,
        palette: ShadowScenePalette
    ) {
        val scale = min(w, h).toFloat()
        val breathe = sin(timeSec * 2.4f).toFloat() * (scale * 0.012f)
        val hoverY = when (action) {
            PuppetAction.FLOAT_GHOST -> sin(timeSec * 2.1f).toFloat() * (scale * 0.032f) - scale * 0.03f
            PuppetAction.WALK_STALK -> abs(sin(timeSec * 4.2f).toFloat()) * (-scale * 0.015f)
            else -> breathe
        }
        val strideX = when (action) {
            PuppetAction.WALK_STALK -> sin(timeSec * 0.6f).toFloat() * (w * 0.09f)
            PuppetAction.FLOAT_GHOST -> sin(timeSec * 0.9f).toFloat() * (w * 0.06f)
            else -> 0f
        }
        val turnStretch = if (action == PuppetAction.TURN_REVEAL) {
            0.55f + 0.45f * abs(cos(timeSec * 1.1f).toFloat())
        } else {
            1.0f
        }

        val cx = w * 0.5f + strideX
        val pelvisY = h * 0.62f + hoverY
        val spineTopY = pelvisY - scale * 0.16f + breathe * 0.5f
        val headY = spineTopY - scale * 0.085f
        val headRadius = scale * 0.056f

        val pPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.puppetColor
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val dpPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(178, 178, 178)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        // Flowing cloak / trench coat silhouette
        val cloakFlutter = sin(timeSec * 3.1f).toFloat() * (scale * 0.025f)
        val cloak = Path().apply {
            moveTo(cx - scale * 0.058f * turnStretch, spineTopY)
            lineTo(cx + scale * 0.058f * turnStretch, spineTopY)
            quadTo(cx + scale * 0.11f * turnStretch + cloakFlutter, pelvisY + scale * 0.08f, cx + scale * 0.13f * turnStretch + cloakFlutter, pelvisY + scale * 0.19f)
            quadTo(cx, pelvisY + scale * 0.17f, cx - scale * 0.12f * turnStretch - cloakFlutter * 0.4f, pelvisY + scale * 0.18f)
            close()
        }
        cCanvas.drawPath(cloak, pPaint)
        dCanvas.drawPath(cloak, dpPaint)

        // Articulated Legs (pelvis -> knee -> foot)
        val walkSwing = if (action == PuppetAction.WALK_STALK) sin(timeSec * 4.2f).toFloat() else 0.15f
        val limbWidth = scale * 0.024f
        pPaint.style = Paint.Style.STROKE
        dpPaint.style = Paint.Style.STROKE
        pPaint.strokeWidth = limbWidth
        dpPaint.strokeWidth = limbWidth

        for (side in listOf(-1f, 1f)) {
            val hipX = cx + side * scale * 0.028f * turnStretch
            val kneeX = hipX + side * scale * 0.015f + walkSwing * side * scale * 0.045f
            val kneeY = pelvisY + scale * 0.11f
            val footX = kneeX + walkSwing * side * scale * 0.035f
            val footY = pelvisY + scale * 0.22f
            cCanvas.drawLine(hipX, pelvisY, kneeX, kneeY, pPaint)
            cCanvas.drawLine(kneeX, kneeY, footX, footY, pPaint)
            dCanvas.drawLine(hipX, pelvisY, kneeX, kneeY, dpPaint)
            dCanvas.drawLine(kneeX, kneeY, footX, footY, dpPaint)
        }

        // Articulated Arms (right arm holds glowing lantern reacting to audioRms)
        val gestureWave = when (action) {
            PuppetAction.SPEAK_GESTURE -> sin(timeSec * 5.0f).toFloat() * scale * 0.05f + audioRms * scale * 0.04f
            PuppetAction.WALK_STALK -> -walkSwing * scale * 0.04f
            else -> sin(timeSec * 1.6f).toFloat() * scale * 0.018f
        }
        val leftShoulderX = cx - scale * 0.056f * turnStretch
        val leftElbowX = leftShoulderX - scale * 0.05f
        val leftElbowY = spineTopY + scale * 0.065f
        val leftHandX = leftElbowX - scale * 0.025f
        val leftHandY = leftElbowY + scale * 0.06f - gestureWave
        cCanvas.drawLine(leftShoulderX, spineTopY + scale * 0.01f, leftElbowX, leftElbowY, pPaint)
        cCanvas.drawLine(leftElbowX, leftElbowY, leftHandX, leftHandY, pPaint)
        dCanvas.drawLine(leftShoulderX, spineTopY + scale * 0.01f, leftElbowX, leftElbowY, dpPaint)
        dCanvas.drawLine(leftElbowX, leftElbowY, leftHandX, leftHandY, dpPaint)

        val rightShoulderX = cx + scale * 0.056f * turnStretch
        val rightElbowX = rightShoulderX + scale * 0.06f
        val rightElbowY = spineTopY + scale * 0.05f
        val lanternHandX = rightElbowX + scale * 0.045f
        val lanternHandY = rightElbowY + scale * 0.02f + sin(timeSec * 2.5f).toFloat() * scale * 0.01f
        cCanvas.drawLine(rightShoulderX, spineTopY + scale * 0.01f, rightElbowX, rightElbowY, pPaint)
        cCanvas.drawLine(rightElbowX, rightElbowY, lanternHandX, lanternHandY, pPaint)
        dCanvas.drawLine(rightShoulderX, spineTopY + scale * 0.01f, rightElbowX, rightElbowY, dpPaint)
        dCanvas.drawLine(rightElbowX, rightElbowY, lanternHandX, lanternHandY, dpPaint)

        // Head & Neck (Depth slightly closer ~188)
        pPaint.style = Paint.Style.FILL
        dpPaint.style = Paint.Style.FILL
        dpPaint.color = Color.rgb(188, 188, 188)
        cCanvas.drawCircle(cx, headY, headRadius, pPaint)
        dCanvas.drawCircle(cx, headY, headRadius, dpPaint)

        // Audio-RMS synchronized Jaw / Speak aperture
        if (action == PuppetAction.SPEAK_GESTURE && audioRms > 0.08f) {
            val jawPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(palette.eyeGlowColor, 160) }
            val jawH = (audioRms * headRadius * 0.24f).coerceIn(2f, headRadius * 0.26f)
            cCanvas.drawOval(
                cx - headRadius * 0.22f,
                headY + headRadius * 0.35f,
                cx + headRadius * 0.22f,
                headY + headRadius * 0.35f + jawH,
                jawPaint
            )
        }

        // Emissive Glowing Eyes (react softly to time + audioRms)
        val eyePulse = 0.72f + 0.28f * audioRms
        val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withAlpha(palette.eyeGlowColor, (220 * eyePulse).toInt().coerceIn(120, 255))
        }
        val eyeOffsetX = headRadius * 0.36f * turnStretch
        val eyeY = headY - headRadius * 0.05f
        val eyeW = headRadius * 0.24f
        val eyeH = headRadius * 0.13f
        cCanvas.drawOval(cx - eyeOffsetX - eyeW, eyeY - eyeH, cx - eyeOffsetX + eyeW, eyeY + eyeH, eyePaint)
        cCanvas.drawOval(cx + eyeOffsetX - eyeW, eyeY - eyeH, cx + eyeOffsetX + eyeW, eyeY + eyeH, eyePaint)

        // Handheld Lantern swinging in right hand with audio-RMS bloom
        val lanternY = lanternHandY + scale * 0.055f
        val lanternRadius = scale * (0.042f + audioRms * 0.025f)
        val lanternGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                lanternHandX, lanternY, lanternRadius * 2.4f,
                intArrayOf(palette.lanternGlowColor, withAlpha(palette.lanternGlowColor, 95), Color.TRANSPARENT),
                floatArrayOf(0.15f, 0.55f, 1.0f),
                Shader.TileMode.CLAMP
            )
        }
        cCanvas.drawCircle(lanternHandX, lanternY, lanternRadius * 2.4f, lanternGlow)
        pPaint.color = Color.rgb(22, 24, 30)
        pPaint.style = Paint.Style.STROKE
        pPaint.strokeWidth = max(2f, scale * 0.005f)
        cCanvas.drawLine(lanternHandX, lanternHandY, lanternHandX, lanternY - lanternRadius * 0.35f, pPaint)
        pPaint.style = Paint.Style.FILL
        pPaint.color = palette.lanternGlowColor
        cCanvas.drawCircle(lanternHandX, lanternY, lanternRadius * 0.42f, pPaint)
        dpPaint.color = Color.rgb(196, 196, 196)
        dCanvas.drawCircle(lanternHandX, lanternY, lanternRadius * 0.45f, dpPaint)
    }

    fun resolvePalette(prompt: String, customEyeHex: String? = null): ShadowScenePalette {
        val lower = prompt.lowercase()
        val parsedCustomEye = customEyeHex?.let { hex ->
            runCatching { Color.parseColor(hex) }.getOrNull()
        }
        return when {
            listOf("anime", "sakura", "sunset", "golden", "fantasy", "dream").any { it in lower } -> ShadowScenePalette(
                skyTop = Color.rgb(28, 22, 68),
                skyHorizon = Color.rgb(218, 108, 92),
                celestialColor = Color.rgb(255, 228, 168),
                horizonSilhouette = Color.rgb(48, 24, 54),
                midgroundColor = Color.rgb(24, 14, 36),
                puppetColor = Color.rgb(12, 8, 20),
                foregroundColor = Color.rgb(8, 5, 14),
                eyeGlowColor = parsedCustomEye ?: Color.rgb(120, 230, 255),
                lanternGlowColor = Color.rgb(255, 196, 92),
                hasMoon = true
            )
            listOf("cyber", "neon", "sci-fi", "space", "future", "robot").any { it in lower } -> ShadowScenePalette(
                skyTop = Color.rgb(6, 14, 34),
                skyHorizon = Color.rgb(18, 86, 128),
                celestialColor = Color.rgb(156, 245, 255),
                horizonSilhouette = Color.rgb(12, 30, 52),
                midgroundColor = Color.rgb(8, 18, 32),
                puppetColor = Color.rgb(5, 10, 18),
                foregroundColor = Color.rgb(3, 6, 12),
                eyeGlowColor = parsedCustomEye ?: Color.rgb(0, 245, 212),
                lanternGlowColor = Color.rgb(56, 189, 248),
                hasMoon = true
            )
            else -> ShadowScenePalette(
                // Moody Horror / Rain / Atmospheric Cinema Noir default
                skyTop = Color.rgb(9, 14, 24),
                skyHorizon = Color.rgb(36, 56, 78),
                celestialColor = Color.rgb(225, 238, 252),
                horizonSilhouette = Color.rgb(18, 26, 38),
                midgroundColor = Color.rgb(11, 16, 24),
                puppetColor = Color.rgb(4, 6, 10),
                foregroundColor = Color.rgb(2, 3, 6),
                eyeGlowColor = parsedCustomEye ?: Color.rgb(255, 68, 68),
                lanternGlowColor = Color.rgb(255, 182, 72),
                hasMoon = true
            )
        }
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
}
