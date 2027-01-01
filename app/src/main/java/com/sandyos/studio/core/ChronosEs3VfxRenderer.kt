package com.sandyos.studio.core

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

data class CameraUniformState(
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val zoom: Float = 1f,
    val tilt: Float = 0f,
    val shakeIntensity: Float = 0f
) {
    companion object {
        fun forMotion(
            motion: CameraMotion,
            progress: Float,
            audioRms: Float,
            shakeMultiplier: Float = 1f
        ): CameraUniformState {
            val t = progress.coerceIn(0f, 1f)
            val smooth = t * t * (3f - 2f * t)
            val base = when (motion) {
                CameraMotion.DOLLY_IN -> CameraUniformState(
                    offsetX = (smooth - 0.5f) * 0.08f,
                    offsetY = sin(t * PI).toFloat() * 0.03f,
                    zoom = 1.0f + smooth * 0.14f,
                    tilt = (smooth - 0.5f) * 0.015f,
                    shakeIntensity = audioRms * 0.15f
                )
                CameraMotion.DOLLY_OUT -> CameraUniformState(
                    offsetX = (0.5f - smooth) * 0.06f,
                    offsetY = 0f,
                    zoom = 1.15f - smooth * 0.14f,
                    tilt = (0.5f - smooth) * 0.012f,
                    shakeIntensity = audioRms * 0.1f
                )
                CameraMotion.PAN_LEFT, CameraMotion.TRUCK_LEFT -> CameraUniformState(
                    offsetX = 0.25f - smooth * 0.5f,
                    offsetY = sin(t * PI).toFloat() * 0.02f,
                    zoom = 1.08f,
                    tilt = -0.01f,
                    shakeIntensity = 0.04f
                )
                CameraMotion.PAN_RIGHT, CameraMotion.TRUCK_RIGHT -> CameraUniformState(
                    offsetX = -0.25f + smooth * 0.5f,
                    offsetY = sin(t * PI).toFloat() * 0.02f,
                    zoom = 1.08f,
                    tilt = 0.01f,
                    shakeIntensity = 0.04f
                )
                CameraMotion.ORBIT_SUBTLE -> CameraUniformState(
                    offsetX = sin(t * 2f * PI).toFloat() * 0.28f,
                    offsetY = cos(t * 2f * PI).toFloat() * 0.10f,
                    zoom = 1.06f + sin(t * PI).toFloat() * 0.05f,
                    tilt = sin(t * 2f * PI).toFloat() * 0.02f,
                    shakeIntensity = 0.05f
                )
                CameraMotion.ORBIT_360 -> CameraUniformState(
                    offsetX = sin(t * 2f * PI).toFloat() * 0.42f,
                    offsetY = cos(t * 2f * PI).toFloat() * 0.16f,
                    zoom = 1.10f + sin(t * 2f * PI).toFloat() * 0.06f,
                    tilt = sin(t * 2f * PI).toFloat() * 0.045f,
                    shakeIntensity = 0.06f
                )
                CameraMotion.DUTCH_TILT -> CameraUniformState(
                    offsetX = (smooth - 0.5f) * 0.10f,
                    offsetY = (smooth - 0.5f) * 0.04f,
                    zoom = 1.12f,
                    tilt = -0.11f + smooth * 0.22f,
                    shakeIntensity = 0.08f + audioRms * 0.12f
                )
                CameraMotion.CRANE_UP -> CameraUniformState(
                    offsetX = 0f,
                    offsetY = 0.26f - smooth * 0.52f,
                    zoom = 1.12f - smooth * 0.08f,
                    tilt = (smooth - 0.5f) * 0.02f,
                    shakeIntensity = 0.03f
                )
                CameraMotion.HANDHELD_BREATHE, CameraMotion.HANDHELD -> CameraUniformState(
                    offsetX = sin(t * 4.5f).toFloat() * 0.12f,
                    offsetY = cos(t * 3.2f).toFloat() * 0.10f,
                    zoom = 1.04f + sin(t * 2.0f).toFloat() * 0.025f,
                    tilt = sin(t * 3.0f).toFloat() * 0.018f,
                    shakeIntensity = 0.25f + audioRms * 0.35f
                )
                CameraMotion.STATIC_STILL -> CameraUniformState(
                    offsetX = 0f,
                    offsetY = 0f,
                    zoom = 1.0f,
                    tilt = 0f,
                    shakeIntensity = 0f
                )
            }
            return base.copy(shakeIntensity = (base.shakeIntensity * shakeMultiplier).coerceIn(0f, 1.5f))
        }
    }
}

/**
 * Shared **OpenGL ES 3.0 (`#version 300 es`)** cinema VFX & 2.5D depth-parallax post-processor
 * used identically by **Image Studio** (offscreen PBuffer/FBO -> Bitmap) and **Video Studio**
 * (`MediaCodec` EGL input `Surface` -> H.264 hardware encoder).
 *
 * Includes graceful deterministic CPU Cinema Post-Pass fallback when EGL is unavailable
 * (e.g. headless JVM Robolectric tests).
 */
class ChronosEs3VfxRenderer : AutoCloseable {

    private var eglDisplay: EGLDisplay? = null
    private var eglContext: EGLContext? = null
    private var eglSurface: EGLSurface? = null
    private var eglConfig: EGLConfig? = null
    private var programId: Int = 0
    private var vboId: Int = 0
    private var colorTexId: Int = 0
    private var depthTexId: Int = 0
    private var subtitleTexId: Int = 0
    private var isSurfaceBackedWindow = false
    private var currentWidth = 0
    private var currentHeight = 0

