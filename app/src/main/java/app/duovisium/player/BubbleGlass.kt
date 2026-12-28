package app.duovisium.player

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram

/**
 * Bubble Glass (decisions 30/32): off by default, toggle + intensity.
 * A very light shader that leans into the phone screen's own rounded
 * corners — the picture bulges gently as if behind curved vintage CRT
 * glass. Hybrid curve: one spherical field across the whole frame, but
 * weighted by r^4 so the centre stays near-flat and the effect
 * concentrates at the edges and corners. Soft light falloff and a
 * faint sheen complete the glass. No grid, no scanlines.
 *
 * Runs as a Media3 GlEffect, so it composes with the Cinema crop
 * (which is surface geometry, downstream of the effect) and receives HDR
 * frames in linear light when useHdr is set — the falloff is
 * multiplicative, so it does not tone-map. Honest ceiling: enabling
 * any video effect puts frames through GL processing; the HDR/Dolby
 * Vision path (Build 4b) must re-verify with Bubble Glass on.
 */
@UnstableApi
class BubbleGlassEffect(initialIntensity: Float) : GlEffect {
    /** Live intensity: the running shader reads this every frame, so
     *  the slider works without reconfiguring the effects pipeline
     *  (which Media3 only allows before prepare()). */
    @Volatile var intensity: Float = initialIntensity.coerceIn(0f, 1f)
        set(value) { field = value.coerceIn(0f, 1f) }
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        BubbleGlassShaderProgram(useHdr, this)
}

@UnstableApi
private class BubbleGlassShaderProgram(
    useHdr: Boolean,
    private val effect: BubbleGlassEffect
) : BaseGlShaderProgram(useHdr, /* texturePoolCapacity= */ 1) {

    private val glProgram: GlProgram
    private var inputW = 1
    private var inputH = 1

    init {
        try {
            glProgram = GlProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        } catch (e: Exception) {
            throw VideoFrameProcessingException(e)
        }
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        inputW = inputWidth; inputH = inputHeight
        return Size(inputWidth, inputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            glProgram.use()
            glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            glProgram.setFloatsUniform("uIntensity", floatArrayOf(effect.intensity))
            glProgram.setFloatsUniform("uAspect",
                floatArrayOf(if (inputH > 0) inputW.toFloat() / inputH else 1f))
            val vertexData = GlUtil.getNormalizedCoordinateBounds()
            glProgram.setBufferAttribute("aFramePosition", vertexData,
                if (vertexData.size == 8) 2 else 4)
            val texData = GlUtil.getTextureCoordinateBounds()
            glProgram.setBufferAttribute("aTexSamplingCoord", texData,
                if (texData.size == 8) 2 else 4)
            glProgram.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        } catch (e: Exception) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        try { glProgram.delete() } catch (_: Exception) { }
    }

    companion object {
        private const val VERTEX_SHADER =
            "attribute vec4 aFramePosition;\n" +
            "attribute vec4 aTexSamplingCoord;\n" +
            "varying vec2 vTexSamplingCoord;\n" +
            "void main() {\n" +
            "  gl_Position = aFramePosition;\n" +
            "  vTexSamplingCoord = aTexSamplingCoord.xy;\n" +
            "}"

        // Barrel field weighted to the corners: centre near-flat,
        // edges/corners bulge. Sample pulled inward and rescaled so
        // corners stay filled (no black wedges), then glass falloff.
        private const val FRAGMENT_SHADER =
            "precision mediump float;\n" +
            "uniform sampler2D uTexSampler;\n" +
            "uniform float uIntensity;\n" +
            "uniform float uAspect;\n" +
            "varying vec2 vTexSamplingCoord;\n" +
            "void main() {\n" +
            "  vec2 uv = vTexSamplingCoord;\n" +
            "  vec2 c = uv - 0.5;\n" +
            "  vec2 q = vec2(c.x * 2.0 * mix(1.0, uAspect * 0.5, 0.3), c.y * 2.0);\n" +
            "  float r2 = dot(q, q) * 0.5;\n" +
            "  float k = uIntensity * 0.42;\n" +
            "  float warp = 1.0 + k * (0.12 * r2 + 0.88 * r2 * r2);\n" +
            "  vec2 src = 0.5 + c * warp / (1.0 + k * 0.62);\n" +
            "  vec4 col = texture2D(uTexSampler, clamp(src, 0.001, 0.999));\n" +
            "  float r = sqrt(r2);\n" +
            "  float falloff = 1.0 - uIntensity * 0.45 * smoothstep(0.55, 1.25, r);\n" +
            "  float sheen = uIntensity * 0.09 * smoothstep(0.9, 0.0, length(uv - vec2(0.22, 0.85)));\n" +
            "  col.rgb = col.rgb * falloff + sheen;\n" +
            "  gl_FragColor = col;\n" +
            "}"
    }
}

/** Pure curve maths mirroring the shader, unit-tested: centre stays
 *  near-flat, displacement grows toward the corners, monotonic. */
object BubbleGlassMath {
    fun warpFactor(r2: Float, intensity: Float): Float {
        val k = intensity.coerceIn(0f, 1f) * 0.42f
        return (1f + k * (0.12f * r2 + 0.88f * r2 * r2)) / (1f + k * 0.62f)
    }
    fun falloff(r: Float, intensity: Float): Float {
        val t = ((r - 0.55f) / 0.70f).coerceIn(0f, 1f)
        val s = t * t * (3f - 2f * t)
        return 1f - intensity.coerceIn(0f, 1f) * 0.45f * s
    }
}
