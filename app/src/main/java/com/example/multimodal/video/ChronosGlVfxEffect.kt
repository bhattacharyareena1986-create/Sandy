package com.example.multimodal.video

import android.content.Context
import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram

/**
 * Genuine AndroidX Media3 [GlEffect] executing the genre-specific GLSL fragment shaders from
 * [ChronosVfxShaders] on the GPU frame pipeline during post-production export.
 */
@OptIn(UnstableApi::class)
class ChronosGlVfxEffect @JvmOverloads constructor(
    val genre: ChronosGenre,
    val vfxConfig: com.sandyos.studio.core.ChronosVfxConfig = com.sandyos.studio.core.ChronosVfxConfig.forMood(genre)
) : GlEffect {

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = false

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        return ChronosGlVfxShaderProgram(genre = genre, useHdr = useHdr)
    }

    private class ChronosGlVfxShaderProgram(
        private val genre: ChronosGenre,
        useHdr: Boolean
    ) : BaseGlShaderProgram(useHdr, /* texturePoolCapacity = */ 1) {

        private var glProgram: GlProgram? = null
        private val vertexPositions = GlUtil.getNormalizedCoordinateBounds()

        override fun configure(inputWidth: Int, inputHeight: Int): Size {
            try {
                if (glProgram == null) {
                    glProgram = GlProgram(VERTEX_SHADER, ChronosVfxShaders.fragmentShaderForGenre(genre)).apply {
                        setBufferAttribute(
                            "aFramePosition",
                            vertexPositions,
                            GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE
                        )
                    }
                }
            } catch (e: Exception) {
                throw VideoFrameProcessingException.from(e)
            }
            return Size(inputWidth, inputHeight)
        }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            val program = glProgram ?: return
            try {
                program.use()
                program.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
                program.setFloatUniform("uTimeSec", presentationTimeUs / 1_000_000f)
                program.bindAttributesAndUniforms()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                GlUtil.checkGlError()
            } catch (e: Exception) {
                throw VideoFrameProcessingException.from(e)
            }
        }

        override fun release() {
            super.release()
            try {
                glProgram?.delete()
                glProgram = null
            } catch (e: Exception) {
                throw VideoFrameProcessingException.from(e)
            }
        }
    }

    companion object {
        private val VERTEX_SHADER = """
            #version 100
            attribute vec4 aFramePosition;
            varying vec2 vTexSamplingCoord;
            void main() {
                gl_Position = aFramePosition;
                vTexSamplingCoord = aFramePosition.xy * 0.5 + 0.5;
            }
        """.trimIndent()
    }
}