    // Cached uniform locations
    private var uColorTex = -1
    private var uDepthTex = -1
    private var uSubtitleTex = -1
    private var uHasSubtitle = -1
    private var uTime = -1
    private var uResolution = -1
    private var uCameraOffset = -1
    private var uZoom = -1
    private var uTilt = -1
    private var uShakeIntensity = -1
    private var uParallaxStrength = -1
    private var uFocusDepth = -1
    private var uBokehStrength = -1
    private var uFogDensity = -1
    private var uFogSpeed = -1
    private var uRainIntensity = -1
    private var uLightningFlash = -1
    private var uCandleFlicker = -1
    private var uGlowEyeMask = -1
    private var uEmissiveBoost = -1
    private var uFilmGrain = -1
    private var uChromaticAberration = -1
    private var uVignette = -1
    private var uLutPreset = -1
    private var uExposure = -1
    private var uContrast = -1
    private var uBrushCenter = -1
    private var uBrushFlow = -1
    private var uBrushRadius = -1
    private var uBrushStrength = -1

    fun renderStillBitmap(
        colorBitmap: Bitmap,
        depthBitmap: Bitmap?,
        vfxConfig: ChronosVfxConfig,
        cameraState: CameraUniformState = CameraUniformState(),
        timeSec: Float = 0f,
        subtitleText: String? = null,
        outWidth: Int = colorBitmap.width,
        outHeight: Int = colorBitmap.height,
        motionBrush: MotionBrushFlow = MotionBrushFlow(),
        customOverlayBitmap: Bitmap? = null
    ): Bitmap {
        val targetW = outWidth.coerceIn(64, 2560)
        val targetH = outHeight.coerceIn(64, 2560)
        val gpuRendered = runCatching {
            initOffscreenEglIfNeeded(targetW, targetH)
            drawEs3Frame(
                colorBitmap = colorBitmap,
                depthBitmap = depthBitmap,
                vfxConfig = vfxConfig,
                cameraState = cameraState,
                timeSec = timeSec,
                subtitleText = subtitleText,
                width = targetW,
                height = targetH,
                motionBrush = motionBrush,
                customOverlayBitmap = customOverlayBitmap
            )
            readPixelsBitmap(targetW, targetH)
        }.getOrNull()

        if (gpuRendered != null) return gpuRendered
        return applySoftwareCinemaFallback(
            colorBitmap = colorBitmap,
            vfxConfig = vfxConfig,
            cameraState = cameraState,
            subtitleText = subtitleText,
            outWidth = targetW,
            outHeight = targetH,
            customOverlayBitmap = customOverlayBitmap
        )
    }

    private fun isValidDisplay(d: EGLDisplay?): Boolean = d != null && d != EGL14.EGL_NO_DISPLAY
    private fun isValidContext(c: EGLContext?): Boolean = c != null && c != EGL14.EGL_NO_CONTEXT
    private fun isValidSurface(s: EGLSurface?): Boolean = s != null && s != EGL14.EGL_NO_SURFACE

    fun attachCodecWindowSurface(surface: Surface, width: Int, height: Int): Boolean {
        return runCatching {
            releaseEglSurfaceOnly()
            ensureEglDisplayAndContext(recordable = true)
            val disp = eglDisplay ?: error("Missing EGLDisplay")
            val ctx = eglContext ?: error("Missing EGLContext")
            val cfg = eglConfig ?: error("Missing EGLConfig")
            val attrib = intArrayOf(EGL14.EGL_NONE)
            val surf = EGL14.eglCreateWindowSurface(disp, cfg, surface, attrib, 0)
            check(isValidSurface(surf)) { "Failed to create EGL window surface" }
            eglSurface = surf
            check(EGL14.eglMakeCurrent(disp, surf, surf, ctx)) {
                "eglMakeCurrent failed on MediaCodec surface"
            }
            isSurfaceBackedWindow = true
            currentWidth = width
            currentHeight = height
            ensureShaderProgram()
            true
        }.getOrDefault(false)
    }

    fun renderFrameToAttachedSurface(
        colorBitmap: Bitmap,
        depthBitmap: Bitmap?,
        vfxConfig: ChronosVfxConfig,
        cameraState: CameraUniformState,
        timeSec: Float,
        presentationTimeNs: Long,
        subtitleText: String? = null,
        motionBrush: MotionBrushFlow = MotionBrushFlow(),
        customOverlayBitmap: Bitmap? = null
    ) {
        val disp = eglDisplay
        val surf = eglSurface
        if (!isValidSurface(surf) || !isValidDisplay(disp)) return
        drawEs3Frame(
            colorBitmap = colorBitmap,
            depthBitmap = depthBitmap,
            vfxConfig = vfxConfig,
            cameraState = cameraState,
            timeSec = timeSec,
            subtitleText = subtitleText,
            width = currentWidth,
            height = currentHeight,
            motionBrush = motionBrush,
            customOverlayBitmap = customOverlayBitmap
        )
        EGLExt.eglPresentationTimeANDROID(disp, surf, presentationTimeNs)
        EGL14.eglSwapBuffers(disp, surf)
    }

    private fun initOffscreenEglIfNeeded(width: Int, height: Int) {
        if (!isSurfaceBackedWindow &&
            isValidSurface(eglSurface) &&
            isValidDisplay(eglDisplay) &&
            isValidContext(eglContext) &&
            currentWidth == width &&
            currentHeight == height
        ) {
            EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
            return
        }
        releaseEglSurfaceOnly()
        ensureEglDisplayAndContext(recordable = false)
        val disp = eglDisplay ?: error("Missing EGLDisplay")
        val ctx = eglContext ?: error("Missing EGLContext")
        val cfg = eglConfig ?: error("Missing EGLConfig")
        val pbufAttr = intArrayOf(
            EGL14.EGL_WIDTH, width,
            EGL14.EGL_HEIGHT, height,
            EGL14.EGL_NONE
        )
        val surf = EGL14.eglCreatePbufferSurface(disp, cfg, pbufAttr, 0)
        check(isValidSurface(surf)) { "Failed to create EGL PBuffer surface" }
        eglSurface = surf
        check(EGL14.eglMakeCurrent(disp, surf, surf, ctx)) {
            "eglMakeCurrent failed for PBuffer"
        }
        isSurfaceBackedWindow = false
        currentWidth = width
        currentHeight = height
        ensureShaderProgram()
    }

    private fun ensureEglDisplayAndContext(recordable: Boolean) {
        if (!isValidDisplay(eglDisplay)) {
            val disp = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(isValidDisplay(disp)) { "EGL14.eglGetDisplay failed" }
            val vers = IntArray(2)
            check(EGL14.eglInitialize(disp, vers, 0, vers, 1)) { "EGL14.eglInitialize failed" }
            eglDisplay = disp
        }
        val disp = eglDisplay ?: error("EGLDisplay null")
        if (!isValidContext(eglContext)) {
            val eglOpenGlEs3Bit = 0x0040
            val configAttribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, eglOpenGlEs3Bit,
                EGL14.EGL_SURFACE_TYPE, if (recordable) EGL14.EGL_WINDOW_BIT else EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            EGL14.eglChooseConfig(disp, configAttribs, 0, configs, 0, 1, numConfigs, 0)
            if (numConfigs[0] <= 0) {
                // Fallback to ES2 bit with ES3 context client version attempt
                configAttribs[9] = EGL14.EGL_OPENGL_ES2_BIT
                EGL14.eglChooseConfig(disp, configAttribs, 0, configs, 0, 1, numConfigs, 0)
            }
            check(numConfigs[0] > 0 && configs[0] != null) { "No suitable EGLConfig found" }
            eglConfig = configs[0]
            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
            val ctx = EGL14.eglCreateContext(disp, eglConfig, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            check(isValidContext(ctx)) { "Failed to create OpenGL ES 3.0 EGLContext" }
            eglContext = ctx
        }
    }

    private fun ensureShaderProgram() {
        if (programId != 0) return
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, VERTEX_SHADER_ES3)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, FRAGMENT_SHADER_ES3)
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        val linked = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, linked, 0)
        val log = GLES30.glGetProgramInfoLog(prog)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        check(linked[0] != 0) { "GLES30 program link failed: $log" }
        programId = prog

        uColorTex = GLES30.glGetUniformLocation(prog, "uColorTex")
        uDepthTex = GLES30.glGetUniformLocation(prog, "uDepthTex")
        uSubtitleTex = GLES30.glGetUniformLocation(prog, "uSubtitleTex")
        uHasSubtitle = GLES30.glGetUniformLocation(prog, "uHasSubtitle")
        uTime = GLES30.glGetUniformLocation(prog, "uTime")
        uResolution = GLES30.glGetUniformLocation(prog, "uResolution")
        uCameraOffset = GLES30.glGetUniformLocation(prog, "uCameraOffset")
        uZoom = GLES30.glGetUniformLocation(prog, "uZoom")
        uTilt = GLES30.glGetUniformLocation(prog, "uTilt")
        uShakeIntensity = GLES30.glGetUniformLocation(prog, "uShakeIntensity")
        uParallaxStrength = GLES30.glGetUniformLocation(prog, "uParallaxStrength")
        uFocusDepth = GLES30.glGetUniformLocation(prog, "uFocusDepth")
        uBokehStrength = GLES30.glGetUniformLocation(prog, "uBokehStrength")
        uFogDensity = GLES30.glGetUniformLocation(prog, "uFogDensity")
        uFogSpeed = GLES30.glGetUniformLocation(prog, "uFogSpeed")
        uRainIntensity = GLES30.glGetUniformLocation(prog, "uRainIntensity")
        uLightningFlash = GLES30.glGetUniformLocation(prog, "uLightningFlash")
        uCandleFlicker = GLES30.glGetUniformLocation(prog, "uCandleFlicker")
        uGlowEyeMask = GLES30.glGetUniformLocation(prog, "uGlowEyeMask")
        uEmissiveBoost = GLES30.glGetUniformLocation(prog, "uEmissiveBoost")
        uFilmGrain = GLES30.glGetUniformLocation(prog, "uFilmGrain")
        uChromaticAberration = GLES30.glGetUniformLocation(prog, "uChromaticAberration")
        uVignette = GLES30.glGetUniformLocation(prog, "uVignette")
        uLutPreset = GLES30.glGetUniformLocation(prog, "uLutPreset")
        uExposure = GLES30.glGetUniformLocation(prog, "uExposure")
        uContrast = GLES30.glGetUniformLocation(prog, "uContrast")
        uBrushCenter = GLES30.glGetUniformLocation(prog, "uBrushCenter")
        uBrushFlow = GLES30.glGetUniformLocation(prog, "uBrushFlow")
        uBrushRadius = GLES30.glGetUniformLocation(prog, "uBrushRadius")
        uBrushStrength = GLES30.glGetUniformLocation(prog, "uBrushStrength")

        // Create quad VBO
        val quad = floatArrayOf(
            -1f, -1f, 0f, 0f,
            1f, -1f, 1f, 0f,
            -1f, 1f, 0f, 1f,
            1f, 1f, 1f, 1f
        )
        val vbos = IntArray(1)
        GLES30.glGenBuffers(1, vbos, 0)
        vboId = vbos[0]
        val fb: FloatBuffer = ByteBuffer.allocateDirect(quad.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(quad)
        fb.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboId)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, quad.size * 4, fb, GLES30.GL_STATIC_DRAW)

        val texIds = IntArray(3)
        GLES30.glGenTextures(3, texIds, 0)
        colorTexId = texIds[0]
        depthTexId = texIds[1]
        subtitleTexId = texIds[2]
        listOf(colorTexId, depthTexId, subtitleTexId).forEach { id ->
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        }
    }

    private fun drawEs3Frame(
        colorBitmap: Bitmap,
        depthBitmap: Bitmap?,
        vfxConfig: ChronosVfxConfig,
        cameraState: CameraUniformState,
        timeSec: Float,
        subtitleText: String?,
        width: Int,
        height: Int,
        motionBrush: MotionBrushFlow = MotionBrushFlow(),
        customOverlayBitmap: Bitmap? = null
    ) {
        GLES30.glViewport(0, 0, width, height)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glUseProgram(programId)

        // Texture 0: Base Color
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, colorTexId)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, colorBitmap, 0)
        GLES30.glUniform1i(uColorTex, 0)

        // Texture 1: Depth Map (fallback 1x1 neutral 0.5 depth if null)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthTexId)
        val safeDepth = depthBitmap ?: defaultFlatDepthBitmap()
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, safeDepth, 0)
        GLES30.glUniform1i(uDepthTex, 1)
        if (depthBitmap == null) safeDepth.recycle()

        // Texture 2: Custom Karaoke/Lottie/Watermark Overlay or Burned Subtitle Overlay
        val cleanSub = subtitleText?.trim()?.takeIf { it.isNotEmpty() && vfxConfig.burnSubtitles }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, subtitleTexId)
        if (customOverlayBitmap != null && !customOverlayBitmap.isRecycled) {
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, customOverlayBitmap, 0)
            GLES30.glUniform1f(uHasSubtitle, 1f)
        } else if (cleanSub != null) {
            val subBmp = renderSubtitleBannerBitmap(cleanSub, width, height)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, subBmp, 0)
            subBmp.recycle()
            GLES30.glUniform1f(uHasSubtitle, 1f)
        } else {
            val emptyBmp = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, emptyBmp, 0)
            emptyBmp.recycle()
            GLES30.glUniform1f(uHasSubtitle, 0f)
        }
        GLES30.glUniform1i(uSubtitleTex, 2)

        // Uniform bindings
        GLES30.glUniform1f(uTime, timeSec)
        GLES30.glUniform2f(uResolution, width.toFloat(), height.toFloat())
        GLES30.glUniform2f(uCameraOffset, cameraState.offsetX, cameraState.offsetY)
        GLES30.glUniform1f(uZoom, cameraState.zoom)
        GLES30.glUniform1f(uTilt, cameraState.tilt)
        GLES30.glUniform1f(
            uShakeIntensity,
            (cameraState.shakeIntensity + vfxConfig.shakeIntensity * 0.5f).coerceIn(0f, 1.5f)
        )
        GLES30.glUniform1f(uParallaxStrength, vfxConfig.parallaxStrength)
        GLES30.glUniform1f(uFocusDepth, vfxConfig.focusDepth)
        GLES30.glUniform1f(uBokehStrength, vfxConfig.bokehStrength)
        GLES30.glUniform1f(uFogDensity, vfxConfig.fogDensity)
        GLES30.glUniform1f(uFogSpeed, vfxConfig.fogSpeed)
        GLES30.glUniform1f(uRainIntensity, vfxConfig.rainIntensity)
        GLES30.glUniform1f(uLightningFlash, vfxConfig.lightningFlash)
        GLES30.glUniform1f(uCandleFlicker, vfxConfig.candleFlicker)
        GLES30.glUniform1f(uGlowEyeMask, vfxConfig.glowEyeMask)
        GLES30.glUniform1f(uEmissiveBoost, vfxConfig.emissiveBoost)
        GLES30.glUniform1f(uFilmGrain, vfxConfig.filmGrain)
        GLES30.glUniform1f(uChromaticAberration, vfxConfig.chromaticAberration)
        GLES30.glUniform1f(uVignette, vfxConfig.vignette)
        GLES30.glUniform1i(uLutPreset, vfxConfig.lutPreset.id)
        GLES30.glUniform1f(uExposure, vfxConfig.exposure)
        GLES30.glUniform1f(uContrast, vfxConfig.contrast)
        GLES30.glUniform2f(uBrushCenter, motionBrush.centerX, motionBrush.centerY)
        GLES30.glUniform2f(uBrushFlow, motionBrush.vectorX, motionBrush.vectorY)
        GLES30.glUniform1f(uBrushRadius, motionBrush.radius)
        GLES30.glUniform1f(uBrushStrength, if (motionBrush.enabled && !motionBrush.pinStaticMask) motionBrush.strength else 0f)

        // Quad attributes
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboId)
        val aPos = GLES30.glGetAttribLocation(programId, "aPosition")
        val aUv = GLES30.glGetAttribLocation(programId, "aTexCoord")
        GLES30.glEnableVertexAttribArray(aPos)
        GLES30.glVertexAttribPointer(aPos, 2, GLES30.GL_FLOAT, false, 16, 0)
        GLES30.glEnableVertexAttribArray(aUv)
        GLES30.glVertexAttribPointer(aUv, 2, GLES30.GL_FLOAT, false, 16, 8)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(aPos)
        GLES30.glDisableVertexAttribArray(aUv)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun readPixelsBitmap(width: Int, height: Int): Bitmap {
        val buf = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        buf.rewind()
        val raw = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        raw.copyPixelsFromBuffer(buf)
        return raw
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            val info = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            error("GLES30 shader compile error: $info")
        }
        return shader
    }

    private fun defaultFlatDepthBitmap(): Bitmap =
        Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(128, 128, 128))
        }

    private fun releaseEglSurfaceOnly() {
        val disp = eglDisplay
        if (isValidDisplay(disp)) {
            runCatching {
                EGL14.eglMakeCurrent(
                    disp,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT
                )
                val surf = eglSurface
                if (isValidSurface(surf)) {
                    EGL14.eglDestroySurface(disp, surf)
                }
            }
        }
        eglSurface = null
    }

    override fun close() {
        release()
    }

    fun release() {
        val disp = eglDisplay
        val ctx = eglContext
        val surf = eglSurface
        if (isValidDisplay(disp) && isValidContext(ctx)) {
            runCatching {
                if (isValidSurface(surf)) {
                    EGL14.eglMakeCurrent(disp, surf, surf, ctx)
                }
                val textures = intArrayOf(colorTexId, depthTexId, subtitleTexId).filter { it != 0 }.toIntArray()
                if (textures.isNotEmpty()) GLES30.glDeleteTextures(textures.size, textures, 0)
                if (vboId != 0) GLES30.glDeleteBuffers(1, intArrayOf(vboId), 0)
                if (programId != 0) GLES30.glDeleteProgram(programId)
            }
        }
        colorTexId = 0
        depthTexId = 0
        subtitleTexId = 0
        vboId = 0
        programId = 0

        if (isValidDisplay(disp)) {
            runCatching {
                EGL14.eglMakeCurrent(disp, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (isValidSurface(surf)) {
                    EGL14.eglDestroySurface(disp, surf)
                }
                if (isValidContext(ctx)) {
                    EGL14.eglDestroyContext(disp, ctx)
                }
                EGL14.eglTerminate(disp)
            }
        }
        eglSurface = null
        eglContext = null
        eglDisplay = null
        eglConfig = null
    }

    companion object {

        fun applySoftwareCinemaFallback(
            colorBitmap: Bitmap,
            vfxConfig: ChronosVfxConfig,
            cameraState: CameraUniformState = CameraUniformState(),
            subtitleText: String? = null,
            outWidth: Int = colorBitmap.width,
            outHeight: Int = colorBitmap.height,
            customOverlayBitmap: Bitmap? = null
        ): Bitmap {
            val w = outWidth.coerceIn(64, 2560)
            val h = outHeight.coerceIn(64, 2560)
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            canvas.drawColor(Color.BLACK)

            val zoom = cameraState.zoom.coerceIn(0.85f, 1.45f)
            val dx = cameraState.offsetX * w * 0.06f
            val dy = cameraState.offsetY * h * 0.06f
            val srcAspect = colorBitmap.width.toFloat() / colorBitmap.height.coerceAtLeast(1)
            val dstAspect = w.toFloat() / h.coerceAtLeast(1)
            val baseScale = if (srcAspect > dstAspect) h.toFloat() / colorBitmap.height else w.toFloat() / colorBitmap.width
            val drawW = colorBitmap.width * baseScale * zoom
            val drawH = colorBitmap.height * baseScale * zoom
            val left = (w - drawW) * 0.5f - dx
            val top = (h - drawH) * 0.5f - dy
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(colorBitmap, null, RectF(left, top, left + drawW, top + drawH), paint)

            // Software LUT tint + atmospheric fog gradient
            if (vfxConfig.fogDensity > 0.05f) {
                val fogPaint = Paint().apply {
                    shader = LinearGradient(
                        0f, h * 0.45f, 0f, h.toFloat(),
                        Color.TRANSPARENT,
                        Color.argb((vfxConfig.fogDensity * 115f).toInt().coerceIn(0, 140), 175, 195, 215),
                        Shader.TileMode.CLAMP
                    )
                }
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), fogPaint)
            }

            // Rain streaks in fallback mode
            if (vfxConfig.rainIntensity > 0.05f) {
                val rainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb((vfxConfig.rainIntensity * 95f).toInt().coerceIn(15, 120), 210, 228, 255)
                    strokeWidth = max(1.2f, w / 640f)
                }
                val drops = (vfxConfig.rainIntensity * 90).toInt().coerceIn(8, 110)
                for (i in 0 until drops) {
                    val rx = ((i * 197 + (cameraState.offsetX * 200).toInt()) % w + w) % w.toFloat()
                    val ry = ((i * 313 + (cameraState.offsetY * 200).toInt()) % h + h) % h.toFloat()
                    canvas.drawLine(rx, ry, rx - w * 0.025f, ry + h * 0.06f, rainPaint)
                }
            }

            // Vignette
            if (vfxConfig.vignette > 0.05f) {
                val vigPaint = Paint().apply {
                    shader = android.graphics.RadialGradient(
                        w * 0.5f, h * 0.5f, max(w, h) * 0.72f,
                        intArrayOf(Color.TRANSPARENT, Color.argb((vfxConfig.vignette * 150f).toInt().coerceIn(0, 180), 0, 0, 0)),
                        floatArrayOf(0.55f, 1.0f),
                        Shader.TileMode.CLAMP
                    )
                }
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), vigPaint)
            }

            if (customOverlayBitmap != null && !customOverlayBitmap.isRecycled) {
                canvas.drawBitmap(customOverlayBitmap, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), paint)
            } else {
                val cleanSub = subtitleText?.trim()?.takeIf { it.isNotEmpty() && vfxConfig.burnSubtitles }
                if (cleanSub != null) {
                    val subOverlay = renderSubtitleBannerBitmap(cleanSub, w, h)
                    canvas.drawBitmap(subOverlay, 0f, 0f, null)
                    subOverlay.recycle()
                }
            }
            return out
        }

        /**
         * **VID-10: 7-Mode Scene Transition Compositor** supporting Dissolve (0), Glitch Cut (1),
         * Whip Pan (2), Film Burn (3), Ink Bleed (4), Zoom-Through (5), and Cross-Warp (6).
         */
        fun applyTransitionFrame(
            fromBmp: Bitmap,
            toBmp: Bitmap,
            transitionModeIndex: Int,
            progress: Float,
            width: Int,
            height: Int
        ): Bitmap {
            val t = progress.coerceIn(0f, 1f)
            val w = width.coerceIn(64, 2560)
            val h = height.coerceIn(64, 2560)
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val fullRect = RectF(0f, 0f, w.toFloat(), h.toFloat())

            when (transitionModeIndex) {
                1 -> { // Glitch Cut
                    val base = if (t < 0.5f) fromBmp else toBmp
                    canvas.drawBitmap(base, null, fullRect, paint)
                    val slices = 6
                    val sliceH = h / slices.toFloat()
                    for (i in 0 until slices) {
                        val shift = sin((t * 32f) + i * 2.1f) * w * 0.14f * (1f - kotlin.math.abs(t - 0.5f) * 2f)
                        val src = if ((i + (t * 10).toInt()) % 2 == 0) toBmp else fromBmp
                        canvas.save()
                        canvas.clipRect(0f, i * sliceH, w.toFloat(), (i + 1) * sliceH)
                        canvas.drawBitmap(src, null, RectF(shift, 0f, w + shift, h.toFloat()), paint)
                        canvas.restore()
                    }
                }
                2 -> { // Whip Pan
                    val shift = t * w
                    canvas.drawBitmap(fromBmp, null, RectF(-shift, 0f, w - shift, h.toFloat()), paint)
                    canvas.drawBitmap(toBmp, null, RectF(w - shift, 0f, 2f * w - shift, h.toFloat()), paint)
                }
                3 -> { // Film Burn
                    canvas.drawBitmap(fromBmp, null, fullRect, paint)
                    paint.alpha = (t * 255).toInt().coerceIn(0, 255)
                    canvas.drawBitmap(toBmp, null, fullRect, paint)
                    val glowAlpha = (sin(t * PI).toFloat() * 195).toInt().coerceIn(0, 210)
                    val burnPaint = Paint().apply {
                        shader = android.graphics.RadialGradient(
                            w * (0.25f + t * 0.5f), h * 0.45f, w * 0.85f,
                            intArrayOf(Color.argb(glowAlpha, 255, 195, 90), Color.TRANSPARENT),
                            floatArrayOf(0f, 1f),
                            Shader.TileMode.CLAMP
                        )
                    }
                    canvas.drawRect(fullRect, burnPaint)
                }
                4 -> { // Ink Bleed
                    canvas.drawBitmap(fromBmp, null, fullRect, paint)
                    val radius = (t * 1.15f) * kotlin.math.hypot(w * 0.5, h * 0.5).toFloat()
                    val path = android.graphics.Path().apply { addCircle(w * 0.5f, h * 0.5f, radius, android.graphics.Path.Direction.CW) }
                    canvas.save()
                    canvas.clipPath(path)
                    canvas.drawBitmap(toBmp, null, fullRect, paint)
                    canvas.restore()
                }
                5 -> { // Zoom-Through
                    val sFrom = 1f + t * 0.55f
                    val dfW = w * sFrom
                    val dfH = h * sFrom
                    canvas.drawBitmap(fromBmp, null, RectF((w - dfW) * 0.5f, (h - dfH) * 0.5f, (w + dfW) * 0.5f, (h + dfH) * 0.5f), paint)
                    paint.alpha = (t * 255).toInt().coerceIn(0, 255)
                    val sTo = 0.82f + t * 0.18f
                    val dtW = w * sTo
                    val dtH = h * sTo
                    canvas.drawBitmap(toBmp, null, RectF((w - dtW) * 0.5f, (h - dtH) * 0.5f, (w + dtW) * 0.5f, (h + dtH) * 0.5f), paint)
                }
                6 -> { // Cross-Warp
                    val splitY = h * t
                    canvas.drawBitmap(fromBmp, null, fullRect, paint)
                    canvas.save()
                    canvas.clipRect(0f, 0f, w.toFloat(), splitY)
                    canvas.drawBitmap(toBmp, null, fullRect, paint)
                    canvas.restore()
                }
                else -> { // 0: Dissolve
                    canvas.drawBitmap(fromBmp, null, fullRect, paint)
                    paint.alpha = (t * 255).toInt().coerceIn(0, 255)
                    canvas.drawBitmap(toBmp, null, fullRect, paint)
                }
            }
            return out
        }

        internal fun renderSubtitleBannerBitmap(text: String, width: Int, height: Int): Bitmap {
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(175, 10, 14, 22)
            }
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = (height * 0.036f).coerceIn(20f, 44f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
                setShadowLayer(4f, 0f, 2f, Color.BLACK)
            }
            val lines = wrapText(text, maxCharsPerLine = 44).take(2)
            val lineHeight = textPaint.textSize * 1.28f
            val boxHeight = lines.size * lineHeight + height * 0.03f
            val bottom = height * 0.94f
            val top = (bottom - boxHeight).coerceAtLeast(height * 0.55f)
            canvas.drawRoundRect(
                RectF(width * 0.08f, top, width * 0.92f, bottom),
                18f,
                18f,
                boxPaint
            )
            var y = top + height * 0.018f + textPaint.textSize
            for (line in lines) {
                canvas.drawText(line, width * 0.5f, y, textPaint)
                y += lineHeight
            }
            return bmp
        }

        private fun wrapText(text: String, maxCharsPerLine: Int): List<String> {
            val words = text.trim().split(Regex("\\s+"))
            if (words.isEmpty()) return emptyList()
            val lines = mutableListOf<String>()
            var current = StringBuilder()
            for (w in words) {
                if (current.isEmpty()) {
                    current.append(w)
                } else if (current.length + 1 + w.length <= maxCharsPerLine) {
                    current.append(' ').append(w)
                } else {
                    lines.add(current.toString())
                    current = StringBuilder(w)
                }
            }
            if (current.isNotEmpty()) lines.add(current.toString())
            return lines
        }

        val VERTEX_SHADER_ES3 = """
            #version 300 es
            in vec2 aPosition;
            in vec2 aTexCoord;
            out vec2 vUv;
            void main() {
                gl_Position = vec4(aPosition, 0.0, 1.0);
                vUv = aTexCoord;
            }
        """.trimIndent()

        val FRAGMENT_SHADER_ES3 = """
            #version 300 es
            precision highp float;

            in vec2 vUv;
            out vec4 fragColor;

            uniform sampler2D uColorTex;
            uniform sampler2D uDepthTex;
            uniform sampler2D uSubtitleTex;
            uniform float uHasSubtitle;

            uniform float uTime;
            uniform vec2 uResolution;
            uniform vec2 uCameraOffset;
            uniform float uZoom;
            uniform float uTilt;
            uniform float uShakeIntensity;
            uniform float uParallaxStrength;
            uniform float uFocusDepth;
            uniform float uBokehStrength;
            uniform float uFogDensity;
            uniform float uFogSpeed;
            uniform float uRainIntensity;
            uniform float uLightningFlash;
            uniform float uCandleFlicker;
            uniform float uGlowEyeMask;
            uniform float uEmissiveBoost;
            uniform float uFilmGrain;
            uniform float uChromaticAberration;
            uniform float uVignette;
            uniform int uLutPreset;
            uniform float uExposure;
            uniform float uContrast;
            uniform vec2 uBrushCenter;
            uniform vec2 uBrushFlow;
            uniform float uBrushRadius;
            uniform float uBrushStrength;

            float hash12(vec2 p) {
                vec3 p3 = fract(vec3(p.xyx) * 0.1031);
                p3 += dot(p3, p3.yzx + 33.33);
                return fract((p3.x + p3.y) * p3.z);
            }

            float noise2d(vec2 p) {
                vec2 i = floor(p);
                vec2 f = fract(p);
                vec2 u = f * f * (3.0 - 2.0 * f);
                float a = hash12(i);
                float b = hash12(i + vec2(1.0, 0.0));
                float c = hash12(i + vec2(0.0, 1.0));
                float d = hash12(i + vec2(1.0, 1.0));
                return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
            }

            float fbm(vec2 p) {
                float v = 0.0;
                float amp = 0.5;
                for (int i = 0; i < 4; i++) {
                    v += amp * noise2d(p);
                    p *= 2.04;
                    amp *= 0.5;
                }
                return v;
            }

            vec3 acesFilm(vec3 x) {
                const float a = 2.51;
                const float b = 0.03;
                const float c = 2.43;
                const float d = 0.59;
                const float e = 0.14;
                return clamp((x * (a * x + b)) / (x * (c * x + d) + e), 0.0, 1.0);
            }

            vec3 applyCinemaLut(vec3 col, int preset) {
                float luma = dot(col, vec3(0.299, 0.587, 0.114));
                if (preset == 1) {
                    // Teal & Orange
                    vec3 shadows = col * vec3(0.84, 0.98, 1.12);
                    vec3 highlights = col * vec3(1.12, 1.02, 0.88);
                    return mix(shadows, highlights, smoothstep(0.18, 0.82, luma));
                } else if (preset == 2) {
                    // Horror Noir
                    vec3 desat = mix(vec3(luma), col, 0.62);
                    vec3 cold = desat * vec3(0.85, 0.92, 1.08);
                    return clamp((cold - 0.5) * 1.18 + 0.5, 0.0, 1.0);
                } else if (preset == 3) {
                    // Anime Sakuga
                    vec3 sat = mix(vec3(luma), col, 1.24);
                    return pow(max(sat, 0.0), vec3(0.92)) * 1.08;
                } else if (preset == 4) {
                    // Golden Dusk
                    return col * vec3(1.12, 1.02, 0.84);
                } else if (preset == 5) {
                    // Natural Balanced
                    return mix(vec3(luma), col, 1.04);
                } else if (preset == 6) {
                    // Cyberpunk Neon
                    vec3 shadows = col * vec3(0.86, 0.96, 1.22);
                    vec3 highlights = col * vec3(1.24, 0.88, 1.18);
                    return mix(shadows, highlights, smoothstep(0.25, 0.85, luma));
                } else if (preset == 7) {
                    // Noir B&W High Contrast
                    float bw = clamp((luma - 0.5) * 1.26 + 0.5, 0.0, 1.0);
                    return vec3(bw);
                } else if (preset == 8) {
                    // Kodak 2383 Film Print
                    vec3 film = pow(max(col, 0.0), vec3(0.96)) * vec3(1.06, 1.01, 0.93);
                    return clamp((film - 0.5) * 1.08 + 0.5, 0.0, 1.0);
                }
                return col;
            }

            void main() {
                vec2 centered = vUv - vec2(0.5);
                float cosT = cos(uTilt);
                float sinT = sin(uTilt);
                vec2 rotated = mat2(cosT, -sinT, sinT, cosT) * centered;

                vec2 shake = vec2(
                    sin(uTime * 21.0) * 0.0035,
                    cos(uTime * 17.0) * 0.0035
                ) * uShakeIntensity;

                vec2 baseUv = (rotated / max(uZoom, 0.5)) + vec2(0.5) + shake;

                // Motion Brush directional local flow distortion (VID-09)
                if (uBrushStrength > 0.01) {
                    float distBrush = distance(baseUv, uBrushCenter);
                    float brushMask = 1.0 - smoothstep(0.0, max(uBrushRadius, 0.05), distBrush);
                    float flowCycle = fract(uTime * 0.45);
                    baseUv -= uBrushFlow * (brushMask * uBrushStrength * 0.14 * flowCycle);
                }

                // 4-step relief / disocclusion depth-parallax raymarch
                vec2 pUv = baseUv;
                float sampledDepth = texture(uDepthTex, clamp(pUv, 0.002, 0.998)).r;
                for (int stepIdx = 0; stepIdx < 4; stepIdx++) {
                    float d = texture(uDepthTex, clamp(pUv, 0.002, 0.998)).r;
                    float parallaxFactor = (d - 0.35) * uParallaxStrength;
                    pUv = baseUv - uCameraOffset * parallaxFactor;
                    sampledDepth = d;
                }
                vec2 safeUv = clamp(pUv, 0.002, 0.998);

                // Chromatic Aberration + Depth-of-Field edge-weighted blur
                float ca = uChromaticAberration * (0.5 + abs(sampledDepth - uFocusDepth));
                vec3 rgb;
                rgb.r = texture(uColorTex, clamp(safeUv + vec2(ca, 0.0), 0.002, 0.998)).r;
                rgb.g = texture(uColorTex, safeUv).g;
                rgb.b = texture(uColorTex, clamp(safeUv - vec2(ca, 0.0), 0.002, 0.998)).b;

                float blurAmount = clamp(abs(sampledDepth - uFocusDepth) * uBokehStrength * 2.2, 0.0, 1.0);
                if (blurAmount > 0.08) {
                    vec2 px = (vec2(1.0) / max(uResolution, vec2(1.0))) * (1.0 + blurAmount * 2.2);
                    vec3 blurCol = (
                        texture(uColorTex, clamp(safeUv + vec2(px.x, px.y), 0.002, 0.998)).rgb +
                        texture(uColorTex, clamp(safeUv + vec2(-px.x, px.y), 0.002, 0.998)).rgb +
                        texture(uColorTex, clamp(safeUv + vec2(px.x, -px.y), 0.002, 0.998)).rgb +
                        texture(uColorTex, clamp(safeUv + vec2(-px.x, -px.y), 0.002, 0.998)).rgb
                    ) * 0.25;
                    rgb = mix(rgb, blurCol, blurAmount * 0.45);
                }

                // Volumetric FBM depth fog (stronger in distant valleys and near horizon)
                float fogNoise = fbm(safeUv * vec2(3.5, 2.2) + vec2(uTime * uFogSpeed * 0.14, uTime * 0.03));
                float depthFogWeight = (1.0 - smoothstep(0.15, 0.85, sampledDepth)) * 0.7 + 0.3;
                float fogFactor = clamp(uFogDensity * fogNoise * depthFogWeight, 0.0, 0.72);
                vec3 fogColor = mix(vec3(0.16, 0.22, 0.28), vec3(0.62, 0.72, 0.82), 0.35);
                rgb = mix(rgb, fogColor, fogFactor);

                // Slanted atmospheric rain streaks
                if (uRainIntensity > 0.02) {
                    vec2 rainUv = safeUv * vec2(44.0, 12.0) + vec2(uTime * 1.4, -uTime * 11.5);
                    float streak = smoothstep(0.86, 0.99, noise2d(rainUv));
                    rgb += vec3(0.55, 0.68, 0.85) * streak * uRainIntensity * 0.45;
                }

                // Lightning flash pulse
                if (uLightningFlash > 0.01) {
                    float pulse = pow(max(0.0, sin(uTime * 7.5) * sin(uTime * 19.3)), 4.0);
                    rgb += vec3(0.75, 0.84, 1.0) * pulse * uLightningFlash * 0.85;
                }

                // Audio-RMS lantern / candle flicker & glowing eye emissive boost
                float flickerWave = 0.88 + 0.24 * sin(uTime * 13.0) * uCandleFlicker;
                rgb *= mix(1.0, flickerWave, clamp(uCandleFlicker, 0.0, 1.0));
                float highlightMask = smoothstep(0.72, 0.96, dot(rgb, vec3(0.299, 0.587, 0.114)));
                rgb += rgb * highlightMask * (uEmissiveBoost * 0.25 + uGlowEyeMask * 0.18);

                // Exposure & Contrast grading (VID-14)
                rgb *= exp2(clamp(uExposure, -1.5, 1.5));
                rgb = clamp((rgb - 0.5) * clamp(uContrast, 0.5, 1.8) + 0.5, 0.0, 2.0);

                // Cinema LUT + ACES Filmic Tone Mapping
                rgb = applyCinemaLut(rgb, uLutPreset);
                rgb = acesFilm(rgb);

                // Film Grain & Vignette
                float grain = (hash12(safeUv * uResolution + fract(uTime * 60.0) * 100.0) - 0.5) * uFilmGrain;
                rgb = clamp(rgb + vec3(grain), 0.0, 1.0);
                float vig = 1.0 - smoothstep(0.38, 0.88, length(vUv - vec2(0.5))) * uVignette;
                rgb *= clamp(vig, 0.2, 1.0);

                // Optional burned-in overlay texture (Karaoke captions + Lottie + Watermark)
                if (uHasSubtitle > 0.5) {
                    vec4 subSample = texture(uSubtitleTex, vUv);
                    rgb = mix(rgb, subSample.rgb, subSample.a);
                }

                fragColor = vec4(clamp(rgb, 0.0, 1.0), 1.0);
            }
        """.trimIndent()
    }
}
